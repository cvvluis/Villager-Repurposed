package de.villagerplus.village;

import de.villagerplus.VillagerPlus;
import de.villagerplus.job.JobManager;
import de.villagerplus.job.JobUtil;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** Ordinary lunch customer on a prepared plaza with two real stocked, owned shelves. */
public final class MarketStandLiveChecks {
	private static final BlockPos HUB = new BlockPos(36136, 281, 36136);
	private static Stage stage;
	private MarketStandLiveChecks() { }

	public static int run(ServerLevel level) {
		if (stage == null) stage = new Stage(level);
		try {
			if (!stage.ready()) return -1;
			if (stage.buyer == null) { stage.setup(); return -1; }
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
		final Map<BlockPos, BlockState> previous = new LinkedHashMap<>();
		final ChunkPos chunk = new ChunkPos(HUB.getX() >> 4,HUB.getZ() >> 4);
		final List<Villager> actors = new ArrayList<>();
		final long clock;
		final BlockPos bell = HUB.south(6), firstOrigin = HUB.west(4), secondOrigin = HUB.east(4);
		VillageRef ref;
		Villager first, second, buyer;
		Container firstShelf, secondShelf;
		Vec3 before, initial;
		long began, paidAt=-1, treasury;
		double peak;
		Stage(ServerLevel level) {
			this.level=level;
			clock=level.getOverworldClockTime();
		}
		boolean ready() {
			level.getChunkSource().addTicketWithRadius(Anchor.WALL_WORK,chunk,2);
			var ready=level.getChunkSource().getChunkNow(chunk.x(),chunk.z());
			return ready!=null && ready.getFullStatus().isOrAfter(FullChunkStatus.ENTITY_TICKING)
				&& level.isPositionEntityTicking(HUB);
		}
		void setup() {
			for(int x=-7;x<=7;x++) for(int z=-7;z<=7;z++) put(HUB.offset(x,-1,z),Blocks.STONE);
			put(bell,Blocks.BELL);
			put(bell.east(),Blocks.CHEST);
			var be=level.getBlockEntity(bell);
			var data=be.getAttachedOrCreate(VillagerPlus.VILLAGE);
			ref=new VillageRef(bell,data,be);
			data.chest=Optional.of(bell.east());
			data.nextBuild=level.getGameTime()+1000;
			// Sellers are held in deliberately chosen fixture positions, never the active customer.
			first=spawn(HUB.west(7).south(6),true);
			second=spawn(secondOrigin.north(3),true);
			var shopA=shop(first,firstOrigin);
			var shopB=shop(second,secondOrigin);
			firstShelf=stock(shopA,first);
			secondShelf=stock(shopB,second);
			firstShelf.setItem(0,new ItemStack(Items.IRON_PICKAXE));
			secondShelf.setItem(0,new ItemStack(Items.IRON_PICKAXE));
			Market.save(ref,new MarketData(Optional.of(HUB),List.of(shopA,shopB),level.getGameTime()+1000,0));
			setClock(Math.floorDiv(clock,24000L)*24000L+5060);
			treasury=Network.treasuryEmeralds(ref);
			buyer=spawn(HUB.south(3),false);
			// This fixture represents a customer who has not traded in the previous cooldown window.
			buyer.setAttached(VillagerPlus.LAST_SHOP,level.getGameTime()-3000);
			buyer.getInventory().setItem(0,new ItemStack(Items.EMERALD,2));
			initial=buyer.position();
			before=initial;
			began=level.getGameTime();
		}
		MarketData.Shop shop(Villager owner,BlockPos pos) {
			return new MarketData.Shop(owner.getUUID(),pos,Direction.NORTH.get2DDataValue(),2,0,
				Math.max(1L,level.getGameTime()),level.getGameTime(),List.of(),false,0);
		}
		Container stock(MarketData.Shop shop,Villager owner) {
			BlockPos pos=Market.stockPos(shop);
			put(pos,Blocks.CHEST);
			var be=level.getBlockEntity(pos);
			be.setAttached(VillagerPlus.OWNER,owner.getUUID());
			var box=Market.stock(level,shop);
			require(box!=null && box.isEmpty(),"loaded owned shop shelf");
			return box;
		}
		Villager spawn(BlockPos feet,boolean parked) {
			var v=EntityTypes.VILLAGER.create(level,EntitySpawnReason.COMMAND);
			require(v!=null,"real resident");
			var pos=Vec3.atBottomCenterOf(feet);
			v.setPos(pos.x,pos.y,pos.z);
			v.setOnGround(true);
			v.setPersistenceRequired();
			v.addTag("vp090_fixture");
			v.setNoAi(parked);
			v.setVillagerData(v.getVillagerData().withProfession(level.registryAccess(),VillagerProfession.FARMER));
			v.setVillagerXp(1);
			require(level.addFreshEntity(v),"loaded resident entity");
			Villages.bindResident(level,ref,v,null);
			JobManager.state(v).nextHousing=level.getGameTime()+800;
			actors.add(v);
			return v;
		}
		int tick() {
			long elapsed=level.getGameTime()-began;
			var pos=buyer.position();
			peak=Math.max(peak,pos.distanceTo(before));
			before=pos;
			require(buyer.isAlive() && peak<1.3 && Market.open(level),"ordinary school-free lunch route with no teleport");
			require(JobUtil.count(firstShelf,s->s.is(Items.IRON_PICKAXE))==1
				&& JobUtil.count(first.getInventory(),s->s.is(Items.EMERALD))==0,"first funded-looking but unreachable stall is never charged");
			int cash=JobUtil.count(buyer.getInventory(),s->s.is(Items.EMERALD));
			int tools=JobUtil.count(buyer.getInventory(),s->s.is(Items.IRON_PICKAXE));
			long sales=Market.of(ref).sales();
			if(sales==1) {
				require(initial.distanceTo(pos)>=3 && second.position().distanceTo(pos)<=6.4
					&& tools==1 && cash==0 && JobUtil.count(secondShelf,s->s.is(Items.IRON_PICKAXE))==0
					&& JobUtil.count(second.getInventory(),s->s.is(Items.EMERALD))==2
					&& Network.treasuryEmeralds(ref)==treasury,"one exact private purchase at the chosen later stand");
				if(paidAt<0) paidAt=elapsed;
				if(elapsed>=paidAt+15) {
					System.out.println("VP_E01_MARKET_PHYSICAL tick="+paidAt+" actualPrice=2 paidSales="+sales+" maxMove="+peak);
					return 6;
				}
			} else require(sales==0 && cash==2 && tools==0,"no premature charge or duplicate result");
			if(elapsed>=320) throw new IllegalStateException("normal market customer did not pay: pos="+pos
				+" activity="+JobManager.activityOf(buyer,level)+" walk="
				+buyer.getBrain().getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET)
				+" native="+buyer.getNavigation().getTargetPos());
			return -1;
		}
		void put(BlockPos pos,Block block) {
			var old=level.getBlockState(pos);
			require(old.isAir() && previous.putIfAbsent(pos,old)==null,"isolated empty fixture cell "+pos);
			require(level.setBlock(pos,block.defaultBlockState(),2),"physical fixture placement "+pos);
		}
		void setClock(long value) {
			var key=level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
			((ServerClockManager)level.getServer().overworld().clockManager()).setTotalTicks(key,value);
		}
		void cleanup() {
			for(var actor:actors) actor.discard();
			if(ref!=null) {
				MarketDisplays.clear(level,bell,firstOrigin);
				MarketDisplays.clear(level,bell,secondOrigin);
			}
			if(firstShelf!=null)firstShelf.clearContent();
			if(secondShelf!=null)secondShelf.clearContent();
			for(var e:new ArrayList<>(previous.entrySet()).reversed())level.setBlock(e.getKey(),e.getValue(),2);
			setClock(clock);
			level.getChunkSource().removeTicketWithRadius(Anchor.WALL_WORK,chunk,2);
		}
	}
	private static void require(boolean valid,String message) {
		if(!valid)throw new IllegalStateException("Ordinary market fallback: "+message);
	}
}
