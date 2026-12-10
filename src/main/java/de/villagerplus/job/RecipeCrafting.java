package de.villagerplus.job;

import de.villagerplus.VillagerPlus;
import de.villagerplus.mixin.CompoundContainerAccessorMixin;
import de.villagerplus.mixin.DecoratedPotRecipeAccessor;
import de.villagerplus.mixin.FireworkRocketRecipeAccessor;
import de.villagerplus.village.ChestAccess;
import de.villagerplus.village.RecipeIndex;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.Container;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.BannerItem;
import net.minecraft.world.item.component.FireworkExplosion;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.BannerDuplicateRecipe;
import net.minecraft.world.item.crafting.DecoratedPotRecipe;
import net.minecraft.world.item.crafting.FireworkRocketRecipe;
import net.minecraft.world.item.crafting.CampfireCookingRecipe;
import net.minecraft.world.item.crafting.RecipeInput;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.PlacementInfo;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.SmithingRecipeInput;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BannerPatternLayers;

/** Applies loaded server recipes to village inventory as single, component-aware transactions. */
public final class RecipeCrafting {
	private static final int INTERMEDIATE_OUTPUT_CAP = 64;
	/** At most this many plank batches (four planks each) per stop at the crafting table, each extra batch costing a short pause. */
	static final int MAX_PLANK_BATCHES = 8, PLANK_BATCH_PAUSE = 20;
	private static final String FARMERS_DELIGHT_COOKING_POT_RECIPE =
		"vectorwing.farmersdelight.common.crafting.CookingPotRecipe";
	private static final String FARMERS_DELIGHT_CUTTING_BOARD_RECIPE =
		"vectorwing.farmersdelight.common.crafting.CuttingBoardRecipe";
	private RecipeCrafting() { }

	static boolean craft(Ctx c, Container chest, Predicate<ItemStack> outputFilter, int outputCap) {
		return craft(c, chest, JobUtil.chest(c), outputFilter, outputCap);
	}

	/** Work from a public stock container using the indexed crafting recipes for one known output. */
	static boolean craftCraftingOutput(Ctx c, Container stock, BlockPos workPos, Item output, int outputCap) {
		Predicate<ItemStack> matches = stack -> stack.is(output);
		for (RecipeHolder<CraftingRecipe> holder : RecipeIndex.producing(output)) {
			if (craftLoadedRecipe(c, stock, workPos, holder.value(), matches, outputCap, false)) return true;
		}
		return false;
	}

	public static boolean craft(Ctx c, Container chest, BlockPos workPos, Predicate<ItemStack> outputFilter, int outputCap) {
		for (RecipeHolder<?> holder : RecipeIndex.all()) {
			if (holder.value() instanceof CraftingRecipe recipe) {
				ItemStack preview = preview(recipe);
				if (preview != null && (preview.isEmpty() || !outputFilter.test(preview)
					|| !outputAllowed(c, chest, outputFilter, preview, outputCap, true))) {
					continue;
				}
				if (craftLoadedRecipe(c, chest, workPos, recipe, outputFilter, outputCap, true)) return true;
				if (craftFromAssignedChest(c, chest, recipe, preview, outputFilter, outputCap)) return true;
			} else if (holder.value() instanceof StonecutterRecipe recipe
				&& (craftStonecutterRecipe(c, chest, workPos, recipe, outputFilter, outputCap, true)
					|| craftFromAssignedStonecutter(c, chest, recipe, outputFilter, outputCap))) {
				return true;
			} else if (holder.value() instanceof CampfireCookingRecipe recipe
				&& (craftCampfireCookingRecipe(c, chest, workPos, recipe, outputFilter, outputCap, true)
					|| craftFromAssignedCampfire(c, chest, recipe, outputFilter, outputCap))) {
				return true;
			} else if (holder.value() instanceof SmithingRecipe recipe
				&& (craftSmithingRecipe(c, chest, workPos, recipe, outputFilter, outputCap, true)
					|| craftFromAssignedSmithing(c, chest, recipe, outputFilter, outputCap))) {
				return true;
			} else if (holder.value().getClass().getName().equals(FARMERS_DELIGHT_COOKING_POT_RECIPE)
				&& craftFarmersDelightCookingPotRecipe(c, chest, workPos, holder.value(), outputFilter, outputCap, true)) {
				return true;
			} else if (holder.value().getClass().getName().equals(FARMERS_DELIGHT_CUTTING_BOARD_RECIPE)
				&& craftFarmersDelightCuttingBoardRecipe(c, chest, workPos, holder.value(), outputFilter, outputCap, true)) {
				return true;
			}
		}
		return false;
	}

	/** Site-only crafting: reserve paid direct placements, allow the last whole batch, and use no other station types. */
	static boolean craftForSite(Ctx c, Container stock, BlockPos workPos, Item target, int shortage,
		Map<Item, Integer> reserved, boolean execute) {
		if (shortage <= 0) return false;
		Container available = unreserved(stock, reserved);
		for (RecipeHolder<CraftingRecipe> holder : RecipeIndex.producing(target)) {
			CraftingRecipe recipe = holder.value();
			ItemStack preview = preview(recipe);
			if (preview == null || !preview.is(target)) continue;
			long minimum = (long) count(stock, stack -> stack.is(target)) + shortage;
			if (craftSiteRecipe(c, stock, workPos, recipe, target, minimum, reserved, execute)) return true;
			PlacementInfo placement = recipe.placementInfo();
			if (placement.isImpossibleToPlace()) continue;
			long batches = ((long) shortage + preview.getCount() - 1) / preview.getCount();
			for (int ingredientIndex = 0; ingredientIndex < placement.ingredients().size(); ingredientIndex++) {
				Ingredient ingredient = placement.ingredients().get(ingredientIndex);
				for (RecipeHolder<CraftingRecipe> candidateHolder : RecipeIndex.producing(ingredient)) {
					CraftingRecipe candidate = candidateHolder.value();
					ItemStack intermediate = preview(candidate);
					if (intermediate == null || intermediate.isEmpty() || intermediate.is(target) || !ingredient.test(intermediate)) continue;
					int occurrences = 0;
					for (int slot = 0; slot < placement.slotsToIngredientIndex().size(); slot++) {
						int index = placement.slotsToIngredientIndex().getInt(slot);
						if (index >= 0 && placement.ingredients().get(index).test(intermediate)) occurrences++;
					}
					long missing = (long) occurrences * batches - count(available, ingredient::test);
					if (missing <= 0) continue;
					long intermediateMinimum = (long) count(stock, stack -> stack.is(intermediate.getItem())) + missing;
					if (craftSiteRecipe(c, stock, workPos, candidate, intermediate.getItem(), intermediateMinimum, reserved, execute)) return true;
				}
			}
		}
		return false;
	}

	/** Choose ingredients from unreserved stock; commit against the full stock so real capacity and remainders stay atomic. */
	private static boolean craftSiteRecipe(Ctx c, Container stock, BlockPos workPos, CraftingRecipe recipe,
		Item target, long minimum, Map<Item, Integer> reserved, boolean execute) {
		int batches = 0;
		while (batches < MAX_PLANK_BATCHES && count(stock, stack -> stack.is(target)) < minimum) {
			CraftingInput input = inputFor(recipe, unreserved(stock, reserved), c.level());
			if (input == null) break;
			ItemStack output = recipe.assemble(input);
			if (output.isEmpty() || !output.is(target)) break;
			List<ItemStack> remainder = recipe.getRemainingItems(input);
			if (!commit(copy(stock), input, output, remainder)) break;
			if (!execute) return true;
			if (!JobUtil.approachLong(c, workPos, 3.0)) return true;
			if (!commit(stock, input, output, remainder)) break;
			batches++;
		}
		if (batches == 0) return false;
		c.setActivity("stellt her: " + new ItemStack(target).getHoverName().getString());
		Anim.hold(c, target);
		c.st().cooldownUntil = c.now() + 100 + PLANK_BATCH_PAUSE * (batches - 1);
		c.mem().jobsDone++;
		return true;
	}

	private static Container unreserved(Container stock, Map<Item, Integer> reserved) {
		Container available = copy(stock);
		Map<Item, Integer> remaining = new HashMap<>(reserved);
		for (int slot = 0; slot < available.getContainerSize(); slot++) {
			ItemStack stack = available.getItem(slot);
			int keep = Math.min(stack.getCount(), Math.max(0, remaining.getOrDefault(stack.getItem(), 0)));
			if (keep <= 0) continue;
			remaining.merge(stack.getItem(), -keep, Integer::sum);
			available.setItem(slot, stack.copyWithCount(stack.getCount() - keep));
		}
		return available;
	}

	/** Read-only check for a loaded vanilla crafting recipe that can produce the requested output from this stock. */
	public static boolean canCraftCraftingOutput(Ctx c, Container chest, Predicate<ItemStack> outputFilter, int outputCap) {
		if (c == null || chest == null || outputFilter == null || outputCap < 0) return false;
		for (RecipeHolder<?> holder : RecipeIndex.crafting()) {
			if (!(holder.value() instanceof CraftingRecipe recipe)) continue;
			ItemStack preview = preview(recipe);
			if (preview != null && (preview.isEmpty() || !outputFilter.test(preview)
				|| !outputAllowed(c, chest, outputFilter, preview, outputCap, true))) continue;
			CraftingInput input = craftingInputForOutput(recipe, chest, c.level(), outputFilter);
			if (input == null) continue;
			ItemStack output = recipe.assemble(input);
			if (output.isEmpty() || !outputFilter.test(output)
				|| !outputAllowed(c, chest, outputFilter, output, outputCap, true)) continue;
			if (commit(copy(chest), input, output, recipe.getRemainingItems(input))) return true;
		}
		return false;
	}

