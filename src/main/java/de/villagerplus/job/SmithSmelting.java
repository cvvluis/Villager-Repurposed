package de.villagerplus.job;

import de.villagerplus.VillagerPlus;
import de.villagerplus.build.Blueprints;
import de.villagerplus.build.PlanSupplyOrder;
import de.villagerplus.village.Balance;
import de.villagerplus.village.Lager;
import de.villagerplus.village.Specials;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.RecipeIndex;
import de.villagerplus.village.StockPolicy;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Real, recipe-registry-driven cooking and smelting in marked village furnaces. */
final class SmithSmelting {
	private static final long SCAN_INTERVAL = 1200L;
	private enum Worker { SMITH, COOK, BUTCHER }

	private SmithSmelting() { }

	static boolean work(Ctx c) {
		return work(c, Worker.SMITH);
	}

	static boolean cook(Ctx c) {
		return work(c, Worker.COOK);
	}

	/**
	 * Butcher: smokes raw meat and fish from the public food store (granary) in the marked kitchen smoker, with fuel from public
	 * stock only, and returns the cooked result to the food store. Shares the furnace claim protocol with the cook.
	 */
	static boolean cookMeat(Ctx c) {
		return work(c, Worker.BUTCHER);
	}

	private static boolean smokes(Worker worker) {
		return worker != Worker.SMITH;
	}

