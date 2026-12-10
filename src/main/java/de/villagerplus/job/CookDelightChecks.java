package de.villagerplus.job;

import de.villagerplus.VillagerPlus;
import de.villagerplus.build.Blueprints;
import de.villagerplus.dev.Checks090;
import de.villagerplus.village.Specials;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import it.unimi.dsi.fastutil.ints.IntList;
import vectorwing.farmersdelight.refabricated.inventory.ItemStackHandler;
import vectorwing.farmersdelight.refabricated.inventory.RecipeWrapper;

/** J02: cook turns actual communal pantry stock into loaded Delight meals at its kitchen stations. */
public final class CookDelightChecks {
	private CookDelightChecks() { }

	public static int run(ServerLevel level, BlockPos at) {
		BlockPos granary = at.north(14), kitchen = granary.east();
		BlockPos stationSite = kitchen.offset(-2, 0, -2);
		Map<BlockPos, Cell> before = new LinkedHashMap<>();
		for (BlockPos pos : new BlockPos[] { at.below(), at, at.above(), at.east(3).below(), at.east(3),
			granary.below(), granary, kitchen.below(), kitchen, kitchen.north() }) snapshot(level, before, pos);
		var potId = Identifier.parse("farmersdelight:cooking_pot");
		var boardId = Identifier.parse("farmersdelight:cutting_board");
		Block potBlock = BuiltInRegistries.BLOCK.getOptional(potId).orElse(null);
		Block boardBlock = BuiltInRegistries.BLOCK.getOptional(boardId).orElse(null);
		Villager cook = null;
		int checks = 0;
		try {
			prepareStationPad(level, before, kitchen, kitchen, kitchen.north());
			level.setBlock(at.below(), Blocks.STONE.defaultBlockState(), 3);
			level.setBlock(at.above(), Blocks.AIR.defaultBlockState(), 3);
			var ref = Checks090.fixtureForEquipment(level, at);
			level.setBlock(granary.below(), Blocks.STONE.defaultBlockState(), 3);
			level.setBlock(kitchen.below(), Blocks.STONE.defaultBlockState(), 3);
			if (potBlock != null) level.setBlock(kitchen, potBlock.defaultBlockState(), 3);
			else level.setBlock(kitchen, Blocks.FURNACE.defaultBlockState(), 3);
			if (boardBlock != null) level.setBlock(kitchen.north(), boardBlock.defaultBlockState(), 3);
			Specials.set(ref, Blueprints.GRANARY, granary);
			Specials.set(ref, Blueprints.KITCHEN, kitchen);
			level.setBlock(granary, Blocks.CHEST.defaultBlockState(), 3);
			Container pantry = (Container) level.getBlockEntity(granary);
			if (pantry == null) throw new IllegalStateException("granary chest did not create a container");
			pantry.clearContent();
			pantry.setItem(0, new ItemStack(Items.WHEAT, 9));
			Container communal = ref.chest(level);
			if (communal == null) throw new IllegalStateException("village communal chest did not create a container");
			communal.clearContent();
			communal.setItem(0, new ItemStack(Blocks.CRAFTING_TABLE));
			communal.setItem(1, new ItemStack(Blocks.FURNACE));
			// Keep the villager within Workstation.ensure's interaction reach of the first supported kitchen site,
			// so this single check observes the placed block instead of JobUtil's transient WALK_TARGET.
			cook = EntityTypes.VILLAGER.spawn(level, stationSite.east(), EntitySpawnReason.COMMAND);
			if (cook == null) throw new IllegalStateException("cook villager did not spawn");
			cook.addTag("vp090_fixture"); cook.setNoAi(true); cook.setInvulnerable(true);
			check(net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("chefsdelight"),
				"Chef's Delight addon is loaded in the dev pack"); checks++;
			check(potBlock != null, "Farmer's Delight cooking pot is installed in the dev pack"); checks++;
			check(boardBlock != null, "Farmer's Delight cutting board is installed in the dev pack"); checks++;
			var chefPotRecipeIds = level.recipeAccess().getRecipes().stream()
				.filter(holder -> holder.id().toString().startsWith("chefsdelight:"))
				.filter(holder -> holder.value() instanceof vectorwing.farmersdelight.common.crafting.CookingPotRecipe)
				.map(holder -> holder.id().toString()).toList();
			System.out.println("COOK DELIGHT INFO Chef's Delight loaded cooking-pot recipe IDs=" + chefPotRecipeIds);
			if (chefPotRecipeIds.isEmpty()) System.out.println("COOK DELIGHT INFO Chef's Delight has no cooking-pot recipes in this installed pack; no Chef's pot compatibility is claimed");
			var mem = cook.getAttachedOrCreate(VillagerPlus.MEMORY);
			var st = JobManager.state(cook);
			Ctx ctx = new Ctx(level, cook, st, mem, ref, level.getGameTime() + 100);
			CookJob job = new CookJob();
			check(job.primary(ctx) || job.secondary(new Ctx(level, cook, st, mem, ref, level.getGameTime() + 200)),
				"cook job progresses using granary stores and a real Delight or furnace workstation"); checks++;
			BlockPos placedStation = placedKitchenWorkstation(level, kitchen);
			check(placedStation != null && placedStation.distSqr(kitchen) >= 4 && placedStation.distSqr(kitchen) <= 32
				&& level.getBlockState(placedStation.below()).is(Blocks.STONE) && level.getBlockState(placedStation.above()).isAir(),
				"missing kitchen workstation is placed on a supported site beside the registered kitchen"
					+ " [placed=" + (placedStation == null ? "none" : placedStation.toShortString()) + "]"); checks++;
			check(JobUtil.count(pantry, s -> s.is(Items.WHEAT)) < 9 || JobUtil.count(pantry, s -> s.is(Items.BREAD)) > 0
			|| placedStation != null,
			"cook consumes pantry wheat, crafts bread, or places a kitchen workstation"); checks++;
			if (potBlock != null) {
				var chefRecipe = level.recipeAccess().getRecipes().stream()
					.filter(holder -> holder.id().identifier().getNamespace().equals("chefsdelight"))
					.filter(holder -> holder.value() instanceof vectorwing.farmersdelight.common.crafting.CookingPotRecipe recipe
						&& Meals.isFood(recipe.result().create()))
					.map(holder -> (vectorwing.farmersdelight.common.crafting.CookingPotRecipe) holder.value())
					.findFirst().orElse(null);
				var potRecipe = chefRecipe;
				if (potRecipe == null) potRecipe = DelightKitchenCrafting.preparedPotRecipe(level,
					Identifier.parse("farmersdelight:cooking/vegetable_soup"), Meals::isPreparedFood);
				if (potRecipe == null) potRecipe = DelightKitchenCrafting.firstPreparedPotRecipe(level, Meals::isPreparedFood);
				String potRecipeId = recipeId(level, potRecipe);
				check(potRecipe != null, "a loaded Farmer's/compatible-addon cooking-pot recipe produces a recognized meal"); checks++;
				if (potRecipe != null) {
					pantry.clearContent();
					int seeded = DelightKitchenCrafting.seedIngredients(pantry, potRecipe);
					List<ItemStack> potInputs = nonEmpty(snapshot(pantry));
					List<ItemStack> expectedRemainders = new java.util.ArrayList<>();
					for (int i = 0; i < seeded; i++) {
						ItemStack ingredient = pantry.getItem(i).copyWithCount(1);
						var remainder = ingredient.getCraftingRemainder();
						if (remainder != null) {
							ItemStack stack = remainder.create();
							if (!stack.isEmpty()) expectedRemainders.add(stack);
						} else {
							var override = vectorwing.farmersdelight.common.block.entity.CookingPotBlockEntity.INGREDIENT_REMAINDER_OVERRIDES
								.get(ingredient.getItem());
							if (override != null) expectedRemainders.add(override.getDefaultInstance());
						}
					}
					ItemStack expected = assembleSeededPotRecipe(level, pantry, potRecipe);
					ItemStack vessel = DelightKitchenCrafting.servingContainer(potRecipe);
					if (!vessel.isEmpty()) {
						check(de.villagerplus.village.StockPolicy.depotAccepts(Blueprints.GRANARY, Items.BOWL)
							&& de.villagerplus.village.StockPolicy.depotAccepts(Blueprints.GRANARY, Items.GLASS_BOTTLE)
							&& !de.villagerplus.village.StockPolicy.depotAccepts(Blueprints.GRANARY, Items.STONE),
							"registered food pantries accept serving bowls and bottles but not arbitrary material"); checks++;
						BlockPos stand = kitchen.east(2);
						readyStand(level, before, stand);
						position(cook, stand);
						var noVessels = snapshot(pantry);
						var still = new JobState();
						int beforeJobs = mem.jobsDone;
						check(!DelightKitchenCrafting.cookFromPot(new Ctx(level, cook, still, mem, ref, level.getGameTime() + 490),
								pantry, kitchen, Meals::isFood, 24, potRecipe)
							&& still.target == null && sameContents(pantry, noVessels) && mem.jobsDone == beforeJobs,
							"loaded soup cannot create a filled serving or an empty vessel when the pantry has none"); checks++;
						pantry.setItem(seeded, vessel.copyWithCount(expected.getCount() + 1));
					}
					Map<BlockPos, Cell> enclosure = new LinkedHashMap<>();
					BlockPos sealedPot = kitchen.east(8).north(8);
					BlockPos near = sealedPot.west(2), far = sealedPot.west(6);
					boolean crafted;
					try {
						enclose(level, enclosure, sealedPot);
						level.setBlock(sealedPot, potBlock.defaultBlockState(), 2);
						readyStand(level, enclosure, near);
						readyStand(level, enclosure, far);
						List<ItemStack> unchanged = snapshot(pantry);
						List<ItemStack> cargo = snapshot(cook.getInventory());
						int jobsBefore = mem.jobsDone;
						long now = level.getGameTime() + 500;
						position(cook, near);
						check(seeded > 0 && !expected.isEmpty() && cook.blockPosition().distSqr(sealedPot) == 4
							&& !DelightKitchenCrafting.cookFromPot(new Ctx(level, cook, new JobState(), mem, ref, now), pantry, sealedPot,
								Meals::isFood, 24, potRecipe) && sameContents(pantry, unchanged)
							&& sameContents(cook.getInventory(), cargo) && mem.jobsDone == jobsBefore,
							"valid loaded pot under three blocks away cannot cook through a solid wall"); checks++;
						position(cook, far);
						JobState blocked = new JobState();
						check(cook.blockPosition().distSqr(sealedPot) == 36
							&& !DelightKitchenCrafting.cookFromPot(new Ctx(level, cook, blocked, mem, ref, now + 1), pantry, sealedPot,
								Meals::isFood, 24, potRecipe) && blocked.target == null && sameContents(pantry, unchanged)
							&& sameContents(cook.getInventory(), cargo) && mem.jobsDone == jobsBefore,
							"a sealed loaded pot with real ingredients does not claim progress or a work target from afar"); checks++;
						var stations = DelightKitchenCrafting.findStations(level, kitchen, potBlock, boardBlock);
						check(stations.pots().contains(kitchen) && stations.pots().indexOf(sealedPot) >= 0
							&& stations.pots().indexOf(sealedPot) < stations.pots().indexOf(kitchen),
							"loaded kitchen discovery finds the sealed pot first and the usable alternative second"); checks++;
						BlockPos alternateStand = kitchen.east(2);
						readyStand(level, before, alternateStand);
						position(cook, alternateStand); // Controlled arrival; the test does not claim a native walk.
						crafted = DelightKitchenCrafting.cookAtPots(new Ctx(level, cook, st, mem, ref, now + 2), pantry,
							stations.pots(), Meals::isFood, 24, potRecipe);
						check(crafted && level.getBlockState(sealedPot.west()).is(Blocks.STONE)
							&& mem.jobsDone == jobsBefore + 1 && sameContents(cook.getInventory(), cargo),
							"usable alternate pot runs one recipe while the first pot stays sealed and carried cargo is unchanged"); checks++;
					} finally {
						restore(level, enclosure);
					}
					BlockPos potStand = kitchen.east(2);
					readyStand(level, before, potStand);
					position(cook, potStand);
					check(seeded > 0 && crafted, "villager runs a loaded Farmer's or Chef's Delight cooking-pot recipe at the built kitchen station"
						+ " [recipe=" + potRecipeId + ", inputs=" + describe(potInputs)
						+ ", consumed=one-per-ingredient, seeded=" + seeded
						+ ", crafted=" + crafted + ", pantry=" + java.util.stream.IntStream.range(0, pantry.getContainerSize())
							.mapToObj(pantry::getItem).filter(stack -> !stack.isEmpty()).toList() + "]"); checks++;
					check(JobUtil.count(pantry, stack -> ItemStack.isSameItemSameComponents(stack, expected)) == expected.getCount(),
						"cooking-pot output is committed to the village pantry as the exact recipe result"
							+ " [recipe=" + potRecipeId + ", output=" + describe(List.of(expected))
							+ ", remainders=" + describe(expectedRemainders) + "]"); checks++;
					boolean potRemaindersAccounted = expectedRemainders.stream().allMatch(expectedRemainder ->
						JobUtil.count(pantry, present -> ItemStack.isSameItemSameComponents(present, expectedRemainder)) >= expectedRemainder.getCount());
					check(potRemaindersAccounted, "cooking-pot ingredient remainders are returned to the pantry"); checks++;
					if (!vessel.isEmpty()) {
						int returnedVessels = expectedRemainders.stream().filter(item -> ItemStack.isSameItemSameComponents(item, vessel))
							.mapToInt(ItemStack::getCount).sum();
						check(JobUtil.count(pantry, item -> ItemStack.isSameItemSameComponents(item, vessel)) == 1 + returnedVessels,
							"one empty vessel is spent per finished serving; spare vessels and any actual ingredient remainders remain"); checks++;
					}
					boolean potInputsAccounted = potInputs.stream().allMatch(input -> {
						int expectedRemainderCount = expectedRemainders.stream()
							.filter(remainder -> ItemStack.isSameItemSameComponents(input, remainder))
							.mapToInt(ItemStack::getCount).sum();
						int spareVessel = ItemStack.isSameItemSameComponents(input, vessel) ? 1 : 0;
						return JobUtil.count(pantry, present -> ItemStack.isSameItemSameComponents(present, input)) == expectedRemainderCount + spareVessel;
					});
					check(potInputsAccounted, "each real pantry ingredient is consumed once, with only declared remainders returned"
						+ " [recipe=" + potRecipeId + ", consumed=" + describe(potInputs)
						+ ", returned=" + describe(expectedRemainders) + "]"); checks++;

					pantry.clearContent();
					int cappedSeeded = DelightKitchenCrafting.seedIngredients(pantry, potRecipe);
					if (!vessel.isEmpty()) pantry.setItem(cappedSeeded, vessel.copyWithCount(expected.getCount()));
					List<ItemStack> beforeCap = snapshot(pantry);
					boolean capRejected = cappedSeeded > 0 && !DelightKitchenCrafting.cookFromPot(
						new Ctx(level, cook, st, mem, ref, level.getGameTime() + 600), pantry, kitchen,
						Meals::isFood, 0, potRecipe);
					check(capRejected && sameContents(pantry, beforeCap),
						"output-cap rejection leaves every cooking ingredient in the pantry unchanged [recipe=" + potRecipeId + "]"); checks++;

					pantry.clearContent();
					int fullSeeded = DelightKitchenCrafting.seedIngredients(pantry, potRecipe);
					boolean inputsCanStayInFullSlots = fullSeeded > 0;
					for (int i = 0; i < fullSeeded; i++) {
						ItemStack ingredient = pantry.getItem(i);
						if (ingredient.getMaxStackSize() <= 1) inputsCanStayInFullSlots = false;
						pantry.setItem(i, ingredient.copyWithCount(ingredient.getMaxStackSize()));
					}
					if (!vessel.isEmpty()) {
						if (vessel.getMaxStackSize() <= expected.getCount()) inputsCanStayInFullSlots = false;
						pantry.setItem(fullSeeded, vessel.copyWithCount(vessel.getMaxStackSize()));
					}
					fillEmptySlots(pantry);
					List<ItemStack> beforeFullPantry = snapshot(pantry);
					boolean noOutputSlot = inputsCanStayInFullSlots && isFull(pantry)
						&& !DelightKitchenCrafting.cookFromPot(
							new Ctx(level, cook, st, mem, ref, level.getGameTime() + 700), pantry, kitchen,
							Meals::isFood, Integer.MAX_VALUE, potRecipe);
					check(noOutputSlot && sameContents(pantry, beforeFullPantry),
						"full pantry with no compatible output slot keeps all inputs unchanged [recipe=" + potRecipeId
							+ ", material=" + describe(nonEmpty(beforeFullPantry)) + "]"); checks++;
				}
			}
			if (boardBlock != null) {
				var boardRecipe = DelightKitchenCrafting.firstGuaranteedPotPrepRecipe(level);
				check(boardRecipe != null, "loaded cutting-board recipe has a guaranteed result used by a loaded cooking-pot recipe"); checks++;
				if (boardRecipe != null) {
					String boardRecipeId = recipeId(level, boardRecipe);
					pantry.clearContent();
					int seeded = DelightKitchenCrafting.seedCuttingIngredients(pantry, boardRecipe);
					ItemStack inputBefore = pantry.getItem(0).copy();
					ItemStack toolBefore = pantry.getItem(1).copy();
					int oldToolDamage = toolBefore.getDamageValue();
					long seed = 741258963L;
					var expectedResults = boardRecipe.rollResults(RandomSource.create(seed), 1);
					BlockPos board = kitchen.north(), boardStand = board.east(2);
					BlockPos sealedBoard = kitchen.east(8).north(8), outside = sealedBoard.east(2);
					Map<BlockPos, Cell> enclosure = new LinkedHashMap<>();
					boolean prepared;
					try {
						enclose(level, enclosure, sealedBoard);
						level.setBlock(sealedBoard, boardBlock.defaultBlockState(), 2);
						readyStand(level, enclosure, outside);
						position(cook, outside);
						List<ItemStack> unchanged = snapshot(pantry);
						int jobsBefore = mem.jobsDone;
						check(seeded == 2 && !DelightKitchenCrafting.prepareOnBoard(
							new Ctx(level, cook, new JobState(), mem, ref, level.getGameTime() + 795), pantry, sealedBoard, 64,
							RandomSource.create(seed), boardRecipe) && sameContents(pantry, unchanged) && mem.jobsDone == jobsBefore,
							"sealed cutting board accepts no input or tool wear from a nearby worker through its wall"); checks++;
						var stations = DelightKitchenCrafting.findStations(level, kitchen, potBlock, boardBlock);
						check(stations.boards().contains(board) && stations.boards().indexOf(sealedBoard) >= 0
							&& stations.boards().indexOf(sealedBoard) < stations.boards().indexOf(board),
							"loaded kitchen discovery sees both real boards, with the sealed board first"); checks++;
						readyStand(level, before, boardStand);
						position(cook, boardStand);
						prepared = DelightKitchenCrafting.prepareAtBoards(
							new Ctx(level, cook, st, mem, ref, level.getGameTime() + 800), pantry, stations.boards(), 64,
							RandomSource.create(seed), boardRecipe);
					} finally {
						restore(level, enclosure);
					}
					check(seeded == 2 && prepared, "villager prepares the selected loaded recipe at the real cutting-board station"
						+ " [recipe=" + boardRecipeId + ", input=" + describe(List.of(inputBefore))
						+ ", output=" + describe(expectedResults) + "]"); checks++;
					check(JobUtil.count(pantry, stack -> ItemStack.isSameItemSameComponents(stack, inputBefore)) == 0,
						"cutting-board input is consumed exactly once"); checks++;
					boolean resultsAccounted = expectedResults.stream().allMatch(expected ->
						JobUtil.count(pantry, present -> ItemStack.isSameItemSameComponents(present, expected)) >= expected.getCount());
					check(resultsAccounted, "cutting-board recipe results are stored with their exact item counts"); checks++;
					int expectedDamage = oldToolDamage + 1;
					ItemStack returnedTool = ItemStack.EMPTY;
					for (int i = 0; i < pantry.getContainerSize(); i++) {
						ItemStack candidate = pantry.getItem(i);
						if (!candidate.isEmpty() && candidate.is(toolBefore.getItem())) { returnedTool = candidate; break; }
					}
					boolean toolAccounted = expectedDamage < toolBefore.getMaxDamage()
						? !returnedTool.isEmpty() && returnedTool.getCount() == toolBefore.getCount() && returnedTool.getDamageValue() == expectedDamage
						: returnedTool.isEmpty();
					check(toolAccounted, "cutting tool returns with one durability consumed or is removed when it breaks"); checks++;

					pantry.clearContent();
					int fullBoardSeeded = DelightKitchenCrafting.seedCuttingIngredients(pantry, boardRecipe);
					ItemStack stockedInput = pantry.getItem(0);
					if (stockedInput.getMaxStackSize() > 1) {
						pantry.setItem(0, stockedInput.copyWithCount(stockedInput.getMaxStackSize()));
					}
					fillEmptySlots(pantry);
					List<ItemStack> beforeFullBoard = snapshot(pantry);
					boolean boardNoOutputSlot = fullBoardSeeded == 2 && stockedInput.getMaxStackSize() > 1
						&& isFull(pantry) && !DelightKitchenCrafting.prepareOnBoard(
							new Ctx(level, cook, st, mem, ref, level.getGameTime() + 900), pantry, kitchen.north(),
							Integer.MAX_VALUE, RandomSource.create(seed), boardRecipe);
					check(boardNoOutputSlot && sameContents(pantry, beforeFullBoard),
						"full pantry with no cutting-board output slot preserves the ingredient and tool [recipe=" + boardRecipeId
							+ ", material=" + describe(nonEmpty(beforeFullBoard)) + "]"); checks++;
				}
			}
			if (potBlock != null) checks += servingVesselTransfer(level, before, ref, cook, pantry, granary, kitchen);
			return checks;
		} finally {
			if (cook != null) cook.discard();
			restore(level, before);
		}
	}

