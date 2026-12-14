package com.ahfill;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.regex.Pattern;

/**
 * Einstellungsmenü (Taste K oder /ahfill gui) im flachen, modernen Stil mit sechs Reitern.
 * Das Menü zeichnet sich komplett selbst (ohne Vanilla-Hintergrund/Blur), damit es dabei
 * keinen "Can only blur once per frame"-Absturz geben kann.
 */
public class AhFillScreen extends Screen {
	private static final int W = 440;
	private static final int H = 262;
	private static final int ROW = 26;
	// Page 0, 2 and 4 have 7 rows (0-6), others have 6
	private static final int ROWS_PAGE0 = 7;
	private static final int ROWS_PAGE2 = 7;
	private static final int ROWS_PAGE4 = 7;
	private static final int SIDE = 108;
	private static final int PAGES = 6;
	private static final int TAB_H = 22;
	private static final int TAB_STEP = 24;

	private static final int ACCENT = 0xFFFFC94D;
	private static final int PANEL = 0xFF14141C;
	private static final int PANEL_SIDE = 0xFF0F0F15;
	private static final int ROW_BG = 0x0FFFFFFF;
	private static final int COL_TEXT = 0xFFE8E8EE;
	private static final int COL_DIM = 0xFF8C8C9A;
	private static final int COL_OK = 0xFF58E07C;
	private static final int COL_BAD = 0xFFFF6B6B;

	private enum Style { NAV, DEFAULT, PRIMARY, TOGGLE }

	/** Flacher Button im modernen Stil (zeichnet sich selbst). */
	private static final class FlatButton extends Button {
		private final Style style;
		boolean selected;
		boolean on;
		int color = 0xFF3A6BFF;

		FlatButton(int x, int y, int w, int h, Component msg, Style style, Button.OnPress press) {
			super(x, y, w, h, msg, b -> {
				try {
					press.onPress(b);
				} catch (Throwable t) {
					AhFillClient.report("Menü-Knopf", t);
				}
			}, DEFAULT_NARRATION);
			this.style = style;
		}

		@Override
		public void renderContents(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
			Font font = Minecraft.getInstance().font;
			int x = getX(), y = getY(), w = getWidth(), h = getHeight();
			boolean hover = this.active && isHovered();
			int ty = y + (h - 8) / 2;

			switch (style) {
				case NAV -> {
					int bg = selected ? 0xFF22222E : (hover ? 0xFF1A1A24 : 0x00000000);
					if ((bg >>> 24) != 0) g.fill(x, y, x + w, y + h, bg);
					if (selected) g.fill(x, y + 3, x + 3, y + h - 3, ACCENT);
					g.drawString(font, getMessage(), x + 12, ty, selected ? 0xFFFFFFFF : 0xFFB0B0BE);
				}
				case PRIMARY -> {
					int bg = hover ? lighten(color) : color;
					g.fill(x, y, x + w, y + h, bg);
					g.drawCenteredString(font, getMessage(), x + w / 2, ty, 0xFFFFFFFF);
				}
				case TOGGLE -> {
					int tw = 34, th = 16;
					int tx = x, tyy = y + (h - th) / 2;
					g.fill(tx, tyy, tx + tw, tyy + th, on ? 0xFF2E9E57 : (hover ? 0xFF454556 : 0xFF383846));
					int knob = th - 4;
					int kx = on ? tx + tw - knob - 2 : tx + 2;
					g.fill(kx, tyy + 2, kx + knob, tyy + 2 + knob, 0xFFFFFFFF);
					g.drawString(font, on ? "An" : "Aus", tx + tw + 8, ty, on ? COL_OK : COL_DIM);
				}
				default -> {
					int bg = !this.active ? 0xFF1A1A22 : (hover ? 0xFF3A3A4E : 0xFF2A2A3A);
					g.fill(x, y, x + w, y + h, bg);
					g.fill(x, y + h - 1, x + w, y + h, hover ? ACCENT : 0xFF3C3C50);
					g.drawCenteredString(font, getMessage(), x + w / 2, ty, this.active ? 0xFFFFFFFF : 0xFF6E6E7A);
				}
			}
		}

		private static int lighten(int c) {
			int r = Math.min(255, ((c >> 16) & 0xFF) + 28);
			int gr = Math.min(255, ((c >> 8) & 0xFF) + 28);
			int b = Math.min(255, (c & 0xFF) + 28);
			return 0xFF000000 | (r << 16) | (gr << 8) | b;
		}
	}