	/** Uses only a marked village-owned furnace next to the communal depot for paid plan-material batches. */
	static boolean workPlanMaterials(Ctx c, VillageRef ref, Container stock) {
		if (ref == null || stock == null) return false;
		BlockPos depot = ref.chestPos(c.level());
		if (depot == null || !de.villagerplus.world.LoadedColumns.ready(c.level(), depot)) return false;
		BlockPos pos = findPlanFurnace(c.level(), depot);
		if (pos == null) return false;
		AbstractFurnaceBlockEntity furnace = furnaceAt(c.level(), pos, Worker.SMITH);
		if (furnace == null) return false;
		ItemStack claim = furnace.getAttached(VillagerPlus.SMITH_FURNACE);
		if (claim == null) return false;
		if (!claim.isEmpty()) {
			ItemStack output = furnace.getItem(2);
			// A paid cobblestone batch already burning with no output has no job to dispatch.
			// Keep its saved claim; a cold batch still gets refueled and ready output still gets collected.
			if (ref.data().hasPlan() && claim.is(Items.STONE) && output.isEmpty()
				&& furnace.getItem(0).is(Items.COBBLESTONE)
				&& c.level().getBlockState(pos).getValue(net.minecraft.world.level.block.FurnaceBlock.LIT)) return false;
			if (claim.is(Items.GLASS)) {
				var state = c.level().getBlockState(pos);
				if (output.isEmpty() && !furnace.getItem(0).isEmpty()
					&& (state.getValue(net.minecraft.world.level.block.FurnaceBlock.LIT)
						|| furnace.getItem(1).is(ItemTags.COALS))) return false;
				var approach = RecipeCrafting.approachPaidPlanGlass(c, pos);
				if (approach != RecipeCrafting.CraftApproach.READY) return approach == RecipeCrafting.CraftApproach.MOVING;
			} else if (!JobUtil.approach(c, pos, 3.0)) return true;
			if (output.isEmpty()) {
				if (furnace.getItem(0).isEmpty()) {
					furnace.setAttached(VillagerPlus.SMITH_FURNACE, ItemStack.EMPTY);
					furnace.setChanged();
					return false;
				}
				ItemStack input = furnace.getItem(0);
				AbstractCookingRecipe recipe = matchingRecipe(c.level(), input, recipeType(c.level().getBlockState(pos)));
				if (recipe == null || !ItemStack.isSameItemSameComponents(
					recipe.assemble(new SingleRecipeInput(input)), claim)) return false;
				if (furnace.getItem(1).isEmpty()) {
					ItemStack fuel = withdrawFuel(Balance.storage(c.level(), ref));
					if (fuel.isEmpty()) return false;
					furnace.setItem(1, fuel);
				}
				if (!furnace.getItem(1).is(ItemTags.COALS)) return false;
				furnace.setChanged();
				c.level().sendBlockUpdated(pos, c.level().getBlockState(pos), c.level().getBlockState(pos), 3);
				c.setActivity("schmilzt Planmaterial nach geladenem Rezept");
				Anim.hold(c, input.getItem());
				JobUtil.swing(c.v());
				c.mem().jobsDone++;
				c.st().cooldownUntil = c.now() + 100;
				return true;
			}
			int moved = deliverClaimedOutput(c.level(), ref, furnace);
			if (moved <= 0) return false;
			c.level().sendBlockUpdated(pos, c.level().getBlockState(pos), c.level().getBlockState(pos), 3);
			c.setActivity("lagert geschmolzenes Baumaterial ein");
			Anim.hold(c, claim.getItem());
			JobUtil.swing(c.v());
			c.mem().jobsDone++;
			c.st().cooldownUntil = c.now() + 80;
			return true;
		}
		boolean wall = !ref.data().hasPlan();
		Container inputs = wall ? ref.chest(c.level()) : stock;
		if (inputs == null || wall && WallFunding.missingStone(c.level(), ref, inputs) <= 0) return false;
		if (furnace.getAttached(VillagerPlus.COMMUNAL_FURNACE) != 0
			|| !furnace.getItem(0).isEmpty() || !furnace.getItem(2).isEmpty()) return false;
		PlanInput wanted = wall ? wallStoneInput(c.level(), inputs) : planInput(c.level(), ref, stock);
		if (wanted == null || !hasVillageStorageCapacity(c.level(), ref, wanted.output())
			|| !hasPlanMaterialFuel(c.level(), ref, furnace, wanted.output().is(Items.GLASS))) return false;
		if (wall) {
			if (de.villagerplus.village.ZonePolicy.blocksWork(ref, pos)
				|| !WallFunding.unprotectedDepot(c.level(), ref, depot)) return false;
			var approach = RecipeCrafting.approachCraftStock(c, pos);
			if (approach != RecipeCrafting.CraftApproach.READY) return approach == RecipeCrafting.CraftApproach.MOVING;
		} else if (wanted.output().is(Items.GLASS)) {
			var approach = RecipeCrafting.approachPaidPlanGlass(c, pos);
			if (approach != RecipeCrafting.CraftApproach.READY) return approach == RecipeCrafting.CraftApproach.MOVING;
			// Re-check the physical source and the protected furnace before committing a new batch.
			if (furnaceAt(c.level(), pos, Worker.SMITH) != furnace
				|| furnace.getAttached(VillagerPlus.OWNER) != null || !hasPlanMaterialFuel(c.level(), ref, furnace, true)) return false;
			inputs = ref.chest(c.level());
			if (inputs == null || (wanted = planGlassInput(c.level(), ref, inputs)) == null) return false;
		} else if (!JobUtil.approach(c, pos, 3.0)) return true;
		int units = 1;
		if (wall) {
			// A plan, fulfilled wall shortage, changed public stock or a replaced furnace cancels before debit.
			if (ref.data().hasPlan() || furnaceAt(c.level(), pos, Worker.SMITH) != furnace
				|| furnace.getAttached(VillagerPlus.OWNER) != null || !hasPlanMaterialFuel(c.level(), ref, furnace)) return false;
			inputs = ref.chest(c.level());
			if (inputs == null) return false;
			int missing = WallFunding.missingStone(c.level(), ref, inputs);
			if (missing <= 0 || (wanted = wallStoneInput(c.level(), inputs)) == null) return false;
			units = Math.min(4, Math.min(missing, inputs.getItem(wanted.slot()).getCount()));
		} else if (wanted.output().is(Items.GLASS)) {
			units = planGlassUnits(c.level(), ref, inputs, wanted);
		} else if (wanted.input().is(Items.COBBLESTONE) && wanted.output().is(Items.STONE) && craftingRemainder(wanted.input()).isEmpty()) {
			units = Math.min(stock.getItem(wanted.slot()).getCount(), PlanStoneSupply.planStoneBatchLimit(c.level(), ref.data(), stock));
		}
		while (units > 1 && !hasVillageStorageCapacity(c.level(), ref, wanted.output().copyWithCount(units))) units--;
		if (units == 0 || (wall || wanted.output().is(Items.GLASS)) && !hasVillageStorageCapacity(c.level(), ref, wanted.output())
			|| !loadBatch(c.level(), furnace, inputs, wanted.slot(), wanted.recipe(), Worker.SMITH, units)) return false;
		c.level().sendBlockUpdated(pos, c.level().getBlockState(pos), c.level().getBlockState(pos), 3);
		c.setActivity(wall ? "beschickt den Dorfofen für die Stadtmauer" : "beschickt den Dorfofen für den aktiven Bauplan");
		Anim.hold(c, wanted.input().getItem());
		JobUtil.swing(c.v());
		c.mem().jobsDone++;
		c.st().cooldownUntil = c.now() + 80;
		return true;
	}

	private static boolean hasPlanMaterialFuel(ServerLevel level, VillageRef ref, AbstractFurnaceBlockEntity furnace) {
		return hasPlanMaterialFuel(level, ref, furnace, false);
	}

	private static boolean hasPlanMaterialFuel(ServerLevel level, VillageRef ref, AbstractFurnaceBlockEntity furnace, boolean allowExistingHeat) {
		if (!furnace.getItem(1).isEmpty()) return furnace.getItem(1).is(ItemTags.COALS);
		if (allowExistingHeat && level.getBlockState(furnace.getBlockPos()).getValue(net.minecraft.world.level.block.FurnaceBlock.LIT)) return true;
		return count(Balance.storage(level, ref), stack -> stack.is(ItemTags.COALS)) > 0;
	}

	private static PlanInput wallStoneInput(ServerLevel level, Container stock) {
		PlanInput input = selectPlanInput(level, stock, Items.COBBLESTONE, Items.STONE);
		return input != null && craftingRemainder(input.input()).isEmpty() ? input : null;
	}

