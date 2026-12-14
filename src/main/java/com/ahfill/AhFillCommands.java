package com.ahfill;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.regex.Pattern;

/** Client-Befehle /ahfill ... - jeder Befehl ist gegen Fehler abgesichert. */
public final class AhFillCommands {
	static final Pattern PRICE = Pattern.compile("^\\d+(\\.\\d+)?[kKmMbB]?$");

	private static AhFiller f;
	private static AhFillConfig cfg;

	private AhFillCommands() {}

	private static LiteralArgumentBuilder<FabricClientCommandSource> lit(String name) {
		return ClientCommandManager.literal(name);
	}

	private static void msg(CommandContext<FabricClientCommandSource> c, String text) {
		AhFillClient.quiet(() -> c.getSource().sendFeedback(Component.literal("\u00a7b[AH Auto-Fill]\u00a7r " + text)));
	}

	/** Führt einen Befehl aus und fängt jeden Fehler ab, damit das Spiel nie abstürzt. */
	private static Command<FabricClientCommandSource> safe(String name, Command<FabricClientCommandSource> cmd) {
		return c -> {
			try {
				return cmd.run(c);
			} catch (Throwable t) {
				AhFillClient.report("Befehl " + name, t);
				return 0;
			}
		};
	}

	public static void register(CommandDispatcher<FabricClientCommandSource> d, AhFiller filler, AhFillConfig config) {
		f = filler;
		cfg = config;

		LiteralArgumentBuilder<FabricClientCommandSource> root = lit("ahfill");
		root.executes(safe("status", AhFillCommands::status));
		root.then(lit("status").executes(safe("status", AhFillCommands::status)));

		root.then(lit("gui").executes(safe("gui", c -> {
			AhFillClient.openGuiIn = 3; // erst nach dem Schließen des Chats öffnen
			return 1;
		})));
		root.then(lit("toggle").executes(safe("toggle", c -> {
			f.toggle(Minecraft.getInstance());
			return 1;
		})));

		root.then(lit("testsell").executes(safe("testsell", c -> {
			f.testSell();
			return 1;
		})));

		root.then(lit("prepare").executes(safe("prepare", c -> {
			f.prepare();
			return 1;
		})));

		root.then(lit("reset").executes(safe("reset", c -> {
			f.reset();
			msg(c, "Bot vollständig zurückgesetzt (Zähler, Status, Sync, Einstellungen).");
			return 1;
		})));
		root.then(intNode("slot", 1, 9, v -> cfg.hotbarSlot = v, "Hotbar-Slot"));
		root.then(intNode("amount", 1, 64, v -> cfg.amount = v, "Menge pro Auktion"));
		root.then(intNode("maxfails", 0, 20, v -> cfg.maxFailures = v, "Max. Fehlversuche in Folge (0 = nie ausschalten)"));
		root.then(lit("refill")
			.then(refillNode("auto", "automatisch (AH-Menü zählen, sonst Verkaufstest)"))
			.then(refillNode("sync", "AH-Menü zählen"))
			.then(refillNode("test", "Verkaufstest"))
			.then(refillNode("meldung", "nur bei Verkaufsmeldung")));
		root.then(toggleNode("closeinv", "Inventar nach dem Befüllen schließen", () -> cfg.closeInventoryAfterFill, v -> cfg.closeInventoryAfterFill = v));
		root.then(toggleNode("swing", "Arm vor dem Verkauf schwingen", () -> cfg.swingBeforeSell, v -> cfg.swingBeforeSell = v));
		root.then(toggleNode("stopwhenempty", "Ausschalten, wenn keine Items mehr da sind", () -> cfg.stopWhenEmpty, v -> cfg.stopWhenEmpty = v));
		root.then(toggleNode("actionbar", "Status in der Actionbar", () -> cfg.showActionBar, v -> cfg.showActionBar = v));
		root.then(toggleNode("syncstart", "Beim Start AH zählen", () -> cfg.syncOnStart, v -> cfg.syncOnStart = v));
		root.then(toggleNode("settingsstart", "Beim Start /settings lesen", () -> cfg.checkSettingsOnStart, v -> cfg.checkSettingsOnStart = v));

		// Preis
		root.then(lit("price").then(ClientCommandManager.argument("preis", StringArgumentType.greedyString())
			.executes(safe("price", c -> {
				String v = StringArgumentType.getString(c, "preis").trim();
				if (!PRICE.matcher(v).matches()) {
					msg(c, "Ungültiger Preis. Beispiele: 5000, 2.5k, 1m");
					return 0;
				}
				cfg.price = v;
				cfg.save();
				msg(c, "Preis: " + v + "  (Befehl: /ah sell " + v + ")");
				return 1;
			}))));

		// Item: aus der Hand oder per ID
		root.then(lit("item")
			.executes(safe("item", c -> {
				Minecraft mc = Minecraft.getInstance();
				ItemStack hand = mc.player == null ? ItemStack.EMPTY : mc.player.getMainHandItem();
				if (hand.isEmpty()) {
					msg(c, "Halte das Item in der Hand, das verkauft werden soll.");
					return 0;
				}
				cfg.itemId = BuiltInRegistries.ITEM.getKey(hand.getItem()).toString();
				cfg.save();
				msg(c, "Item: " + cfg.itemId + " (alle Items dieses Typs, bei Karten jede Map-ID)");
				return 1;
			}))
			.then(ClientCommandManager.argument("id", StringArgumentType.greedyString()).executes(safe("item", c -> {
				Identifier id = Identifier.tryParse(StringArgumentType.getString(c, "id").trim());
				if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
					msg(c, "Unbekanntes Item. Beispiel: /ahfill item minecraft:diamond");
					return 0;
				}
				cfg.itemId = id.toString();
				cfg.save();
				msg(c, "Item: " + cfg.itemId);
				return 1;
			}))));

