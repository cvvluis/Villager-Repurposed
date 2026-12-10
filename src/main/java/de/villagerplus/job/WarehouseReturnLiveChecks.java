package de.villagerplus.job;

import de.villagerplus.VillagerPlus;
import de.villagerplus.build.Builder;
import de.villagerplus.build.WatchDeckLayout;
import de.villagerplus.village.Anchor;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.Villages;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.FullChunkStatus;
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
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** Bounded ordinary mason dispatch and one physical paid transfer on a prepared village floor. */
public final class WarehouseReturnLiveChecks {
	private static final BlockPos SITE = new BlockPos(35816, 303, 35752);
	private static Stage stage;
	private WarehouseReturnLiveChecks() { }

	public static int run(ServerLevel level) {
		if (stage == null) stage = new Stage(level);
		try {
			if (!stage.ready()) return -1;
			if (stage.mason == null) { stage.setup(); return -1; }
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
		final BlockPos bell = SITE.north(10), warehouse = bell.west(18);
		final BlockPos remoteCentral = bell.offset(100000, 0, 100000);
		final BlockPos station = bell.east(3);
		final List<ChunkPos> chunks = List.of(chunk(SITE), chunk(warehouse), chunk(bell));
		final long clock;
		final Map<BlockPos, BlockState> previous = new LinkedHashMap<>();
		final WatchDeckLayout.Plan plan = WatchDeckLayout.atCenter(null, SITE, Direction.SOUTH);
		Container stock;
		Villager mason;
		VillageRef ref;
		Vec3 before, initial;
		long began, pickup = -1;
		int initialStock, removed;
		double peak;
		Stage(ServerLevel level) {
			this.level = level;
			clock = level.getOverworldClockTime();
		}
		boolean ready() {
			boolean ready = true;
			for (ChunkPos cp : chunks) {
				level.getChunkSource().addTicketWithRadius(Anchor.WALL_WORK, cp, 2);
				var c = level.getChunkSource().getChunkNow(cp.x(), cp.z());
				if (c == null || !c.getFullStatus().isOrAfter(FullChunkStatus.ENTITY_TICKING)
					|| !level.isPositionEntityTicking(cp.getMiddleBlockPosition(SITE.getY()))) ready = false;
			}
			return ready;
		}
		void setup() {
			for (int x = -20; x <= 8; x++) for (int z = -13; z <= 9; z++)
				put(SITE.offset(x, -1, z), Blocks.STONE);
			put(bell, Blocks.BELL);
			put(warehouse, Blocks.BARREL);
			put(station, Blocks.STONECUTTER);
			var be = (BellBlockEntity) level.getBlockEntity(bell);
			var data = be.getAttachedOrCreate(VillagerPlus.VILLAGE);
			ref = new VillageRef(bell, data, be);
			data.chest = Optional.of(remoteCentral);
			data.extra.lager = Optional.of(warehouse);
			data.extra.lagerChests.add(warehouse);
			data.nextBuild = level.getGameTime() + 1500;
			stock = (Container) level.getBlockEntity(warehouse);
			require(stock != null && stock.isEmpty(), "physical registered public barrel");
			for (var cost : WatchDeckLayout.requiredItems(plan).entrySet())
				stock.setItem(initialStock++, new ItemStack(cost.getKey(), cost.getValue()));
			initialStock = JobUtil.count(stock, s -> true);
			for (var step : plan.steps()) {
				var old = level.getBlockState(step.pos());
				require(old.isAir() && previous.putIfAbsent(step.pos(), old) == null, "empty paid test footprint");
			}
			require(initialStock == 31 && de.villagerplus.build.WatchDeckSites.admissible(level,ref,SITE,Direction.SOUTH),
				"isolated deck footprint passes the real site checks");
			require(Builder.requestWatchDeck(level, ref, SITE, Direction.SOUTH), "registered warehouse funds an exact real job");
			// This bounded shipment proves the next step only. The fixture withholds the other building stocks
			// before spawning the worker, so the first task takes the one real stair rather than a later full stack.
			stock.clearContent();
			stock.setItem(0,new ItemStack(plan.steps().getFirst().item()));
			initialStock = 1;
			setClock(Math.floorDiv(clock, 24000L) * 24000L + 1400);
			mason = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
			require(mason != null, "adult mason");
			// The separate outbound test already proves the pickup walk. Start at the real barrel to isolate the return.
			initial = Vec3.atBottomCenterOf(warehouse.east(3));
			mason.setPos(initial.x, initial.y, initial.z);
			mason.setOnGround(true);
			mason.setPersistenceRequired();
			mason.addTag("vp090_fixture");
			mason.setVillagerData(mason.getVillagerData().withProfession(level.registryAccess(), VillagerProfession.MASON));
			mason.setVillagerXp(1);
			require(level.addFreshEntity(mason), "ordinary entity lifecycle");
			Villages.bindResident(level, ref, mason, null);
			JobManager.state(mason).nextHousing = level.getGameTime() + 700;
			before = mason.position();
			began = level.getGameTime();
		}
		int tick() {
			long elapsed = level.getGameTime()-began;
			var pos = mason.position();
			peak = Math.max(peak, before.distanceTo(pos));
			before = pos;
			require(mason.isAlive() && peak < 1.3, "natural changes of position only");
			require(ref.data().chest.filter(remoteCentral::equals).isPresent()
				&& !de.villagerplus.world.LoadedColumns.ready(level,remoteCentral), "no central chest loaded or replaced");
			var ctx = new Ctx(level,mason,JobManager.state(mason),mason.getAttachedOrCreate(VillagerPlus.MEMORY),ref,level.getGameTime());
			int nowStock = JobUtil.count(stock,s->true);
			if (pickup < 0 && SITE.equals(BuildHaul.carriedProject(ctx))) {
				require(pos.distanceTo(Vec3.atBottomCenterOf(warehouse)) <= 4.0
					&& initialStock-nowStock == 1, "one marked first-step item taken at distant warehouse, not remotely");
				pickup = elapsed;
				removed = initialStock-nowStock;
				System.out.println("VP_G02_RETURN_PICKUP tick="+elapsed+" count="+removed+" at="+pos);
			}
			var active = ref.data().buildProject(SITE);
			if (elapsed % 60L == 0L) {
				var walk = mason.getBrain().getMemory(MemoryModuleType.WALK_TARGET);
				System.out.println("VP_G02_RETURN_TRACE tick="+elapsed+" pos="+pos+" stock="+nowStock+" cargo="+BuildHaul.carriedProject(ctx)
					+" activity="+ctx.st().activity+" cooldown="+ctx.st().cooldownUntil+" nativeGoal="
					+walk.map(w -> w.getTarget().currentBlockPosition().toShortString()).orElse("-")
					+" nav="+mason.getNavigation().getTargetPos()+"/done="+mason.getNavigation().isDone()
					+"/stuck="+mason.getNavigation().isStuck()+" path="
					+mason.getBrain().getMemory(MemoryModuleType.PATH).map(path->path.getNextNodeIndex()+"/"+path.getNodeCount()).orElse("-")
					+" cant="+mason.getBrain().getMemory(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE)
					+" cursor="
					+active.map(project -> project.step()).orElse(-1));
			}
			if (pickup >= 0 && active.isPresent() && active.get().step() > 0) {
				var step = plan.steps().getFirst();
				require(level.getBlockState(step.pos()).is(step.make().apply(Block.byItem(step.item())).getBlock())
					&& initial.distanceTo(pos) >= 10 && pos.distanceTo(Vec3.atBottomCenterOf(plan.entry())) <= 6.0
					&& SITE.distSqr(mason.blockPosition()) < warehouse.distSqr(mason.blockPosition()),
					"same native mason returned, delivered and physically paid the first block");
				System.out.println("VP_G02_RETURN_BUILD tick="+elapsed+" pickup="+pickup+" cargo="+removed+" cursor="+active.get().step()+" peak="+peak);
				return 6;
			}
			if (elapsed >= 320) throw new IllegalStateException("normal warehouse build bounded: pickup="+pickup+" stock="+nowStock
				+" activity="+ctx.st().activity+" pos="+pos+" walk="+mason.getBrain().getMemory(MemoryModuleType.WALK_TARGET));
			return -1;
		}
		void put(BlockPos pos, Block block) {
			var old = level.getBlockState(pos);
			require(old.isAir() && previous.putIfAbsent(pos,old) == null, "new private fixture cell "+pos);
			require(level.setBlock(pos,block.defaultBlockState(),2), "placed fixture "+pos);
		}
		void setClock(long value) {
			var key = level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
			((ServerClockManager)level.getServer().overworld().clockManager()).setTotalTicks(key,value);
		}
		void cleanup() {
			if (mason != null) mason.discard();
			if (stock != null) stock.clearContent();
			for (var e : new ArrayList<>(previous.entrySet()).reversed()) level.setBlock(e.getKey(),e.getValue(),2);
			setClock(clock);
			for (ChunkPos cp : chunks) level.getChunkSource().removeTicketWithRadius(Anchor.WALL_WORK,cp,2);
		}
	}
	private static ChunkPos chunk(BlockPos p) { return new ChunkPos(p.getX() >> 4,p.getZ() >> 4); }
	private static void require(boolean valid,String message) {
		if (!valid) throw new IllegalStateException("Physical warehouse construction: "+message);
	}
}
