package de.villagerplus.net;

import de.villagerplus.VillagerPlus;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** An administrative trip from an actual board session; a bell identifies a city, never the landing position. */
public record CityTeleport(BlockPos board, UUID ticket, BlockPos destination, boolean closing) implements CustomPacketPayload {
	public static final Type<CityTeleport> TYPE = new Type<>(Identifier.fromNamespaceAndPath(VillagerPlus.MOD_ID, "city_teleport"));
	public static final StreamCodec<RegistryFriendlyByteBuf, CityTeleport> CODEC = StreamCodec.composite(
		BlockPos.STREAM_CODEC, CityTeleport::board, UUIDUtil.STREAM_CODEC, CityTeleport::ticket,
		BlockPos.STREAM_CODEC, CityTeleport::destination, ByteBufCodecs.BOOL, CityTeleport::closing, CityTeleport::new);

	@Override
	public Type<? extends CustomPacketPayload> type() { return TYPE; }

	public record State(BlockPos board, UUID ticket, int status) implements CustomPacketPayload {
		public static final int READY = 0, ARRIVED = 1, REOPEN = 2, UNAVAILABLE = 3, NO_LANDING = 4, WAIT = 5, LOADING = 6, LOAD_TIMEOUT = 7;
		public static final Type<State> TYPE = new Type<>(Identifier.fromNamespaceAndPath(VillagerPlus.MOD_ID, "city_teleport_state"));
		public static final StreamCodec<RegistryFriendlyByteBuf, State> CODEC = StreamCodec.composite(
			BlockPos.STREAM_CODEC, State::board, UUIDUtil.STREAM_CODEC, State::ticket,
			ByteBufCodecs.VAR_INT, State::status, State::new);

		@Override
		public Type<? extends CustomPacketPayload> type() { return TYPE; }
	}
}
