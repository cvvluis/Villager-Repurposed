package de.villagerplus.net;

import de.villagerplus.VillagerPlus;
import de.villagerplus.block.DorftafelBlock;
import de.villagerplus.village.TradeNetwork;
import de.villagerplus.village.VillageRef;
import de.villagerplus.world.LoadedColumns;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import static de.villagerplus.net.CityTeleport.State.*;

/** Server-thread state for the administrative shortcut; no travel, route, or village-economy state is mutated. */
public final class CityTeleportService {
	private static final int SESSION_TICKS = 4 * 60 * 20;
	private static final int ATTEMPT_TICKS = 20;
	private static final int LOAD_TICKS = 200;
	private static final int RELEASE_TICKS = 20;
	private static final int LOAD_RADIUS = 1;
	private static final int MAX_SIMULTANEOUS = 4;
	private static final double MAX_LINK_DISTANCE = 3000.0;
	private static final TicketType ARRIVAL_CHUNKS = new TicketType(LOAD_TICKS + RELEASE_TICKS + 20L,
		TicketType.FLAG_LOADING | TicketType.FLAG_KEEP_DIMENSION_ACTIVE);
	private static final Map<ServerPlayer, Pending> PENDING = new HashMap<>();
	private static final Map<DestinationChunk, Integer> RELEASING = new HashMap<>();
	private static final Map<ServerPlayer, Session> OPEN = new WeakHashMap<>();
	private static final Map<ServerPlayer, Integer> LAST_ATTEMPT = new WeakHashMap<>();
	private static final int[] HEIGHT_OFFSETS = {0, 1, -1, 2, -2, 3, -3, 4, -4};

	private record Session(ServerLevel level, BlockPos board, BlockEntity boardEntity, BellBlockEntity source, UUID ticket, int opened) {}

	private record DestinationChunk(ServerLevel level, ChunkPos center) {
		void acquire() { level.getChunkSource().addTicketWithRadius(ARRIVAL_CHUNKS, center, LOAD_RADIUS); }
		void release() { level.getChunkSource().removeTicketWithRadius(ARRIVAL_CHUNKS, center, LOAD_RADIUS); }
	}

	private record Pending(Session session, CityTeleport request, DestinationChunk chunk, int started) {}

	private CityTeleportService() {}

