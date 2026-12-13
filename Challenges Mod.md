# Challenges-Mod – Hinweise für Claude Code

Fabric-Mod für Minecraft **26.3**: Challenges im Stil der bekannten YouTube-Challenge-Videos (BastiGHG-Stil)
für Bobs privaten Fabric-Server mit Freunden (geplant 4–8 Spieler).
GitHub-Repo: `BobAndrews777/Challenges-Mod`.

## Sprache & Zusammenarbeit
- Mit Bob **auf Deutsch** sprechen. Alle Texte im Spiel (Chat, Menüs, Actionbar, Befehle) sind ebenfalls deutsch.
- Bob beschreibt Fehler meist über das Verhalten im Spiel („X passiert, wenn ich Y mache“), nicht mit Fehlermeldungen.
  Dann selbst in Code und Logs nach der Ursache suchen, statt nach einem Stacktrace zu fragen.
- Bob kennt Minecraft-Mechaniken sehr gut und prüft nach. Bei Spielmechaniken lieber im Code bzw. in der
  Minecraft-Quelle nachsehen als raten.
- Bob mag strukturierte Antworten: kurze Listen und Tabellen statt langer Fließtexte.

## Technik
- Minecraft 26.3, Fabric Loader + **Fabric API**, Java 25, Gradle (Wrapper liegt im Repo).
- Versionen und Mappings stehen in `gradle.properties` bzw. `build.gradle`. Daran halten und nichts eigenmächtig hochsetzen.
- Die normalen Challenges laufen **rein serverseitig**. Split-Challenge und Mob-Challenge (Aussehen, Glücksrad,
  Dashes, Lava-Laufen) brauchen die Mod **auch auf dem Client, in derselben Version wie auf dem Server**.
  Bei Änderungen an Netzwerk-Paketen daran denken: Server und Client müssen zusammenpassen.
- Einstellungen und Timer werden in `config/challenges.json` gespeichert. Neue Einstellungen müssen einen sinnvollen
  Standardwert haben, damit alte Config-Dateien weiter funktionieren.
- Bukkit-/Spigot-/Paper-APIs gibt es hier nicht, nur Fabric.

## Bauen & Testen
- Bauen: `gradlew.bat build` (Windows) bzw. `./gradlew build` → `build/libs/challenges-1.0.0.jar`
- Testen im Spiel: `gradlew runClient` / `gradlew runServer`. Nach dem Start die Logs auf Fehler prüfen.
- Nach jeder Code-Änderung mindestens einmal bauen und Compiler-Fehler beheben, bevor du fertig meldest.
- Zusätzlich baut **GitHub Actions** („Mod bauen“) bei jedem Push. Das Artifact heißt `challenges-mod`.

## Was in der Mod steckt (Überblick)
| Bereich | Inhalt |
|---|---|
| Grundfunktionen | Timer (Actionbar), Ziel Enderdrache, „Ein Tod = Ende“, Pause-Schutz, UHC, geteilte Herzen |
| Zufall | Zufällige Block-/Mob-Drops (fest pro Item), Zufalls-Item alle X Sekunden |
| Schaden | Schaden bei Sprung, Tod beim Schleichen |
| Force | Force Block / Mob / Item mit Zeitlimit |
| Welt | `/challenge reset` (neue Welt, stoppt den Server) |
| Mob-Challenge | Zufälliger Mob pro Spieler mit Glücksrad; 22 Mobs mit Leben, Hitbox, Fähigkeiten (R/G), Reiten, Kostüm-Mob für die anderen |
| Mob Army Battle | 2 Teams in Parallelwelten, je 3 Wellen füreinander (`/wellen`), zwei Arenen, eigene Arena per Konstruktionsblock (Lapislazuli = Mob-Spawn, Diamantblock = Start). Zweiter Modus „Vorhersage“ (`army/PredictionBattle.java`): Ausrüsten mit Randomizer + Effizienz-V-Kit, dann Runden mit je einem Mob, jeder tippt per Amboss-Feld oder `/tipp <zahl>`, geschafft = +Tipp, sonst −Tipp |
| Split-Challenge | 2–4 Spieler (Rot/Gelb/Blau/Grün), Übersicht oben rechts, Splits im Zufallsfenster, Joker; 24 Splits |

Befehle (OP nötig): `/challenge`, `/timer`, `/split`, `/joker`, `/mobs`, `/army`, `/wellen` und `/tipp` (für alle).
Die genaue Liste steht im Code bzw. in der README. Wenn Befehle dazukommen oder sich ändern, die README mit anpassen.

