package de.villagerplus.job;

import de.villagerplus.VillagerPlus;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.clock.ServerClockManager;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** Normal scheduled selection and native approach on a purpose-built dry bank; no teleport or forced catch. */
public final class FishingBankChecks {
	private static final BlockPos SITE = new BlockPos(35208, 281, 35208);
	private static Stage stage;
	private FishingBankChecks() { }

	public static int run(ServerLevel level) {
		if (stage == null) {
			if (!ButcherChecks.prepareEntityTickingFixture(level, SITE)) return -1;
			stage = new Stage(level);
			try { stage.start(); } catch (RuntimeException e) { stage.cleanup(); stage = null; throw e; }
			return -1;
		}
		try {
			int result = stage.tick();
			if (result > 0) { stage.cleanup(); stage = null; }
			return result;
		} catch (RuntimeException e) {
			stage.cleanup();
			stage = null;
			throw e;
		}
	}

	private static final class Stage {
		final ServerLevel level;
		final Map<BlockPos, BlockState> original = new LinkedHashMap<>();
		final BlockPos water = SITE.east(5).below();
		final long clock;
		Villager actor;
		Vec3 before;
		long started, arrived = -1;
		FishingAccess.Spot reached;
		int beforeGoods, beforeJobs;
		double furthestStep;

		Stage(ServerLevel level) { this.level = level; clock = level.getOverworldClockTime(); }

		void start() {
			for (int x = -2; x <= 6; x++) for (int z = -2; z <= 2; z++) {
				BlockPos floor = SITE.offset(x, -1, z);
				if (!floor.equals(water)) set(floor, Blocks.STONE.defaultBlockState());
			}
			set(water.below(), Blocks.STONE.defaultBlockState());
			// The source is flush with the solid bank and fully retained; flow cannot
			// create incidental nearer water during this live proof.
			set(water, Blocks.WATER.defaultBlockState());
			setClock(Math.floorDiv(clock, 24000L) * 24000L + 1500);
			actor = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
			require(actor != null, "created physical adult fisherman");
			actor.setPos(SITE.getX() + 0.5, SITE.getY(), SITE.getZ() + 0.5);
			actor.setOnGround(true);
			actor.setPersistenceRequired();
			actor.addTag("vp090_fixture");
			actor.setVillagerData(actor.getVillagerData().withProfession(level.registryAccess(), VillagerProfession.FISHERMAN));
			actor.setVillagerXp(1);
			require(level.addFreshEntity(actor), "regular entity lifecycle accepts the worker");
			JobManager.state(actor).nextHousing = level.getGameTime() + 900;
			before = actor.position();
			started = level.getGameTime();
			var c = context();
			require(!FishingAccess.dry(c, water) && FishingAccess.potentialBank(c, water),
				"dry adjacent footing exists but the water cell itself cannot be a stand");
			require(!FishingAccess.canCast(c, new FishingAccess.Spot(water, SITE)), "being outside four blocks cannot count as a cast");
		}

		int tick() {
			long elapsed = level.getGameTime() - started;
			require(actor.isAlive() && actor.getVillagerData().profession().is(VillagerProfession.FISHERMAN), "same adult and role remain loaded");
			furthestStep = Math.max(furthestStep, actor.position().distanceTo(before));
			before = actor.position();
			require(furthestStep < 1.3, "no artificial or non-walking movement step");
			Ctx c = context();
			var current = c.st().fishingSpot;
			if (arrived < 0 && current != null && FishingAccess.canCast(c, current) && c.st().activity.equals("angelt am Wasser")) {
				require(!current.stand().equals(water) && !current.stand().equals(SITE) && current.water().equals(water),
					"regular profession walks to an exact differently positioned dry bank for the open cell");
				arrived = elapsed;
				reached = current;
				beforeGoods = JobUtil.count(actor.getInventory(), s -> s.is(net.minecraft.tags.ItemTags.FISHES));
				beforeJobs = c.mem().jobsDone;
				BlockPos barrier = current.stand().east();
				require(barrier.getX() < water.getX(), "obstruction is between the fisherman and the water");
				set(barrier, Blocks.STONE.defaultBlockState());
				set(barrier.above(), Blocks.STONE.defaultBlockState());
				require(FishingAccess.usable(c, current) && !FishingAccess.canCast(c, current),
					"an intervening real wall fails the cast ray even though both endpoints stay valid");
			} else if (arrived >= 0 && elapsed - arrived >= 22) {
				require(c.st().fishingSpot == null && c.mem().jobsDone == beforeJobs
					&& JobUtil.count(actor.getInventory(), s -> s.is(net.minecraft.tags.ItemTags.FISHES)) == beforeGoods,
					"ordinary dispatch discards obstructed cast and awards no concealed catch");
				System.out.println("VP_G04_FISH_BANK worker=" + actor.getUUID() + " arrival=" + arrived
					+ " stand=" + reached.stand() + " water=" + reached.water() + " deltaMax=" + furthestStep);
				return 5;
			}
			if (elapsed > 180) throw new IllegalStateException("normal fisher bank timeout at " + actor.position()
				+ " activity=" + c.st().activity + " spot=" + current + " retry=" + c.st().fishingRetry
				+ " walk=" + actor.getBrain().getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET)
					.map(w -> w.getTarget().currentBlockPosition().toShortString() + ":" + w.getCloseEnoughDist())
				+ " navDone=" + actor.getNavigation().isDone());
			return -1;
		}

		Ctx context() {
			return new Ctx(level, actor, JobManager.state(actor), actor.getAttachedOrCreate(VillagerPlus.MEMORY), null, level.getGameTime());
		}

		void set(BlockPos pos, BlockState state) {
			var old = level.getBlockState(pos);
			require(old.isAir() && level.getBlockEntity(pos) == null && original.putIfAbsent(pos, old) == null,
				"fresh test plot cell " + pos);
			require(level.setBlock(pos, state, 2), "placed physical test block " + pos);
		}

		void setClock(long value) {
			var key = level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
			((ServerClockManager) level.getServer().overworld().clockManager()).setTotalTicks(key, value);
		}

		void cleanup() {
			if (actor != null) actor.discard();
			for (var e : new ArrayList<>(original.entrySet()).reversed()) level.setBlock(e.getKey(), e.getValue(), 2);
			setClock(clock);
			ButcherChecks.releaseEntityTickingFixture(level, SITE);
		}
	}

	private static void require(boolean valid, String evidence) {
		if (!valid) throw new IllegalStateException("Fishing bank: " + evidence);
	}
}
