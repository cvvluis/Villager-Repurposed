# Villagers Repurposed 0.10.9

Fabric · Minecraft 26.2 · Java 25

- **Role skin rendering:** The vanilla `villager.png` base and the role overlay merge into one dynamic texture on a resource reload. Role-bearing adults intentionally skip profession and biome layers. The old `RoleSkinLayer` is removed; role is resolved once in `extractRenderState`. This avoids drawing the model twice, including in the shader shadow pass.
- **Project tools:** `RecipeCrafting.assign` takes one storage snapshot per call. `PlanStoneSupply` caches negative pickaxe recipe checks for about four seconds per village when stock has not changed.

`gradle build` passed. Role rendering and timely pickaxe crafting were not checked in-game.
