# AH Auto-Fill (Fabric, Minecraft 1.21.11, nur Client)

Legt ein wählbares Item in Hotbar-Slot 1 und führt `/ah sell <Preis>` aus, bis alle Auktionsplätze
(Standard 18) belegt sind. Wird etwas gekauft, legt der Bot nach.

## Jar bauen
**A) Über GitHub (ohne Installation):** Alle Dateien dieses Ordners in ein Repository hochladen, dann
*Actions → build → Run workflow*. Danach unter dem Lauf das Artefakt `ahfill-jar` herunterladen.
Für den Bau braucht der Workflow Java 25 (steht schon in `.github/workflows/build.yml`).

**B) Am eigenen PC:** JDK 25 installieren, dann `build-jar.bat` doppelklicken (Linux/Mac: `./gradlew build`).
Die Mod liegt danach in `fertig/ahfill-1.0.0.jar` (nicht die `-sources`-Datei).

Die Jar kommt zusammen mit Fabric API für 1.21.11 in den mods-Ordner.

## Benutzen
- **K** öffnet das Menü (auch `/ahfill gui`), **J** schaltet den Bot an und aus. Beide Tasten lassen sich unter
  Steuerung ändern.
- Im Menü: Item aus der Hand übernehmen, Preis, Modus (einzeln oder ganzer Stack), maximale Auktionen,
  Tempo, Server-Einstellungen, Servernachrichten.
- Es zählt nur der Item-Typ. Bei Karten wird also jede Karte verkauft, egal welche Map-ID.
- Hotbar-Slot 1 muss leer sein oder das Item enthalten.

## Auktionen zählen und Server-Einstellungen
- Der Bot öffnet beim Start `/ah` → **Your Items** und zählt die echten Auktionen (graue Glasscheiben = freie Plätze).
  Einmal im Menü unter *Server* auf **AH kalibrieren** drücken, solange alle Plätze leer sind.
- `/settings` wird gelesen (Auction Quick Sell). Das Bestätigungsfenster erkennt der Bot auch selbst; im Menü unter
  *Server* lässt es sich auf „immer“ oder „nie“ stellen.

## Servertexte einstellen
Die Muster für „verkauft“, „voll“ und „zu schnell“ hängen vom echten Text des Servers ab. Mit **Debug** im Menü
(Reiter *Muster*) siehst du die Chat-Meldungen und kannst die Muster anpassen. Alle Werte stehen auch in
`config/ahfill.json`.

## Absturzschutz
Jeder Aufruf der Mod ist abgesichert. Ein Fehler schaltet nur die Mod ab und wird in
`config/ahfill-error.log` geschrieben, das Spiel stürzt dadurch nicht ab. Schick mir diese Datei, falls etwas nicht klappt.
Stürzt das Spiel trotzdem ab, brauche ich den Absturzbericht aus dem Ordner `crash-reports`.

## Kick-Schutz
Alle Aktionen laufen mit Pausen und Zufall (Standard: `/ah sell` alle 3 bis 4,5 Sekunden). Das senkt das Risiko,
ist aber keine Garantie. Prüfe die Serverregeln zu Automatisierung und Makros, die Nutzung ist auf eigenes Risiko.
