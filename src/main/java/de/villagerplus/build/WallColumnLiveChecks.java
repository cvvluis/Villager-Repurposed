package de.villagerplus.build;

import de.villagerplus.VillagerPlus;
import de.villagerplus.job.JobManager;
import de.villagerplus.job.JobUtil;
import de.villagerplus.village.Anchor;
import de.villagerplus.village.Development;
import de.villagerplus.village.Specials;
import de.villagerplus.village.VillageData;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.Villages;
import de.villagerplus.village.ZonePolicy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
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

/** Resumed ordinary wall-column work on an isolated sky floor, not natural wall startup. */
public final class WallColumnLiveChecks {
	private static final BlockPos HUB = new BlockPos(38120,287,38120);
	private static final int RADIUS = 40, CURSOR = 10, COST = 20;
	private static Stage stage;

	private WallColumnLiveChecks() { }

	public static int run(ServerLevel level) {
		if (stage == null) stage = new Stage(level);
		try {
			if (!stage.ready()) return -1;
			if (stage.mason == null) { stage.setup(); return -1; }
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
		final Direction inward = Wall.inward(RADIUS,CURSOR);
		final int[] offset = Wall.ringOffset(RADIUS,CURSOR);
		final BlockPos column = HUB.offset(offset[0],0,offset[1]);
		final BlockPos next = HUB.offset(Wall.ringOffset(RADIUS,CURSOR+1)[0],0,Wall.ringOffset(RADIUS,CURSOR+1)[1]);
		final BlockPos from = column.relative(inward,4), legacyStand = column.relative(inward,11);
		final BlockPos chest = HUB.east(3);
		final LinkedHashSet<ChunkPos> chunks = new LinkedHashSet<>();
		final Map<BlockPos,BlockState> old = new LinkedHashMap<>();
		final long clock;
		Container stock;
		Block material;
		Villager mason;
		VillageRef ref;
		Vec3 initial, previous;
		long began;
		double peak;
		int movedTicks;

		Stage(ServerLevel level) {
			this.level=level; clock=level.getOverworldClockTime();
			chunks.add(ChunkPos.containing(HUB)); chunks.add(ChunkPos.containing(chest));
			for (int x=-3;x<=3;x++) for (int z=-2;z<=16;z++)
				chunks.add(ChunkPos.containing(column.offset(x,0,z)));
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
			require(!level.isRaining()&&!level.isThundering(),"clear scheduled workday");
			for (int x=-3;x<=3;x++) for (int z=-2;z<=16;z++)
				put(column.offset(x,-1,z),Blocks.STONE);
			for (int x=-2;x<=4;x++) for (int z=-1;z<=1;z++)
				put(HUB.offset(x,-1,z),Blocks.STONE);
			put(HUB,Blocks.BELL); put(chest,Blocks.CHEST);
			// A real protected-by-obstruction second column isolates precisely one paid batch.
			put(next,Blocks.OBSIDIAN);
			for (int i=0;i<Wall.THICK+6;i++) for (int y=0;y<=11;y++) {
				rememberClear(column.relative(inward,i).above(y));
				if (!(i==0&&y==0)) rememberClear(next.relative(inward,i).above(y));
			}
			var bell=(BellBlockEntity)level.getBlockEntity(HUB);
			var data=bell.getAttachedOrCreate(VillagerPlus.VILLAGE);
			ref=new VillageRef(HUB,data,bell);
			bell.setAttached(VillagerPlus.ZONES, java.util.List.of(new ZonePolicy.Zone("following-wall-column", "protected",
				next.getX(),next.getZ(),next.getX(),next.getZ())));
			data.chest=Optional.of(chest);
			data.extra.school=Optional.of(HUB.west());
			Specials.set(ref,Blueprints.GRANARY,HUB.west(2));
			Specials.set(ref,Blueprints.TOOLSHED,HUB.west(3));
			Specials.set(ref,Blueprints.KITCHEN,HUB.west(4));
			stock=(Container)level.getBlockEntity(chest);
			require(stock!=null&&stock.isEmpty(),"physical registered public chest");
			material=Palette.biomeKind(level,HUB).equals("desert")?Blocks.SANDSTONE
				:Supply.obtainable(Blocks.STONE_BRICKS)?Blocks.STONE_BRICKS:Blocks.COBBLESTONE;
			stock.setItem(0,new ItemStack(material.asItem(),COST));
			stock.setChanged();

			mason=EntityTypes.VILLAGER.create(level,EntitySpawnReason.COMMAND);
			require(mason!=null,"real adult mason");
			initial=previous=Vec3.atBottomCenterOf(from);
			mason.setPos(initial.x,initial.y,initial.z);
			mason.setOnGround(true); mason.setPersistenceRequired(); mason.addTag("vp090_fixture");
			mason.setVillagerData(mason.getVillagerData().withProfession(level.registryAccess(),VillagerProfession.MASON));
			mason.setVillagerXp(1);
			require(level.addFreshEntity(mason),"ordinary native entity is loaded");
			Villages.bindResident(level,ref,mason,null);
			began=level.getGameTime();
			JobManager.state(mason).nextHousing=began+900;
			mason.getAttachedOrCreate(VillagerPlus.MEMORY).lastMeal=Math.max(1,began);
			var saved=new VillageData.BuildProject(Blueprints.WALL,HUB,0,CURSOR,Development.encodeWallPlan(RADIUS),
				Optional.empty(),began,Optional.of(mason.getUUID()),0,java.util.List.of(),VillageData.ProjectHaul.empty(),
				Optional.empty(),Optional.empty(),Optional.of(new VillageData.PlanBounds(HUB.getX()-RADIUS,HUB.getX()+RADIUS,
					HUB.getZ()-RADIUS,HUB.getZ()+RADIUS)),false,false);
			data.putBuildProject(saved);
			ref.dirty();
			require(initial.distanceTo(Vec3.atBottomCenterOf(legacyStand))==7.0
				&& from.distManhattan(column)==4,"start triggers the previous close-column teleport branch");
			setClock(Math.floorDiv(clock,24000L)*24000L+1400);
		}

		int observe() {
			long elapsed=level.getGameTime()-began;
			if (elapsed%100==0) ready();
			var pos=mason.position();
			double jumped=pos.distanceTo(previous);
			if (jumped>0.005) movedTicks++;
			peak=Math.max(peak,jumped); previous=pos;
			require(mason.isAlive()&&peak<1.6,"no scripted wall position jump: maxTickDelta="+peak);
			require(level.getBlockState(next).is(Blocks.OBSIDIAN),"next column obstruction is untouched");
			int inStock=JobUtil.count(stock,s->s.is(material.asItem()));
			int paid=0;
			for (int i=0;i<Wall.THICK;i++) for (int y=0;y<6;y++)
				if (level.getBlockState(column.relative(inward,i).above(y)).is(material)) paid++;
			for (int y=6;y<=7;y++) if (level.getBlockState(column.above(y)).is(material)) paid++;
			require(inStock+paid==COST,"real wall item conservation throughout the observed batch");
			var project=ref.data().buildProject(HUB).orElseThrow();
			if (paid>0) require(movedTicks>=2 && initial.distanceTo(pos)>0.5,
				"paid placement is reached by the same worker's continuous walk");
			if (project.step()>CURSOR) {
				require(project.step()==CURSOR+1&&paid==COST&&inStock==0
					&& level.getBlockState(column).is(material)&&!ref.data().wallBuilt,
					"one cursor only and exactly twenty paid blocks; not a new or completed wall");
				System.out.println("VP_G15_WALL_COLUMN elapsed="+elapsed+" cursor="+project.step()+" paid="+paid
					+" peak="+peak+" walkedTicks="+movedTicks+" pos="+pos);
				return 5;
			}
			if (elapsed>=320) throw new IllegalStateException("G15 live column timeout: pos="+pos
				+" activity="+JobManager.state(mason).activity+" walk="+mason.getBrain().getMemory(MemoryModuleType.WALK_TARGET)
				+" stock="+inStock+" paid="+paid+" cursor="+project.step());
			return -1;
		}

		void rememberClear(BlockPos pos) {
			var state=level.getBlockState(pos);
			require(state.isAir()&&old.putIfAbsent(pos.immutable(),state)==null,"isolated empty fixture cell "+pos);
		}
		void put(BlockPos pos,Block block) {
			rememberClear(pos);
			require(level.setBlock(pos,block.defaultBlockState(),3),"private fixture can place "+pos);
		}
		void setClock(long value) {
			var key=level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
			((ServerClockManager)level.getServer().overworld().clockManager()).setTotalTicks(key,value);
		}
		void cleanup() {
			if (mason!=null) { Villages.forget(mason.getUUID()); mason.discard(); }
			if (stock!=null) stock.clearContent();
			for (var e:new ArrayList<>(old.entrySet()).reversed()) level.setBlock(e.getKey(),e.getValue(),3);
			setClock(clock);
			for (var cp:chunks) level.getChunkSource().removeTicketWithRadius(Anchor.WALL_WORK,cp,2);
		}
	}

	private static void require(boolean valid,String message) {
		if (!valid) throw new IllegalStateException("Wall column fixture: "+message);
	}
}
