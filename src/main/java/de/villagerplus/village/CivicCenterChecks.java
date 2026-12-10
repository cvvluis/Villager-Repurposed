package de.villagerplus.village;

import de.villagerplus.build.Blueprints;
import de.villagerplus.build.Palette;
import de.villagerplus.build.ZoneAwareSites;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** World checks for centre-first civic building and plaza placement. */
public final class CivicCenterChecks {
    private CivicCenterChecks() { }
    private record Cell(BlockState state, CompoundTag data) { }

    public static int run(ServerLevel level, VillageRef ref) {
        Map<BlockPos, Cell> before = new LinkedHashMap<>();
        java.util.Optional<BlockPos> originalChest = ref.data().chest;
        java.util.Optional<BlockPos> originalBoard = ref.data().extra.board;
        BlockPos center = ref.bell().offset(40, 0, 40);
        int min = -61, max = 61;
        for (int x = min; x <= max; x++) for (int z = min; z <= max; z++) for (int y = -2; y <= 14; y++) {
            BlockPos pos = center.offset(x, y, z).immutable(); level.getChunkAt(pos);
            BlockEntity be = level.getBlockEntity(pos);
            before.put(pos, new Cell(level.getBlockState(pos), be == null ? null : be.saveWithFullMetadata(level.registryAccess())));
        }
        try {
            for (int x = min; x <= max; x++) for (int z = min; z <= max; z++) {
                level.setBlock(center.offset(x, -1, z), Blocks.GRASS_BLOCK.defaultBlockState(), 2);
                for (int y = 0; y <= 6; y++) level.setBlock(center.offset(x, y, z), Blocks.AIR.defaultBlockState(), 2);
            }
            // A civic obstruction occupies the exact map centre. Both searches must find a nearby usable plot around it.
            level.setBlock(center.below(), Blocks.COBBLESTONE.defaultBlockState(), 3);
            BlockPos townHall = ZoneAwareSites.findCentral(level, ref, Blueprints.TOWNHALL, center,
                net.minecraft.util.RandomSource.create(991), 32, -7, 7, -7, 7, 10, p -> true);
            require(townHall != null && !townHall.equals(center) && townHall.distSqr(center) < 30 * 30,
                "town hall search stays near the measured civic centre and avoids its blocked footprint");

            BlockPos plaza = Plaza.findCentralSite(level, center, ref.bell(), ref.bell().asLong());
            require(plaza != null && plaza.distSqr(center) >= 12 * 12 && plaza.distSqr(center) < 34 * 34,
                "plaza search moves around existing central construction and stays in the inner village");
            int expansionChecks = checkExpansionStaysFree(level, ref, center, plaza);
            int layoutChecks = checkBroadPlazaLayout(center);
            int details = decorateWithoutFountain(level, ref, center.offset(40, 0, 0));
            int compactCenter = checkCompactCenterAccessibility(level, ref, center.offset(0, 0, 30));
            return 2 + expansionChecks + layoutChecks + details + compactCenter + checkSavedDepotResolution();
        } finally {
            ref.data().chest = originalChest;
            ref.data().extra.board = originalBoard;
            ref.dirty();
            before.keySet().forEach(level::removeBlockEntity);
            before.forEach((pos, cell) -> level.setBlock(pos, cell.state(), 3));
            before.forEach((pos, cell) -> {
                if (cell.data() != null) {
                    BlockEntity be = BlockEntity.loadStatic(pos, cell.state(), cell.data().copy(), level.registryAccess());
                    if (be != null) level.setBlockEntity(be);
                }
            });
        }
    }