	private static PlanInput planInput(ServerLevel level, VillageRef ref, Container stock) {
		for (Item input : new Item[] {Items.COBBLESTONE, Items.STONE_BRICKS}) {
			Item expected = input == Items.COBBLESTONE ? Items.STONE : Items.CRACKED_STONE_BRICKS;
			if (PlanStoneSupply.planNeedsSmelting(level, ref.data(), stock, input, expected)) {
				PlanInput selected = selectPlanInput(level, stock, input, expected);
				if (selected != null) return selected;
			}
		}
		PlanInput anvil = planAnvilInput(level, ref, stock);
		return anvil != null ? anvil : planGlassInput(level, ref, stock);
	}

	/** Satisfy actual plain house-window orders first; only then fund a pane batch. */
	private static PlanInput planGlassInput(ServerLevel level, VillageRef ref, Container stock) {
		if (stock == null) return null;
		int direct = directHouseGlassDemand(level, ref);
		if (direct == 0) return paneGlassInput(level, ref, stock);
		int missing = direct - StockPolicy.communalCount(level, ref, Items.GLASS);
		if (missing <= 0) return null;
		for (Item sand : List.of(Items.SAND, Items.RED_SAND)) {
			PlanInput input = selectPlanInput(level, stock, sand, Items.GLASS);
			if (input != null && directHouseGlassUnits(ref, stock, input, missing) > 0) return input;
		}
		return null;
	}

	private static int planGlassUnits(ServerLevel level, VillageRef ref, Container stock, PlanInput input) {
		int direct = directHouseGlassDemand(level, ref);
		return direct > 0
			? directHouseGlassUnits(ref, stock, input, direct - StockPolicy.communalCount(level, ref, Items.GLASS))
			: paneGlassUnits(level, ref, stock, input, paidPaneDemand(level, ref));
	}

	private static int directHouseGlassUnits(VillageRef ref, Container stock, PlanInput input, int missing) {
		if (missing <= 0 || !plain(input.input()) || !plain(input.output()) || !craftingRemainder(input.input()).isEmpty()) return 0;
		Item sand = input.input().getItem();
		int available = JobUtil.count(stock, stack -> stack.is(sand) && plain(stack));
		int spare = Math.max(0, available - directPlanReservation(ref.data(), sand));
		return Math.min(4, Math.min(missing, Math.min(spare, stock.getItem(input.slot()).getCount())));
	}

	static int directHouseGlassDemand(ServerLevel level, VillageRef ref) {
		long total = 0;
		for (var project : ref.data().buildProjects) {
			if (!project.active() || project.repair() || !Blueprints.HOUSE.equals(project.type())
				|| !de.villagerplus.world.LoadedColumns.ready(level, project.origin())) continue;
			total += PlanSupplyOrder.shortages(project.wanted()).getOrDefault(Items.GLASS, 0);
		}
		return (int) Math.min(Integer.MAX_VALUE, total);
	}

	/** Prepare at most one funded pane recipe's glass inputs; never divert a direct material order. */
	private static PlanInput paneGlassInput(ServerLevel level, VillageRef ref, Container stock) {
		if (stock == null) return null;
		int requestedPanes = paidPaneDemand(level, ref);
		if (requestedPanes == 0) return null;
		for (Item sand : List.of(Items.SAND, Items.RED_SAND)) {
			PlanInput input = selectPlanInput(level, stock, sand, Items.GLASS);
			if (input != null && paneGlassUnits(level, ref, stock, input, requestedPanes) > 0) return input;
		}
		return null;
	}

	private static int paidPaneDemand(ServerLevel level, VillageRef ref) {
		int requestedPanes = 0;
		var village = ref.data();
		for (var project : village.buildProjects) {
			if (!project.active() || project.repair()
				|| !(Blueprints.SCHOOL.equals(project.type()) || Blueprints.KITCHEN.equals(project.type()))) continue;
			if (!de.villagerplus.world.LoadedColumns.ready(level, project.origin())) continue;
			requestedPanes = Math.max(requestedPanes, PlanSupplyOrder.shortages(project.wanted()).getOrDefault(Items.GLASS_PANE, 0));
		}
		if (village.buildProjects.isEmpty() && Blueprints.SCHOOL.equals(village.planType)
			&& village.planOrigin.filter(origin -> de.villagerplus.world.LoadedColumns.ready(level, origin)).isPresent()) {
			requestedPanes = PlanSupplyOrder.shortages(village).getOrDefault(Items.GLASS_PANE, 0);
		}
		return requestedPanes;
	}

