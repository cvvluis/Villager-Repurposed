package de.villagerplus.build;

import java.util.Map;
import java.util.LinkedHashMap;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Physical scaffold occupancy checks with a real simulated remote fixture and a codec restore. */
public final class ScaffoldOccupancyChecks {
	private static final BlockPos SITE = new BlockPos(34504, 281, 34504);
	private ScaffoldOccupancyChecks() { }

	public static int run(ServerLevel level) {
		if (!de.villagerplus.job.ButcherChecks.prepareEntityTickingFixture(level, SITE)) return -1;
		Map<BlockPos, BlockState> old = new LinkedHashMap<>();
		try {
			return occupiedCleanup(level, SITE, old);
		} finally {
			old.forEach((pos, state) -> level.setBlock(pos, state, 3));
			de.villagerplus.job.ButcherChecks.releaseEntityTickingFixture(level, SITE);
		}
	}

	private static int occupiedCleanup(ServerLevel level, BlockPos lower, Map<BlockPos, BlockState> oldBlocks) {
		BlockPos top = lower.above(), free = lower.east(4), bench = lower.south(4);
		BlockPos waiting = lower.offset(5, 0, 5);
		for (BlockPos pos : List.of(lower, free, bench, waiting)) setFixture(level, pos.below(), Blocks.STONE.defaultBlockState(), oldBlocks);
		var scaffold = Blocks.SCAFFOLDING.defaultBlockState()
			.setValue(net.minecraft.world.level.block.ScaffoldingBlock.DISTANCE, 0);
		for (BlockPos pos : List.of(lower, top, free)) setFixture(level, pos, scaffold, oldBlocks);
		setFixture(level, bench, Blocks.CRAFTING_TABLE.defaultBlockState(), oldBlocks);
		var site = new ConstructionSite(lower, List.of(new ConstructionSite.TemporaryBlock(lower, false),
			new ConstructionSite.TemporaryBlock(top, false), new ConstructionSite.TemporaryBlock(free, false),
			new ConstructionSite.TemporaryBlock(bench, true)));
		var stock = new SimpleContainer(4);
		Villager onScaffold = liveWitness(level, top.above());
		Villager onTable = null;
		try {
			onTable = liveWitness(level, bench.above());
			var scaffoldArea = new net.minecraft.world.phys.AABB(lower.getX(), lower.getY(), lower.getZ(),
				lower.getX() + 1, top.getY() + 2.0, lower.getZ() + 1);
			var tableArea = new net.minecraft.world.phys.AABB(bench).expandTowards(0, 1, 0);
			check(level.getEntitiesOfClass(Villager.class, scaffoldArea, v -> true).contains(onScaffold)
				&& level.getEntitiesOfClass(Villager.class, tableArea, v -> true).contains(onTable),
				"both physical witnesses are visible to the level before testing cleanup");
			var deferred = ConstructionSite.cleanup(level, site, stock);
			System.out.println("VP_B02_OCCUPIED deferred=" + deferred.temporary() + " refund=" + itemCount(stock, Items.SCAFFOLDING));
			check(deferred.temporary().size() == 3 && level.getBlockState(lower).is(Blocks.SCAFFOLDING)
				&& level.getBlockState(top).is(Blocks.SCAFFOLDING) && level.getBlockState(bench).is(Blocks.CRAFTING_TABLE)
				&& level.getBlockState(free).isAir() && itemCount(stock, Items.SCAFFOLDING) == 1
				&& itemCount(stock, Items.CRAFTING_TABLE) == 0,
				"occupied upper scaffold and table retain physical supports, with only the clear column refunded");
			var ops = com.mojang.serialization.JsonOps.INSTANCE;
			var resumed = ConstructionSite.CODEC.parse(ops, ConstructionSite.CODEC.encodeStart(ops, deferred).getOrThrow()).getOrThrow();
			var still = ConstructionSite.cleanup(level, resumed, stock);
			check(still.temporary().equals(deferred.temporary()) && itemCount(stock, Items.SCAFFOLDING) == 1,
				"save codec roundtrip preserves only pending occupied equipment, without a duplicate refund");
			onScaffold.setPos(waiting.getX() + 0.5, waiting.getY(), waiting.getZ() + 0.5);
			onTable.setPos(waiting.getX() + 0.5, waiting.getY(), waiting.getZ() + 0.5);
			check(level.getEntitiesOfClass(Villager.class, scaffoldArea, v -> true).isEmpty()
				&& level.getEntitiesOfClass(Villager.class, tableArea, v -> true).isEmpty(), "witnesses cleared both supports");
			var done = ConstructionSite.cleanup(level, still, stock);
			check(done.temporary().isEmpty() && level.getBlockState(lower).isAir() && level.getBlockState(top).isAir()
				&& level.getBlockState(bench).isAir() && itemCount(stock, Items.SCAFFOLDING) == 3
				&& itemCount(stock, Items.CRAFTING_TABLE) == 1,
				"safe empty equipment returns exactly all paid parts after witnesses clear");
			ConstructionSite.cleanup(level, done, stock);
			check(itemCount(stock, Items.SCAFFOLDING) == 3 && itemCount(stock, Items.CRAFTING_TABLE) == 1,
				"completed cleanup cannot refund a second time");
			return 6;
		} finally {
			onScaffold.discard();
			if (onTable != null) onTable.discard();
		}
	}

	private static Villager liveWitness(ServerLevel level, BlockPos above) {
		var witness = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
		if (witness == null) throw new IllegalStateException("no physical scaffold witness");
		witness.setPos(above.getX() + 0.5, above.getY(), above.getZ() + 0.5);
		witness.setNoAi(true);
		witness.addTag("vp090_fixture");
		if (!level.addFreshEntity(witness)) throw new IllegalStateException("unable to load physical scaffold witness");
		witness.setOnGround(true);
		return witness;
	}

	private static void setFixture(ServerLevel level, BlockPos pos, BlockState state, Map<BlockPos, BlockState> oldBlocks) {
		level.getChunkAt(pos);
		if (level.getBlockEntity(pos) != null) throw new IllegalStateException("CONSTRUCTION SITE CHECK FAILED: fixture would replace a block entity at " + pos);
		oldBlocks.putIfAbsent(pos, level.getBlockState(pos));
		level.setBlock(pos, state, 3);
	}

	private static int itemCount(Container container, net.minecraft.world.item.Item item) {
		int total = 0;
		for (int i = 0; i < container.getContainerSize(); i++) {
			var stack = container.getItem(i);
			if (stack.is(item)) total += stack.getCount();
		}
		return total;
	}

	private static void check(boolean ok, String evidence) {
		if (!ok) throw new IllegalStateException("Scaffold occupancy: " + evidence);
	}
}