		// Modus
		root.then(lit("mode")
			.then(lit("einzeln").executes(safe("mode", c -> {
				cfg.stackMode = false;
				cfg.save();
				msg(c, "Modus: einzeln (Menge pro Auktion: " + cfg.amount + ").");
				return 1;
			})))
			.then(lit("stack").executes(safe("mode", c -> {
				cfg.stackMode = true;
				cfg.save();
				msg(c, "Modus: ganzer Stack pro Auktion.");
				return 1;
			}))));

		// Zahlen-Einstellungen
		root.then(intNode("max", 1, 100, v -> cfg.maxListings = v, "Maximale Auktionen"));
		root.then(intNode("stepdelay", 2, 60, v -> cfg.stepDelayTicks = v, "Pause zwischen Inventar-Aktionen (Ticks)"));
		root.then(lit("delay").then(ClientCommandManager.argument("ms", IntegerArgumentType.integer(1000, 120000))
			.executes(safe("delay", c -> {
				int ms = IntegerArgumentType.getInteger(c, "ms");
				cfg.commandDelayTicks = Math.max(20, ms / 50);
				cfg.save();
				msg(c, "Abstand zwischen /ah sell: " + ms + " ms (plus Zufall bis +" + cfg.jitterPercent + " %)");
				return 1;
			}))));
		root.then(intNode("jitter", 0, 300, v -> cfg.jitterPercent = v, "Zufalls-Aufschlag (%)"));
		root.then(intNode("penalty", 20, 2400, v -> cfg.penaltyTicks = v, "Pause nach Fehler/Warnung (Ticks)"));
		root.then(intNode("probe", 0, 3600, v -> cfg.probeSeconds = v, "Nachzähl-Intervall bei vollen Auktionen (Sekunden, 0 = aus)"));
		root.then(lit("count").then(ClientCommandManager.argument("n", IntegerArgumentType.integer(0, 100))
			.executes(safe("count", c -> {
				f.setListed(IntegerArgumentType.getInteger(c, "n"));
				msg(c, "Aktive Auktionen gesetzt auf " + f.getListed() + "/" + cfg.maxListings);
				return 1;
			}))));

