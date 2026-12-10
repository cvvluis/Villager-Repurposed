package de.villagerplus.build;

import com.mojang.serialization.JsonOps;
import de.villagerplus.job.ButcherChecks;
import de.villagerplus.job.JobUtil;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Real paid benches, a simulated completed player-break callback, and exact generation roundtrips. */
public final class ConstructionOwnershipChecks {
	private static final BlockPos SITE = new BlockPos(34824, 281, 34824);
	private ConstructionOwnershipChecks() { }

	public static int run(ServerLevel level) {
		if (!ButcherChecks.prepareEntityTickingFixture(level, SITE)) return -1;
		Map<BlockPos, BlockState> original = new LinkedHashMap<>();
		var stock = new SimpleContainer(new ItemStack(Items.CRAFTING_TABLE, 2));
		try {
			for (int dx = -6; dx <= 6; dx++) for (int dz = -3; dz <= 3; dz++) {
				var below = SITE.offset(dx, -1, dz);
				save(level, below, original);
				level.setBlock(below, Blocks.STONE.defaultBlockState(), 2);
			}
			BlockPos other = SITE.west(5);
			for (BlockPos pos : List.of(SITE.east(2), other.east(2))) save(level, pos, original);
			var paid = prepare(level, SITE, stock);
			var control = prepare(level, other, stock);
			var replaced = paid.temporary().getFirst();
			var unchanged = control.temporary().getFirst();
			require(replaced.pos().equals(SITE.east(2)) && unchanged.pos().equals(other.east(2))
				&& stock.isEmpty() && !replaced.ownershipToken().equals(unchanged.ownershipToken())
				&& replaced.ownershipToken().orElseThrow().equals(TemporarySiteOwnership.token(level, replaced.pos()))
				&& unchanged.ownershipToken().orElseThrow().equals(TemporarySiteOwnership.token(level, unchanged.pos())),
				"two real paid placements get distinct work order and loaded chunk identities");

			BlockState originalBench = level.getBlockState(replaced.pos());
			level.setBlock(replaced.pos(), Blocks.AIR.defaultBlockState(), 2);
			TemporarySiteOwnership.afterPlayerBreak(level, replaced.pos(), originalBench);
			level.setBlock(replaced.pos(), originalBench, 2);
			require(TemporarySiteOwnership.token(level, replaced.pos()) == null
				&& level.getBlockState(replaced.pos()) == originalBench, "after-break revocation distinguishes a state-identical replacement");
			var saved = new ConstructionSite(SITE, List.of(replaced, unchanged));
			var serialized = ConstructionSite.CODEC.encodeStart(JsonOps.INSTANCE, saved).getOrThrow();
			var reconstructed = ConstructionSite.CODEC.parse(JsonOps.INSTANCE, serialized).getOrThrow();
			require(reconstructed.temporary().equals(saved.temporary()), "ownership tokens survive the construction record codec");
			var cleaned = ConstructionSite.cleanup(level, reconstructed, stock);
			require(cleaned.temporary().isEmpty() && level.getBlockState(replaced.pos()) == originalBench
				&& level.getBlockState(unchanged.pos()).isAir()
				&& JobUtil.count(stock, s -> s.is(Items.CRAFTING_TABLE)) == 1
				&& TemporarySiteOwnership.token(level, unchanged.pos()) == null,
				"cleanup leaves the exact same-type substitute and only refunds the still-owned control");

			level.setBlock(replaced.pos(), Blocks.AIR.defaultBlockState(), 2);
			var later = prepare(level, SITE, stock);
			var renewed = later.temporary().getFirst();
			require(!renewed.ownershipToken().equals(replaced.ownershipToken()) && stock.isEmpty(),
				"same coordinate receives a fresh identity only after a new paid placement");
			ConstructionSite.cleanup(level, new ConstructionSite(SITE, List.of(replaced,
				new ConstructionSite.TemporaryBlock(replaced.pos(), true))), stock);
			require(level.getBlockState(replaced.pos()).is(Blocks.CRAFTING_TABLE) && stock.isEmpty()
				&& renewed.ownershipToken().orElseThrow().equals(TemporarySiteOwnership.token(level, replaced.pos())),
				"neither a stale tagged order nor a legacy row can remove a newer paid generation");
			ConstructionSite.cleanup(level, later, stock);
			ConstructionSite.cleanup(level, later, stock);
			require(level.getBlockState(replaced.pos()).isAir() && JobUtil.count(stock, s -> s.is(Items.CRAFTING_TABLE)) == 1,
				"new owner can recover the paid table exactly once");
			checkForeignScaffold(level, original);
			System.out.println("VP_B02_TEMP_ID equalStateReplacementRetained=1 controlRefund=1 newerGenerationRefundOnce=1 replacementSupport=1");
			return 9;
		} finally {
			for (var e : new ArrayList<>(original.entrySet()).reversed()) {
				var token = TemporarySiteOwnership.token(level, e.getKey());
				if (token != null) TemporarySiteOwnership.clear(level, e.getKey(), token);
				level.setBlock(e.getKey(), e.getValue(), 2);
			}
			ButcherChecks.releaseEntityTickingFixture(level, SITE);
		}
	}

