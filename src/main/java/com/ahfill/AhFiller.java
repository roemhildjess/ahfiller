package com.ahfill;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.phys.AABB;

import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Ablauf des Bots (alles über Ticks, immer nur eine Aktion pro Wartezeit):
 *  - Beim Start: optional /settings lesen und im /ah-Menü unter "Your Items" die echten Auktionen zählen.
 *  - Danach: Item in den gewählten Hotbar-Slot legen, Inventar "schließen" (wie ein echter Spieler),
 *    Slot auswählen, Arm schwingen, "/ah sell <Preis>" senden, ggf. "Yes" klicken.
 *    Erfolg = der Hotbar-Slot ist danach leer. Das wiederholt sich, bis maxListings erreicht sind.
 *  - Ist alles voll, wird je nach Nachlege-Modus nachgezählt/getestet oder auf die Verkaufsmeldung gewartet.
 *  - Der Bot läuft auch weiter, wenn das Fenster den Fokus verliert (Pausenmenü), und hat einen
 *    Wächter, der ihn nach einem Hänger selbst wieder in Gang setzt.
 */
public final class AhFiller {
	private enum Phase { IDLE, STEPS, WAIT_SELL }
	private enum Task { NONE, SYNC, CALIBRATE, SETTINGS }

	private static final Random RNG = new Random();
	private static final int STUCK_LIMIT = 800; // Ticks (40 s) ohne Fortschritt
	private static final Set<Item> CONFIRM_ITEMS = Set.of(
		Items.LIME_STAINED_GLASS_PANE, Items.GREEN_STAINED_GLASS_PANE, Items.EMERALD_BLOCK,
		Items.LIME_CONCRETE, Items.GREEN_CONCRETE, Items.LIME_WOOL, Items.GREEN_WOOL);
	private static final Pattern WORD_OFF = Pattern.compile("\\b(disabled|off|deaktiviert|inaktiv|aus|false)\\b");
	private static final Pattern WORD_ON = Pattern.compile("\\b(enabled|on|aktiviert|aktiv|true)\\b");
	/** "You earned $40k from the auction" / "You earned 40,000 from selling ..." erkennen. */
	private static final Pattern EARNED = Pattern.compile("(?i)(you (earned|received|got)|verdient|erhalten).{0,60}(auction|listing|ah|sell|verkauf)");
	private static final Pattern COUNT_WORDS = Pattern.compile("(?i)(x\\s*(\\d+)|(\\d+)\\s*(x\\b|items?|auctions?|listings?|stück|auktionen))");

	private final AhFillConfig cfg;
	private final ArrayDeque<Runnable> steps = new ArrayDeque<>();
	private final ArrayDeque<Task> taskQueue = new ArrayDeque<>();

	private boolean enabled;
	private boolean prepareOnly;
	private boolean waitingForItems;
	private Phase phase = Phase.IDLE;
	private Task task = Task.NONE;
	private int taskStep, taskTicks, taskContainerId, taskSig;

	private int listed;
	private int wait;
	private int phaseTicks;
	private int idleTicks;
	private int statusTicks;
	private int stuckTicks;
	private int failures;
	private boolean probing;
	private boolean confirmClicked;
	private int confirmTick;
	private boolean menuDumped;

	private int syncFails;
	private boolean syncBroken;
	/** Ergebnis des /settings-Checks: true = Bestätigungsfenster erscheint, null = unbekannt. */
	private Boolean confirmExpected;
	/** Tick der letzten Verkaufs-Erkennung (gegen Doppelzählung derselben Meldung). */
	private long lastSoldTick;
	private String lastSoldText = "";
	private String info = "";
	private String lastMsg = "";
	private String lastCommand = "";

	private Pattern sold, full, throttle;
	private boolean inMessage;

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

	/** Kurzer Text, was der Bot gerade tut (für Menü und Actionbar). */
	public String statusText() {
		if (task != Task.NONE) {
			return switch (task) {
				case SETTINGS -> "Lese /settings";
				case CALIBRATE -> "Kalibriere AH";
				default -> "Zähle im AH-Menü";
			};
		}
		if (!enabled && !prepareOnly) {
			if (cfg.monitorWhenOff) return "Aus (AH wird überwacht: " + listed + "/" + cfg.maxListings + ")";
			return "Aus";
		}
		Minecraft mc = Minecraft.getInstance();
		if (phase != Phase.WAIT_SELL && !canAct(mc)) return "Pausiert (Menü offen)";
		return switch (phase) {
			case STEPS -> "Lege Item in Slot " + (hotbarIndex() + 1);
			case WAIT_SELL -> "Warte auf den Server";
			default -> idleText();
		};
	}