    /** Cold chunk readiness must not turn a remembered public depot into a replacement search. */
    private static int checkSavedDepotResolution() {
        BlockPos anchor = new BlockPos(15, 70, 0), mate = anchor.east();
        var facing = net.minecraft.core.Direction.NORTH;
        var left = net.minecraft.world.level.block.state.properties.ChestType.LEFT;
        var right = net.minecraft.world.level.block.state.properties.ChestType.RIGHT;
        var type = net.minecraft.world.level.block.ChestBlock.TYPE;
        var chest = Blocks.CHEST.defaultBlockState().setValue(net.minecraft.world.level.block.ChestBlock.FACING, facing);
        var visited = new ArrayList<BlockPos>();
        require(Villages.centerChestChunkPending(anchor, p -> { visited.add(p); return null; })
            && visited.equals(List.of(anchor)), "unloaded saved centre retains the anchor without probing a guessed neighbour");
        visited.clear();
        require(Villages.centerChestChunkPending(anchor, p -> { visited.add(p); return p.equals(anchor) ? chest.setValue(type,left) : null; })
            && visited.equals(List.of(anchor,mate)), "only the connected unloaded half defers replacement");
        require(Villages.centerChestChunkPending(mate, p -> p.equals(mate) ? chest.setValue(type,right) : null),
            "stored right half also preserves its opposite unloaded connection");
        require(!Villages.centerChestChunkPending(anchor, p -> Blocks.AIR.defaultBlockState()),
            "a fully read missing anchor still permits regular centre recovery");
        require(!Villages.centerChestChunkPending(anchor, p -> p.equals(anchor) ? chest.setValue(type,left) : Blocks.AIR.defaultBlockState()),
            "a definitely broken linked half still permits regular centre recovery");
        visited.clear();
        require(!Villages.centerChestChunkPending(anchor, p -> { visited.add(p); return chest; })
            && visited.equals(List.of(anchor)), "a loaded single chest does not check unrelated columns");
        return 6;
    }

    /** G10: the central plaza/town-hall search leaves the prepared house expansion pad free (no chunk loads, saved state restored). */
    private static int checkExpansionStaysFree(ServerLevel level, VillageRef ref, BlockPos center, BlockPos firstPlaza) {
        Map<String, Long> original = ref.bellEntity().getAttached(de.villagerplus.VillagerPlus.ROADS);
        try {
            Map<String, Long> state = new java.util.HashMap<>(original == null ? Map.of() : original);
            state.put(Roads.EXPANSION + "geometry", Roads.EXPANSION_GEOMETRY_VERSION);
            state.put(Roads.EXPANSION + "ready", 1L);
            state.put(Roads.EXPANSION + "x", (long) firstPlaza.getX());
            state.put(Roads.EXPANSION + "z", (long) firstPlaza.getZ());
            state.put(Roads.EXPANSION + "surface", (long) firstPlaza.getY());
            ref.bellEntity().setAttached(de.villagerplus.VillagerPlus.ROADS, state);
            Development.ExpansionParcel pad = Roads.preparedExpansionParcel(ref).orElse(null);
            int radius = Plaza.PLAZA_RADIUS + 3;
            require(pad != null && Development.civicOverlapsExpansionParcel(pad, firstPlaza, radius)
                && Development.civicOverlapsExpansionParcel(pad, firstPlaza.offset(pad.half() + radius, 0, 0), radius)
                && !Development.civicOverlapsExpansionParcel(pad, firstPlaza.offset(pad.half() + radius + 1, 0, 0), radius)
                && !Development.civicOverlapsExpansionParcel(null, firstPlaza, radius),
                "expansion-pad overlap test is exact at the footprint edge and tolerates a missing pad");
            BlockPos moved = Plaza.findCentralSite(level, center, ref.bell(), ref.bell().asLong(), 0L, ref);
            require(moved != null && !Development.civicOverlapsExpansionParcel(pad, moved, Plaza.PLAZA_RADIUS + 3) && !moved.equals(firstPlaza),
                "with a prepared expansion pad the central plaza search skips it and still finds a nearby site");
            return 2;
        } finally {
            if (original == null) ref.bellEntity().removeAttached(de.villagerplus.VillagerPlus.ROADS);
            else ref.bellEntity().setAttached(de.villagerplus.VillagerPlus.ROADS, original);
        }
    }

