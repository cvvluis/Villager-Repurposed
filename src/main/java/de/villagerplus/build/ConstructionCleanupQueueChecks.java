package de.villagerplus.build;

import de.villagerplus.VillagerMemory;
import de.villagerplus.VillagerPlus;
import de.villagerplus.job.ButcherChecks;
import de.villagerplus.job.Ctx;
import de.villagerplus.job.JobState;
import de.villagerplus.job.JobUtil;
import de.villagerplus.village.VillageData;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.Villages;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Real Builder cancellation + saved multi-site cleanup, with staged witnesses on a loaded controlled plot. */
public final class ConstructionCleanupQueueChecks {
	private static final BlockPos SITE = new BlockPos(34744, 281, 34744);
	private ConstructionCleanupQueueChecks() { }

	public static int run(ServerLevel level) {
		if (!ButcherChecks.prepareEntityTickingFixture(level, SITE)) return -1;
		Map<BlockPos, BlockState> original = new LinkedHashMap<>();
		Villager witness = null, mason = null;
		BlockPos blocked = SITE, free = SITE.east(4), bench = free.south();
		BlockPos bellPos = SITE.west(4), chestPos = bellPos.south(), ground = SITE.east(5).south(4);
		try {
			for (BlockPos pos : List.of(blocked, free, bench, bellPos, chestPos, ground)) {
				place(level, pos.below(), Blocks.STONE.defaultBlockState(), original);
			}
			var scaffold = Blocks.SCAFFOLDING.defaultBlockState().setValue(ScaffoldingBlock.DISTANCE, 0);
			for (BlockPos pos : List.of(blocked, blocked.above(), free)) place(level, pos, scaffold, original);
			place(level, bench, Blocks.CRAFTING_TABLE.defaultBlockState(), original);
			place(level, bellPos, Blocks.BELL.defaultBlockState(), original);
			place(level, chestPos, Blocks.CHEST.defaultBlockState(), original);
			var bell = (BellBlockEntity) level.getBlockEntity(bellPos);
			var village = bell.getAttachedOrCreate(VillagerPlus.VILLAGE);
			var ref = new VillageRef(bellPos, village, bell);
			village.chest = Optional.of(chestPos);
			var stock = ref.chest(level);
			require(stock != null && stock.isEmpty(), "new public return chest has no initial fixtures");
			witness = actor(level, ref, blocked.above(2), false);
			mason = actor(level, ref, ground, true);
			long now = level.getGameTime() + 40;
			var support = new ConstructionSite(blocked, List.of(new ConstructionSite.TemporaryBlock(blocked, false),
				new ConstructionSite.TemporaryBlock(blocked.above(), false)));
			var clear = new ConstructionSite(free, List.of(new ConstructionSite.TemporaryBlock(free, false),
				new ConstructionSite.TemporaryBlock(bench, true)));
			cancel(ref, support, now - 20);
			cancel(ref, clear, now - 10);
			require(!village.hasPlan() && village.buildProjects.size() == 2 && village.buildProjects.stream().allMatch(VillageData.BuildProject::cleanupOnly),
				"two real Builder cancellations leave separate persisted cleanup cursors");
			require(blocked.asLong() < free.asLong(), "occupied site was also first in the former position-only order");
			var state = new JobState();
			var memory = mason.getAttachedOrCreate(VillagerPlus.MEMORY);
			Builder.tick(new Ctx(level, mason, state, memory, ref, now), true);
			require(village.buildProject(blocked).filter(p -> p.progress() == now && p.construction().orElseThrow().temporary().size() == 2).isPresent()
				&& village.buildProject(free).isPresent() && stock.isEmpty(), "one pass records the blocked attempt but refunds nothing");

			var snapshot = bell.saveWithFullMetadata(level.registryAccess());
			var savedBell = BlockEntity.loadStatic(bellPos, level.getBlockState(bellPos), snapshot, level.registryAccess());
			require(savedBell instanceof BellBlockEntity, "ordinary saved bell reconstructs");
			var savedVillage = savedBell.getAttached(VillagerPlus.VILLAGE);
			require(savedVillage != null && savedVillage.buildProject(blocked).orElseThrow().progress() == now
				&& savedVillage.buildProject(free).orElseThrow().progress() == now - 10, "packed queue retains relative last-attempt order");
			bell.setAttached(VillagerPlus.VILLAGE, savedVillage);
			ref = new VillageRef(bellPos, savedVillage, bell);

			Builder.tick(new Ctx(level, mason, state, memory, ref, now), true);
			require(level.getBlockState(free).isAir() && level.getBlockState(bench).isAir()
				&& savedVillage.buildProject(free).isEmpty()
				&& JobUtil.count(stock, s -> s.is(Items.SCAFFOLDING)) == 1
				&& JobUtil.count(stock, s -> s.is(Items.CRAFTING_TABLE)) == 1,
				"same-tick next worker recovers another site's cleared equipment after saved-queue reconstruction");
			Builder.tick(new Ctx(level, mason, state, memory, ref, now), true);
			require(savedVillage.buildProject(blocked).orElseThrow().progress() == now
				&& level.getBlockState(blocked).is(Blocks.SCAFFOLDING) && level.getBlockState(blocked.above()).is(Blocks.SCAFFOLDING),
				"same-tick retry does not remove occupied support or lose its cleanup cursor");

			witness.setPos(ground.getX() + 0.5, ground.getY(), ground.getZ() + 0.5);
			Builder.tick(new Ctx(level, mason, state, memory, ref, now + 1), true);
			require(savedVillage.buildProjects.stream().noneMatch(VillageData.BuildProject::cleanupOnly)
				&& level.getBlockState(blocked).isAir() && level.getBlockState(blocked.above()).isAir()
				&& JobUtil.count(stock, s -> s.is(Items.SCAFFOLDING)) == 3
				&& JobUtil.count(stock, s -> s.is(Items.CRAFTING_TABLE)) == 1, "cleared occupied site resumes and refunds exact remaining stock once");
			Builder.tick(new Ctx(level, mason, state, memory, ref, now + 2), true);
			require(JobUtil.count(stock, s -> s.is(Items.SCAFFOLDING)) == 3 && JobUtil.count(stock, s -> s.is(Items.CRAFTING_TABLE)) == 1,
				"another ordinary Builder pass does not duplicate refunds");
			System.out.println("VP_B02_QUEUE sites=2 blockedRetained=2 clearRefund=1_scaffold+1_table finalScaffold=3");
			return 9;
		} finally {
			if (witness != null) witness.discard();
			if (mason != null) mason.discard();
			// Empty the disposable return chest before restoring initial blocks so no item entities are left.
			if (level.getBlockEntity(chestPos) instanceof net.minecraft.world.Container chest && original.containsKey(chestPos)) chest.clearContent();
			for (var e : new ArrayList<>(original.entrySet()).reversed()) level.setBlock(e.getKey(), e.getValue(), 2);
			ButcherChecks.releaseEntityTickingFixture(level, SITE);
		}
	}