	/** Applies one loaded Farmer's Delight cooking-pot recipe, including its declared container remainder. */
	static boolean craftFarmersDelightCookingPotRecipe(Ctx c, Container chest, BlockPos workPos, Object rawRecipe,
		Predicate<ItemStack> outputFilter, int outputCap, boolean allowPlanBatch) {
		return FarmersDelightCookingPot.craft(c, chest, workPos, rawRecipe, outputFilter, outputCap, allowPlanBatch);
	}

	/** Applies one loaded Farmer's Delight cutting-board recipe, its chance results, and its damaged tool atomically. */
	static boolean craftFarmersDelightCuttingBoardRecipe(Ctx c, Container chest, BlockPos workPos, Object rawRecipe,
		Predicate<ItemStack> outputFilter, int outputCap, boolean allowPlanBatch) {
		return FarmersDelightCuttingBoard.craft(c, chest, workPos, rawRecipe, outputFilter, outputCap, allowPlanBatch);
	}

	/** Applies one loaded campfire recipe through the recipe manager and a single atomic pantry transaction. */
	static boolean craftCampfireCookingRecipe(Ctx c, Container chest, BlockPos workPos, CampfireCookingRecipe recipe,
		Predicate<ItemStack> outputFilter, int outputCap, boolean allowPlanBatch) {
		for (int slot = 0; slot < chest.getContainerSize(); slot++) {
			ItemStack stock = chest.getItem(slot);
			if (stock.isEmpty()) continue;
			ItemStack consumed = stock.copyWithCount(1);
			SingleRecipeInput input = new SingleRecipeInput(consumed);
			var loaded = c.level().recipeAccess().getRecipeFor(RecipeType.CAMPFIRE_COOKING, input, c.level());
			if (loaded.isEmpty() || loaded.get().value() != recipe) continue;
			ItemStack output = loaded.get().value().assemble(input);
			if (output.isEmpty() || !outputFilter.test(output)
				|| !outputAllowed(c, chest, outputFilter, output, outputCap, allowPlanBatch)) continue;
			if (workPos != null && !JobUtil.approachLong(c, workPos, 3.0)) return true;
			// CampfireCookingRecipe has no remainder contract in the 26.2 Recipe API.
			if (!commit(chest, List.of(consumed), List.of(output.copy()))) continue;
			c.setActivity("bereitet zu: " + output.getHoverName().getString());
			Anim.hold(c, output.getItem());
			c.st().cooldownUntil = c.now() + 100;
			c.mem().jobsDone++;
			return true;
		}
		return false;
	}

	/** Applies one loaded vanilla stonecutter recipe using the exact input stack and assembled result. */
	static boolean craftStonecutterRecipe(Ctx c, Container chest, BlockPos workPos, StonecutterRecipe recipe,
		Predicate<ItemStack> outputFilter, int outputCap, boolean allowPlanBatch) {
		for (int slot = 0; slot < chest.getContainerSize(); slot++) {
			ItemStack stock = chest.getItem(slot);
			if (stock.isEmpty()) continue;
			ItemStack consumed = stock.copyWithCount(1);
			SingleRecipeInput input = new SingleRecipeInput(consumed);
			if (!recipe.matches(input, c.level())) continue;
			ItemStack output = recipe.assemble(input);
			if (output.isEmpty() || !outputFilter.test(output)
				|| !outputAllowed(c, chest, outputFilter, output, outputCap, allowPlanBatch)) continue;
			if (workPos != null && !JobUtil.approachLong(c, workPos, 3.0)) return true;
			// SingleItemRecipe has no remainder contract; vanilla stonecutting returns no container items.
			if (!commit(chest, List.of(consumed), List.of(output.copy()))) continue;
			c.setActivity("stellt her: " + output.getHoverName().getString());
			Anim.hold(c, output.getItem());
			c.st().cooldownUntil = c.now() + 100;
			c.mem().jobsDone++;
			return true;
		}
		return false;
	}

	/** Applies one loaded smithing transform or trim through the recipe manager and an atomic pantry transaction. */
	static boolean craftSmithingRecipe(Ctx c, Container chest, BlockPos workPos, SmithingRecipe recipe,
		Predicate<ItemStack> outputFilter, int outputCap, boolean allowPlanBatch) {
		SmithingRecipeInput input = smithingInputFor(recipe, chest, c.level());
		if (input == null) return false;
		var loaded = c.level().recipeAccess().getRecipeFor(RecipeType.SMITHING, input, c.level());
		if (loaded.isEmpty() || loaded.get().value() != recipe) return false;
		ItemStack output = loaded.get().value().assemble(input);
		if (output.isEmpty() || !outputFilter.test(output)
			|| !outputAllowed(c, chest, outputFilter, output, outputCap, allowPlanBatch)) return false;
		if (workPos != null) {
			// A container block is not itself a walkable goal. Pick a free, loaded interaction
			// stand beside it, then navigate to that stand; targeting the chest center caused
			// repeated short-route failures at village storage and stalled recipe prerequisites.
			BlockPos stand = JobUtil.sharedStandSpot(c, workPos, 3.0);
			if (stand == null || !JobUtil.approachShared(c, stand, 0.75)) return true;
		}
		if (!commit(chest, input, output, List.of())) return false;
		c.setActivity("stellt her: " + output.getHoverName().getString());
		Anim.hold(c, output.getItem());
		c.st().cooldownUntil = c.now() + 100;
		c.mem().jobsDone++;
		return true;
	}

	/** Fills only recipe-declared smithing slots, assigning each one real inventory unit exactly once. */
	private static SmithingRecipeInput smithingInputFor(SmithingRecipe recipe, Container chest, Level level) {
		List<Ingredient> required = new ArrayList<>(3);
		int templateIndex = -1;
		if (recipe.templateIngredient().isPresent()) {
			templateIndex = required.size();
			required.add(recipe.templateIngredient().orElseThrow());
		}
		int baseIndex = required.size();
		required.add(recipe.baseIngredient());
		int additionIndex = -1;
		if (recipe.additionIngredient().isPresent()) {
			additionIndex = required.size();
			required.add(recipe.additionIngredient().orElseThrow());
		}
		List<ItemStack> chosen = assign(chest, required);
		if (chosen == null) return null;
		SmithingRecipeInput input = new SmithingRecipeInput(
			templateIndex < 0 ? ItemStack.EMPTY : chosen.get(templateIndex),
			chosen.get(baseIndex),
			additionIndex < 0 ? ItemStack.EMPTY : chosen.get(additionIndex));
		return recipe.matches(input, level) ? input : null;
	}

	private static boolean craftLoadedRecipe(Ctx c, Container chest, BlockPos workPos, CraftingRecipe recipe,
		Predicate<ItemStack> outputFilter, int outputCap, boolean allowPlanBatch) {
		return craftLoadedRecipe(c, chest, chest, workPos, recipe, outputFilter, outputCap, allowPlanBatch);
	}

	private static boolean craftLoadedRecipe(Ctx c, Container inputs, Container stock, BlockPos workPos,
		CraftingRecipe recipe, Predicate<ItemStack> outputFilter, int outputCap, boolean allowPlanBatch) {
		CraftingInput input = craftingInputForOutput(recipe, inputs, c.level(), outputFilter);
		if (input == null) return false;
		ItemStack output = recipe.assemble(input);
		if (output.isEmpty() || !outputFilter.test(output)
			|| !outputAllowed(c, stock, outputFilter, output, outputCap, allowPlanBatch)) return false;
		List<ItemStack> remainder = recipe.getRemainingItems(input);
		if (workPos != null) {
			// The paid warehouse barrel request uses the same validated two-face depot as plan planks.
			boolean planDepotOutput = output.is(net.minecraft.tags.ItemTags.PLANKS)
				|| (output.is(Items.BARREL) && c.village() != null
					&& de.villagerplus.build.Blueprints.STORAGE.equals(c.village().data().planType));
			List<BlockPos> depot = allowPlanBatch && inputs == stock && planDepotOutput
				&& planDemand(c, output.getItem()) > 0 ? planPlankDepotFaces(c, workPos, stock) : List.of();
			CraftApproach approach = depot.isEmpty() ? approachCraftStock(c, workPos)
				: approachInteractionStations(c, depot, CRAFT_REACH, true, PLAN_PLANK_DEPOT_ROUTE_RETRY);
			if (approach != CraftApproach.READY) return approach == CraftApproach.MOVING;
		}
		if (!commit(inputs, stock, consumedItems(input), craftResults(output, remainder))) return false;
		int extra = 0;
		if (output.is(net.minecraft.tags.ItemTags.PLANKS) || (allowPlanBatch && planDemand(c, output.getItem()) > 0)) {
			// One stop at the table turns the logs at hand into planks (every batch is a real recipe transaction on the chest stock),
			// as far as the plan's request or the stock cap allows, instead of one walk and one pause per four planks.
			// A shape the plan asks for (fifty stairs for a roof) is crafted the same way: one stop per batch of the request, not one per recipe.
			while (extra < MAX_PLANK_BATCHES - 1) {
				CraftingInput more = inputFor(recipe, inputs, c.level());
				if (more == null) break;
				ItemStack next = recipe.assemble(more);
				if (next.isEmpty() || !next.is(output.getItem()) || !outputFilter.test(next)
					|| !outputAllowed(c, stock, outputFilter, next, outputCap, allowPlanBatch)
					|| !commit(inputs, stock, consumedItems(more), craftResults(next, recipe.getRemainingItems(more)))) break;
				extra++;
			}
		}
		c.setActivity("stellt her: " + output.getHoverName().getString());
		Anim.hold(c, output.getItem());
		c.st().cooldownUntil = c.now() + 100 + PLANK_BATCH_PAUSE * extra;
		c.mem().jobsDone++;
		return true;
	}

