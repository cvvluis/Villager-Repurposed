package de.villagerplus.job;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;

/** Loaded-only local fishing volume, original nearest tie order and loaded-surface revalidation. */
public final class FishingReadinessChecks {
	private static final BlockPos SITE = new BlockPos(35023, 281, 35023);
	private FishingReadinessChecks() { }

	public static int run(ServerLevel level) {
		if (!ButcherChecks.prepareEntityTickingFixture(level, SITE)) return -1;
		BlockPos north = SITE.north(), west = SITE.west();
		var priorNorth = level.getBlockState(north);
		var priorWest = level.getBlockState(west);
		var priorCap = level.getBlockState(north.above());
		try {
			require(priorNorth.isAir() && priorWest.isAir() && priorCap.isAir(), "fresh controlled test cells are empty");
			level.setBlock(north, Blocks.WATER.defaultBlockState(), 2);
			level.setBlock(west, Blocks.WATER.defaultBlockState(), 2);
			int cx = SITE.getX() >> 4, cz = SITE.getZ() >> 4;
			var live = level.getChunkSource().getChunkNow(cx, cz);
			require(live != null, "one actual loaded chunk is available");
			var visited = new ArrayList<String>();
			FishermanJob.LoadedWaterChunks source = (x, z) -> {
				visited.add((x - cx) + ":" + (z - cz));
				return x == cx && z == cz ? live : null;
			};
			require(north.equals(FishermanJob.findNearbyOpenWater(SITE, source))
				&& visited.equals(List.of("0:0", "0:1", "1:0", "1:1")),
				"edge volume checks four actual chunk positions once and keeps original open water tie");
			level.setBlock(north.above(), Blocks.STONE.defaultBlockState(), 2);
			require(!FishermanJob.isOpenLoadedWater(level, north) && FishermanJob.isOpenLoadedWater(level, west)
				&& west.equals(FishermanJob.findNearbyOpenWater(SITE, source)),
				"covering a once-valid fishing spot rejects it while leaving a real open option");
			var remote = new BlockPos(1233920, 281, 1233920);
			int far = remote.getX() >> 4;
			require(level.getChunkSource().getChunkNow(far, far) == null && !FishermanJob.isOpenLoadedWater(level, remote)
				&& level.getChunkSource().getChunkNow(far, far) == null,
				"checking an unloaded remembered fishing spot does not load it");
			require(FishermanJob.findNearbyOpenWater(SITE, (x, z) -> null) == null, "no loaded chunk cannot supply water");
			System.out.println("VP_G04_FISH_LOADED nearEdgeLookups=4 noTerrainLoads=1 coveredSpotRejected=1");
			return 5;
		} finally {
			level.setBlock(north.above(), priorCap, 2);
			level.setBlock(north, priorNorth, 2);
			level.setBlock(west, priorWest, 2);
			ButcherChecks.releaseEntityTickingFixture(level, SITE);
		}
	}

	private static void require(boolean ok, String evidence) {
		if (!ok) throw new IllegalStateException("Fishing loaded search: " + evidence);
	}
}
