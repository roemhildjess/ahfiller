package com.ahfill;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;

import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Ablauf des Bots (alles über Ticks, immer nur eine Aktion pro Wartezeit):
 *  - Beim Start: optional /settings lesen (Bestätigungsfenster an/aus) und im /ah-Menü unter
 *    "Your Items" die echten Auktionen zählen (graue Glasscheiben = freie Plätze).
 *  - Danach: Item in Hotbar-Slot 1 legen, "/ah sell <Preis>" senden, ggf. "Yes" klicken,
 *    Erfolg = Slot 1 ist leer. Das wiederholt sich, bis maxListings erreicht sind.
 *  - Ist alles voll, wird alle probeSeconds im AH-Menü nachgezählt; wird ein Platz frei, wird nachgelegt.
 */
public final class AhFiller {
	private enum Phase { IDLE, STEPS, WAIT_SELL }
	private enum Task { NONE, SYNC, CALIBRATE, SETTINGS }

	private static final Random RNG = new Random();
	/** Container-Slot-ID von Hotbar-Slot 1 im Spieler-Inventar (36..44 = Hotbar). */
	private static final int HOTBAR_0 = 36;
	private static final Set<Item> CONFIRM_ITEMS = Set.of(
		Items.LIME_STAINED_GLASS_PANE, Items.GREEN_STAINED_GLASS_PANE, Items.EMERALD_BLOCK,
		Items.LIME_CONCRETE, Items.GREEN_CONCRETE, Items.LIME_WOOL, Items.GREEN_WOOL);
	private static final Pattern WORD_OFF = Pattern.compile("\\b(disabled|off|deaktiviert|inaktiv|aus|false)\\b");
	private static final Pattern WORD_ON = Pattern.compile("\\b(enabled|on|aktiviert|aktiv|true)\\b");

	private final AhFillConfig cfg;
	private final ArrayDeque<Runnable> steps = new ArrayDeque<>();
	private final ArrayDeque<Task> taskQueue = new ArrayDeque<>();

	private boolean enabled;
	private Phase phase = Phase.IDLE;
	private Task task = Task.NONE;
	private int taskStep, taskTicks, taskContainerId, taskSig;

	private int listed;
	private int wait;
	private int phaseTicks;
	private int idleTicks;
	private int statusTicks;
	private int failures;
	private boolean probing;
	private boolean confirmClicked;
	private int confirmTick;
	private boolean menuDumped;

	private int syncFails;
	private boolean syncBroken;
	/** Ergebnis des /settings-Checks: true = Bestätigungsfenster erscheint, null = unbekannt. */
	private Boolean confirmExpected;
	private String info = "";
	private String lastMsg = "";
	private String lastCommand = "";

	private Pattern sold, full, throttle;

	public AhFiller(AhFillConfig cfg) {
		this.cfg = cfg;
		recompile();
	}

	// ------------------------------------------------------------------ Abfragen für GUI/Befehle

	public boolean isEnabled() { return enabled; }
	public int getListed() { return listed; }
	public String getInfo() { return info; }
	public boolean isTaskRunning() { return task != Task.NONE || !taskQueue.isEmpty(); }

	public void setListed(int n) {
		listed = Math.max(0, Math.min(n, cfg.maxListings));
		idleTicks = 0;
	}

	/** Beschreibt, ob ein Bestätigungsfenster erwartet wird. */
	public String confirmText() {
		Boolean e = expectConfirm();
		String mode = cfg.confirmMode == null ? "auto" : cfg.confirmMode;
		String base = e == null ? "unbekannt (wird automatisch erkannt)" : (e ? "wird erwartet" : "entfällt");
		return mode.equals("auto") ? "Auto: " + base : (mode.equals("ein") ? "Immer: " + base : "Nie: " + base);
	}

	public void recompile() {
		sold = compile(cfg.soldPattern);
		full = compile(cfg.fullPattern);
		throttle = compile(cfg.throttlePattern);
	}

	private static Pattern compile(String regex) {
		try {
			return Pattern.compile(regex);
		} catch (Exception e) {
			return null;
		}
	}

