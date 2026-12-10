package de.villagerplus.build;

import com.mojang.serialization.JsonOps;
import de.villagerplus.VillagerPlus;
import de.villagerplus.net.SetZone;
import de.villagerplus.village.VillageData;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.ZonePolicy;
import de.villagerplus.world.LoadedColumns;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/** Actor-free cleanup; explicitly invokes the vanilla scaffold tick on the foreign tip. */
public final class ScaffoldZoneCleanupChecks {
	private ScaffoldZoneCleanupChecks() { }

	public static int run(ServerLevel level) {
		require(FabricLoader.getInstance().isDevelopmentEnvironment()
			&& Set.of("vp-featurebundle63-verify", "vp-ctov-headless", "vp-scaffold-zone-check")
				.contains(level.getServer().getWorldData().getLevelName()),
			"run only in an explicitly named disposable development world");
		BlockPos source = new BlockPos(38632, 293, 38632), tip = source.east();
		BlockPos bench = tip.south(2), independent = source.west(4), top = independent.above();
		BlockPos chest = source.north(3), bell = chest.north();
		var area = new AABB(net.minecraft.world.phys.Vec3.atLowerCornerOf(independent.below().north(6)), net.minecraft.world.phys.Vec3.atLowerCornerOf(bench.above(3).east(2))).inflate(1.0);
		var cells = List.of(source.below(), source, tip, bench.below(), bench,
			independent.below(), independent, top, chest.below(), chest);
		var chunk = level.getChunkAt(source);
		for (BlockPos p : cells) {
			require(LoadedColumns.ready(level, p) && level.getBlockState(p).isAir()
				&& TemporarySiteOwnership.token(level, p) == null, "blank unclaimed sky fixture cell");
		}
		require(level.getBlockState(tip.below()).isAir() && noLoose(level, area), "tip is suspended and there are no existing drops");
		var data = new VillageData();
		var ref = new VillageRef(bell, data, new BellBlockEntity(bell, Blocks.BELL.defaultBlockState()));
		var claimed = new ArrayList<ConstructionSite.TemporaryBlock>();
		try {
			for (BlockPos foundation : List.of(source.below(), bench.below(), independent.below(), chest.below())) {
				level.setBlock(foundation, Blocks.STONE.defaultBlockState(), 3);
			}
			level.setBlock(chest, Blocks.CHEST.defaultBlockState(), 3);
			data.chest = Optional.of(chest);
			Container depot = ref.chest(level);
			require(depot != null && depot.isEmpty(), "refunds have an empty real public depot");
			level.setBlock(source, scaffold(0, false), 3);
			level.setBlock(independent, scaffold(0, false), 3);
			level.setBlock(top, scaffold(0, false), 3);
			level.setBlock(bench, Blocks.CRAFTING_TABLE.defaultBlockState(), 3);
			level.setBlock(tip, scaffold(1, true), 3);
			var ownSource = claim(claimed, chunk, source, false);
			var ownStackBase = claim(claimed, chunk, independent, false);
			var ownStackTop = claim(claimed, chunk, top, false);
			var ownBench = claim(claimed, chunk, bench, true);
			var staleTip = claim(claimed, chunk, tip, false);
			TemporarySiteOwnership.afterPlayerBreak(level, tip, level.getBlockState(tip));
			var foreignTip = claim(claimed, chunk, tip, false);
			UUID foreignToken = foreignTip.ownershipToken().orElseThrow();
			var site = new ConstructionSite(source, List.of(ownSource, ownStackBase, ownStackTop, ownBench, staleTip), List.of(), true);
			site = roundTrip(site);
			require(stillSupported(level, source, tip, foreignToken) && !foreignToken.equals(staleTip.ownershipToken().orElseThrow()),
				"native tick confirms horizontal tip support and genuine new replacement identity");
			int x = tip.getX(), z = tip.getZ();
			require(ZonePolicy.apply(ref, new SetZone(bell, x, z, x, bench.getZ(), "protected", false))
				&& ZonePolicy.blocksWork(ref, tip) && ZonePolicy.blocksWork(ref, bench) && !ZonePolicy.blocksWork(ref, source),
				"real one-cell-wide zone covers foreign tip and owned bench, not source");
			var waiting = ConstructionSite.cleanup(level, site, depot, ref);
			require(Set.copyOf(waiting.temporary()).equals(Set.of(ownSource, ownBench))
				&& stillSupported(level, source, tip, foreignToken) && level.getBlockState(bench).is(Blocks.CRAFTING_TABLE)
				&& level.getBlockState(independent).isAir() && level.getBlockState(top).isAir()
				&& count(depot, Items.SCAFFOLDING)==2 && count(depot, Items.CRAFTING_TABLE)==0 && noLoose(level, area),
				"skip protected bench and support of foreign tip; refund only both blocks of separate owned stack");
			waiting = roundTrip(waiting);
			String id = ref.bellEntity().getAttachedOrElse(VillagerPlus.ZONES,List.of()).getFirst().id();
			require(ZonePolicy.apply(ref, new SetZone(bell, x, z, x, bench.getZ(), id, true)), "remove exact zone");
			var afterBench = ConstructionSite.cleanup(level, waiting, depot, ref);
			require(afterBench.temporary().equals(List.of(ownSource)) && level.getBlockState(bench).isAir()
				&& TemporarySiteOwnership.token(level, bench)==null && stillSupported(level, source, tip, foreignToken)
				&& count(depot, Items.SCAFFOLDING)==2 && count(depot, Items.CRAFTING_TABLE)==1 && noLoose(level, area),
				"unprotected bench refunds once while foreign replacement still needs owned support");
			TemporarySiteOwnership.afterPlayerBreak(level, tip, level.getBlockState(tip));
			level.setBlock(tip, Blocks.AIR.defaultBlockState(), 3); // Fixture removes only the foreign tip, no drops.
			var done = ConstructionSite.cleanup(level, roundTrip(afterBench), depot, ref);
			require(done.temporary().isEmpty() && level.getBlockState(source).isAir() && TemporarySiteOwnership.token(level, source)==null
				&& ConstructionSite.cleanup(level, done, depot, ref).temporary().isEmpty()
				&& count(depot, Items.SCAFFOLDING)==3 && count(depot, Items.CRAFTING_TABLE)==1 && noLoose(level, area),
				"last source refunds once after foreign tip removal; re-running completed record changes nothing");
			System.out.println("VP_R02_SCAFFOLD_CLEANUP independent=2 bench=1 source=1 foreign=preserved");
			return 6;
		} finally {
			if (level.getBlockEntity(chest) instanceof Container stock) stock.clearContent();
			for (var row : claimed) row.ownershipToken().ifPresent(token -> TemporarySiteOwnership.clear(level, row.pos(), token));
			for (BlockPos p : List.of(tip, top, source, independent, bench, chest, source.below(), independent.below(),
					bench.below(), chest.below())) level.setBlock(p, Blocks.AIR.defaultBlockState(), 2 | 16 | 32);
			level.getEntitiesOfClass(ItemEntity.class, area).forEach(ItemEntity::discard);
			level.getEntitiesOfClass(FallingBlockEntity.class, area).forEach(FallingBlockEntity::discard);
		}
	}

