# Masterprompt zur Fortsetzung: Villagers: Repurposed
Du übernimmst **Villagers: Repurposed** auf Minecraft **26.2**, **Fabric** und **Java 25**. Ziel ist der vollständig implementierte und nachgewiesene Nutzer-Masterprompt. Arbeite nicht nur die nächsten zwei Bugs ab. Beginne mit [HANDOFF.md](HANDOFF.md), dann dem [Original](docs/master-prompt.md) und dem [Audit](docs/master-prompt-audit.md). Nutze den Übergabe-Branch als eingefrorene Quellbasis; die SHA-geprüfte 0.11.17 ist die Referenz für tatsächliches Verhalten. Vermische beide nicht. Prüfe bei jedem Paket neue Nutzernachträge; dein Auftrag beginnt erst, wenn Luis dich ausdrücklich starten lässt.

## P0: Selbst gebaute Gebäude wirklich nutzbar machen
Nutzerwunsch: per Command ein selbst gebautes Gebäude als Rathaus, Wohnhaus, Lager usw. festlegen können. Nicht nur umbenennen. Verwende das Rathaus-Prototyp-Kit. Mach die Auswahl bequem (zwei Ecken, bewusst ausgewählte Dorf-Glocke, sichere Vorschau/Fehlerhinweise; Koordinaten-Variante als Fallback). Speichere Typ/Bereich/Kennung pro Dorf mit Listen- und Entfernen-Befehl, ohne Blöcke, Kisteninhalte oder Eigentum zu ändern. Keine automatischen Blueprint-Reparaturen, Abrisse oder Überbauung im zugewiesenen Bereich; bestehende bezahlte Projekte, volle Gebäudeflächen und andere Dörfer dürfen nicht überschrieben werden. Nur erlaubte Rollen und geladene Bereiche verwenden. Stale/ungültige Registrierung erkennbar machen, nicht auf Verdacht Chunks laden.
- Rathaus zählt fürs Dorf; die Funktionswirkung muss den Neustart überleben und beim Entfernen korrekt verschwinden. Vorhandenes generiertes Rathaus bleibt gültig.
- Wohnhaus: zugängliche reale Betten zuordnen und bewohnbar machen; Privatkiste nur sicher und mit wirklichem Eigentümer, Zugang nicht blockieren. Kontrollen für unbedachte Türschwellen, verschiedene Stockwerke, Fremdkisten und zu knappe Räume.
- Lager/Kornspeicher/Werkzeugkammer: echte geeignete Behälter und Warenregeln; keine Beuteauflösung, kein Umgehen von Sperren oder fremdem Eigentum, keine doppelte Registrierung von Kistenhälften.
- Schule/Küche/Bahnhof: Schüler, Köche und Transport müssen die vorhandenen passenden Arbeitsplätze nachweislich benutzen können. Verarbeite realen Bestand, nicht nur UI-Status.
- Gehege/Feld/Brunnen/Mauer/Aussicht/weitere Typen des Originalumfangs: jeweils native Funktion und Status prüfen. Keine Platzhalter als fertig verkaufen.
- Native Abnahme: anlegen, richtige Nutzung, nichtberechtigte Befehle, Konflikte, Neustart, Entfernen ohne Zerstörung. Mindestens ein echter Gameplay-Pfad pro Typ; im Client anklicken/ansehen, sobald der Nutzer eine erlaubte Grafik-Sitzung bereitstellt.