	private static int paneGlassUnits(ServerLevel level, VillageRef ref, Container stock, PlanInput input, int requestedPanes) {
		if (requestedPanes <= StockPolicy.communalCount(level, ref, Items.GLASS_PANE)) return 0;
		var village = ref.data();
		if (!plain(input.input()) || !plain(input.output()) || !craftingRemainder(input.input()).isEmpty()) return 0;
		if (directPlanReservation(village, Items.GLASS) > 0) return 0;
		int missing = 6 - JobUtil.count(stock, stack -> stack.is(Items.GLASS) && plain(stack));
		if (missing <= 0 || !loadedPaneRecipe(level)
			|| StockPolicy.deliveryRoom(level, ref, Items.GLASS) < missing
			|| StockPolicy.deliveryRoom(level, ref, Items.GLASS_PANE) < 16) return 0;
		int available = 0;
		int selected = 0;
		for (Item sand : List.of(Items.SAND, Items.RED_SAND)) {
			PlanInput candidate = input.input().is(sand) ? input : selectPlanInput(level, stock, sand, Items.GLASS);
			if (candidate == null || !plain(candidate.input()) || !plain(candidate.output()) || !craftingRemainder(candidate.input()).isEmpty()) continue;
			int spare = Math.max(0, JobUtil.count(stock, stack -> stack.is(sand) && plain(stack)) - directPlanReservation(village, sand));
			available += Math.min(missing, spare);
			if (sand == input.input().getItem()) selected = Math.min(spare, stock.getItem(input.slot()).getCount());
		}
		return available < missing ? 0 : Math.min(4, Math.min(missing, selected));
	}

	private static boolean loadedPaneRecipe(ServerLevel level) {
		var glass = new ItemStack(Items.GLASS);
		var grid = CraftingInput.of(3, 2, java.util.Collections.nCopies(6, glass));
		for (var holder : RecipeIndex.result(Items.GLASS_PANE)) {
			if (!(holder.value() instanceof ShapedRecipe recipe) || !recipe.matches(grid, level)) continue;
			var result = recipe.assemble(grid);
			if (result.is(Items.GLASS_PANE) && result.getCount() == 16 && plain(result)
				&& recipe.getRemainingItems(grid).stream().allMatch(ItemStack::isEmpty)) return true;
		}
		return false;
	}

	private static boolean plain(ItemStack stack) {
		return ItemStack.isSameItemSameComponents(stack, new ItemStack(stack.getItem()));
	}

	private static int directPlanReservation(de.villagerplus.village.VillageData data, Item item) {
		long sum = 0;
		for (var project : data.buildProjects) {
			if (project.active()) sum += PlanSupplyOrder.shortages(project.wanted()).getOrDefault(item, 0);
		}
		return (int) Math.min(Integer.MAX_VALUE, Math.max(sum, PlanSupplyOrder.shortages(data).getOrDefault(item, 0)));
	}

	static boolean hasPlanAnvilInput(ServerLevel level, VillageRef ref, Container stock) {
		return planAnvilInput(level, ref, stock) != null;
	}

	private static PlanInput planAnvilInput(ServerLevel level, VillageRef ref, Container stock) {
		// The shared anvil workstation's ordinary background demand is not enough to divert ore.
		if (stock == null || !ref.data().hasPlan() || PlanStoneSupply.wanted(ref.data(), Items.ANVIL) == 0
			|| Workstation.anvilIronShortage(level, ref, ref.data(), stock) <= 0) return null;
		for (Item ore : new Item[] {Items.RAW_IRON, Items.IRON_ORE, Items.DEEPSLATE_IRON_ORE}) {
			PlanInput selected = selectPlanInput(level, stock, ore, Items.IRON_INGOT);
			if (selected != null) return selected;
		}
		return null;
	}

	private static PlanInput selectPlanInput(ServerLevel level, Container stock, Item input, Item expected) {
		for (int slot = 0; slot < stock.getContainerSize(); slot++) {
			ItemStack available = stock.getItem(slot);
			if (!available.is(input) || expected == Items.GLASS && !plain(available)) continue;
			ItemStack one = available.copyWithCount(1);
			SingleRecipeInput sample = new SingleRecipeInput(one);
			AbstractCookingRecipe recipe = matchingRecipe(level, one, RecipeType.SMELTING);
			if (recipe == null || !recipe.matches(sample, level)) continue;
			ItemStack output = recipe.assemble(sample);
			if (output.is(expected) && output.getCount() == 1) return new PlanInput(slot, one, recipe, output);
		}
		return null;
	}

	private static boolean hasVillageStorageCapacity(ServerLevel level, VillageRef ref, ItemStack output) {
		if (output == null || output.isEmpty()) return false;
		if (StockPolicy.deliveryRoom(level, ref, output.getItem()) < output.getCount()) return false;
		List<Container> stores = new java.util.ArrayList<>();
		String depot = Specials.depotType(output);
		if (depot != null) {
			stores.addAll(Specials.containers(level, ref, depot));
		} else {
			Container home = ref.chest(level);
			if (home != null) stores.add(home);
			stores.addAll(Lager.warehouseSources(level, ref));
		}
		ItemStack left = output.copy();
		for (Container store : stores) {
			SimpleContainer preview = new SimpleContainer(store.getContainerSize());
			for (int i = 0; i < store.getContainerSize(); i++) preview.setItem(i, store.getItem(i).copy());
			left = net.minecraft.world.level.block.entity.HopperBlockEntity.addItem(null, preview, left, null);
			if (left.isEmpty()) return true;
		}
		return false;
	}

