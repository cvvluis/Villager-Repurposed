package de.villagerplus.build;

import de.villagerplus.VillagerPlus;
import de.villagerplus.net.SetZone;
import de.villagerplus.village.VillageData;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.ZonePolicy;
import de.villagerplus.world.LoadedColumns;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

/** Disposable-world check of the actual Prep preflight and grading pair, not of Builder dispatch. */
public final class PrepZoneChecks {
	private static final int FLAGS = 2 | 16 | 32;
	private PrepZoneChecks() { }

	public static int run(ServerLevel level) {
		require(FabricLoader.getInstance().isDevelopmentEnvironment()
			&& Set.of("vp-featurebundle63-verify", "vp-ctov-headless", "vp-prep-zone-check")
				.contains(level.getServer().getWorldData().getLevelName()),
			"run only in an explicitly named disposable development world");
		BlockPos first = new BlockPos(38600, 293, 38600);
		BlockPos second = first.east();
		BlockPos bell = first.north(3);
		level.getChunk(first);
		var ref = new VillageRef(bell, new VillageData(), new BellBlockEntity(bell, Blocks.BELL.defaultBlockState()));
		var steps = List.of(Step.block(first, Blocks.COBBLESTONE), Step.block(second, Blocks.COBBLESTONE));
		var footprint = Prep.footprint(steps, first);
		var record = new LinkedHashMap<Long, Integer>();
		var before = new LinkedHashMap<BlockPos, BlockState>();
		for (BlockPos p : List.of(first.below(), first, second.below(), second)) {
			require(LoadedColumns.ready(level, p) && level.getBlockState(p).isAir(), "two bare sky columns only");
			before.put(p, level.getBlockState(p));
		}
		require(height(level, first) < first.getY() && height(level, second) < second.getY(),
			"no overhanging world blocks in either test column");
		int x = second.getX(), z = second.getZ();
		try {
			for (BlockPos p : List.of(first, second)) {
				level.setBlock(p.below(), Blocks.DIRT.defaultBlockState(), FLAGS);
				level.setBlock(p, Blocks.DIRT.defaultBlockState(), FLAGS);
			}
			require(ZonePolicy.apply(ref, new SetZone(bell, x, z, x, z, "protected", false))
				&& ZonePolicy.blocksWork(ref, second) && !ZonePolicy.blocksWork(ref, first),
				"real one-cell protection applies only to the later footprint column");
			require(Prep.protectedMutationPending(level, ref, first, steps, footprint)
				&& Prep.protectedMutationPending(level, ref, first, steps, null),
				"both the exact paid footprint and farm rectangle preflights see the later protected terrain mutation");
			require(!attempt(level, ref, first, steps, footprint, record)
				&& level.getBlockState(first).is(Blocks.DIRT) && level.getBlockState(second).is(Blocks.DIRT)
				&& record.isEmpty(),
				"the preflight-and-prep pair prevents a partial clear of the earlier unprotected column");
			level.setBlock(second, Blocks.AIR.defaultBlockState(), FLAGS);
			require(!Prep.protectedMutationPending(level, ref, first, steps, footprint)
				&& !Prep.protectedMutationPending(level, ref, first, steps, null)
				&& attempt(level, ref, first, steps, footprint, record)
				&& level.getBlockState(first).isAir() && level.getBlockState(second).isAir()
				&& level.getBlockState(second.below()).is(Blocks.DIRT) && record.size() == 1
				&& record.containsValue(first.getY() + 1),
				"an already flat protected column doesn't prevent otherwise legal grading, and its ground stays untouched");
			level.setBlock(first, Blocks.DIRT.defaultBlockState(), FLAGS);
			level.setBlock(second, Blocks.DIRT.defaultBlockState(), FLAGS);
			record.clear();
			var id = ref.bellEntity().getAttachedOrElse(VillagerPlus.ZONES, List.of()).getFirst().id();
			require(ZonePolicy.apply(ref, new SetZone(bell, x, z, x, z, id, true))
				&& !ZonePolicy.blocksWork(ref, second) && attempt(level, ref, first, steps, footprint, record)
				&& level.getBlockState(first).isAir() && level.getBlockState(second).isAir()
				&& level.getBlockState(first.below()).is(Blocks.DIRT) && level.getBlockState(second.below()).is(Blocks.DIRT)
				&& record.size() == 2 && record.values().stream().allMatch(h -> h == first.getY() + 1),
				"releasing the zone permits the same two-column grading and exact original-height records");
			System.out.println("VP_R02_PREP_ZONE protected-late=atomic protected-flat=no-op released=2");
			return 5;
		} finally {
			before.forEach((p, state) -> level.setBlock(p, state, FLAGS));
		}
	}

	private static boolean attempt(ServerLevel level, VillageRef ref, BlockPos anchor, List<Step> steps,
			Set<Long> footprint, Map<Long, Integer> record) {
		return !Prep.protectedMutationPending(level, ref, anchor, steps, footprint)
			&& Prep.run(level, anchor, steps, 48, footprint, record, ref);
	}

	private static int height(ServerLevel level, BlockPos p) {
		return LoadedColumns.heightOrMinY(level, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, p.getX(), p.getZ());
	}

	private static void require(boolean value, String message) {
		if (!value) throw new IllegalStateException("Prep protection: " + message);
	}
}