	private record Input(int page, EditBox box, int x, int y, int w) { }

	private final AhFiller filler;
	private final AhFillConfig cfg;

	private final List<List<AbstractWidget>> pages = new ArrayList<>();
	private final List<Input> inputs = new ArrayList<>();
	private final List<AbstractWidget> chrome = new ArrayList<>();
	private final List<Runnable> appliers = new ArrayList<>();
	private final FlatButton[] nav = new FlatButton[PAGES];
	private final String[][] labels = new String[PAGES][7];
	private final String[] hints = new String[PAGES];
	private int page = 0;
	private int x0, y0, contentX, contentW, cx, cw;

	private EditBox price, sold, full, throttle;
	private String itemId;
	private String status = "";
	private int statusColor = COL_BAD;
	private boolean closing;

	public AhFillScreen(AhFiller filler, AhFillConfig cfg) {
		super(Component.literal("AH Auto-Fill"));
		this.filler = filler;
		this.cfg = cfg;
		this.itemId = cfg.itemId;
	}

	private int ry(int row) {
		return y0 + 42 + row * ROW;
	}

	// ------------------------------------------------------------------ Aufbau

	private <T extends AbstractWidget> T add(int p, T w) {
		addWidget(w);
		pages.get(p).add(w);
		return w;
	}

	private FlatButton btn(int p, int x, int y, int w, String text, Style style, Button.OnPress press) {
		return add(p, new FlatButton(x, y, w, 20, Component.literal(text), style, press));
	}

	private EditBox input(int p, int x, int y, int w, String value, int maxLen, String hint) {
		EditBox b = new EditBox(this.font, x + 7, y, w - 14, 20, Component.literal(""));
		b.setBordered(false);
		b.setMaxLength(maxLen);
		b.setValue(value);
		if (hint != null) b.setHint(Component.literal(hint).withStyle(ChatFormatting.DARK_GRAY));
		add(p, b);
		inputs.add(new Input(p, b, x, y, w));
		return b;
	}

	private void label(int p, int row, String text) {
		labels[p][row] = text;
	}

	private EditBox numInput(int p, int row, String lbl, int value, int min, int max, IntConsumer set) {
		label(p, row, lbl);
		EditBox b = input(p, cx, ry(row), cw, String.valueOf(value), 6, null);
		appliers.add(() -> set.accept(num(b, min, max, value)));
		return b;
	}

	private EditBox strInput(int p, int row, String lbl, String value, int maxLen, String hint, Consumer<String> set) {
		label(p, row, lbl);
		EditBox b = input(p, cx, ry(row), cw, value, maxLen, hint);
		appliers.add(() -> set.accept(b.getValue().trim()));
		return b;
	}

	private FlatButton toggle(int p, int row, String lbl, boolean initial, Consumer<Boolean> set) {
		label(p, row, lbl);
		FlatButton t = btn(p, cx, ry(row), cw, "", Style.TOGGLE, b -> ((FlatButton) b).on = !((FlatButton) b).on);
		t.on = initial;
		appliers.add(() -> set.accept(t.on));
		return t;
	}

	private FlatButton cycle(int p, int row, String lbl, String[] values, String[] names, String current, Consumer<String> set) {
		label(p, row, lbl);
		int[] idx = {Math.max(0, Arrays.asList(values).indexOf(current))};
		FlatButton c = btn(p, cx, ry(row), cw, names[idx[0]], Style.DEFAULT, b -> {
			idx[0] = (idx[0] + 1) % values.length;
			b.setMessage(Component.literal(names[idx[0]]));
		});
		appliers.add(() -> set.accept(values[idx[0]]));
		return c;
	}

	@Override
	protected void init() {
		try {
			buildUi();
		} catch (Throwable t) {
			AhFillClient.report("Menü aufbauen", t);
			closeSafely();
		}
	}

