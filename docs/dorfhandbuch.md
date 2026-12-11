# Dorfhandbuch

[← Projektübersicht](../README.md) · [Installation](../README.md#installation) · [Versionsarchiv](versionsarchiv.md)

Dieses Handbuch erklärt den Alltag, die Versorgung und das Bauen im Dorf. Wenn du gerade erst anfängst, öffne zuerst die Dorftafel oder schau einem Bewohner bei der Arbeit zu.

## Schnellstart

- **Dorf prüfen:** Suche die Dorftafel in der Nähe der Dorfmitte. Auf der Karte findest du wichtige Orte; die Reiter für Bau und Lager zeigen laufende Projekte und fehlende Vorräte.
- **Bewohner ansehen:** Schleiche und mache einen Rechtsklick mit leerer Hand, um die aktuelle Arbeit zu sehen. Einen ausführlicheren Steckbrief findest du im Handelsmenü.
- **Eigenes Gebäude planen:** Auf dem Server mit OP-Rechten zeigt `/villagerplus gebaeude anforderungen` die Kriterien pro Gebäudetyp. Details stehen in den [Release Notes zu den Gebäudeprüfungen](https://github.com/cvvluis/Villager-Repurposed/releases/tag/0.11.33-Playtest).

> [!NOTE]
> Die Detailblöcke enthalten die bisherige technische Referenz. Zahlen und Verhaltensdetails können sich je nach Playtest unterscheiden. Maßgeblich für die installierte JAR sind die [Release Notes](https://github.com/cvvluis/Villager-Repurposed/releases).

## Kapitel

- [Bewohner und Alltag](#bewohner-und-alltag)
- [Häuser und Dorfentwicklung](#häuser-und-dorfentwicklung)
- [Arbeit, Vorräte und Handel](#arbeit-vorräte-und-handel)
- [Befehle und Kompatibilität](#befehle-und-kompatibilität)

## Bewohner und Alltag

Was Bewohner tagsüber tun, warum ihre Stimmung schwankt und was in ihrer privaten Kiste landet.

### Tagesplan (alle erwachsenen Villager, Zeit seit Sonnenaufgang)
| Zeit (Ticks) | Phase |
|---|---|
| 0–1000 | **Morgen:** Frühstück zu Hause (aus der eigenen Kiste), Waren zur Dorfkiste, Plausch am Dorfplatz |
| 1000–2800 | **Arbeit** (Hauptaufgabe) |
| 2800–3300 | **Pause:** Plausch mit Nachbarn (Gesprächspartner suchen, zusammenstehen, reden, Klatsch austauschen) |
| 3300–5000 | **Arbeit** (Hauptaufgabe) |
| 5000–6500 | **Mittag** am Dorfplatz: abliefern, gemeinsam essen, Vorrat auffüllen, Plausch |
| 6500–8300 | **Arbeit** (Nebenaufgabe) |
| 8300–8800 | **Pause:** Plausch |
| 8800–10500 | **Arbeit** (Nebenaufgabe) |
| 10500–12000 | **Feierabend** zu Hause: Abendessen, persönlichen Besitz in die eigene Kiste |
| ab 12000 | Nacht: Schlaf im eigenen Haus (Vanilla) |
Bei Alarm (Raid, Panik, Kampf) pausiert der Plan. Wer lange nichts gegessen hat, arbeitet nur noch halb so schnell.

### Namen, Häuser, Schilder
- Jeder Villager bekommt einen deutschen Namen (außer er wurde per Namensschild benannt).
- Das Bett, das er sich vanilla-typisch sucht, wird sein festes Zuhause (im Gedächtnis gespeichert).
- Neben der Haustür hängt ein **Schild** (Holzart der Tür): Name, Beruf und Stufe. Teilen sich mehrere ein Haus, steht dort „Haus von …“.
- Fehlen Häuser (ein Villager ohne Bett oder weniger als 2 freie Betten), baut der Maurer ein neues.

### Privateigentum
Jeder Villager bekommt in seinem Haus eine **eigene Kiste** (nahe am Bett, drinnen, nicht vor der Tür). Sie gehört ihm:
abends legt er dort persönlichen Besitz ab (alles außer Arbeitswaren und etwas Proviant), morgens/abends isst er daraus.
Für je 80 erledigte Aufgaben bekommt er einen **Smaragd Lohn** – aus der Dorfkasse (Dorfkiste), nicht aus dem Nichts; ist keiner da, entfällt er. Spieler *können* die Kiste öffnen, verlieren dann aber
Ansehen beim Besitzer (öffnen: klein, zerstören: groß), und die Nachbarn erfahren es per Klatsch.

### Handelsmenü: Info-Knopf und Befinden
Im Handelsmenü sitzt über dem Fenster ein Knopf **„Info“**. Er blendet links neben dem Menü den **Steckbrief** des Villagers ein (live, alle 1 s aktualisiert):
Name, Beruf und Stufe, aktuelle Tätigkeit, **Stimmung, Sättigung, Energie, Soziales, Gesundheit** (mit Balken), Haus (mit eigener Kiste), Besitz (Smaragde),
Ruf bei dir, Geschenke, erledigte Arbeiten, Gespräche und ob die Preise gerade Rabatt/Aufschlag haben.
Dafür muss die Mod **auch auf dem Client** installiert sein (der Server liefert die Daten; ohne Client-Mod gibt es nur den Knopf nicht).

Das Befinden ist keine Deko, sondern echte Logik:
- **Sättigung** fällt seit der letzten Mahlzeit (30 000 Ticks bis 0). Unter 25 % isst der Villager zwischendurch einen Happen aus dem Inventar.
- **Energie** fällt seit dem letzten Aufwachen (20 000 Ticks bis 0), Schlaf füllt sie.
- **Soziales** fällt seit dem letzten Gespräch (15 000 Ticks bis 0), Plauschen in den Pausen füllt es.
- **Stimmung** = 30 % Sättigung, 25 % Energie, 20 % Soziales, 15 % Haus, 10 % Gesundheit, dazu bis +10 für Besitz (Smaragde).
- Wirkung: Stimmung < 50 % → er arbeitet nur noch 3/4, < 35 % → 1/2, < 20 % → 1/4 der Zeit.
- **Preise:** ab 80 % Stimmung kleiner Rabatt (5 %), unter 25 % Aufschlag (10 %).
- **Handel:** unter 10 % Stimmung verweigert der Villager den Handel („zu erschöpft und hungrig“).
- Schleichen + Rechtsklick mit leerer Hand zeigt weiterhin eine Kurzfassung im Chat-Overlay.

### Animationen
Alle Tätigkeiten sind sichtbar: Der Dorfbewohner hält das passende Werkzeug/Gegenstand in der Hand (Hacke, Schere, Spitzhacke, Axt, Angel, Schwert, Goldapfel, Nahrung beim Essen, Baumaterial beim Bauen …), schwingt den Arm, es gibt Block-Bruch-, Angel-, Herz-, Essens- und Gesprächspartikel samt Geräuschen. Eigene Körperposen (Sitzen, Hämmern) gibt es nicht – das würde eigene Client-Modelle erfordern.

### Gedächtnis
- Vanilla-Ruf/Klatsch verfällt 4× langsamer (`Config.GOSSIP_DECAY_DIVISOR`).
- Jeder Villager merkt sich dauerhaft Name, Haus, Tür, Schild, Kisten, Arbeitsplätze, erledigte Arbeiten und Geschenke je Spieler.
- **Schleichen + Rechtsklick mit Smaragd/Diamant/Brot/Goldkarotte/Kuchen** = Geschenk (verbessert dauerhaft den Ruf → bessere Preise).
- **Schleichen + Rechtsklick mit leerer Hand** = Name, Beruf, aktuelle Tätigkeit, Haus, Geschenke, Arbeiten.

## Häuser und Dorfentwicklung

Wie die Glocke das Dorf verankert, wann neue Gebäude entstehen und wodurch ein Dorf wächst.

### Dorfmitte (kompatibel mit Weltgenerator-Mods)
Es wird nichts in die Weltgenerierung eingehängt. Stattdessen erkennen die Villager ihr Dorf über die **Glocke** (Meeting Point) –
das funktioniert für Vanilla-Dörfer und für Dörfer jeder Mod, die normale Glocken/Betten benutzt. Gibt es noch keine Dorfmitte,
legen die Villager im Umkreis von 3–9 Blöcken der Glocke eine an: 5×5-Platz im Bodenmaterial des Dorfes, **Doppelkiste (die Dorfkiste)** und
vier Laternenpfähle. Liegt schon eine Doppelkiste im Umkreis von 12 Blöcken, wird sie übernommen.

### Häuser wie in der Umgebung – nur bei Bevölkerungswachstum
**Wann:** Ein neues Haus wird nur gebaut, wenn die Bevölkerung wächst: wenn jemand kein Bett hat, oder alle Betten belegt sind *und*
es mehr Einwohner gibt als beim letzten Hausbau. Vorher passiert nichts (Brunnen/Felder siehe unten).
**Wie:** Der Maurer wählt zufällig ein bestehendes Haus des Dorfes (um ein Bett herum) und **kopiert es Block für Block**: gleiche Form, Dach,
Fenster, Materialien – auch bei Mod-Dörfern. Das Haus wird so gedreht, dass die Tür zur Dorfmitte zeigt. Blöcke mit Blockentity (Truhen,
Schilder, Arbeitsblöcke) werden nicht kopiert; die eigene Kiste und das Schild setzen die Villager nach dem Einzug selbst.
Findet sich kein abgegrenztes Haus, baut der Maurer ein Standardhaus im erkannten Dorfstil (Boden, Wände, Dach, Treppen, Tür).
**Material:** Die Dorfkiste muss die benötigten Blöcke enthalten (exakt die des Vorbildhauses; Betten und Holztüren beliebig). Fehlt etwas, bekommen
Spieler in der Nähe eine Meldung mit den größten Lücken. `Config.MATERIAL_COST_PERCENT` senkt den Anteil, der wirklich bezahlt werden muss (0 = gratis).
Danach legt der Maurer einen Pfad zur Glocke. Weitere Bauwerke: Brunnen (8 Wandblöcke), Felder (7×7 mit Wasser, Saatgut ≥16 in der Kiste, bis zu 3).
Der Bauauftrag liegt an der Glocke und überlebt Neustarts.

### Stadtentwicklung
| Einwohner | Bauwerk |
|---|---|
| ab 3 | Brunnen |
| ab 6 (und ≥ 1 Feld) | **Tiergehege** (9×9 Zaun mit Tor) |
| ab 12, alle haben ein Haus | **Rathaus** (9×7, hohes Satteldach, im Stil des Dorfes) |
| ab 20, Rathaus steht, Dorf **nicht zu klein und nicht zu verstreut** (Häuser-Radius 14–32) | **Stadtmauer** rund um das Dorf: 5 Blöcke hoch mit Zinnen und Laternen, **Ecktürme (9 Blöcke)**, vier **Tore mit Torbogen** zwischen Tortürmen in der Mitte jeder Seite |
| laufend, nach Dorfreichtum | **Reichtums-Aufbauten**: Laternenpfähle → Marktstand → Denkmal → Springbrunnen → Festplatz |
Häuser entstehen nur bei Bevölkerungswachstum (siehe oben). Alles wird Block für Block gebaut, mit Material aus der Dorfkiste.

### Felder wachsen mit dem Dorf
Der Bauer legt bis zu 6 Felder an (ca. 1 pro 4 Einwohner). Das 1.–2. Feld ist 7×7, das 3.–4. 9×9, ab dem 5. 11×11 (größere Felder bekommen vier Wasserstellen).

### Dorfreichtum
Punktwert aus Einwohnern, Häusern, Feldern, Brunnen, Rathaus, Mauer, Gehege und den Schätzen der Dorfkiste (Smaragde, Diamanten, Gold, Eisen). Bei 60 / 110 / 170 / 250 / 350 Punkten stellen die Maurer jeweils einen repräsentativen Aufbau nahe der Dorfmitte auf (siehe Tabelle). Der Wert steht im Info-Panel und in /villagerplus status.

### Tierhaltung
Im Gehege füttern Dorfbewohner Kühe/Schafe (Weizen), Schweine (Karotten) und Hühner (Samen) aus der Dorfkiste, die Tiere vermehren sich. Der Metzger hält den Bestand klein (>8 je Art), der Schäfer schert die Schafe.

## Arbeit, Vorräte und Handel

Wer welche Materialien beschafft und was Gäste und Händler ins Dorf bringen.

### Berufe
| Beruf | Hauptaufgabe | Nebenaufgabe |
|---|---|---|
| Bauer | erntet & pflanzt neu | backt Brot (3 Weizen), **legt neue Felder an** (Saatgut in der Dorfkiste) |
| Schäfer | schert Schafe | baut Betten (3 Wolle + 3 Bretter) |
| Metzger | schlachtet Überschuss (>8/Art), sammelt Drops | gart Fleisch/Fisch/Kartoffeln |
| Fischer | angelt am Wasser | angelt |
| Rüstungs-/Waffen-/Werkzeugschmied | repariert Eisengolems (Barren: +25 HP, ohne: langsam +5) | schmilzt Roheisen/Nuggets zu Barren |
| Kleriker | heilt Villager, Golems, Spieler | heilt |
| Maurer | **baut Häuser & Brunnen**, stellt Fackeln auf | dito |
| Pfeilmacher | Pfeile (Feuerstein+Stock+Feder), Stöcke | dito |
| Gerber | Bücher (Leder + 3 Papier) | dito |
| Kartograph | Papier (3 Zuckerrohr) | dito |
| Bibliothekar | Bücherregale (6 Bretter + 3 Bücher) | dito |
| Arbeitslose / Dorftrottel | **Träger**: sammeln Items auf, die >5 Min. herumliegen, und bringen sie zur Kiste | dito |

### Rohstoffe: Mine, Holzfällen, Werkstatt
Baumaterial kommt nicht aus dem Nichts. Fehlt der Dorfkiste etwas für einen Bau, trägt das Dorf es auf eine **Wunschliste** ein, und die Dorfbewohner besorgen es:
- **Mine:** Das Dorf legt abseits der Siedlung eine Mine an (Eingang mit Laterne und Schild „Dorfmine“, Treppe nach unten, dann ein Stollen). Maurer (Stein) und Schmiede (Eisen/Kohle) bauen die Blöcke **wirklich ab**: Stein, Erde, Kies, Erze samt angrenzenden Erzadern. Wasser, Lava, Spawner oder herabfallende Blöcke beenden den Stollen, danach wird eine neue Mine angelegt.
- **Holzfällen:** Der Pfeilmacher fällt echte Bäume (von oben nach unten) und pflanzt einen Setzling nach, wenn er einen hat.
- **Werkstatt:** Aus Rohstoffen stellen Maurer/Pfeilmacher nach Item-Namen her: Bretter aus Stämmen, Treppen/Halbstufen/Mauern/Zäune/Tore/Türen aus dem Grundblock, Glasscheiben aus Glas, Steinziegel aus Stein, Stein aus Bruchstein bzw. Glas aus Sand (mit Kohle). Das klappt auch für Mod-Blöcke, die der Vanilla-Benennung folgen.

### Gäste aus fremden Dörfern
Etwa alle 1–1,5 Tage (ab 4 Einwohnern) kommt ein **einzelner Gast** oder – in 30 % der Fälle – eine **Reisegruppe (2–4 Personen)** in der Tracht anderer Biome. Sie gehen zur Dorfkiste, bringen Gastgeschenke (Smaragde + Waren passend zum Beruf), bleiben einen halben Tag (man kann mit ihnen handeln) und ziehen weiter. Gibt es ein freies Bett, lässt sich ein Gast mit 35 % Chance dauerhaft nieder. Gäste arbeiten nicht und zählen nicht zur Bevölkerung.

### Handelskarawane (wandernder Händler)
Alle ~1,5 Tage (ab 5 Einwohnern) kommt ein wandernder Händler zur Dorfkiste und tauscht mit einem **„imaginären“ Dorf** Ressourcen:
er kauft Überschuss (Erde, Kies, Bruchstein über 288, Erze, Nahrung, Wolle …) gegen Smaragde und verkauft Fehlendes von der Wunschliste, Saatgut, Setzlinge fürs Holzfällen, Fackeln – und liefert die ersten Tiere für das Gehege. Danach zieht er weiter.

## Befehle und Kompatibilität

Für aktuelle Details zur Prüfung eigener Gebäude siehe die [Release Notes zu den Gebäudeprüfungen](manual-building-checks.md). Die folgende Referenz enthält auch Befehlsbeispiele aus älteren Ständen.

### Befehle
- `/villagerplus status` listet Dorfbewohner (Tätigkeit, Stimmung, Haus) und das Dorf (Kiste, Bauten, Auftrag, Mine, Wunschliste) in der Nähe.
- `/villagerplus tafel [uebersicht|details|expeditionen]` zeigt die Dorftafel (siehe unten) auch per Befehl.

### Kompatibilität mit anderen Mods
- Unterklassen von `Villager` und eigene Namen aus anderen Mods werden mitverwaltet.
- Fremde Berufe: per Datapack-Tag `villagerplus:job/<farmer|shepherd|butcher|smith|cleric|mason|fisherman|fletcher|leatherworker|cartographer|librarian>` (Registry `villager_profession`) einer Tätigkeit zuordnen; ohne Tag erkennt die Mod Schlüsselwörter im Berufsnamen („farm“, „smith“ …), sonst arbeitet der Villager als Träger.
- Entity-Tag `villagerplus:ignored`: Villager-Typen, die nicht verwaltet werden sollen.
- Holz/Wolle anderer Mods gilt über die Vanilla-Block-Tags als beschaffbar. Die Mixins nutzen `@WrapOperation` und sind optional (`require = 0`).
- Getestet mit Overhauled Villages (CTOV) 4.1.0 (+ Lithostitched, Cloth Config).

### Kompatibilität mit Dörfern aus Weltgenerator-Mods (z. B. Overhauled Villages)
Häuser werden über das **Struktur-Teil** (Jigsaw-Piece) des nächstgelegenen Hauses abgegrenzt und 1:1 kopiert (Form, Dach, Materialien), egal wie groß oder verschachtelt. Hügeliges Gelände wird eingeebnet. Beute-Kisten der Dörfer werden nie als Dorfkiste übernommen.

### Aus dem Quellcode bauen

Mit JDK&nbsp;25 aus dem Projektordner `./gradlew build` ausführen (Windows: `.\gradlew.bat build`). Die lokal gebaute JAR liegt unter `build/libs/`; ihr Versionsstand hängt vom Checkout ab. Zum Spielen ist die JAR unter [Releases → Assets](https://github.com/cvvluis/Villager-Repurposed/releases) der einfachste Weg.

<details>
<summary>Frühere Build- und Sprachhinweise</summary>

`gradlew.bat build` mit JDK 25 → `build/libs/villagers-repurposed-0.7.2.jar` in den `mods`-Ordner. Werte stehen in `Config.java`.

---

</details>

[↑ Zum Handbuchanfang](#dorfhandbuch)
