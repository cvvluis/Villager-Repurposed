package de.villagerplus.job;

import de.villagerplus.VillagerPlus;
import de.villagerplus.village.VillageData;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.Villages;
import de.villagerplus.village.ZonePolicy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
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

/** Bounded ordinary scheduler/physics proof, on a prepared gallery (not a naturally generated mine). */
public final class MineProtectedExitChecks {
	private static final BlockPos ENTRANCE = new BlockPos(35640, 288, 35640);
	private static Stage stage;
	private MineProtectedExitChecks() { }

	public static int run(ServerLevel level) {
		if (stage == null) stage = new Stage(level);
		try {
			stage.prime();
			var ready = level.getChunkSource().getChunkNow(stage.chunk.x(),stage.chunk.z());
			if (ready == null || !ready.getFullStatus().isOrAfter(net.minecraft.server.level.FullChunkStatus.ENTITY_TICKING)
				|| !level.isPositionEntityTicking(ENTRANCE)) return -1;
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
		final net.minecraft.world.level.ChunkPos chunk = new net.minecraft.world.level.ChunkPos(ENTRANCE.getX() >> 4,ENTRANCE.getZ() >> 4);
		final long clock;
		final BlockPos gap = ENTRANCE.east(2).below(3);
		final VillageData.Mine mine = new VillageData.Mine(ENTRANCE, Direction.EAST.get2DDataValue(), 4,
			ENTRANCE.getY() - 3, false);
		final Map<BlockPos, BlockState> saved = new LinkedHashMap<>();
		BellBlockEntity bell;
		Villager worker;
		Vec3 before, waitingPosition;
		long began, waitedAt = -1, releasedAt = -1, repairedAt = -1;
		double peak;
		Stage(ServerLevel level) {
			this.level = level;
			clock = level.getOverworldClockTime();
		}

		void prime() {
			level.getChunkSource().addTicketWithRadius(de.villagerplus.village.Anchor.WALL_WORK,chunk,2);
		}

		void setup() {
			for (int x = -6; x <= 6; x++) {
				int drop = Math.max(0, Math.min(3, x));
				for (int z = -1; z <= 1; z++) {
					BlockPos floor = ENTRANCE.offset(x, -drop - 1, z);
					if (x != 2) put(floor, Blocks.STONE);
				}
			}
			put(gap.below(), Blocks.STONE);
			BlockPos bellPos = ENTRANCE.west(4), stock = bellPos.west();
			put(bellPos, Blocks.BELL);
			put(stock, Blocks.CHEST);
			bell = (BellBlockEntity) level.getBlockEntity(bellPos);
			var data = bell.getAttachedOrCreate(VillagerPlus.VILLAGE);
			var ref = new VillageRef(bellPos, data, bell);
			data.mine = Optional.of(mine);
			data.chest = Optional.of(stock);
			data.nextBuild = level.getGameTime() + 700;
			bell.setAttached(VillagerPlus.ZONES, List.of(new ZonePolicy.Zone("exit", "protected",
				gap.getX(),gap.getZ()-1,gap.getX(),gap.getZ()+1)));
			setClock(Math.floorDiv(clock, 24000L) * 24000L + 5020);
			worker = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
			require(worker != null, "adult miner actor");
			Vec3 spawn = Vec3.atBottomCenterOf(ENTRANCE.east(4).below(3));
			worker.setPos(spawn.x, spawn.y, spawn.z);
			worker.setOnGround(true);
			worker.setPersistenceRequired();
			worker.addTag("vp090_fixture");
			worker.setVillagerData(worker.getVillagerData().withProfession(level.registryAccess(), VillagerProfession.MASON));
			worker.setVillagerXp(1);
			worker.getInventory().setItem(0,new ItemStack(Items.COBBLESTONE));
			require(level.addFreshEntity(worker), "ordinary actor lifecycle accepts worker");
			Villages.bindResident(level, ref, worker, null);
			Mining.rememberMineRoute(worker,level,mine,0);
			JobManager.state(worker).nextHousing = level.getGameTime() + 700;
			before = worker.position();
			began = level.getGameTime();
		}

		int tick() {
			long elapsed = level.getGameTime() - began;
			Vec3 pos = worker.position();
			peak = Math.max(peak, before.distanceTo(pos));
			before = pos;
			require(worker.isAlive() && peak < 1.3 && Phase.of(level.getOverworldClockTime()) == Phase.LUNCH,
				"same worker and phase, no meaningful jump or teleport");
			var route = worker.getAttached(VillagerPlus.MINING_ROUTE);
			var state = JobManager.state(worker);
			if (waitedAt < 0 && state.activity.contains("Sperrzone")) {
				waitedAt = elapsed;
				waitingPosition = pos;
			}
			if (releasedAt < 0) {
				require(level.getBlockState(gap).isAir() && worker.getInventory().getItem(0).getCount() == 1
					&& route != null && route.entrance().equals(ENTRANCE), "protected gap, one cobble and same route preserved");
				if (waitedAt >= 0) {
					require(pos.distanceTo(waitingPosition) < 0.30
						&& worker.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isEmpty(), "worker waits stably at the protected route");
					if (elapsed >= waitedAt + 30) {
						bell.removeAttached(VillagerPlus.ZONES);
						releasedAt = elapsed;
					}
				} else if (elapsed >= 110) {
					throw new IllegalStateException("normal worker missed the protected gap: " + pos + " " + state.activity);
				}
			} else if (level.getBlockState(gap).is(Blocks.COBBLESTONE)) {
				require(JobUtil.count(worker.getInventory(), item -> item.is(Items.COBBLESTONE)) == 0,
					"one and only one real cobble paid");
				if (repairedAt < 0) repairedAt = elapsed;
				// Vanilla ends the return when the actor reaches the physical entrance block and clears its route.
				if (worker.blockPosition().equals(ENTRANCE) && route == null && worker.onGround()) {
					System.out.println("VP_G12_PHYSICAL_EXIT waited=" + waitedAt + " released=" + releasedAt
						+ " repaired=" + repairedAt + " surfaced=" + elapsed + " maxStep=" + peak);
					return 6;
				}
			}
			if (elapsed >= 295) throw new IllegalStateException("no physical exit: " + pos + " " + state.activity
				+ " route=" + route + " waited=" + waitedAt + " released=" + releasedAt + " repaired=" + repairedAt
				+ " walk=" + worker.getBrain().getMemory(MemoryModuleType.WALK_TARGET));
			return -1;
		}

		void put(BlockPos pos, net.minecraft.world.level.block.Block block) {
			var before = level.getBlockState(pos);
			require(before.isAir() && saved.putIfAbsent(pos, before) == null, "isolated test cell " + pos);
			require(level.setBlock(pos, block.defaultBlockState(), 2), "placed physical block " + pos);
		}
		void setClock(long value) {
			var key = level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
			((ServerClockManager) level.getServer().overworld().clockManager()).setTotalTicks(key, value);
		}
		void cleanup() {
			if (worker != null) worker.discard();
			for (var e : new ArrayList<>(saved.entrySet()).reversed()) level.setBlock(e.getKey(), e.getValue(), 2);
			setClock(clock);
			level.getChunkSource().removeTicketWithRadius(de.villagerplus.village.Anchor.WALL_WORK,chunk,2);
		}
	}
	private static void require(boolean valid, String reason) {
		if (!valid) throw new IllegalStateException("Mine protected exit: " + reason);
	}
}