	private void buildUi() {
		x0 = (this.width - W) / 2;
		y0 = Math.max(2, (this.height - H) / 2);
		contentX = x0 + SIDE + 14;
		contentW = W - SIDE - 28;
		cx = contentX + 150;
		cw = contentW - 150;

		pages.clear();
		inputs.clear();
		chrome.clear();
		appliers.clear();
		for (int i = 0; i < PAGES; i++) {
			pages.add(new ArrayList<>());
			Arrays.fill(labels[i], null);
			hints[i] = null;
		}

		// Seitenleiste
		String[] names = {"Allgemein", "Tempo", "Nachlegen", "Server", "Kompatibel", "Muster"};
		for (int i = 0; i < PAGES; i++) {
			final int idx = i;
			nav[i] = new FlatButton(x0 + 6, y0 + 40 + i * TAB_STEP, SIDE - 12, TAB_H, Component.literal(names[i]), Style.NAV,
				b -> showPage(idx));
			addWidget(nav[i]);
			chrome.add(nav[i]);
		}

		// ---- 0: Allgemein
		btn(0, cx, ry(0), cw, "Aus Hand übernehmen", Style.DEFAULT, b -> {
			Minecraft mc = Minecraft.getInstance();
			ItemStack hand = mc.player == null ? ItemStack.EMPTY : mc.player.getMainHandItem();
			if (hand.isEmpty()) {
				setStatus("Halte das Item in der Hand.", false);
				return;
			}
			itemId = BuiltInRegistries.ITEM.getKey(hand.getItem()).toString();
			setStatus("Item übernommen. Es gilt für alle Items dieses Typs.", true);
		});
		price = strInput(0, 1, "Preis (/ah sell)", cfg.price, 24, "z. B. 5000, 2.5k, 1m", v -> cfg.price = v);
		toggle(0, 2, "Ganzer Stack", cfg.stackMode, v -> cfg.stackMode = v);
		numInput(0, 3, "Menge pro Auktion", cfg.amount, 1, 64, v -> cfg.amount = v);
		numInput(0, 4, "Max. Auktionen", cfg.maxListings, 1, 100, v -> cfg.maxListings = v);
		numInput(0, 5, "Hotbar-Slot (1 bis 9)", cfg.hotbarSlot, 1, 9, v -> cfg.hotbarSlot = v);
		btn(0, cx, ry(6), cw, "Bot komplett zurücksetzen", Style.DEFAULT, b -> {
			if (!apply()) return;
			filler.reset();
			setStatus("Bot vollständig zurückgesetzt.", true);
		});
		hints[0] = "Die Menge gilt nur, wenn „Ganzer Stack“ aus ist. Reset setzt Zähler, Status & Sync zurück.";

		// ---- 1: Tempo
		numInput(1, 0, "Abstand /ah sell (ms)", cfg.commandDelayTicks * 50, 1000, 120000, v -> cfg.commandDelayTicks = Math.max(20, v / 50));
		numInput(1, 1, "Klick-Pause (Ticks)", cfg.stepDelayTicks, 2, 60, v -> cfg.stepDelayTicks = v);
		numInput(1, 2, "Zufall (%)", cfg.jitterPercent, 0, 300, v -> cfg.jitterPercent = v);
		numInput(1, 3, "Pause nach Warnung (T)", cfg.penaltyTicks, 20, 2400, v -> cfg.penaltyTicks = v);
		numInput(1, 4, "Warten auf Verkauf (T)", cfg.sellTimeoutTicks, 20, 400, v -> cfg.sellTimeoutTicks = v);
		numInput(1, 5, "Nachzählen alle (s)", cfg.probeSeconds, 0, 3600, v -> cfg.probeSeconds = v);
		hints[1] = "20 Ticks = 1 Sekunde. Der Zufall wird auf jede Pause addiert.";

		// ---- 2: Nachlegen
		cycle(2, 0, "Nachlege-Modus",
			new String[] {"auto", "sync", "test", "meldung"},
			new String[] {"Automatisch", "AH-Menü zählen", "Verkaufstest", "Nur Meldung"},
			cfg.refillMode == null ? "auto" : cfg.refillMode, v -> cfg.refillMode = v);
		toggle(2, 1, "Beim Start AH zählen", cfg.syncOnStart, v -> cfg.syncOnStart = v);
		toggle(2, 2, "Beim Start /settings", cfg.checkSettingsOnStart, v -> cfg.checkSettingsOnStart = v);
		toggle(2, 3, "Stopp ohne Items", cfg.stopWhenEmpty, v -> cfg.stopWhenEmpty = v);
		numInput(2, 4, "Max. Fehlversuche (0=aus)", cfg.maxFailures, 0, 20, v -> cfg.maxFailures = v);
		toggle(2, 5, "Status in Actionbar", cfg.showActionBar, v -> cfg.showActionBar = v);
		toggle(2, 6, "AH überwachen wenn AUS", cfg.monitorWhenOff, v -> { cfg.monitorWhenOff = v; if (!v) filler.stop(null); });
		hints[2] = "„Nur Meldung“ legt nur nach, wenn der Server einen Verkauf meldet. AH-Monitor zählt Verkäufe auch bei AUS herunter (z. B. „You earned 40k“ = 2 × 20k).";

		// ---- 3: Server
		btn(3, contentX, ry(0), contentW, "DonutSMP-Einstellungen prüfen (/settings)", Style.DEFAULT, b -> {
			if (!apply()) return;
			filler.requestSettingsCheck();
			onClose();
		});
		cycle(3, 1, "Bestätigungsfenster",
			new String[] {"auto", "ein", "aus"},
			new String[] {"Automatisch", "Immer erwartet", "Nie erwartet"},
			cfg.confirmMode == null ? "auto" : cfg.confirmMode, v -> cfg.confirmMode = v);
		numInput(3, 2, "Ja-Button (Slot, -1 = auto)", cfg.confirmSlot, -1, 53, v -> cfg.confirmSlot = v);
		toggle(3, 3, "AH-Menü zum Zählen", cfg.useAhSync, v -> cfg.useAhSync = v);
		strInput(3, 4, "Item für freien Platz", cfg.freeSlotItem, 64, "minecraft:gray_stained_glass_pane", v -> {
			if (!v.isEmpty()) cfg.freeSlotItem = v;
		});
		btn(3, contentX, ry(5), contentW, "AH kalibrieren (alle Auktionen müssen leer sein)", Style.DEFAULT, b -> {
			if (!apply()) return;
			filler.requestCalibrate();
			onClose();
		});

		// ---- 4: Kompatibel
		toggle(4, 0, "Inventar schließen", cfg.closeInventoryAfterFill, v -> cfg.closeInventoryAfterFill = v);
		toggle(4, 1, "Arm schwingen vor Verkauf", cfg.swingBeforeSell, v -> cfg.swingBeforeSell = v);
		toggle(4, 2, "Nur auf DonutSMP", cfg.onlyOnDonutSmp, v -> cfg.onlyOnDonutSmp = v);
		toggle(4, 3, "Debug-Nachrichten", cfg.debug, v -> cfg.debug = v);
		btn(4, contentX, ry(4), contentW, "Test: Item in den Slot legen (ohne Verkauf)", Style.DEFAULT, b -> {
			if (!apply()) return;
			filler.prepare();
			onClose();
		});
		btn(4, contentX, ry(5), contentW, "Test: /ah sell mit dem Item in der Hand", Style.DEFAULT, b -> {
			if (!apply()) return;
			filler.testSell();
			onClose();
		});
		btn(4, contentX, ry(6), contentW, "Bot komplett zurücksetzen (Zähler, Status, Sync)", Style.DEFAULT, b -> {
			if (!apply()) return;
			filler.reset();
			setStatus("Bot vollständig zurückgesetzt.", true);
		});
		hints[4] = "Klappt das Verkaufen erst nach einem Rejoin: beide ersten Optionen AN lassen. Reset setzt Zähler & Sync zurück.";

		// ---- 5: Muster
		label(5, 0, "Verkauft");
		sold = input(5, contentX + 80, ry(0), contentW - 80, cfg.soldPattern, 256, null);
		appliers.add(() -> cfg.soldPattern = sold.getValue());
		label(5, 1, "Voll");
		full = input(5, contentX + 80, ry(1), contentW - 80, cfg.fullPattern, 256, null);
		appliers.add(() -> cfg.fullPattern = full.getValue());
		label(5, 2, "Zu schnell");
		throttle = input(5, contentX + 80, ry(2), contentW - 80, cfg.throttlePattern, 256, null);
		appliers.add(() -> cfg.throttlePattern = throttle.getValue());
		btn(5, contentX, ry(3), contentW, "Standardmuster einsetzen", Style.DEFAULT, b -> {
			sold.setValue(AhFillConfig.DEF_SOLD);
			full.setValue(AhFillConfig.DEF_FULL);
			throttle.setValue(AhFillConfig.DEF_THROTTLE);
			setStatus("Standardmuster eingesetzt. Zum Übernehmen noch speichern.", true);
		});
		toggle(5, 4, "Boden-Items aufheben", cfg.pickupGroundItems, v -> cfg.pickupGroundItems = v);
		hints[5] = "Mit Debug siehst du alle Servernachrichten. „You earned 40k“ bei 20k Preis = 2 Verkäufe. Boden-Items gehen ins Inventar, dann Weiterverkauf.";

		// ---- Fuß (immer sichtbar)
		int fy = y0 + H - 32;
		int bw = (contentW - 8) / 3;
		FlatButton start = new FlatButton(contentX, fy, bw, 22,
			Component.literal(filler.isEnabled() ? "Bot stoppen" : "Bot starten"), Style.PRIMARY, b -> {
				if (!apply()) return;
				filler.toggle(Minecraft.getInstance());
				onClose();
			});
		start.color = filler.isEnabled() ? 0xFFC0453F : 0xFF2E9E57;
		addWidget(start);
		chrome.add(start);
		FlatButton save = new FlatButton(contentX + bw + 4, fy, bw, 22, Component.literal("Speichern"), Style.DEFAULT, b -> {
			if (apply()) onClose();
		});
		addWidget(save);
		chrome.add(save);
		FlatButton cancel = new FlatButton(contentX + 2 * (bw + 4), fy, bw, 22, Component.literal("Abbrechen"),
			Style.DEFAULT, b -> onClose());
		addWidget(cancel);
		chrome.add(cancel);

		showPage(page);
	}

