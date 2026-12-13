package com.ahfill;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

/**
 * Einstieg der Mod. Jeder Aufruf, den das Spiel in den Mod-Code macht (Tick, Chat-Nachricht,
 * Befehl, Menü), ist hier oder in den jeweiligen Klassen abgesichert: Ein Fehler in der Mod
 * schaltet nur die Mod ab und schreibt config/ahfill-error.log - er kann das Spiel nicht mehr abstürzen lassen.
 */
public class AhFillClient implements ClientModInitializer {
	public static final String MOD_ID = "ahfill";
	/** Ticks bis das Menü geöffnet wird (0 = nichts). */
	static volatile int openGuiIn = 0;

	private static AhFillConfig config;
	private static AhFiller filler;
	private static volatile boolean disabled = false;
	/** true, solange die Mod selbst eine Chat-Nachricht ausgibt (verhindert Endlosschleifen). */
	private static volatile boolean sending = false;
	private static int logged = 0;
	private static final Map<String, Integer> counts = new HashMap<>();

	@Override
	public void onInitializeClient() {
		try {
			config = AhFillConfig.load();
		} catch (Throwable t) {
			report("Konfiguration laden", t);
			config = new AhFillConfig();
		}
		try {
			filler = new AhFiller(config);
		} catch (Throwable t) {
			report("Start", t);
			disabled = true;
			return;
		}

		KeyMapping toggleKey = null;
		KeyMapping guiKey = null;
		try {
			KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "main"));
			toggleKey = KeyBindingHelper.registerKeyBinding(
				new KeyMapping("key.ahfill.toggle", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_J, category));
			guiKey = KeyBindingHelper.registerKeyBinding(
				new KeyMapping("key.ahfill.gui", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_K, category));
		} catch (Throwable t) {
			report("Tasten registrieren", t); // Menü und Bot bleiben per /ahfill erreichbar
		}
		final KeyMapping tk = toggleKey;
		final KeyMapping gk = guiKey;

		try {
			ClientTickEvents.END_CLIENT_TICK.register(mc -> onTick(mc, tk, gk));
		} catch (Throwable t) {
			report("Tick registrieren", t);
		}
		try {
			ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
				if (disabled || overlay || sending) return;
				try {
					filler.onMessage(message.getString());
				} catch (Throwable t) {
					report("Nachricht", t);
				}
			});
		} catch (Throwable t) {
			report("Nachrichten registrieren", t);
		}
		try {
			ClientPlayConnectionEvents.DISCONNECT.register((handler, mc) -> {
				try {
					filler.stop(null);
				} catch (Throwable t) {
					report("Verbindung getrennt", t);
				}
			});
		} catch (Throwable t) {
			report("Verbindung registrieren", t);
		}
		try {
			ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
				try {
					AhFillCommands.register(dispatcher, filler, config);
				} catch (Throwable t) {
					report("Befehle registrieren", t);
				}
			});
		} catch (Throwable t) {
			report("Befehle", t);
		}
	}

	private static void onTick(Minecraft mc, KeyMapping toggleKey, KeyMapping guiKey) {
		if (disabled) return;
		try {
			if (toggleKey != null) {
				while (toggleKey.consumeClick()) filler.toggle(mc);
			}
			if (guiKey != null) {
				while (guiKey.consumeClick()) openGuiIn = 1;
			}
			if (openGuiIn > 0 && --openGuiIn == 0 && mc.player != null && mc.screen == null) {
				openGui(mc);
			}
			filler.tick(mc);
		} catch (Throwable t) {
			try {
				filler.panic();
			} catch (Throwable ignored) {
				// nichts weiter tun
			}
			report("Tick", t);
		}
	}

	/** Führt eine Ausgabe so aus, dass die Mod ihre eigenen Meldungen nie wieder als Servernachricht verarbeitet. */
	public static void quiet(Runnable r) {
		boolean prev = sending;
		sending = true;
		try {
			r.run();
		} finally {
			sending = prev;
		}
	}

	/** Schreibt eine Nachricht in den eigenen Chat (oder die Actionbar). Löst nie die Nachrichten-Auswertung aus. */
	public static void chat(String text, boolean overlay) {
		try {
			Minecraft mc = Minecraft.getInstance();
			if (mc.player == null) return;
			quiet(() -> mc.player.displayClientMessage(Component.literal(text), overlay));
		} catch (Throwable ignored) {
			// Ausgaben dürfen nie einen Fehler auslösen
		}
	}

	public static void chat(String text) {
		chat(text, false);
	}

	/** Öffnet das Einstellungsmenü (sicher). */
	static void openGui(Minecraft mc) {
		try {
			mc.setScreen(new AhFillScreen(filler, config));
		} catch (Throwable t) {
			report("Menü öffnen", t);
		}
	}

	/**
	 * Meldet einen Fehler, ohne ihn weiterzuwerfen: Log-Datei, Chat-Hinweis und bei wiederholten
	 * Fehlern im Tick/in Nachrichten wird die Mod komplett abgeschaltet.
	 */
	public static void report(String where, Throwable t) {
		try {
			int n = counts.merge(where, 1, Integer::sum);
			System.err.println("[AhFill] Fehler in " + where + ": " + t);
			t.printStackTrace();
			if (logged < 25) {
				logged++;
				StringWriter sw = new StringWriter();
				t.printStackTrace(new PrintWriter(sw));
				Path file = FabricLoader.getInstance().getConfigDir().resolve("ahfill-error.log");
				Files.writeString(file, LocalDateTime.now() + "  [" + where + "]\n" + sw + "\n",
					StandardOpenOption.CREATE, StandardOpenOption.APPEND);
			}
			if (n <= 2) {
				chat("\u00a7c[AH Auto-Fill] Fehler (" + where + "): "
					+ t.getClass().getSimpleName() + " - Details in config/ahfill-error.log");
			}
			if (n >= 5 && (where.equals("Tick") || where.equals("Nachricht"))) {
				disabled = true;
				chat("\u00a7c[AH Auto-Fill] Wegen wiederholter Fehler abgeschaltet. Starte das Spiel neu.");
			}
		} catch (Throwable ignored) {
			// Fehlerbehandlung darf niemals selbst abstürzen
		}
	}
}
