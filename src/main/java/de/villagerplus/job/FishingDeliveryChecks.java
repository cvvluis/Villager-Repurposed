package de.villagerplus.job;

import de.villagerplus.VillagerPlus;
import de.villagerplus.build.Blueprints;
import de.villagerplus.village.Specials;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.Villages;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.Container;
import net.minecraft.world.clock.ServerClockManager;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** Controlled regular-scheduler proof across three chunks, without seeding fish or forcing the random roll. */
public final class FishingDeliveryChecks {
	private static final BlockPos SITE = new BlockPos(35304, 281, 35304);
	private static Stage stage;
	private FishingDeliveryChecks() { }

	public static int run(ServerLevel level) {
		if (stage == null) stage = new Stage(level);
		try {
			if (!stage.ready()) return -1;
			if (stage.actor == null) { stage.start(); return -1; }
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
		final Map<BlockPos, BlockState> original = new LinkedHashMap<>();
		final List<Integer> forced = new ArrayList<>();
		final BlockPos water = SITE.east(34).south().below();
		final BlockPos bell = SITE.west(4).south();
		final BlockPos depot = bell.east(2);
		final BlockPos central = bell.south();
		final BlockPos station = SITE.west().north();
		final int firstChunk = (SITE.getX() - 5) >> 4;
		final int lastChunk = (SITE.getX() + 35) >> 4;
		final int cz = SITE.getZ() >> 4;
		final long clock;
		Villager actor;
		Container pantry;
		Vec3 before;
		long started, arrived = -1, firstCatch = -1;
		long workClock;
		double largestMove;
		int maxFish;

		Stage(ServerLevel level) {
			this.level = level;
			clock = level.getOverworldClockTime();
			for (int x = firstChunk; x <= lastChunk; x++) if (level.setChunkForced(x, cz, true)) forced.add(x);
		}

		boolean ready() {
			for (int x = firstChunk; x <= lastChunk; x++) {
				if (!level.isPositionEntityTicking(new BlockPos((x << 4) + 8, SITE.getY(), SITE.getZ()))) return false;
			}
			return true;
		}

		void start() {
			for (int dx = -5; dx <= 35; dx++) for (int dz = -3; dz <= 3; dz++) {
				BlockPos floor = SITE.offset(dx, -1, dz);
				if (!floor.equals(water)) put(floor, Blocks.STONE.defaultBlockState());
			}
			put(water.below(), Blocks.STONE.defaultBlockState());
			put(water, Blocks.WATER.defaultBlockState());
			put(bell, Blocks.BELL.defaultBlockState());
			put(depot, Blocks.BARREL.defaultBlockState());
			put(central, Blocks.CHEST.defaultBlockState());
			put(station, Blocks.BARREL.defaultBlockState());
			// Existing registrations in this controlled village isolate the normal fisher
			// from first-village setup. These empty markers do not add ingredients or tools.
			put(bell.south(2), Blocks.BARREL.defaultBlockState());
			put(bell.south(2).east(), Blocks.BARREL.defaultBlockState());
			var b = (BellBlockEntity) level.getBlockEntity(bell);
			var data = b.getAttachedOrCreate(VillagerPlus.VILLAGE);
			var ref = new VillageRef(bell, data, b);
			data.chest = Optional.of(central);
			data.nextBuild = level.getGameTime() + 2000;
			Specials.set(ref, Blueprints.GRANARY, depot);
			Specials.set(ref, Blueprints.TOOLSHED, bell.south(2));
			Specials.set(ref, Blueprints.KITCHEN, bell.south(2).east());
			pantry = (Container) level.getBlockEntity(depot);
			require(pantry != null && pantry.isEmpty(), "correct public pantry is physically empty initially");
			require(FishermanJob.findNearbyOpenWater(station, level.getChunkSource()::getChunkNow) == null,
				"his real job site has no local water, so this is not the previous local fixture");
			workClock = Math.floorDiv(clock, 24000L) * 24000L + 3970;
			setClock(workClock);
			actor = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
			require(actor != null, "created adult fisher");
			actor.setPos(SITE.getX() + 0.5, SITE.getY(), SITE.getZ() + 0.5);
			actor.setOnGround(true);
			actor.setPersistenceRequired();
			actor.addTag("vp090_fixture");
			actor.setVillagerData(actor.getVillagerData().withProfession(level.registryAccess(), VillagerProfession.FISHERMAN));
			actor.setVillagerXp(1);
			require(level.addFreshEntity(actor), "regular entity lifecycle accepts the worker");
			Villages.bindResident(level, ref, actor, null);
			actor.getBrain().setMemory(MemoryModuleType.JOB_SITE, GlobalPos.of(level.dimension(), station));
			JobManager.state(actor).nextHousing = level.getGameTime() + 1600;
			require(actor.getInventory().isEmpty(), "worker had no staged pocket fish or supplies");
			before = actor.position();
			started = level.getGameTime();
		}

		int tick() {
			long elapsed = level.getGameTime() - started;
			require(Math.abs(level.getOverworldClockTime() - workClock - elapsed) <= 1,
				"no clock changes after the single initial workday fixture setup");
			require(actor.isAlive() && actor.getVillagerData().profession().is(VillagerProfession.FISHERMAN),
				"actual same adult and profession stay active");
			largestMove = Math.max(largestMove, actor.position().distanceTo(before));
			before = actor.position();
			require(largestMove < 1.3, "no non-walking position jump");
			var state = JobManager.state(actor);
			if (arrived < 0 && state.fishingSpot != null && state.activity.equals("angelt am Wasser")) {
				require(state.fishingSpot.water().equals(water) && actor.blockPosition().equals(state.fishingSpot.stand())
					&& actor.onGround() && actor.blockPosition().getX() - SITE.getX() >= 30,
					"native wide selection physically routes across the loaded corridor to its dry stand");
				arrived = elapsed;
				System.out.println("VP_G04_WIDE_BANK worker=" + actor.getUUID() + " arrival=" + arrived
					+ " stand=" + actor.blockPosition() + " water=" + water);
			}
			int pocket = JobUtil.count(actor.getInventory(), item -> item.is(ItemTags.FISHES));
			int food = JobUtil.count(pantry, item -> item.is(ItemTags.FISHES));
			if (pocket + food > maxFish) {
				if (firstCatch < 0) firstCatch = elapsed;
				maxFish = pocket + food;
				System.out.println("VP_G04_CATCH observedTick=" + elapsed + " pocket=" + pocket + " pantry=" + food);
			}
			if (food > 0) {
				require(arrived >= 0 && firstCatch >= arrived && actor.blockPosition().distSqr(depot) <= 25
					&& pocket == 0 && food == maxFish,
					"ordinary fish caught at the wide bank arrived at the public pantry without addition or duplication");
				System.out.println("VP_G04_WIDE_DELIVERY arrival=" + arrived + " firstCatch=" + firstCatch
					+ " deliveredAt=" + elapsed + " count=" + food + " phase=" + Phase.of(level.getOverworldClockTime()) + " maxMove=" + largestMove);
				return 5;
			}
			if (elapsed > 520 && arrived < 0) throw new IllegalStateException("normal wide fisher never reached its stand: pos="
				+ actor.blockPosition() + " task=" + state.activity + " spot=" + state.fishingSpot + " phase=" + Phase.of(level.getOverworldClockTime()));
			// Random outcomes are observations, never a flaky success requirement.
			if (elapsed == 1180 || elapsed == 1450) {
				System.out.println("VP_G04_WIDE_PROGRESS tick=" + elapsed + " pos=" + actor.blockPosition()
					+ " phase=" + Phase.of(level.getOverworldClockTime()) + " task=" + state.activity
					+ " target=" + state.target + " pocket=" + pocket + " pantry=" + food);
			}
			if (elapsed >= 1650 || elapsed >= 880 && maxFish == 0) {
				System.out.println("VP_G04_WIDE_BOUNDED arrival=" + arrived + " observedFish=" + maxFish + " pantry=" + food
					+ " elapsed=" + elapsed + " activity=" + state.activity);
				return 4;
			}
			return -1;
		}

		void put(BlockPos pos, BlockState state) {
			var old = level.getBlockState(pos);
			require(old.isAir() && level.getBlockEntity(pos) == null && original.putIfAbsent(pos, old) == null,
				"isolated test cell initially free " + pos);
			require(level.setBlock(pos, state, 2), "placed physical block " + pos);
		}

		void setClock(long value) {
			var key = level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
			((ServerClockManager) level.getServer().overworld().clockManager()).setTotalTicks(key, value);
		}

		void cleanup() {
			if (actor != null) actor.discard();
			if (pantry != null) pantry.clearContent();
			for (var e : new ArrayList<>(original.entrySet()).reversed()) level.setBlock(e.getKey(), e.getValue(), 2);
			setClock(clock);
			for (int x : forced) level.setChunkForced(x, cz, false);
		}
	}

	private static void require(boolean valid, String evidence) {
		if (!valid) throw new IllegalStateException("Fishing wide delivery: " + evidence);
	}
}
