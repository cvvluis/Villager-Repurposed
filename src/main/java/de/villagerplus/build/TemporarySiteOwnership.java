package de.villagerplus.build;

import com.mojang.serialization.Codec;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Newly paid temporary cells have an identity saved with their actual (possibly distant) chunk. */
final class TemporarySiteOwnership {
	private static final AttachmentType<Map<String, UUID>> TOKENS = AttachmentRegistry.createPersistent(
		Identifier.fromNamespaceAndPath("villagerplus", "temporary_site_ownership"), Codec.unboundedMap(Codec.STRING, UUIDUtil.CODEC));

	private TemporarySiteOwnership() { }

	static void register() {
		PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, entity) -> {
			if (world instanceof ServerLevel level) afterPlayerBreak(level, pos, state);
		});
	}

	static void afterPlayerBreak(ServerLevel level, BlockPos pos, BlockState previous) {
		if (!previous.is(Blocks.SCAFFOLDING) && !previous.is(Blocks.CRAFTING_TABLE)) return;
		UUID current = token(level, pos);
		if (current != null) clear(level, pos, current);
	}

	static UUID token(ServerLevel level, BlockPos pos) {
		var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
		return chunk == null ? null : chunk.getAttachedOrElse(TOKENS, Map.of()).get(key(pos));
	}

	static UUID claim(net.minecraft.world.level.chunk.LevelChunk chunk, BlockPos pos) {
		UUID token = UUID.randomUUID();
		var copy = new LinkedHashMap<>(chunk.getAttachedOrElse(TOKENS, Map.of()));
		copy.put(key(pos), token);
		chunk.setAttached(TOKENS, Map.copyOf(copy));
		chunk.markUnsaved();
		return token;
	}

	static void clear(ServerLevel level, BlockPos pos, UUID expected) {
		var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
		if (chunk == null) return;
		var current = chunk.getAttachedOrElse(TOKENS, Map.of());
		if (!expected.equals(current.get(key(pos)))) return;
		var copy = new LinkedHashMap<>(current);
		copy.remove(key(pos));
		if (copy.isEmpty()) chunk.removeAttached(TOKENS);
		else chunk.setAttached(TOKENS, Map.copyOf(copy));
		chunk.markUnsaved();
	}

	private static String key(BlockPos pos) { return Long.toString(pos.asLong()); }
}
