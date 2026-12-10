package de.villagerplus.net;

import com.mojang.authlib.GameProfile;
import de.villagerplus.VillagerPlus;
import de.villagerplus.block.DorftafelBlock;
import de.villagerplus.block.ModBlocks;
import de.villagerplus.village.TradeNetwork;
import de.villagerplus.village.VillageRef;
import de.villagerplus.world.LoadedColumns;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import static de.villagerplus.net.CityTeleport.State.*;

/** End-to-end server admission and real native movement, with an unopened local packet listener. */
public final class CityTeleportChecks {
	private CityTeleportChecks() {}

	public static int run(ServerLevel level, BlockPos at) {
		BlockPos source = at.east(8);
		BlockPos destination = at.east(24);
		BlockPos safe = destination.west(2);
		BlockPos unloaded = at.east(100_000);
		BlockPos obstacle = at.south().above();
		BlockState boardState = ModBlocks.DORFTAFEL.defaultBlockState().setValue(DorftafelBlock.FACING, Direction.SOUTH);
		var before = new LinkedHashMap<BlockPos, BlockState>();
		var stand = Vec3.atBottomCenterOf(at.south(2));
		var admin = new Actor(level, stand, true, false);
		var guestAdmin = new Actor(level, stand, true, false);
		var ordinary = new Actor(level, stand, false, false);
		var creative = new Actor(level, stand, false, true);
		var coldAdmin = new Actor(level, stand, true, false);
		var stalledAdmin = new Actor(level, stand, true, false);
		try {
			for (BlockPos part : DorftafelBlock.parts(boardState, at)) {
				remember(level, before, part);
				remember(level, before, part.above());
			}
			DorftafelBlock.placeAll(level, at, boardState);
			for (int y = 0; y <= 2; y++) for (int z = 1; z <= 2; z++) put(level, before, at.south(z).above(y), Blocks.AIR);
			put(level, before, source.below(), Blocks.STONE);
			put(level, before, destination.below(), Blocks.STONE);
			put(level, before, source, Blocks.BELL);
			put(level, before, destination, Blocks.BELL);
			var from = (BellBlockEntity) level.getBlockEntity(source);
			var to = (BellBlockEntity) level.getBlockEntity(destination);
			var ref = new VillageRef(source, from.getAttachedOrCreate(VillagerPlus.VILLAGE), from);
			to.getAttachedOrCreate(VillagerPlus.VILLAGE);
			String dimension = level.dimension().identifier().toString();
			var link = new TradeNetwork.Link(dimension, destination, "City B", 10, false, 1, 0);
			var coldLink = new TradeNetwork.Link(dimension, unloaded, "Out of range of the loaded world", 10, false, 1, 0);
			var data = TradeNetwork.create(source, "plains").withLinks(List.of(link, coldLink)).withCooldown("untouched", 900L);
			from.setAttached(VillagerPlus.NETWORK, data);

			int checks = 0;
			checks += check(CityTeleportService.grant(level, ordinary, at, ref) == null
				&& CityTeleportService.grant(level, creative, at, ref) == null, "Survival and Creative without teleport permission receive no token");
			admin.spectator = true;
			checks += check(CityTeleportService.grant(level, admin, at, ref) == null, "a spectator with operator permission receives no token");
			admin.spectator = false;
			UUID ticket = CityTeleportService.grant(level, admin, at, ref);
			checks += check(ticket != null && DorftafelBlock.complete(level, at, level.getBlockState(at)), "native board can issue an operator token");
			CityTeleport request = new CityTeleport(at, ticket, destination, false);
			checks += check(CityTeleportService.trip(guestAdmin, request) == REOPEN
				&& CityTeleportService.trip(admin, new CityTeleport(at.above(), ticket, destination, false)) == REOPEN,
				"session token cannot be reused by an operator on a different board or with another player");
			checks += check(!CityTeleportService.discovered(level, from, source)
				&& !CityTeleportService.discovered(level, from, destination.north()), "origin and arbitrary destination coordinates are not discovered cities");

			UUID coldTicket = CityTeleportService.grant(level, coldAdmin, at, ref);
			checks += check(coldTicket != null && !LoadedColumns.ready(level, unloaded)
				&& CityTeleportService.trip(coldAdmin, new CityTeleport(at, coldTicket, unloaded, false)) == UNAVAILABLE
				&& !LoadedColumns.ready(level, unloaded) && coldAdmin.position().equals(stand), "loaded-only cold target rejects movement without loading chunks");
			checks += check(CityTeleportService.trip(coldAdmin, new CityTeleport(at, coldTicket, destination, false)) == WAIT,
				"changing the target cannot bypass the per-operator cooldown");

			put(level, before, safe.below(), Blocks.MAGMA_BLOCK);
			put(level, before, safe, Blocks.AIR);
			put(level, before, safe.above(), Blocks.AIR);
			checks += check(!CityTeleportService.safeLanding(level, admin, safe), "magma support is unsafe even when the head and feet are clear");
			put(level, before, safe.below(), Blocks.STONE);
			put(level, before, safe.above(), Blocks.STONE);
			checks += check(!CityTeleportService.safeLanding(level, admin, safe), "blocked head room is not a landing spot");
			put(level, before, safe.above(), Blocks.AIR);
			put(level, before, safe, Blocks.WATER);
			checks += check(!CityTeleportService.safeLanding(level, admin, safe), "water in the landing body is rejected");
			put(level, before, safe, Blocks.AIR);
			checks += check(CityTeleportService.safeLanding(level, admin, safe), "clear supported dry cell beside the city is valid");

			UUID stalledTicket = CityTeleportService.grant(level, stalledAdmin, at, ref);
			put(level, before, obstacle, Blocks.STONE);
			checks += check(stalledTicket != null
				&& CityTeleportService.trip(stalledAdmin, new CityTeleport(at, stalledTicket, destination, false)) == REOPEN
				&& stalledAdmin.position().equals(stand), "a new obstruction blocks the open source board and prevents movement");
			put(level, before, obstacle, Blocks.AIR);

			checks += check(CityTeleportService.trip(admin, request) == ARRIVED && Vec3.atBottomCenterOf(safe).equals(admin.position()),
				"actual native teleport moves the authorized operator to the selected safe landing rather than the bell");
			checks += check(CityTeleportService.trip(admin, request) == REOPEN && from.getAttached(VillagerPlus.NETWORK) == data,
				"a successful ticket cannot replay and no trade, civilian cooldown, or network state was changed");
			CityTeleportService.close(coldAdmin, new CityTeleport(at, coldTicket, BlockPos.ZERO, true));
			checks += check(CityTeleportService.trip(coldAdmin, new CityTeleport(at, coldTicket, destination, false)) == REOPEN,
				"closing the client board revokes the exact authorized session");
			return checks;
		} finally {
			before.forEach((pos, state) -> level.setBlock(pos, state, 2));
		}
	}

