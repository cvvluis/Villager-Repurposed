package de.villagerplus.village;

import de.villagerplus.VillagerPlus;
import de.villagerplus.block.DorftafelBlock;
import de.villagerplus.block.ModItems;
import de.villagerplus.world.LoadedColumns;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;

/** A player can link two real same-world villages with a genuine card, without keeping the first village loaded. */
public final class VillageMapLinks {
	private static final int TIMEOUT = 200;
	private static final int MAX_PENDING = 4;
	private static final TicketType SOURCE_CHUNK = new TicketType(TIMEOUT + 20L,
		TicketType.FLAG_LOADING | TicketType.FLAG_KEEP_DIMENSION_ACTIVE);
	private static final Map<ServerPlayer, Pending> PENDING = new HashMap<>();

	record Claim(String dimension, BlockPos source, String bellId, String seal) {
		boolean legacy() { return bellId.isEmpty() && seal.isEmpty(); }
	}
	private record Pending(ServerLevel level, ChunkPos chunk, BlockPos board, BlockEntity boardEntity,
		VillageRef destination, ItemStack card, Claim claim, int started) {}

	private VillageMapLinks() {}

	static void register() {
		ServerTickEvents.END_SERVER_TICK.register(VillageMapLinks::tick);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> cancel(handler.getPlayer()));
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			for (var e : new ArrayList<>(PENDING.entrySet())) if (e.getValue().level().getServer() == server) cancel(e.getKey());
		});
	}

	private static void say(ServerPlayer player, String key) {
		VillageMessages.system(player, Component.translatable(key));
	}

	private static Claim read(ItemStack stack) {
		CustomData data = stack.get(DataComponents.CUSTOM_DATA);
		if (data == null) return null;
		CompoundTag tag = data.copyTag();
		var x = tag.getInt("x");
		var y = tag.getInt("y");
		var z = tag.getInt("z");
		String dimension = tag.getStringOr("dim", "");
		if (dimension.isEmpty() || x.isEmpty() || y.isEmpty() || z.isEmpty()) return null;
		return new Claim(dimension, new BlockPos(x.get(), y.get(), z.get()),
			tag.getStringOr("vp_bell_id", ""), tag.getStringOr("vp_seal", ""));
	}

	static void sign(ServerLevel level, BlockEntity bell, CompoundTag tag) {
		var world = level.getServer().overworld();
		UUID key = world.getAttached(VillagerPlus.MAP_LINK_SECRET);
		if (key == null) {
			key = UUID.randomUUID();
			world.setAttached(VillagerPlus.MAP_LINK_SECRET, key);
		}
		UUID bellId = bell.getAttached(VillagerPlus.MAP_BELL_ID);
		if (bellId == null) {
			bellId = UUID.randomUUID();
			bell.setAttached(VillagerPlus.MAP_BELL_ID, bellId);
			bell.setChanged();
		}
		tag.putString("vp_bell_id", bellId.toString());
		tag.putString("vp_seal", seal(key, Network.dim(level), bell.getBlockPos(), bellId.toString()));
	}

	static String seal(UUID key, String dimension, BlockPos bell, String id) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(key.toString().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			String message = "vp-map-v1|" + dimension + "|" + bell.getX() + "|" + bell.getY() + "|" + bell.getZ() + "|" + id;
			return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
		} catch (java.security.GeneralSecurityException impossible) {
			throw new IllegalStateException("Missing HMAC provider", impossible);
		}
	}

	static boolean verifies(UUID key, Claim claim) {
		if (key == null || claim.bellId().length() != 36 || claim.seal().length() != 64) return false;
		return MessageDigest.isEqual(seal(key, claim.dimension(), claim.source(), claim.bellId()).getBytes(StandardCharsets.US_ASCII),
			claim.seal().getBytes(StandardCharsets.US_ASCII));
	}

	private static BlockEntity activeBoard(ServerLevel level, ServerPlayer player, BlockPos board) {
		if (!player.isAlive() || player.isSpectator() || player.level() != level || !player.isWithinBlockInteractionRange(board, 1.0)) return null;
		var state = LoadedColumns.state(level, board);
		if (state == null || !(state.getBlock() instanceof DorftafelBlock)) return null;
		BlockPos[] parts = DorftafelBlock.parts(state, board);
		for (BlockPos part : parts) if (!LoadedColumns.ready(level, part)) return null;
		if (!DorftafelBlock.complete(level, board, state)) return null;
		return level.getBlockEntity(parts[1].above());
	}

	private static VillageRef realSource(ServerLevel level, Claim claim) {
		if (!(LoadedColumns.state(level, claim.source()) != null
			&& level.getBlockEntity(claim.source()) instanceof BellBlockEntity bell)) return null;
		var data = bell.getAttached(VillagerPlus.VILLAGE);
		if (data == null) return null;
		UUID identity = bell.getAttached(VillagerPlus.MAP_BELL_ID);
		if (!claim.legacy() && (identity == null || !identity.toString().equals(claim.bellId()))) return null;
		return new VillageRef(claim.source(), data, bell);
	}

	static void redeem(ServerLevel level, ServerPlayer player, BlockPos board, ItemStack card) {
		Claim claim = read(card);
		if (claim == null) { say(player, "message.villagerplus.map_empty"); return; }
		if (!claim.dimension().equals(Network.dim(level))) { say(player, "message.villagerplus.map_other_dimension"); return; }
		BlockEntity boardEntity = activeBoard(level, player, board);
		VillageRef target = boardEntity == null ? null : Villages.villageNear(level, board, 96);
		if (target == null) { say(player, "message.villagerplus.map_board_no_village"); return; }
		if (claim.source().equals(target.bell())) { say(player, "message.villagerplus.map_same_bell"); return; }
		if (level.isOutsideBuildHeight(claim.source()) || !level.getWorldBorder().isWithinBounds(claim.source())
			|| !level.getWorldBorder().isWithinBounds(target.bell())) { say(player, "message.villagerplus.map_outside_border"); return; }
		if (PENDING.containsKey(player)) { say(player, "message.villagerplus.map_waiting"); return; }

		UUID authority = level.getServer().overworld().getAttached(VillagerPlus.MAP_LINK_SECRET);
		boolean signed = verifies(authority, claim);
		if (!claim.legacy() && !signed) { say(player, "message.villagerplus.map_invalid_signature"); return; }
		if (LoadedColumns.ready(level, claim.source())) {
			VillageRef source = realSource(level, claim);
			if (source == null) { say(player, "message.villagerplus.map_home_missing"); return; }
			Network.linkByMap(level, player, source, target, card);
			return;
		}
		// Unsigned legacy maps remain usable for loaded villages, but cannot load arbitrary chunks.
		if (!signed) { say(player, "message.villagerplus.map_legacy_cold"); return; }
		if (PENDING.size() >= MAX_PENDING) { say(player, "message.villagerplus.map_wait_busy"); return; }
		ChunkPos chunk = ChunkPos.containing(claim.source());
		if (PENDING.values().stream().anyMatch(p -> p.level() == level && p.chunk().equals(chunk))) {
			say(player, "message.villagerplus.map_wait_busy"); return;
		}
		level.getChunkSource().addTicketWithRadius(SOURCE_CHUNK, chunk, 0);
		PENDING.put(player, new Pending(level, chunk, board.immutable(), boardEntity, target, card, claim,
			level.getServer().getTickCount()));
		say(player, "message.villagerplus.map_waiting");
	}

	static void cancel(ServerPlayer player) {
		Pending pending = PENDING.remove(player);
		if (pending != null) pending.level().getChunkSource().removeTicketWithRadius(SOURCE_CHUNK, pending.chunk(), 0);
	}

	static boolean loading(ServerPlayer player) { return PENDING.containsKey(player); }

	private static void tick(MinecraftServer server) {
		if (PENDING.isEmpty() || server.getTickCount() % 4 != 0) return;
		for (var e : new ArrayList<>(PENDING.entrySet())) {
			ServerPlayer player = e.getKey();
			if (e.getValue().level().getServer() != server) continue;
			advance(player); // Login lifecycle: a disconnect cancels eagerly before the next tick.
		}
	}

	/** One server-thread poll. The disconnect hook cancels before further work. */
	static void advance(ServerPlayer player) {
		Pending p = PENDING.get(player);
		if (p == null) return;
		ServerLevel level = p.level();
		if (player.getMainHandItem() != p.card() || !p.card().is(ModItems.DORFKARTE)
			|| !p.claim().equals(read(p.card())) || activeBoard(level, player, p.board()) != p.boardEntity()) {
			cancel(player); say(player, "message.villagerplus.map_wait_cancelled"); return;
		}
		VillageRef target = Villages.villageNear(level, p.board(), 96);
		if (target == null || target.bellEntity() != p.destination().bellEntity()
			|| !level.getWorldBorder().isWithinBounds(target.bell()) || !level.getWorldBorder().isWithinBounds(p.claim().source())) {
			cancel(player); say(player, "message.villagerplus.map_wait_cancelled"); return;
		}
		if (level.getServer().getTickCount() - p.started() >= TIMEOUT) { cancel(player); say(player, "message.villagerplus.map_load_timeout"); return; }
		if (!LoadedColumns.ready(level, p.claim().source())) return;
		try {
			VillageRef source = realSource(level, p.claim());
			if (source == null) say(player, "message.villagerplus.map_home_missing");
			else Network.linkByMap(level, player, source, target, p.card());
		} finally {
			cancel(player);
		}
	}
}
