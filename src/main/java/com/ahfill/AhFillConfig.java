package com.ahfill;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Einstellungen, gespeichert in config/ahfill.json. Aenderungen im Menue (Taste K) oder per /ahfill ... */
public final class AhFillConfig {
	private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("ahfill.json");
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final int CURRENT_VERSION = 2;

	public static final String DEF_SOLD = "(?i)(bought your|purchased your|has been sold|was sold|wurde verkauft)";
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

	/** Regex: Nachricht, wenn eine Auktion verkauft wurde. */
	public String soldPattern = DEF_SOLD;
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
						// Alte, zu weit gefasste Muster ersetzen (sie loesten "18/18" von selbst aus)
						c.soldPattern = DEF_SOLD;
						c.fullPattern = DEF_FULL;
						c.throttlePattern = DEF_THROTTLE;
						c.probeSeconds = 60;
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