	static void register() {
		ServerTickEvents.END_SERVER_TICK.register(CityTeleportService::tick);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			ServerPlayer player = handler.getPlayer();
			cancel(player);
			OPEN.remove(player);
			LAST_ATTEMPT.remove(player);
		});
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			for (var e : new ArrayList<>(PENDING.entrySet())) if (e.getValue().chunk().level().getServer() == server) cancel(e.getKey());
			for (var e : new ArrayList<>(RELEASING.entrySet())) if (e.getKey().level().getServer() == server) {
				e.getKey().release();
				RELEASING.remove(e.getKey());
			}
			OPEN.entrySet().removeIf(e -> e.getValue().level().getServer() == server);
		});
	}


	private static boolean permitted(ServerPlayer player) {
		return player.isAlive() && !player.isSpectator()
			&& player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
	}

	/** Called only after physical interaction with the board, never by client refresh requests. */
	public static void openFromUse(ServerLevel level, ServerPlayer player, BlockPos board, VillageRef source) {
		if (!ServerPlayNetworking.canSend(player, CityTeleport.State.TYPE)) return;
		var session = grant(level, player, board, source);
		if (session != null) ServerPlayNetworking.send(player, new CityTeleport.State(board, session, READY));
	}

	static UUID grant(ServerLevel level, ServerPlayer player, BlockPos board, VillageRef source) {
		cancel(player);
		OPEN.remove(player);
		if (!permitted(player) || !(source.bellEntity() instanceof BellBlockEntity bell)
			|| bellAt(level, source.bell()) != bell) return null;
		BlockEntity boardEntity = activeBoard(level, player, board);
		if (boardEntity == null) return null;
		UUID ticket = UUID.randomUUID();
		OPEN.put(player, new Session(level, board.immutable(), boardEntity, bell, ticket, level.getServer().getTickCount()));
		return ticket;
	}

	public static void handle(ServerPlayer player, CityTeleport payload) {
		if (payload.closing()) {
			close(player, payload);
			return;
		}
		reply(player, payload, trip(player, payload));
	}

	private static void reply(ServerPlayer player, CityTeleport payload, int status) {
		if (ServerPlayNetworking.canSend(player, CityTeleport.State.TYPE)) {
			ServerPlayNetworking.send(player, new CityTeleport.State(payload.board(), payload.ticket(), status));
		}
	}

	static void close(ServerPlayer player, CityTeleport payload) {
		Session s = OPEN.get(player);
		if (matches(s, payload)) {
			cancel(player);
			OPEN.remove(player);
		}
	}

	private static void cancel(ServerPlayer player) {
		var old = PENDING.remove(player);
		if (old != null) old.chunk().release();
	}

	private static boolean validSession(ServerPlayer player, Session s, int now) {
		return now - s.opened() >= 0 && now - s.opened() < SESSION_TICKS && permitted(player)
			&& activeBoard(s.level(), player, s.board()) == s.boardEntity()
			&& bellAt(s.level(), s.source().getBlockPos()) == s.source();
	}

	private static boolean readyArea(ServerLevel level, BlockPos destination) {
		return LoadedColumns.readyRectangle(level, destination.getX() - 9, destination.getZ() - 9,
			destination.getX() + 9, destination.getZ() + 9);
	}

	static int trip(ServerPlayer player, CityTeleport payload) {
		Session s = OPEN.get(player);
		if (!matches(s, payload)) return REOPEN;
		ServerLevel level = s.level();
		int now = level.getServer().getTickCount();
		if (!validSession(player, s, now)) {
			cancel(player);
			OPEN.remove(player);
			return REOPEN;
		}
		if (PENDING.containsKey(player)) return LOADING;
		if (player.isSleeping() || player.isPassenger() || player.isVehicle()) return UNAVAILABLE;
		Integer previous = LAST_ATTEMPT.get(player);
		if (previous != null && now - previous >= 0 && now - previous < ATTEMPT_TICKS) return WAIT;
		LAST_ATTEMPT.put(player, now);
		BlockPos destination = payload.destination();
		if (!discovered(level, s.source(), destination) || !level.getWorldBorder().isWithinBounds(destination)) return UNAVAILABLE;
		if (LoadedColumns.ready(level, destination)) {
			if (!destinationStillLinked(level, s.source(), destination)) return UNAVAILABLE;
			BlockPos landing = landing(level, player, destination);
			if (landing != null) {
				move(player, landing);
				OPEN.remove(player);
				return ARRIVED;
			}
			if (readyArea(level, destination)) return NO_LANDING;
		}
		var chunk = new DestinationChunk(level, ChunkPos.containing(destination));
		if (PENDING.size() + RELEASING.size() >= MAX_SIMULTANEOUS || RELEASING.containsKey(chunk)
			|| PENDING.values().stream().anyMatch(p -> p.chunk().equals(chunk))) return WAIT;
		chunk.acquire();
		PENDING.put(player, new Pending(s, payload, chunk, now));
		return LOADING;
	}

	private static void tick(MinecraftServer server) {
		int now = server.getTickCount();
		for (var e : new ArrayList<>(RELEASING.entrySet())) if (e.getKey().level().getServer() == server && now - e.getValue() >= 0) {
			e.getKey().release();
			RELEASING.remove(e.getKey());
		}
		if (now % 4 != 0 || PENDING.isEmpty()) return;
		for (var entry : new ArrayList<>(PENDING.entrySet())) {
			ServerPlayer player = entry.getKey();
			Pending p = entry.getValue();
			if (p.chunk().level().getServer() != server) continue;
			int result = poll(player, p, now);
			if (result == LOADING) continue;
			PENDING.remove(player);
			if (result == ARRIVED) RELEASING.put(p.chunk(), now + RELEASE_TICKS);
			else p.chunk().release();
			if (server.getPlayerList().getPlayer(player.getUUID()) == player) reply(player, p.request(), result);
		}
	}

	private static int poll(ServerPlayer player, Pending pending, int now) {
		Session s = pending.session();
		BlockPos destination = pending.request().destination();
		ServerLevel level = s.level();
		if (OPEN.get(player) != s || !validSession(player, s, now)) {
			OPEN.remove(player);
			return REOPEN;
		}
		if (player.isSleeping() || player.isPassenger() || player.isVehicle()
			|| !discovered(level, s.source(), destination) || !level.getWorldBorder().isWithinBounds(destination)) return UNAVAILABLE;
		if (now - pending.started() >= LOAD_TICKS) return LOAD_TIMEOUT;
		if (!readyArea(level, destination)) return LOADING;
		if (!destinationStillLinked(level, s.source(), destination)) return UNAVAILABLE;
		BlockPos landing = landing(level, player, destination);
		if (landing == null) return NO_LANDING;
		move(player, landing);
		OPEN.remove(player);
		return ARRIVED;
	}

	static void move(ServerPlayer player, BlockPos landing) {
		Vec3 pos = Vec3.atBottomCenterOf(landing);
		player.connection.teleport(pos.x, pos.y, pos.z, player.getYRot(), player.getXRot());
		player.resetFallDistance();
	}

	private static boolean matches(Session s, CityTeleport p) {
		return s != null && s.board().equals(p.board()) && s.ticket().equals(p.ticket());
	}

	private static BlockEntity activeBoard(ServerLevel level, ServerPlayer player, BlockPos board) {
		if (player.level() != level || !player.isWithinBlockInteractionRange(board, 1.0)) return null;
		var state = LoadedColumns.state(level, board);
		if (state == null || !(state.getBlock() instanceof DorftafelBlock) || !DorftafelBlock.complete(level, board, state)) return null;
		BlockPos eye = BlockPos.containing(player.getEyePosition());
		if (!LoadedColumns.readyRectangle(level, eye.getX(), eye.getZ(), board.getX(), board.getZ())) return null;
		var hit = level.clip(new ClipContext(player.getEyePosition(), Vec3.atCenterOf(board),
			ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
		if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(board)) return null;
		return level.getBlockEntity(DorftafelBlock.parts(state, board)[1].above());
	}

	private static BellBlockEntity bellAt(ServerLevel level, BlockPos bell) {
		var state = LoadedColumns.state(level, bell);
		return state != null && state.is(Blocks.BELL) && level.getBlockEntity(bell) instanceof BellBlockEntity entity
			&& entity.getAttached(VillagerPlus.VILLAGE) != null ? entity : null;
	}

	static boolean discovered(ServerLevel level, BellBlockEntity source, BlockPos destination) {
		if (source.getBlockPos().equals(destination)) return false;
		TradeNetwork network = source.getAttached(VillagerPlus.NETWORK);
		if (network == null) return false;
		String dimension = level.dimension().identifier().toString();
		return network.links().stream().anyMatch(link -> link.dimension().equals(dimension) && link.bell().equals(destination)
			&& (link.mapped() || source.getBlockPos().distSqr(destination) <= MAX_LINK_DISTANCE * MAX_LINK_DISTANCE));
	}


	private static boolean destinationStillLinked(ServerLevel level, BellBlockEntity source, BlockPos destination) {
		var bell = bellAt(level, destination);
		if (bell == null) return false;
		if (source.getBlockPos().distSqr(destination) <= MAX_LINK_DISTANCE * MAX_LINK_DISTANCE) return true;
		TradeNetwork reciprocal = bell.getAttached(VillagerPlus.NETWORK);
		if (reciprocal == null) return false;
		String dimension = level.dimension().identifier().toString();
		return reciprocal.links().stream().anyMatch(link -> link.mapped() && link.dimension().equals(dimension)
			&& link.bell().equals(source.getBlockPos()));
	}

	static BlockPos landing(ServerLevel level, ServerPlayer player, BlockPos bell) {
		for (int radius = 2; radius <= 8; radius++) {
			for (int dy : HEIGHT_OFFSETS) {
				for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
					if (Math.abs(dx) + Math.abs(dz) != radius) continue;
					BlockPos feet = bell.offset(dx, dy, dz);
					if (safeLanding(level, player, feet)) return feet;
				}
			}
		}
		return null;
	}

	static boolean safeLanding(ServerLevel level, ServerPlayer player, BlockPos feet) {
		BlockPos floor = feet.below();
		if (level.isOutsideBuildHeight(floor) || level.isOutsideBuildHeight(feet.above())
			|| !LoadedColumns.readyRectangle(level, feet.getX() - 1, feet.getZ() - 1, feet.getX() + 1, feet.getZ() + 1)) return false;
		var dimensions = player.getDimensions(Pose.STANDING);
		if (dimensions.width() >= 1 || dimensions.height() >= 2) return false;
		AABB room = dimensions.makeBoundingBox(Vec3.atBottomCenterOf(feet));
		if (!level.getWorldBorder().isWithinBounds(room)) return false;
		var support = level.getBlockState(floor);
		return support.getFluidState().isEmpty() && !support.is(Blocks.MAGMA_BLOCK)
			&& support.isFaceSturdy(level, floor, Direction.UP)
			&& level.getBlockState(feet).isAir() && level.getBlockState(feet.above()).isAir()
			&& level.noCollision(player, room);
	}
}