	private void showPage(int p) {
		page = p;
		setFocused(null);
		for (int i = 0; i < pages.size(); i++) {
			for (AbstractWidget w : pages.get(i)) {
				w.visible = i == p;
				w.active = i == p;
			}
			nav[i].selected = i == p;
		}
	}

	private void setStatus(String s, boolean ok) {
		status = s;
		statusColor = ok ? COL_OK : COL_BAD;
	}

	private static int num(EditBox b, int min, int max, int fallback) {
		try {
			int v = Integer.parseInt(b.getValue().trim());
			return Math.max(min, Math.min(max, v));
		} catch (NumberFormatException e) {
			return fallback;
		}
	}

	private static boolean validRegex(String r) {
		try {
			Pattern.compile(r);
			return true;
		} catch (Exception e) {
			return false;
		}
	}

	/** Übernimmt alle Felder in die Konfiguration. false = Eingabefehler (Fenster bleibt offen). */
	private boolean apply() {
		String pr = price.getValue().trim();
		if (!AhFillCommands.PRICE.matcher(pr).matches()) {
			showPage(0);
			setStatus("Ungültiger Preis. Beispiele: 5000, 2.5k, 1m", false);
			return false;
		}
		if (!validRegex(sold.getValue()) || !validRegex(full.getValue()) || !validRegex(throttle.getValue())) {
			showPage(5);
			setStatus("Eines der Muster ist kein gültiger regulärer Ausdruck.", false);
			return false;
		}
		for (Runnable r : appliers) r.run();
		cfg.itemId = itemId;
		cfg.save();
		filler.recompile();
		filler.setListed(filler.getListed());
		return true;
	}

