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
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Einstellungsmenü (Taste K oder /ahfill gui) im flachen, modernen Stil.
 * Das Menü zeichnet sich komplett selbst (ohne Vanilla-Hintergrund/Blur), damit es dabei
 * keinen "Can only blur once per frame"-Absturz geben kann.
 */
public class AhFillScreen extends Screen {
	private static final int W = 430;
	private static final int H = 246;
	private static final int ROW = 26;
	private static final int SIDE = 104;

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
	private final FlatButton[] nav = new FlatButton[4];
	private int page = 0;
	private int x0, y0, contentX, contentW, cx, cw;

	private EditBox price, max, sellMs, stepTicks, jitter, penalty, probe, confirmSlot, freeItem, sold, full, throttle;
	private FlatButton modeBtn, confirmModeBtn, syncBtn, debugBtn, donutBtn;

	private boolean stack, debug, donutOnly, useSync;
	private String confirmMode;
	private String itemId;
	private String status = "";
	private int statusColor = COL_BAD;

	public AhFillScreen(AhFiller filler, AhFillConfig cfg) {
		super(Component.literal("AH Auto-Fill"));
		this.filler = filler;
		this.cfg = cfg;
		this.stack = cfg.stackMode;
		this.debug = cfg.debug;
		this.donutOnly = cfg.onlyOnDonutSmp;
		this.useSync = cfg.useAhSync;
		this.confirmMode = cfg.confirmMode == null ? "auto" : cfg.confirmMode;
		this.itemId = cfg.itemId;
	}

	private int ry(int row) {
		return y0 + 42 + row * ROW;
	}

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
		cx = contentX + 146;
		cw = contentW - 146;

		pages.clear();
		inputs.clear();
		chrome.clear();
		for (int i = 0; i < 4; i++) pages.add(new ArrayList<>());

		// Seitenleiste
		String[] names = {"Allgemein", "Tempo", "Server", "Muster"};
		for (int i = 0; i < 4; i++) {
			final int idx = i;
			nav[i] = new FlatButton(x0 + 8, y0 + 44 + i * 28, SIDE - 16, 24, Component.literal(names[i]), Style.NAV,
				b -> showPage(idx));
			addWidget(nav[i]);
			chrome.add(nav[i]);
		}

		// ---- Allgemein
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
		price = input(0, cx, ry(1), cw, cfg.price, 24, "z. B. 5000, 2.5k, 1m");
		modeBtn = btn(0, cx, ry(2), cw, modeText(), Style.DEFAULT, b -> {
			stack = !stack;
			b.setMessage(Component.literal(modeText()));
		});
		max = input(0, cx, ry(3), cw, String.valueOf(cfg.maxListings), 3, null);
		btn(0, cx, ry(4), (cw - 4) / 2, "AH zählen", Style.DEFAULT, b -> {
			if (!apply()) return;
			filler.requestSync();
			onClose();
		});
		btn(0, cx + (cw - 4) / 2 + 4, ry(4), (cw - 4) / 2, "Zähler auf 0", Style.DEFAULT, b -> {
			filler.setListed(0);
			setStatus("Zähler auf 0 gesetzt.", true);
		});

		// ---- Tempo
		sellMs = input(1, cx, ry(0), cw, String.valueOf(cfg.commandDelayTicks * 50), 6, null);
		stepTicks = input(1, cx, ry(1), cw, String.valueOf(cfg.stepDelayTicks), 3, null);
		jitter = input(1, cx, ry(2), cw, String.valueOf(cfg.jitterPercent), 3, null);
		penalty = input(1, cx, ry(3), cw, String.valueOf(cfg.penaltyTicks), 4, null);
		probe = input(1, cx, ry(4), cw, String.valueOf(cfg.probeSeconds), 4, null);

		// ---- Server
		btn(2, contentX, ry(0), contentW, "DonutSMP-Einstellungen prüfen (/settings)", Style.DEFAULT, b -> {
			if (!apply()) return;
			filler.requestSettingsCheck();
			onClose();
		});
		confirmModeBtn = btn(2, cx, ry(1), cw, confirmText(), Style.DEFAULT, b -> {
			confirmMode = switch (confirmMode) {
				case "auto" -> "ein";
				case "ein" -> "aus";
				default -> "auto";
			};
			b.setMessage(Component.literal(confirmText()));
		});
		confirmSlot = input(2, cx, ry(2), cw, String.valueOf(cfg.confirmSlot), 3, "-1 = automatisch");
		syncBtn = btn(2, cx, ry(3), cw, "", Style.TOGGLE, b -> {
			useSync = !useSync;
			syncBtn.on = useSync;
		});
		syncBtn.on = useSync;
		freeItem = input(2, cx, ry(4), cw, cfg.freeSlotItem, 64, "minecraft:gray_stained_glass_pane");
		btn(2, contentX, ry(5), contentW, "AH kalibrieren (alle Auktionen müssen leer sein)", Style.DEFAULT, b -> {
			if (!apply()) return;
			filler.requestCalibrate();
			onClose();
		});

