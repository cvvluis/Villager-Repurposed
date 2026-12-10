package de.villagerplus.net;

import de.villagerplus.VillagerPlus;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Negotiated atomic snapshot: unchanged four-field rows, plus separately capped item_id|usable_count entries. */
public record StockPolicyDataV2(List<String> rows, List<String> usableRows) implements CustomPacketPayload {
	public static final Type<StockPolicyDataV2> TYPE = new Type<>(Identifier.fromNamespaceAndPath(VillagerPlus.MOD_ID, "stock_policy_data_v2"));
	public static final int MAX_ROWS = 256;
	public static final StreamCodec<RegistryFriendlyByteBuf, StockPolicyDataV2> CODEC = StreamCodec.composite(
		ByteBufCodecs.STRING_UTF8.apply(ByteBufCodecs.list(MAX_ROWS)), StockPolicyDataV2::rows,
		ByteBufCodecs.STRING_UTF8.apply(ByteBufCodecs.list(MAX_ROWS)), StockPolicyDataV2::usableRows,
		StockPolicyDataV2::new);

	public StockPolicyDataV2 {
		if (rows.size() > MAX_ROWS || usableRows.size() > MAX_ROWS) throw new IllegalArgumentException("Oversized stock snapshot");
		rows = List.copyOf(rows);
		usableRows = List.copyOf(usableRows);
	}

	public Map<String,String> usableToolCounts() {
		Map<String,String> result = new LinkedHashMap<>();
		for (String row : usableRows) {
			int separator = row.indexOf('|');
			if (separator <= 0) continue;
			try {
				int count = Integer.parseInt(row.substring(separator + 1));
				if (count >= 0) result.putIfAbsent(row.substring(0, separator), Integer.toString(count));
			} catch (NumberFormatException ignored) {
				// Unknown counts are never represented as usable.
			}
		}
		return Map.copyOf(result);
	}

	@Override
	public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