		// Bestätigungsfenster
		root.then(lit("confirmslot")
			.then(lit("auto").executes(safe("confirmslot", c -> {
				cfg.confirmSlot = -1;
				cfg.save();
				msg(c, "Der Bestätigen-Button wird automatisch gesucht.");
				return 1;
			})))
			.then(ClientCommandManager.argument("slot", IntegerArgumentType.integer(0, 53))
				.executes(safe("confirmslot", c -> {
					cfg.confirmSlot = IntegerArgumentType.getInteger(c, "slot");
					cfg.save();
					msg(c, "Bestätigen-Slot: " + cfg.confirmSlot + " (Zählung ab 0, links oben).");
					return 1;
				}))));
		root.then(lit("confirm")
			.then(confirmNode("auto", "automatisch (aus /settings und Beobachtung)"))
			.then(confirmNode("ein", "immer erwartet"))
			.then(confirmNode("aus", "nie erwartet")));

		// AH-Menü / Server-Einstellungen
		root.then(lit("sync").executes(safe("sync", c -> {
			f.requestSync();
			msg(c, "Zähle die Auktionen im AH-Menü („Your Items“) ...");
			return 1;
		})));
		root.then(lit("calibrate").executes(safe("calibrate", c -> {
			f.requestCalibrate();
			msg(c, "Kalibriere (alle Auktionsplätze müssen leer sein) ...");
			return 1;
		})));
		root.then(lit("checksettings").executes(safe("checksettings", c -> {
			f.requestSettingsCheck();
			msg(c, "Lese die DonutSMP-Einstellungen (/settings) ...");
			return 1;
		})));
		root.then(lit("usesync").executes(safe("usesync", c -> {
			cfg.useAhSync = !cfg.useAhSync;
			cfg.save();
			msg(c, "Zählen im AH-Menü: " + (cfg.useAhSync ? "AN" : "AUS"));
			return 1;
		})));
		root.then(intNode("youritemsslot", -1, 53, v -> cfg.yourItemsSlot = v, "Slot des „Your Items“-Buttons (-1 = automatisch)"));

		// Muster für Servernachrichten
		root.then(lit("pattern")
			.then(patternNode("sold", v -> cfg.soldPattern = v))
			.then(patternNode("full", v -> cfg.fullPattern = v))
			.then(patternNode("throttle", v -> cfg.throttlePattern = v)));

		// Schalter
		root.then(lit("debug").executes(safe("debug", c -> {
			cfg.debug = !cfg.debug;
			cfg.save();
			msg(c, "Debug: " + (cfg.debug ? "AN (zeigt Servernachrichten, Bot + AH-Monitor)" : "AUS"));
			return 1;
		})));
		root.then(lit("monitor").executes(safe("monitor", c -> {
			cfg.monitorWhenOff = !cfg.monitorWhenOff;
			cfg.save();
			msg(c, "AH überwachen wenn Bot AUS: " + (cfg.monitorWhenOff ? "AN (Verkäufe zählen runter, auch „You earned …“)" : "AUS"));
			return 1;
		})));
		root.then(lit("pickup").executes(safe("pickup", c -> {
			cfg.pickupGroundItems = !cfg.pickupGroundItems;
			cfg.save();
			msg(c, "Boden-Items ins Inventar aufheben: " + (cfg.pickupGroundItems ? "AN (dann weiterverkaufen)" : "AUS"));
			return 1;
		})));
		root.then(lit("donutonly").executes(safe("donutonly", c -> {
			cfg.onlyOnDonutSmp = !cfg.onlyOnDonutSmp;
			cfg.save();
			msg(c, "Nur auf DonutSMP: " + (cfg.onlyOnDonutSmp ? "AN" : "AUS"));
			return 1;
		})));

