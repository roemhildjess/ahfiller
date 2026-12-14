package com.ahfill;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Einstellungen, gespeichert in config/ahfill.json. Aenderungen im Menue (Taste K) oder per /ahfill ... */
public final class AhFillConfig {
	private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("ahfill.json");
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final int CURRENT_VERSION = 3;

	public static final String DEF_SOLD = "(?i)(you earned .{0,40}(auction|listing|ah)|bought your|purchased your|has been sold|was sold|wurde verkauft)";
	public static final String DEF_FULL = "(?i)((listing|auction)s? limit|max(imum)? (number of )?(listings|auctions)|too many (listings|auctions)|reached .{0,30}(listing|auction) limit)";
	public static final String DEF_THROTTLE = "(?i)(slow down|too fast|you are on cooldown|wait .{0,20}before)";

	public int configVersion = 0;

	/** Item-ID, die verkauft wird (bei Karten zählt jede Karte, egal welche Map-ID). */
	public String itemId = "minecraft:filled_map";
	/** true = ganzer Stack pro Auktion, false = "amount" Stück pro Auktion. */
	public boolean stackMode = false;
	/** Stückzahl pro Auktion, wenn stackMode aus ist (1 = einzeln). */
	public int amount = 1;
	/** Hotbar-Slot (1-9), in den der Bot das Item legt und von dem er verkauft. */
	public int hotbarSlot = 1;
	/** Preis, wie er hinter "/ah sell" steht (z.B. 5000, 2.5k, 1m). */
	public String price = "1000";
	/** Maximale Anzahl Auktionen (DonutSMP: 18). */
	public int maxListings = 18;

	/** Pause zwischen einzelnen Inventar-Aktionen (Ticks, 20 = 1 s). */
	public int stepDelayTicks = 6;
	/** Mindestabstand zwischen zwei /ah sell (Ticks). Niedriger = Kick-Risiko. */
	public int commandDelayTicks = 60;
	/** Zufaelliger Aufschlag auf alle Wartezeiten in Prozent. */
	public int jitterPercent = 50;
	/** Pause nach einer Warn-/Fehlermeldung des Servers (Ticks). */
	public int penaltyTicks = 240;
	/** So lange wartet der Bot auf das Ergebnis von /ah sell (Ticks). */
	public int sellTimeoutTicks = 100;
	/** Wenn "voll": alle X Sekunden im AH-Menue nachzaehlen (0 = aus). */
	public int probeSeconds = 60;

	/** Nachlege-Modus bei vollen Auktionen: "auto", "sync" (AH-Menü zählen), "test" (Verkauf probieren), "meldung" (nur bei Verkaufsmeldung). */
	public String refillMode = "auto";
	/** Beim Start die echten Auktionen im AH-Menü zählen. */
	public boolean syncOnStart = true;
	/** Bot ausschalten, wenn keine passenden Items mehr da sind (sonst warten). */
	public boolean stopWhenEmpty = true;
	/** Nach so vielen Fehlversuchen in Folge ausschalten (0 = nie). */
	public int maxFailures = 3;
	/** Status in der Actionbar anzeigen. */
	public boolean showActionBar = true;
	/** Nach dem Befüllen das Inventar "schließen" (wie beim echten Spieler). Behebt: erst nach Rejoin verkaufbar. */
	public boolean closeInventoryAfterFill = true;
	/** Vor /ah sell den Arm schwingen (wie ein Schlag in die Luft). */
	public boolean swingBeforeSell = true;

	/** Bestaetigungsfenster: "auto" (aus /settings erkennen), "ein" oder "aus". */
	public String confirmMode = "auto";
	/** Beim Start /settings auslesen (nur bei confirmMode = auto). */
	public boolean checkSettingsOnStart = true;
	/** Slot des Ja-Buttons im Bestaetigungsfenster (-1 = automatisch suchen). */
	public int confirmSlot = -1;

	/** Aktive Auktionen aus dem AH-Menue ("Your Items") zaehlen statt zu raten. */
	public boolean useAhSync = true;
	/** Item, das in "Your Items" einen freien Platz anzeigt. */
	public String freeSlotItem = "minecraft:gray_stained_glass_pane";
	/** Anzahl grauer Scheiben, die dort NICHT freie Plaetze sind (-1 = nicht kalibriert -> 0). */
	public int grayDecor = -1;
	/** Slot des "Your Items"-Buttons im /ah-Menue (-1 = automatisch suchen). */
	public int yourItemsSlot = -1;

	/** Bot laeuft nur, wenn die Server-Adresse "donut" enthaelt. */
	public boolean onlyOnDonutSmp = true;
	/** Zeigt alle Servernachrichten an, um die Muster unten einzustellen. */
	public boolean debug = false;
	/** AH weiter überwachen (Zähler bei Verkäufen senken), auch wenn der Bot AUS ist. Standard: an. */
	public boolean monitorWhenOff = true;
	/** Passende Items vom Boden aufheben und ins Inventar legen (nicht direkt in den Verkaufs-Slot). */
	public boolean pickupGroundItems = true;
	/** Max. Reichweite zum Aufheben von Boden-Items (Blöcke). */
	public double pickupRange = 4.5;

	/** Regex: Nachricht, wenn eine Auktion verkauft wurde. */
	public String soldPattern = DEF_SOLD;

