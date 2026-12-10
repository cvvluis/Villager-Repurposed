package de.villagerplus.job;

import de.villagerplus.build.Builder;
import de.villagerplus.village.Lager;
import de.villagerplus.village.RecipeIndex;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.ZonePolicy;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Pay for only the initial stock of an already admitted wall, without an active construction cursor. */
public final class WallFunding {
	public static final int START_STOCK = 192;

	private WallFunding() { }

	/** Recheck ordinary construction priority as soon as the real initial reserve is available. */
	public static boolean readyToRecheck(ServerLevel level, VillageRef ref, Container stock) {
		var request = ref.data().wallStockRequest(level.getGameTime()).orElse(null);
		if (request == null || stock == null || level.getGameTime() < ref.data().nextBuild) return false;
		var item = BuiltInRegistries.ITEM.getOptional(request.itemId()).orElse(Items.AIR);
		return item != Items.AIR && JobUtil.count(stock, s -> s.is(item)) >= START_STOCK;
	}

	static boolean unprotectedDepot(ServerLevel level, VillageRef ref, BlockPos depot) {
		if (ZonePolicy.blocksWork(ref, depot)) return false;
		var state = level.getBlockState(depot);
		return !(state.getBlock() instanceof net.minecraft.world.level.block.ChestBlock)
			|| state.getValue(net.minecraft.world.level.block.ChestBlock.TYPE) == net.minecraft.world.level.block.state.properties.ChestType.SINGLE
			|| !ZonePolicy.blocksWork(ref, depot.relative(net.minecraft.world.level.block.ChestBlock.getConnectedDirection(state)));
	}

	private static Item requestedItem(ServerLevel level, VillageRef ref) {
		if (level == null || ref == null) return Items.AIR;
		var request = ref.data().wallStockRequest(level.getGameTime()).orElse(null);
		if (request == null || !Builder.wallFundingEligible(level, ref, request)) return Items.AIR;
		Item item = BuiltInRegistries.ITEM.getOptional(request.itemId()).orElse(Items.AIR);
		return item == Items.STONE_BRICKS || item == Items.COBBLESTONE || item == Items.SANDSTONE ? item : Items.AIR;
	}

	static ItemStack missingItem(ServerLevel level, VillageRef ref) {
		Item item = requestedItem(level, ref);
		if (item == Items.AIR) return ItemStack.EMPTY;
		Container stock = Lager.constructionStock(level, ref);
		if (stock == null) return ItemStack.EMPTY;
		int missing = START_STOCK - JobUtil.count(stock, s -> s.is(item));
		return missing <= 0 ? ItemStack.EMPTY : new ItemStack(item, missing);
	}

	static int missingStone(ServerLevel level, VillageRef ref, Container depot) {
		if (depot == null || requestedItem(level, ref) != Items.STONE_BRICKS) return 0;
		Container combined = Lager.constructionStock(level, ref);
		return combined == null ? 0 : stockSnapshot(Items.STONE_BRICKS, combined).missingStone(
			() -> PlanStoneSupply.supports(level, true, false),
			() -> PlanStoneSupply.physicalClaimedOutput(level, ref.data(), Items.STONE));
	}

	/** A fresh public-stock read, including the live physical claim only if it can change the shortage. */
	static int missingCobble(ServerLevel level, VillageRef ref) {
		Item item = requestedItem(level, ref);
		if (item != Items.COBBLESTONE && item != Items.STONE_BRICKS) return 0;
		Container combined = Lager.constructionStock(level, ref);
		return combined == null ? 0 : stockSnapshot(item, combined).missingCobble(
			() -> PlanStoneSupply.supports(level, true, false),
			() -> PlanStoneSupply.physicalClaimedOutput(level, ref.data(), Items.STONE));
	}

