package de.villagerplus.village;

import de.villagerplus.VillagerPlus;
import de.villagerplus.world.LoadedColumns;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Loaded admission and exact saved waypoint at 625 blocks; no actor, journey, or worker-built-road claim. */
public final class FarLinkedCaravanChecks {
	private static final BlockPos HOME=new BlockPos(40200,296,40200), PEER=HOME.east(625), MID=HOME.east(312);
	private static Stage stage;
	private FarLinkedCaravanChecks() { }

	public static int run(ServerLevel level) {
		require(FabricLoader.getInstance().isDevelopmentEnvironment()
			&& Set.of("vp-featurebundle63-verify","vp-ctov-headless","vp-far-linked-caravan-check")
				.contains(level.getServer().getWorldData().getLevelName()),
			"run only in an explicitly named disposable development world");
		if(stage==null)stage=new Stage(level);
		try {
			int result=stage.run();
			if(result>0){stage.cleanup();stage=null;}
			return result;
		} catch(RuntimeException e) {
			stage.cleanup();stage=null;throw e;
		}
	}

	private static final class Stage {
		final ServerLevel level;
		final Map<BlockPos,BlockState> old=new LinkedHashMap<>(), installed=new LinkedHashMap<>();
		final Set<ChunkPos> tickets=new LinkedHashSet<>();
		final Set<ChunkPos> corridor=new LinkedHashSet<>();
		final ChunkPos middleChunk=ChunkPos.containing(MID);
		final long began;
		final String dim,key,peerKey;
		VillageRef home,peer;
		TradeNetwork.Link homeLink,peerLink;
		Map<String,Long> roads;
		Caravan.State farState;
		boolean releaseMiddle, reloadingMiddle;
		long releasedAt;
		Stage(ServerLevel level) {
			this.level=level;began=level.getGameTime();
			dim=Network.dim(level);key=dim+PEER.asLong();peerKey=dim+HOME.asLong();
			for(int i=0;i<=625;i++)corridor.add(ChunkPos.containing(HOME.east(i)));
		}

		int run() {
			require(level.getGameTime()-began<1200,"fixture loading time limit");
			if(home==null) {
				boolean ready=lease(ChunkPos.containing(HOME)) & lease(ChunkPos.containing(PEER));
				if(!ready)return -1;
				require(!LoadedColumns.ready(level,MID),"middle deliberately unloaded; only end tickets added");
				for(BlockPos p:List.of(HOME,PEER)) inspectTown(p);
				home=town(HOME);peer=town(PEER);
				homeLink=new TradeNetwork.Link(dim,PEER,"Far peer",90,true,0,0);
				peerLink=new TradeNetwork.Link(dim,HOME,"Far home",90,true,0,0);
				Network.save(home.bellEntity(),TradeNetwork.create(HOME).withLinks(List.of(homeLink)));
				Network.save(peer.bellEntity(),TradeNetwork.create(PEER).withLinks(List.of(peerLink)));
				roads=geometry(key,3);
				home.bellEntity().setAttached(VillagerPlus.ROADS,roads);
				require(!Caravan.eligibleLinkedCaravanRoute(level,home,homeLink) && !LoadedColumns.ready(level,MID)
					&& home.bellEntity().getAttachedOrElse(VillagerPlus.ROADS,Map.of()).equals(roads),
					"real endpoints plus saved full coordinate list cannot authorize or load the unloaded middle");
				return -1;
			}
			boolean ready=true;
			for(ChunkPos p:corridor)if(!releaseMiddle || reloadingMiddle || !p.equals(middleChunk))ready&=lease(p);
			if(!ready)return -1;
			if(releaseMiddle) {
				if(reloadingMiddle) {
					System.out.println("VP_D05_FAR_LINKED distance=625 loadedGap=reject trulyUnloaded=reject exactCursor=599");
					return 8;
				}
				require(level.getGameTime()-releasedAt<850,"middle chunk did not unload after releasing its only fixture lease");
				if(LoadedColumns.ready(level,MID))return -1;
				require(!Caravan.eligibleLinkedCaravanRoute(level,home,homeLink) && !LoadedColumns.ready(level,MID),
					"formerly complete far road with just its midpoint unavailable is rejected, and inspection never loads it");
				require(Caravan.roadWaypoint(level,home,PEER.west(20),HOME.west(2),farState,false)==null
					&& farState.roadCursor==599 && key.equals(farState.roadKey) && !LoadedColumns.ready(level,MID),
					"an already assigned far caravan holds its exact cursor without forcing the lost midpoint chunk");
				reloadingMiddle=true;
				return -1;
			}
			// Preflight the entire compact centreline before placing even the first plank.
			for(int i=1;i<625;i++)inspectClear(HOME.east(i).below());
			for(int i=1;i<625;i++)put(HOME.east(i).below(),Blocks.SPRUCE_PLANKS.defaultBlockState());
			require(Caravan.eligibleLinkedCaravanRoute(level,home,homeLink)
				&& home.bellEntity().getAttachedOrElse(VillagerPlus.ROADS,Map.of()).equals(roads),
				"625-block saved modern geometry with genuine contiguous loaded paving is eligible without mutating authority");
			BlockPos missing=MID.below();
			replaceOwned(missing,Blocks.STONE.defaultBlockState());
			require(!Caravan.eligibleLinkedCaravanRoute(level,home,homeLink),"one loaded but unpaved interior block rejects far admission");
			replaceOwned(missing,Blocks.SPRUCE_PLANKS.defaultBlockState());
			Network.save(peer.bellEntity(),TradeNetwork.create(PEER).withLinks(List.of(peerLink.withRoute(false))));
			require(!Caravan.eligibleLinkedCaravanRoute(level,home,homeLink),"no distant service from a one-sided enabled relationship");
			Network.save(peer.bellEntity(),TradeNetwork.create(PEER).withLinks(List.of(peerLink)));
			home.bellEntity().setAttached(VillagerPlus.ROADS,geometry(key,2));
			require(!Caravan.eligibleLinkedCaravanRoute(level,home,homeLink),
				"identically paved but legacy-only geometry must not extend anonymous route range");
			peer.bellEntity().setAttached(VillagerPlus.ROADS,geometry(peerKey,3));
			require(Caravan.eligibleLinkedCaravanRoute(level,home,homeLink),
				"the exact canonical modern geometry may have been stored first by the opposite end");
			farState=new Caravan.State(UUID.randomUUID(),level.dimension(),HOME,PEER.west(25),-1,level.getGameTime());
			farState.routeBell=PEER;
			farState.routeDimension=dim;
			BlockPos approach=PEER.west(20);
			BlockPos waypoint=Caravan.roadWaypoint(level,home,approach,HOME.west(2),farState,false);
			require(approach.west(6).equals(waypoint) && key.equals(farState.roadKey) && farState.roadCursor==599
				&& home.bellEntity().getAttachedOrElse(VillagerPlus.ROADS,Map.of()).equals(geometry(key,2)),
				"actual far waypoint uses exact peer-owned modern line without changing the local legacy map");
			releaseMiddle=true;releasedAt=level.getGameTime();
			level.getChunkSource().removeTicketWithRadius(Anchor.WALL_WORK,middleChunk,0);
			tickets.remove(middleChunk);
			return -1;
		}

