package de.villagerplus.job;

import com.mojang.serialization.JsonOps;
import de.villagerplus.village.VillageData;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** G15: staged wall funding uses exact loaded vanilla recipes and persists independently of construction. */
public final class WallFundingChecks {
	private WallFundingChecks() { }

	public static int run(ServerLevel level) {
		int checks = 0;
		long now = 8000, expires = now + 2400;
		var bricksId = Identifier.fromNamespaceAndPath("minecraft", "stone_bricks");
		var data = new VillageData();
		var missing = data.wallStockRequest(now);
		data.setWallStockRequest(24, bricksId, now, expires);
		var requested = data.wallStockRequest(now);
		check(!Objects.equals(requested, missing) && !data.hasPlan() && data.buildProjects.isEmpty()
				&& data.planOrigin.isEmpty() && data.wanted.isEmpty() && data.marketDemands.isEmpty() && !data.wallBuilt,
			"a wall stock request is live without inventing a build, market demand or ordinary wanted item"); checks++;
		data.refreshWanted();
		check(data.wanted.isEmpty() && Objects.equals(data.wallStockRequest(now + 1), requested),
			"ordinary wanted refresh neither erases nor publishes the wall request"); checks++;
		var ops = RegistryOps.create(JsonOps.INSTANCE, level.registryAccess());
		VillageData decoded = VillageData.CODEC.parse(ops, VillageData.CODEC.encodeStart(ops, data).getOrThrow()).getOrThrow();
		check(Objects.equals(decoded.wallStockRequest(expires - 1), requested) && !decoded.hasPlan()
				&& decoded.buildProjects.isEmpty() && decoded.wanted.isEmpty() && decoded.marketDemands.isEmpty() && !decoded.wallBuilt,
			"wall request round-trips alone and remains live through the last valid tick"); checks++;
		check(Objects.equals(decoded.wallStockRequest(expires), missing),
			"wall request does not remain active at expiry"); checks++;
		decoded.clearWallStockRequest();
		check(Objects.equals(decoded.wallStockRequest(now), missing), "explicit clear removes a reloaded request"); checks++;

		var unrelated = new VillageData();
		unrelated.addMarketDemand(Optional.empty(), "minecraft:carrot", 2);
		var market = List.copyOf(unrelated.marketDemands);
		var wanted = List.copyOf(unrelated.wanted);
		unrelated.setWallStockRequest(24, bricksId, now, expires);
		unrelated.refreshWanted();
		unrelated.clearWallStockRequest();
		check(!unrelated.hasPlan() && unrelated.buildProjects.isEmpty()
				&& unrelated.marketDemands.equals(market) && unrelated.wanted.equals(wanted),
			"setting and clearing wall funding preserves existing non-wall requests"); checks++;

		var stone = new SimpleContainer(6);
		stone.setItem(0, new ItemStack(Items.STONE_BRICKS, 64));
		stone.setItem(1, new ItemStack(Items.STONE_BRICKS, 64));
		stone.setItem(2, new ItemStack(Items.STONE_BRICKS, 60));
		stone.setItem(3, new ItemStack(Items.STONE));
		stone.setItem(4, new ItemStack(Items.STONE, 3));
		stone.setItem(5, new ItemStack(Items.COBBLESTONE, 6));
		var before = snapshot(stone);
		var neededBricks = new ItemStack(Items.STONE_BRICKS, 4);
		check(count(stone, Items.STONE_BRICKS) == 188 && WallFunding.craftBatch(level, stone, neededBricks, false)
				&& unchanged(stone, before),
			"188 real bricks and four ordinary stone pass a non-mutating craft preview"); checks++;
		check(WallFunding.craftBatch(level, stone, neededBricks, true)
				&& count(stone, Items.STONE_BRICKS) == 192 && count(stone, Items.STONE) == 0
				&& count(stone, Items.COBBLESTONE) == 6 && neededBricks.getCount() == 4,
			"one exact vanilla recipe pays four split stone and raises brick stock from 188 to 192"); checks++;
		var funded = snapshot(stone);
		check(!WallFunding.craftBatch(level, stone, neededBricks, true) && unchanged(stone, funded),
			"a second batch cannot mint bricks or substitute cobblestone for missing ordinary stone"); checks++;

		var full = new SimpleContainer(3);
		full.setItem(0, new ItemStack(Items.STONE, 5));
		full.setItem(1, new ItemStack(Items.STONE_BRICKS, 64));
		full.setItem(2, new ItemStack(Items.DIRT, 64));
		var fullBefore = snapshot(full);
		check(!WallFunding.craftBatch(level, full, neededBricks, false)
				&& !WallFunding.craftBatch(level, full, neededBricks, true) && unchanged(full, fullBefore),
			"a blocked brick output cannot debit any stone or overwrite another stack"); checks++;

		var sand = new SimpleContainer(4);
		sand.setItem(0, new ItemStack(Items.SAND, 5));
		sand.setItem(1, new ItemStack(Items.RED_SAND, 8));
		var neededSandstone = new ItemStack(Items.SANDSTONE);
		check(WallFunding.craftBatch(level, sand, neededSandstone, true)
				&& count(sand, Items.SAND) == 1 && count(sand, Items.SANDSTONE) == 1 && count(sand, Items.RED_SAND) == 8,
			"ordinary sandstone costs four exact sand and yields one sandstone"); checks++;
		var sandFunded = snapshot(sand);
		check(!WallFunding.craftBatch(level, sand, neededSandstone, true)
				&& !WallFunding.craftBatch(level, sand, new ItemStack(Items.RED_SANDSTONE), true)
				&& unchanged(sand, sandFunded),
			"red sand cannot fund ordinary sandstone or implicitly enable a non-whitelisted output"); checks++;
		var stamp = new VillageData();
		long gameTick = level.getGameTime();
		var ref = new de.villagerplus.village.VillageRef(net.minecraft.core.BlockPos.ZERO, stamp, null);
		stamp.setWallStockRequest(24, bricksId, gameTick, gameTick + 2400);
		var central = new SimpleContainer(2);
		var remote = new SimpleContainer(3);
		central.setItem(0, new ItemStack(Items.STONE_BRICKS, 4));
		remote.setItem(0, new ItemStack(Items.STONE_BRICKS, 64));
		remote.setItem(1, new ItemStack(Items.STONE_BRICKS, 64));
		remote.setItem(2, new ItemStack(Items.STONE_BRICKS, 56));
		var joined = new net.minecraft.world.CompoundContainer(central, remote);
		check(!WallFunding.readyToRecheck(level, ref, joined), "184 in warehouse plus four at the center is below approval");
		checks++;
		central.setItem(0, new ItemStack(Items.STONE_BRICKS, 8));
		check(WallFunding.readyToRecheck(level, ref, joined) && !WallFunding.readyToRecheck(level, ref, central)
			&& !stamp.hasPlan() && stamp.wanted.isEmpty(), "one exact combined reserve promotes the ordinary build review, not a fake project");
		checks++;

		var probe = new ReadCountingStock(6);
		probe.setItem(0, new ItemStack(Items.STONE_BRICKS, 64));
		probe.setItem(1, new ItemStack(Items.STONE_BRICKS, 64));
		probe.setItem(2, new ItemStack(Items.STONE_BRICKS, 60));
		probe.setItem(3, new ItemStack(Items.STONE, 2));
		probe.setItem(5, new ItemStack(Items.COBBLESTONE));
		int[] claims = {0};
		java.util.function.IntSupplier liveClaim = () -> { claims[0]++; return 1; };
		probe.resetReads();
		var exact = WallFunding.stockSnapshot(Items.STONE_BRICKS, probe);
		check(probe.readEachOnce() && exact.outputGap() == 4 && exact.stone() == 2 && exact.cobble() == 1
			&& exact.missingCobble(() -> true, liveClaim) == 0 && claims[0] == 1,
			"188 output, two loose stone, one live stone claim and one loose cobble need no mining in exactly one slot pass"); checks++;

		probe.setItem(5, ItemStack.EMPTY);
		probe.resetReads();
		check(WallFunding.stockSnapshot(Items.STONE_BRICKS, probe).missingCobble(() -> true, liveClaim) == 1
			&& probe.readEachOnce() && claims[0] == 2,
			"the fresh one-short snapshot reads each slot once and asks for exactly one cobble"); checks++;

		probe.setItem(2, new ItemStack(Items.STONE_BRICKS, 64));
		check(WallFunding.stockSnapshot(Items.STONE_BRICKS, probe).missingCobble(() -> true, liveClaim) == 0
			&& WallFunding.stockSnapshot(Items.STONE_BRICKS, probe).missingStone(() -> true, liveClaim) == 0
			&& claims[0] == 2, "a funded reserve never probes the physical claim"); checks++;

		probe.setItem(0, new ItemStack(Items.COBBLESTONE, 64));
		probe.setItem(1, new ItemStack(Items.COBBLESTONE, 64));
		probe.setItem(2, new ItemStack(Items.COBBLESTONE, 63));
		probe.resetReads();
		check(WallFunding.stockSnapshot(Items.COBBLESTONE, probe).missingCobble(() -> true, liveClaim) == 1
			&& probe.readEachOnce() && claims[0] == 2,
			"direct cobble at 191 checks each public slot once without consulting stone claims"); checks++;

		return checks;
	}