	private static CraftingInput craftingInputForOutput(CraftingRecipe recipe, Container stock, Level level,
			Predicate<ItemStack> outputFilter) {
		if (recipe instanceof FireworkRocketRecipe rocket) return fireworkRocketInput(rocket, stock, level, outputFilter);
		return inputFor(recipe, stock, level);
	}

	private record BannerCopy(CraftingInput input, ItemStack result, List<ItemStack> remainder) { }

	/** Read-only stock preflight for an explicitly requested patterned banner, including the original's return. */
	public static boolean canCraftPatternedBanner(Ctx c, Container publicStock, ItemStack requested, int outputCap) {
		BannerCopy copy = prepareBannerCopy(c, publicStock, requested, outputCap);
		return copy != null && simulateTransaction(publicStock, publicStock, consumedItems(copy.input()),
			craftResults(copy.result(), copy.remainder())) != null;
	}

	/** Completes one exact cosmetic copy at a real, reachable crafting table using only the supplied public stock. */
	public static boolean craftPatternedBanner(Ctx c, Container publicStock, BlockPos table, ItemStack requested, int outputCap) {
		if (c == null || table == null || !de.villagerplus.world.LoadedColumns.ready(c.level(), table)
			|| !c.level().getBlockState(table).is(net.minecraft.world.level.block.Blocks.CRAFTING_TABLE)) return false;
		BannerCopy copy = prepareBannerCopy(c, publicStock, requested, outputCap);
		if (copy == null) return false;
		CraftApproach approach = approachCraftStock(c, table);
		if (approach != CraftApproach.READY) return approach == CraftApproach.MOVING;
		if (!commit(publicStock, copy.input(), copy.result(), copy.remainder())) return false;
		c.setActivity("stellt her: " + copy.result().getHoverName().getString());
		Anim.hold(c, copy.result().getItem());
		c.st().cooldownUntil = c.now() + 100;
		c.mem().jobsDone++;
		return true;
	}

	/** Only explicit callers reach this matcher; generic item requests never scan stock for banner duplication. */
	private static BannerCopy prepareBannerCopy(Ctx c, Container stock, ItemStack requested, int outputCap) {
		if (c == null || stock == null || requested == null || requested.isEmpty() || outputCap < 2
			|| !(requested.getItem() instanceof BannerItem)
			|| !BuiltInRegistries.ITEM.getKey(requested.getItem()).getNamespace().equals("minecraft")) return null;
		var layers = requested.getOrDefault(DataComponents.BANNER_PATTERNS, BannerPatternLayers.EMPTY);
		if (layers.layers().isEmpty() || layers.layers().size() > 6) return null;
		ItemStack plain = new ItemStack(requested.getItem());
		ItemStack cosmetic = plain.copy();
		cosmetic.set(DataComponents.BANNER_PATTERNS, layers);
		var name = requested.get(DataComponents.CUSTOM_NAME);
		if (name != null) cosmetic.set(DataComponents.CUSTOM_NAME, name);
		// Vanilla copies the whole template, so refuse private/custom payloads, inventories, or any other extra component.
		if (!ItemStack.isSameItemSameComponents(requested, cosmetic)) return null;

		ItemStack original = ItemStack.EMPTY, blank = ItemStack.EMPTY;
		int existing = 0;
		for (int slot = 0; slot < stock.getContainerSize(); slot++) {
			ItemStack stack = stock.getItem(slot);
			if (stack.isEmpty() || !stack.is(requested.getItem())) continue;
			if (ItemStack.isSameItemSameComponents(stack, cosmetic)) {
				if ((long) existing + stack.getCount() >= outputCap) return null;
				existing += stack.getCount();
				if (original.isEmpty()) original = stack.copyWithCount(1);
			} else if (blank.isEmpty() && ItemStack.isSameItemSameComponents(stack, plain)) {
				blank = stack.copyWithCount(1);
			}
		}
		if (original.isEmpty() || blank.isEmpty()) return null;
		CraftingInput input = CraftingInput.of(2, 1, List.of(original, blank));
		// Each loaded candidate sees the same two verified stacks; no more inventory scans per variant.
		for (RecipeHolder<CraftingRecipe> holder : RecipeIndex.producing(requested.getItem())) {
			CraftingRecipe recipe = holder.value();
			if (recipe.getClass() != BannerDuplicateRecipe.class || !recipe.matches(input, c.level())) continue;
			ItemStack result = recipe.assemble(input);
			if (!ItemStack.matches(result, original)) continue;
			var remainder = recipe.getRemainingItems(input).stream().filter(stack -> !stack.isEmpty()).toList();
			if (remainder.size() == 1 && ItemStack.matches(remainder.getFirst(), original)) {
				return new BannerCopy(input, result, remainder);
			}
		}
		return null;
	}

	/** Bounded component requests only: ordinary rocket orders use the normal shapeless recipe. */
	static CraftingInput fireworkRocketInput(FireworkRocketRecipe recipe, Container stock, Level level,
			Predicate<ItemStack> outputFilter) {
		if (outputFilter.test(new ItemStack(Items.FIREWORK_ROCKET))) return null;
		var roles = (FireworkRocketRecipeAccessor) (Object) recipe;
		Ingredient shellRole = roles.villagerplus$shell(), fuelRole = roles.villagerplus$fuel();
		Ingredient starRole = roles.villagerplus$star();
		ItemStack shell = ItemStack.EMPTY;
		List<ItemStack> fuel = new ArrayList<>(3);
		List<ItemStack> stars = new ArrayList<>();
		for (int slot = 0; slot < stock.getContainerSize(); slot++) {
			ItemStack stack = stock.getItem(slot);
			if (stack.isEmpty()) continue;
			if (shellRole.test(stack)) {
				// Do not use ambiguous roles that could be interpreted as fuel or a star by assemble().
				if (shell.isEmpty() && !fuelRole.test(stack) && !starRole.test(stack)) shell = stack.copyWithCount(1);
			} else if (fuelRole.test(stack)) {
				for (int unit = 0; unit < stack.getCount() && fuel.size() < 3; unit++) fuel.add(stack.copyWithCount(1));
			} else if (starRole.test(stack) && stack.has(DataComponents.FIREWORK_EXPLOSION)) {
				stars.add(stack.copyWithCount(1));
			}
		}
		if (shell.isEmpty() || fuel.isEmpty()) return null;
		for (int duration = 1; duration <= fuel.size(); duration++) {
			CraftingInput plain = rocketTrial(recipe, level, shell, fuel.subList(0, duration), ItemStack.EMPTY, outputFilter);
			if (plain != null) return plain;
		}
		// Only spend one decorated star if no available unadorned rocket fits the request.
		for (int duration = 1; duration <= fuel.size(); duration++) {
			for (ItemStack star : stars) {
				CraftingInput decorated = rocketTrial(recipe, level, shell, fuel.subList(0, duration), star, outputFilter);
				if (decorated != null) return decorated;
			}
		}
		return null;
	}

	private static CraftingInput rocketTrial(FireworkRocketRecipe recipe, Level level, ItemStack shell,
			List<ItemStack> fuel, ItemStack star, Predicate<ItemStack> outputFilter) {
		List<ItemStack> slots = new ArrayList<>(6);
		slots.add(shell);
		slots.addAll(fuel);
		FireworkExplosion explosion = star.get(DataComponents.FIREWORK_EXPLOSION);
		if (explosion != null) slots.add(star);
		while (slots.size() < 6) slots.add(ItemStack.EMPTY);
		CraftingInput input = CraftingInput.of(3, 2, slots);
		if (!recipe.matches(input, level)) return null;
		ItemStack output = recipe.assemble(input);
		var expected = new Fireworks(fuel.size(), explosion == null ? List.of() : List.of(explosion));
		return output.is(Items.FIREWORK_ROCKET) && expected.equals(output.get(DataComponents.FIREWORKS))
			&& outputFilter.test(output) ? input : null;
	}

	enum CraftApproach { READY, MOVING, BLOCKED }
	private static final double CRAFT_REACH = 3.0;
	private static final String CRAFT_ROUTE_RETRY = "vanilla-craft-route";
	private static final String PLAN_GLASS_ROUTE_RETRY = "paid-plan-glass-route";
	private static final String PLAN_PLANK_DEPOT_ROUTE_RETRY = "paid-plan-plank-depot-route";

	/** Either half is a contact face of the same live public chest, not a second ingredient source. */
	static List<BlockPos> planPlankDepotFaces(Ctx c, BlockPos stockPos, Container stock) {
		if (c.village() == null || !(stock instanceof CompoundContainerAccessorMixin pair)
			|| !stockPos.equals(c.village().data().chest.orElse(null))) return List.of();
		var canonical = de.villagerplus.village.Lager.canonicalStoragePosition(c.level(), stockPos);
		if (canonical == null) return List.of();
		var faces = BuildHaul.pickupFaces(c.level(), canonical);
		if (faces.size() != 2 || !de.villagerplus.village.Lager.publicStorageAt(c.level(), canonical)) return List.of();
		var first = c.level().getBlockEntity(faces.get(0));
		var second = c.level().getBlockEntity(faces.get(1));
		return (first == pair.villagerplus$getContainer1() && second == pair.villagerplus$getContainer2())
			|| (first == pair.villagerplus$getContainer2() && second == pair.villagerplus$getContainer1()) ? faces : List.of();
	}

