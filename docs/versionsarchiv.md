# Release History Archive

[← Project overview](../README.md) · [Village handbook](dorfhandbuch.md) · [Current release notes](https://github.com/cvvluis/Villager-Repurposed/releases)

These notes came from older README revisions. They describe the builds at the time, not the current playtest. Use the published releases for current downloads and testing notes.

## Translatable texts (historical, unreleased at the time)

Player-facing messages and village board buttons gained translation keys in `assets/villagerplus/lang/de_de.json` and `en_us.json`, with the client language choosing German or English. A client without the mod can display raw keys such as `message.villagerplus.festival`. At the time, some plain-string statistics, demolition and relocation messages, and profession names remained German in both locales.

## 0.10.8: The village map no longer loads chunks (Playtest 11)

Entering a village in the large modpack could stall the server in `VillageMap.grid` / `classifyFine`. `hasChunkAt` checked only the centre of a map cell, while `getHeight` and `getBlockState` called `getChunkBlocking` to generate neighbouring columns.

- The map, relief and text map read only fully loaded chunks through `getChunkNow`. Each call classifies up to 480 cells with four samples each. Results with all cells known are cached for ten seconds; partial results for five. Failed samples are no longer retried every 20 ticks.
- Roads, building sites and work systems use the same non-blocking height checks.
- The watchdog no longer treats `managedBlock` or `pollTask` as harmless pauses if a stack is blocked in `getChunkBlocking`. The client watches frames, with a three-second threshold.
- Relief rendering uses the entity translucent render type, since Iris does not recognise `minecraft:pipeline/debug_quads`.

Compiled only; not measured in the full modpack.

## 0.10.7: No false stall report during world startup (Playtest 10)

The client stall reporter now checks only while a world is running. World creation and loading naturally pause the client loop, which 0.10.6 misreported.

## 0.10.6: Stall reporting (Playtest 9)

Diagnostics only. A server or client freeze lasting more than eight seconds writes thread stacks to `logs/villagerplus-stall-server.txt` or `logs/villagerplus-stall-client.txt`, up to three reports per launch. Paused singleplayer does not count. The cause of the modpack freeze was still unknown at the time.

## 0.10.5: Three hand-built templates (Playtest 8)

- Added a village house (`haus_dorf`, 14×13), a town hall with porch (`rathaus_dorf`, 22×23), and a smithy with living space (`schmiede_dorf`, 19×15). Builders use real stock and can substitute obtainable materials, including cobblestone stairs when original stair or roof materials are unavailable.
- The templates omit lava, bells, ladders, pots, carpets, signs, workstations and similar blocks, and have no hidden foundation below the floor.
- Only the village house was enabled for new tall two-storey plans (roughly every sixth new house). Existing plans and town halls retained their previous designs; the other two templates remained in the library.

Development server test groups only, not a rendered client or a natural build.

## 0.10.4: Village toast crash guard (Playtest 7)

The animated toast disables itself if it throws, leaving the chat notification. Set `-Dvillagerplus.toast=false` to disable it entirely. The root crash cause was unknown, and the change was compiled on the development server but not checked in a client.

## 0.10.3: No new force-loaded chunks (Playtest 6)

The second large-modpack lag hotfix removed permanent `/forceload` from the mod. Short-lived tickets may hold only already-loaded chunks near the next village, not when a player is nearby or the server averages over 40 ms per tick. Existing force-loads from 0.10.0–0.10.2 are released during play. Use `-Dvillagerplus.keptVillages=0` to disable retention. Development server verification only.

## 0.10.2: Reduced server load (Playtest 5)

The previous build held all known villages loaded. This hotfix kept at most one village per dimension, closest to the nearest player, within a smaller radius. Others resume normal player-range ticking. In this build, releasing a village could also release manually force-loaded chunks in its area. Set `-Dvillagerplus.keptVillages=N` (default 1, zero for none). Not measured in the large modpack.

## 0.10.1: Food supply and more masonry work (Playtest 4)

Development server groups, fixtures and unattended natural runs only. No natural building had completed; fencing wood still blocked a field plan in the hunger fixture. Nine test groups remained red.

- **Food:** Farmers harvest ripe crops throughout the village and may fish during a shortage. Food can reach the village chest through a bounded transfer before a granary exists. Hungry residents get priority at lunch, and a blocked pen no longer blocks a field plan.
- **Stone and timber:** Idle residents and free masons gather cobblestone when plans are waiting. Support for timber and batches of planks was added.
- **First building:** Added a workflow and test group for the first building. Residents could tick without players in a radius-two chunk lease.

## 0.10.0: More stable villages (Playtest 3)

Development server tests, synthetic fixtures and unattended natural runs only. Neither a client nor a complete modpack was tested, and no natural build had finished; wood and cobblestone remained bottlenecks.

- Villagers are rescued when real navigation cannot find a route back to the village road. Deep terrain counts only after 3,600 ticks or after a fall.
- Quarrying prioritises reachable stone and remembers blocked regions. Miners deliver needed stone. Mines avoid an oak-plank blockage and constrain movement only inside the shaft. Forestry requires a way back.
- Sloped sites can use terraces and clear trees. Projects start with obtainable palettes. House searches persist their cursor.
- Butchers smoke raw food from the granary; house signs are no longer placed twice. Farmers honour Serene Seasons, except the first field may sow wheat out of season.
- Tested runtime job mapping with More Villagers and Village Taverns, Serene Seasons tags, and Towns and Towers villages. The server also ran without Farmer’s Delight, Chef’s Delight or Serene Seasons.

## 0.9.0: Trade networks, village shrines and markets

- **Plaza and shrine:** An octagonal plaza in the village palette includes a roofed shrine, seating, lights, a chest and board. Existing homes are protected rather than moved. New buildings keep five clear blocks from the plaza or shop footprint, including awnings.
- **Village journal:** Added trade, wellbeing and construction logs, a resident filter, and trade-volume ranking. Events survive restarts. Separate limits keep 96 wellbeing, 128 trade and 128 building events.
- **Shops:** Up to three private shops at eight residents per shop. The first prefers an adult. Children may be assigned a later shopkeeper career. Shops use real stock and do not recruit essential workers.
- **Purchases:** Shopkeepers buy community stock with private emeralds, and residents buy during lunch opening hours. Stock, money and private chests change without generating emeralds. Shops can pass to a successor; unrelated blocks are not overwritten.
- **Neighbours:** Three fictitious partners and up to twelve real links. A village map can link two loaded villages in the same dimension within 3,000 blocks. Barter checks room and equal value; routes, guests and greetings have reciprocal cooldowns.
- **Caravans:** A named merchant leads two loaded donkeys and prefers starting 70–100 blocks from the bell. Donkeys unload visible stacks into village storage; full storage makes them wait. Trades and gifts affect relationships. Missing loaded landing spots can trigger a nearer fallback or a later retry.
- **Nameplates and paths:** Nearby villagers get compact two-line labels with profession and stars. Main paths are three blocks wide and change only suitable loaded ground, protecting homes, fields and water. No automatic bridges or tunnels.
- **Population growth:** New houses need growth and housing demand. An observation window prevents initial loading from counting as growth. The historic cap was 128 residents.

### Historical test notes

The CTOV test used CTOV 4.1.0, Lithostitched 1.8.0 and Cloth Config. A large desert village was at 7328 / −416, its bell at 7333 / 78 / −423 and the new plaza at 7397 / 66 / −450. The old area near −338 / −303 contained earlier fixtures.

Developer-only Loom commands: `/vpkaravane`, `/vptest090 run`, `/vptest090 verify`, `/vptest090 board`. Synthetic fixtures at 12000 / 201 / 12000 checked logic and inventory conservation; a separate CTOV run checked autonomous behaviour. Historical reference: `TEST-REPORT-0.9.0.md`.

## 0.7.0: Village board, expeditions and schools

- **Village board:** Right-click the sign beside the village chest. Overview shows a map, residents, key buildings and supply bars. Details shows numbers; Expeditions shows reports. Sneak-right-click opens Expeditions directly in this version.
- **Expeditions:** At six residents, one to three eligible villagers with a profession and at least 14 hearts can leave for half a day roughly every 1.5 days. Risk depends on health and skill. Survivors return loot to the village chest or warehouse and heal while sleeping.
- **Skills and school:** At 150 / 500 / 1,200 / 2,600 / 5,000 completed tasks, a level adds 12% speed and extra yield. At five residents the village can build a school with its own materials. Children grow up three times more slowly and gain experience in lessons.
- **Warehouses:** When the village chest fills, villagers plan a seven-chest shed, move overflow there and can extend it. Builders retrieve requested goods from storage. This reference did not impose quantity caps or discard items.
- **Supply and money:** Workers compare shortages across food, wood, stone and metal. Wages come from the village chest; visitors rarely bring an emerald; traders pay at most six per visit. If traders cannot supply unavailable blocks, house plans choose an obtainable substitute.
- **Mines and homes:** Mines gained side tunnels, timber supports, lights and safe-floor checks. Houses picked and could mirror one of six nearby house designs.
- **Scheduling:** This version held villages and active mines with force-loading when `Config.KEEP_VILLAGES_LOADED` was set. It used the `Config.TICK_BUDGET_NANOS` budget with reduced scheduling under load and cached lookups. Historical `/villagerplus perf` measurements were about 21–36 μs per tick across 33–155 villagers.
- **Job succession:** At eight residents, an unemployed or surplus villager can replace the last mason, fletcher or farmer.

[Project website](https://cvvluis.github.io/Villager-Repurposed/) · [More projects by Luis](https://cvvluis.github.io/) · [Star on GitHub](https://github.com/cvvluis/Villager-Repurposed/stargazers)