	private static final class ReadCountingStock extends SimpleContainer {
		private final int[] reads;

		ReadCountingStock(int size) {
			super(size);
			reads = new int[size];
		}

		@Override
		public ItemStack getItem(int slot) {
			if (slot >= 0 && slot < reads.length) reads[slot]++;
			return super.getItem(slot);
		}

		void resetReads() {
			java.util.Arrays.fill(reads, 0);
		}

		boolean readEachOnce() {
			return java.util.Arrays.stream(reads).allMatch(count -> count == 1);
		}
	}

	private static List<ItemStack> snapshot(Container box) {
		List<ItemStack> slots = new ArrayList<>();
		for (int i = 0; i < box.getContainerSize(); i++) slots.add(box.getItem(i).copy());
		return slots;
	}

	private static boolean unchanged(Container box, List<ItemStack> snapshot) {
		if (box.getContainerSize() != snapshot.size()) return false;
		for (int i = 0; i < snapshot.size(); i++) {
			ItemStack before = snapshot.get(i), after = box.getItem(i);
			if (before.getCount() != after.getCount() || !ItemStack.isSameItemSameComponents(before, after)) return false;
		}
		return true;
	}

	private static int count(Container box, Item item) {
		return JobUtil.count(box, stack -> stack.is(item));
	}

	private static void check(boolean value, String message) {
		if (!value) throw new IllegalStateException("WALL FUNDING CHECK FAILED: " + message);
	}
}