	/**
	 * Parst einen Geldbetrag aus einer Verkaufs-/Earned-Meldung, z. B. "You earned $40k from the auction!" -> 40000.
	 * Unterstützt k/m/b-Suffixe, Kommas/Punkte als Tausendertrennzeichen oder Dezimalkomma, optional $ vor/nach der Zahl.
	 * Gibt -1 zurück, wenn keine Zahl gefunden wird.
	 */
	public static double parseAmount(String text) {
		if (text == null) return -1;
		java.util.regex.Matcher m = AMOUNT.matcher(text);
		if (!m.find()) return -1;
		String num = m.group(1).trim();
		// Dezimalkomma/-punkt erkennen: letztes Trennzeichen mit 1-2 Ziffern dahinter = Dezimalteil.
		// z.B. "2,5" -> 2.5 ; "40.000" / "40,000" (3 Ziffern) -> Tausender -> 40000 ; "1.234,56" -> 1234.56
		int lastDot = num.lastIndexOf('.');
		int lastComma = num.lastIndexOf(',');
		int lastSep = Math.max(lastDot, lastComma);
		String intPart = num;
		String fracPart = "";
		if (lastSep > 0) {
			String after = num.substring(lastSep + 1);
			if (!after.isEmpty() && after.length() <= 2 && after.chars().allMatch(Character::isDigit)) {
				intPart = num.substring(0, lastSep);
				fracPart = after;
			}
		}
		String digits = intPart.replaceAll("[^0-9]", "");
		if (digits.isEmpty()) return -1;
		try {
			double v = Double.parseDouble(fracPart.isEmpty() ? digits : digits + "." + fracPart);
			String suf = m.group(2);
			if (suf != null && !suf.isEmpty()) {
				switch (Character.toLowerCase(suf.charAt(0))) {
					case 'k' -> v *= 1_000;
					case 'm' -> v *= 1_000_000;
					case 'b' -> v *= 1_000_000_000;
					default -> { }
				}
			}
			return v;
		} catch (NumberFormatException e) {
			return -1;
		}
	}

	private static final java.util.regex.Pattern AMOUNT =
		java.util.regex.Pattern.compile("\\$?\\s*(\\d{1,3}(?:[.,\\s]\\d{3})+(?:[.,]\\d+)?|\\d+(?:[.,]\\d+)?)\\s*([kKmMbB])?(?:\\s*(?:dollars?|money|coins?))?");

	/** Parst cfg.price ("5000", "2.5k", "1m", "20k") in einen Zahlenwert. -1, wenn ungültig. */
	public static double parsePrice(String s) {
		if (s == null) return -1;
		String t = s.trim().toLowerCase(Locale.ROOT).replace("$", "").replace(" ", "");
		try {
			double mult = 1;
			if (t.endsWith("k")) { mult = 1_000; t = t.substring(0, t.length() - 1); }
			else if (t.endsWith("m")) { mult = 1_000_000; t = t.substring(0, t.length() - 1); }
			else if (t.endsWith("b")) { mult = 1_000_000_000; t = t.substring(0, t.length() - 1); }
			t = t.replace(',', '.');
			// Tausenderpunkte entfernen, falls danach 3 Ziffern stehen (z.B. "40.000" -> "40000")
			java.util.regex.Matcher tm = java.util.regex.Pattern.compile("(\\d)\\.(\\d{3})(?!\\d)").matcher(t);
			StringBuffer sb = new StringBuffer();
			while (tm.find()) tm.appendReplacement(sb, "$1$2");
			tm.appendTail(sb);
			return Double.parseDouble(sb.toString()) * mult;
		} catch (Exception e) {
			return -1;
		}
	}
	/** Regex: Nachricht, wenn keine weiteren Auktionen moeglich sind (nur waehrend eines Verkaufs beachtet). */
	public String fullPattern = DEF_FULL;
	/** Regex: Nachricht, wenn der Server "zu schnell" meldet (nur waehrend eines Verkaufs beachtet). */
	public String throttlePattern = DEF_THROTTLE;

	public static AhFillConfig load() {
		try {
			if (Files.exists(FILE)) {
				AhFillConfig c = GSON.fromJson(Files.readString(FILE), AhFillConfig.class);
				if (c != null) {
					if (c.configVersion < CURRENT_VERSION) {
						// v3: "You earned ..." als Verkaufs-Meldung ergänzen (nur wenn noch das alte Muster aktiv ist)
						if (c.soldPattern == null || c.soldPattern.equals("(?i)(bought your|purchased your|has been sold|was sold|wurde verkauft)")) {
							c.soldPattern = DEF_SOLD;
						}
						if (c.configVersion < 2) {
							c.fullPattern = DEF_FULL;
							c.throttlePattern = DEF_THROTTLE;
							c.probeSeconds = 60;
						}
						c.configVersion = CURRENT_VERSION;
						c.save();
					}
					return c;
				}
			}
		} catch (Exception e) {
			System.err.println("[AhFill] Konfig konnte nicht gelesen werden: " + e);
		}
		AhFillConfig c = new AhFillConfig();
		c.configVersion = CURRENT_VERSION;
		c.save();
		return c;
	}

	public void save() {
		try {
			Files.createDirectories(FILE.getParent());
			Files.writeString(FILE, GSON.toJson(this));
		} catch (IOException e) {
			System.err.println("[AhFill] Konfig konnte nicht gespeichert werden: " + e);
		}
	}
}