	private static ColdStage coldStage;

	/** Real two-phase unloaded destination fixture. -1 asks the private test runner for another tick. */
	public static int runCold(ServerLevel level, BlockPos at) {
		if (coldStage == null) coldStage = new ColdStage(level, at);
		try {
			int result = coldStage.advance();
			if (result > 0) {
				coldStage.cleanup();
				coldStage = null;
			}
			return result;
		} catch (RuntimeException | Error failure) {
			coldStage.cleanup();
			coldStage = null;
			throw failure;
		}
	}

	private static final class ColdStage {
		final ServerLevel level;
		final BlockPos board, source, destination, safe;
		final net.minecraft.world.level.ChunkPos localChunk, remoteChunk;
		final net.minecraft.server.level.TicketType fixture = new net.minecraft.server.level.TicketType(0L,
			net.minecraft.server.level.TicketType.FLAG_LOADING | net.minecraft.server.level.TicketType.FLAG_KEEP_DIMENSION_ACTIVE);
		final Map<BlockPos, BlockState> before = new LinkedHashMap<>();
		final int start;
		final Vec3 stand;
		Actor operator;
		CityTeleport request;
		BellBlockEntity bell;
		int stage, asked;
		boolean remoteHeld = true;

		ColdStage(ServerLevel level, BlockPos at) {
			this.level=level; board=at; source=at.east(8); destination=at.east(4096); safe=destination.west(2);
			stand=Vec3.atBottomCenterOf(at.south(2));
			localChunk=net.minecraft.world.level.ChunkPos.containing(board);
			remoteChunk=net.minecraft.world.level.ChunkPos.containing(destination);
			start=level.getServer().getTickCount();
			level.getChunkSource().addTicketWithRadius(fixture, localChunk, 1);
			level.getChunkSource().addTicketWithRadius(fixture, remoteChunk, 1);
		}