		boolean lease(ChunkPos p) {
			tickets.add(p);
			level.getChunkSource().addTicketWithRadius(Anchor.WALL_WORK,p,0);
			return LoadedColumns.readyChunk(level,p.x(),p.z());
		}

		VillageRef town(BlockPos bell) {
			BlockPos depot=bell.north(2);
			for(BlockPos p:List.of(bell.below(),depot.below()))put(p,Blocks.STONE.defaultBlockState());
			put(bell,Blocks.BELL.defaultBlockState());
			put(depot,Blocks.CHEST.defaultBlockState());
			var be=(BellBlockEntity)level.getBlockEntity(bell);
			var data=be.getAttachedOrCreate(VillagerPlus.VILLAGE);
			data.chest=Optional.of(depot);
			var ref=new VillageRef(bell,data,be);
			require(ref.chestPos(level)!=null,"actual loaded depot");
			return ref;
		}

		Map<String,Long> geometry(String key,long version) {
			Map<String,Long> result=new LinkedHashMap<>();
			result.put(key+":routeGeometry",version);result.put(key+":routeCount",626L);
			result.put(key+":routeFrom",HOME.asLong());result.put(key+":routeTo",PEER.asLong());
			for(int i=0;i<=625;i++)result.put(key+":routePoint:"+i,HOME.east(i).asLong());
			return Map.copyOf(result);
		}

		void inspectTown(BlockPos bell) {
			BlockPos depot=bell.north(2);
			for(BlockPos p:List.of(bell, bell.below(), depot, depot.below()))inspectClear(p);
		}

		void inspectClear(BlockPos pos) {
			require(LoadedColumns.ready(level,pos) && level.getBlockState(pos).isAir() && level.getBlockEntity(pos)==null,
				"fresh disposable sky cell required, existing blocks stay untouched at "+pos);
		}

		void put(BlockPos pos,BlockState state) {
			inspectClear(pos);
			require(!old.containsKey(pos),"unique fixture cell "+pos);
			BlockState original=level.getBlockState(pos);
			require(level.setBlock(pos,state,2),"install fixture block "+pos);
			old.put(pos,original);
			installed.put(pos,state);
		}

		void replaceOwned(BlockPos pos,BlockState state) {
			require(level.getBlockState(pos).equals(installed.get(pos)) && level.setBlock(pos,state,2),
				"only replace the fixture's own middle plank "+pos);
			installed.put(pos,state);
		}

		void cleanup() {
			for(var cell:new ArrayList<>(old.entrySet()).reversed()) {
				BlockPos p=cell.getKey();
				// Successful runs re-lease the midpoint before reaching cleanup. Failed runs never
				// load an unavailable chunk just to clean a disposable world, or alter foreign blocks.
				if(LoadedColumns.ready(level,p) && level.getBlockState(p).equals(installed.get(p)))
					level.setBlock(p,cell.getValue(),2);
			}
			for(var p:tickets)level.getChunkSource().removeTicketWithRadius(Anchor.WALL_WORK,p,0);
		}
	}

	private static void require(boolean valid,String message) {
		if(!valid)throw new IllegalStateException("Far linked caravan: "+message);
	}
}