    /** A steep generated roof must not become the village depot when ground-level terrain is nearby. */
    private static int checkCompactCenterAccessibility(ServerLevel level, VillageRef ref, BlockPos center) {
        ref.data().chest = java.util.Optional.empty();
        ref.data().extra.board = java.util.Optional.empty();
        ref.dirty();

        // The nearest compact sites are on two isolated platforms above the village floor.
        // A later ring contains ordinary ground and is reachable from the worker below.
        for (int x = -3; x <= 3; x++) for (int z = -3; z <= 3; z++) {
            level.setBlock(center.offset(x, 7, z), Blocks.COBBLESTONE.defaultBlockState(), 3);
            if ((Math.abs(x) == 3 || Math.abs(z) == 3) && !(x == -3 && z == 0)) {
                for (int y = 0; y < 7; y++) level.setBlock(center.offset(x, y, z), Blocks.COBBLESTONE.defaultBlockState(), 3);
            }
        }
        for (int x = 4; x <= 6; x++) for (int z = -3; z <= 3; z++) {
            level.setBlock(center.offset(x, 3, z), Blocks.COBBLESTONE.defaultBlockState(), 3);
            if (x == 4 || x == 6 || Math.abs(z) == 3) {
                for (int y = 0; y < 3; y++) level.setBlock(center.offset(x, y, z), Blocks.COBBLESTONE.defaultBlockState(), 3);
            }
        }

        Villager worker = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
        require(worker != null, "a center-placement worker spawns in the fixture");
        // Start on the open village ground outside the obstructed inner platform.
        worker.setPos(center.getX() - 12.5, center.getY(), center.getZ() + 0.5);
        level.addFreshEntity(worker);
        try {
            require(Villages.placeCompactCenter(level, ref, center, worker), "a compact village center is found near the measured midpoint");
            BlockPos chest = ref.chestPos(level);
            require(chest != null && chest.getY() <= center.getY() + 3,
                "the compact village chest avoids an isolated roof when reachable ground is nearby");
            require(hasSafeChestStand(level, worker, chest),
                "the compact village chest has a safe resident stand within interaction range");
            return 3;
        } finally {
            worker.remove(net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
        }
    }

    private static boolean hasSafeChestStand(ServerLevel level, Villager worker, BlockPos chest) {
        for (int radius = 1; radius <= 4; radius++) {
            for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                BlockPos column = chest.offset(dx, 0, dz);
                if (!level.hasChunkAt(column)) continue;
                BlockPos surface = level.getHeightmapPos(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column);
                Vec3 safe = de.villagerplus.job.JobUtil.safeSpot(level, Vec3.atBottomCenterOf(surface));
                if (safe == null) continue;
                BlockPos stand = BlockPos.containing(safe);
                Vec3 eye = Vec3.atBottomCenterOf(stand).add(0.0, worker.getEyeHeight(), 0.0);
                if (eye.distanceToSqr(Vec3.atCenterOf(chest)) > 4.5 * 4.5) continue;
                return true;
            }
        }
        return false;
    }

