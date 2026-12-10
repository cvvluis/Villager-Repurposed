package de.villagerplus.job;

import de.villagerplus.VillagerPlus;
import de.villagerplus.dev.Checks090;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.component.FireworkExplosion;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.crafting.BannerDuplicateRecipe;
import net.minecraft.world.item.crafting.DecoratedPotRecipe;
import net.minecraft.world.item.crafting.FireworkRocketRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import net.minecraft.world.level.block.entity.BannerPatterns;
import net.minecraft.world.level.block.entity.PotDecorations;

/** Focused checks for the loaded-recipe path used by simple job crafting. */
public final class CraftRecipeChecks {
	private CraftRecipeChecks() { }

	public static int run(ServerLevel level, BlockPos at) {
		var ref = Checks090.fixtureForEquipment(level, at);
		Container box = ref.chest(level);
		if (box == null) throw new IllegalStateException("CRAFT RECIPE CHECKS: fixture communal chest is missing");
		List<ItemStack> originalStock = new ArrayList<>();
		for (int slot = 0; slot < box.getContainerSize(); slot++) originalStock.add(box.getItem(slot).copy());
		BlockPos chestPos = ref.chestPos(level);
		// The production recipe checks a real stand and line of sight. Don't spawn
		// the fixture on top of the CHEST: its lid isn't a sturdy walking floor.
		BlockPos stand = chestPos.east();
		level.getChunkAt(stand);
		var oldFloor = level.getBlockState(stand.below());
		var oldFeet = level.getBlockState(stand);
		var oldHead = level.getBlockState(stand.above());
		Villager villager = null;
		int checks = 0;
		try {
			level.setBlock(stand.below(), net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), 3);
			level.setBlock(stand, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
			level.setBlock(stand.above(), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
			villager = EntityTypes.VILLAGER.spawn(level, stand, EntitySpawnReason.COMMAND);
			if (villager == null) throw new IllegalStateException("CRAFT RECIPE CHECKS: fixture villager did not spawn");
			villager.addTag("vp090_fixture");
			villager.setNoAi(true);
			villager.setInvulnerable(true);
			boolean loadedStickRecipe = level.recipeAccess().getRecipes().stream()
				.anyMatch(holder -> holder.value() instanceof CraftingRecipe recipe
					&& RecipeCrafting.preview(recipe) != null
					&& RecipeCrafting.preview(recipe).is(Items.STICK));
			check(loadedStickRecipe, "loaded vanilla stick recipe is available to job crafting");
			checks++;
			checkLoadedRecipe(level, "minecraft:iron_ingot_from_nuggets", Items.IRON_INGOT,
				new ItemStack(Items.IRON_NUGGET, 9));
			checks++;
			checkLoadedRecipe(level, "minecraft:bread", Items.BREAD,
				new ItemStack(Items.WHEAT, 3));
			checks++;
			checkLoadedRecipe(level, "minecraft:arrow", Items.ARROW,
				new ItemStack(Items.FLINT), new ItemStack(Items.STICK), new ItemStack(Items.FEATHER));
			checks++;
			checkLoadedRecipe(level, "minecraft:stick", Items.STICK,
				new ItemStack(Items.OAK_PLANKS, 2));
			checks++;
			checkLoadedRecipe(level, "minecraft:white_bed", Items.BED.white(),
				new ItemStack(Items.WOOL.white(), 3), new ItemStack(Items.OAK_PLANKS, 3));
			checks++;
			checkLoadedRecipe(level, "villagerplus:chest_access", de.villagerplus.block.ModItems.CHEST_ACCESS,
				new ItemStack(Items.PAPER), new ItemStack(Items.EMERALD));
			checks++;

			checks += nestedWarehouseReadiness(level);
			checks += sparseAssignment();
			checks += decoratedPots(level, villager, ref);
			checks += fireworkRockets(level, villager, ref);
			checks += bannerCopies(level, villager, ref);

			// R01: lever (loaded shaped recipe) and a leftover-container recipe (cake returns its milk buckets) end to end.
			checkLoadedRecipe(level, "minecraft:lever", Items.LEVER, new ItemStack(Items.STICK), new ItemStack(Items.COBBLESTONE));
			checks++;
			box.clearContent();
			box.setItem(0, new ItemStack(Items.STICK, 1));
			box.setItem(1, new ItemStack(Items.COBBLESTONE, 1));
			box.setChanged();
			Ctx leverCtx = new Ctx(level, villager, new JobState(),
				villager.getAttachedOrCreate(VillagerPlus.MEMORY), ref, level.getGameTime() + 1050);
			boolean leverCrafted = RecipeCrafting.craft(leverCtx, box, null, stack -> stack.is(Items.LEVER), 1);
			check(leverCrafted && JobUtil.count(box, stack -> stack.is(Items.LEVER)) == 1
				&& JobUtil.count(box, stack -> stack.is(Items.STICK)) == 0
				&& JobUtil.count(box, stack -> stack.is(Items.COBBLESTONE)) == 0,
				"a lever is crafted from one stick and one cobblestone through the loaded recipe path");
			checks++;
			SimpleContainer pantry = new SimpleContainer(27);
			for (int i = 0; i < 3; i++) pantry.setItem(i + 10, new ItemStack(Items.MILK_BUCKET, 1));
			pantry.setItem(1, new ItemStack(Items.SUGAR, 2));
			pantry.setItem(2, new ItemStack(Items.EGG, 1));
			pantry.setItem(3, new ItemStack(Items.WHEAT, 3));
			var cake = level.recipeAccess().getRecipes().stream()
				.filter(entry -> entry.id().identifier().toString().equals("minecraft:cake"))
				.map(entry -> (CraftingRecipe) entry.value()).findFirst()
				.orElseThrow(() -> new IllegalStateException("CRAFT RECIPE CHECKS: loaded recipe is missing: minecraft:cake"));
			var cakeInput = RecipeCrafting.inputFor(cake, pantry, level);
			boolean cakeCommitted = cakeInput != null && RecipeCrafting.commit(pantry, cakeInput, cake.assemble(cakeInput),
				cake.getRemainingItems(cakeInput));
			check(cakeCommitted && JobUtil.count(pantry, stack -> stack.is(Items.CAKE)) == 1
				&& JobUtil.count(pantry, stack -> stack.is(Items.BUCKET)) == 3
				&& JobUtil.count(pantry, stack -> stack.is(Items.MILK_BUCKET)) == 0,
				"cake returns its three empty buckets as leftover containers instead of destroying them");
			checks++;
			checks += sweepAllCraftingRecipes(level);

			// The legacy recipe deliberately says flint, while the loaded recipe uses two planks.
			box.clearContent();
			box.setItem(0, new ItemStack(Items.OAK_PLANKS, 2));
			box.setChanged();
			Craft.Recipe legacyStickRecipe = Craft.recipe("legacy sticks",
				() -> new ItemStack(Items.STICK, 4), Craft.of(Items.FLINT, 1));
			Ctx ctx = new Ctx(level, villager, new JobState(),
				villager.getAttachedOrCreate(VillagerPlus.MEMORY), ref, level.getGameTime() + 1000);
			boolean crafted = Craft.run(ctx, List.of(legacyStickRecipe));
			check(crafted && JobUtil.count(box, stack -> stack.is(Items.STICK)) == 4
				&& JobUtil.count(box, stack -> stack.is(Items.OAK_PLANKS)) == 0
				&& JobUtil.count(box, stack -> stack.is(Items.FLINT)) == 0,
				"loaded plank ingredients craft sticks even when the legacy ingredient differs");
			checks++;

			// A shape the plan asks for is crafted in batches at one stop of the table (fifty roof stairs used to cost thirteen stops).
			box.clearContent();
			box.setItem(0, new ItemStack(Items.SPRUCE_PLANKS, 18));
			var data = ref.data();
			var savedProjects = List.copyOf(data.buildProjects);
			try {
				data.buildProjects.clear();
				data.putBuildProject(new de.villagerplus.village.VillageData.BuildProject("granary", at, 0, 0, 0, java.util.Optional.empty(), 1L,
					java.util.Optional.empty(), 0L, List.of("minecraft:spruce_stairs#12"), de.villagerplus.village.VillageData.ProjectHaul.empty(),
					java.util.Optional.empty(), java.util.Optional.empty(), java.util.Optional.empty(), false, false));
				data.syncPrimaryProjectView();
				JobState stairsState = new JobState();
				Ctx stairsCtx = new Ctx(level, villager, stairsState, villager.getAttachedOrCreate(VillagerPlus.MEMORY), ref, level.getGameTime() + 900);
				boolean stairsCrafted = RecipeCrafting.craft(stairsCtx, box, null, stack -> stack.is(Items.SPRUCE_STAIRS), 12);
				check(stairsCrafted && JobUtil.count(box, stack -> stack.is(Items.SPRUCE_STAIRS)) == 12
					&& JobUtil.count(box, stack -> stack.is(Items.SPRUCE_PLANKS)) == 0
					&& stairsState.cooldownUntil >= stairsCtx.now() + 100 + RecipeCrafting.PLANK_BATCH_PAUSE * 2,
					"a requested shape is crafted in one stop up to the plan's request (12 stairs from 18 planks, not 4)");
				checks++;
				box.clearContent();
				box.setItem(0, new ItemStack(Items.SPRUCE_PLANKS, 18));
				data.buildProjects.clear();
				data.clearPlanViewForProjectSlot();
				stairsState = new JobState();
				stairsCtx = new Ctx(level, villager, stairsState, villager.getAttachedOrCreate(VillagerPlus.MEMORY), ref, level.getGameTime() + 950);
				RecipeCrafting.craft(stairsCtx, box, null, stack -> stack.is(Items.SPRUCE_STAIRS), 12);
				check(JobUtil.count(box, stack -> stack.is(Items.SPRUCE_STAIRS)) == 4,
					"without a plan request a shape is still crafted one recipe at a time");
				checks++;
			} finally {
				data.buildProjects.clear();
				for (var saved : savedProjects) data.putBuildProject(saved);
				data.syncPrimaryProjectView();
			}

			// Perf guard: an idle crafter (nothing craftable) must not scan the recipe list on every tick.
			box.clearContent();
			box.setItem(0, new ItemStack(Items.FLINT, 1));
			box.setChanged();
			JobState idleState = new JobState();
			long idleNow = level.getGameTime() + 2000;
			long scansBefore = de.villagerplus.village.RecipeIndex.scans();
			for (int tick = 0; tick < 100; tick++) {
				Ctx idleCtx = new Ctx(level, villager, idleState, villager.getAttachedOrCreate(VillagerPlus.MEMORY), ref, idleNow + tick);
				if (Craft.run(idleCtx, List.of(legacyStickRecipe))) throw new IllegalStateException("CRAFT RECIPE CHECKS: idle craft must not succeed");
			}
			long idleScans = de.villagerplus.village.RecipeIndex.scans() - scansBefore;
			check(idleScans <= 2, "100 idle Craft.run ticks scan the recipe list at most twice (" + idleScans + ")");
			checks++;
			box.setItem(1, new ItemStack(Items.OAK_PLANKS, 2));
			Ctx wakeCtx = new Ctx(level, villager, idleState, villager.getAttachedOrCreate(VillagerPlus.MEMORY), ref, idleNow + 101);
			check(Craft.run(wakeCtx, List.of(legacyStickRecipe)) && JobUtil.count(box, stack -> stack.is(Items.STICK)) == 4,
				"a stock change wakes the idle crafter immediately despite the negative memo");
			checks++;

			// Perf guard: Workshop.tick with an unsatisfiable plan request stays off the recipe lists between changes.
			box.clearContent();
			box.setItem(0, new ItemStack(Items.FLINT, 1));
			box.setChanged();
			var perfData = ref.data();
			var perfSaved = List.copyOf(perfData.buildProjects);
			try {
				perfData.buildProjects.clear();
				perfData.putBuildProject(new de.villagerplus.village.VillageData.BuildProject("granary", at, 0, 0, 0, java.util.Optional.empty(), 1L,
					java.util.Optional.empty(), 0L, List.of("minecraft:spruce_stairs#12"), de.villagerplus.village.VillageData.ProjectHaul.empty(),
					java.util.Optional.empty(), java.util.Optional.empty(), java.util.Optional.empty(), false, false));
				perfData.syncPrimaryProjectView();
				JobState shopState = new JobState();
				long shopNow = level.getGameTime() + 3000;
				scansBefore = de.villagerplus.village.RecipeIndex.scans();
				for (int tick = 0; tick < 100; tick++) {
					Ctx shopCtx = new Ctx(level, villager, shopState, villager.getAttachedOrCreate(VillagerPlus.MEMORY), ref, shopNow + tick);
					Workshop.tick(shopCtx);
				}
				long shopScans = de.villagerplus.village.RecipeIndex.scans() - scansBefore;
				check(shopScans <= 12, "100 idle Workshop.tick calls do not scan the recipe lists per tick (" + shopScans + ")");
				checks++;
				box.setItem(1, new ItemStack(Items.SPRUCE_PLANKS, 18));
				Ctx shopWake = new Ctx(level, villager, shopState, villager.getAttachedOrCreate(VillagerPlus.MEMORY), ref, shopNow + 101);
				check(Workshop.tick(shopWake) && JobUtil.count(box, stack -> stack.is(Items.SPRUCE_STAIRS)) > 0,
					"a stock change wakes the idle Workshop immediately despite the negative memo");
				checks++;
			} finally {
				perfData.buildProjects.clear();
				for (var saved : perfSaved) perfData.putBuildProject(saved);
				perfData.syncPrimaryProjectView();
			}

			// With only the stale ingredient present, a normal job recipe must not use a manual fallback.
			box.clearContent();
			box.setItem(0, new ItemStack(Items.FLINT, 1));
			box.setChanged();
			ctx = new Ctx(level, villager, new JobState(),
				villager.getAttachedOrCreate(VillagerPlus.MEMORY), ref, level.getGameTime() + 1100);
			boolean attempted = Craft.run(ctx, List.of(legacyStickRecipe));
			check(!attempted && JobUtil.count(box, stack -> stack.is(Items.FLINT)) == 1
				&& JobUtil.count(box, stack -> stack.is(Items.STICK)) == 0,
				"missing loaded ingredients preserve stock and cannot trigger stale manual crafting");
			checks++;

			// Cooking is an intentional non-crafting job path and must opt in explicitly.
			box.clearContent();
			stockRawBeef(level, ref, box);
			check(!loadedRecipeProduces(level, box, Items.COOKED_BEEF),
				"raw beef has no matching loaded crafting recipe for cooked beef in the test inventory");
			checks++;
			Craft.Recipe unmarkedCook = Craft.recipe("unmarked cooked beef",
				() -> new ItemStack(Items.COOKED_BEEF), Craft.of(Items.BEEF, 1));
			ctx = new Ctx(level, villager, new JobState(),
				villager.getAttachedOrCreate(VillagerPlus.MEMORY), ref, level.getGameTime() + 1200);
			boolean unmarkedCookingRan = Craft.run(ctx, List.of(unmarkedCook));
			check(!unmarkedCookingRan && JobUtil.count(box, stack -> stack.is(Items.BEEF)) == 1
				&& JobUtil.count(box, stack -> stack.is(Items.COOKED_BEEF)) == 0,
				"default loaded-only recipe cannot consume ingredients through a manual cook fallback");
			checks++;

			Craft.Recipe explicitCook = Craft.manualRecipe("manual cooked beef",
				() -> new ItemStack(Items.COOKED_BEEF), Craft.of(Items.BEEF, 1));
			ctx = new Ctx(level, villager, new JobState(),
				villager.getAttachedOrCreate(VillagerPlus.MEMORY), ref, level.getGameTime() + 1300);
			boolean cookingRan = Craft.run(ctx, List.of(explicitCook));
			// Cooked food is not a material: JobUtil.insert routes it through StockPolicy.insertVillage to a granary, and with
			// none the public material chest refuses it, so the real cooked item stays in the cook's own inventory (never lost).
			check(cookingRan && JobUtil.count(box, stack -> stack.is(Items.BEEF)) == 0
				&& JobUtil.count(box, stack -> stack.is(Items.COOKED_BEEF)) == 0
				&& JobUtil.count(villager.getInventory(), stack -> stack.is(Items.COOKED_BEEF)) == 1,
				"explicit manual cooking consumes raw beef and keeps the cooked beef as a real item with the cook");
			checks++;
			return checks;
		} finally {
			if (villager != null) villager.discard();
			level.setBlock(stand.below(), oldFloor, 3);
			level.setBlock(stand, oldFeet, 3);
			level.setBlock(stand.above(), oldHead, 3);
			for (int slot = 0; slot < originalStock.size(); slot++) box.setItem(slot, originalStock.get(slot));
			box.setChanged();
		}
	}

	/**
	 * The fixture chest is a registered public material store: direct writes of food are refused by StockPolicy
	 * (StockPolicyDirectWriteChecks), so the raw beef is stocked through the controlled pre-granary food route.
	 */
	private static void stockRawBeef(ServerLevel level, de.villagerplus.village.VillageRef ref, Container box) {
		ItemStack rest = de.villagerplus.village.StockPolicy.insertFoodBridge(level, ref, box, new ItemStack(Items.BEEF, 1));
		check(rest.isEmpty() && JobUtil.count(box, stack -> stack.is(Items.BEEF)) == 1,
			"raw beef fixture reaches the public chest through the food route");
	}

	private static boolean loadedRecipeProduces(ServerLevel level, Container stock, Item output) {
		for (var holder : level.recipeAccess().getRecipes()) {
			if (!(holder.value() instanceof CraftingRecipe recipe)) continue;
			var input = RecipeCrafting.inputFor(recipe, stock, level);
			if (input == null) continue;
			ItemStack result = recipe.assemble(input);
			if (!result.isEmpty() && result.is(output)) return true;
		}
		return false;
	}

	private static void checkLoadedRecipe(ServerLevel level, String id, Item expectedOutput, ItemStack... ingredients) {
		var holder = level.recipeAccess().getRecipes().stream()
			.filter(entry -> entry.id().identifier().toString().equals(id))
			.findFirst()
			.orElseThrow(() -> new IllegalStateException("CRAFT RECIPE CHECKS: loaded recipe is missing: " + id));
		if (!(holder.value() instanceof CraftingRecipe recipe)) {
			throw new IllegalStateException("CRAFT RECIPE CHECKS: loaded recipe is not a crafting recipe: " + id);
		}
		SimpleContainer stock = new SimpleContainer(9);
		for (int i = 0; i < ingredients.length; i++) stock.setItem(i, ingredients[i].copy());
		var input = RecipeCrafting.inputFor(recipe, stock, level);
		check(input != null && recipe.matches(input, level) && recipe.assemble(input).is(expectedOutput),
			"loaded recipe " + id + " assembles from its real Vanilla ingredients");
	}

	/**
	 * R01 sweep over every loaded shaped/shapeless crafting recipe: stock exactly one real item per ingredient slot and require
	 * that the job path (placement info, ingredient assignment, geometry search) finds a matching grid that assembles a
	 * non-empty result and computes its leftover list. Dynamic special recipes (dyeing, banners, fireworks ...) need
	 * component-specific inputs the placement contract cannot express; they are counted, not asserted.
	 */
	private static int decoratedPots(ServerLevel level, Villager villager, de.villagerplus.village.VillageRef ref) {
		Item back = Items.ARCHER_POTTERY_SHERD, left = Items.ARMS_UP_POTTERY_SHERD;
		Item right = Items.BLADE_POTTERY_SHERD, front = Items.BREWER_POTTERY_SHERD;
		var expected = new PotDecorations(back, left, right, front);
		var loaded = level.recipeAccess().getRecipes().stream()
			.filter(h -> h.id().identifier().toString().equals("minecraft:decorated_pot"))
			.map(h -> (DecoratedPotRecipe) h.value()).findFirst().orElseThrow();
		var ctx = new Ctx(level, villager, new JobState(), villager.getAttachedOrCreate(VillagerPlus.MEMORY),
			ref, level.getGameTime());
		var stock = new SimpleContainer(9);
		for (Item item : List.of(back, left, right, front, Items.PAPER)) stock.addItem(new ItemStack(item));
		var input = RecipeCrafting.inputFor(loaded, stock, level);
		check(input != null && loaded.matches(input, level)
			&& expected.equals(loaded.assemble(input).get(DataComponents.POT_DECORATIONS)),
			"loaded special decorated-pot recipe preserves all four directional sherd components");
		check(RecipeCrafting.craft(ctx, stock, null, stack -> stack.is(Items.DECORATED_POT), 1)
			&& JobUtil.count(stock, stack -> stack.is(Items.DECORATED_POT)
				&& expected.equals(stack.get(DataComponents.POT_DECORATIONS))) == 1
			&& JobUtil.count(stock, stack -> stack.is(Items.PAPER)) == 1
			&& JobUtil.count(stock, stack -> List.of(back, left, right, front).contains(stack.getItem())) == 0,
			"normal crafting commits one decorated pot, uses exactly four sherds and preserves unrelated stock");

		var narrow = new DecoratedPotRecipe(Ingredient.of(back), Ingredient.of(left), Ingredient.of(right),
			Ingredient.of(front), new ItemStackTemplate(Items.DECORATED_POT));
		var reversed = new SimpleContainer(4);
		for (Item item : List.of(front, right, left, back)) reversed.addItem(new ItemStack(item));
		var asymmetricInput = RecipeCrafting.inputFor(narrow, reversed, level);
		check(asymmetricInput != null && expected.equals(narrow.assemble(asymmetricInput).get(DataComponents.POT_DECORATIONS)),
			"an asymmetric special recipe follows its declared ingredients rather than inventory or tag order");

		// With two sherds in several slots the loaded tag permits emptying two slots, making room.
		// Put all eight in one stack so no recipe choice can make an output slot available.
		var full = new SimpleContainer(new ItemStack(back, 8), new ItemStack(Items.PAPER),
			new ItemStack(Items.DIAMOND), new ItemStack(Items.STICK));
		check(!RecipeCrafting.craft(ctx, full, null, stack -> stack.is(Items.DECORATED_POT), 1)
			&& JobUtil.count(full, stack -> stack.is(back)) == 8,
			"full stock cannot accept the pot and the atomic job preserves all eight sherds");
		return 4;
	}

	private static int fireworkRockets(ServerLevel level, Villager villager, de.villagerplus.village.VillageRef ref) {
		var loaded = level.recipeAccess().getRecipes().stream()
			.filter(h -> h.id().identifier().toString().equals("minecraft:firework_rocket"))
			.map(h -> (FireworkRocketRecipe) h.value()).findFirst().orElseThrow();
		var ctx = new Ctx(level, villager, new JobState(), villager.getAttachedOrCreate(VillagerPlus.MEMORY),
			ref, level.getGameTime());
		var effect = new FireworkExplosion(FireworkExplosion.Shape.STAR,
			it.unimi.dsi.fastutil.ints.IntList.of(0x35BFE5), it.unimi.dsi.fastutil.ints.IntList.of(0xFDF151), true, true);
		var oldStar = new ItemStack(Items.FIREWORK_STAR);
		oldStar.set(DataComponents.FIREWORK_EXPLOSION, FireworkExplosion.DEFAULT);
		var wantedStar = new ItemStack(Items.FIREWORK_STAR);
		wantedStar.set(DataComponents.FIREWORK_EXPLOSION, effect);
		var wanted = new Fireworks(2, List.of(effect));
		java.util.function.Predicate<ItemStack> colored = stack -> stack.is(Items.FIREWORK_ROCKET)
			&& wanted.equals(stack.get(DataComponents.FIREWORKS));
		var generic = new SimpleContainer(new ItemStack(Items.PAPER, 2), new ItemStack(Items.GUNPOWDER, 3),
			wantedStar.copy(), ItemStack.EMPTY);
		check(RecipeCrafting.craft(ctx, generic, null, stack -> stack.is(Items.FIREWORK_ROCKET), 3)
			&& JobUtil.count(generic, stack -> stack.is(Items.FIREWORK_ROCKET)
				&& new Fireworks(1, List.of()).equals(stack.get(DataComponents.FIREWORKS))) == 3
			&& generic.getItem(0).getCount() == 1 && generic.getItem(1).getCount() == 2
			&& ItemStack.matches(generic.getItem(2), wantedStar),
			"a generic rocket request uses the loaded plain recipe and never spends a decorated star");

		var stock = new SimpleContainer(new ItemStack(Items.PAPER, 2), new ItemStack(Items.GUNPOWDER, 3),
			oldStar.copy(), wantedStar.copy(), new ItemStack(Items.FEATHER));
		check(RecipeCrafting.canCraftCraftingOutput(ctx, stock, colored, 3)
			&& stock.getItem(0).getCount() == 2 && stock.getItem(1).getCount() == 3
			&& ItemStack.matches(stock.getItem(3), wantedStar)
			&& RecipeCrafting.craft(ctx, stock, null, colored, 3)
			&& JobUtil.count(stock, colored) == 3 && stock.getItem(0).getCount() == 1
			&& stock.getItem(1).getCount() == 1 && ItemStack.matches(stock.getItem(2), oldStar)
			&& JobUtil.count(stock, stack -> stack.is(Items.FIREWORK_STAR)) == 1
			&& JobUtil.count(stock, stack -> stack.is(Items.FEATHER)) == 1,
			"loaded rocket crafting pays one shell, two fuel and the matching star and preserves its full effect");

		var extended = new Fireworks(3, List.of());
		var plainStock = new SimpleContainer(new ItemStack(Items.PAPER, 2), new ItemStack(Items.GUNPOWDER, 4),
			wantedStar.copy(), ItemStack.EMPTY);
		java.util.function.Predicate<ItemStack> longerFlight = stack -> stack.is(Items.FIREWORK_ROCKET)
			&& extended.equals(stack.get(DataComponents.FIREWORKS));
		check(RecipeCrafting.craft(ctx, plainStock, null, longerFlight, 3)
			&& JobUtil.count(plainStock, longerFlight) == 3 && plainStock.getItem(0).getCount() == 1
			&& plainStock.getItem(1).getCount() == 1 && ItemStack.matches(plainStock.getItem(2), wantedStar),
			"an explicit longer-flight recipe spends its exact fuel without consuming any star");

		var full = new SimpleContainer(new ItemStack(Items.PAPER, 2), new ItemStack(Items.GUNPOWDER, 3),
			wantedStar.copyWithCount(2), new ItemStack(Items.DIAMOND));
		check(!RecipeCrafting.canCraftCraftingOutput(ctx, full, colored, 3)
			&& !RecipeCrafting.craft(ctx, full, null, colored, 3)
			&& ItemStack.matches(full.getItem(0), new ItemStack(Items.PAPER, 2))
			&& ItemStack.matches(full.getItem(1), new ItemStack(Items.GUNPOWDER, 3))
			&& ItemStack.matches(full.getItem(2), wantedStar.copyWithCount(2))
			&& ItemStack.matches(full.getItem(3), new ItemStack(Items.DIAMOND)),
			"full stock cannot accept the rocket batch and preserves every component and stack");

		var custom = new FireworkRocketRecipe(Ingredient.of(Items.BOOK), Ingredient.of(Items.REDSTONE),
			Ingredient.of(Items.BRICK), new ItemStackTemplate(Items.FIREWORK_ROCKET));
		var customStar = new ItemStack(Items.BRICK);
		customStar.set(DataComponents.FIREWORK_EXPLOSION, effect);
		var customStock = new SimpleContainer(customStar, new ItemStack(Items.REDSTONE, 2), new ItemStack(Items.BOOK));
		var customInput = RecipeCrafting.fireworkRocketInput(custom, customStock, level, colored);
		check(customInput != null && RecipeCrafting.fireworkRocketInput(loaded, customStock, level, colored) == null
			&& wanted.equals(custom.assemble(customInput).get(DataComponents.FIREWORKS)),
			"rocket input follows the recipe's actual declared shell, fuel and star instead of hardcoded vanilla items");
		return 5;
	}

	private static int bannerCopies(ServerLevel level, Villager villager, de.villagerplus.village.VillageRef ref) {
		var loaded = level.recipeAccess().getRecipes().stream()
			.filter(h -> h.id().identifier().toString().equals("minecraft:red_banner_duplicate"))
			.map(h -> (BannerDuplicateRecipe) h.value()).findFirst().orElseThrow();
		Item red = Items.BANNER.red(), blue = Items.BANNER.blue();
		var stripe = level.registryAccess().lookupOrThrow(Registries.BANNER_PATTERN).getOrThrow(BannerPatterns.STRIPE_TOP);
		var design = new BannerPatternLayers.Builder().add(stripe, DyeColor.WHITE).build();
		var source = new ItemStack(red);
		source.set(DataComponents.BANNER_PATTERNS, design);
		source.set(DataComponents.CUSTOM_NAME, Component.literal("Village lookout"));
		java.util.function.Predicate<ItemStack> exact = stack -> ItemStack.isSameItemSameComponents(stack, source);
		var ctx = new Ctx(level, villager, new JobState(), villager.getAttachedOrCreate(VillagerPlus.MEMORY),
			ref, level.getGameTime());
		var blank = new ItemStack(red);
		var vanillaInput = net.minecraft.world.item.crafting.CraftingInput.of(2, 1, List.of(source.copy(), blank.copy()));
		check(loaded.matches(vanillaInput, level) && ItemStack.matches(loaded.assemble(vanillaInput), source)
			&& loaded.getRemainingItems(vanillaInput).stream().anyMatch(stack -> ItemStack.matches(stack, source)),
			"the loaded red-banner recipe returns its original and one matching patterned result");

		var ordinary = new SimpleContainer(source.copy(), blank.copy(), ItemStack.EMPTY);
		check(!RecipeCrafting.canCraftCraftingOutput(ctx, ordinary, stack -> stack.is(red), 3)
			&& !RecipeCrafting.craft(ctx, ordinary, null, stack -> stack.is(red), 3)
			&& !RecipeCrafting.canCraftCraftingOutput(ctx, ordinary, exact, 2)
			&& !RecipeCrafting.craft(ctx, ordinary, null, exact, 2)
			&& !RecipeCrafting.canCraftCraftingOutput(ctx, ordinary, stack -> stack.is(Items.BREAD), 64)
			&& !RecipeCrafting.craft(ctx, ordinary, null, stack -> stack.is(Items.BREAD), 64)
			&& ItemStack.matches(ordinary.getItem(0), source) && ItemStack.matches(ordinary.getItem(1), blank),
			"generic item, exact-predicate and unrelated requests do not reach the explicit banner copy operation");

		BlockPos table = villager.blockPosition().east();
		level.getChunkAt(table);
		var before = level.getBlockState(table);
		try {
			level.setBlock(table, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
			var stock = new SimpleContainer(source.copy(), new ItemStack(blue), new ItemStack(red, 2), new ItemStack(Items.STICK));
			check(RecipeCrafting.canCraftPatternedBanner(ctx, stock, source, 2)
				&& !RecipeCrafting.craftPatternedBanner(ctx, stock, table, source, 2)
				&& ItemStack.matches(stock.getItem(0), source) && stock.getItem(2).getCount() == 2,
				"stock preflight is read-only and an absent crafting table cannot consume a banner");
			level.setBlock(table, net.minecraft.world.level.block.Blocks.CRAFTING_TABLE.defaultBlockState(), 2);
			check(RecipeCrafting.craftPatternedBanner(ctx, stock, table, source, 2)
				&& JobUtil.count(stock, exact) == 2 && ItemStack.matches(stock.getItem(1), new ItemStack(blue))
				&& ItemStack.matches(stock.getItem(2), blank) && ItemStack.matches(stock.getItem(3), new ItemStack(Items.STICK))
				&& !RecipeCrafting.craftPatternedBanner(ctx, stock, table, source, 2),
				"the real crafting table copies an exact banner for one same-color blank, returns the original and honors the cap");

			var tag = new CompoundTag();
			tag.putBoolean("vp_test_protected_payload", true);
			var tagged = source.copy();
			tagged.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
			var protectedStock = new SimpleContainer(tagged.copy(), blank.copy(), ItemStack.EMPTY);
			check(!RecipeCrafting.canCraftPatternedBanner(ctx, protectedStock, tagged, 2)
				&& !RecipeCrafting.craftPatternedBanner(ctx, protectedStock, table, tagged, 2)
				&& !RecipeCrafting.craftPatternedBanner(ctx, protectedStock, table, source, 2)
				&& ItemStack.matches(protectedStock.getItem(0), tagged) && ItemStack.matches(protectedStock.getItem(1), blank),
				"a patterned banner carrying non-cosmetic data cannot be copied or stripped by the job");

			int limit = source.getMaxStackSize();
			var full = new SimpleContainer(source.copyWithCount(limit), blank.copyWithCount(2));
			check(!RecipeCrafting.canCraftPatternedBanner(ctx, full, source, limit + 1)
				&& !RecipeCrafting.craftPatternedBanner(ctx, full, table, source, limit + 1)
				&& ItemStack.matches(full.getItem(0), source.copyWithCount(limit))
				&& ItemStack.matches(full.getItem(1), blank.copyWithCount(2)),
				"full stock cannot accept the original plus copy and both inputs stay intact");
			var filtered = new SimpleContainer(source.copy(), blank.copy(), ItemStack.EMPTY) {
				@Override public boolean canPlaceItem(int slot, ItemStack stack) { return !exact.test(stack); }
			};
			check(!RecipeCrafting.canCraftPatternedBanner(ctx, filtered, source, 2)
				&& !RecipeCrafting.craftPatternedBanner(ctx, filtered, table, source, 2)
				&& ItemStack.matches(filtered.getItem(0), source) && ItemStack.matches(filtered.getItem(1), blank),
				"read-only preflight respects the same container slot restrictions as the actual transaction");
		} finally {
			level.setBlock(table, before, 2);
		}
		return 7;
	}

	private static int sweepAllCraftingRecipes(ServerLevel level) {
		List<ItemStack> candidates = new ArrayList<>();
		for (Item item : net.minecraft.core.registries.BuiltInRegistries.ITEM) {
			if (item != Items.AIR) candidates.add(new ItemStack(item));
		}
		int swept = 0, skippedNoItem = 0, skippedUnplaceable = 0, special = 0, specialFailed = 0, withRemainder = 0;
		List<String> failures = new ArrayList<>();
		for (var holder : level.recipeAccess().getRecipes()) {
			if (!(holder.value() instanceof CraftingRecipe recipe)) continue;
			boolean plain = RecipeCrafting.preview(recipe) != null;
			var placement = recipe.placementInfo();
			var required = placement.ingredients();
			if (placement.isImpossibleToPlace() || required.isEmpty() || required.size() > 9) {
				skippedUnplaceable++;
				continue;
			}
			SimpleContainer stock = new SimpleContainer(54);
			boolean complete = true;
			for (var ingredient : required) {
				ItemStack pick = null;
				for (ItemStack candidate : candidates) {
					if (ingredient.test(candidate)) { pick = candidate; break; }
				}
				if (pick == null) { complete = false; break; }
				stock.addItem(pick.copyWithCount(1));
			}
			if (!complete) { skippedNoItem++; continue; }
			var input = RecipeCrafting.inputFor(recipe, stock, level);
			ItemStack result = null;
			boolean ok = false;
			try {
				ok = input != null && recipe.matches(input, level) && !(result = recipe.assemble(input)).isEmpty()
					&& recipe.getRemainingItems(input) != null;
			} catch (RuntimeException ignored) {
				ok = false;
			}
			if (plain) {
				swept++;
				if (ok && recipe.getRemainingItems(input).stream().anyMatch(stack -> !stack.isEmpty())) withRemainder++;
				if (!ok) failures.add(holder.id().identifier().toString());
			} else {
				special++;
				if (!ok) specialFailed++;
			}
		}
		System.out.println("CRAFT RECIPE SWEEP plain=" + swept + " special=" + special + " specialUnmatched=" + specialFailed
			+ " noItemForIngredient=" + skippedNoItem + " unplaceable=" + skippedUnplaceable + " withLeftoverContainers=" + withRemainder
			+ " failures=" + failures);
		check(swept >= 800 && failures.isEmpty(),
			"every loaded shaped/shapeless crafting recipe (" + swept + " swept) is placeable from real items; failures=" + failures);
		check(withRemainder >= 3, "the sweep found recipes with leftover containers (" + withRemainder + ")");
		return 2;
	}

	private static final class MeasuredChest extends SimpleContainer {
		private final int[] reads;
		MeasuredChest(int size, int[] reads) { super(size); this.reads = reads; }
		@Override public int getContainerSize() { if (reads != null) reads[0]++; return super.getContainerSize(); }
		@Override public ItemStack getItem(int slot) { if (reads != null) reads[1]++; return super.getItem(slot); }
	}

	private static int sparseAssignment() {
		var first = new ItemStack(Items.OAK_PLANKS);
		var second = new ItemStack(Items.SPRUCE_PLANKS);
		var last = new ItemStack(Items.BIRCH_PLANKS, 2);
		first.set(DataComponents.CUSTOM_NAME, Component.literal("first"));
		second.set(DataComponents.CUSTOM_NAME, Component.literal("second"));
		last.set(DataComponents.CUSTOM_NAME, Component.literal("last"));
		int[] reads = {0, 0};
		var stock = new MeasuredChest(864, reads);
		stock.setItem(63, first);
		stock.setItem(64, second);
		stock.setItem(863, last);
		java.util.Arrays.fill(reads, 0);
		var sparse = RecipeCrafting.ContainerIndex.snapshot(stock, true);
		check(sparse.size() == 864 && sparse.getItem(0) == ItemStack.EMPTY
			&& sparse.scanSize() == 3 && sparse.scanSlot(0) == 63 && sparse.scanSlot(1) == 64
			&& sparse.scanSlot(2) == 863 && reads[0] == 1 && reads[1] == 864,
			"sparse matcher visits only three ascending logical slots, preserving raw slots and one container walk");
		var dense = RecipeCrafting.ContainerIndex.snapshot(stock);
		check(dense.scanSize() == 864 && dense.scanSlot(63) == 63,
			"the unspecialized snapshot still visits all slots for single-ingredient and control scans");
		var full = new SimpleContainer(4);
		full.setItem(0, first);
		full.setItem(1, second);
		var half = RecipeCrafting.ContainerIndex.snapshot(full, true);
		full.setItem(2, last);
		var almostFull = RecipeCrafting.ContainerIndex.snapshot(full, true);
		check(half.scanSize() == 2 && almostFull.scanSize() == 4,
			"exactly half-empty stock enables sparse scanning; denser stock keeps the dense scan");

		// Equal matching-slot counts keep recipe order: trying oak for A first
		// starves the second B, so the exact search must backtrack to birch.
		var a = Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS);
		var b = Ingredient.of(Items.OAK_PLANKS, Items.SPRUCE_PLANKS);
		var needs = List.of(a, b, b);
		var expected = List.of(last.copyWithCount(1), first.copyWithCount(1), second.copyWithCount(1));
		check(sparse.matchingStacks(a) == 2 && sparse.matchingStacks(b) == 2
			&& sameAssignment(expected, RecipeCrafting.assign(sparse, needs))
			&& sameAssignment(expected, RecipeCrafting.assign(dense, needs))
			&& sameAssignment(expected, RecipeCrafting.assign(almostFull, needs)),
			"equal-priority overlapping ingredients backtrack with exact named stacks in the original recipe order");

		var wrongName = last.copy();
		wrongName.set(DataComponents.CUSTOM_NAME, Component.literal("wrong component"));
		stock.setItem(62, wrongName);
		var named = net.fabricmc.fabric.api.recipe.v1.ingredient.DefaultCustomIngredients.components(last);
		var two = List.of(named, named);
		var three = List.of(named, named, named);
		var exact = RecipeCrafting.ContainerIndex.snapshot(stock, true);
		var exactExpected = List.of(last.copyWithCount(1), last.copyWithCount(1));
		check(exact.matchingStacks(named) == 1
			&& sameAssignment(exactExpected, RecipeCrafting.assign(exact, two))
			&& sameAssignment(exactExpected, RecipeCrafting.assign(RecipeCrafting.ContainerIndex.snapshot(stock), two))
			&& RecipeCrafting.assign(exact, three) == null,
			"custom component predicate rejects the earlier same item and preserves the exact stack count limit");

		var alias = new SimpleContainer(27);
		alias.setItem(26, first);
		var repeated = RecipeCrafting.ContainerIndex.snapshot(new net.minecraft.world.CompoundContainer(alias, alias), true);
		check(repeated.scanSize() == 2 && repeated.scanSlot(0) == 26 && repeated.scanSlot(1) == 53
			&& repeated.getItem(26) == repeated.getItem(53)
			&& sameAssignment(List.of(first.copyWithCount(1), first.copyWithCount(1)),
				RecipeCrafting.assign(repeated, List.of(Ingredient.of(Items.OAK_PLANKS), Ingredient.of(Items.OAK_PLANKS)))),
			"sparse matching preserves separate logical reservations for repeated stock leaves");
		return 6;
	}

	private static boolean sameAssignment(List<ItemStack> expected, List<ItemStack> actual) {
		if (actual == null || actual.size() != expected.size()) return false;
		for (int pos = 0; pos < expected.size(); pos++) {
			if (!ItemStack.matches(expected.get(pos), actual.get(pos))) return false;
		}
		return true;
	}

	private static int nestedWarehouseReadiness(ServerLevel level) {
		int[] reads = {0, 0};
		var leaves = new ArrayList<MeasuredChest>();
		for (int i = 0; i < 32; i++) {
			var leaf = new MeasuredChest(27, reads);
			leaf.setItem(i % 27, new ItemStack(i % 2 == 0 ? Items.OAK_PLANKS : Items.SPRUCE_PLANKS, 4));
			leaves.add(leaf);
		}
		Container combined = leaves.getFirst();
		for (int i = 1; i < leaves.size(); i++) combined = new net.minecraft.world.CompoundContainer(combined, leaves.get(i));
		java.util.Arrays.fill(reads, 0);
		var old = recursiveSnapshot(combined);
		int oldSizeCalls = reads[0], oldSlots = reads[1];
		java.util.Arrays.fill(reads, 0);
		var fresh = RecipeCrafting.ContainerIndex.snapshot(combined);
		check(sameSlots(old, fresh) && reads[0] == 32 && reads[1] == 864 && oldSizeCalls > reads[0] && oldSlots == 864,
			"deep warehouse reads each leaf size and every slot once with exact reference order and empty slots");
		int newSizeCalls = reads[0], newSlots = reads[1];

		var unusual = new net.minecraft.world.CompoundContainer(leaves.get(2), leaves.get(3)) {
			@Override public int getContainerSize() { return 1; }
			@Override public ItemStack getItem(int slot) { return slot == 0 ? leaves.get(3).getItem(3) : ItemStack.EMPTY; }
		};
		Container mixed = new net.minecraft.world.CompoundContainer(leaves.getFirst(),
			new net.minecraft.world.CompoundContainer(new SimpleContainer(0),
				new net.minecraft.world.CompoundContainer(unusual, leaves.getFirst())));
		check(sameSlots(recursiveSnapshot(mixed), RecipeCrafting.ContainerIndex.snapshot(mixed)),
			"a right-deep tree, empty branches, repeated leaves and custom opaque slot layouts keep exact vanilla occurrence order");

		var opaque = new SimpleContainer(old.length);
		for (int slot = 0; slot < old.length; slot++) opaque.setItem(slot, old[slot].copy());
		var sticks = level.recipeAccess().getRecipes().stream()
			.filter(entry -> entry.id().identifier().toString().equals("minecraft:stick"))
			.map(entry -> (CraftingRecipe) entry.value()).findFirst().orElseThrow();
		var oldInput = RecipeCrafting.inputFor(sticks, opaque, level);
		var newInput = RecipeCrafting.inputFor(sticks, combined, level);
		check(oldInput != null && newInput != null && oldInput.width() == newInput.width()
			&& oldInput.height() == newInput.height() && oldInput.items().size() == newInput.items().size()
			&& java.util.stream.IntStream.range(0, oldInput.size()).allMatch(i -> ItemStack.matches(oldInput.getItem(i), newInput.getItem(i)))
			&& ItemStack.matches(sticks.assemble(oldInput), sticks.assemble(newInput)),
			"the loaded recipe retains identical geometry and exact selected ingredient stacks");
		leaves.getFirst().setItem(0, new ItemStack(Items.BIRCH_PLANKS, 7));
		check(RecipeCrafting.ContainerIndex.snapshot(combined).getItem(0).is(Items.BIRCH_PLANKS)
			&& fresh.getItem(0).is(Items.OAK_PLANKS), "a new snapshot observes replacement and no index leaks across stock changes");

		long[] oldTimes = new long[7], newTimes = new long[7];
		final int repeats = 20;
		timedSnapshot(combined, repeats, false);
		timedSnapshot(combined, repeats, true);
		for (int i = 0; i < oldTimes.length; i++) {
			if ((i & 1) == 0) {
				oldTimes[i] = timedSnapshot(combined, repeats, false);
				newTimes[i] = timedSnapshot(combined, repeats, true);
			} else {
				newTimes[i] = timedSnapshot(combined, repeats, true);
				oldTimes[i] = timedSnapshot(combined, repeats, false);
			}
		}
		java.util.Arrays.sort(oldTimes);
		java.util.Arrays.sort(newTimes);
		System.out.printf(java.util.Locale.ROOT,
			"VP_RECIPE_WAREHOUSE_PERF leaves=32 slots=864 sizeCalls=%d->%d stackCalls=%d->%d baselineNs=%.1f optimizedNs=%.1f%n",
			oldSizeCalls, newSizeCalls, oldSlots, newSlots, oldTimes[3] / (double) repeats, newTimes[3] / (double) repeats);
		return 4;
	}

	private static long timedSnapshot(Container combined, int repeats, boolean optimized) {
		long start = System.nanoTime();
		int count = 0;
		for (int i = 0; i < repeats; i++) count += optimized
			? RecipeCrafting.ContainerIndex.snapshot(combined).size() : recursiveSnapshot(combined).length;
		long time = System.nanoTime() - start;
		check(count == 864 * repeats, "the timing runs traverse identical slot counts");
		return time;
	}

	private static ItemStack[] recursiveSnapshot(Container chest) {
		ItemStack[] stock = new ItemStack[chest.getContainerSize()];
		for (int slot = 0; slot < stock.length; slot++) {
			ItemStack stack = chest.getItem(slot);
			stock[slot] = stack.isEmpty() ? ItemStack.EMPTY : stack;
		}
		return stock;
	}

	private static boolean sameSlots(ItemStack[] baseline, RecipeCrafting.ContainerIndex snapshot) {
		if (baseline.length != snapshot.size()) return false;
		for (int i = 0; i < baseline.length; i++) if (baseline[i] != snapshot.getItem(i)) return false;
		return true;
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new IllegalStateException("CRAFT RECIPE CHECKS: " + message);
		System.out.println("CRAFT RECIPE PASS " + message);
	}
}
