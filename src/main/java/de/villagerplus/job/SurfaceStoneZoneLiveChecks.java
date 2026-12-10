package de.villagerplus.job;

import de.villagerplus.Config;
import de.villagerplus.VillagerPlus;
import de.villagerplus.village.Anchor;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.ZonePolicy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.clock.ServerClockManager;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Controlled SurfaceStone calls with native villager movement, on a prepared stone/soil world copy. */
public final class SurfaceStoneZoneLiveChecks {
	private static final BlockPos HUB = new BlockPos(38120,305,38120);
	private static final BlockPos SOURCE = HUB.east(22);
	private static Stage stage;

	private SurfaceStoneZoneLiveChecks() { }

	public static int run(ServerLevel level) {
		if (stage == null) stage = new Stage(level);
		try {
			if (!stage.ready()) return -1;
			if (stage.worker == null) { stage.setup(); return -1; }
			int count = stage.observe();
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
		final Set<ChunkPos> chunks = new LinkedHashSet<>();
		final Map<BlockPos,BlockState> old = new LinkedHashMap<>();
		final JobState surfaceJob = new JobState(); // Separate from the normal scheduling cooldown.
		final long clock;
		Villager worker;
		VillageRef ref;
		BlockPos stand;
		Vec3 initial, previous;
		long began, protectedAt=-1, reopenedAt=-1, extractedAt=-1;
		double peak;
		int expected, jobs, inv, moved;
		List<ZonePolicy.Zone> originalZones;

		Stage(ServerLevel level) {
			this.level=level; clock=level.getOverworldClockTime();
			for (int x=-5;x<=26;x++) for (int z=-3;z<=3;z++) chunks.add(ChunkPos.containing(HUB.offset(x,0,z)));
		}

		boolean ready() {
			boolean ready=true;
			for (var cp:chunks) {
				level.getChunkSource().addTicketWithRadius(Anchor.WALL_WORK,cp,2);
				var chunk=level.getChunkSource().getChunkNow(cp.x(),cp.z());
				if (chunk==null || !chunk.getFullStatus().isOrAfter(FullChunkStatus.ENTITY_TICKING)
						|| !level.isPositionEntityTicking(cp.getMiddleBlockPosition(HUB.getY()))) ready=false;
			}
			return ready;
		}

		void setup() {
			for (int x=-5;x<=26;x++) for (int z=-3;z<=3;z++) put(HUB.offset(x,-1,z),Blocks.DIRT);
			put(HUB,Blocks.BELL);
			put(SOURCE,Blocks.STONE);
			var bell=(BellBlockEntity)level.getBlockEntity(HUB);
			var data=bell.getAttachedOrCreate(VillagerPlus.VILLAGE);
			ref=new VillageRef(HUB,data,bell);
			originalZones=bell.getAttachedOrElse(VillagerPlus.ZONES,List.of());
			stand=SurfaceStone.standFor(level,SOURCE);
			require(stand!=null,"real open and supported natural stone stand");
			worker=EntityTypes.VILLAGER.create(level,EntitySpawnReason.COMMAND);
			require(worker!=null,"ordinary vanilla worker");
			initial=previous=Vec3.atBottomCenterOf(HUB.east(2));
			worker.setPos(initial.x,initial.y,initial.z);
			worker.setOnGround(true); worker.setPersistenceRequired(); worker.addTag("vp090_fixture");
			worker.setVillagerData(worker.getVillagerData().withProfession(level.registryAccess(),VillagerProfession.MASON));
			worker.setVillagerXp(1);
			worker.getInventory().setItem(0,new ItemStack(Items.WOODEN_PICKAXE));
			for (long salt = 1; salt <= 64; salt++) {
				var id = new java.util.UUID(0x535552464c495645L, salt);
				if (ResourceYield.scale(List.of(new ItemStack(Items.COBBLESTONE)), 150,
					ResourceYield.extractionSeed(id, SOURCE, 0)).getFirst().getCount() == 2) {
					worker.setUUID(id);
					break;
				}
			}
			require(level.addFreshEntity(worker),"native actor registered without disabling its AI");
			began=level.getGameTime();
			long pause=began+900;
			var normal=JobManager.state(worker);
			normal.cooldownUntil=pause; normal.nextHousing=pause;
			var mem=worker.getAttachedOrCreate(VillagerPlus.MEMORY);
			mem.lastMeal=Math.max(1,began);
			jobs=mem.jobsDone;
			inv=cobble();
			expected=ResourceYield.scale(new Ctx(level, worker, surfaceJob, mem, ref, began), SOURCE,
				List.of(new ItemStack(Items.COBBLESTONE))).getFirst().getCount();
			require(Config.RESOURCE_YIELD_PERCENT != 150 || expected == 2, "deterministic 150 percent quarry sample");
			setClock(Math.floorDiv(clock,24000L)*24000L+1300);
			require(initial.distanceTo(Vec3.atBottomCenterOf(stand))>15 && looseItems()==0,
				"distant open-air target and no prepared loose output");
		}

		int observe() {
			long now=level.getGameTime(), elapsed=now-began;
			if (elapsed%100==0) ready();
			var pos=worker.position();
			if (!BlockPos.containing(previous).equals(worker.blockPosition())) moved++;
			peak=Math.max(peak,previous.distanceTo(pos)); previous=pos;
			require(worker.isAlive()&&peak<1.6,"no scripted actor movement: single tick distance="+peak);
			double distance=pos.distanceTo(Vec3.atBottomCenterOf(stand));
			boolean intact=level.getBlockState(SOURCE).is(Blocks.STONE);
			var mem=worker.getAttachedOrCreate(VillagerPlus.MEMORY);
			if (protectedAt<0 && SOURCE.equals(SurfaceStone.targetFor(worker.getUUID())) && moved>=2
					&& initial.distanceTo(Vec3.atBottomCenterOf(stand))-distance>1.0) {
				require(intact&&distance>5&&cobble()==inv&&mem.jobsDone==jobs&&looseItems()==0,
					"native actor is still approaching the originally acquired stone without paying or mining remotely");
				var zone=new ZonePolicy.Zone("surface-live-protected","protected",
					SOURCE.getX(),SOURCE.getZ(),SOURCE.getX(),SOURCE.getZ());
				var zones=new ArrayList<>(originalZones); zones.add(zone);
				ref.bellEntity().setAttached(VillagerPlus.ZONES,List.copyOf(zones));
				require(ZonePolicy.blocksWork(ref,SOURCE),"valid one-cell protection starts on live target");
				protectedAt=elapsed;
				System.out.println("VP_J04_SURFACE_PROTECT elapsed="+elapsed+" distance="+distance+" target="+SOURCE);
			}
			if (protectedAt>=0&&reopenedAt<0) {
				require(intact&&cobble()==inv&&mem.jobsDone==jobs&&looseItems()==0,
					"mid-approach protection prevents extraction, output and progress");
				if (elapsed-protectedAt>=80) {
					ref.bellEntity().setAttached(VillagerPlus.ZONES,originalZones);
					require(!ZonePolicy.blocksWork(ref,SOURCE),"removing only the fixture protection reopens the same source");
					reopenedAt=elapsed;
				}
			}
			if (elapsed%4==0&&now>=surfaceJob.cooldownUntil&&extractedAt<0)
				SurfaceStone.tick(new Ctx(level,worker,surfaceJob,mem,ref,now));
			if (!level.getBlockState(SOURCE).is(Blocks.STONE)) {
				require(reopenedAt>=0&&level.getBlockState(SOURCE).isAir()&&distance<=2.8
					&& cobble()==inv+expected&&mem.jobsDone==jobs+1&&looseItems()==0,
					"exact original stone mined once at real reach after reopening with conserved configured yield "+expected);
				if (extractedAt<0) {
					extractedAt=elapsed;
					System.out.println("VP_J04_SURFACE_EXTRACT elapsed="+elapsed+" protected="+protectedAt
						+" reopened="+reopenedAt+" output="+expected+" distance="+distance+" peak="+peak);
				}
				if (elapsed-extractedAt>=20) return 5;
			} else if (reopenedAt<0) {
				require(cobble()==inv&&mem.jobsDone==jobs&&looseItems()==0,"no output or job before allowed extraction");
			}
			if (elapsed>=400) throw new IllegalStateException("J04 live surface timeout: pos="+pos
				+" targeted="+SurfaceStone.targetFor(worker.getUUID())+" protected="+protectedAt+" reopened="+reopenedAt
				+" activity="+surfaceJob.activity+" nativeWalk="+worker.getBrain().getMemory(MemoryModuleType.WALK_TARGET));
			return -1;
		}

		int cobble() { return JobUtil.count(worker.getInventory(),s->s.is(Items.COBBLESTONE)); }
		int looseItems() { return level.getEntitiesOfClass(ItemEntity.class,new AABB(SOURCE).inflate(6)).size(); }
		void put(BlockPos pos,Block block) {
			var state=level.getBlockState(pos);
			require(state.isAir()&&old.putIfAbsent(pos.immutable(),state)==null,"isolated empty fixture cell "+pos);
			require(level.setBlock(pos,block.defaultBlockState(),3),"private fixture placed "+pos);
		}
		void setClock(long value) {
			var key=level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
			((ServerClockManager)level.getServer().overworld().clockManager()).setTotalTicks(key,value);
		}
		void cleanup() {
			if (worker!=null) worker.discard();
			for (var e:new ArrayList<>(old.entrySet()).reversed()) level.setBlock(e.getKey(),e.getValue(),3);
			setClock(clock);
			for (var cp:chunks) level.getChunkSource().removeTicketWithRadius(Anchor.WALL_WORK,cp,2);
		}
	}

	private static void require(boolean valid,String message) {
		if (!valid) throw new IllegalStateException("Surface stone live fixture: "+message);
	}
}