	private String idleText() {
		if (waitingForItems) return "Warte auf Items im Inventar";
		if (listed >= cfg.maxListings) {
			String mode = refillMode();
			if (mode.equals("meldung")) return "Alle belegt, warte auf Verkaufsmeldung";
			if (cfg.probeSeconds <= 0) return "Alle belegt";
			int left = Math.max(0, (cfg.probeSeconds * 20 - idleTicks) / 20);
			return "Alle belegt, prüfe in " + left + " s";
		}
		return "Bereit, lege nach";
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

	private int hotbarIndex() {
		return Math.max(0, Math.min(8, cfg.hotbarSlot - 1));
	}

	/** Container-Slot-ID des Ziel-Slots im Spieler-Inventar (36..44 = Hotbar). */
	private int targetSlotId() {
		return 36 + hotbarIndex();
	}

	private String refillMode() {
		return cfg.refillMode == null ? "auto" : cfg.refillMode;
	}

	/** Der Bot darf handeln, wenn kein Menü offen ist - oder nur das Pausenmenü (z. B. nach Alt-Tab). */
	private static boolean canAct(Minecraft mc) {
		return mc.screen == null || mc.screen instanceof PauseScreen;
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

	/** Sendet einen Befehl genau so, als hättest du ihn selbst im Chat getippt. */
	private void sendServerCommand(Minecraft mc, String command) {
		if (mc.getConnection() == null) return;
		lastCommand = "/" + command;
		mc.getConnection().sendCommand(command);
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

	/** Legt nur das Item in den Hotbar-Slot (ohne Verkauf), um das Befüllen zu testen. */
	public void prepare() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) return;
		if (phase != Phase.IDLE || task != Task.NONE) {
			say("Der Bot ist gerade beschäftigt.");
			return;
		}
		steps.clear();
		prepareOnly = true;
		if (!buildFill(mc, mc.player, false)) prepareOnly = false;
	}

	/** Notbremse nach einem internen Fehler: alles anhalten und aufräumen. */
	public void panic() {
		enabled = false;
		prepareOnly = false;
		steps.clear();
		taskQueue.clear();
		task = Task.NONE;
		phase = Phase.IDLE;
		probing = false;
		wait = 40;
	}

	/** Vollständiger Reset: setzt den Bot auf den Anfangszustand zurück (wie nach Start). */
	public void reset() {
		stop("Zurückgesetzt");
		listed = 0;
		failures = 0;
		idleTicks = 0;
		statusTicks = 0;
		stuckTicks = 0;
		confirmExpected = null;
		syncBroken = false;
		syncFails = 0;
		info = "";
		lastMsg = "";
		lastCommand = "";
		waitingForItems = false;
		probing = false;
		confirmClicked = false;
		menuDumped = false;
		taskQueue.clear();
		task = Task.NONE;
		phase = Phase.IDLE;
		wait = 10;
	}

	// ------------------------------------------------------------------ Start / Stop

	public void toggle(Minecraft mc) {
		if (enabled) {
			stop("AUS");
			return;
		}
		if (mc.player == null || mc.getConnection() == null) return;
		if (cfg.onlyOnDonutSmp && !onDonutSmp(mc)) {
			say("Nicht auf DonutSMP. (Im Menü unter „Kompatibel“ kannst du die Prüfung abschalten.)");
			return;
		}
		steps.clear();
		phase = Phase.IDLE;
		wait = 10;
		idleTicks = 0;
		stuckTicks = 0;
		probing = false;
		waitingForItems = false;
		failures = 0;
		statusTicks = 0;
		enabled = true;
		if (cfg.checkSettingsOnStart && "auto".equals(cfg.confirmMode) && confirmExpected == null) {
			queueTask(Task.SETTINGS);
		}
		if (cfg.useAhSync && cfg.syncOnStart && !syncBroken) {
			queueTask(Task.SYNC);
		}
		say("AN: " + (cfg.stackMode ? "ganzer Stack" : cfg.amount + " Stück") + ", Item " + cfg.itemId
			+ ", Preis " + cfg.price + ", Ziel " + cfg.maxListings + " Auktionen, Hotbar-Slot " + (hotbarIndex() + 1)
			+ (cfg.monitorWhenOff ? " (AH-Monitor bleibt auch bei AUS an)" : ""));
	}

	public void stop(String reason) {
		boolean was = enabled;
		enabled = false;
		prepareOnly = false;
		steps.clear();
		phase = Phase.IDLE;
		probing = false;
		if (reason != null && (was || !reason.equals("AUS"))) say(reason);
		if (was && cfg.monitorWhenOff) {
			say("Bot AUS – AH wird weiter überwacht (Verkäufe zählen runter). Zum Abstellen: Monitor in den Einstellungen abschalten.");
		}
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
		if (enabled && cfg.showActionBar && ++statusTicks >= 20) {
			statusTicks = 0;
			AhFillClient.chat("AH Auto-Fill: " + listed + "/" + cfg.maxListings + " | " + statusText(), true);
		}

		// Wächter: wenn nichts mehr vorangeht, wird der Bot selbst wieder zurückgesetzt
		boolean busy = phase != Phase.IDLE || task != Task.NONE || prepareOnly;
		if (busy && (canAct(mc) || mc.screen instanceof AbstractContainerScreen<?>)) {
			if (++stuckTicks > STUCK_LIMIT) {
				unstick(mc);
				return;
			}
		} else if (!busy) {
			stuckTicks = 0;
		}

		if (wait > 0) {
			wait--;
		}

		// Boden-Items aufheben (auch wenn der Verkaufs-Bot aus ist, wenn aktiviert)
		if (cfg.pickupGroundItems && task == Task.NONE && (enabled || cfg.monitorWhenOff)) {
			tryPickupGround(mc, p);
		}

		if (wait > 0) return;

		// Menü-Aufgaben haben Vorrang
		if (task == Task.NONE && !taskQueue.isEmpty() && canAct(mc) && phase == Phase.IDLE) {
			if (cfg.onlyOnDonutSmp && !onDonutSmp(mc)) {
				taskQueue.clear();
				say("Nicht auf DonutSMP. Aufgabe abgebrochen.");
				return;
			}
			task = taskQueue.poll();
			taskStep = 0;
			taskTicks = 0;
			stuckTicks = 0;
			say(task == Task.SETTINGS ? "Lese die DonutSMP-Einstellungen (/settings) ..."
				: task == Task.CALIBRATE ? "Kalibriere das AH-Menü ..." : "Zähle die Auktionen im AH-Menü ...");
		}
		if (task != Task.NONE) {
			taskTicks++;
			if (task == Task.SETTINGS) settingsTick(mc, p);
			else syncTick(mc, p);
			return;
		}

		if (!enabled && !prepareOnly) return;
		switch (phase) {
			case IDLE -> { if (enabled && canAct(mc)) idle(mc, p); }
			case STEPS -> { if (canAct(mc)) runStep(); }
			case WAIT_SELL -> waitSell(mc, p);
		}
	}

	private void unstick(Minecraft mc) {
		stuckTicks = 0;
		steps.clear();
		phase = Phase.IDLE;
		task = Task.NONE;
		prepareOnly = false;
		probing = false;
		if (mc.player != null && mc.screen instanceof AbstractContainerScreen<?>) mc.player.closeContainer();
		wait = jitter(cfg.penaltyTicks);
		say("Der Bot hing fest und wurde zurückgesetzt. Er macht gleich weiter.");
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
			dumpMenu(menu, "Keine Option für die Auktions-Bestätigung gefunden. Das Menü enthält:");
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
			if (taskTicks > 120) syncFail("AH-Menü ging nicht auf (Timeout)");
			return;
		}
		AbstractContainerMenu menu = acs.getMenu();

		if (taskStep == 1) {
			if (taskTicks < 10) return; // Mehr Zeit für Menü-Aufbau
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
			stuckTicks = 0;
			return;
		}

		// Schritt 2: warten, bis das "Your Items"-Menü da ist, dann zählen
		boolean changed = menu.containerId != taskContainerId || sig(menu) != taskSig;
		if (!changed) {
			if (taskTicks > 80) syncFail("Menü hat sich nach dem Klick nicht geändert (Timeout)");
			return;
		}
		if (taskTicks < 10) return; // Mehr Zeit für Inhaltsladung

		int n = guiSlotCount(menu);
		int gray = 0;
		for (int i = 0; i < n; i++) {
			ItemStack st = menu.getSlot(i).getItem();
			if (!st.isEmpty() && BuiltInRegistries.ITEM.getKey(st.getItem()).toString().equals(cfg.freeSlotItem)) gray++;
		}

		if (cfg.debug) {
			say("Debug: " + gray + " graue Scheiben gefunden, maxListings=" + cfg.maxListings + ", grayDecor=" + cfg.grayDecor);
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
		stuckTicks = 0;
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
			String mode = refillMode();
			idleTicks++;
			if (cfg.probeSeconds <= 0 || mode.equals("meldung") || idleTicks < cfg.probeSeconds * 20) return;
			idleTicks = 0;
			boolean canSync = cfg.useAhSync && !syncBroken;
			if (mode.equals("sync") || (mode.equals("auto") && canSync)) {
				if (canSync) queueTask(Task.SYNC); // im AH-Menü nachzählen, ob Platz frei wurde
				return;
			}
			probing = true; // Verkaufstest: einmal probieren, ob wieder Platz ist
		}
		buildFill(mc, p, true);
	}

