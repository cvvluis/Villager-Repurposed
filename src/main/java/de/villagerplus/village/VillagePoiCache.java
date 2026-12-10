package de.villagerplus.village;

import de.villagerplus.Config;
import de.villagerplus.world.LoadedPoi;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.level.Level;

/** Deduped HOME/MEETING POI counts per village (~100 ticks). */
public final class VillagePoiCache {
	private record Key(ResourceKey<Level> dimension, long bell) { }
	record Entry(long homes, long freeHomes, long until) { }

	private static final long TTL = 100L;
	private static final Map<Key, Entry> CACHE = new HashMap<>();
	private static long lastBell;
	private static ResourceKey<Level> lastDimension;
	private static Entry lastEntry;

	private VillagePoiCache() { }

	public static long homeCount(ServerLevel level, BlockPos bell) {
		return counts(level, bell).homes();
	}

	public static long freeHomeCount(ServerLevel level, BlockPos bell) {
		return counts(level, bell).freeHomes();
	}

	public static Entry counts(ServerLevel level, BlockPos bell) {
		return counts(level, bell, null);
	}

	/** Optional per-call scan hook lets fixtures count the real queries without global instrumentation. */
	static Entry counts(ServerLevel level, BlockPos bell, Function<PoiManager.Occupancy, Stream<PoiRecord>> scan) {
		long now = level.getGameTime();
		long bellKey = bell.asLong();
		ResourceKey<Level> dimension = level.dimension();
		if (lastDimension == dimension && lastBell == bellKey && lastEntry != null && now < lastEntry.until()) {
			return lastEntry;
		}
		Key key = new Key(dimension, bellKey);
		Entry cached = CACHE.get(key);
		if (cached != null && now < cached.until()) {
			lastDimension = dimension;
			lastBell = bellKey;
			lastEntry = cached;
			return cached;
		}
		long homes = 0, free = 0;
		try (Stream<PoiRecord> records = scan == null ? scanHomes(level, bell, PoiManager.Occupancy.ANY)
				: scan.apply(PoiManager.Occupancy.ANY)) {
			for (var it = records.iterator(); it.hasNext();) {
				PoiRecord record = it.next();
				homes++;
				if (record.hasSpace()) free++;
			}
		}
		Entry entry = new Entry(homes, free, now + TTL);
		CACHE.put(key, entry);
		lastDimension = dimension;
		lastBell = bellKey;
		lastEntry = entry;
		return entry;
	}

	static Stream<PoiRecord> scanHomes(ServerLevel level, BlockPos bell, PoiManager.Occupancy occupancy) {
		return LoadedPoi.inRange(level, h -> h.is(PoiTypes.HOME), bell, Config.VILLAGE_RADIUS, occupancy);
	}

	static void forgetForChecks(ServerLevel level, BlockPos bell) {
		CACHE.remove(new Key(level.dimension(), bell.asLong()));
		if (lastDimension == level.dimension() && lastBell == bell.asLong()) lastEntry = null;
	}

	static void clear() {
		CACHE.clear();
		lastEntry = null;
	}

	static void forgetDimension(ResourceKey<Level> dimension) {
		CACHE.keySet().removeIf(key -> key.dimension() == dimension);
		lastEntry = null;
	}
}