	private static BlockPos findPlanFurnace(ServerLevel level, BlockPos depot) {
		BlockPos best = null;
		double bestDistance = Double.MAX_VALUE;
		boolean claimed = false;
		for (BlockPos pos : BlockPos.betweenClosed(depot.offset(-8, -2, -8), depot.offset(8, 4, 8))) {
			if (!de.villagerplus.world.LoadedColumns.ready(level, pos) || !level.getBlockState(pos).is(Blocks.FURNACE)
				|| !(level.getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity furnace)
				|| furnace.getAttached(VillagerPlus.COMMUNAL_FURNACE) == null
				|| furnace.getAttached(VillagerPlus.COMMUNAL_FURNACE) != 0
				|| furnace.getAttached(VillagerPlus.OWNER) != null) continue;
			ItemStack claim = furnace.getAttached(VillagerPlus.SMITH_FURNACE);
			boolean emptyForNewBatch = furnace.getItem(0).isEmpty() && furnace.getItem(2).isEmpty()
				&& (claim == null || claim.isEmpty());
			boolean hasClaimedBatch = claim != null && (claim.is(Items.STONE) || claim.is(Items.CRACKED_STONE_BRICKS)
				|| claim.is(Items.IRON_INGOT) || claim.is(Items.GLASS));
			if (!emptyForNewBatch && !hasClaimedBatch || claimed && !hasClaimedBatch) continue;
			double distance = pos.distSqr(depot);
			if (hasClaimedBatch && !claimed || distance < bestDistance) {
				best = pos.immutable();
				bestDistance = distance;
				claimed = hasClaimedBatch;
			}
		}
		if (best != null && level.getBlockEntity(best) instanceof AbstractFurnaceBlockEntity furnace
			&& furnace.getAttached(VillagerPlus.SMITH_FURNACE) == null) {
			furnace.setAttached(VillagerPlus.SMITH_FURNACE, ItemStack.EMPTY);
			furnace.setChanged();
		}
		return best;
	}

	private static boolean work(Ctx c, Worker worker) {
		if (c.village() == null || !Specials.has(c.village(), Blueprints.KITCHEN)) return false;
		BlockPos kitchen = Specials.get(c.village(), Blueprints.KITCHEN);
		if (kitchen == null || !de.villagerplus.world.LoadedColumns.ready(c.level(), kitchen)) return false;
		BlockPos pos = c.st().target;
		AbstractFurnaceBlockEntity furnace = pos == null ? null : furnaceAt(c.level(), pos, worker);
		if (furnace == null || !insideKitchen(pos, kitchen)) {
			if (c.now() < c.st().buildCheckAt) return false;
			c.st().buildCheckAt = c.now() + SCAN_INTERVAL;
			pos = findFurnace(c.level(), kitchen, worker);
			furnace = pos == null ? null : furnaceAt(c.level(), pos, worker);
			if (furnace == null) return false;
			c.st().target = pos;
		}

		ItemStack claim = furnace.getAttached(VillagerPlus.SMITH_FURNACE);
		if (claim == null) return false;
		if (claim.isEmpty()) {
			if (furnace.getAttached(VillagerPlus.COMMUNAL_FURNACE) != 0
				|| !furnace.getItem(0).isEmpty() || !furnace.getItem(2).isEmpty()) return false;
			Batch batch = findBatch(c.level(), c.village(), furnace, worker);
			// The butcher never parks raw meat in a smoker that cannot burn: no public fuel, no batch.
			if (batch != null && worker == Worker.BUTCHER && !hasFuel(c.level(), c.village(), furnace)) return false;
			if (batch == null || !JobUtil.approach(c, pos, 3.0)) return batch != null;
			if (!loadBatch(c.level(), furnace, batch.source(), batch.slot(), batch.recipe(), worker)) return false;
			ItemStack input = furnace.getItem(0);
			c.level().sendBlockUpdated(pos, c.level().getBlockState(pos), c.level().getBlockState(pos), 3);
			c.setActivity(worker == Worker.BUTCHER ? "beschickt den Räucherofen mit Rohfleisch"
				: worker == Worker.COOK ? "beschickt den Räucherofen nach Rezept" : "beschickt den Dorfofen nach Rezept");
			Anim.hold(c, input.getItem());
			JobUtil.swing(c.v());
			c.mem().jobsDone++;
			c.st().cooldownUntil = c.now() + 80;
			return true;
		}

		if (!JobUtil.approach(c, pos, 3.0)) return true;
		ItemStack output = furnace.getItem(2);
		if (!output.isEmpty()) {
			int moved = deliverClaimedOutput(c.level(), c.village(), furnace);
			if (moved <= 0) return false;
			c.level().sendBlockUpdated(pos, c.level().getBlockState(pos), c.level().getBlockState(pos), 3);
			c.setActivity(smokes(worker) ? "lagert geräucherte Mahlzeit ein" : "lagert Schmiedeerzeugnis ein");
			Anim.hold(c, claim.getItem());
			JobUtil.swing(c.v());
			c.mem().jobsDone++;
			c.st().cooldownUntil = c.now() + 80;
			return true;
		}

		ItemStack input = furnace.getItem(0);
		if (input.isEmpty()) {
			// An interrupted/removed batch cannot keep the public furnace locked forever.
			furnace.setAttached(VillagerPlus.SMITH_FURNACE, ItemStack.EMPTY);
			furnace.setChanged();
			return false;
		}
		AbstractCookingRecipe recipe = matchingRecipe(c.level(), input, recipeType(c.level().getBlockState(pos)));
		if (recipe == null || !ItemStack.isSameItemSameComponents(recipe.assemble(new SingleRecipeInput(input)), claim)) return false;
		if (furnace.getItem(1).isEmpty()) {
			Container storage = Lager.combined(c.level(), c.village());
			ItemStack fuel = storage == null ? ItemStack.EMPTY : withdrawFuel(storage);
			if (fuel.isEmpty()) return false;
			furnace.setItem(1, fuel);
		}
		if (!furnace.getItem(1).is(ItemTags.COALS)) return false;
		furnace.setChanged();
		c.level().sendBlockUpdated(pos, c.level().getBlockState(pos), c.level().getBlockState(pos), 3);
		c.setActivity(smokes(worker) ? "räuchert eine Mahlzeit nach Rezept" : "schmilzt nach geladenem Rezept");
		Anim.hold(c, input.getItem());
		JobUtil.swing(c.v());
		c.mem().jobsDone++;
		c.st().cooldownUntil = c.now() + 100;
		return true;
	}