		// ---- Muster
		debugBtn = btn(3, cx, ry(0), cw, "", Style.TOGGLE, b -> {
			debug = !debug;
			debugBtn.on = debug;
		});
		debugBtn.on = debug;
		donutBtn = btn(3, cx, ry(1), cw, "", Style.TOGGLE, b -> {
			donutOnly = !donutOnly;
			donutBtn.on = donutOnly;
		});
		donutBtn.on = donutOnly;
		sold = input(3, contentX + 78, ry(2), contentW - 78, cfg.soldPattern, 256, null);
		full = input(3, contentX + 78, ry(3), contentW - 78, cfg.fullPattern, 256, null);
		throttle = input(3, contentX + 78, ry(4), contentW - 78, cfg.throttlePattern, 256, null);
		btn(3, contentX, ry(5), contentW, "Standardmuster einsetzen", Style.DEFAULT, b -> {
			sold.setValue(AhFillConfig.DEF_SOLD);
			full.setValue(AhFillConfig.DEF_FULL);
			throttle.setValue(AhFillConfig.DEF_THROTTLE);
			setStatus("Standardmuster eingesetzt. Zum Übernehmen noch speichern.", true);
		});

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

	private String modeText() {
		return "Modus: " + (stack ? "ganzer Stack" : "einzeln");
	}

