package de.villagerplus.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import de.villagerplus.VillagerPlus;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.DimensionType;

/** Sparse chunk-local provenance for successful direct player placements, not a reconstruction of world history. */
public final class PlacedNaturalLogs {
	private static final int LOW_SECTION = SectionPos.blockToSectionCoord(DimensionType.MIN_Y);
	private static final int HIGH_SECTION = SectionPos.blockToSectionCoord(DimensionType.MAX_Y);
	private static final int WORDS_PER_SECTION = 64;
	private static final PlacedNaturalLogs EMPTY = new PlacedNaturalLogs(Map.of());

	private record SectionBits(int y, List<Long> words) {
		private static final Codec<SectionBits> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Codec.intRange(LOW_SECTION, HIGH_SECTION).fieldOf("y").forGetter(SectionBits::y),
			Codec.LONG.listOf(1, WORDS_PER_SECTION).fieldOf("words").forGetter(SectionBits::words)
		).apply(instance, SectionBits::new));
	}

	public static final Codec<PlacedNaturalLogs> CODEC = SectionBits.CODEC.listOf(0, HIGH_SECTION - LOW_SECTION + 1)
		.comapFlatMap(PlacedNaturalLogs::decode, PlacedNaturalLogs::encode);

	private final Map<Integer, BitSet> sections;

	private PlacedNaturalLogs(Map<Integer, BitSet> sections) {
		this.sections = Map.copyOf(sections);
	}

	public boolean contains(BlockPos pos) {
		BitSet bits = sections.get(SectionPos.blockToSectionCoord(pos.getY()));
		return bits != null && bits.get(localIndex(pos));
	}

	private static int localIndex(BlockPos pos) {
		return ((pos.getY() & 15) << 8) | ((pos.getZ() & 15) << 4) | (pos.getX() & 15);
	}

	private PlacedNaturalLogs with(BlockPos pos, boolean present) {
		int section = SectionPos.blockToSectionCoord(pos.getY());
		if (section < LOW_SECTION || section > HIGH_SECTION || contains(pos) == present) return this;
		BitSet prior = sections.get(section);
		BitSet next = prior == null ? new BitSet() : (BitSet) prior.clone();
		next.set(localIndex(pos), present);
		Map<Integer, BitSet> result = new HashMap<>(sections);
		if (next.isEmpty()) result.remove(section);
		else result.put(section, next);
		return result.isEmpty() ? EMPTY : new PlacedNaturalLogs(result);
	}

	private List<SectionBits> encode() {
		List<SectionBits> output = new ArrayList<>(sections.size());
		sections.keySet().stream().sorted().forEach(y -> output.add(new SectionBits(y,
			Arrays.stream(sections.get(y).toLongArray()).boxed().toList())));
		return output;
	}

	private static DataResult<PlacedNaturalLogs> decode(List<SectionBits> entries) {
		Map<Integer, BitSet> result = new HashMap<>();
		for (SectionBits entry : entries) {
			BitSet bits = BitSet.valueOf(entry.words().stream().mapToLong(Long::longValue).toArray());
			if (bits.isEmpty() || result.putIfAbsent(entry.y(), bits) != null) {
				return DataResult.error(() -> "Empty or duplicate placed-log section " + entry.y());
			}
		}
		return DataResult.success(result.isEmpty() ? EMPTY : new PlacedNaturalLogs(result));
	}

	/** Called only after vanilla committed a direct ServerPlayer BlockItem placement. */
	public static void markPlacement(ServerLevel level, BlockPos pos, Block placed) {
		LevelChunk chunk = LoadedColumns.full(level, pos.getX(), pos.getZ());
		if (chunk == null) return;
		var state = chunk.getBlockState(pos);
		if (!state.is(placed) || !state.is(BlockTags.OVERWORLD_NATURAL_LOGS)) return;
		PlacedNaturalLogs before = chunk.getAttachedOrElse(VillagerPlus.PLACED_NATURAL_LOGS, EMPTY);
		PlacedNaturalLogs after = before.with(pos, true);
		if (after != before) chunk.setAttached(VillagerPlus.PLACED_NATURAL_LOGS, after);
	}

	/** A real non-log replacement ends provenance; rotation and log-to-log changes keep the location protected. */
	public static void forgetNonLog(LevelChunk chunk, BlockPos pos) {
		PlacedNaturalLogs before = chunk.getAttached(VillagerPlus.PLACED_NATURAL_LOGS);
		if (before == null || !before.contains(pos) || chunk.getBlockState(pos).is(BlockTags.OVERWORLD_NATURAL_LOGS)) return;
		PlacedNaturalLogs after = before.with(pos, false);
		if (after.sections.isEmpty()) chunk.removeAttached(VillagerPlus.PLACED_NATURAL_LOGS);
		else chunk.setAttached(VillagerPlus.PLACED_NATURAL_LOGS, after);
	}

	public static boolean protectedLog(ServerLevel level, BlockPos pos) {
		LevelChunk chunk = LoadedColumns.full(level, pos.getX(), pos.getZ());
		return chunk != null && hasMark(chunk, pos) && chunk.getBlockState(pos).is(BlockTags.OVERWORLD_NATURAL_LOGS);
	}

	/** Loaded-only check for the woodcutter's graph: never read or traverse a marked or unavailable cell. */
	public static boolean unmarkedNaturalLog(ServerLevel level, BlockPos pos) {
		LevelChunk chunk = LoadedColumns.full(level, pos.getX(), pos.getZ());
		return chunk != null && chunk.getBlockState(pos).is(BlockTags.OVERWORLD_NATURAL_LOGS) && !hasMark(chunk, pos);
	}

	private static boolean hasMark(LevelChunk chunk, BlockPos pos) {
		PlacedNaturalLogs marks = chunk.getAttached(VillagerPlus.PLACED_NATURAL_LOGS);
		return marks != null && marks.contains(pos);
	}
}
