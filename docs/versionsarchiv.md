# Versionsarchiv

[← Projektübersicht](../README.md) · [Dorfhandbuch](dorfhandbuch.md) · [Aktuelle Release Notes](https://github.com/cvvluis/Villager-Repurposed/releases)

Die folgenden Einträge stammen aus älteren README-Ständen. Sie sind als Historie erhalten und beschreiben nicht unbedingt den aktuellen Playtest. Aktuelle Downloads und Testhinweise stehen immer bei den veröffentlichten Releases.

## Translatable texts (unreleased)

Player-facing messages and the village board buttons are now translation keys (`assets/villagerplus/lang/de_de.json` and `en_us.json`), so the mod follows the client language (German and English). The German wording is unchanged.

**Important:** translatable components are resolved by the *client*. A client without this mod therefore shows the raw keys (for example `message.villagerplus.festival`) when it joins a dedicated server that runs the mod. The mod is required on the client side anyway; texts that are still built from plain strings (for example village statistics lines, demolition and relocation results, profession names) stay German in every language.

## Neu in 0.10.8: Dorfkarte lädt keine Chunks mehr (Playtest 11)

Beim Betreten eines Dorfs im großen Modpack hing der Server-Thread in der Relief-Abtastung der großen Dorftafel (`VillageMap.grid` / `classifyFine`): `hasChunkAt` galt nur für die Zellmitte, `getHeight`/`getBlockState` haben fehlende Nachbarspalten synchron erzeugt (`getChunkBlocking`). Das Bild blieb stehen, der Server meldete „Can't keep up“.

- Karte, Relief und die Textkarte lesen nur noch Chunks, die `getChunkNow` schon vollständig hat. Pro Aufruf werden höchstens 480 Zellen mit je vier Stichproben klassifiziert; der Rest erscheint in den nächsten Ticks. Ein fertiges Raster bleibt 10 Sekunden gültig, eines mit unbekannten Zellen 5 Sekunden. Eine fehlgeschlagene Abtastung wird nicht mehr alle 20 Ticks wiederholt.
- Dieselbe nicht blockierende Höhenlesung gilt für die übrigen Geländeabtastungen der Mod (Wege, Bauplätze, Berufe), statt dort Chunks zu erzeugen.
- Der Hänger-Wächter behandelt `managedBlock`/`pollTask` nicht mehr als Pause, wenn der Stapel in `getChunkBlocking` steht. Der Client zählt Frames (Schwelle 3 Sekunden), nicht mehr Spielticks.
- Das Relief nutzt den Entity-Translucent-RenderType. Iris kennt `minecraft:pipeline/debug_quads` nicht.

Nicht im Modpack gemessen, nur kompiliert.

## Neu in 0.10.7: kein Fehlalarm beim Weltstart (Playtest 10)

Der Hänger-Bericht des Clients zählt nur noch, solange eine Welt läuft. Beim Erzeugen oder Laden einer Welt steht die Client-Schleife von selbst still, das war in 0.10.6 ein Fehlalarm.

## Neu in 0.10.6: Hänger-Bericht (Playtest 9)

Nur Diagnose, keine Fehlerbehebung: Friert das Spiel oder der Server für mehr als 8 Sekunden ein, schreibt die Mod die Thread-Stapel nach `logs/villagerplus-stall-server.txt` bzw. `-client.txt` (höchstens drei Berichte je Start). Damit lässt sich sehen, welcher Code (diese Mod oder eine andere) den Hänger hält. Ein pausierter Einzelspieler-Server zählt nicht als Hänger. Die Ursache des Einfrierens im Modpack ist weiterhin nicht gefunden.

## Neu in 0.10.5: drei handgebaute Vorlagenhäuser (Playtest 8)

Nur auf dem Dev-Server geprüft (Prüfgruppen), nicht im Client und nicht in einem Naturlauf gebaut.

- Neue Bauvorlagen mit den Originalmaterialien: Dorfhaus (`haus_dorf`, 14x13), Rathaus mit Veranda (`rathaus_dorf`, 22x23) und Schmiede mit Wohnhaus (`schmiede_dorf`, 19x15). Die Bauer setzen sie Block für Block aus dem Dorfvorrat. Was ein Dorf nicht herstellen kann, wird ersetzt; fehlen Treppenmaterial oder Dachziegel, weichen die Treppen auf Bruchsteintreppen aus.
- Nicht gebaut werden Lava, Glocken, Leitern, Töpfe, Teppiche, Schilder, Arbeitsblöcke und Ähnliches, damit keine fremden Arbeitsplätze oder Füllblöcke entstehen; ein verstecktes Fundament unter dem Boden entfällt.
- Im Spiel verwendet wird bisher nur das Dorfhaus: neue Pläne mit hohem zweigeschossigem Entwurf (rund jedes sechste neue Haus) nehmen es statt des kleinen 9x9-Hauses. Laufende Pläne behalten ihre Form. Rathaus und Schmiede liegen nur in der Bibliothek; der Bau des Rathauses läuft weiter über den bisherigen Entwurf.

## Neu in 0.10.4: Dorf-Toast stürzt nicht mehr ab (Playtest 7)

Das animierte Dorf-Toast (Einblendung rechts oben bei Dorfmeldungen) fängt jetzt jeden Fehler ab und schaltet sich dann selbst aus, die Chatnachricht bleibt. Mit `-Dvillagerplus.toast=false` lässt es sich ganz abschalten. Die Absturzursache selbst ist noch nicht gefunden (kein Absturzbericht vorhanden); nur auf dem Dev-Server kompiliert, nicht im Client geprüft.

## Neu in 0.10.3: kein Zwangsladen mehr (Playtest 6)

Zweiter Hotfix gegen "Can't keep up" im großen Modpack. Nicht im Modpack gemessen, nur auf dem Dev-Server geprüft.

- Die Mod setzt keine /forceload-Chunks mehr. Das nächste Dorf wird nur noch mit kurzlebigen Tickets gehalten, nur für bereits geladene Chunks (es wird nie neues Gelände erzeugt), nicht solange ein Spieler in der Nähe ist und nicht, wenn der Server schon überlastet ist (Ø Tickzeit über 40 ms).
- Alte Zwangsladungen aus 0.10.0 bis 0.10.2 werden beim Spielen freigegeben. `-Dvillagerplus.keptVillages=0` schaltet das Festhalten ganz ab.

## Neu in 0.10.2: weniger Serverlast (Playtest 5)

Hotfix für Lag im großen Modpack ("Can't keep up", hoher Ping). Nicht im Modpack gemessen, nur auf dem Dev-Server geprüft.

- Bisher hielt die Mod jedes bekannte Dorf dauerhaft geladen (viele Chunks, in der Welt als /forceload gespeichert). Jetzt bleibt höchstens ein Dorf pro Dimension geladen, das dem nächsten Spieler am nächsten ist, mit kleinerem Bereich. Alle anderen Dörfer, auch alte Zwangsladungen aus bestehenden Welten, werden freigegeben und arbeiten nur noch, solange ein Spieler in Reichweite ist.
- Einstellbar mit `-Dvillagerplus.keptVillages=N` (Standard 1, 0 = nie Chunks zwangsladen). Von Hand gesetzte /forceload-Chunks im Bereich eines freigegebenen Dorfs werden mitfreigegeben.

## Neu in 0.10.1: Nahrungskette und mehr Steinarbeit (Playtest 4)

Stand: nur auf dem Dev-Server geprüft (Prüfgruppen, Fixtures, Naturläufe ohne Spieler), **nicht im Client oder Vollpack erprobt**. Es ist weiterhin kein Bau in einem Naturlauf fertig geworden; der Feldplan im Hungerzustand scheitert noch am Zaunholz. Neun Prüfgruppen sind auf diesem Stand rot (siehe CLOUD-LOG, Ursachen offen).

- **Nahrung:** Bauern ernten reife Pflanzen im ganzen Dorf, bei Mangel auch per Angel; Essen geht vor dem Kornspeicher über eine begrenzte Brücke in die Dorfkiste; knappe Mittagsportionen gehen an die Hungrigen; ein nicht startbares Gehege blockiert den Feldplan nicht mehr.
- **Stein und Holz:** untätige Bewohner und freie Maurer arbeiten an Bruchstein, wenn Pläne warten; Holzversorgung und Planken im Block.
- **Erstes Gebäude:** Ablauf und Prüfgruppe für das erste Gebäude; Einwohner ticken ohne Spieler (Chunk-Lease-Radius 2).

## Neu in 0.10.0: stabilere Dörfer (Playtest 3)

Stand: nur auf dem Dev-Server geprüft (Prüfgruppen, synthetische Fixtures und Naturläufe ohne Spieler), **nicht im Client oder Vollpack erprobt**.
Noch kein Bau wurde in einem Naturlauf fertig; Bruchstein und Holz sind der Engpass.

- **Rückholung:** Bewohner ohne Weg zur Dorfstraße (z. B. auf Zaunpfosten oder in Mulden) werden zurückgeholt, wenn die echte Navigation keinen Weg findet; tiefes Gelände zählt erst nach 3600 Ticks oder nach einem Sturz.
- **Steinbruch, Mine, Holz:** nächste erreichbare Steinzellen zuerst, gemerkte Sperrregionen, Bergleute liefern Bruchstein nach Bedarf, Mine ohne Eiche-Brett-Blockade, Bewegungssperre nur im Stollen, Bäume nur mit Rückweg.
- **Bauplätze:** Kornspeicher und andere Zivilbauten finden auf Hanglagen einen terrassierten Platz mit Baumräumung; Pläne starten mit beschaffbarer Palette; die Haussuche speichert ihren Cursor.
- **Berufe:** der Metzger räuchert Rohfleisch aus dem Kornspeicher; Hausschilder werden nicht mehr doppelt gesetzt; der Farmer beachtet Serene Seasons (erstes Feld darf Weizen auch außerhalb der Saison säen).
- **Modpack:** Laufzeit-Prüfung der Berufszuordnung (More Villagers, Village Taverns), der Serene-Seasons-Tags und der Towns-and-Towers-Dörfer; der Server läuft ohne Farmer's Delight, Chef's Delight und Serene Seasons ohne Klassenladefehler.

## Neu in 0.9.0: Handelsnetz, Dorfschrein und Marktleben

- **Große Plaza mit Dorfschrein:** achteckiger Platz in der Dorfpalette, überdachter Schrein, Sitzplätze, Beleuchtung, Dorfkiste und Dorftafel. Die Suche schützt bestehende Häuser und berücksichtigt offene Pflasterflächen. In dichten Dörfern kann die neue Mitte an einer freien Erweiterungsfläche liegen. Häuser werden nicht umgesetzt. Neue Bauten halten fünf freie Blöcke Abstand zur äußeren Plaza bzw. zu den Ladenhütten einschließlich Vordächern.
- **Dorfjournal:** neuer Reiter mit Handel, Befinden und Bauen, Bewohnerfilter und Rangfolge nach Handelsvolumen. Relevante Zustandswechsel und Aktivitäten bleiben über Neustarts erhalten. Getrennte Verlaufsgrenzen (96 Befinden-, je 128 Handels- und Bauereignisse) verhindern, dass Routineberichte wichtige Bau- oder Handelsmeldungen verdrängen.
- **Ladeninhaber:** bis zu drei private Läden ab jeweils acht Einwohnern. Der erste Laden bevorzugt einen Erwachsenen, weitere können Kindern als künftige Laufbahn zugeteilt werden. Nach dem Erwachsenwerden bauen sie kleine Hütten in der Dorfpalette mit Dach, Holzrahmen, Fenster und gestreifter Markise. Material wird wirklich aus den Dorfvorräten entnommen. Essenzielle Arbeiter werden nicht abgezogen.
- **Echte Einkäufe:** Ladeninhaber kaufen Ware mit privaten Smaragden bei der Dorfgemeinschaft; Einwohner kaufen während gemeinsamer Öffnungszeiten in der Mittagspause. Waren, Geld und private Kisten werden tatsächlich verändert; es entstehen keine Smaragde durch diese Geschäfte. Ladenbesitzer erhalten ebenfalls reguläre Pausen. Bei Tod ist eine Nachfolge möglich; fremde Blöcke auf Baustellen werden nicht überschrieben.
- **Nachbarn:** drei fiktive Handelspartner mit Spezialitäten und Beziehung sowie bis zu zwölf echte Dorfverbindungen. Dorfkarte im Menü mitnehmen und an einer anderen Dorftafel einlösen (gleiche Dimension, höchstens 3000 Blöcke, beide Dörfer geladen). Warentausch, Handelsroute, Gäste und Grüße mit gegenseitigen Abklingzeiten; Tausch prüft Platz und gleichen Warenwert vor der Änderung.
- **Karawanen:** benannter Händler mit zwei angeleinten, bepackten Eseln, Start bevorzugt 70–100 Blöcke von der Glocke entfernt, Anreise zur Kiste und normale Spielerangebote. Erhandelte Waren werden sichtbar stapelweise aus den Eseltruhen in Dorfkiste/Lager entladen; volle Lager lassen den Frachtesel warten. Handel/Geschenke beeinflussen Beziehungen, aktive Routen die Häufigkeit. Bei fehlenden geladenen Ankunftsplätzen gibt es einen nahen Rückfall bzw. einen späteren Versuch.
- **Eigene Namensanzeigen:** kompakte zweizeilige, farbige Anzeigen mit Name, Beruf und Sternen; nur in der Nähe und mit normaler Sichtverdeckung.
- **Geordnete Wege:** drei Blöcke breite, gerade Verbindungen zwischen Dorfmitte/Glocke und aktiven Handelsrouten. Nur geladene, geeignete Bodenzellen werden umgewandelt; Häuser, Felder und Wasser bleiben geschützt. Es gibt keinen automatischen Tunnel- oder Brückenbau.
- **Bevölkerungswachstum:** neue Wohnhäuser brauchen wachsende Bevölkerung und Wohnbedarf. Eine anfängliche Beobachtungszeit verhindert, dass das erstmalige Laden der Dorfbewohner sofort als Zuwachs zählt. Große Dörfer werden bis 128 Einwohner berücksichtigt.

### Testhinweise

Die CTOV-Testwelt verwendet CTOV 4.1.0, Lithostitched 1.8.0 und Cloth Config. Das frische große CTOV-Wüstendorf liegt bei 7328 / −416, seine Mod-Dorfglocke bei 7333 / 78 / −423 und die neue Plaza bei 7397 / 66 / −450. Die alte Gegend um −338 / −303 enthält historische Testreste.

Entwicklungsbefehle (nur Loom-Entwicklungsumgebung): `/vpkaravane`, `/vptest090 run`, `/vptest090 verify`, `/vptest090 board`. Die Prüfreihe erzeugt abgegrenzte Prüfbauten bei 12000 / 201 / 12000; diese sind keine natürlich gewachsenen Dörfer. Sie prüft Logik und Inventar-Erhaltung. Der zusätzliche Echtlauf im frischen CTOV-Dorf prüft selbstständige Abläufe. Details und tatsächlich beobachtete Ergebnisse: `TEST-REPORT-0.9.0.md`.


---

<div align="center">
  <p><b>Villagers: Repurposed</b> · Built for a more living Minecraft world.</p>
  <p><a href="https://cvvluis.github.io/Villager-Repurposed/">Project website</a> · <a href="https://cvvluis.github.io/">More projects by Luis</a> · <a href="https://github.com/cvvluis/Villager-Repurposed/stargazers">Star on GitHub</a></p>
</div>

## Neu in 0.7.0
**Dorftafel** (Schild neben der Dorfkiste, Rechtsklick): Reiter **Übersicht** (farbige Draufsicht-Karte des Dorfes mit Gebäuden, Feldern, Wasser, Wegen, Wald, Glocke/Kiste/Tafel/Schule/Lager/Gehege/Mine und den Dorfbewohnern, dazu Balkendiagramme für Einwohner, Stimmung, Reichtum und die Vorräte Essen/Holz/Stein/Metall), **Details** (alle Zahlen) und **Expeditionen**. Die Reiter sind anklickbar; Schleichen + Rechtsklick öffnet direkt die Expeditionen.
**Expeditionen:** Alle ~1,5 Tage (ab 6 Einwohnern) brechen 1–3 Villager (Beruf nötig, mind. 14 ♥) zu Ruinen, Höhlen oder verlassenen Festungen auf und sind einen halben Tag fort. Danach zählen Gesundheit und Fertigkeitsstufe: Sie kommen verletzt zurück – oder gar nicht (Stufe 3 = Festung, Hinterhalte). Heimkehrer bringen **Beute** mit (Dorfkiste, sonst Lager). Heilung im Schlaf. Stand und Berichte stehen im Reiter „Expeditionen“.
**Fertigkeiten** (langsam): Stufen bei 150 / 500 / 1200 / 2600 / 5000 erledigten Aufgaben, je Stufe +12 % Tempo und Zusatzerträge.
**Schule:** Jedes Dorf baut ab 5 Einwohnern früh eine kleine Schule (aus eigenem Material). Kinder wachsen **3× langsamer** auf und gehen tagsüber zur Schule; ihr Unterricht zählt als Erfahrung für später.
**Lager:** Ist die Dorfkiste voll, baut das Dorf einen **Lagerschuppen** (7 Truhen) und bringt Überschuss dorthin; sind alle voll, wird er durch Anbauten **erweitert**. Fehlt der Dorfkiste etwas aus der Wunschliste, holen die Maurer es aus dem Lager. Es gibt keine Mengenlimits und nichts wird weggeworfen.
**Ausgewogene Vorräte:** Holzfäller und Bergleute beschaffen, was im Vergleich zu Essen/Holz/Stein/Metall knapp ist (statt fester Zielmengen).
**Smaragde bleiben knapp:** Löhne kommen aus der Dorfkasse, Gäste bringen nur selten einen, der Händler zahlt höchstens 6 pro Besuch.
**Stollen statt Tunnel:** Mine mit wechselnder Breite/Höhe, Seitenstollen, Holzstützen mit Deckenbalken und Fackeln; vor jedem Betreten wird der Boden geprüft (kein Absturz in Höhlen).
**Händler als Quelle:** Material, das das Dorf nicht herstellen kann (z. B. bunte Terrakotta), kauft die Karawane. Klappt das nicht, weicht der Hausplan auf beschaffbares Ersatzmaterial aus.
**Mehr Abwechslung:** Neue Häuser kopieren eines der 6 nächsten Häuser (zufällig) und werden zufällig gespiegelt.
**Dauerhaft geladen:** Dörfer (7×7 Chunks um die Glocke) und ihre aktive Mine werden per Force-Load geladen gehalten (`Config.KEEP_VILLAGES_LOADED`), damit alles auch ohne Spieler weiterläuft.

**Leistung:** Zeitbudget je Tick (Config.TICK_BUDGET_NANOS), automatisch seltenere Taktung bei Serverlast, Zwischenspeicher für Dorfsuche/Vorräte/Lager, spaltenweise Baumsuche. /villagerplus perf zeigt die Messwerte (zuletzt Ø 21–36 µs je Tick bei 33–155 Villagern).
**Berufsnachbesetzung:** Fällt der letzte Maurer/Pfeilmacher/Bauer aus, übernimmt ein Arbeitsloser oder Überzähliger (ab 8 Einwohnern).
Den aktuellen Stand und die Funktionsübersicht zeigt die [Projektseite](https://cvvluis.github.io/Villager-Repurposed/).
