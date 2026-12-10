package de.villagerplus.build;

import de.villagerplus.VillagerPlus;
import de.villagerplus.job.Ctx;
import de.villagerplus.job.JobManager;
import de.villagerplus.village.VillageData;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.ZonePolicy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Real loaded terrain and navigation, at the same read-only gate used before saving a new house. */
public final class HouseWorkStandChecks {
	private HouseWorkStandChecks() { }

	public static int run(ServerLevel level, BlockPos site) {
		Map<BlockPos, BlockState> saved = new LinkedHashMap<>();
		Villager worker = null;
		BlockPos spawn = site.south(10); // beyond the eight-block ring and one-block plan extent
		BlockPos front = site.south(5);
		BlockPos bell = site.north(12);
		BlockPos lip = site.east(4);
		try {
			for (int x = (site.getX() >> 4) - 2; x <= (site.getX() >> 4) + 2; x++)
				for (int z = (site.getZ() >> 4) - 2; z <= (site.getZ() >> 4) + 2; z++) level.getChunk(x, z);
			for (int x = -13; x <= 13; x++) for (int z = -13; z <= 13; z++)
				set(level, saved, site.offset(x, -1, z), Blocks.GRASS_BLOCK.defaultBlockState());
			set(level, saved, bell, Blocks.BELL.defaultBlockState());
			set(level, saved, front, Blocks.SHORT_GRASS.defaultBlockState());
			set(level, saved, lip, Blocks.DIRT.defaultBlockState());

			var bellEntity = (BellBlockEntity) level.getBlockEntity(bell);
			var data = new VillageData();
			bellEntity.setAttached(VillagerPlus.VILLAGE, data);
			var ref = new VillageRef(bell, data, bellEntity);
			worker = EntityTypes.VILLAGER.spawn(level, spawn, EntitySpawnReason.COMMAND);
			if (worker == null) throw new IllegalStateException("house work stand fixture worker");
			worker.addTag("vp090_fixture");
			worker.setNoAi(true);
			var ctx = new Ctx(level, worker, JobManager.state(worker), worker.getAttachedOrCreate(VillagerPlus.MEMORY),
				ref, level.getGameTime());
			var footprint = List.of(Step.block(site.north().west(), Blocks.COBBLESTONE),
				Step.block(site.south().east(), Blocks.COBBLESTONE));

			BlockPos first = Builder.previewHouseWorkStand(ctx, site, Direction.SOUTH, footprint, site.getY());
			require(first != null && Builder.safeWorkFloor(level, first), "loaded dry exact route is accepted");
			require(level.getBlockState(front).is(Blocks.SHORT_GRASS) && level.getBlockState(lip).is(Blocks.DIRT),
				"successful admission check does not alter foliage or dirt lip");

			bellEntity.setAttached(VillagerPlus.ZONES, List.of(new ZonePolicy.Zone("front", "protected",
				front.getX() - 2, front.getZ() - 1, front.getX() + 2, front.getZ() + 1)));
			BlockPos alternate = Builder.previewHouseWorkStand(ctx, site, Direction.SOUTH, footprint, site.getY());
			require(alternate != null && !ZonePolicy.blocksWork(ref, alternate) && Builder.safeWorkFloor(level, alternate),
				"protected front stand is excluded while an exact dry alternate is usable");

			BlockPos activeAlternate = Builder.workStand(ctx, site, Direction.SOUTH, footprint, site.getY());
			require(activeAlternate != null && !ZonePolicy.blocksWork(ref, activeAlternate)
				&& level.getBlockState(front).is(Blocks.SHORT_GRASS),
				"the active helper also leaves newly protected, previously acceptable foliage intact");

			// Remove three full platform rows; no loaded walk can cross the gap at this height.
			// The still-reachable worker-side lip is not an allowed building stand.
			for (int dx = -13; dx <= 13; dx++) for (int dz = 6; dz <= 8; dz++)
				set(level, saved, site.offset(dx, -1, dz), Blocks.AIR.defaultBlockState());
			bellEntity.setAttached(VillagerPlus.ZONES, List.of(new ZonePolicy.Zone("near-side", "protected",
				site.getX() - 13, site.getZ() + 6, site.getX() + 13, site.getZ() + 13)));
			BlockPos blocked = Builder.previewHouseWorkStand(ctx, site, Direction.SOUTH, footprint, site.getY());
			require(blocked == null, "short distance alone must not accept a stand across the gap: worker="
				+ worker.blockPosition() + " spawn=" + spawn + " unexpected=" + blocked);
			require(level.getBlockState(front).is(Blocks.SHORT_GRASS) && level.getBlockState(lip).is(Blocks.DIRT)
				&& data.buildProjects.isEmpty() && data.planOrigin.isEmpty(),
				"failed preview leaves terrain and persisted build state alone");
			return 6;
		} finally {
			if (worker != null) worker.discard();
			for (var entry : new java.util.ArrayList<>(saved.entrySet()).reversed()) level.setBlock(entry.getKey(), entry.getValue(), 3);
		}
	}

	private static void set(ServerLevel level, Map<BlockPos, BlockState> saved, BlockPos pos, BlockState state) {
		saved.putIfAbsent(pos, level.getBlockState(pos));
		level.setBlock(pos, state, 3);
	}

	private static void require(boolean valid, String problem) {
		if (!valid) throw new IllegalStateException("house work stand: " + problem);
	}
}
