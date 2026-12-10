package de.villagerplus.village;

import de.villagerplus.VillagerPlus;
import de.villagerplus.job.JobManager;
import de.villagerplus.world.LoadedColumns;
import net.fabricmc.loader.api.FabricLoader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.clock.ServerClockManager;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** A staged guest walks natively to a real host; the ordinary guest tick discovers its genuine origin. */
public final class GuestOriginUnloadedRestartChecks {
	private static final BlockPos HUB = new BlockPos(39608, 289, 39608);
	private static final BlockPos REMOTE = HUB.east(512);
	private static Stage stage;
	private static long verifyBegan = -1;
	private static boolean releasingRemote, preparedHere;
	private GuestOriginUnloadedRestartChecks() { }

	/** Run false then true on the same disposable world, in separate JVMs. Returns -1 while pending. */
	public static int run(ServerLevel level, boolean verify) throws Exception {
		require(FabricLoader.getInstance().isDevelopmentEnvironment()
			&& "vp-featurebundle59-final3-live".equals(level.getServer().getWorldData().getLevelName()),
			"requires the explicitly named disposable world");
		require(Anchor.MAX_KEPT_VILLAGES == 0, "set -Dvillagerplus.keptVillages=0 in both server JVMs, never remove non-fixture tickets");
		if (verify) {
			require(!preparedHere && stage==null, "verification requires a genuinely new server JVM");
			return verify(level);
		}
		if (stage == null) stage = new Stage(level);
		try {
			if (!stage.ready()) return -1;
			if (stage.guest == null) { stage.setup(); return -1; }
			int count = stage.tick();
			if (count > 0) { stage.finish(); preparedHere=true; stage = null; }
			return count;
		} catch (Exception e) {
			stage.cleanup();
			stage = null;
			throw e;
		}
	}

	private static boolean ticket(ServerLevel level, ChunkPos pos) {
		level.getChunkSource().addTicketWithRadius(Anchor.WALL_WORK, pos, 2);
		var chunk = level.getChunkSource().getChunkNow(pos.x(), pos.z());
		return chunk != null && chunk.getFullStatus().isOrAfter(FullChunkStatus.ENTITY_TICKING)
			&& level.isPositionEntityTicking(pos.getMiddleBlockPosition(HUB.getY()));
	}

	private static VillageRef village(ServerLevel level, BlockPos bell) {
		require(LoadedColumns.ready(level,bell) && level.getBlockEntity(bell) instanceof net.minecraft.world.level.block.entity.BellBlockEntity,
			"actual loaded fixture bell at "+bell);
		var entity=level.getBlockEntity(bell);
		return new VillageRef(bell,entity.getAttachedOrCreate(VillagerPlus.VILLAGE),entity);
	}

	private static int verify(ServerLevel level) {
		if (verifyBegan < 0) verifyBegan=level.getGameTime();
		require(level.getGameTime()-verifyBegan < 1200, "restart check timed out");
		require(level.players().stream().noneMatch(p->p.blockPosition().distSqr(REMOTE)<=128.0*128.0), "no player at origin");
		if (!ticket(level,ChunkPos.containing(HUB))) return -1;
		String dim=Network.dim(level);
		var host=village(level,HUB);
		var local=Network.of(host.bellEntity());
		require(neutral(local,dim,REMOTE), "actual host bell reloaded with only neutral one-sided contact and no trade");
		if (!releasingRemote) {
			require(!LoadedColumns.ready(level,REMOTE), "new JVM initially loads host only");
			require(row(level,host,false) && !LoadedColumns.ready(level,REMOTE) && Network.of(host.bellEntity()).equals(local),
				"actual board row shows unloaded origin and does not load it or change the saved contact");
			releasingRemote=true;
			return -1;
		}
		if (!ticket(level,ChunkPos.containing(REMOTE))) return -1;
		var remote=village(level,REMOTE);
		if (Network.guestOrigin(level,remote)==null || Network.guestOrigin(level,host)==null) return -1;
		var peer=Network.of(remote.bellEntity());
		require(peer.links().isEmpty(), "new JVM remote still had no reciprocal link before refresh");
		require(Network.of(host.bellEntity()).links().getFirst().name().equals(Network.villageName(remote)), "reloaded exact named origin still has its saved resident");
		require(row(level,host,true) && Network.reciprocalLink(Network.of(host.bellEntity()),Network.of(remote.bellEntity()),dim,HUB,REMOTE)
			&& neutral(Network.of(host.bellEntity()),dim,REMOTE) && neutral(Network.of(remote.bellEntity()),dim,HUB),
			"board refresh reconciles only neutral reciprocal contact, never a visit, route or trade");
		System.out.println("VP_G14_UNLOADED_GUEST_RESTART host=one-sided unloaded-row=yes reloaded=reciprocal");
		for (BlockPos p : List.of(HUB,REMOTE)) level.getChunkSource().removeTicketWithRadius(Anchor.WALL_WORK,ChunkPos.containing(p),2);
		return 4;
	}