	private static Batch findBatch(ServerLevel level, de.villagerplus.village.VillageRef ref, AbstractFurnaceBlockEntity furnace, Worker worker) {
		List<Container> stores = smokes(worker)
			? Specials.containers(level, ref, Blueprints.GRANARY) : Balance.storage(level, ref);
		if (stores.isEmpty()) return null;
		RecipeType<? extends AbstractCookingRecipe> type = recipeType(level.getBlockState(furnace.getBlockPos()));
		if (type == null) return null;
		for (RecipeHolder<?> holder : RecipeIndex.all()) {
			if (!(holder.value() instanceof AbstractCookingRecipe recipe) || recipe.getType() != type) continue;
			for (Container store : stores) for (int slot = 0; slot < store.getContainerSize(); slot++) {
				ItemStack stack = store.getItem(slot);
				if (stack.isEmpty() || !recipe.input().test(stack)) continue;
				if (worker == Worker.BUTCHER && !rawMeat(stack)) continue;
				ItemStack one = stack.copyWithCount(1);
				if (!recipe.matches(new SingleRecipeInput(one), level)
					|| matchingRecipe(level, one, type) != recipe) continue;
				ItemStack output = recipe.assemble(new SingleRecipeInput(one));
				if (validOutput(output, worker) && hasVillageStorageCapacity(level, ref, output)) return new Batch(store, slot, recipe);
			}
		}
		return null;
	}

	/** Raw meat and fish (vanilla and convention tags); the loaded smoking recipe still decides what actually cooks. */
	private static boolean rawMeat(ItemStack stack) {
		return stack.is(ItemTags.MEAT) || stack.is(ItemTags.FISHES)
			|| stack.is(net.fabricmc.fabric.api.tag.convention.v2.ConventionalItemTags.RAW_MEAT_FOODS)
			|| stack.is(net.fabricmc.fabric.api.tag.convention.v2.ConventionalItemTags.RAW_FISH_FOODS);
	}

	/** Fuel for the next batch: either already in the furnace fuel slot or available as coal in public village stock. */
	private static boolean hasFuel(ServerLevel level, VillageRef ref, AbstractFurnaceBlockEntity furnace) {
		if (furnace.getItem(1).is(ItemTags.COALS)) return true;
		Container storage = Lager.combined(level, ref);
		return storage != null && JobUtil.count(storage, s -> s.is(ItemTags.COALS)) > 0;
	}

	static AbstractCookingRecipe matchingRecipe(ServerLevel level, ItemStack input, RecipeType<? extends AbstractCookingRecipe> type) {
		SingleRecipeInput single = new SingleRecipeInput(input);
		for (RecipeHolder<?> holder : RecipeIndex.all()) {
			if (holder.value() instanceof AbstractCookingRecipe recipe && recipe.getType() == type && recipe.matches(single, level)) return recipe;
		}
		return null;
	}

	private static boolean loadBatch(ServerLevel level, AbstractFurnaceBlockEntity furnace, Container source, int slot,
		AbstractCookingRecipe recipe, Worker worker) {
		return loadBatch(level, furnace, source, slot, recipe, worker, 1);
	}

	private static boolean loadBatch(ServerLevel level, AbstractFurnaceBlockEntity furnace, Container source, int slot,
		AbstractCookingRecipe recipe, Worker worker, int units) {
		if (slot < 0 || slot >= source.getContainerSize()) return false;
		ItemStack available = source.getItem(slot);
		if (available.isEmpty() || available.getCount() < units) return false;
		ItemStack input = available.copyWithCount(1);
		RecipeType<? extends AbstractCookingRecipe> type = recipeType(level.getBlockState(furnace.getBlockPos()));
		if (type == null || recipe.getType() != type || matchingRecipe(level, input, type) != recipe) return false;
		return commitBatch(source, slot, input, craftingRemainder(input), furnace, recipe, worker, units);
	}

