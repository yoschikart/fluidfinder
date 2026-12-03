# Fluid Finder (Fabric, Minecraft 26.3, nur Client)

Cheat-Mod fuer das Loch-Projekt: zeigt, wo in einem gewaehlten Bereich noch Wasser und Lava ist.

## Tasten (unter Optionen > Steuerung > "Fluid Finder" aenderbar)

| Taste | Funktion |
|---|---|
| Z | Ecke 1 = deine aktuelle Blockposition |
| X | Ecke 2 = deine aktuelle Blockposition |
| B | Loch-Bereich: x 782..1063, z 1489..1770, ganze Hoehe |
| N | Bereich loeschen |
| V | Anzeige an/aus |

Der Bereich ist ein Quader zwischen den beiden Ecken (auch in der Hoehe).

## Anzeige

- Zaehler fuer Wasser und Lava im Bereich (inkl. Wasser in Bloecken wie Stufen oder Seegras)
- naechstes Wasser und naechste Lava mit Koordinaten, Entfernung und Richtungspfeil
- Partikel in 20 Bloecken Umkreis: blaue Flamme = Wasser, orange Flamme = Lava
- zaehlt nur Chunks, die dein Client geladen hat (Sichtweite). Ungeladene Chunks meldet die Anzeige.

Partikel werden von Bloecken verdeckt. Am besten zusammen mit dem Texture Pack
"NurWasserLavaNetherrack" nutzen, dann ist alles andere unsichtbar.

## Bauen (ohne Java auf dem Rechner)

1. Bei GitHub ein neues Repository anlegen.
2. Den kompletten Inhalt dieses Ordners hochladen (auch den versteckten Ordner `.github`).
3. Im Repository auf "Actions" gehen, der Workflow "Build Mod" startet automatisch
   (oder "Run workflow").
4. Wenn er gruen ist: Lauf anklicken, unten bei "Artifacts" `fluidfinder-jar` herunterladen.
5. Die `.jar` in den `mods`-Ordner legen. Es braucht Fabric Loader (0.20.1+) und Fabric API fuer 26.3.

Wenn der Build rot ist: die Fehlermeldung aus dem Log kopieren und mir schicken.