	/**
	 * Plant die Schritte: Item in den Ziel-Slot legen (falls nötig), Inventar "schließen", Slot wählen,
	 * Arm schwingen und - bei withSell - /ah sell senden. Gibt false zurück, wenn nichts zu tun ist.
	 */
	private boolean buildFill(Minecraft mc, LocalPlayer p, boolean withSell) {
		Inventory inv = p.getInventory();
		int cid = p.inventoryMenu.containerId;
		int hb = hotbarIndex();
		int target = targetSlotId();
		ItemStack cur = inv.getItem(hb);
		boolean clicked = false;

		if (!cur.isEmpty()) {
			if (!matches(cur)) {
				stop("Hotbar-Slot " + (hb + 1) + " enthält ein anderes Item. Bitte leeren. Der Bot ist ausgeschaltet.");
				return false;
			}
			if (tooMany(cur)) {
				// Zu viele im Slot: zurück ins Inventar schieben und neu bewerten
				queueClick(cid, target, 0, ClickType.QUICK_MOVE);
				if (cfg.closeInventoryAfterFill) steps.add(this::closeInventoryPacket);
				steps.add(() -> {
					phase = Phase.IDLE;
					if (!enabled) prepareOnly = false;
				});
				phase = Phase.STEPS;
				return true;
			}
		} else {
			int src = findSource(inv, hb);
			if (src < 0) {
				noItems();
				return false;
			}
			waitingForItems = false;
			int sid = slotId(src);
			if (cfg.stackMode) {
				queueClick(cid, sid, hb, ClickType.SWAP); // Button = Hotbar-Slot-Nummer: Tausch mit dem Ziel-Slot
			} else {
				queueClick(cid, sid, 0, ClickType.PICKUP);                 // Stack aufnehmen
				for (int i = 0; i < Math.max(1, cfg.amount); i++) {
					queueClick(cid, target, 1, ClickType.PICKUP);          // Rechtsklick: genau 1 ablegen
				}
				queueClick(cid, sid, 0, ClickType.PICKUP);                 // Rest zurück
			}
			clicked = true;
		}

		// Wie ein echter Spieler: nach dem Verschieben das Inventar schließen
		if (clicked && cfg.closeInventoryAfterFill) steps.add(this::closeInventoryPacket);

		if (inv.getSelectedSlot() != hb) {
			steps.add(() -> {
				Minecraft m = Minecraft.getInstance();
				if (m.player != null) m.player.getInventory().setSelectedSlot(hb);
			});
		}
		if (withSell) {
			if (cfg.swingBeforeSell) {
				steps.add(() -> {
					Minecraft m = Minecraft.getInstance();
					if (m.player != null) m.player.swing(InteractionHand.MAIN_HAND);
				});
			}
			steps.add(() -> sendSell(mc));
		} else {
			steps.add(() -> say("Das Item liegt in Hotbar-Slot " + (hb + 1) + ". Du kannst jetzt /ah sell selbst testen."));
		}
		phase = Phase.STEPS;
		return true;
	}