    /** Civic seating starts from public stock even when the water bucket for the fountain is unavailable. */
    private static int decorateWithoutFountain(ServerLevel level, VillageRef ref, BlockPos center) {
        BlockPos testChest = center.offset(-30, 0, 0);
        level.setBlock(testChest, Blocks.CHEST.defaultBlockState(), 3);
        ref.data().chest = java.util.Optional.of(testChest);
        ref.dirty();
        Container chest = ref.chest(level);
        require(chest != null, "public stock chest is available for plaza details");
        List<ItemStack> saved = new ArrayList<>(chest.getContainerSize());
        for (int slot = 0; slot < chest.getContainerSize(); slot++) saved.add(chest.getItem(slot).copy());
        try {
            chest.clearContent();
            Palette palette = Palette.detect(level, ref.bell(), null, center.asLong(), center);
            List<net.minecraft.world.level.block.Block> materials = List.of(palette.base(), palette.floor(),
                palette.roofStair() == null ? palette.base() : palette.roofStair());
            int slot = 0;
            for (net.minecraft.world.level.block.Block material : materials) {
                if (material.asItem() == Items.AIR || chest.getContainerSize() <= slot) continue;
                chest.setItem(slot++, new ItemStack(material, 64));
            }
            for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
                level.setBlock(center.offset(dx, 0, dz), palette.base().defaultBlockState(), 2);
            }
            int layoutChecks = 0;
            if (palette.base() != palette.floor()) {
                int stockBefore = count(chest, palette.base().asItem());
                int outer = Plaza.PLAZA_RADIUS - 1;
                int side = Plaza.PLAZA_RADIUS * 2 + 1;
                // Start the batch at the frame corner (-outer,-outer): one budget of 8 cells covers dz = -outer .. 0 of that frame column.
                int batchCursor = (Plaza.PLAZA_RADIUS - outer) * side + (Plaza.PLAZA_RADIUS - outer);
                Plaza.SurfaceBatch outerFrame = Plaza.upgradeSurface(level, ref, center, palette, batchCursor, java.util.Set.of());
                require(outerFrame.cursor() == batchCursor + 8 && !outerFrame.pending()
                    && level.getBlockState(center.offset(-outer, -1, -outer)).is(palette.base())
                    && level.getBlockState(center.offset(-outer, -1, -3)).is(palette.base())
                    && count(chest, palette.base().asItem()) == stockBefore - 8,
                    "the compact courtyard frame is built in a safe batch and paid from public stock");
                layoutChecks++;
            }
            boolean noWaterBucket = true;
            for (int waterSlot = 0; waterSlot < chest.getContainerSize(); waterSlot++) noWaterBucket &= !chest.getItem(waterSlot).is(Items.WATER_BUCKET);
            require(noWaterBucket, "fountain has no water-bucket funding in this fixture");

            Plaza.decorate(level, ref, null, center, level.getGameTime());
            BlockPos firstBench = center.offset(-7, 0, -4);
            require(level.getBlockState(firstBench).is(palette.roofStair())
                && !level.getBlockState(center).is(Blocks.WATER),
                "paid civic details progress while the fountain is still waiting for its own water bucket");
            return layoutChecks + 2;
        } finally {
            chest.clearContent();
            for (int slot = 0; slot < saved.size(); slot++) chest.setItem(slot, saved.get(slot));
        }
    }

    private static int checkBroadPlazaLayout(BlockPos center) {
        int r = Plaza.PLAZA_RADIUS;
        require(Plaza.inside(center, center.east(r), 0)
            && Plaza.inside(center, center.offset(r, 0, r - 1), 0)
            && !Plaza.inside(center, center.east(r + 1), 0),
            "the plaza reserves a compact octagonal courtyard (" + (r * 2 + 1) + "-block span) rather than only the fountain footprint");
        int outer = r - 1;
        require(Plaza.outerSquareBorderOffset(outer, 0) && Plaza.accentPavingOffset(outer, 0)
            && Plaza.basePavingOffset(outer, 0) && Plaza.surfaceUpgradeOffsetSafe(outer, 0),
            "the nested courtyard frame is part of the paid, bounded paving design");
        boolean pathsConnected = true;
        for (int n = 0; n <= r; n++) for (int side = -2; side <= 2; side++) {
            pathsConnected &= Plaza.basePavingOffset(n, side) && Plaza.basePavingOffset(side, n);
        }
        for (int n = r + 1; n <= r + 5; n++) for (int side = -2; side <= 2; side++) {
            pathsConnected &= Plaza.roadArmOffset(n, side) && Plaza.roadArmOffset(side, n);
        }
        require(pathsConnected, "all four five-wide approaches connect the fountain to the outside road arms");
        return 3;
    }

    private static int count(Container container, net.minecraft.world.item.Item item) {
        int count = 0;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (!stack.isEmpty() && stack.is(item)) count += stack.getCount();
        }
        return count;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException("Civic centre: " + message);
    }
}