	private static void cancel(VillageRef ref, ConstructionSite site, long now) {
		var d = ref.data();
		d.planType = Blueprints.GRANARY;
		d.planOrigin = Optional.of(site.origin());
		d.planStep = 1;
		d.planProgress = now - 1;
		ref.bellEntity().setAttached(VillagerPlus.CONSTRUCTION, site);
		Builder.cancel(ref, now);
	}

	private static Villager actor(ServerLevel level, VillageRef ref, BlockPos feet, boolean builder) {
		var v = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
		require(v != null, "real fixture actor exists");
		v.setPos(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5);
		v.setNoAi(true);
		v.setOnGround(true);
		v.addTag("vp090_fixture");
		if (builder) v.setVillagerData(v.getVillagerData().withProfession(level.registryAccess(), VillagerProfession.MASON));
		require(level.addFreshEntity(v), "loaded actor joins the simulated fixture");
		Villages.bindResident(level, ref, v, null);
		return v;
	}

	private static void place(ServerLevel level, BlockPos pos, BlockState state, Map<BlockPos, BlockState> original) {
		BlockState old = level.getBlockState(pos);
		require(old.isAir() && level.getBlockEntity(pos) == null && original.putIfAbsent(pos, old) == null, "isolated fixture cells are initially air");
		require(level.setBlock(pos, state, 2), "placed physical block " + pos);
	}

	private static void require(boolean ok, String evidence) {
		if (!ok) throw new IllegalStateException("Construction cleanup queue: " + evidence);
	}
}