	// ------------------------------------------------------------------ Zeichnen

	/** Schließt das Menü beim nächsten Tick (nie mitten im Zeichnen). */
	private void closeSafely() {
		if (closing) return;
		closing = true;
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> {
			try {
				if (mc.screen == this) mc.setScreen(null);
			} catch (Throwable ignored) {
				// nichts weiter tun
			}
		});
	}

	@Override
	public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
		if (closing) return;
		try {
			draw(g, mouseX, mouseY, partialTick);
		} catch (Throwable t) {
			AhFillClient.report("Menü zeichnen", t);
			closeSafely();
		}
	}

	private void rowLabel(GuiGraphics g, String text, int row) {
		g.drawString(this.font, this.font.plainSubstrByWidth(text, 144), contentX + 4, ry(row) + 6, COL_TEXT);
	}

	private void draw(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
		// Hintergrund abdunkeln (bewusst ohne Vanilla-Blur)
		g.fill(0, 0, this.width, this.height, 0xB0090910);

		// Panel mit feinem Rand
		g.fill(x0 - 1, y0 - 1, x0 + W + 1, y0 + H + 1, 0xFF2A2A38);
		g.fill(x0, y0, x0 + W, y0 + H, PANEL);
		g.fill(x0, y0, x0 + SIDE, y0 + H, PANEL_SIDE);
		g.fill(x0 + SIDE, y0, x0 + SIDE + 1, y0 + H, 0xFF22222E);

		// Titel und Statusanzeige
		g.drawString(this.font, Component.literal("AH Auto-Fill").withStyle(ChatFormatting.BOLD), x0 + 12, y0 + 12, ACCENT);
		g.drawString(this.font, "Auktionshaus", x0 + 12, y0 + 24, COL_DIM);
		boolean on = filler.isEnabled();
		String st = on ? "Läuft" : "Aus";
		int tx = x0 + W - 14 - this.font.width(st);
		g.fill(tx - 12, y0 + 12, tx - 6, y0 + 18, on ? COL_OK : COL_BAD);
		g.drawString(this.font, st, tx, y0 + 11, on ? COL_OK : COL_DIM);
		String cnt = "Auktionen " + filler.getListed() + "/" + cfg.maxListings;
		g.drawString(this.font, cnt, x0 + W - 14 - this.font.width(cnt), y0 + 24, COL_DIM);
		g.fill(contentX - 4, y0 + 36, x0 + W - 10, y0 + 37, 0xFF22222E);

		// Zustandskarte in der Seitenleiste
		int sy = y0 + 40 + PAGES * TAB_STEP + 8;
		g.fill(x0 + 8, sy - 4, x0 + SIDE - 8, sy - 3, 0xFF22222E);
		g.drawString(this.font, "Belegt " + filler.getListed() + " von " + cfg.maxListings, x0 + 10, sy, COL_TEXT);
		int bx = x0 + 10, bw = SIDE - 20, by = sy + 12;
		g.fill(bx, by, bx + bw, by + 5, 0xFF0C0C12);
		int fillW = cfg.maxListings <= 0 ? 0 : bw * Math.min(filler.getListed(), cfg.maxListings) / cfg.maxListings;
		g.fill(bx, by, bx + fillW, by + 5, ACCENT);
		List<FormattedCharSequence> lines = this.font.split(Component.literal(filler.statusText()), SIDE - 20);
		for (int i = 0; i < Math.min(3, lines.size()); i++) {
			g.drawString(this.font, lines.get(i), x0 + 10, by + 10 + i * 10, COL_DIM);
		}

		// Zeilenhintergründe
		int rows = (page == 0) ? ROWS_PAGE0 : (page == 2 ? ROWS_PAGE2 : (page == 4 ? ROWS_PAGE4 : 6));
		for (int r = 0; r < rows; r++) {
			g.fill(contentX - 4, ry(r) - 3, x0 + W - 10, ry(r) + 23, ROW_BG);
		}

		// Eingabefelder (flach, mit Akzent bei Fokus)
		for (Input in : inputs) {
			if (in.page() != page) continue;
			g.fill(in.x(), in.y(), in.x() + in.w(), in.y() + 20, 0xFF0C0C12);
			g.fill(in.x(), in.y() + 19, in.x() + in.w(), in.y() + 20, in.box().isFocused() ? ACCENT : 0xFF34344A);
		}

		// Beschriftungen der aktuellen Seite
		int labelRows = (page == 0) ? ROWS_PAGE0 : (page == 2 ? ROWS_PAGE2 : (page == 4 ? ROWS_PAGE4 : 6));
		for (int r = 0; r < labelRows; r++) {
			String text = labels[page][r];
			if (page == 0 && r == 0) {
				String shortId = itemId.startsWith("minecraft:") ? itemId.substring(10) : itemId;
				text = "Item: " + shortId;
			}
			if (text != null) rowLabel(g, text, r);
		}

		// Widgets zeichnen: Seitenleiste, aktuelle Seite, Fußzeile
		for (AbstractWidget w : chrome) w.render(g, mouseX, mouseY, partialTick);
		for (AbstractWidget w : pages.get(page)) w.render(g, mouseX, mouseY, partialTick);

		// Trennlinie, Hinweis und Statuszeile
		g.fill(contentX - 4, y0 + H - 40, x0 + W - 10, y0 + H - 39, 0xFF22222E);
		String hint = hints[page];
		if (hint != null) {
			g.drawString(this.font, this.font.plainSubstrByWidth(hint, contentW), contentX + 4, y0 + H - 66, COL_DIM);
		}
		String line;
		int color;
		if (!status.isEmpty()) {
			line = status;
			color = statusColor;
		} else if (page == 3) {
			line = filler.confirmText() + (filler.getInfo().isEmpty() ? "" : " | " + filler.getInfo());
			color = COL_DIM;
		} else {
			line = filler.getInfo();
			color = COL_DIM;
		}
		if (!line.isEmpty()) {
			g.drawString(this.font, this.font.plainSubstrByWidth(line, contentW), contentX + 4, y0 + H - 53, color);
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
