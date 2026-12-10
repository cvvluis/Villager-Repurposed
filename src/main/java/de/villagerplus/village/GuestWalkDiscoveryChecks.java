package de.villagerplus.village;

import de.villagerplus.VillagerPlus;
import de.villagerplus.job.JobManager;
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
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** A staged guest walks natively to a real host; the ordinary guest tick discovers its genuine origin. */
public final class GuestWalkDiscoveryChecks {
	private static final BlockPos HUB = new BlockPos(39208, 307, 39208);
	private static Stage stage;
	private GuestWalkDiscoveryChecks() { }

	public static int run(ServerLevel level) throws Exception {
		if (stage == null) stage = new Stage(level);
		try {
			if (!stage.ready()) return -1;
			if (stage.guest == null) { stage.setup(); return -1; }
			int count = stage.tick();
			if (count > 0) { stage.cleanup(); stage = null; }
			return count;
		} catch (Exception e) {
			stage.cleanup();
			stage = null;
			throw e;
		}
	}

	private static final class Stage {
		final ServerLevel level;
		final BlockPos remoteBell = HUB.east(256), depot = HUB.east(3), start = HUB.west(17);
		final Set<ChunkPos> chunks = new LinkedHashSet<>();
		final Map<BlockPos, BlockState> old = new LinkedHashMap<>();
		final List<Villager> actors = new ArrayList<>();
		final AABB giftArea = new AABB(HUB).inflate(9,4,9);
		final Set<UUID> oldDrops = new LinkedHashSet<>();
		final long clock;
		VillageRef host, remote;
		Villager guest, lateGuest;
		Network.GuestOrigin origin;
		Guests.State visit;
		Map<UUID, Guests.State> visits;
		Vec3 initial, before;
		long began, foundAt = -1, lateRemovedAt = -1;
		double peak;
		TradeNetwork firstLocal, firstRemote;

		Stage(ServerLevel level) {
			this.level = level;
			clock = level.getOverworldClockTime();
			for (int x = -20; x <= 6; x++) chunks.add(ChunkPos.containing(HUB.east(x)));
			chunks.add(ChunkPos.containing(remoteBell));
		}

