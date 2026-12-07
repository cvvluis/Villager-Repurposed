# Villagers: Repurposed 0.11.6 playtest

Fabric · Minecraft 26.2 · Java 25

This playtest adds the following changes on top of 0.11.5:

- **Increase villager resource output.** Resource-producing work uses a 150% default yield. Set `-Dvillagerplus.resourceYieldPercent=100..1000` to choose another percentage. The bonus applies to successful gathering paths, not recipes, transport, or depot refunds. Travel, route access, field readiness and village stock limits still affect delivery speed.
- **Recognize more ores.** Mining checks the conventional `c:ores` block tag as well as the older `_ore` name pattern. The mine still follows its tunnel and connected-vein route; it does not search arbitrary unvisited terrain.
- **Give items directly to residents.** Villagers have 27 inventory slots. Sneak and use the main hand on a villager to transfer the accepted part of the stack. Reserved construction cargo is protected.
- **Supply public storage.** Players can insert items into registered public storage containers, including warehouse overflow storage. Private chest ownership and automation rules remain enforced.
- **Use functional warehouse storage.** New marked storage plans use a versioned biome-family NBT layout; paid barrels are registered as public storage and no free double chests are added at completion. Existing saved plans keep their saved layout.
- **Keep the portable village board recoverable.** Villager pickup jobs leave the bound board item for the player while it is being moved.
- **Resume started farm deliveries.** A farmer with a started food-deficit delivery keeps that delivery through the other work phase until it is deposited or an explicit blockage is reached.

## Verification

Java 25 clean build and 18 affected dev-server groups passed (3,308 fixture checks), including language keys, inventory transfer, item pickup, public storage, warehouse template construction, mining yield, surface stone, gravel, forestry, farm planning, crop restoration and food-chain behavior. In three fresh seed-4242 taiga server runs (30 × 2,400 ticks each), one granary finished at tick 55,499; the other two granaries and all three storage plans were unfinished by the 72k-tick horizon. This small sample does not establish reliable natural completion or a measured cadence improvement from the yield increase.

No game client or full modpack was tested. Visual appearance, client-side item-giving interaction and broad mod compatibility remain unverified. Natural runs are a small sample and do not establish reliable village completion.