	private static boolean row(ServerLevel level, VillageRef host, boolean loaded) {
		return Network.neighborRows(level,host).stream().map(s->s.split("\\|",-1)).anyMatch(c->c.length==16
			&& c[6].equals(loaded ? "1" : "0") && c[10].equals(loaded ? "1" : "0")
			&& c[11].equals(Network.dim(level)) && c[12].equals(Long.toString(REMOTE.asLong()))
			&& c[15].equals("aus") && (loaded || c[7].contains("Gegenort nicht geladen")));
	}

	private static boolean neutral(TradeNetwork network,String dim,BlockPos bell) {
		int index=network.linkIndex(dim,bell);
		if (index<0 || network.links().size()!=1) return false;
		var link=network.links().get(index);
		return link.relation()==10 && !link.route() && link.population()==1 && link.lastVisitDay()==-1L
			&& network.tradeBalance().isEmpty();
	}

	private static final class Stage {
		final ServerLevel level;
		final BlockPos remoteBell = REMOTE, depot = HUB.east(3), start = HUB.west(17);
		final Set<ChunkPos> chunks = new LinkedHashSet<>();
		final Map<BlockPos, BlockState> old = new LinkedHashMap<>();
		final List<Villager> actors = new ArrayList<>();
		final AABB giftArea = new AABB(HUB).inflate(9,4,9);
		final Set<UUID> oldDrops = new LinkedHashSet<>();
		final long clock, boot;
		boolean release;
		long released;
		VillageRef host, remote;
		Villager guest;
		Network.GuestOrigin origin;
		Guests.State visit;
		Map<UUID, Guests.State> visits;
		Vec3 initial, before;
		long began;
		double peak;

		Stage(ServerLevel level) {
			this.level = level;
			clock = level.getOverworldClockTime();
			boot=level.getGameTime();
			for (int x = -20; x <= 6; x++) chunks.add(ChunkPos.containing(HUB.east(x)));
			chunks.add(ChunkPos.containing(remoteBell));
		}

		boolean ready() {
			require(level.getGameTime()-boot < 2400,"prep overall tick budget");
			boolean ready=true;
			for (ChunkPos p : chunks) {
				if (release && p.equals(ChunkPos.containing(remoteBell))) continue;
				ready &= ticket(level,p);
			}
			return ready;
		}

		@SuppressWarnings("unchecked")
		void setup() throws Exception {
			for (var item : level.getEntitiesOfClass(ItemEntity.class,giftArea)) oldDrops.add(item.getUUID());
			for (int x=-20;x<=6;x++) for (int z=-3;z<=3;z++) put(HUB.offset(x,-1,z),Blocks.DIRT.defaultBlockState());
			for (int x=-2;x<=2;x++) for (int z=-2;z<=3;z++) put(remoteBell.offset(x,-1,z),Blocks.DIRT.defaultBlockState());
			put(HUB,Blocks.BELL.defaultBlockState());
			put(depot,Blocks.CHEST.defaultBlockState());
			put(remoteBell,Blocks.BELL.defaultBlockState());
			host = village(level,HUB);
			remote = village(level,remoteBell);
			host.data().chest = Optional.of(depot);
			var from = spawn(remoteBell.south(2), true, VillagerProfession.NITWIT);
			Villages.bindResident(level,remote,from,null);
			var resident = spawn(HUB.south(2), true, VillagerProfession.NITWIT);
			Villages.bindResident(level,host,resident,null);
			origin = Network.guestOrigin(level,remote);
			require(origin != null && origin.bell().pos().equals(remoteBell) && origin.population() == 1,
				"ordinary origin selection identifies the actual inhabited neighbor");
			require(Network.of(host.bellEntity()).links().isEmpty() && Network.of(remote.bellEntity()).links().isEmpty(),
				"there is no pre-existing discovery or reciprocal relationship");

			var map = Guests.class.getDeclaredField("ACTIVE");
			map.setAccessible(true);
			visits = (Map<UUID,Guests.State>) map.get(null);
			guest = spawn(start,true,VillagerProfession.CARTOGRAPHER);
			setClock(Math.floorDiv(clock,24000L)*24000L+1400);
			before = initial = guest.position();
			release=true;
			released=level.getGameTime();
			level.getChunkSource().removeTicketWithRadius(Anchor.WALL_WORK,ChunkPos.containing(remoteBell),2);
		}