	// ------------------------------------------------------------------ Aufgaben (Menü lesen)

	public void requestSync() {
		syncBroken = false;
		syncFails = 0;
		queueTask(Task.SYNC);
	}

	public void requestCalibrate() {
		queueTask(Task.CALIBRATE);
	}

	public void requestSettingsCheck() {
		queueTask(Task.SETTINGS);
	}

	private void queueTask(Task t) {
		if (task != t && !taskQueue.contains(t)) taskQueue.add(t);
	}

	/**
	 * Schickt einen Befehl direkt an den Server. Der normale Weg (sendCommand) kann von Client-Befehlen
	 * anderer Mods mit gleichem Namen (z. B. "ah") abgefangen werden - dann käme beim Server nie etwas an.
	 */
	private void sendServerCommand(Minecraft mc, String command) {
		if (mc.getConnection() == null) return;
		lastCommand = "/" + command;
		mc.getConnection().send(new ServerboundChatCommandPacket(command));
		if (cfg.debug) say("Gesendet: " + lastCommand);
	}

	/** Testet den Verkaufsbefehl mit dem Item in der Hand (ohne Bot). */
	public void testSell() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || mc.getConnection() == null) return;
		lastMsg = "";
		sendServerCommand(mc, "ah sell " + cfg.price);
		say("Test gesendet: " + lastCommand + " (das Item in deiner Hand wird eingestellt). Antwort siehe Chat.");
	}

	/** Notbremse nach einem internen Fehler: alles anhalten und aufräumen. */
	public void panic() {
		enabled = false;
		steps.clear();
		taskQueue.clear();
		task = Task.NONE;
		phase = Phase.IDLE;
		probing = false;
		wait = 40;
	}

	// ------------------------------------------------------------------ Start / Stop

	public void toggle(Minecraft mc) {
		if (enabled) {
			stop("AUS");
			return;
		}
		if (mc.player == null || mc.getConnection() == null) return;
		if (cfg.onlyOnDonutSmp && !onDonutSmp(mc)) {
			say("Nicht auf DonutSMP. (Im Menü unter „Muster“ kannst du die Prüfung abschalten.)");
			return;
		}
		steps.clear();
		phase = Phase.IDLE;
		wait = 10;
		idleTicks = 0;
		probing = false;
		failures = 0;
		statusTicks = 0;
		enabled = true;
		if (cfg.checkSettingsOnStart && "auto".equals(cfg.confirmMode) && confirmExpected == null) {
			queueTask(Task.SETTINGS);
		}
		if (cfg.useAhSync && !syncBroken) {
			queueTask(Task.SYNC);
		}
		say("AN: " + (cfg.stackMode ? "Stack" : "einzeln") + ", Item " + cfg.itemId
			+ ", Preis " + cfg.price + ", Ziel " + cfg.maxListings + " Auktionen");
	}

	public void stop(String reason) {
		boolean was = enabled;
		enabled = false;
		steps.clear();
		phase = Phase.IDLE;
		probing = false;
		if (reason != null && (was || !reason.equals("AUS"))) say(reason);
	}

	// ------------------------------------------------------------------ Tick

	public void tick(Minecraft mc) {
		LocalPlayer p = mc.player;
		if (p == null || mc.gameMode == null || mc.getConnection() == null) {
			if (enabled) stop(null);
			task = Task.NONE;
			taskQueue.clear();
			return;
		}
		if (enabled && cfg.onlyOnDonutSmp && !onDonutSmp(mc)) {
			stop("Server gewechselt, der Bot ist ausgeschaltet.");
		}
		if (enabled && ++statusTicks >= 20) {
			statusTicks = 0;
			AhFillClient.chat("AH Auto-Fill: " + listed + "/" + cfg.maxListings, true);
		}
		if (wait > 0) {
			wait--;
			return;
		}

		// Menü-Aufgaben haben Vorrang
		if (task == Task.NONE && !taskQueue.isEmpty() && mc.screen == null && phase == Phase.IDLE) {
			if (cfg.onlyOnDonutSmp && !onDonutSmp(mc)) {
				taskQueue.clear();
				say("Nicht auf DonutSMP. Aufgabe abgebrochen.");
				return;
			}
			task = taskQueue.poll();
			taskStep = 0;
			taskTicks = 0;
			say(task == Task.SETTINGS ? "Lese die DonutSMP-Einstellungen (/settings) ..."
				: task == Task.CALIBRATE ? "Kalibriere das AH-Menü ..." : "Zähle die Auktionen im AH-Menü ...");
		}
		if (task != Task.NONE) {
			taskTicks++;
			if (task == Task.SETTINGS) settingsTick(mc, p);
			else syncTick(mc, p);
			return;
		}

		if (!enabled) return;
		switch (phase) {
			case IDLE -> { if (mc.screen == null) idle(mc, p); }
			case STEPS -> { if (mc.screen == null) runStep(); }
			case WAIT_SELL -> waitSell(mc, p);
		}
	}

	// ------------------------------------------------------------------ Aufgabe: /settings lesen

	private void settingsTick(Minecraft mc, LocalPlayer p) {
		if (taskStep == 0) {
			sendServerCommand(mc, "settings");
			taskStep = 1;
			taskTicks = 0;
			return;
		}
		if (!(mc.screen instanceof AbstractContainerScreen<?> acs)) {
			if (taskTicks > 80) {
				info = "Einstellungsmenü ging nicht auf.";
				say(info);
				endTask(mc);
			}
			return;
		}
		if (taskTicks < 8) return; // Inhalt eintreffen lassen
		AbstractContainerMenu menu = acs.getMenu();
		int n = guiSlotCount(menu);
		String found = null;
		Boolean state = null;
		boolean quick = false;
		for (int i = 0; i < n; i++) {
			ItemStack st = menu.getSlot(i).getItem();
			if (st.isEmpty()) continue;
			String name = st.getHoverName().getString().toLowerCase(Locale.ROOT);
			boolean isQuick = name.contains("quick") && name.contains("sell");
			boolean isConfirm = name.contains("confirm")
				&& (name.contains("auction") || name.contains("sell") || name.contains("list"));
			if (isQuick || isConfirm) {
				quick = isQuick;
				found = st.getHoverName().getString();
				state = readToggle(st);
				break;
			}
		}
		if (found == null) {
			dumpMenu(menu, "Keine Option für Auktions-Bestätigung gefunden. Das Menü enthält:");
			info = "Option nicht gefunden. Der Bot erkennt das Fenster selbst.";
		} else if (state == null) {
			info = "Option '" + found + "' gefunden, Zustand unklar. Der Bot erkennt das Fenster selbst.";
		} else {
			// "Quick Sell" AN = kein Bestätigungsfenster; "Confirm" AN = Fenster
			confirmExpected = quick ? !state : state;
			info = found + ": " + (state ? "AN" : "AUS") + " -> Bestätigungsfenster "
				+ (confirmExpected ? "wird erwartet" : "entfällt");
		}
		say(info);
		endTask(mc);
	}

	private static Boolean readToggle(ItemStack st) {
		StringBuilder sb = new StringBuilder(st.getHoverName().getString()).append(' ');
		ItemLore lore = st.get(DataComponents.LORE);
		if (lore != null) {
			for (Component line : lore.lines()) sb.append(line.getString()).append(' ');
		}
		String text = sb.toString().toLowerCase(Locale.ROOT);
		boolean off = WORD_OFF.matcher(text).find();
		boolean on = WORD_ON.matcher(text).find();
		if (off && !on) return false;
		if (on && !off) return true;
		String t = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
		if (t.contains("lime") || t.contains("green")) return true;
		if (t.contains("red") || t.equals("gray_dye") || t.equals("light_gray_dye")) return false;
		return null;
	}

	// ------------------------------------------------------------------ Aufgabe: AH-Menü zählen

	private void syncTick(Minecraft mc, LocalPlayer p) {
		if (taskStep == 0) {
			sendServerCommand(mc, "ah");
			taskStep = 1;
			taskTicks = 0;
			return;
		}
		if (!(mc.screen instanceof AbstractContainerScreen<?> acs)) {
			if (taskTicks > 80) syncFail("AH-Menü ging nicht auf");
			return;
		}
		AbstractContainerMenu menu = acs.getMenu();

		if (taskStep == 1) {
			if (taskTicks < 8) return;
			int idx = findYourItems(menu);
			if (idx < 0) {
				dumpMenu(menu, "Button 'Your Items' nicht gefunden. Das AH-Menü enthält:");
				syncFail("Your-Items-Button nicht gefunden");
				return;
			}
			taskContainerId = menu.containerId;
			taskSig = sig(menu);
			mc.gameMode.handleInventoryMouseClick(menu.containerId, idx, 0, ClickType.PICKUP, p);
			taskStep = 2;
			taskTicks = 0;
			return;
		}

		// Schritt 2: warten, bis das "Your Items"-Menü da ist, dann zählen
		boolean changed = menu.containerId != taskContainerId || sig(menu) != taskSig;
		if (!changed) {
			if (taskTicks > 50) syncFail("Menü hat sich nach dem Klick nicht geändert");
			return;
		}
		if (taskTicks < 8) return;

		int n = guiSlotCount(menu);
		int gray = 0;
		for (int i = 0; i < n; i++) {
			ItemStack st = menu.getSlot(i).getItem();
			if (!st.isEmpty() && BuiltInRegistries.ITEM.getKey(st.getItem()).toString().equals(cfg.freeSlotItem)) gray++;
		}

		if (task == Task.CALIBRATE) {
			cfg.grayDecor = Math.max(0, gray - cfg.maxListings);
			cfg.save();
			info = "Kalibriert: " + gray + " graue Scheiben, davon " + cfg.grayDecor + " als Dekoration.";
			say(info + " (Alle " + cfg.maxListings + " Plätze müssen frei gewesen sein.)");
		} else {
			int decor = Math.max(0, cfg.grayDecor);
			int free = Math.max(0, gray - decor);
			setListed(cfg.maxListings - Math.min(free, cfg.maxListings));
			info = "AH gezählt: " + listed + "/" + cfg.maxListings + " belegt (" + gray + " graue Scheiben)";
			say(info + (cfg.grayDecor < 0 ? " (nicht kalibriert!)" : ""));
		}
		syncFails = 0;
		endTask(mc);
	}

	private void syncFail(String why) {
		syncFails++;
		info = "Zählen fehlgeschlagen: " + why;
		say(info);
		if (syncFails >= 2) {
			syncBroken = true;
			say("Menü-Zählung vorerst aus, der Bot zählt selbst mit. Setze bei Bedarf /ahfill youritemsslot <Nr>.");
		}
		endTask(Minecraft.getInstance());
	}

	private void endTask(Minecraft mc) {
		if (mc.player != null && mc.screen instanceof AbstractContainerScreen<?>) mc.player.closeContainer();
		task = Task.NONE;
		wait = jitter(cfg.stepDelayTicks * 2);
	}

	private int findYourItems(AbstractContainerMenu menu) {
		int n = guiSlotCount(menu);
		if (cfg.yourItemsSlot >= 0) return cfg.yourItemsSlot < n ? cfg.yourItemsSlot : -1;
		for (int i = 0; i < n; i++) {
			ItemStack st = menu.getSlot(i).getItem();
			if (st.isEmpty()) continue;
			String name = st.getHoverName().getString().toLowerCase(Locale.ROOT);
			if (name.contains("your item") || name.contains("your listing") || name.contains("my item")
				|| name.contains("deine item") || name.contains("meine item") || name.contains("your auction")) return i;
		}
		return -1;
	}

	private int sig(AbstractContainerMenu menu) {
		int n = guiSlotCount(menu);
		int h = 17;
		for (int i = 0; i < n; i++) {
			ItemStack st = menu.getSlot(i).getItem();
			h = h * 31 + (st.isEmpty() ? 0
				: BuiltInRegistries.ITEM.getKey(st.getItem()).hashCode() * 7 + st.getHoverName().getString().hashCode());
		}
		return h;
	}

	// ------------------------------------------------------------------ Verkaufen

	private void idle(Minecraft mc, LocalPlayer p) {
		if (listed >= cfg.maxListings) {
			idleTicks++;
			if (cfg.probeSeconds <= 0 || idleTicks < cfg.probeSeconds * 20) return;
			idleTicks = 0;
			if (cfg.useAhSync && !syncBroken) {
				queueTask(Task.SYNC); // im AH-Menü nachzählen, ob Platz frei wurde
				return;
			}
			probing = true; // Notbehelf: einmal testen, ob wieder Platz ist
		}
		Inventory inv = p.getInventory();
		int cid = p.inventoryMenu.containerId;
		ItemStack s0 = inv.getItem(0);

		if (!s0.isEmpty()) {
			if (!matches(s0)) {
				stop("Hotbar-Slot 1 enthält ein anderes Item. Bitte leeren. Der Bot ist ausgeschaltet.");
				return;
			}
			if (!cfg.stackMode && s0.getCount() > 1) {
				// Zu viele im Slot: zurueck ins Inventar schieben und neu beginnen
				queueClick(cid, HOTBAR_0, 0, ClickType.QUICK_MOVE);
				steps.add(() -> phase = Phase.IDLE);
				phase = Phase.STEPS;
				return;
			}
		} else {
			int src = findSource(inv);
			if (src < 0) {
				stop("Keine passenden Items mehr im Inventar. Der Bot ist ausgeschaltet.");
				return;
			}
			int sid = slotId(src);
			if (cfg.stackMode) {
				queueClick(cid, sid, 0, ClickType.SWAP); // Button 0 = Tausch mit Hotbar-Slot 1
			} else {
				queueClick(cid, sid, 0, ClickType.PICKUP);        // Stack aufnehmen
				queueClick(cid, HOTBAR_0, 1, ClickType.PICKUP);   // Rechtsklick: genau 1 ablegen
				queueClick(cid, sid, 0, ClickType.PICKUP);        // Rest zurueck
			}
		}
		if (inv.getSelectedSlot() != 0) {
			steps.add(() -> {
				if (mc.player != null) mc.player.getInventory().setSelectedSlot(0);
			});
		}
		steps.add(() -> sendSell(mc));
		phase = Phase.STEPS;
	}

	private void runStep() {
		Runnable r = steps.poll();
		if (r == null) {
			phase = Phase.IDLE;
			return;
		}
		r.run();
		wait = jitter(cfg.stepDelayTicks);
	}

	private void sendSell(Minecraft mc) {
		LocalPlayer p = mc.player;
		if (p == null || mc.getConnection() == null) return;
		if (!matches(p.getInventory().getItem(0))) {
			fail("Hotbar-Slot 1 ist leer, das Item konnte nicht dorthin gelegt werden");
			return;
		}
		lastMsg = "";
		sendServerCommand(mc, "ah sell " + cfg.price);
		phase = Phase.WAIT_SELL;
		phaseTicks = 0;
		confirmClicked = false;
		menuDumped = false;
	}

	private void waitSell(Minecraft mc, LocalPlayer p) {
		phaseTicks++;
		int timeout = Boolean.FALSE.equals(expectConfirm())
			? Math.min(cfg.sellTimeoutTicks, 60) : cfg.sellTimeoutTicks;
		if (mc.screen instanceof AbstractContainerScreen<?> acs) {
			AbstractContainerMenu menu = acs.getMenu();
			if (!confirmClicked) {
				int idx = findConfirmSlot(menu);
				if (idx >= 0) {
					mc.gameMode.handleInventoryMouseClick(menu.containerId, idx, 0, ClickType.PICKUP, p);
					confirmClicked = true;
					confirmTick = phaseTicks;
					if (confirmExpected == null) confirmExpected = Boolean.TRUE; // Fenster ist aufgetaucht
					wait = jitter(cfg.stepDelayTicks);
				} else if (phaseTicks > 30 && !menuDumped) {
					menuDumped = true;
					dumpMenu(menu, "Ja/Bestätigen-Button nicht gefunden. Das Menü enthält:");
				}
			} else if (phaseTicks - confirmTick > 10) {
				p.closeContainer();
			}
			if (phaseTicks > timeout) {
				p.closeContainer();
				fail("Zeitüberschreitung im Menü");
			}
			return;
		}
		if (p.getInventory().getItem(0).isEmpty()) {
			if (confirmExpected == null && !confirmClicked) confirmExpected = Boolean.FALSE; // ging ohne Fenster
			success();
		} else if (phaseTicks > timeout) {
			fail("Item wurde nicht eingestellt");
		}
	}

	private void success() {
		failures = 0;
		if (probing) {
			listed = cfg.maxListings - 1; // es war Platz -> weiter fuellen, bis eine "voll"-Meldung kommt
		} else {
			listed = Math.min(cfg.maxListings, listed + 1);
		}
		phase = Phase.IDLE;
		wait = jitter(cfg.commandDelayTicks);
	}

	/** Echter Fehlversuch (Item wurde nicht eingestellt). Der Zähler wird NICHT auf "voll" gesetzt. */
	private void fail(String why) {
		probing = false;
		failures++;
		steps.clear();
		phase = Phase.IDLE;
		idleTicks = 0;
		say("Verkauf fehlgeschlagen: " + why
			+ " | Befehl: " + (lastCommand.isEmpty() ? "-" : lastCommand)
			+ (lastMsg.isEmpty() ? " | der Server hat nicht geantwortet" : " | letzte Servernachricht: " + lastMsg)
			+ " (" + failures + "/3)");
		if (failures >= 3) {
			stop("3 Fehlversuche in Folge, der Bot ist ausgeschaltet. Aktiviere im Menü (K) unter „Muster“ die Debug-Nachrichten.");
			return;
		}
		wait = jitter(cfg.penaltyTicks);
	}

	/** Server meldet ausdruecklich während unseres Verkaufs: keine weiteren Auktionen moeglich. */
	private void markFull() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player != null && mc.screen instanceof AbstractContainerScreen<?>) mc.player.closeContainer();
		probing = false;
		listed = cfg.maxListings;
		steps.clear();
		phase = Phase.IDLE;
		idleTicks = 0;
		wait = jitter(cfg.penaltyTicks);
	}

	// ------------------------------------------------------------------ Nachrichten

	private boolean inMessage;

	public void onMessage(String text) {
		if (inMessage) return; // Schutz vor Endlosschleife (eigene Ausgaben lösen sonst wieder onMessage aus)
		if (text.contains("[AH Auto-Fill]")) return;
		inMessage = true;
		try {
			handleMessage(text);
		} finally {
			inMessage = false;
		}
	}

	private void handleMessage(String text) {
		if (!enabled && task == Task.NONE) return;
		lastMsg = text.length() > 100 ? text.substring(0, 100) + "..." : text;
		if (cfg.debug) say("msg: " + (text.length() > 160 ? text.substring(0, 160) + "..." : text));

		// "zu schnell"/"voll" zählen nur, solange der Bot gerade selbst verkauft - sonst loesen
		// zufaellige Chat-Nachrichten falsche Zustaende aus.
		if (phase != Phase.IDLE && throttle != null && throttle.matcher(text).find()) {
			Minecraft mc = Minecraft.getInstance();
			steps.clear();
			if (phase == Phase.WAIT_SELL && mc.player != null && mc.screen instanceof AbstractContainerScreen<?>) {
				mc.player.closeContainer();
			}
			phase = Phase.IDLE;
			probing = false;
			wait = Math.max(wait, jitter(cfg.penaltyTicks));
			if (cfg.debug) say("Rate-Limit-Meldung erkannt, Pause.");
		} else if (phase == Phase.WAIT_SELL && full != null && full.matcher(text).find()) {
			markFull();
		} else if (enabled && sold != null && sold.matcher(text).find()) {
			if (listed > 0) listed--;
			idleTicks = 0;
		}
	}

	// ------------------------------------------------------------------ Hilfen

	private Boolean expectConfirm() {
		String m = cfg.confirmMode == null ? "auto" : cfg.confirmMode;
		return switch (m) {
			case "ein" -> Boolean.TRUE;
			case "aus" -> Boolean.FALSE;
			default -> confirmExpected;
		};
	}

	private boolean matches(ItemStack s) {
		if (s.isEmpty()) return false;
		// nur der Item-Typ zählt - bei Karten also jede Karte, egal welche Map-ID
		return BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals(cfg.itemId);
	}

	private int findSource(Inventory inv) {
		for (int i = 9; i < 36; i++) if (matches(inv.getItem(i))) return i;
		for (int i = 1; i < 9; i++) if (matches(inv.getItem(i))) return i;
		return -1;
	}

	/** Inventar-Index (0-8 Hotbar, 9-35 Rucksack) -> Slot-ID im Spieler-Container. */
	private static int slotId(int invIndex) {
		return invIndex < 9 ? invIndex + 36 : invIndex;
	}

	private void queueClick(int containerId, int slot, int button, ClickType type) {
		steps.add(() -> {
			Minecraft m = Minecraft.getInstance();
			if (m.player != null && m.gameMode != null) {
				m.gameMode.handleInventoryMouseClick(containerId, slot, button, type, m.player);
			}
		});
	}

	/** Anzahl der Slots des Menüs ohne das Spieler-Inventar (36 Slots). */
	private static int guiSlotCount(AbstractContainerMenu menu) {
		return Math.max(0, menu.slots.size() - 36);
	}

	private int findConfirmSlot(AbstractContainerMenu menu) {
		int n = guiSlotCount(menu);
		if (n == 0) return -1;
		if (cfg.confirmSlot >= 0) return cfg.confirmSlot < n ? cfg.confirmSlot : -1;
		// 1. Durchgang: Name ist genau "Yes"/"Confirm"/...
		for (int i = 0; i < n; i++) {
			ItemStack st = menu.getSlot(i).getItem();
			if (st.isEmpty()) continue;
			String name = st.getHoverName().getString().trim().toLowerCase(Locale.ROOT);
			if (name.equals("yes") || name.equals("ja") || name.equals("ok") || name.equals("confirm")
				|| name.equals("accept") || name.equals("bestätigen")) return i;
		}
		// 2. Durchgang: Name enthält ein Bestätigen-Wort
		for (int i = 0; i < n; i++) {
			ItemStack st = menu.getSlot(i).getItem();
			if (st.isEmpty()) continue;
			String name = st.getHoverName().getString().toLowerCase(Locale.ROOT);
			if (name.contains("confirm") || name.contains("bestät") || name.contains("accept")
				|| name.startsWith("yes") || name.startsWith("ja ")) return i;
		}
		// 3. Durchgang: genau ein gruenes Item im Menü
		int found = -1, count = 0;
		for (int i = 0; i < n; i++) {
			ItemStack st = menu.getSlot(i).getItem();
			if (!st.isEmpty() && CONFIRM_ITEMS.contains(st.getItem())) {
				found = i;
				count++;
			}
		}
		return count == 1 ? found : -1;
	}

	private void dumpMenu(AbstractContainerMenu menu, String header) {
		Minecraft mc = Minecraft.getInstance();
		String title = mc.screen == null ? "?" : mc.screen.getTitle().getString();
		say(header + " (Titel: '" + title + "')");
		int n = Math.min(guiSlotCount(menu), 54);
		for (int i = 0; i < n; i++) {
			ItemStack st = menu.getSlot(i).getItem();
			if (st.isEmpty()) continue;
			String name = st.getHoverName().getString();
			String type = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
			if (name.isBlank() && type.endsWith("glass_pane")) continue;
			say("  Slot " + i + ": " + (name.isBlank() ? "(ohne Name)" : name) + " [" + type + "]");
		}
	}

	private int jitter(int base) {
		int extra = base * cfg.jitterPercent / 100;
		return Math.max(2, base + (extra > 0 ? RNG.nextInt(extra + 1) : 0));
	}

	private static boolean onDonutSmp(Minecraft mc) {
		ServerData sd = mc.getCurrentServer();
		return sd != null && sd.ip != null && sd.ip.toLowerCase(Locale.ROOT).contains("donut");
	}

	private static void say(String msg) {
		AhFillClient.chat("\u00a7b[AH Auto-Fill]\u00a7r " + msg);
	}
}