	private void noItems() {
		// Erst schauen, ob passende Items auf dem Boden liegen und aufgehoben werden können
		Minecraft mc = Minecraft.getInstance();
		if (cfg.pickupGroundItems && mc.player != null && tryPickupGround(mc, mc.player)) {
			waitingForItems = false;
			wait = Math.max(wait, 20);
			return;
		}
		if (cfg.stopWhenEmpty) {
			stop("Keine passenden Items mehr im Inventar. Der Bot ist ausgeschaltet.");
		} else {
			waitingForItems = true;
			wait = 100; // in 5 Sekunden nochmal nachsehen
		}
	}

	/**
	 * Hebt passende Boden-Items auf. Sie landen normal im Inventar (Vanilla-Auto-Pickup beim Darüberlaufen
	 * bzw. per Rechtsklick/Befehl). Der Verkaufs-Slot wird NICHT direkt befüllt – das macht erst buildFill()
	 * aus dem Inventar heraus, sobald das Item im Inventar liegt.
	 * Gibt true zurück, wenn ein passendes Item in Reichweite gefunden (und ggf. angeklickt) wurde.
	 */
	private boolean tryPickupGround(Minecraft mc, LocalPlayer p) {
		if (p == null || mc.gameMode == null) return false;
		double range = cfg.pickupRange <= 0 ? 4.5 : cfg.pickupRange;
		// Vanilla-Pickup erfordert Nähe: Spieler muss nah dran sein. Wir klicken nur an, was er fast erreicht.
		AABB box = p.getBoundingBox().expand(range, range, range);
		ItemEntity nearest = null;
		double nearestDist = Double.MAX_VALUE;
		for (ItemEntity e : p.level().getEntitiesOfClass(ItemEntity.class, box)) {
			if (e.isRemoved() || !e.isAlive()) continue;
			if (!matches(e.getItem())) continue;
			double d = e.distanceToSqr(p);
			if (d < nearestDist) {
				nearestDist = d;
				nearest = e;
			}
		}
		if (nearest == null) return false;
		// Schon (fast) aufgesammelt oder im Inventar angekommen? Dann nichts klicken.
		if (nearestDist <= 4.0) {
			// Nah dran: Vanilla sammelt beim Darüberlaufen selbst ein. Nur Debug-Hinweis.
			if (cfg.debug) say("Passendes Item am Boden in Reichweite (" + nearest.getItem().getCount() + "x) – wird ins Inventar aufgenommen.");
			return true;
		}
		// Weiter weg: Rechtsklick-Interaction versuchen (manche Server erlauben Anklicken).
		// Schlägt das fehl, läuft der Spieler einfach hin und Vanilla hebt auf.
		try {
			InteractionResult r = mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, nearest.getOnPos());
			if (cfg.debug && r != null) say("Boden-Item angeklickt (Reichweite): " + r);
		} catch (Throwable ignored) {
			// Kein Anklicken möglich – Spieler muss selbst hinlaufen.
		}
		return true;
	}

	/** Teilt dem Server mit, dass das Spieler-Inventar zu ist (so, wie es der echte Client beim Schließen tut). */
	private void closeInventoryPacket() {
		Minecraft m = Minecraft.getInstance();
		if (m.player == null || m.getConnection() == null) return;
		m.getConnection().send(new ServerboundContainerClosePacket(m.player.inventoryMenu.containerId));
	}

	private boolean tooMany(ItemStack s) {
		return !cfg.stackMode && s.getCount() > Math.max(1, cfg.amount);
	}

	private void runStep() {
		Runnable r = steps.poll();
		if (r == null) {
			phase = Phase.IDLE;
			prepareOnly = false;
			return;
		}
		stuckTicks = 0;
		r.run();
		wait = jitter(cfg.stepDelayTicks);
	}

	private void sendSell(Minecraft mc) {
		LocalPlayer p = mc.player;
		if (p == null || mc.getConnection() == null) return;
		ItemStack st = p.getInventory().getItem(hotbarIndex());
		if (!matches(st)) {
			fail("Hotbar-Slot " + (hotbarIndex() + 1) + " ist leer, das Item konnte nicht dorthin gelegt werden");
			return;
		}
		if (tooMany(st)) {
			// Nie zu viele auf einmal verkaufen: zurücklegen und neu beginnen
			say("Zu viele Items im Slot (" + st.getCount() + "), lege sie zurück.");
			steps.clear();
			queueClick(p.inventoryMenu.containerId, targetSlotId(), 0, ClickType.QUICK_MOVE);
			if (cfg.closeInventoryAfterFill) steps.add(this::closeInventoryPacket);
			steps.add(() -> phase = Phase.IDLE);
			phase = Phase.STEPS;
			return;
		}
		lastMsg = "";
		sendServerCommand(mc, "ah sell " + cfg.price);
		phase = Phase.WAIT_SELL;
		phaseTicks = 0;
		stuckTicks = 0;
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
		if (p.getInventory().getItem(hotbarIndex()).isEmpty()) {
			if (confirmExpected == null && !confirmClicked) confirmExpected = Boolean.FALSE; // ging ohne Fenster
			success();
		} else if (phaseTicks > timeout) {
			fail("Item wurde nicht eingestellt");
		}
	}

	private void success() {
		failures = 0;
		if (probing) {
			listed = cfg.maxListings - 1; // es war Platz -> weiter füllen, bis eine "voll"-Meldung kommt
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
			+ " (" + failures + (cfg.maxFailures > 0 ? "/" + cfg.maxFailures : "") + ")");
		if (cfg.maxFailures > 0 && failures >= cfg.maxFailures) {
			stop(cfg.maxFailures + " Fehlversuche in Folge, der Bot ist ausgeschaltet. Aktiviere im Menü (K) unter „Kompatibel“ die Debug-Nachrichten.");
			return;
		}
		wait = jitter(cfg.penaltyTicks);
	}

	/** Server meldet ausdrücklich während unseres Verkaufs: keine weiteren Auktionen möglich. */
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
		// AH-Überwachung läuft auch bei AUS weiter (cfg.monitorWhenOff), sonst nur wenn Bot/Task aktiv
		boolean monitoring = enabled || task != Task.NONE || cfg.monitorWhenOff;
		if (!monitoring) return;
		lastMsg = text.length() > 100 ? text.substring(0, 100) + "..." : text;
		if (cfg.debug && (enabled || cfg.monitorWhenOff)) say((enabled ? "msg: " : "AH-Monitor: ") + (text.length() > 160 ? text.substring(0, 160) + "..." : text));

		// "zu schnell"/"voll" zählen nur, solange der Bot gerade selbst verkauft - sonst lösen
		// zufällige Chat-Nachrichten falsche Zustände aus.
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
		} else if (sold != null && sold.matcher(text).find()) {
			// Verkaufte Auktion(en) erkennen - funktioniert auch wenn Menü offen ist
			// und auch wenn der Bot AUS ist (cfg.monitorWhenOff): Zähler wird entsprechend gesenkt.
			// Bei "You earned $40k ..." mit Preis $20k sind das 2 verkaufte Auktionen (Betrag / Preis).
			// Doppelzählung vermeiden: gleiche Meldung innerhalb von 1 Sekunde nur einmal werten.
			long now = System.currentTimeMillis();
			if (text.equals(lastSoldText) && now - lastSoldTick < 1000) return;
			lastSoldText = text;
			lastSoldTick = now;
			int n = soldCountFromMessage(text);
			if (listed > 0) listed = Math.max(0, listed - n);
			idleTicks = 0;
			// nach einem Verkauf nicht erst bis zum nächsten Zähl-Intervall warten
			if (wait > 60) wait = 60;
			info = "Verkauf erkannt: " + n + " Auktion(en) weg, jetzt " + listed + "/" + cfg.maxListings;
			if (cfg.debug || !enabled) say(info);
		}
	}

	/**
	 * Ermittelt, wie viele Auktionen eine Verkaufs-Meldung bedeutet.
	 * 1) Explizite Anzahl im Text ("2 items", "x3", "2 auctions") hat Vorrang.
	 * 2) Sonst bei "You earned $XX" -> Betrag / cfg.price (gerundet, mind. 1).
	 * 3) Sonst 1 (klassische "bought your ..."-Meldung).
	 */
	private int soldCountFromMessage(String text) {
		// 1) Explizite Anzahl
		try {
			java.util.regex.Matcher cm = COUNT_WORDS.matcher(text);
			if (cm.find()) {
				String g = cm.group(2) != null ? cm.group(2) : cm.group(3);
				if (g != null) {
					int n = Integer.parseInt(g);
					if (n > 0 && n <= cfg.maxListings) return n;
				}
			}
		} catch (Exception ignored) { }
		// 2) Earned-Betrag / Preis
		boolean earned = EARNED.matcher(text).find();
		double amount = AhFillConfig.parseAmount(text);
		double price = AhFillConfig.parsePrice(cfg.price);
		if (earned && amount > 0 && price > 0) {
			int n = (int) Math.round(amount / price);
			if (n < 1) n = 1;
			if (n > cfg.maxListings) n = cfg.maxListings;
			if (cfg.debug) say("Earned " + (long) amount + " / Preis " + (long) price + " = " + n + " Verkauf(e)");
			return n;
		}
		// 3) Fallback: 1
		return 1;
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

	private int findSource(Inventory inv, int hb) {
		for (int i = 9; i < 36; i++) if (matches(inv.getItem(i))) return i;
		for (int i = 0; i < 9; i++) if (i != hb && matches(inv.getItem(i))) return i;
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
		// 3. Durchgang: genau ein grünes Item im Menü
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