	private static final double PAID_PICKUP_REACH = 3.5;
	private static final String PAID_PICKUP_ROUTE_RETRY = "buildhaul-paid-pickup-route";

	/** Route to a real interaction cell, not to the storage block's coordinates. */
	static CraftApproach approachCraftStock(Ctx c, BlockPos stock) {
		return approachCraftStations(c, List.of(stock));
	}

	/** Keep the final furnace interaction exact for marked plan glass. */
	static CraftApproach approachPaidPlanGlass(Ctx c, BlockPos furnace) {
		return approachInteractionStations(c, List.of(furnace), CRAFT_REACH, false, PLAN_GLASS_ROUTE_RETRY);
	}

	/** Scope potential-POI arbitration to a paid-recipe walk toward a different verified cooking pot. */
	static CraftApproach approachCookingPots(Ctx c, List<BlockPos> pots) {
		CookPotWalkPriority.clear(c.v());
		CraftApproach approach = approachCraftStations(c, pots);
		if (approach != CraftApproach.MOVING || pots.size() < 2 || c.st().target == null) return approach;
		var potential = CookPotWalkPriority.potential(c.level(), c.v());
		if (potential == null || !pots.contains(potential.pos()) || craftInteractionStand(c, potential.pos(), c.st().target)) {
			return approach;
		}
		for (BlockPos pot : pots) {
			if (!pot.equals(potential.pos()) && craftInteractionStand(c, pot, c.st().target)) {
				CookPotWalkPriority.claim(c.level(), c.v(), potential);
				break;
			}
		}
		return approach;
	}

	/** One search across alternative appliances, and fresh sight to at least one before payment. */
	static CraftApproach approachCraftStations(Ctx c, List<BlockPos> stations) {
		return approachInteractionStations(c, stations, CRAFT_REACH, false, CRAFT_ROUTE_RETRY);
	}

	static CraftApproach approachPaidPickup(Ctx c, List<BlockPos> faces) {
		return approachInteractionStations(c, faces, PAID_PICKUP_REACH, true, PAID_PICKUP_ROUTE_RETRY);
	}

	static boolean canTakePaidPickupHere(Ctx c, List<BlockPos> faces) {
		return canUseInteractionHere(c, faces, PAID_PICKUP_REACH, true);
	}

	private static boolean canUseInteractionHere(Ctx c, List<BlockPos> faces, double reach, boolean exactHit) {
		var villager = c.v();
		if (faces.isEmpty() || !safeCraftStand(c, villager.blockPosition())) return false;
		for (BlockPos face : faces) {
			if (canReachInteractionFace(c, face, villager.position(), villager.getEyePosition(), reach, exactHit)) return true;
		}
		return false;
	}

