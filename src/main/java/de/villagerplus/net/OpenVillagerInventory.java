package de.villagerplus.net;

import de.villagerplus.VillagerPlus;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Client asks to switch its current trade menu, not to open a client-supplied villager identity. */
public record OpenVillagerInventory(int tradeMenuId) implements CustomPacketPayload {
	public static final Type<OpenVillagerInventory> TYPE =
		new Type<>(Identifier.fromNamespaceAndPath(VillagerPlus.MOD_ID, "open_villager_inventory"));
	public static final StreamCodec<RegistryFriendlyByteBuf, OpenVillagerInventory> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, OpenVillagerInventory::tradeMenuId, OpenVillagerInventory::new);

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
