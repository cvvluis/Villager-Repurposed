# Villagers Repurposed 0.10.8

Fabric · Minecraft 26.2 · Java 25

This release combines the 0.10.1–0.10.8 playtests. It addresses a freeze when entering a village in the large modpack.

## Village entry freeze

Entering a village in the large modpack could stall the server in `VillageMap.grid` / `classifyFine`. `hasChunkAt` checked only the centre of a map cell, while `getHeight` and `getBlockState` called `getChunkBlocking` to generate neighbouring columns.

- The map, relief and text map read only fully loaded chunks through `getChunkNow`. Each call classifies up to 480 cells with four samples each. Results with all cells known are cached for ten seconds; partial results for five. Failed samples are no longer retried every 20 ticks.
- Roads, building sites and work systems use the same non-blocking height checks.
- The watchdog no longer treats `managedBlock` or `pollTask` as harmless pauses if a stack is blocked in `getChunkBlocking`. The client watches frames, with a three-second threshold.
- Relief rendering uses the entity translucent render type, since Iris does not recognise `minecraft:pipeline/debug_quads`.

Compiled only; not measured in the full modpack.

## Other changes since 0.10.0

- **Food and masonry (0.10.1):** Village-wide harvesting, emergency fishing, bounded food delivery to shared storage, hungry residents first at lunch, and idle masonry help when plans need cobblestone.
- **Chunk retention (0.10.2–0.10.3):** Keep at most one village per dimension with already-loaded chunks only; remove old force-loads. Disable it with `-Dvillagerplus.keptVillages=0`.
- **Village notification (0.10.4):** The toast can disable itself on error without suppressing chat. Turn it off with `-Dvillagerplus.toast=false`.
- **Building templates (0.10.5):** Village house, town hall and smithy. Only the house was enabled for new tall homes.
- **Stall reporting (0.10.6–0.10.7):** Writes thread stacks to the server/client stall files, at most three per launch. The client reports only while a world is running.

`gradle build` passed. Remaining full-modpack checks: village entry without a freeze, relief rendering with Iris, and the board filling in progressively.