## P1: Nutzerbugs und sichtbarer Spielfluss
- **Städteprojekte**: sicher starten, echte Kombination aus lokalem Fortschritt und Gegenabschnitt, Planung/Materialmangel/ungeladen/fehlende Glocke klar unterscheiden. Frischer Straßenbau >640 X+Z bleibt ehrlich getrennt von Fernhandel und reaktivierbaren Altwegen. Reale verknüpfte Straßenabschnitte, Schienenabschluss, Transporte, Brücken und keine Fake-Fortschritte beweisen.
- **Fernverbindungen**: Kartenlinks, Gäste und Grüße auch bei ungeladenem Ziel. Keine pauschale Voraussetzung „Ziel ist schon geladen“. Nur autorisierte begrenzte Tickets, sichere Landestelle, Quittung an genau das ausgewählte Dorf, keine Dauerlast. Lieferstatus und sofortige zulässige Stimmungsänderung sichtbar; Warentausch bei kalter Hauptkiste, legitimer Zusatzkiste, unbekanntem Bestand und geteiltem Lager prüfen. Cooldowns korrekt und nachvollziehbar.
- **Dorftafel/GUI**: echte Screenshots und Klicktests mit üblichen GUI-Skalierungen; Überschneidungen, Scroll/Map-Zoom, stabile Zeilenauswahl, direkt sichtbarer Status und Aktionen prüfen. Teleportknopf zu bekanntem Dorf; keine fehlenden Ziele ins Leere. Bestehende Commands und Berechtigungen prüfen; Zusatzlager per angeguckter Kiste, echtes Villager-Inventar mit Rein-/Rauslegen, nützliche gezielte Dorf-/Arbeits-/Projektdiagnose.
- **Sichtbare Arbeit und Privatkisten**: echte Aktivität/Tool/Material stabil, kein Flackern bei kurzen Pausen, keine erfundenen Arbeitsschritte. Sichere natürliche Kistenplatzierung und Nutzung für Mahlzeiten belegen. Pauls Nachbarschaftskonflikt und Emils unbedachte Türschwelle nicht durch Lockerung erzwingen. Architektur/Wege prüfen, bevor Standorte freigegeben werden.
- **Bau und Besiedlung**: organischer Bau ab kleinem Dorf, mit echter Rohstoffbeschaffung und erkennbaren Gebäuden; V3-Lager in allen Varianten; sichere Mine/Trassen, sichtbarer Abriss und Wiederherstellung sowie funktionsfähige Rollen, Caravans und Markt gemäß Original.

## P2: FPS, TPS und belastbare Abnahme
- Miss **FPS im erlaubten Grafikclient** und **Server-MSPT/TPS** getrennt. Headless/Profil-Stichproben/Operationen sind kein FPS-Beweis. Für Timing vergleichbare Welten und Szenen, Warmup, A/B bzw. ABBA, p50/p95/Spikes, gleiche Spieler-/Villagerzahl, Shader und Einstellungen. Profil und Praxis auseinanderhalten. Keine Budgetkürzung, Spawn-Abschaltung, Cache-Einführung oder Sicherheitseinschränkung ohne belegten Netto-Nutzen.
- Bevor du Laufzeiten auswählst, definiere messbares Ziel und realistische Wartezeit. Bei bestätigtem Stillstand Ursache sichern und beheben, nicht 60.000 Ticks zuschauen. Unabhängige Aufgaben parallel und geeignete starke Modelle gezielt; keine doppelten Läufe, keine unnötigen Dev-Chats.
- Testmaterial nur nach belegtem Engpass, kontrolliert und ausdrücklich als bereitgestellt markieren. Nicht oberflächlich als organische Beschaffung, echte Abrechnung oder Welt-Fortschritt ausgeben. Keine Gratisproduktion oder Lockerung von Eigentums-/Schutzprüfungen. Nicht auf Heimatserver oder persönlichen Spielständen testen.
- Kleine schnelle Regressionstests bündeln und native Fabric-Prüfung durch tatsächlichen Spieler-/Server-Einstieg ergänzen. Status im Audit nur bei echtem Beleg hochstufen. Version intern vor finalem Build setzen und exakt die getestete JAR liefern. Nicht ständig neue Playtests senden. Je Playtest ein gebündeltes englisches Changelog; GitHub-Release/Tag nur für eine ausdrücklich erneut angefragte Version. Die einmalige Übergabe ist keine Freigabe für künftige Veröffentlichungen.

## Offene Zeilen im ursprünglichen 62-Punkte-Audit
Stand: 30 teilweise / 15 ungeprüft; 17 implementierte Zeilen bleiben als Regressionen gültig. Der kurze Index unten ist keine Änderung des Originalumfangs. Lies zu jeder Zeile die jeweilige Beweislücke im Audit.

