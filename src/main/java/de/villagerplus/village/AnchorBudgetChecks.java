package de.villagerplus.village;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

/** Checks of the village load budget: temporary tickets respect the budget without deleting external forced chunks. */
public final class AnchorBudgetChecks {
	private static int checks;
	private AnchorBudgetChecks() { }

	public static int run(ServerLevel level, BlockPos origin) {
		checks = 0;
		try {
			Anchor.resetBudgetForTest();
			checkFootprintReadiness();
			long now = level.getGameTime();
			BlockPos[] bells = {origin, origin.offset(4000, 0, 0), origin.offset(8000, 0, 0), origin.offset(12000, 0, 0)};
			int kept = 0;
			var seen = new java.util.ArrayList<Boolean>();
			for (BlockPos b : bells) Anchor.seenForTest(level, b, now);
			for (BlockPos b : bells) {
				boolean in = Anchor.withinBudget(level, Anchor.seenForTest(level, b, now), b, now);
				seen.add(in);
				if (in) kept++;
			}
			check(kept == Anchor.MAX_KEPT_VILLAGES,
				"of four active villages exactly the budget of " + Anchor.MAX_KEPT_VILLAGES + " is kept (kept " + kept + " " + seen + ")");
			check(Anchor.MAX_KEPT_VILLAGES >= 1 && Anchor.MAX_KEPT_VILLAGES <= 4, "the default budget is a small number of villages");

			// A village that was not seen for longer than the window does not compete for the budget any more.
			Anchor.resetBudgetForTest();
			Anchor.seenForTest(level, bells[0], now - 5000L);
			for (int i = 1; i < bells.length; i++) Anchor.seenForTest(level, bells[i], now);
			check(Anchor.withinBudget(level, Anchor.seenForTest(level, bells[3], now), bells[3], now) || Anchor.MAX_KEPT_VILLAGES < 3,
				"a stale village does not take a budget slot from active ones");

			// A pre-existing administrator/mod forceload in the footprint belongs to the world, not to Anchor.
			int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
			long packed = net.minecraft.world.level.ChunkPos.pack(cx, cz);
			boolean alreadyForced = level.getChunkSource().getForceLoadedChunks().contains(packed);
			var key = Anchor.seenForTest(level, origin, now);
			try {
				if (!alreadyForced) level.setChunkForced(cx, cz, true);
				var ref = new VillageRef(origin, new VillageData(), null);
				Anchor.markKeptForTest(level, ref);
				check(Anchor.isKept(level, ref), "fixture village starts with a mod-managed footprint");
				Anchor.releaseFootprint(key);
				check(!Anchor.isKept(level, ref) && level.getChunkSource().getForceLoadedChunks().contains(packed),
					"releasing the mod footprint leaves an independently forced chunk intact");
				Anchor.releaseFootprint(key);
				check(level.getChunkSource().getForceLoadedChunks().contains(packed),
					"repeated release never rewrites the world's force-load set");
			} finally {
				if (!alreadyForced) level.setChunkForced(cx, cz, false);
			}

			// Pinning never generates terrain: it needs the chunk and its eight neighbours already loaded.
			for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) level.getChunkAt(origin.offset(dx * 16, 0, dz * 16));
			check(Anchor.pinnable(level, new net.minecraft.world.level.ChunkPos(cx, cz)), "a chunk with all eight neighbours loaded may be pinned");
			check(!Anchor.pinnable(level, new net.minecraft.world.level.ChunkPos(cx + 50000, cz)), "a chunk that is not loaded is never pinned");
			check(!Anchor.attended(level, origin) || !level.players().isEmpty(), "without any player no village counts as attended");
			return checks;
		} finally {
			Anchor.resetBudgetForTest();
		}
	}

	private record FootprintResult(java.util.List<net.minecraft.world.level.ChunkPos> eligible, int lookups) { }

	private static void checkFootprintReadiness() {
		var centers = new java.util.ArrayList<net.minecraft.world.level.ChunkPos>();
		var loaded = new java.util.HashSet<Long>();
		for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) {
			loaded.add(net.minecraft.world.level.ChunkPos.pack(x, z));
			if (Math.abs(x) <= 3 && Math.abs(z) <= 3) centers.add(new net.minecraft.world.level.ChunkPos(x, z));
		}
		centers.sort(java.util.Comparator.comparingInt((net.minecraft.world.level.ChunkPos p) -> p.x()*p.x() + p.z()*p.z())
			.thenComparingInt(net.minecraft.world.level.ChunkPos::x).thenComparingInt(net.minecraft.world.level.ChunkPos::z));
		var original = footprintResult(centers, loaded, false);
		var cached = footprintResult(centers, loaded, true);
		check(original.eligible().equals(cached.eligible()) && original.eligible().size() == 49
			&& original.lookups() == 441 && cached.lookups() == 81,
			"a fully loaded 7x7 footprint preserves all ordered candidates with exactly 441 to 81 readiness probes");

		for (int seed = 0; seed < 64; seed++) {
			var random = new java.util.Random(417L + seed);
			var sparse = new java.util.HashSet<Long>();
			for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) {
				if (random.nextInt(64) <= seed) sparse.add(net.minecraft.world.level.ChunkPos.pack(x, z));
			}
			var uncachedResult = footprintResult(centers, sparse, false);
			var cachedResult = footprintResult(centers, sparse, true);
			if (!uncachedResult.eligible().equals(cachedResult.eligible()) || cachedResult.lookups() > uncachedResult.lookups()) {
				throw new IllegalStateException("ANCHOR BUDGET CHECK FAILED: sparse readiness parity for seed " + seed);
			}
		}
		check(true, "64 deterministic sparse to dense mixed-sign footprints preserve order without more lookup work");
		loaded.remove(net.minecraft.world.level.ChunkPos.pack(0,0));
		int withHole = footprintResult(centers, loaded, true).eligible().size();
		loaded.add(net.minecraft.world.level.ChunkPos.pack(0,0));
		check(withHole == 40 && footprintResult(centers, loaded, true).eligible().size() == 49,
			"a loaded change at chunk zero takes effect immediately on the next independent pass");
		System.out.printf(java.util.Locale.ROOT, "VP_ANCHOR_FOOTPRINT_DENSE candidates=%d probes=%d->%d%n",
			cached.eligible().size(), original.lookups(), cached.lookups());
	}

	private static FootprintResult footprintResult(java.util.List<net.minecraft.world.level.ChunkPos> centers,
			java.util.Set<Long> loaded, boolean optimized) {
		int[] lookups = {0};
		java.util.function.LongPredicate read = key -> { lookups[0]++; return loaded.contains(key); };
		var accepted = new java.util.ArrayList<net.minecraft.world.level.ChunkPos>();
		if (optimized) {
			var memo = Anchor.footprintLoadedThisPass(read);
			for (var center : centers) if (Anchor.pinnable(center, memo)) accepted.add(center);
		} else {
			centerLoop: for (var center : centers) {
				for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
					if (!read.test(net.minecraft.world.level.ChunkPos.pack(center.x() + dx, center.z() + dz))) continue centerLoop;
				}
				accepted.add(center);
			}
		}
		return new FootprintResult(accepted, lookups[0]);
	}

	private static void check(boolean ok, String message) {
		if (!ok) throw new IllegalStateException("ANCHOR BUDGET CHECK FAILED: " + message);
		checks++;
	}
}
