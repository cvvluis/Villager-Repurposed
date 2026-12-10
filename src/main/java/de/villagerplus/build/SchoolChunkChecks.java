package de.villagerplus.build;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/** The school checks each covered chunk once, and never starts a chunk load. */
public final class SchoolChunkChecks {
	private SchoolChunkChecks() { }

	public static int run(ServerLevel level) {
		var visits = new ArrayList<String>();
		var single = new BoundingBox(4, 280, 4, 10, 284, 10);
		if (!Furnisher.schoolChunksReady(single, (x, z) -> visits.add(x + ":" + z)) || !visits.equals(List.of("0:0"))) {
			throw new IllegalStateException("School 7-by-7-by-5 readiness must query only the one covered chunk, not 245 cells");
		}
		visits.clear();
		var four = new BoundingBox(-3, 280, -3, 3, 284, 3);
		if (!Furnisher.schoolChunksReady(four, (x, z) -> visits.add(x + ":" + z))
				|| !visits.equals(List.of("-1:-1", "-1:0", "0:-1", "0:0"))) {
			throw new IllegalStateException("School footprint across both boundaries must query each of four chunks once");
		}
		visits.clear();
		if (Furnisher.schoolChunksReady(four, (x, z) -> {
			visits.add(x + ":" + z);
			return z < 0;
		}) || !visits.equals(List.of("-1:-1", "-1:0"))) {
			throw new IllegalStateException("A missing real footprint chunk rejects early");
		}
		int block = 1228800;
		int chunk = block >> 4;
		var remote = new BoundingBox(block, 280, block, block + 6, 284, block + 6);
		if (level.getChunkSource().getChunkNow(chunk, chunk) != null || Furnisher.schoolLoaded(level, remote)
				|| level.getChunkSource().getChunkNow(chunk, chunk) != null) {
			throw new IllegalStateException("An unloaded remote classroom cannot be accessed or force-loaded");
		}
		System.out.println("VP_SCHOOL_CHUNKS priorCellProbes=245 sameChunk=1 twoBoundaries=4 firstMissingStops=2");
		return 4;
	}
}