	private static ConstructionSite.TemporaryBlock claim(List<ConstructionSite.TemporaryBlock> out,
			net.minecraft.world.level.chunk.LevelChunk chunk, BlockPos p, boolean bench) {
		var row = new ConstructionSite.TemporaryBlock(p, bench, Optional.of(TemporarySiteOwnership.claim(chunk, p)));
		out.add(row);
		return row;
	}

	private static ConstructionSite roundTrip(ConstructionSite site) {
		var saved = ConstructionSite.CODEC.encodeStart(JsonOps.INSTANCE, site).getOrThrow();
		var loaded = ConstructionSite.CODEC.parse(JsonOps.INSTANCE, saved).getOrThrow();
		require(loaded.equals(site), "codec conserves current temporary rows and ownership tokens");
		return loaded;
	}

	private static BlockState scaffold(int distance, boolean bottom) {
		return Blocks.SCAFFOLDING.defaultBlockState().setValue(ScaffoldingBlock.DISTANCE,distance)
			.setValue(ScaffoldingBlock.BOTTOM,bottom);
	}

	private static boolean stillSupported(ServerLevel level, BlockPos source, BlockPos tip, UUID token) {
		var state = level.getBlockState(tip);
		if (!state.is(Blocks.SCAFFOLDING)) return false;
		state.tick(level, tip, level.getRandom()); // exact native handler, no wait/tick acceleration or alternate implementation
		return level.getBlockState(source).equals(scaffold(0,false)) && level.getBlockState(tip).equals(scaffold(1,true))
			&& ScaffoldingBlock.getDistance(level, tip)==1 && token.equals(TemporarySiteOwnership.token(level, tip));
	}

	private static boolean noLoose(ServerLevel level, AABB area) {
		return level.getEntitiesOfClass(ItemEntity.class, area).isEmpty()
			&& level.getEntitiesOfClass(FallingBlockEntity.class, area).isEmpty();
	}

	private static int count(Container depot, Item item) {
		int n=0;
		for (int slot=0; slot<depot.getContainerSize(); slot++) {
			if (depot.getItem(slot).is(item)) n+=depot.getItem(slot).getCount();
		}
		return n;
	}

	private static void require(boolean value, String message) {
		if (!value) throw new IllegalStateException("Scaffold zone cleanup: " + message);
	}
}