		d.register(root);
	}

	private static LiteralArgumentBuilder<FabricClientCommandSource> intNode(
		String name, int min, int max, IntConsumer setter, String label) {
		return lit(name).then(ClientCommandManager.argument("wert", IntegerArgumentType.integer(min, max))
			.executes(safe(name, c -> {
				int v = IntegerArgumentType.getInteger(c, "wert");
				setter.accept(v);
				cfg.save();
				f.setListed(f.getListed()); // an neues Maximum anpassen
				msg(c, label + ": " + v);
				return 1;
			})));
	}

	private static LiteralArgumentBuilder<FabricClientCommandSource> toggleNode(
		String name, String label, BooleanSupplier get, Consumer<Boolean> set) {
		return lit(name).executes(safe(name, c -> {
			boolean v = !get.getAsBoolean();
			set.accept(v);
			cfg.save();
			msg(c, label + ": " + (v ? "AN" : "AUS"));
			return 1;
		}));
	}

	private static LiteralArgumentBuilder<FabricClientCommandSource> refillNode(String mode, String text) {
		return lit(mode).executes(safe("refill", c -> {
			cfg.refillMode = mode;
			cfg.save();
			msg(c, "Nachlege-Modus: " + text);
			return 1;
		}));
	}

	private static LiteralArgumentBuilder<FabricClientCommandSource> confirmNode(String mode, String text) {
		return lit(mode).executes(safe("confirm", c -> {
			cfg.confirmMode = mode;
			cfg.save();
			msg(c, "Bestätigungsfenster: " + text);
			return 1;
		}));
	}

	private static LiteralArgumentBuilder<FabricClientCommandSource> patternNode(String name, Consumer<String> setter) {
		return lit(name).then(ClientCommandManager.argument("regex", StringArgumentType.greedyString())
			.executes(safe("pattern", c -> {
				String v = StringArgumentType.getString(c, "regex");
				try {
					Pattern.compile(v);
				} catch (Exception e) {
					msg(c, "Ungültiger regulärer Ausdruck.");
					return 0;
				}
				setter.accept(v);
				cfg.save();
				f.recompile();
				msg(c, "Muster „" + name + "“ gesetzt: " + v);
				return 1;
			})));
	}

	private static int status(CommandContext<FabricClientCommandSource> c) {
		msg(c, (f.isEnabled() ? "\u00a7aLÄUFT" : "\u00a7cAUS") + "\u00a7r  Auktionen: " + f.getListed() + "/" + cfg.maxListings);
		msg(c, "Item: " + cfg.itemId + " | " + (cfg.stackMode ? "ganzer Stack" : cfg.amount + " Stück") + " pro Auktion | Preis: " + cfg.price
			+ " | Hotbar-Slot " + cfg.hotbarSlot);
		msg(c, "Status: " + f.statusText() + " | Nachlege-Modus: " + cfg.refillMode);
		msg(c, "Bestätigungsfenster: " + f.confirmText() + (f.getInfo().isEmpty() ? "" : " | " + f.getInfo()));
		msg(c, "Pausen: Aktion " + cfg.stepDelayTicks + " Ticks, /ah sell " + (cfg.commandDelayTicks * 50)
			+ " ms, Zufall +" + cfg.jitterPercent + " %");
		msg(c, "Weitere: prepare, slot, amount, refill, maxfails, closeinv, swing, stopwhenempty, actionbar, syncstart, settingsstart");
		msg(c, "Befehle: gui, toggle, testsell, sync, calibrate, checksettings, confirm, usesync, youritemsslot,");
		msg(c, "price, item [id], mode <einzeln|stack>, max, delay <ms>, stepdelay <Ticks>, jitter, penalty,");
		msg(c, "probe, count, confirmslot, pattern <sold|full|throttle>, debug, donutonly, reset, monitor, pickup");
		return 1;
	}
}