	private static int servingVesselTransfer(ServerLevel level, Map<BlockPos, Cell> before,
			de.villagerplus.village.VillageRef ref, Villager cook, Container pantry, BlockPos granary, BlockPos kitchen) {
		var recipe = DelightKitchenCrafting.preparedPotRecipe(level,
			Identifier.parse("farmersdelight:cooking/vegetable_soup"), Meals::isFood);
		check(recipe != null, "specific loaded vegetable soup is available for a vessel request");
		int checks = 1;
		BlockPos sourcePos = ref.chestPos(level);
		var source = ref.chest(level);
		var sourceStand = sourcePos.east(2);
		var pantryStand = granary.west(2);
		var potStand = kitchen.east(2);
		var secondaryPos = granary.north(3);
		var privatePos = sourcePos.east(9);
		for (BlockPos pos : List.of(secondaryPos, privatePos)) {
			snapshot(level, before, pos);
			level.setBlock(pos, Blocks.BARREL.defaultBlockState(), 3);
		}
		var secondary = (Container) level.getBlockEntity(secondaryPos);
		var privateChest = (net.minecraft.world.level.block.entity.BarrelBlockEntity) level.getBlockEntity(privatePos);
		privateChest.setAttached(VillagerPlus.OWNER, java.util.UUID.randomUUID());
		privateChest.setItem(0, new ItemStack(Items.BOWL, 7));
		ref.data().extra.lagerChests.add(privatePos);
		try {
			secondary.setItem(0, new ItemStack(Items.BOWL, 3));
			pantry.clearContent();
			DelightKitchenCrafting.seedIngredients(pantry, recipe);
			List<ItemStack> preservedIngredients = snapshot(pantry);
			var plan = new java.util.ArrayList<KitchenVessels.Need>();
			var state = new JobState();
			var memory = cook.getAttachedOrCreate(VillagerPlus.MEMORY);
			long now = level.getGameTime() + 1000;
			check(!DelightKitchenCrafting.cookAtPots(new Ctx(level, cook, state, memory, ref, now), pantry, List.of(kitchen),
				Meals::isFood, 24, recipe, need -> plan.add(new KitchenVessels.Need(granary, need.sample(), need.count())))
				&& plan.size() == 1 && plan.getFirst().count() == 1 && plan.getFirst().sample().is(Items.BOWL),
				"only an otherwise valid real recipe requests exactly its missing vessel and pantry"); checks++;
			source.clearContent();
			source.setItem(0, new ItemStack(Items.GLASS_BOTTLE, 3));
			source.setChanged();
			readyStand(level, before, sourceStand);
			position(cook, sourceStand);
			check(!KitchenVessels.resupply(new Ctx(level, cook, state, memory, ref, now + 1), plan)
				&& privateChest.getItem(0).getCount() == 7 && secondary.getItem(0).getCount() == 3,
				"private and other-pantry bowls cannot fulfill a vessel pickup"); checks++;
			source.setItem(1, new ItemStack(Items.BOWL, 2));
			source.setChanged();
			fillEmptySlots(pantry);
			var fullPantry = snapshot(pantry);
			check(!KitchenVessels.resupply(new Ctx(level, cook, state, memory, ref, now + 2), plan)
				&& source.getItem(1).getCount() == 2 && sameContents(pantry, fullPantry)
				&& JobUtil.count(cook.getInventory(), item -> item.is(Items.BOWL)) == 0,
				"no public withdrawal or spill for a pantry without space for the serving vessel"); checks++;
			for (int slot = 0; slot < preservedIngredients.size(); slot++) pantry.setItem(slot, preservedIngredients.get(slot).copy());
			pantry.setChanged();
			for (int x = 2; x <= 6; x++) readyStand(level, before, sourcePos.east(x));
			position(cook, sourcePos.east(6));
			check(KitchenVessels.resupply(new Ctx(level, cook, state, memory, ref, now + 2), plan)
				&& state.target != null && source.getItem(1).getCount() == 2 && sameContents(pantry, preservedIngredients)
				&& JobUtil.count(cook.getInventory(), item -> item.is(Items.BOWL)) == 0,
				"an active route to public stock is not permission to withdraw the bowl yet"); checks++;
			position(cook, sourceStand);
			check(KitchenVessels.resupply(new Ctx(level, cook, state, memory, ref, now + 2), plan)
				&& source.getItem(1).getCount() == 1 && source.getItem(0).getCount() == 3
				&& JobUtil.count(cook.getInventory(), item -> item.is(Items.BOWL)) == 1
				&& sameContents(pantry, preservedIngredients),
				"at the reachable public chest exactly one bowl moves into the cook's inventory, not straight into the pantry"); checks++;
			readyStand(level, before, pantryStand);
			position(cook, pantryStand);
			check(KitchenVessels.resupply(new Ctx(level, cook, state, memory, ref, now + 3), plan)
				&& JobUtil.count(cook.getInventory(), item -> item.is(Items.BOWL)) == 0
				&& JobUtil.count(pantry, item -> item.is(Items.BOWL)) == 1 && secondary.getItem(0).getCount() == 3,
				"the physical delivery stand deposits into the exact requested pantry only"); checks++;
			readyStand(level, before, potStand);
			position(cook, potStand);
			check(DelightKitchenCrafting.cookAtPots(new Ctx(level, cook, state, memory, ref, now + 4), pantry, List.of(kitchen),
				Meals::isFood, 24, recipe) && JobUtil.count(pantry, item -> ItemStack.isSameItemSameComponents(item, recipe.result().create())) == 1
				&& JobUtil.count(pantry, item -> item.is(Items.BOWL)) == 0 && privateChest.getItem(0).getCount() == 7,
				"only after visiting the pot does the delivered bowl pay for exactly one full serving"); checks++;
			return checks;
		} finally {
			ref.data().extra.lagerChests.remove(privatePos);
		}
	}

