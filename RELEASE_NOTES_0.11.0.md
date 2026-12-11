# Villagers Repurposed 0.11.0

Fabric · Minecraft 26.2 · Java 25

Added a fifth zone type to the village board: **Protected** (`protected`). Villagers cannot build, fell trees, dig, mine or extend main village paths inside it. Protected zones are marked in red and removed like other zones.

- **Site diagnostics:** The bell saves the last house-site search. The board and status command summarise why plots failed, such as slope, zoning or an obstructed footprint.
- **World changes:** `WorldCaches` clears anchor, builder, job, village and protected state when the server stops.
- **Village square and board:** New squares add palette paving, a well, benches, lanterns and flowers. The starter chest’s contents move to the new village chest. Operators can use the wayfinding teleport link, and the action bar can be disabled with `-Dvillagerplus.boardWayfinding=false`. Site selection favours the centre of homes and beds. A more compact square (about 17×17) adds paving, a well and decorations, with the board and a biome-coloured flag at the edge. The status/board commands and a rate-limited action bar help find it. Sneak-right-click or use **Move Board Here** on the map to pin it to a safe spot. `/villagerplus platz neu` lets an operator place a second square. Paved-over roads stay in the road network, construction nudges only entities inside the footprint to safe edges, and existing squares are upgraded rather than demolished.
- **Village bell:** Moving a linked bell requires confirmation. Sneak-break preserves its village data, including networks, markets, journals, projects, roads and quotas, and relocates its coordinates. Only the same dimension is supported, at a safe distance from other villages. Neighbour bells, board blocks and journal history do not move. Inter-dimensional moves are rejected. Creative copies do not duplicate village data; managed bells resist explosions.
- **Relief map:** The large board skips rebuilding its relief while the map raster is unchanged.
- **Release JAR:** Most development checks and `de/villagerplus/dev/**` are excluded. Classes referenced by production code, including `G02SupplyTrace`, `AutoTest` and `G01VillageSpacingChecks`, remain.

`gradle build` passed. Protected zones, site diagnostics and moving a bell still needed in-game checks against real village data.

Recipe lookups are indexed at server startup; profession tags and E04 role tags use stable lookups.