## Code-Aufbau
- Paket `de.bob.challenges`. Server-Code liegt in `src/main/java`, Client-Code (HUD, Tasten, Glücksrad, Kostüm-Anzeige) in `src/client/java`.
- Wichtige Stellen: `split/SplitManager` (Split-Challenge), `mobs/MobChallenge` und `mobs/MobKind` (Mob-Challenge und Werte je Mob), `SettingsGui` (Truhen-Menü von `/challenge`).
- Jede Challenge hat einen eigenen Schalter im `/challenge`-Menü. Alte Challenges müssen weiter einzeln und kombiniert spielbar bleiben.

## Bereits festgelegte Details
**Split-Challenge**
- Splits kommen zufällig im Zeitfenster (Standard 5–10 min), vorher 5-Sekunden-Countdown mit Ton, dann groß „SPLIT“.
- **Joker** sind keine Startausstattung. Sie kommen selten zufällig statt eines Splits (`/split jokerchance`, Standard 10 %).
- Bei aktiver Split-Challenge gilt immer „ein Tod = alle tot“.
- „Geteilte Herzen“ (alte Challenge) und der Herzen-Split vertragen sich nicht. Darauf achten bzw. nicht gleichzeitig zulassen.
- Töne **nicht per `/playsound`-Befehl** abspielen, sonst erscheint eine Chat-Meldung. Stattdessen direkt als Sound-Paket an die Spieler senden.

**Mob-Challenge**
- Verwandlung beim Timer-Start nacheinander, mit 5-Sekunden-Glücksrad. Jeder bekommt einen anderen Mob.
- Fähigkeiten auf **R** und **G**, umstellbar unter *Optionen → Steuerung → Challenges*. Anzeige unten links (grün = bereit, grau mit Sekunden = Abklingzeit).
- Mobs der eigenen Art nehmen den Spieler nicht ins Visier, ihr Schaden wird zusätzlich geblockt.
- Größenklassen:

| Größe | Beispiele | Inventar | Abbau-Tempo |
|---|---|---|---|
| winzig | Silberfisch, Biene, Frosch, Gürteltier | nur Hotbar (9) | langsam + Abbaulähmung |
| klein | Papagei, Katze, Ziege, Shulker | Hotbar + 1 Reihe (18) | 75 % |
| normal | Creeper, Blaze, Breeze, Evoker | voll (36) | normal |
| groß | Eisengolem, Enderman, Warden, Elder Guardian | voll | schneller + Eile II |
| riesig | Ghast | voll | Eile IV |

Gesperrte Slots zeigen eine graue Scheibe, was dort lag, fällt beim Verwandeln auf den Boden.
Sonderfälle: Silberfisch bekommt beim Blick auf Stein Eile V. Eisengolem regeneriert nicht und wird per Rechtsklick mit Eisenbarren geheilt.
Esel-Kiste wird in der Endertruhe des Esel-Spielers gespeichert. Magma Cube hüpft groß 4, mittel 2, klein 1 Block.

## Hinweis zur Entstehung
Der Code wurde bisher in Chats geschrieben, **ohne lokal gebaut zu werden**. API-Aufrufe wurden nur gegen andere 26.3-Mods abgeglichen.
Wenn etwas nicht kompiliert oder sich komisch verhält, kann der Fehler also auch in älterem Code stecken. Deshalb immer selbst bauen und testen.

## Ideen für später
- „Wer schafft mehr Force“ (Force-Battle)
- **BastiGHG-Formate als Minispiele**, als Erweiterung dieser Mod (noch nicht entschieden):
  - Gemeinsames Gerüst: Lobby, Runden-Timer, Scoreboard, Map laden und zurücksetzen. Jedes Format ist dann ein eigenes Spielmodul.
  - **Zeichnen Battle:** Leinwand aus Blöcken (z. B. 32×32 Wolle/Beton), Zeichner färbt per Rechtsklick mit Spezial-Item, Wortpool, Timer, Raten im Chat, Punkte. Rein serverseitig möglich.
  - **Finde den Fehler:** Zwei identische Bereiche, die Mod tauscht in einem zufällig Blöcke aus. Spieler markieren per Klick, die Mod prüft die Position.
  - **Let me do it:** Ablauf noch unklar. Bob fragen, wie das Format funktioniert, bevor du etwas baust.

## Regeln für Änderungen
- Dateien ändern, bauen und lokal committen ist ok. **Pushen nur, wenn Bob es ausdrücklich sagt.**
  Bob prüft Änderungen in GitHub Desktop und pusht dort meist selbst.
- Commit-Nachrichten auf Deutsch, kurz und beschreibend (z. B. „Split-Challenge: Joker-Chance einstellbar“).
- Bestehende Challenges nicht nebenbei umbauen. Wenn eine Änderung etwas anderes beeinflusst, das vorher sagen.
- Die Welt-Ordner und `config/` im Testlauf (`run/`) nicht committen.
