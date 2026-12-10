package de.villagerplus.build;

import de.villagerplus.world.LoadedColumns;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.BlockState;

/** Bounded memo only for selecting sources for a new build, never for reconstructing a paid or saved plan. */
final class HouseTemplateSelectionCache {
	private static final int NEAREST_LIMIT = 6;
	private static final int CAPACITY = 256;
	private static final int HIT_TICKS = 1200;
	private static final int MISS_TICKS = 200;
	private record Key(long bed, long bell) { }
	private record Observation(BlockState bedState, HouseTemplate template, long retryAt) { }

	private final Map<ServerLevel, LinkedHashMap<Key, Observation>> levels = new WeakHashMap<>();

	HouseTemplate get(ServerLevel level, BlockPos bed, BlockPos bell, long now) {
		BlockState state = LoadedColumns.state(level, bed);
		if (state == null || !(state.getBlock() instanceof BedBlock)) return null;
		state = state.setValue(BedBlock.OCCUPIED, false);
		Key key = new Key(bed.asLong(), bell.asLong());
		var entries = levels.computeIfAbsent(level, ignored -> new LinkedHashMap<>(16, 0.75f, true));
		Observation current = entries.get(key);
		if (current != null && current.bedState() == state && now < current.retryAt()) return current.template();
		HouseTemplate captured = HouseTemplate.capture(level, bed, bell);
		entries.put(key, new Observation(state, captured, now + (captured == null ? MISS_TICKS : HIT_TICKS)));
		while (entries.size() > CAPACITY) entries.pollFirstEntry();
		return captured;
	}

	/** Stable top six: score each physical source once, only sort the shortlist, and keep encounter-order ties. */
	static java.util.List<BlockPos> nearest(java.util.List<BlockPos> sources,
			java.util.function.ToDoubleFunction<BlockPos> distance) {
		int limit = Math.min(NEAREST_LIMIT, sources.size());
		if (limit == 0) return java.util.List.of();
		BlockPos[] positions = new BlockPos[limit];
		double[] scores = new double[limit];
		int size = 0;
		for (BlockPos source : sources) {
			double score = distance.applyAsDouble(source);
			int index = size;
			if (index == limit) {
				if (Double.compare(score, scores[limit - 1]) >= 0) continue;
				index--;
			}
			while (index > 0 && Double.compare(score, scores[index - 1]) < 0) {
				scores[index] = scores[index - 1];
				positions[index] = positions[index - 1];
				index--;
			}
			scores[index] = score;
			positions[index] = source;
			if (size < limit) size++;
		}
		return java.util.List.of(positions);
	}

	void clear() {
		levels.clear();
	}
}