### Teilweise (30)
- **G01**: Orderly organic village/CTOV generation with larger spacing between houses, front gardens, trees, pastures and plots.
- **G02**: Every village, even with 2–3 residents, has a step-by-step infrastructure assignment from the start.
- **G03**: The central building-material warehouse accepts only building material.
- **G04**: The granary holds raw/cooked food, crops, meat and ingredients.
- **G05**: Separate tool/weapon/armor chamber, including repair goods.
- **G06**: School with classroom/benches, teaching of children and profession XP.
- **G07**: Kitchen/bakery with cooking pot, cutting board and ovens.
- **G08**: Later a train station/locomotive shed as a rail terminal.
- **G09**: Mix of small/medium/multi-story houses and functional buildings; palettes are based on the CTOV assets actually installed.
- **G10**: Market and town hall are central and leave expansion areas free; decorate the village center more richly.
- **G11**: Physically dismantle disruptive buildings, return material, restore the area and rebuild where suitable.
- **G12**: Terraced mine entrances, safe navigation without teleportation glitches or getting stuck.
- **G15**: Villages keep developing continuously and according to need without a player build assignment; a wall encloses the original buildings and new buildings.
- **D03**: From Trade Partner on, road builders of both villages build toward each other, clear 3 blocks of width and level the ground.
- **D04**: Fixed biome-appropriate cobblestone/gravel road with curbs, bridges over rivers/ravines and regular lamps.
- **D05**: Caravans use completed roads.
- **D07**: Visible construction from real resources: rails, powered rails, redstone supply and roofed stations at both ends.
- **D08**: Automatic real chest minecarts transport harvest/wood/ingots; passenger trains carry commuters/market visitors.
- **B01**: Professions procure raw materials, craft the required work blocks at a crafting table and place them themselves.
- **B02**: Visible preparation with scaffold/crafting table, foundation excavation/cobblestone, framework/supports, walls/windows/doors, roof, interior furnishing/decoration/scaffold removal.
- **B05**: Every resident has a private chest that community carriers do not take from.
- **K03**: Temporary edge camp with tent, fire, stakes and an armed guard.
- **J01**: When food < residents × 5, the farmer independently expands fields including water/fences; harvest goes to the food store.
- **J06**: Stonemason/miner works in the active mine with supports/torches and produces gravel for roads/railway.
- **J08**: Road/rail builder repairs and builds roads, rails, bridges and pillars.
- **J12**: Guard/lookout/adventurer staffs towers, patrols roads/railway, fights mobs and rings the alarm during raids.
- **R01**: Loaded vanilla/Fabric recipe management for all available craftable items including rails/minecarts/levers, correct ingredients/tags/components and leftover containers.
- **R02**: For permanently missing raw materials, a biome-appropriate substitute palette or caravan procurement with visible delivery.
- **E02**: Hunger/mood directly affect work speed; end-of-work-day gathering in a real Village Taverns tavern with cooked meals.
- **E04**: Tools/freight visible in hands; own skins for traders/guards/train drivers/adventurers, compatible with Fresh Animations/EMF/ETF.

### Ungeprüft (15)
- **B03**: Block placement shows tool/arm swing, sound and particles; dismantling shows continuous cracks 0–9 and tool swing.
- **K01**: Own trader skin with travel clothing, backpack, hat.
- **K04**: Visibly carry real goods from the donkey chest to the matching village storage; buy surplus for actual emeralds.
- **J05**: Lumberjack visibly fells real trees, collects drops, replants, protects built-in wood and creates plantations after clear-cutting.
- **U01**: In-world block with rustic wooden frame, dynamic village name, uneven pinboard/parchments and 3D lanterns/iron fittings.
- **U02**: Header with village name/coordinates and manual renaming.
- **U03**: Interactive map, operable zoomed/panned and centered on the complete village.
- **U04**: Click buildings, assign, demolish and move them; show mine/school/warehouse/construction sites.
- **U05**: Mark zones on the map by drag and drop and save them.
- **U06**: Neighbors/contracts tab with relation, road/rail status and trade balance; the player approves major projects.
- **U07**: Sliders for profession quotas and child apprentice assignment.
- **U08**: Separate storage overviews/filters and target quantities; villagers deliver only up to the target, surplus stays private.
- **A04**: Activation also in Survival; residents do not stand idle in the center permanently.
- **E01**: Rented market stalls with visible goods; villagers buy food/tools/breeding stock from one another out of their private emerald holdings.
- **E03**: Talk tab shows task, target coordinates, hunger/mood, private chest contents and missing building material.

### Regressionen (17 implementiert)
G13, G14, D01, D02, D06, B04, K02, J02, J03, J04, J07, J09, J10, J11, A01, A02, A03.