	static boolean loadBatchForCheck(ServerLevel level, AbstractFurnaceBlockEntity furnace, Container source, int slot,
		AbstractCookingRecipe recipe, boolean cook) {
		return loadBatch(level, furnace, source, slot, recipe, cook ? Worker.COOK : Worker.SMITH);
	}

	static boolean loadBatchWithRemainderForCheck(ServerLevel level, AbstractFurnaceBlockEntity furnace,
		Container source, int slot, AbstractCookingRecipe recipe, ItemStack remainder) {
		if (slot < 0 || slot >= source.getContainerSize()) return false;
		ItemStack available = source.getItem(slot);
		if (available.isEmpty()) return false;
		ItemStack input = available.copyWithCount(1);
		RecipeType<? extends AbstractCookingRecipe> type = recipeType(level.getBlockState(furnace.getBlockPos()));
		if (type == null || recipe.getType() != type || matchingRecipe(level, input, type) != recipe) return false;
		return commitBatch(source, slot, input, remainder, furnace, recipe, Worker.SMITH);
	}

	private static boolean commitBatch(Container source, int slot, ItemStack input, ItemStack remainder,
		AbstractFurnaceBlockEntity furnace, AbstractCookingRecipe recipe, Worker worker) {
		return commitBatch(source, slot, input, remainder, furnace, recipe, worker, 1);
	}

	private static boolean commitBatch(Container source, int slot, ItemStack input, ItemStack remainder,
		AbstractFurnaceBlockEntity furnace, AbstractCookingRecipe recipe, Worker worker, int units) {
		if (remainder == null) remainder = ItemStack.EMPTY;
		if (units > 1 && !remainder.isEmpty()) return false;
		ItemStack[] snapshot = new ItemStack[source.getContainerSize()];
		for (int i = 0; i < snapshot.length; i++) snapshot[i] = source.getItem(i).copy();
		if (!claimBatch(furnace, input, recipe, worker, units)) return false;

		ItemStack removed = source.removeItem(slot, units);
		if (removed.getCount() != units || !ItemStack.isSameItemSameComponents(removed, input)) {
			rollbackBatch(source, snapshot, furnace);
			return false;
		}
		if (!remainder.isEmpty()) {
			ItemStack left = net.minecraft.world.level.block.entity.HopperBlockEntity.addItem(null, source, remainder.copy(), null);
			if (!left.isEmpty()) {
				rollbackBatch(source, snapshot, furnace);
				return false;
			}
		}
		source.setChanged();
		furnace.setChanged();
		return true;
	}

	private static void rollbackBatch(Container source, ItemStack[] snapshot, AbstractFurnaceBlockEntity furnace) {
		for (int i = 0; i < snapshot.length; i++) source.setItem(i, snapshot[i].copy());
		source.setChanged();
		furnace.setItem(0, ItemStack.EMPTY);
		furnace.setAttached(VillagerPlus.SMITH_FURNACE, ItemStack.EMPTY);
		furnace.setChanged();
	}

	static ItemStack craftingRemainder(ItemStack input) {
		if (input == null || input.isEmpty()) return ItemStack.EMPTY;
		var remainder = input.getItem().getCraftingRemainder();
		return remainder == null ? ItemStack.EMPTY : remainder.create();
	}

	static boolean claimBatch(AbstractFurnaceBlockEntity furnace, ItemStack input, AbstractCookingRecipe recipe) {
		return claimBatch(furnace, input, recipe, Worker.SMITH, 1);
	}

	private static boolean claimBatch(AbstractFurnaceBlockEntity furnace, ItemStack input, AbstractCookingRecipe recipe, Worker worker, int units) {
		if (units < 1 || units > 4 || furnace.getAttached(VillagerPlus.COMMUNAL_FURNACE) == null
			|| furnace.getAttached(VillagerPlus.SMITH_FURNACE) == null
			|| furnace.getAttached(VillagerPlus.COMMUNAL_FURNACE) != 0
			|| !furnace.getAttached(VillagerPlus.SMITH_FURNACE).isEmpty()
			|| !furnace.getItem(0).isEmpty() || !furnace.getItem(2).isEmpty()
			|| input.isEmpty() || input.getCount() != 1
			|| !furnace.canPlaceItem(0, input)) return false;
		ItemStack expected = recipe.assemble(new SingleRecipeInput(input));
		boolean paidStone = input.is(Items.COBBLESTONE) && expected.is(Items.STONE) && expected.getCount() == 1;
		boolean paidGlass = (input.is(Items.SAND) || input.is(Items.RED_SAND)) && plain(input)
			&& expected.is(Items.GLASS) && expected.getCount() == 1 && plain(expected);
		if (!validOutput(expected, worker) || (units > 1 && !paidStone && !paidGlass)) return false;
		// Persist ownership before exposing the paid inputs to vanilla furnace ticking.
		furnace.setAttached(VillagerPlus.SMITH_FURNACE, expected.copyWithCount(expected.getCount() * units));
		furnace.setItem(0, input.copyWithCount(units));
		furnace.setChanged();
		return true;
	}