	private String confirmText() {
		return "Bestätigung: " + switch (confirmMode) {
			case "ein" -> "immer";
			case "aus" -> "nie";
			default -> "automatisch";
		};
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
			showPage(3);
			setStatus("Eines der Muster ist kein gültiger regulärer Ausdruck.", false);
			return false;
		}
		cfg.price = pr;
		cfg.itemId = itemId;
		cfg.stackMode = stack;
		cfg.debug = debug;
		cfg.onlyOnDonutSmp = donutOnly;
		cfg.useAhSync = useSync;
		cfg.confirmMode = confirmMode;
		cfg.maxListings = num(max, 1, 100, cfg.maxListings);
		cfg.commandDelayTicks = Math.max(20, num(sellMs, 1000, 120000, cfg.commandDelayTicks * 50) / 50);
		cfg.stepDelayTicks = num(stepTicks, 2, 60, cfg.stepDelayTicks);
		cfg.jitterPercent = num(jitter, 0, 300, cfg.jitterPercent);
		cfg.penaltyTicks = num(penalty, 20, 2400, cfg.penaltyTicks);
		cfg.probeSeconds = num(probe, 0, 3600, cfg.probeSeconds);
		cfg.confirmSlot = num(confirmSlot, -1, 53, cfg.confirmSlot);
		String fi = freeItem.getValue().trim();
		if (!fi.isEmpty()) cfg.freeSlotItem = fi;
		cfg.soldPattern = sold.getValue();
		cfg.fullPattern = full.getValue();
		cfg.throttlePattern = throttle.getValue();
		cfg.save();
		filler.recompile();
		filler.setListed(filler.getListed());
		return true;
	}

	// ------------------------------------------------------------------ Zeichnen

	private void label(GuiGraphics g, String text, int row) {
		g.drawString(this.font, this.font.plainSubstrByWidth(text, 140), contentX + 4, ry(row) + 6, COL_TEXT);
	}

	private boolean closing;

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

	private void draw(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
		// Hintergrund abdunkeln (bewusst ohne Vanilla-Blur)
		g.fill(0, 0, this.width, this.height, 0xB0090910);

		// Panel mit feinem Rand
		g.fill(x0 - 1, y0 - 1, x0 + W + 1, y0 + H + 1, 0xFF2A2A38);
		g.fill(x0, y0, x0 + W, y0 + H, PANEL);
		g.fill(x0, y0, x0 + SIDE, y0 + H, PANEL_SIDE);
		g.fill(x0 + SIDE, y0, x0 + SIDE + 1, y0 + H, 0xFF22222E);

		// Titel und Statusanzeige
		g.drawString(this.font, Component.literal("AH Auto-Fill").withStyle(ChatFormatting.BOLD), x0 + 14, y0 + 14, ACCENT);
		g.drawString(this.font, "Auktionshaus", x0 + 14, y0 + 26, COL_DIM);
		boolean on = filler.isEnabled();
		String st = on ? "Läuft" : "Aus";
		int tx = x0 + W - 14 - this.font.width(st);
		g.fill(tx - 12, y0 + 12, tx - 6, y0 + 18, on ? COL_OK : COL_BAD);
		g.drawString(this.font, st, tx, y0 + 11, on ? COL_OK : COL_DIM);
		g.drawString(this.font, "Auktionen " + filler.getListed() + "/" + cfg.maxListings,
			x0 + W - 14 - this.font.width("Auktionen " + filler.getListed() + "/" + cfg.maxListings), y0 + 24, COL_DIM);
		g.fill(contentX - 4, y0 + 36, x0 + W - 10, y0 + 37, 0xFF22222E);

		// Zeilenhintergründe
		for (int r = 0; r < 6; r++) {
			g.fill(contentX - 4, ry(r) - 3, x0 + W - 10, ry(r) + 23, ROW_BG);
		}

		// Eingabefelder (flach, mit Akzent bei Fokus)
		for (Input in : inputs) {
			if (in.page() != page) continue;
			g.fill(in.x(), in.y(), in.x() + in.w(), in.y() + 20, 0xFF0C0C12);
			g.fill(in.x(), in.y() + 19, in.x() + in.w(), in.y() + 20, in.box().isFocused() ? ACCENT : 0xFF34344A);
		}

		// Beschriftungen je Seite
		switch (page) {
			case 0 -> {
				String shortId = itemId.startsWith("minecraft:") ? itemId.substring(10) : itemId;
				label(g, "Item: " + shortId, 0);
				label(g, "Preis (/ah sell)", 1);
				label(g, "Verkaufsart", 2);
				label(g, "Max. Auktionen", 3);
				label(g, "Zählen", 4);
				// Statuskarte mit Fortschrittsbalken
				int bx = contentX + 4, bw = contentW - 8, by = ry(5) + 12;
				g.drawString(this.font, "Belegt: " + filler.getListed() + " von " + cfg.maxListings, bx, ry(5) + 1, COL_TEXT);
				g.fill(bx, by, bx + bw, by + 6, 0xFF0C0C12);
				int fillW = cfg.maxListings <= 0 ? 0 : bw * Math.min(filler.getListed(), cfg.maxListings) / cfg.maxListings;
				g.fill(bx, by, bx + fillW, by + 6, ACCENT);
			}
			case 1 -> {
				label(g, "Abstand /ah sell (ms)", 0);
				label(g, "Klick-Pause (Ticks)", 1);
				label(g, "Zufall (%)", 2);
				label(g, "Pause nach Warnung", 3);
				label(g, "Zählen wenn voll (s)", 4);
				g.drawString(this.font, "20 Ticks = 1 Sekunde. Der Zufall wird auf jede Pause addiert.",
					contentX + 4, ry(5) + 6, COL_DIM);
			}
			case 2 -> {
				label(g, "Bestätigungsfenster", 1);
				label(g, "Ja-Button (Slot)", 2);
				label(g, "Auktionen im AH zählen", 3);
				label(g, "Item für freien Platz", 4);
			}
			case 3 -> {
				label(g, "Debug-Nachrichten", 0);
				label(g, "Nur auf DonutSMP", 1);
				g.drawString(this.font, "Verkauft", contentX + 4, ry(2) + 6, COL_TEXT);
				g.drawString(this.font, "Voll", contentX + 4, ry(3) + 6, COL_TEXT);
				g.drawString(this.font, "Zu schnell", contentX + 4, ry(4) + 6, COL_TEXT);
			}
			default -> { }
		}

		// Widgets zeichnen: Seitenleiste, aktuelle Seite, Fußzeile
		for (AbstractWidget w : chrome) w.render(g, mouseX, mouseY, partialTick);
		for (AbstractWidget w : pages.get(page)) w.render(g, mouseX, mouseY, partialTick);

		// Trennlinie und Statuszeile
		g.fill(contentX - 4, y0 + H - 40, x0 + W - 10, y0 + H - 39, 0xFF22222E);
		int ty = y0 + H - 54;
		String line;
		int color;
		if (!status.isEmpty()) {
			line = status;
			color = statusColor;
		} else if (page == 2) {
			line = filler.confirmText() + (filler.getInfo().isEmpty() ? "" : " | " + filler.getInfo());
			color = COL_DIM;
		} else {
			line = filler.getInfo();
			color = COL_DIM;
		}
		if (!line.isEmpty()) {
			g.drawString(this.font, this.font.plainSubstrByWidth(line, contentW), contentX + 4, ty, color);
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
