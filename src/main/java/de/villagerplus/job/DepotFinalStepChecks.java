package de.villagerplus.job;

import de.villagerplus.VillagerPlus;
import de.villagerplus.build.Blueprints;
import de.villagerplus.village.Specials;
import de.villagerplus.village.VillageData;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.Villages;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.clock.ServerClockManager;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** Bounded normal lunch dispatch: known test cargo rather than another random catch attempt. */
public final class DepotFinalStepChecks {
	private static final BlockPos DEPOT = new BlockPos(35414, 281, 35415);
	private static Stage stage;
	private DepotFinalStepChecks() { }

	public static int run(ServerLevel level) {
		if (stage == null) stage = new Stage(level);
		try {
			if (!level.isPositionEntityTicking(DEPOT)) return -1;
			if (stage.worker == null) { stage.setup(); return -1; }
			int count = stage.tick();
			if (count > 0) { stage.cleanup(); stage = null; }
			return count;
		} catch (RuntimeException e) {
			stage.cleanup();
			stage = null;
			throw e;
		}
	}

	private static final class Stage {
		final ServerLevel level;
		final boolean forced;
		final long clock;
		final BlockPos stand = DEPOT.east(3);
		final BlockPos start = stand.west();
		final Map<BlockPos, BlockState> saved = new LinkedHashMap<>();
		Villager worker;
		Container pantry;
		Vec3 before;
		long began;
		double peak;
		boolean finalTarget;
		Stage(ServerLevel level) {
			this.level = level;
			clock = level.getOverworldClockTime();
			forced = level.setChunkForced(DEPOT.getX() >> 4, DEPOT.getZ() >> 4, true);
		}

		void setup() {
			BlockPos bell = DEPOT.west(2);
			BlockPos central = bell.west();
			// Flat straight, one-block-wide floor. Only the east-three offset offers a dry delivery stand.
			for (int x = -6; x <= 5; x++) put(DEPOT.east(x).below(), Blocks.STONE);
			put(bell, Blocks.BELL);
			put(DEPOT, Blocks.BARREL);
			put(central, Blocks.CHEST);
			put(bell.west(2), Blocks.BARREL);
			put(bell.west(3), Blocks.BARREL);
			var be = (BellBlockEntity) level.getBlockEntity(bell);
			var data = be.getAttachedOrCreate(VillagerPlus.VILLAGE);
			var ref = new VillageRef(bell, data, be);
			data.chest = Optional.of(central);
			data.nextBuild = level.getGameTime() + 500;
			Specials.set(ref, Blueprints.GRANARY, DEPOT);
			Specials.set(ref, Blueprints.TOOLSHED, bell.west(2));
			Specials.set(ref, Blueprints.KITCHEN, bell.west(3));
			pantry = (Container) level.getBlockEntity(DEPOT);
			require(pantry != null && pantry.isEmpty(), "physical public depot is empty");
			setClock(Math.floorDiv(clock, 24000L) * 24000L + 5020);
			worker = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
			require(worker != null, "adult fisher created");
			worker.setPos(start.getX() + 0.1, start.getY(), start.getZ() + 0.5);
			worker.setOnGround(true);
			worker.setPersistenceRequired();
			worker.addTag("vp090_fixture");
			worker.setVillagerData(worker.getVillagerData().withProfession(level.registryAccess(), VillagerProfession.FISHERMAN));
			worker.setVillagerXp(1);
			worker.getInventory().setItem(0, new ItemStack(Items.COD, 4));
			require(level.addFreshEntity(worker), "ordinary actor registers");
			Villages.bindResident(level, ref, worker, null);
			JobManager.state(worker).nextHousing = level.getGameTime() + 300;
			before = worker.position();
			require(worker.blockPosition().distManhattan(stand) == 1
				&& before.distanceTo(Vec3.atBottomCenterOf(stand)) > 1.25, "one vanilla cell but outside actual transfer radius");
			began = level.getGameTime();
		}

		int tick() {
			long elapsed = level.getGameTime() - began;
			peak = Math.max(peak, before.distanceTo(worker.position()));
			before = worker.position();
			require(peak < 1.3 && Phase.of(level.getOverworldClockTime()) == Phase.LUNCH, "same lunch phase, no teleport");
			var walk = worker.getBrain().getMemory(MemoryModuleType.WALK_TARGET);
			if (walk.isPresent() && walk.get().getTarget().currentBlockPosition().equals(stand)) {
				require(walk.get().getCloseEnoughDist() == 0, "chosen last cell must not be erased a full block early");
				finalTarget = true;
			}
			int deposited = JobUtil.count(pantry, item -> item.is(Items.COD));
			int held = JobUtil.count(worker.getInventory(), item -> item.is(Items.COD));
			if (deposited == 4) {
				require(finalTarget && held == 0 && worker.position().distanceTo(Vec3.atBottomCenterOf(stand)) <= 1.1,
					"whole known cargo transferred once only after the actual walk");
				System.out.println("VP_G04_DEPOT_FINAL arrival=" + elapsed + " stand=" + stand + " conserved=" + deposited + " maxStep=" + peak);
				return 5;
			}
			require(held == 4 && deposited == 0, "no early or duplicate transfer");
			if (elapsed >= 110) throw new IllegalStateException("normal lunch did not transfer from adjacent cell: pos="
				+ worker.position() + " selected=" + JobManager.state(worker).target + " activity=" + JobManager.state(worker).activity);
			return -1;
		}

		void put(BlockPos pos, net.minecraft.world.level.block.Block block) {
			var before = level.getBlockState(pos);
			require(before.isAir() && saved.putIfAbsent(pos, before) == null, "disposable test cell " + pos);
			require(level.setBlock(pos, block.defaultBlockState(), 2), "placed physical block " + pos);
		}

		void setClock(long value) {
			var key = level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
			((ServerClockManager) level.getServer().overworld().clockManager()).setTotalTicks(key, value);
		}

		void cleanup() {
			if (worker != null) worker.discard();
			if (pantry != null) pantry.clearContent();
			for (var e : new ArrayList<>(saved.entrySet()).reversed()) level.setBlock(e.getKey(), e.getValue(), 2);
			setClock(clock);
			if (forced) level.setChunkForced(DEPOT.getX() >> 4, DEPOT.getZ() >> 4, false);
		}
	}

	private static void require(boolean valid, String reason) {
		if (!valid) throw new IllegalStateException("Depot final cell: " + reason);
	}
}