	/** Counts at most the initial reserve, traversing each loaded public slot at most once. */
	static StockSnapshot stockSnapshot(Item item, Container stock) {
		int output = 0, stone = 0, cobble = 0;
		boolean stoneChain = item == Items.STONE_BRICKS;
		for (int slot = 0, size = stock.getContainerSize(); slot < size; slot++) {
			ItemStack stack = stock.getItem(slot);
			int count = Math.min(START_STOCK, stack.getCount());
			if (stack.is(item)) {
				output += count;
				if (output >= START_STOCK) return new StockSnapshot(item, 0, 0, 0);
			} else if (stoneChain && stack.is(Items.STONE)) {
				stone = Math.min(START_STOCK, stone + count);
			} else if (stoneChain && stack.is(Items.COBBLESTONE)) {
				cobble = Math.min(START_STOCK, cobble + count);
			}
		}
		return new StockSnapshot(item, START_STOCK - output, stone, cobble);
	}

	record StockSnapshot(Item item, int outputGap, int stone, int cobble) {
		private int unfundedStone() {
			return item == Items.STONE_BRICKS ? Math.max(0, 4 * ((outputGap + 3) / 4) - stone) : 0;
		}

		int missingStone(BooleanSupplier smeltsStone, IntSupplier physicalClaim) {
			int unfilled = unfundedStone();
			return unfilled == 0 || !smeltsStone.getAsBoolean() ? 0 : Math.max(0, unfilled - physicalClaim.getAsInt());
		}

		int missingCobble(BooleanSupplier smeltsStone, IntSupplier physicalClaim) {
			if (item == Items.COBBLESTONE) return outputGap;
			int unfilled = unfundedStone() - cobble;
			return unfilled <= 0 || !smeltsStone.getAsBoolean() ? 0 : Math.max(0, unfilled - physicalClaim.getAsInt());
		}
	}

	static boolean work(Ctx c, VillageRef ref) {
		ItemStack need = missingItem(c.level(), ref);
		if (!need.is(Items.STONE_BRICKS) && !need.is(Items.SANDSTONE)) return false;
		var seen = new java.util.HashSet<BlockPos>();
		for (BlockPos listed : Lager.materialChests(c.level(), ref)) {
			BlockPos depot = Lager.canonicalStoragePosition(c.level(), listed);
			if (depot == null || !seen.add(depot) || !unprotectedDepot(c.level(), ref, depot)) continue;
			Container local = Lager.publicStorageContainerAt(c.level(), depot);
			if (!craftBatch(c.level(), local, need, false)) continue;
			var approach = RecipeCrafting.approachCraftStock(c, depot);
			if (approach == RecipeCrafting.CraftApproach.BLOCKED) continue;
			if (approach == RecipeCrafting.CraftApproach.MOVING) return true;
			// Only pay at whichever public depot the worker actually reached.
			Container current = Lager.publicStorageContainerAt(c.level(), depot);
			if (!unprotectedDepot(c.level(), ref, depot)
				|| !craftBatch(c.level(), current, missingItem(c.level(), ref), true)) return false;
			c.setActivity("fertigt Baustoffe für den Beginn der Stadtmauer");
			Anim.hold(c, need.getItem());
			c.st().cooldownUntil = c.now() + 100;
			c.mem().jobsDone++;
			return true;
		}
		return false;
	}

	static boolean craftBatch(ServerLevel level, Container depot, ItemStack need, boolean commit) {
		if (depot == null || need.isEmpty()) return false;
		Item inputItem = need.is(Items.STONE_BRICKS) ? Items.STONE : need.is(Items.SANDSTONE) ? Items.SAND : Items.AIR;
		if (inputItem == Items.AIR || JobUtil.count(depot, s -> s.is(inputItem)) < 4) return false;
		int expected = need.is(Items.STONE_BRICKS) ? 4 : 1;
		ItemStack ordinary = new ItemStack(need.getItem(), expected);
		for (var holder : RecipeIndex.producing(need.getItem())) {
			var recipe = holder.value();
			var input = RecipeCrafting.inputFor(recipe, depot, level);
			if (input == null || input.size() != 4) continue;
			boolean exact = true;
			for (int slot = 0; slot < input.size(); slot++) if (!input.getItem(slot).is(inputItem)) exact = false;
			ItemStack output = recipe.assemble(input);
			if (!exact || !ItemStack.isSameItemSameComponents(output, ordinary) || output.getCount() != expected) continue;
			var remainders = recipe.getRemainingItems(input);
			if (commit ? RecipeCrafting.commit(depot, input, output, remainders)
				: RecipeCrafting.canCommit(depot, input, output, remainders)) return true;
		}
		return false;
	}
}