	private static CraftApproach approachInteractionStations(Ctx c, List<BlockPos> stations, double reach, boolean exactHit, String retryKey) {
		if (stations.isEmpty()) return CraftApproach.BLOCKED;
		var villager = c.v();
		BlockPos feet = villager.blockPosition();
		if (canUseInteractionHere(c, stations, reach, exactHit)) return CraftApproach.READY;
		JobState state = c.st();
		int fingerprint = 31 * stations.hashCode() + java.util.Objects.hash(feet.getX() >> 1, feet.getY() >> 1, feet.getZ() >> 1);
		if (state.knownNoWork(retryKey, fingerprint, c.now())) return CraftApproach.BLOCKED;

		BlockPos stand = state.target;
		boolean currentStand = false;
		if (stand != null && !JobUtil.failedLongRoute(villager, stand, c.now())) {
			for (BlockPos station : stations) {
				if (interactionStand(c, station, stand, reach, exactHit)) {
					currentStand = true;
					break;
				}
			}
		}
		if (!currentStand) {
			java.util.Set<BlockPos> candidates = new java.util.LinkedHashSet<>();
			BlockPos nearest = stations.getFirst();
			for (BlockPos station : stations) {
				if (feet.distSqr(station) < feet.distSqr(nearest)) nearest = station;
				// Search across verified stands, including terraces one or two blocks above/below.
				for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
					BlockPos candidate = station.offset(dx, dy, dz);
					if (candidates.contains(candidate)) continue;
					if (!candidate.equals(station) && interactionStand(c, station, candidate, reach, exactHit)) candidates.add(candidate);
				}
			}
			// Verified public double chests only: first try the already approved
			// cardinal contacts on either chest half's own floor. No new contact is granted.
			var levelContacts = new java.util.LinkedHashSet<BlockPos>();
			if ((PAID_PICKUP_ROUTE_RETRY.equals(retryKey) || PLAN_PLANK_DEPOT_ROUTE_RETRY.equals(retryKey)) && stations.size() == 2
				&& stations.get(0).getY() == stations.get(1).getY()
				&& stations.get(0).distManhattan(stations.get(1)) == 1) {
				for (BlockPos face : stations) for (var side : net.minecraft.core.Direction.Plane.HORIZONTAL) {
					BlockPos contact = face.relative(side);
					if (candidates.contains(contact) && interactionStand(c, face, contact, reach, exactHit))
						levelContacts.add(contact);
				}
			}
			var groundPath = levelContacts.isEmpty() ? null
				: de.villagerplus.build.Builder.workPathToStands(c, nearest, levelContacts);
			boolean groundReached = groundPath != null && groundPath.canReach()
				&& levelContacts.contains(groundPath.getTarget()) && groundPath.getEndNode() != null
				&& groundPath.getTarget().equals(groundPath.getEndNode().asBlockPos());
			var path = groundReached ? groundPath : de.villagerplus.build.Builder.workPathToStands(c, nearest, candidates);
			if (path == null || !path.canReach() || !candidates.contains(path.getTarget())) {
				state.rememberNoWork(retryKey, fingerprint, c.now());
				return CraftApproach.BLOCKED;
			}
			stand = path.getTarget();
			JobUtil.cacheReachableRoute(c, stand, path);
		}
		long primary = state.idleUntil[0], secondary = state.idleUntil[1];
		// Walking is not permission to craft; actual reach and sight are checked next tick.
		boolean walking = !JobUtil.approachShared(c, stand, 0.35)
			&& !JobUtil.failedLongRoute(villager, stand, c.now()) && state.target != null;
		if (walking && (PAID_PICKUP_ROUTE_RETRY.equals(retryKey) || PLAN_GLASS_ROUTE_RETRY.equals(retryKey)
			|| PLAN_PLANK_DEPOT_ROUTE_RETRY.equals(retryKey))) {
			exactPaidPickupFinalWalk(c, stand);
		}
		if (walking) return CraftApproach.MOVING;
		state.idleUntil[0] = primary;
		state.idleUntil[1] = secondary;
		state.rememberNoWork(retryKey, fingerprint, c.now());
		return CraftApproach.BLOCKED;
	}

	/** Keep existing intermediate waypoints; only this funded pickup's selected contact cell is exact. */
	private static void exactPaidPickupFinalWalk(Ctx c, BlockPos stand) {
		var brain = c.v().getBrain();
		var walk = brain.getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET).orElse(null);
		if (walk != null && walk.getCloseEnoughDist() != 0 && stand.equals(walk.getTarget().currentBlockPosition())) {
			brain.setMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET,
				new net.minecraft.world.entity.ai.memory.WalkTarget(stand, walk.getSpeedModifier(), 0));
		}
	}

	private static boolean craftInteractionStand(Ctx c, BlockPos stock, BlockPos feet) {
		return interactionStand(c, stock, feet, CRAFT_REACH, false);
	}

	private static boolean interactionStand(Ctx c, BlockPos stock, BlockPos feet, double reach, boolean exactHit) {
		var center = net.minecraft.world.phys.Vec3.atBottomCenterOf(feet);
		return center.distanceToSqr(net.minecraft.world.phys.Vec3.atBottomCenterOf(stock)) <= reach * reach
			&& safeCraftStand(c, feet) && canReachInteractionFace(c, stock, center, center.add(0, c.v().getEyeHeight(), 0), reach, exactHit);
	}

	private static boolean safeCraftStand(Ctx c, BlockPos feet) {
		var level = c.level();
		BlockPos head = feet.above(), floorPos = feet.below();
		var body = de.villagerplus.world.LoadedColumns.state(level, feet);
		var upper = de.villagerplus.world.LoadedColumns.state(level, head);
		var floor = de.villagerplus.world.LoadedColumns.state(level, floorPos);
		return body != null && upper != null && floor != null && body.getFluidState().isEmpty()
			&& upper.getFluidState().isEmpty() && floor.getFluidState().isEmpty()
			&& body.getCollisionShape(level, feet).isEmpty() && upper.getCollisionShape(level, head).isEmpty()
			&& (floor.isFaceSturdy(level, floorPos, net.minecraft.core.Direction.UP)
				|| floor.is(net.minecraft.world.level.block.Blocks.DIRT_PATH));
	}

	private static boolean canReachInteractionFace(Ctx c, BlockPos stock, net.minecraft.world.phys.Vec3 feet,
		net.minecraft.world.phys.Vec3 eyes, double reach, boolean exactHit) {
		var point = net.minecraft.world.phys.Vec3.atBottomCenterOf(stock);
		if (feet.distanceToSqr(point) > reach * reach) return false;
		BlockPos eye = BlockPos.containing(eyes);
		for (int x = Math.floorDiv(Math.min(eye.getX(), stock.getX()), 16);
			x <= Math.floorDiv(Math.max(eye.getX(), stock.getX()), 16); x++) {
			for (int z = Math.floorDiv(Math.min(eye.getZ(), stock.getZ()), 16);
				z <= Math.floorDiv(Math.max(eye.getZ(), stock.getZ()), 16); z++) {
				if (!de.villagerplus.world.LoadedColumns.readyChunk(c.level(), x, z)) return false;
			}
		}
		var hit = c.level().clip(new net.minecraft.world.level.ClipContext(eyes, net.minecraft.world.phys.Vec3.atCenterOf(stock),
			net.minecraft.world.level.ClipContext.Block.COLLIDER, net.minecraft.world.level.ClipContext.Fluid.NONE, c.v()));
		return hit.getType() == net.minecraft.world.phys.HitResult.Type.MISS ? !exactHit : hit.getBlockPos().equals(stock);
	}

	/**
	 * Uses a resident's explicitly assigned chest only for a loaded recipe whose exact inputs are absent from
	 * ordinary stock. The recipe's own placement contract selects the inputs; unrelated chest contents are never
	 * moved, and ChestAccess revalidates the loaded chest instance and grant on every attempt.
	 */
	private static boolean craftFromAssignedChest(Ctx c, Container stock, CraftingRecipe recipe,
		ItemStack preview, Predicate<ItemStack> outputFilter, int outputCap) {
		if (preview == null || c.v() == null) return false;
		ChestAccess access = c.v().getAttached(VillagerPlus.CHEST_ACCESS);
		if (access == null) return false;
		Container assigned = ChestAccess.container(c.level(), c.v());
		if (assigned == null || sharesInventory(stock, assigned) || inputFor(recipe, stock, c.level()) != null) return false;
		BlockPos chestPos = access.chest().pos();
		Container combined = new CompoundContainer(stock, assigned);
		CraftingInput input = inputFor(recipe, combined, c.level());
		if (input == null) return false;
		ItemStack output = recipe.assemble(input);
		if (output.isEmpty() || !outputFilter.test(output)
			|| !outputAllowed(c, stock, outputFilter, output, outputCap, true)
			|| simulateTransaction(combined, stock, consumedItems(input), craftResults(output, recipe.getRemainingItems(input))) == null) {
			return false;
		}

		BlockPos stand = JobUtil.sharedStandSpot(c, chestPos, 3.0);
		if (stand == null) return false;
		if (!JobUtil.approachShared(c, stand, 0.75)) return true;
		ChestAccess latestAccess = c.v().getAttached(VillagerPlus.CHEST_ACCESS);
		if (latestAccess == null) return false;
		if (!latestAccess.chest().equals(access.chest())) return true; // The next work tick routes to the newly assigned chest.
		// Re-resolve after navigation so a replaced, unloaded, or revoked chest cannot be used from a stale view.
		Container current = ChestAccess.container(c.level(), c.v());
		if (current == null || sharesInventory(stock, current)) return false;
		return craftLoadedRecipe(c, new CompoundContainer(stock, current), stock, null, recipe, outputFilter, outputCap, true);
	}

	private static boolean craftFromAssignedStonecutter(Ctx c, Container stock, StonecutterRecipe recipe,
		Predicate<ItemStack> outputFilter, int outputCap) {
		return craftFromAssignedInputs(c, stock, outputFilter, outputCap, container -> {
			for (int slot = 0; slot < container.getContainerSize(); slot++) {
				ItemStack stack = container.getItem(slot);
				if (stack.isEmpty()) continue;
				SingleRecipeInput input = new SingleRecipeInput(stack.copyWithCount(1));
				var loaded = c.level().recipeAccess().getRecipeFor(RecipeType.STONECUTTING, input, c.level());
				if (loaded.isPresent() && loaded.get().value() == recipe) return input;
			}
			return null;
		}, input -> recipe.assemble((SingleRecipeInput) input), input -> List.of(), false);
	}

	private static boolean craftFromAssignedCampfire(Ctx c, Container stock, CampfireCookingRecipe recipe,
		Predicate<ItemStack> outputFilter, int outputCap) {
		return craftFromAssignedInputs(c, stock, outputFilter, outputCap, container -> {
			for (int slot = 0; slot < container.getContainerSize(); slot++) {
				ItemStack stack = container.getItem(slot);
				if (stack.isEmpty()) continue;
				SingleRecipeInput input = new SingleRecipeInput(stack.copyWithCount(1));
				var loaded = c.level().recipeAccess().getRecipeFor(RecipeType.CAMPFIRE_COOKING, input, c.level());
				if (loaded.isPresent() && loaded.get().value() == recipe) return input;
			}
			return null;
		}, input -> recipe.assemble((SingleRecipeInput) input), input -> List.of(), false);
	}

	private static boolean craftFromAssignedSmithing(Ctx c, Container stock, SmithingRecipe recipe,
		Predicate<ItemStack> outputFilter, int outputCap) {
		return craftFromAssignedInputs(c, stock, outputFilter, outputCap,
			container -> {
				SmithingRecipeInput input = smithingInputFor(recipe, container, c.level());
				if (input == null) return null;
				var loaded = c.level().recipeAccess().getRecipeFor(RecipeType.SMITHING, input, c.level());
				return loaded.isPresent() && loaded.get().value() == recipe ? input : null;
			}, input -> recipe.assemble((SmithingRecipeInput) input), input -> List.of(), true);
	}

	/** Exact inputs from a permitted chest are consumed only for a concrete recipe need; all results stay in public stock. */
	private static boolean craftFromAssignedInputs(Ctx c, Container stock, Predicate<ItemStack> outputFilter, int outputCap,
		Function<Container, RecipeInput> resolveInput, Function<RecipeInput, ItemStack> assemble,
		Function<RecipeInput, List<ItemStack>> getRemainders, boolean privateInputsOnly) {
		if (stock == null || c.v() == null) return false;
		ChestAccess access = c.v().getAttached(VillagerPlus.CHEST_ACCESS);
		if (access == null) return false;
		Container assigned = ChestAccess.container(c.level(), c.v());
		if (assigned == null || sharesInventory(stock, assigned) || resolveInput.apply(stock) != null) return false;
		Container inputs = privateInputsOnly ? assigned : new CompoundContainer(stock, assigned);
		RecipeInput input = resolveInput.apply(inputs);
		if (input == null) return false;
		ItemStack output = assemble.apply(input);
		List<ItemStack> remainders = getRemainders.apply(input);
		if (output.isEmpty() || !outputFilter.test(output) || !outputAllowed(c, stock, outputFilter, output, outputCap, true)
			|| (privateInputsOnly
				? simulatePrivateTransaction(inputs, stock, consumedItems(input), craftResults(output, remainders))
				: simulateTransaction(inputs, stock, consumedItems(input), craftResults(output, remainders))) == null) return false;

		BlockPos chestPos = access.chest().pos();
		BlockPos stand = JobUtil.sharedStandSpot(c, chestPos, 3.0);
		if (stand == null) return false;
		if (!JobUtil.approachShared(c, stand, 0.75)) return true;
		ChestAccess latestAccess = c.v().getAttached(VillagerPlus.CHEST_ACCESS);
		if (latestAccess == null) return false;
		if (!latestAccess.chest().equals(access.chest())) return true; // The next work tick routes to the newly assigned chest.
		Container current = ChestAccess.container(c.level(), c.v());
		if (current == null || sharesInventory(stock, current) || resolveInput.apply(stock) != null) return false;
		inputs = privateInputsOnly ? current : new CompoundContainer(stock, current);
		input = resolveInput.apply(inputs);
		if (input == null) return false;
		output = assemble.apply(input);
		remainders = getRemainders.apply(input);
		if (output.isEmpty() || !outputFilter.test(output) || !outputAllowed(c, stock, outputFilter, output, outputCap, true)
			|| !(privateInputsOnly
				? commitPrivateTransaction(inputs, stock, consumedItems(input), craftResults(output, remainders))
				: commit(inputs, stock, consumedItems(input), craftResults(output, remainders)))) return false;
		c.setActivity("stellt her: " + output.getHoverName().getString());
		Anim.hold(c, output.getItem());
		c.st().cooldownUntil = c.now() + 100;
		c.mem().jobsDone++;
		return true;
	}

	/** Wrapper identities differ even when two compound views expose the same real chest half. */
	private static boolean sharesInventory(Container first, Container second) {
		if (first == second) return true;
		if (first instanceof CompoundContainerAccessorMixin pair) {
			return sharesInventory(pair.villagerplus$getContainer1(), second)
				|| sharesInventory(pair.villagerplus$getContainer2(), second);
		}
		if (second instanceof CompoundContainerAccessorMixin pair) {
			return sharesInventory(first, pair.villagerplus$getContainer1())
				|| sharesInventory(first, pair.villagerplus$getContainer2());
		}
		return false;
	}

	/** A plan needs at least its requested count; one loaded recipe batch may exceed that minimum. */
	private static boolean outputAllowed(Ctx c, Container chest, Predicate<ItemStack> outputFilter,
		ItemStack output, int outputCap, boolean allowPlanBatch) {
		if (output.is(Items.GLASS_PANE) && c.village() != null
			&& (SmithSmelting.directHouseGlassDemand(c.level(), c.village()) > 0
				|| de.villagerplus.village.StockPolicy.deliveryRoom(c.level(), c.village(), Items.GLASS_PANE) < output.getCount())) return false;
		int existing = count(chest, outputFilter);
		if (!allowPlanBatch || outputCap < 0) return outputWithinCap(existing, output, outputCap);
		int requested = planDemand(c, output.getItem());
		if (requested <= 0 || existing >= outputCap
			|| count(chest, stack -> stack.is(output.getItem())) >= requested) {
			return outputWithinCap(existing, output, outputCap);
		}
		// Only this one recipe transaction may cross the plan's minimum. The next work cycle sees
		// that the request is met and cannot keep overproducing the same output.
		return outputWithinCap(existing, output, existing + output.getCount());
	}

	/** Checks the combined count of every rolled output selected by the target filter before inventory mutation. */
	private static boolean cuttingOutputsAllowed(Ctx c, Container chest, Predicate<ItemStack> outputFilter,
		List<ItemStack> outputs, int outputCap, boolean allowPlanBatch) {
		long added = 0;
		for (ItemStack output : outputs) if (!output.isEmpty() && outputFilter.test(output)) added += output.getCount();
		if (added <= 0 || added > Integer.MAX_VALUE || outputCap < 0) return false;

		int existing = count(chest, outputFilter);
		if ((long) existing + added <= outputCap) return true;
		if (!allowPlanBatch || existing >= outputCap) return false;

		// A single batch can cross the cap only to meet an outstanding village-plan request.
		for (ItemStack output : outputs) {
			if (output.isEmpty() || !outputFilter.test(output)) continue;
			int requested = planDemand(c, output.getItem());
			if (requested > 0 && count(chest, stack -> stack.is(output.getItem())) < requested) return true;
		}
		return false;
	}

	private static int planDemand(Ctx c, net.minecraft.world.item.Item item) {
		if (c.village() == null || !c.village().data().hasPlan()) return 0;
		String itemId = BuiltInRegistries.ITEM.getKey(item).toString();
		int requested = 0;
		for (String entry : c.village().data().wanted) {
			String[] parts = entry.split("#", 2);
			if (!parts[0].equals(itemId)) continue;
			try {
				requested = (int) Math.min(Integer.MAX_VALUE,
					(long) requested + (parts.length == 2 ? Integer.parseInt(parts[1]) : 1));
			} catch (NumberFormatException ignored) {
				return 0;
			}
		}
		return requested;
	}

	/** Stock limits apply to the complete result stack, not just to how much stock existed before crafting. */
	static boolean outputWithinCap(int existingCount, ItemStack output, int outputCap) {
		return existingCount >= 0 && outputCap >= 0 && !output.isEmpty()
			&& (long) existingCount + output.getCount() <= outputCap;
	}

	/**
	 * Makes one real, currently craftable ingredient for a requested output when its loaded recipe is blocked on inputs.
	 * Repeating this on later work cycles builds short chains such as logs → planks → sticks → fences without inventing
	 * name-based conversions or consuming anything until the actual recipe transaction fits.
	 */
	static boolean craftPrerequisite(Ctx c, Container chest, BlockPos workPos, net.minecraft.world.item.Item target) {
		for (RecipeHolder<CraftingRecipe> wantedHolder : RecipeIndex.producing(target)) {
			CraftingRecipe wantedRecipe = wantedHolder.value();
			ItemStack wantedPreview = preview(wantedRecipe);
			if (wantedPreview == null || !wantedPreview.is(target)) continue;
			PlacementInfo placement = wantedRecipe.placementInfo();
			if (placement.isImpossibleToPlace()) continue;
			BitSet alreadySatisfiable = matchedRecipeSlots(wantedRecipe, chest);
			for (Ingredient needed : placement.ingredients()) {
				for (RecipeHolder<CraftingRecipe> candidateHolder : RecipeIndex.producing(needed)) {
					CraftingRecipe candidate = candidateHolder.value();
					ItemStack preview = preview(candidate);
					if (preview != null && (preview.isEmpty() || preview.is(target) || !needed.test(preview))) continue;
					CraftingInput input = inputFor(candidate, chest, c.level());
					if (input == null) continue;
					ItemStack output = candidate.assemble(input);
					if (output.isEmpty() || output.is(target) || !needed.test(output)) continue;
					if (!outputWithinCap(count(chest, stack -> stack.is(output.getItem())), output, INTERMEDIATE_OUTPUT_CAP)) continue;
					Container projected = copy(chest);
					if (!commit(projected, input, output, candidate.getRemainingItems(input))) continue;
					BitSet afterCraft = matchedRecipeSlots(wantedRecipe, projected);
					BitSet lostDirectInputs = (BitSet) alreadySatisfiable.clone();
					lostDirectInputs.andNot(afterCraft);
					if (!lostDirectInputs.isEmpty()) continue;
					if (craftLoadedRecipe(c, chest, workPos, candidate,
						stack -> stack.is(output.getItem()), INTERMEDIATE_OUTPUT_CAP, false)) return true;
				}
			}
		}
		return false;
	}

	/** The exact target recipe slots currently fillable from stock, with each inventory item reserved once. */
	private static BitSet matchedRecipeSlots(CraftingRecipe recipe, Container chest) {
		PlacementInfo placement = recipe.placementInfo();
		if (placement.isImpossibleToPlace()) return new BitSet();
		List<Ingredient> ingredients = placement.ingredients();
		List<Ingredient> requiredSlots = new ArrayList<>();
		var slotMap = placement.slotsToIngredientIndex();
		for (int slot = 0; slot < slotMap.size(); slot++) {
			int ingredientIndex = slotMap.getInt(slot);
			if (ingredientIndex == PlacementInfo.EMPTY_SLOT) continue;
			if (ingredientIndex < 0 || ingredientIndex >= ingredients.size()) return new BitSet();
			requiredSlots.add(ingredients.get(ingredientIndex));
		}
		if (requiredSlots.isEmpty()) return new BitSet();

		List<ItemStack> units = new ArrayList<>();
		for (int slot = 0; slot < chest.getContainerSize(); slot++) {
			ItemStack stack = chest.getItem(slot);
			if (stack.isEmpty()) continue;
			int unitsToAdd = Math.min(stack.getCount(), requiredSlots.size());
			for (int unit = 0; unit < unitsToAdd; unit++) units.add(stack.copyWithCount(1));
		}
		List<Integer> order = new ArrayList<>();
		for (int i = 0; i < requiredSlots.size(); i++) order.add(i);
		order.sort(java.util.Comparator.comparingInt(index -> matchingUnits(units, requiredSlots.get(index))));
		int[] assigned = new int[units.size()];
		java.util.Arrays.fill(assigned, -1);
		BitSet matched = new BitSet(requiredSlots.size());
		for (int requirement : order) {
			if (augment(requirement, requiredSlots, units, new boolean[units.size()], assigned)) matched.set(requirement);
		}
		return matched;
	}

	private static int matchingUnits(List<ItemStack> units, Ingredient ingredient) {
		int count = 0;
		for (ItemStack unit : units) if (ingredient.test(unit)) count++;
		return count;
	}

	private static boolean augment(int requirement, List<Ingredient> requirements, List<ItemStack> units,
		boolean[] visited, int[] assigned) {
		for (int unit = 0; unit < units.size(); unit++) {
			if (visited[unit] || !requirements.get(requirement).test(units.get(unit))) continue;
			visited[unit] = true;
			if (assigned[unit] < 0 || augment(assigned[unit], requirements, units, visited, assigned)) {
				assigned[unit] = requirement;
				return true;
			}
		}
		return false;
	}

	private static Container copy(Container chest) {
		SimpleContainer copy = new SimpleContainer(chest.getContainerSize());
		for (int slot = 0; slot < chest.getContainerSize(); slot++) copy.setItem(slot, chest.getItem(slot).copy());
		return copy;
	}

	/** Vanilla's concrete shaped/shapeless implementations return their fixed result even for an empty input. */
	static ItemStack preview(CraftingRecipe recipe) {
		return RecipeIndex.preview(recipe);
	}

	/**
	 * Uses the public recipe placement contract rather than class-specific ingredient accessors. A PlacementInfo maps each
	 * crafting slot to an ingredient index (or EMPTY_SLOT); because that contract carries no width/height, try each legal
	 * rectangle whose area matches the slot map and let the recipe itself select its accepted geometry.
	 */
	static CraftingInput inputFor(CraftingRecipe recipe, Container chest, Level level) {
		if (recipe instanceof DecoratedPotRecipe pot) return decoratedPotInput(pot, chest, level);
		PlacementInfo placement = recipe.placementInfo();
		List<Ingredient> required = placement.ingredients();
		var slotMap = placement.slotsToIngredientIndex();
		if (placement.isImpossibleToPlace() || required.isEmpty() || required.size() > 9 || slotMap.isEmpty() || slotMap.size() > 9) return null;
		List<ItemStack> chosen = assign(chest, required);
		if (chosen == null) return null;
		boolean[] used = new boolean[required.size()];
		for (int i = 0; i < slotMap.size(); i++) {
			int ingredient = slotMap.getInt(i);
			if (ingredient == PlacementInfo.EMPTY_SLOT) continue;
			if (ingredient < 0 || ingredient >= required.size() || used[ingredient]) return null;
			used[ingredient] = true;
		}
		for (boolean found : used) if (!found) return null;

		for (int width = 1; width <= 3; width++) {
			if (slotMap.size() % width != 0) continue;
			int height = slotMap.size() / width;
			if (height < 1 || height > 3) continue;
			List<ItemStack> grid = new ArrayList<>(java.util.Collections.nCopies(slotMap.size(), ItemStack.EMPTY));
			for (int slot = 0; slot < slotMap.size(); slot++) {
				int ingredient = slotMap.getInt(slot);
				if (ingredient != PlacementInfo.EMPTY_SLOT) grid.set(slot, chosen.get(ingredient));
			}
			CraftingInput input = CraftingInput.of(width, height, grid);
			if (recipe.matches(input, level)) return input;
		}
		// Shapeless recipes with 5, 7 or 8 ingredients (rabbit stew, honey bottle, netherite ingot) have no slot-map rectangle of at
		// most 3x3. Their recipe class ignores geometry, so offer the stacks in a padded 3x3 grid and let the recipe decide.
		if (slotMap.size() < 9) {
			List<ItemStack> grid = new ArrayList<>(java.util.Collections.nCopies(9, ItemStack.EMPTY));
			int next = 0;
			for (int slot = 0; slot < slotMap.size(); slot++) {
				int ingredient = slotMap.getInt(slot);
				if (ingredient != PlacementInfo.EMPTY_SLOT) grid.set(next++, chosen.get(ingredient));
			}
			CraftingInput padded = CraftingInput.of(3, 3, grid);
			if (recipe.matches(padded, level)) return padded;
		}
		return null;
	}

	/** One bounded four-input match using the loaded recipe's side ingredients, not hardcoded item tags. */
	private static CraftingInput decoratedPotInput(DecoratedPotRecipe recipe, Container chest, Level level) {
		var sides = (DecoratedPotRecipeAccessor) (Object) recipe;
		List<ItemStack> chosen = assign(chest, List.of(sides.villagerplus$back(), sides.villagerplus$left(),
			sides.villagerplus$right(), sides.villagerplus$front()));
		if (chosen == null) return null;
		ItemStack empty = ItemStack.EMPTY;
		var grid = CraftingInput.of(3, 3, List.of(empty, chosen.get(0), empty, chosen.get(1), empty,
			chosen.get(2), empty, chosen.get(3), empty));
		return recipe.matches(grid, level) ? grid : null;
	}

	private static List<ItemStack> assign(Container chest, List<Ingredient> ingredients) {
		return assign(ContainerIndex.snapshot(chest, ingredients.size() > 1), ingredients);
	}

	static List<ItemStack> assign(final ContainerIndex index, final List<Ingredient> ingredients) {
		List<Integer> order = new ArrayList<>();
		for (int i = 0; i < ingredients.size(); i++) order.add(i);
		order.sort(java.util.Comparator.comparingInt(i -> index.matchingStacks(ingredients.get(i))));
		List<ItemStack> chosen = new ArrayList<>(java.util.Collections.nCopies(ingredients.size(), ItemStack.EMPTY));
		int[] reserved = new int[index.size()];
		return assignAt(index, ingredients, order, 0, reserved, chosen) ? chosen : null;
	}

	private static boolean assignAt(final ContainerIndex index, final List<Ingredient> ingredients, final List<Integer> order,
			final int depth, final int[] reserved, final List<ItemStack> chosen) {
		if (depth == order.size()) return true;
		int indexPos = order.get(depth);
		Ingredient ingredient = ingredients.get(indexPos);
		for (int pos = 0, end = index.scanSize(); pos < end; pos++) {
			int slot = index.scanSlot(pos);
			ItemStack stack = index.getItem(slot);
			if (stack.isEmpty() || !ingredient.test(stack) || stack.getCount() <= reserved[slot]) continue;
			reserved[slot]++;
			chosen.set(indexPos, stack.copyWithCount(1));
			if (assignAt(index, ingredients, order, depth + 1, reserved, chosen)) return true;
			reserved[slot]--;
		}
		return false;
	}

	/**
	 * One container walk per match; ingredient match counts are cached for that snapshot.
	 */
	static final class ContainerIndex {
		private final ItemStack[] slots;
		private final int[] sparseSlots;
		private final Map<Ingredient, Integer> matchCounts = new HashMap<>();

		private ContainerIndex(final ItemStack[] slots, final int occupied, final boolean sparseScan) {
			this.slots = slots;
			if (sparseScan && occupied <= slots.length / 2) {
				// Build only the exact-size index, after occupancy is known. Every
				// skipped slot was normalized to EMPTY; leaf aliases remain distinct.
				sparseSlots = new int[occupied];
				for (int slot = 0, next = 0; next < occupied; slot++) {
					if (slots[slot] != ItemStack.EMPTY) sparseSlots[next++] = slot;
				}
			} else {
				sparseSlots = null;
			}
		}

		static ContainerIndex snapshot(final Container chest) {
			return snapshot(chest, false);
		}

		static ContainerIndex snapshot(final Container chest, final boolean sparseScan) {
			if (!vanillaPair(chest)) {
				ItemStack[] slots = new ItemStack[chest.getContainerSize()];
				int occupied = copySlots(chest, slots.length, slots, 0);
				return new ContainerIndex(slots, occupied, sparseScan);
			}
			// A warehouse can be a left-deep tree of vanilla pairs. Calling the
			// outer getItem for every slot recursively walks it and recomputes sizes.
			// Keep every logical leaf occurrence (including aliases) and vanilla slot order.
			var pending = new java.util.ArrayDeque<Container>();
			var leaves = new ArrayList<StockLeaf>();
			pending.push(chest);
			int total = 0;
			while (!pending.isEmpty()) {
				Container leaf = pending.pop();
				if (vanillaPair(leaf)) {
					var pair = (CompoundContainerAccessorMixin) leaf;
					pending.push(pair.villagerplus$getContainer2());
					pending.push(pair.villagerplus$getContainer1());
				} else {
					int size = leaf.getContainerSize();
					leaves.add(new StockLeaf(leaf, size));
					total += size;
				}
			}
			ItemStack[] slots = new ItemStack[total];
			int offset = 0;
			int occupied = 0;
			for (StockLeaf leaf : leaves) {
				occupied += copySlots(leaf.container(), leaf.size(), slots, offset);
				offset += leaf.size();
			}
			return new ContainerIndex(slots, occupied, sparseScan);
		}

		private record StockLeaf(Container container, int size) { }

		private static boolean vanillaPair(Container chest) {
			// Respect custom subclasses that intentionally override slot layout or reads.
			return chest.getClass() == CompoundContainer.class && chest instanceof CompoundContainerAccessorMixin;
		}

		private static int copySlots(Container container, int size, ItemStack[] slots, int offset) {
			int occupied = 0;
			for (int slot = 0; slot < size; slot++) {
				ItemStack stack = container.getItem(slot);
				if (stack.isEmpty()) {
					slots[offset + slot] = ItemStack.EMPTY;
				} else {
					slots[offset + slot] = stack;
					occupied++;
				}
			}
			return occupied;
		}

		int size() {
			return slots.length;
		}

		ItemStack getItem(final int slot) {
			return slots[slot];
		}

		int scanSize() {
			return sparseSlots != null ? sparseSlots.length : slots.length;
		}

		int scanSlot(final int pos) {
			return sparseSlots != null ? sparseSlots[pos] : pos;
		}

		int matchingStacks(final Ingredient ingredient) {
			return matchCounts.computeIfAbsent(ingredient, ing -> {
				int count = 0;
				for (int pos = 0, end = scanSize(); pos < end; pos++) {
					ItemStack stack = slots[scanSlot(pos)];
					if (!stack.isEmpty() && ing.test(stack)) count++;
				}
				return count;
			});
		}
	}

	private static int count(Container chest, Predicate<ItemStack> filter) {
		int count = 0;
		for (int slot = 0; slot < chest.getContainerSize(); slot++) {
			ItemStack existing = chest.getItem(slot);
			if (!existing.isEmpty() && filter.test(existing)) count += existing.getCount();
		}
		return count;
	}

	static boolean commit(Container chest, RecipeInput input, ItemStack output, List<ItemStack> remainders) {
		return commit(chest, chest, consumedItems(input), craftResults(output, remainders));
	}

	static boolean canCommit(Container chest, RecipeInput input, ItemStack output, List<ItemStack> remainders) {
		return simulateTransaction(chest, chest, consumedItems(input), craftResults(output, remainders)) != null;
	}

	private static List<ItemStack> consumedItems(RecipeInput input) {
		List<ItemStack> consumed = new ArrayList<>();
		for (int i = 0; i < input.size(); i++) if (!input.getItem(i).isEmpty()) consumed.add(input.getItem(i).copyWithCount(1));
		return consumed;
	}

	private static List<ItemStack> craftResults(ItemStack output, List<ItemStack> remainders) {
		List<ItemStack> returned = new ArrayList<>(remainders);
		returned.add(output.copy());
		return returned;
	}

	/** Atomically consume exact one-item inputs and fit every output/remainder before mutating the pantry. */
	static boolean commit(Container chest, List<ItemStack> consumed, List<ItemStack> returned) {
		return commit(chest, chest, consumed, returned);
	}

	/** Simulates a private-input recipe while keeping all results in public stock, independently of inventory slot layout. */
	private static List<List<ItemStack>> simulatePrivateTransaction(Container inputs, Container stock,
		List<ItemStack> consumed, List<ItemStack> returned) {
		List<ItemStack> inputSlots = snapshotContents(inputs);
		List<ItemStack> stockSlots = snapshotContents(stock);
		for (ItemStack ingredient : consumed) {
			if (ingredient.isEmpty()) continue;
			boolean found = false;
			for (int slot = 0; slot < inputSlots.size(); slot++) {
				ItemStack present = inputSlots.get(slot);
				if (present.isEmpty() || !ItemStack.isSameItemSameComponents(present, ingredient)) continue;
				present.shrink(1);
				if (present.isEmpty()) inputSlots.set(slot, ItemStack.EMPTY);
				found = true;
				break;
			}
			if (!found) return null;
		}
		for (ItemStack result : returned) {
			if (!result.isEmpty() && !insert(stockSlots, stock, result.copy())) return null;
		}
		return List.of(inputSlots, stockSlots);
	}

	private static boolean commitPrivateTransaction(Container inputs, Container stock, List<ItemStack> consumed,
		List<ItemStack> returned) {
		List<List<ItemStack>> simulated = simulatePrivateTransaction(inputs, stock, consumed, returned);
		if (simulated == null) return false;
		applyContents(inputs, simulated.get(0));
		applyContents(stock, simulated.get(1));
		return true;
	}

	private static List<ItemStack> snapshotContents(Container container) {
		List<ItemStack> slots = new ArrayList<>(container.getContainerSize());
		for (int slot = 0; slot < container.getContainerSize(); slot++) slots.add(container.getItem(slot).copy());
		return slots;
	}

	private static void applyContents(Container container, List<ItemStack> slots) {
		for (int slot = 0; slot < slots.size(); slot++) {
			ItemStack before = container.getItem(slot);
			ItemStack after = slots.get(slot);
			if (ItemStack.matches(before, after)) continue;
			if (after.isEmpty() || (ItemStack.isSameItemSameComponents(before, after) && before.getCount() > after.getCount())) {
				container.removeItem(slot, before.getCount() - after.getCount());
			} else {
				container.setItem(slot, after.copy());
			}
		}
		container.setChanged();
	}

	private static boolean commit(Container inputs, Container stock, List<ItemStack> consumed, List<ItemStack> returned) {
		List<ItemStack> simulated = simulateTransaction(inputs, stock, consumed, returned);
		if (simulated == null) return false;
		for (int i = 0; i < simulated.size(); i++) {
			ItemStack before = inputs.getItem(i);
			ItemStack after = simulated.get(i);
			if (ItemStack.matches(before, after)) continue;
			if (after.isEmpty() || (ItemStack.isSameItemSameComponents(before, after) && before.getCount() > after.getCount())) {
				inputs.removeItem(i, before.getCount() - after.getCount());
			} else {
				inputs.setItem(i, after);
			}
		}
		inputs.setChanged();
		return true;
	}

	/** The output stock occupies the first slots of inputs. Additional input slots can never receive output. */
	private static List<ItemStack> simulateTransaction(Container inputs, Container stock, List<ItemStack> consumed,
		List<ItemStack> returned) {
		List<ItemStack> simulated = new ArrayList<>(inputs.getContainerSize());
		for (int i = 0; i < inputs.getContainerSize(); i++) simulated.add(inputs.getItem(i).copy());
		for (ItemStack ingredient : consumed) {
			if (ingredient.isEmpty()) continue;
			int left = 1;
			for (int i = 0; i < simulated.size() && left > 0; i++) {
				ItemStack stack = simulated.get(i);
				if (!stack.isEmpty() && ItemStack.isSameItemSameComponents(stack, ingredient)) {
					stack.shrink(left);
					if (stack.isEmpty()) simulated.set(i, ItemStack.EMPTY);
					left = 0;
				}
			}
			if (left > 0) return null;
		}
		List<ItemStack> outputSlots = simulated.subList(0, stock.getContainerSize());
		for (ItemStack remaining : returned) {
			if (!remaining.isEmpty() && !insert(outputSlots, stock, remaining.copy())) return null;
		}
		return simulated;
	}

	private static boolean insert(List<ItemStack> slots, Container chest, ItemStack moving) {
		for (int i = 0; i < slots.size() && !moving.isEmpty(); i++) {
			ItemStack existing = slots.get(i);
			if (!existing.isEmpty() && ItemStack.isSameItemSameComponents(existing, moving) && chest.canPlaceItem(i, moving)) {
				int room = Math.min(existing.getMaxStackSize(), chest.getMaxStackSize()) - existing.getCount();
				int count = Math.min(room, moving.getCount());
				if (count > 0) { existing.grow(count); moving.shrink(count); }
			}
		}
		for (int i = 0; i < slots.size() && !moving.isEmpty(); i++) {
			if (slots.get(i).isEmpty() && chest.canPlaceItem(i, moving)) {
				int count = Math.min(moving.getCount(), Math.min(moving.getMaxStackSize(), chest.getMaxStackSize()));
				slots.set(i, moving.copyWithCount(count));
				moving.shrink(count);
			}
		}
		return moving.isEmpty();
	}

	/** Isolated compat adapter: the outer class can load when Farmer's Delight is absent. */
	private static final class FarmersDelightCookingPot {
		private FarmersDelightCookingPot() { }

		private static boolean craft(Ctx c, Container chest, BlockPos workPos, Object rawRecipe,
			Predicate<ItemStack> outputFilter, int outputCap, boolean allowPlanBatch) {
			if (!(rawRecipe instanceof vectorwing.farmersdelight.common.crafting.CookingPotRecipe recipe)) return false;
			vectorwing.farmersdelight.refabricated.inventory.RecipeWrapper input = inputFor(recipe, chest);
			if (input == null) return false;
			var loaded = c.level().recipeAccess().getRecipeFor(recipe.getType(), input, c.level());
			if (loaded.isEmpty() || loaded.get().value() != recipe) return false;

			ItemStack output = loaded.get().value().assemble(input);
			if (output.isEmpty() || !outputFilter.test(output)
				|| !outputAllowed(c, chest, outputFilter, output, outputCap, allowPlanBatch)) return false;
			if (workPos != null && !JobUtil.approachLong(c, workPos, 3.0)) return true;

			List<ItemStack> remainders = new ArrayList<>(1);
			net.minecraft.world.item.ItemStackTemplate container = recipe.container();
			if (container != null) {
				ItemStack returnedContainer = container.create();
				if (!returnedContainer.isEmpty()) remainders.add(returnedContainer);
			}
			if (!commit(chest, input, output, remainders)) return false;
			c.setActivity("bereitet zu: " + output.getHoverName().getString());
			Anim.hold(c, output.getItem());
			c.st().cooldownUntil = c.now() + 100;
			c.mem().jobsDone++;
			return true;
		}

		private static vectorwing.farmersdelight.refabricated.inventory.RecipeWrapper inputFor(
			vectorwing.farmersdelight.common.crafting.CookingPotRecipe recipe, Container chest) {
			List<Ingredient> required = recipe.input();
			if (required.isEmpty() || required.size() > vectorwing.farmersdelight.common.crafting.CookingPotRecipe.INPUT_SLOTS) {
				return null;
			}
			List<ItemStack> chosen = assign(chest, required);
			if (chosen == null) return null;
			vectorwing.farmersdelight.refabricated.inventory.ItemStackHandler handler =
				new vectorwing.farmersdelight.refabricated.inventory.ItemStackHandler(
					vectorwing.farmersdelight.common.crafting.CookingPotRecipe.INPUT_SLOTS) {
					@Override
					public it.unimi.dsi.fastutil.ints.IntList getInputSlotIndexes() {
						return it.unimi.dsi.fastutil.ints.IntList.of(0, 1, 2, 3, 4, 5);
					}
				};
			for (int slot = 0; slot < chosen.size(); slot++) handler.setStackInSlot(slot, chosen.get(slot));
			return new vectorwing.farmersdelight.refabricated.inventory.RecipeWrapper(handler);
		}
	}

	/** Isolated compat adapter so RecipeCrafting remains loadable without Farmer's Delight installed. */
	private static final class FarmersDelightCuttingBoard {
		private FarmersDelightCuttingBoard() { }

		private static boolean craft(Ctx c, Container chest, BlockPos workPos, Object rawRecipe,
			Predicate<ItemStack> outputFilter, int outputCap, boolean allowPlanBatch) {
			if (!(rawRecipe instanceof vectorwing.farmersdelight.common.crafting.CuttingBoardRecipe recipe)) return false;
			if (recipe.getType() != vectorwing.farmersdelight.common.registry.ModRecipeTypes.CUTTING.get()) return false;

			List<ItemStack> selected = assign(chest, List.of(recipe.getInput(), recipe.getTool()));
			if (selected == null) return false;
			vectorwing.farmersdelight.common.crafting.CuttingBoardRecipeInput input =
				new vectorwing.farmersdelight.common.crafting.CuttingBoardRecipeInput(selected.get(0), selected.get(1));
			if (!recipe.matches(input, c.level())) return false;

			var loaded = c.level().recipeAccess().getRecipeFor(recipe.getType(), input, c.level());
			if (loaded.isEmpty() || loaded.get().value() != recipe) return false;

			int fortune = net.minecraft.world.item.enchantment.EnchantmentHelper.getItemEnchantmentLevel(
				c.level().holderLookup(net.minecraft.core.registries.Registries.ENCHANTMENT)
					.getOrThrow(net.minecraft.world.item.enchantment.Enchantments.FORTUNE), input.tool());
			List<ItemStack> results = recipe.rollResults(c.level().getRandom(), fortune);
			if (results.isEmpty() || results.stream().noneMatch(outputFilter)) return false;
			if (!cuttingOutputsAllowed(c, chest, outputFilter, results, outputCap, allowPlanBatch)) return false;
			if (workPos != null && !JobUtil.approachLong(c, workPos, 3.0)) return true;

			// FD's board applies one durability point to the held tool after resolving all chance results.
			ItemStack damagedTool = input.tool().copy();
			damagedTool.hurtAndBreak(1, c.level(), null, ignored -> { });
			List<ItemStack> returned = new ArrayList<>(results.size() + 2);
			for (ItemStack result : results) if (!result.isEmpty()) returned.add(result.copy());
			if (!damagedTool.isEmpty()) returned.add(damagedTool);

			if (!commit(chest, List.of(input.item(), input.tool()), returned)) return false;
			ItemStack displayedOutput = results.stream().filter(outputFilter).findFirst().orElseThrow();
			c.setActivity("verarbeitet: " + displayedOutput.getHoverName().getString());
			Anim.hold(c, displayedOutput.getItem());
			c.st().cooldownUntil = c.now() + 100;
			c.mem().jobsDone++;
			return true;
		}
	}
}