	private static void snapshot(ServerLevel level, Map<BlockPos, Cell> before, BlockPos pos) {
		BlockPos immutable = pos.immutable();
		if (before.containsKey(immutable)) return;
		level.getChunkAt(immutable);
		BlockState state = level.getBlockState(immutable);
		BlockEntity entity = level.getBlockEntity(immutable);
		before.put(immutable, new Cell(state, entity == null ? null : entity.saveWithFullMetadata(level.registryAccess())));
	}

	private static void enclose(ServerLevel level, Map<BlockPos, Cell> before, BlockPos station) {
		for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) for (int dy = -1; dy <= 2; dy++) {
			if (dx == 0 && dz == 0 && dy == 1) continue;
			BlockPos pos = station.offset(dx, dy, dz);
			snapshot(level, before, pos);
			level.setBlock(pos, (dx == 0 && dz == 0 && dy == 0 ? Blocks.AIR : Blocks.STONE).defaultBlockState(), 2);
		}
	}

	private static void readyStand(ServerLevel level, Map<BlockPos, Cell> before, BlockPos stand) {
		for (int dy = -1; dy <= 1; dy++) {
			BlockPos pos = stand.above(dy);
			snapshot(level, before, pos);
			level.setBlock(pos, (dy < 0 ? Blocks.STONE : Blocks.AIR).defaultBlockState(), 2);
		}
	}

	private static void position(Villager worker, BlockPos feet) {
		worker.setPos(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5);
		worker.setOnGround(true);
	}

	private static void prepareStationPad(ServerLevel level, Map<BlockPos, Cell> before, BlockPos kitchen,
			BlockPos keepA, BlockPos keepB) {
		for (int dx = -4; dx <= 4; dx++) for (int dz = -4; dz <= 4; dz++) {
			BlockPos pos = kitchen.offset(dx, 0, dz);
			snapshot(level, before, pos.below());
			snapshot(level, before, pos);
			snapshot(level, before, pos.above());
			level.setBlock(pos.below(), Blocks.STONE.defaultBlockState(), 2);
			if (!pos.equals(keepA) && !pos.equals(keepB)) level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
			level.setBlock(pos.above(), Blocks.AIR.defaultBlockState(), 2);
		}
	}

	private static BlockPos placedKitchenWorkstation(ServerLevel level, BlockPos kitchen) {
		for (BlockPos pos : BlockPos.betweenClosed(kitchen.offset(-4, 0, -4), kitchen.offset(4, 0, 4))) {
			double distance = pos.distSqr(kitchen);
			if (distance < 4 || distance > 32) continue;
			if (!level.getBlockState(pos).is(Blocks.CRAFTING_TABLE) && !level.getBlockState(pos).is(Blocks.FURNACE)) continue;
			if (!level.getBlockState(pos.below()).is(Blocks.STONE) || !level.getBlockState(pos.above()).isAir()) continue;
			return pos.immutable();
		}
		return null;
	}

	private static void restore(ServerLevel level, Map<BlockPos, Cell> before) {
		for (BlockPos pos : before.keySet()) level.removeBlockEntity(pos);
		before.forEach((pos, cell) -> level.setBlock(pos, cell.state(), 3));
		before.forEach((pos, cell) -> {
			if (cell.nbt() == null) return;
			BlockEntity entity = BlockEntity.loadStatic(pos, cell.state(), cell.nbt().copy(), level.registryAccess());
			if (entity != null) level.setBlockEntity(entity);
		});
	}

	private record Cell(BlockState state, CompoundTag nbt) { }

	private static void check(boolean ok, String message) {
		if (!ok) throw new IllegalStateException("Cook delight: " + message);
		System.out.println("COOK DELIGHT PASS " + message);
	}

	private static String recipeId(ServerLevel level, Object recipe) {
		if (recipe == null) return "missing";
		return level.recipeAccess().getRecipes().stream().filter(holder -> holder.value() == recipe)
			.map(holder -> holder.id().toString()).findFirst().orElse("unknown");
	}

	private static ItemStack assembleSeededPotRecipe(ServerLevel level, Container pantry,
			vectorwing.farmersdelight.common.crafting.CookingPotRecipe recipe) {
		ItemStackHandler handler = new ItemStackHandler(vectorwing.farmersdelight.common.crafting.CookingPotRecipe.INPUT_SLOTS) {
			@Override
			public IntList getInputSlotIndexes() {
				return IntList.of(0, 1, 2, 3, 4, 5);
			}
		};
		for (int slot = 0; slot < pantry.getContainerSize() && slot < 6; slot++) {
			if (!pantry.getItem(slot).isEmpty()) handler.setStackInSlot(slot, pantry.getItem(slot).copy());
		}
		RecipeWrapper input = new RecipeWrapper(handler);
		return recipe.matches(input, level) ? recipe.assemble(input) : ItemStack.EMPTY;
	}

	private static List<ItemStack> snapshot(Container pantry) {
		List<ItemStack> copy = new java.util.ArrayList<>(pantry.getContainerSize());
		for (int i = 0; i < pantry.getContainerSize(); i++) copy.add(pantry.getItem(i).copy());
		return copy;
	}

	private static List<ItemStack> nonEmpty(List<ItemStack> stacks) {
		return stacks.stream().filter(stack -> !stack.isEmpty()).toList();
	}

	private static boolean sameContents(Container pantry, List<ItemStack> expected) {
		if (pantry.getContainerSize() != expected.size()) return false;
		for (int i = 0; i < pantry.getContainerSize(); i++) {
			ItemStack current = pantry.getItem(i);
			ItemStack before = expected.get(i);
			if (current.isEmpty() != before.isEmpty()) return false;
			if (!current.isEmpty() && (!ItemStack.isSameItemSameComponents(current, before)
				|| current.getCount() != before.getCount())) return false;
		}
		return true;
	}

	private static void fillEmptySlots(Container pantry) {
		for (int i = 0; i < pantry.getContainerSize(); i++) {
			if (pantry.getItem(i).isEmpty()) pantry.setItem(i, new ItemStack(Items.STONE, 64));
		}
		pantry.setChanged();
	}

	private static boolean isFull(Container pantry) {
		for (int i = 0; i < pantry.getContainerSize(); i++) if (pantry.getItem(i).isEmpty()) return false;
		return true;
	}

	private static String describe(List<ItemStack> stacks) {
		return nonEmpty(stacks).stream()
			.map(stack -> BuiltInRegistries.ITEM.getKey(stack.getItem()) + "x" + stack.getCount()
				+ (stack.isDamageableItem() ? "(damage=" + stack.getDamageValue() + ")" : ""))
			.toList().toString();
	}
}