		Villager spawn(BlockPos pos, boolean parked, net.minecraft.resources.ResourceKey<VillagerProfession> profession) {
			var actor = EntityTypes.VILLAGER.create(level,EntitySpawnReason.COMMAND);
			require(actor != null,"real actor");
			var feet = Vec3.atBottomCenterOf(pos);
			actor.setPos(feet.x,feet.y,feet.z);
			actor.setOnGround(true);
			actor.setNoAi(parked);
			actor.setPersistenceRequired();
			actor.addTag("vp090_fixture");
			actor.setVillagerData(actor.getVillagerData().withProfession(level.registryAccess(),profession));
			actor.setVillagerXp(1);
			require(level.addFreshEntity(actor),"loaded actor");
			actors.add(actor);
			JobManager.state(actor).nextHousing = level.getGameTime()+900;
			return actor;
		}

		int tick() {
			require(level.players().stream().noneMatch(p->p.blockPosition().distSqr(remoteBell)<=128.0*128.0),
				"no human visited the origin");
			String dim=Network.dim(level);
			var local=Network.of(host.bellEntity());
			if (visit==null) {
				require(initial.equals(guest.position()) && local.links().isEmpty(),"parked traveler; no premature contact");
				require(level.getGameTime()-released<1500,"origin failed to unload after releasing only its fixture ticket");
				if (LoadedColumns.ready(level,remoteBell)) return -1;
				guest.setNoAi(false);
				visit=new Guests.State(GlobalPos.of(level.dimension(),HUB),start,origin.name(),origin,level.getGameTime());
				visits.put(guest.getUUID(),visit);
				guest.addTag(Guests.TAG);
				began=level.getGameTime();
				return -1;
			}
			require(!LoadedColumns.ready(level,remoteBell),"origin remains unloaded throughout physical walk and arrival");
			long elapsed=level.getGameTime()-began;
			var pos=guest.position();
			peak=Math.max(peak,before.distanceTo(pos));
			before=pos;
			require(guest.isAlive() && peak<1.3,"continuous native guest movement");
			if (!visit.arrived) {
				require(local.links().isEmpty(),"no contact until arrival");
			} else {
				require(initial.distanceTo(pos)>=10 && guest.blockPosition().distSqr(depot)<=64
					&& neutral(local,dim,remoteBell) && local.links().getFirst().name().equals(origin.name()),
					"same traveler physically reached the host and recorded exact neutral origin identity");
				require(row(level,host,false) && !LoadedColumns.ready(level,remoteBell)
					&& Network.of(host.bellEntity()).equals(local),"one-sided board row did not load or modify the origin");
				System.out.println("VP_G14_UNLOADED_GUEST_PREP tick="+elapsed+" distance="+initial.distanceTo(pos)
					+" unloadTicks="+(began-released));
				return 5;
			}
			require(elapsed < 360,"native guest timed out at "+pos);
			return -1;
		}

		void finish() {
			visits.remove(guest.getUUID());
			Villages.forget(guest.getUUID());
			guest.discard();
			setClock(clock);
			require(!LoadedColumns.ready(level,remoteBell),"origin still unloaded at checkpoint");
			require(level.getServer().saveEverything(true,true,true),"explicit flushed same-world checkpoint");
			for (var p : chunks) if (!p.equals(ChunkPos.containing(remoteBell)))
				level.getChunkSource().removeTicketWithRadius(Anchor.WALL_WORK,p,2);
		}

		void put(BlockPos pos, BlockState state) {
			var prior = level.getBlockState(pos);
			require(prior.isAir() && old.putIfAbsent(pos,prior) == null,"empty isolated fixture cell "+pos);
			require(level.setBlock(pos,state,2),"prepared fixture cell "+pos);
		}

		void setClock(long value) {
			var key = level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
			((ServerClockManager)level.getServer().overworld().clockManager()).setTotalTicks(key,value);
		}

		void cleanup() {
			if (guest != null && visits != null) visits.remove(guest.getUUID());
			for (var actor : actors) { Villages.forget(actor.getUUID()); actor.discard(); }
			if (host != null) {
				for (var item : level.getEntitiesOfClass(ItemEntity.class,giftArea))
					if (!oldDrops.contains(item.getUUID())) item.discard();
				var box = host.chest(level);
				if (box != null) box.clearContent();
			}
			for (var e : new ArrayList<>(old.entrySet()).reversed())
				if (LoadedColumns.ready(level,e.getKey())) level.setBlock(e.getKey(),e.getValue(),2);
			setClock(clock);
			for (var p : chunks) level.getChunkSource().removeTicketWithRadius(Anchor.WALL_WORK,p,2);
		}
	}

	private static void require(boolean valid,String message) {
		if (!valid) throw new IllegalStateException("G14 unloaded guest restart fixture: "+message);
	}
}