	private static void checkForeignScaffold(ServerLevel level, Map<BlockPos, BlockState> original) {
		BlockPos base = SITE.south(2), top = base.above();
		for (BlockPos pos : List.of(base, top)) save(level, pos, original);
		var scaffold = Blocks.SCAFFOLDING.defaultBlockState()
			.setValue(net.minecraft.world.level.block.ScaffoldingBlock.DISTANCE, 0);
		var chunk = level.getChunkSource().getChunkNow(base.getX() >> 4, base.getZ() >> 4);
		require(chunk != null, "scaffold footing is in the loaded test chunk");
		level.setBlock(base, scaffold, 2);
		level.setBlock(top, scaffold, 2);
		var bottomToken = TemporarySiteOwnership.claim(chunk, base);
		var topToken = TemporarySiteOwnership.claim(chunk, top);
		var site = new ConstructionSite(base, List.of(
			new ConstructionSite.TemporaryBlock(base, false, java.util.Optional.of(bottomToken)),
			new ConstructionSite.TemporaryBlock(top, false, java.util.Optional.of(topToken))));
		var stock = new SimpleContainer(2);

		level.setBlock(top, Blocks.AIR.defaultBlockState(), 2);
		TemporarySiteOwnership.afterPlayerBreak(level, top, scaffold);
		level.setBlock(top, scaffold, 2);
		var pending = ConstructionSite.cleanup(level, site, stock);
		var again = ConstructionSite.cleanup(level, pending, stock);
		require(again.temporary().size() == 1 && again.temporary().getFirst().pos().equals(base)
			&& level.getBlockState(base).is(Blocks.SCAFFOLDING) && level.getBlockState(top).is(Blocks.SCAFFOLDING) && stock.isEmpty(),
			"an identical unowned upper scaffold never loses its tracked support even after its old claim is dropped");
		level.setBlock(top, Blocks.AIR.defaultBlockState(), 2);
		var done = ConstructionSite.cleanup(level, again, stock);
		require(done.temporary().isEmpty() && level.getBlockState(base).isAir()
			&& JobUtil.count(stock, s -> s.is(Items.SCAFFOLDING)) == 1,
			"only the still-owned support refunds once after the foreign scaffold is voluntarily removed");
	}

	private static ConstructionSite prepare(ServerLevel level, BlockPos origin, SimpleContainer stock) {
		var site = new ConstructionSite(origin, List.of()).waiveScaffolding();
		return ConstructionSite.prepare(level, site, List.of(Step.block(origin, Blocks.COBBLESTONE)),
			origin, Direction.EAST, stock);
	}

	private static void save(ServerLevel level, BlockPos pos, Map<BlockPos, BlockState> original) {
		var old = level.getBlockState(pos);
		require(old.isAir() && level.getBlockEntity(pos) == null && TemporarySiteOwnership.token(level, pos) == null
			&& original.putIfAbsent(pos, old) == null, "isolated fixture cells initially clean");
	}

	private static void require(boolean value, String evidence) {
		if (!value) throw new IllegalStateException("Construction temporary identity: " + evidence);
	}
}