	static int deliverClaimedOutput(ServerLevel level, de.villagerplus.village.VillageRef ref, AbstractFurnaceBlockEntity furnace) {
		ItemStack claim = furnace.getAttached(VillagerPlus.SMITH_FURNACE);
		ItemStack output = furnace.getItem(2);
		if (claim == null || claim.isEmpty() || output.isEmpty() || !ItemStack.isSameItemSameComponents(output, claim)) return 0;
		int offered = Math.min(output.getCount(), claim.getCount());
		ItemStack remainder = StockPolicy.insertVillage(level, ref, output.copyWithCount(offered));
		int moved = offered - remainder.getCount();
		if (moved <= 0) return 0;
		output.shrink(moved);
		furnace.setItem(2, output);
		ItemStack remainingClaim = claim.copy();
		remainingClaim.shrink(moved);
		furnace.setAttached(VillagerPlus.SMITH_FURNACE, remainingClaim);
		furnace.setChanged();
		return moved;
	}

	static SmeltingRecipe matchingRecipeForCheck(ServerLevel level, ItemStack input) {
		AbstractCookingRecipe recipe = matchingRecipe(level, input, RecipeType.SMELTING);
		return recipe instanceof SmeltingRecipe smelting ? smelting : null;
	}

	private static boolean validOutput(ItemStack output, Worker worker) {
		if (output.isEmpty()) return false;
		if (smokes(worker)) return Meals.isPreparedFood(output);
		StockPolicy.Category category = StockPolicy.category(output.getItem());
		return category == StockPolicy.Category.MATERIAL || category == StockPolicy.Category.TOOLS;
	}

	/** One fuel item from public stock: charcoal (the charcoal burner's product) first, any other coal only as fallback. */
	static ItemStack withdrawFuel(Container store) {
		ItemStack charcoal = withdraw(store, s -> s.is(Items.CHARCOAL));
		return charcoal.isEmpty() ? withdraw(store, s -> s.is(ItemTags.COALS)) : charcoal;
	}

	static ItemStack withdrawFuel(Iterable<? extends Container> stores) {
		for (Container store : stores) {
			ItemStack charcoal = withdraw(store, s -> s.is(Items.CHARCOAL));
			if (!charcoal.isEmpty()) return charcoal;
		}
		for (Container store : stores) {
			ItemStack coal = withdraw(store, s -> s.is(ItemTags.COALS));
			if (!coal.isEmpty()) return coal;
		}
		return ItemStack.EMPTY;
	}

	private static ItemStack withdraw(Container store, Predicate<ItemStack> match) {
		for (int slot = 0; slot < store.getContainerSize(); slot++) {
			ItemStack stack = store.getItem(slot);
			if (!stack.isEmpty() && match.test(stack)) return store.removeItem(slot, 1);
		}
		return ItemStack.EMPTY;
	}

	private static int count(List<Container> stores, Predicate<ItemStack> match) {
		int count = 0;
		for (Container store : stores) count += JobUtil.count(store, match);
		return count;
	}

	private static AbstractFurnaceBlockEntity furnaceAt(ServerLevel level, BlockPos pos, Worker worker) {
		if (!de.villagerplus.world.LoadedColumns.ready(level, pos)) return null;
		BlockState state = level.getBlockState(pos);
		if (recipeType(state) == null || smokes(worker) && !state.is(Blocks.SMOKER)
			|| worker == Worker.SMITH && state.is(Blocks.SMOKER)) return null;
		if (!(level.getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity furnace)
			|| furnace.getAttached(VillagerPlus.COMMUNAL_FURNACE) == null
			|| furnace.getAttached(VillagerPlus.SMITH_FURNACE) == null) return null;
		Integer pending = furnace.getAttached(VillagerPlus.COMMUNAL_FURNACE);
		return worker == Worker.SMITH && pending != 0 ? null : furnace;
	}

	private static BlockPos findFurnace(ServerLevel level, BlockPos center, Worker worker) {
		BlockPos best = null;
		double bestDistance = Double.MAX_VALUE;
		for (BlockPos pos : BlockPos.betweenClosed(center.offset(-16, -4, -16), center.offset(16, 8, 16))) {
			AbstractFurnaceBlockEntity furnace = furnaceAt(level, pos, worker);
			if (furnace == null) continue;
			double distance = pos.distSqr(center);
			if (distance < bestDistance) { best = pos.immutable(); bestDistance = distance; }
		}
		return best;
	}

	private static boolean insideKitchen(BlockPos furnace, BlockPos origin) {
		return Math.abs(furnace.getX() - origin.getX()) <= 16 && Math.abs(furnace.getZ() - origin.getZ()) <= 16
			&& furnace.getY() >= origin.getY() - 4 && furnace.getY() <= origin.getY() + 16;
	}

	static RecipeType<? extends AbstractCookingRecipe> recipeType(BlockState state) {
		if (state.is(Blocks.FURNACE)) return RecipeType.SMELTING;
		if (state.is(Blocks.BLAST_FURNACE)) return RecipeType.BLASTING;
		if (state.is(Blocks.SMOKER)) return RecipeType.SMOKING;
		return null;
	}

	private record Batch(Container source, int slot, AbstractCookingRecipe recipe) { }
	private record PlanInput(int slot, ItemStack input, AbstractCookingRecipe recipe, ItemStack output) { }
}