		boolean ready() {
			boolean ready = true;
			for (ChunkPos p : chunks) {
				level.getChunkSource().addTicketWithRadius(Anchor.WALL_WORK, p, 2);
				var c = level.getChunkSource().getChunkNow(p.x(),p.z());
				if (c == null || !c.getFullStatus().isOrAfter(FullChunkStatus.ENTITY_TICKING)
					|| !level.isPositionEntityTicking(p.getMiddleBlockPosition(HUB.getY()))) ready = false;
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
			host = village(HUB);
			remote = village(remoteBell);
			host.data().chest = Optional.of(depot);
			var from = spawn(remoteBell.south(2), true, VillagerProfession.NITWIT);
			Villages.bindResident(level,remote,from,null);
			var resident = spawn(HUB.south(2), true, VillagerProfession.NITWIT);
			Villages.bindResident(level,host,resident,null);
			origin = Network.nextGuestOrigin(level,host);
			require(origin != null && origin.bell().pos().equals(remoteBell) && origin.population() == 1,
				"ordinary origin selection identifies the actual inhabited neighbor");
			require(Network.of(host.bellEntity()).links().isEmpty() && Network.of(remote.bellEntity()).links().isEmpty(),
				"there is no pre-existing discovery or reciprocal relationship");

			var map = Guests.class.getDeclaredField("ACTIVE");
			map.setAccessible(true);
			visits = (Map<UUID,Guests.State>) map.get(null);
			// Spawn is prepared at the approach lane; only the normal production guest tick can accept arrival.
			guest = spawn(start,false,VillagerProfession.CARTOGRAPHER);
			visit = new Guests.State(GlobalPos.of(level.dimension(), HUB), start, origin.name(), origin, level.getGameTime());
			lateGuest = spawn(depot.south(1), true, VillagerProfession.LIBRARIAN);
			visits.put(lateGuest.getUUID(), new Guests.State(GlobalPos.of(level.dimension(), HUB), lateGuest.blockPosition(),
				origin.name(), origin, level.getGameTime() - Guests.ARRIVAL_TIMEOUT_TICKS));
			lateGuest.addTag(Guests.TAG);
			visits.put(guest.getUUID(),visit);
			guest.addTag(Guests.TAG);
			setClock(Math.floorDiv(clock,24000L)*24000L+1400);
			before = initial = guest.position();
			began = level.getGameTime();
		}

		VillageRef village(BlockPos bell) {
			var entity = level.getBlockEntity(bell);
			return new VillageRef(bell,entity.getAttachedOrCreate(VillagerPlus.VILLAGE),entity);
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
			long elapsed = level.getGameTime()-began;
			var pos = guest.position();
			peak = Math.max(peak, before.distanceTo(pos));
			before = pos;
			require(guest.isAlive() && peak < 1.3,"continuous native guest movement");
			require(level.players().stream().noneMatch(p->p.blockPosition().distSqr(remoteBell)<=40.0*40.0),
				"no human visited the origin");
			String dim = Network.dim(level);
			var local = Network.of(host.bellEntity());
			var other = Network.of(remote.bellEntity());
			if (lateRemovedAt < 0 && !lateGuest.isAlive()) {
				require(!visits.containsKey(lateGuest.getUUID()), "late visitor released from the native host queue");
				lateRemovedAt = elapsed;
				System.out.println("VP_G14_NATIVE_GUEST_TIMEOUT tick="+elapsed);
			}
			if (!visit.arrived) {
				require(host.chest(level).isEmpty()
					&& level.getEntitiesOfClass(ItemEntity.class,giftArea).stream().allMatch(item -> oldDrops.contains(item.getUUID())),
					"the timed-out traveler produced no gift before the actual guest arrives");
				require(local.linkIndex(dim,remoteBell) < 0 && other.linkIndex(dim,HUB) < 0,
					"no premature discovery while still on the road");
			} else if (foundAt < 0) {
				require(lateRemovedAt >= 0 && lateRemovedAt <= 42, "expired native visit was cleared with no additional wait");
				require(initial.distanceTo(pos) >= 10 && guest.blockPosition().distSqr(depot) <= 64
					&& Network.reciprocalLink(local,other,dim,HUB,remoteBell),
					"same guest has actually walked to this host and unlocked both genuine villages");
				require(neutral(local,dim,remoteBell) && neutral(other,dim,HUB)
					&& VillageMap.mapNeighborBells(level,host).contains(remoteBell),
					"the neighbor is discoverable without credit for trade or a built route");
				var tag = host.bellEntity().saveWithFullMetadata(level.registryAccess());
				var savedBell = BlockEntity.loadStatic(HUB,level.getBlockState(HUB),tag,level.registryAccess());
				require(savedBell != null && Network.of(savedBell).equals(local),
					"the actual Bell attachment survives tile NBT save/reload");
				foundAt=elapsed;
				firstLocal=local;
				firstRemote=other;
				System.out.println("VP_G14_NATIVE_GUEST_CONTACT tick="+elapsed+" distance="+initial.distanceTo(pos)+" peak="+peak);
			} else {
				require(local.equals(firstLocal) && other.equals(firstRemote),"no repeat discovery on later guest ticks");
				if (elapsed >= foundAt + 42) return 9;
			}
			if (elapsed >= 360) throw new IllegalStateException("G14 bounded native guest: pos="+pos+" arrived="+visit.arrived
				+" walk="+guest.getBrain().getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET));
			return -1;
		}

		boolean neutral(TradeNetwork network,String dim,BlockPos bell) {
			int index = network.linkIndex(dim,bell);
			if (index < 0) return false;
			var link = network.links().get(index);
			return link.relation() == 10 && !link.route() && link.lastVisitDay() == -1L && network.tradeBalance().isEmpty();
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
			if (lateGuest != null && visits != null) visits.remove(lateGuest.getUUID());
			for (var actor : actors) { Villages.forget(actor.getUUID()); actor.discard(); }
			if (host != null) {
				for (var item : level.getEntitiesOfClass(ItemEntity.class,giftArea))
					if (!oldDrops.contains(item.getUUID())) item.discard();
				var box = host.chest(level);
				if (box != null) box.clearContent();
			}
			for (var e : new ArrayList<>(old.entrySet()).reversed()) level.setBlock(e.getKey(),e.getValue(),2);
			setClock(clock);
			for (var p : chunks) level.getChunkSource().removeTicketWithRadius(Anchor.WALL_WORK,p,2);
		}
	}

	private static void require(boolean valid,String message) {
		if (!valid) throw new IllegalStateException("G14 guest route fixture: "+message);
	}
}