		int advance() {
			int now=level.getServer().getTickCount();
			check(now-start<700,"cold fixture completes within its total tick bound");
			if(stage==0) {
				if(!LoadedColumns.readyRectangle(level,board.getX()-2,board.getZ(),source.getX()+1,board.getZ()+2)
					||!LoadedColumns.readyRectangle(level,destination.getX()-9,destination.getZ()-9,destination.getX()+9,destination.getZ()+9))return -1;
				BlockState facing=ModBlocks.DORFTAFEL.defaultBlockState().setValue(DorftafelBlock.FACING,Direction.SOUTH);
				for(BlockPos part:DorftafelBlock.parts(facing,board)) {
					remember(level,before,part);
					remember(level,before,part.above());
				}
				DorftafelBlock.placeAll(level,board,facing);
				for(int y=0;y<=2;y++)for(int z=1;z<=2;z++)put(level,before,board.south(z).above(y),Blocks.AIR);
				put(level,before,source.below(),Blocks.STONE);
				put(level,before,source,Blocks.BELL);
				put(level,before,destination.below(),Blocks.STONE);
				put(level,before,destination,Blocks.BELL);
				put(level,before,safe.below(),Blocks.STONE);
				put(level,before,safe,Blocks.AIR);
				put(level,before,safe.above(),Blocks.AIR);
				bell=(BellBlockEntity)level.getBlockEntity(source);
				bell.getAttachedOrCreate(VillagerPlus.VILLAGE);
				var remote = (BellBlockEntity)level.getBlockEntity(destination);
				remote.getAttachedOrCreate(VillagerPlus.VILLAGE);
				String dim = level.dimension().identifier().toString();
				bell.setAttached(VillagerPlus.NETWORK,TradeNetwork.create(source,"plains").withLinks(List.of(
					new TradeNetwork.Link(dim,destination,"Saved remote city",10,false,1,0,-1L,true))));
				remote.setAttached(VillagerPlus.NETWORK,TradeNetwork.create(destination,"plains").withLinks(List.of(
					new TradeNetwork.Link(dim,source,"Saved origin",10,false,1,0,-1L,true))));
				level.getServer().saveEverything(true,true,true);
				level.getChunkSource().removeTicketWithRadius(fixture,remoteChunk,1);
				remoteHeld=false;stage=1;return -1;
			}
			if(stage==1) {
				if(LoadedColumns.ready(level,destination))return -1;
				operator=new Actor(level,stand,true,false);
				UUID token=CityTeleportService.grant(level,operator,board,new VillageRef(source,bell.getAttached(VillagerPlus.VILLAGE),bell));
				check(token!=null,"real physical board admits the operator while the registered target is unloaded");
				request=new CityTeleport(board,token,destination,false);
				check(CityTeleportService.trip(operator,request)==LOADING && operator.position().equals(stand),
					"cold target queues native load and does not teleport before checking the actual destination");
				check(CityTeleportService.trip(operator,request)==LOADING,"duplicate click does not start a second request");
				asked=now;stage=2;return -1;
			}
			if(operator.position().equals(stand)) {
				check(now-asked<205,"cold destination receives a real teleport inside the server load timeout");
				return -1;
			}
			check(Vec3.atBottomCenterOf(safe).equals(operator.position()),"the cold target loads and lands at the exact confirmed dry position");
			check(CityTeleportService.trip(operator,request)==REOPEN,"completed cold request cannot replay");
			check(level.getBlockEntity(destination) instanceof BellBlockEntity entity&&entity.getAttached(VillagerPlus.VILLAGE)!=null,
				"destination is the real saved registered bell, not a synthetic target");
			return 6;
		}

		void cleanup() {
			if(operator!=null&&request!=null)CityTeleportService.close(operator,request);
			// This fixture runs only in an explicitly disposable development world. Restore its exact temporary cells.
			before.forEach((p,state)->{if(LoadedColumns.ready(level,p))level.setBlock(p,state,2);});
			if(remoteHeld)level.getChunkSource().removeTicketWithRadius(fixture,remoteChunk,1);
			level.getChunkSource().removeTicketWithRadius(fixture,localChunk,1);
		}
	}

	private static void remember(ServerLevel level, Map<BlockPos, BlockState> before, BlockPos pos) {
		level.getChunkAt(pos);
		before.putIfAbsent(pos, level.getBlockState(pos));
	}

	private static void put(ServerLevel level, Map<BlockPos, BlockState> before, BlockPos pos, net.minecraft.world.level.block.Block block) {
		remember(level, before, pos);
		level.setBlock(pos, block.defaultBlockState(), 2);
	}

	private static int check(boolean condition, String label) {
		if (!condition) throw new IllegalStateException("CITY TELEPORT CHECK FAILED: " + label);
		return 1;
	}

	private static final class Actor extends ServerPlayer {
		private final boolean operator;
		private final boolean creative;
		boolean spectator;

		Actor(ServerLevel level, Vec3 stand, boolean operator, boolean creative) {
			this(level, stand, operator, creative, new GameProfile(UUID.randomUUID(), "CityTeleportQA"));
		}

		private Actor(ServerLevel level, Vec3 stand, boolean operator, boolean creative, GameProfile profile) {
			super(level.getServer(), level, profile, ClientInformation.createDefault());
			this.operator = operator;
			this.creative = creative;
			setPos(stand);
			connection = new ServerGamePacketListenerImpl(level.getServer(), new net.minecraft.network.Connection(PacketFlow.SERVERBOUND),
				this, CommonListenerCookie.createInitial(profile, false));
		}

		@Override
		public boolean isCreative() { return creative; }
		@Override
		public boolean isSpectator() { return spectator; }
		@Override
		public PermissionSet permissions() { return operator ? PermissionSet.ALL_PERMISSIONS : PermissionSet.NO_PERMISSIONS; }
	}
}
