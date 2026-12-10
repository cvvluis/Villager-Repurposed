package de.villagerplus.job;

import de.villagerplus.VillagerPlus;
import de.villagerplus.build.Blueprints;
import de.villagerplus.build.Builder;
import de.villagerplus.village.Lager;
import de.villagerplus.village.VillageData;
import de.villagerplus.village.VillageRef;
import net.fabricmc.fabric.api.recipe.v1.ingredient.DefaultCustomIngredients;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;

/** Development checks for real recipe inputs transferred only from a village's public registered storage. */
public final class WorkshopSupplyChecks {
	private WorkshopSupplyChecks() { }

	public static int run(ServerLevel level, VillageRef ref) throws Exception {
		BlockPos at = ref.bell();
		BlockPos publicPos = at.east(8);
		BlockPos privatePos = at.east(10);
		BlockPos lagerCenter = at.east(5);
		BlockPos communalPos = ref.chestPos(level);
		Container communal = ref.chest(level);
		if (communal == null || communalPos == null) throw new IllegalStateException("Workshop supply checks need a public village chest");
		List<BlockPos> fixtureCells = new ArrayList<>(List.of(publicPos, privatePos,
			publicPos.below(), privatePos.below(), lagerCenter.below()));
		for (BlockPos center : List.of(publicPos, communalPos)) for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
			fixtureCells.add(center.offset(dx, -1, dz));
			fixtureCells.add(center.offset(dx, 0, dz));
			fixtureCells.add(center.offset(dx, 1, dz));
		}
		MapCellSnapshot worldBefore = new MapCellSnapshot(level, fixtureCells);
		List<ItemStack> communalBefore = snapshot(communal);
		Optional<BlockPos> oldLager = ref.data().extra.lager;
		List<BlockPos> oldLagerChests = List.copyOf(ref.data().extra.lagerChests);
		List<String> oldWanted = List.copyOf(ref.data().wanted);
		String oldPlanType = ref.data().planType;
		Optional<BlockPos> oldPlanOrigin = ref.data().planOrigin;
		level.setBlock(lagerCenter.below(), Blocks.STONE.defaultBlockState(), 3);
		Villager worker = EntityTypes.VILLAGER.spawn(level, lagerCenter, EntitySpawnReason.COMMAND);
		if (worker == null) {
			worldBefore.restore(level);
			throw new IllegalStateException("Could not create workshop supply worker fixture");
		}
		worker.addTag("vp090_fixture");
		worker.setInvulnerable(true);
		worker.setNoAi(true);
		Ctx context = new Ctx(level, worker, JobManager.state(worker),
			worker.getAttachedOrCreate(VillagerPlus.MEMORY), ref, level.getGameTime());
		int passed = 0;
		try {
			passed += terminalReadGuards(level);
			level.setBlock(publicPos.below(), Blocks.STONE.defaultBlockState(), 3);
			level.setBlock(publicPos, Blocks.CHEST.defaultBlockState(), 3);
			Container publicLager = HopperBlockEntity.getContainerAt(level, publicPos);
			if (publicLager == null) throw new IllegalStateException("Could not create public warehouse chest fixture");
			ref.data().extra.lager = Optional.of(lagerCenter);
			ref.data().extra.lagerChests.clear();
			ref.data().extra.lagerChests.add(publicPos);
			ref.data().wanted.clear();
			ref.data().wanted.add("minecraft:crafting_table#1");
			communal.clearContent();
			publicLager.clearContent();
			publicLager.setItem(0, new ItemStack(Items.OAK_PLANKS, 4));
			check(Lager.publicContainerAt(level, publicPos) == publicLager
				&& fetchRecipeInputs(context, ref, communal, Items.CRAFTING_TABLE)
				&& JobUtil.count(communal, stack -> stack.is(Items.OAK_PLANKS)) == 4
				&& JobUtil.count(publicLager, stack -> stack.is(Items.OAK_PLANKS)) == 0,
				"recipe ingredients move as real items from a registered public warehouse into the communal chest");
			passed++;
			boolean crafted = RecipeCrafting.craft(context, communal, (stack) -> stack.is(Items.CRAFTING_TABLE), 1);
			check(crafted && JobUtil.count(communal, stack -> stack.is(Items.CRAFTING_TABLE)) == 1
				&& JobUtil.count(communal, stack -> stack.is(Items.OAK_PLANKS)) == 0,
				"the transferred recipe ingredients are consumed by the loaded crafting-table recipe");
			passed++;

			// Exercise the full active-plan workshop path: a setup table demanded by the plan may be
			// funded from real planks in a registered lager and then crafted into the communal chest.
			communal.clearContent();
			publicLager.clearContent();
			publicLager.setItem(0, new ItemStack(Items.OAK_PLANKS, 4));
			ref.data().planType = "granary";
			ref.data().planOrigin = Optional.of(at.east(20));
			ref.data().wanted.clear();
			ref.data().wanted.add("minecraft:crafting_table#1");
			for (BlockPos center : List.of(publicPos, communalPos)) for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
				BlockPos floor = center.offset(dx, -1, dz);
				level.setBlock(floor, Blocks.STONE.defaultBlockState(), 3);
				if (dx != 0 || dz != 0) {
					level.setBlock(floor.above(), Blocks.AIR.defaultBlockState(), 3);
					level.setBlock(floor.above(2), Blocks.AIR.defaultBlockState(), 3);
				}
			}
			BlockPos villageChest = communalPos;
			BlockPos stand = JobUtil.sharedStandSpot(context, villageChest, 3.0);
			var standPath = stand == null ? null : de.villagerplus.build.Builder.workPath(context, stand);
			check(stand != null && !stand.equals(villageChest)
				&& stand.distSqr(villageChest) <= 9.0
				&& standPath != null && standPath.canReach(),
				"recipe work selects a reachable adjacent stand instead of routing into the chest block (stand=" + stand
					+ ", route=" + (standPath == null ? "null" : standPath.canReach()) + ", worker=" + worker.blockPosition()
					+ ", chest=" + villageChest + ")");
			passed++;
			worker.setPos(stand.getX() + 0.5, stand.getY(), stand.getZ() + 0.5);
			JobManager.state(worker).forgetNoWork("workshop");
			boolean fetchedForPlan = Workshop.tick(context);
			JobManager.state(worker).forgetNoWork("workshop");
			boolean craftedForPlan = Workshop.tick(context);
			check(fetchedForPlan && craftedForPlan
				&& JobUtil.count(communal, stack -> stack.is(Items.CRAFTING_TABLE)) == 1
				&& JobUtil.count(publicLager, stack -> stack.is(Items.OAK_PLANKS)) == 0
				&& JobUtil.count(communal, stack -> stack.is(Items.OAK_PLANKS)) == 0,
				"an active plan's missing workbench is crafted through Workshop.tick from real registered-lager inputs");
			passed++;

			// Natural villages usually deliver logs before crafted planks. The prerequisite chain must turn that real
			// public input into planks, then into the table requested by the setup plan.
			communal.clearContent();
			publicLager.clearContent();
			communal.setItem(0, new ItemStack(Items.OAK_LOG, 2));
			JobManager.state(worker).forgetNoWork("workshop");
			boolean logChainBusy = false;
			for (int attempt = 0; attempt < 4; attempt++) {
				JobManager.state(worker).forgetNoWork("workshop");
				logChainBusy |= Workshop.tick(context);
				if (JobUtil.count(communal, stack -> stack.is(Items.CRAFTING_TABLE)) > 0) break;
			}
			check(logChainBusy && JobUtil.count(communal, stack -> stack.is(Items.CRAFTING_TABLE)) == 1
				&& JobUtil.count(communal, stack -> stack.is(Items.OAK_LOG)) == 0
				&& JobUtil.count(communal, stack -> stack.is(Items.OAK_PLANKS)) == 4,
				"an active setup plan converts delivered logs through real recipes into its missing workbench");
			passed++;

			// Stairs require planks, so a log-only Lager cannot satisfy the direct recipe-input
			// fetch. The bounded prerequisite fetch should bring the real logs into the communal
			// chest; subsequent Workshop ticks craft the loaded intermediate and requested stairs.
			communal.clearContent();
			publicLager.clearContent();
			publicLager.setItem(0, new ItemStack(Items.SPRUCE_LOG, 2));
			ref.data().wanted.clear();
			ref.data().wanted.add("minecraft:spruce_stairs#20");
			boolean stairsBusy = false;
			for (int attempt = 0; attempt < 8; attempt++) {
				JobManager.state(worker).forgetNoWork("workshop");
				stairsBusy |= Workshop.tick(context);
				if (JobUtil.count(communal, stack -> stack.is(Items.SPRUCE_STAIRS)) > 0) break;
			}
			check(stairsBusy && JobUtil.count(communal, stack -> stack.is(Items.SPRUCE_STAIRS)) > 0
				&& JobUtil.count(publicLager, stack -> stack.is(Items.SPRUCE_LOG)) == 0
				&& JobUtil.count(communal, stack -> stack.is(Items.SPRUCE_LOG)) == 0,
				"a real log-only public Lager funds the spruce stairs prerequisite chain");
			passed++;

			level.setBlock(privatePos.below(), Blocks.STONE.defaultBlockState(), 3);
			level.setBlock(privatePos, Blocks.CHEST.defaultBlockState(), 3);
			BlockEntity privateEntity = level.getBlockEntity(privatePos);
			Container privateLager = HopperBlockEntity.getContainerAt(level, privatePos);
			if (privateEntity == null || privateLager == null) throw new IllegalStateException("Could not create private warehouse fixture");
			privateEntity.setAttached(VillagerPlus.OWNER, worker.getUUID());
			ref.data().extra.lagerChests.clear();
			ref.data().extra.lagerChests.add(privatePos);
			communal.clearContent();
			publicLager.clearContent();
			for (int slot = 0; slot < privateLager.getContainerSize(); slot++) {
				privateLager.setItem(slot, new ItemStack(Items.OAK_PLANKS, 64));
			}
			check(Lager.containers(level, ref.data()).isEmpty()
				&& !fetchRecipeInputs(context, ref, communal, Items.CRAFTING_TABLE)
				&& JobUtil.count(privateLager, stack -> stack.is(Items.OAK_PLANKS)) == privateLager.getContainerSize() * 64
				&& JobUtil.count(communal, stack -> !stack.isEmpty()) == 0,
				"recipe input search ignores a full owner-marked private warehouse without changing either inventory");
			passed++;

			ref.data().extra.lagerChests.clear();
			ref.data().extra.lagerChests.add(publicPos);
			communal.clearContent();
			publicLager.clearContent();
			privateLager.clearContent();
			publicLager.setItem(0, new ItemStack(Items.OAK_PLANKS, 4));
			for (int slot = 0; slot < communal.getContainerSize(); slot++) communal.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
			List<ItemStack> fullBefore = snapshot(communal);
			check(!fetchRecipeInputs(context, ref, communal, Items.CRAFTING_TABLE)
				&& sameContents(communal, fullBefore)
				&& JobUtil.count(publicLager, stack -> stack.is(Items.OAK_PLANKS)) == 4,
				"a full communal chest rejects the complete ingredient transfer without loss at either source or destination");
			passed++;

			communal.clearContent();
			publicLager.clearContent();
			publicLager.setItem(0, new ItemStack(Items.OAK_PLANKS, 3));
			List<ItemStack> missingSourceBefore = snapshot(publicLager);
			List<ItemStack> emptyCommunalBefore = snapshot(communal);
			check(!fetchRecipeInputs(context, ref, communal, Items.CRAFTING_TABLE)
				&& sameContents(communal, emptyCommunalBefore)
				&& sameContents(publicLager, missingSourceBefore),
				"incomplete recipe inputs stay untouched when the public warehouse cannot fund a complete batch");
			passed++;

			// Perf guard: the lager fetch must use the indexed per-result lookup, never a scan of every loaded recipe
			// (that scan snapshotted the whole combined lager per recipe and its cost grew with the lager content).
			long scansBeforeFetch = de.villagerplus.village.RecipeIndex.scans();
			for (int repeat = 0; repeat < 20; repeat++) fetchRecipeInputs(context, ref, communal, Items.CRAFTING_TABLE);
			long fetchScans = de.villagerplus.village.RecipeIndex.scans() - scansBeforeFetch;
			check(fetchScans == 0, "20 lager recipe fetches do not scan the full recipe list (" + fetchScans + " scans)");
			passed++;

			passed += checkPhysicalWarehouseAliases(context, ref, lagerCenter, publicPos, publicLager);
			checkCargoOwnerSelection(level, ref, context);
			passed += 2;
			return passed;
		} finally {
			worker.discard();
			ref.data().extra.lager = oldLager;
			ref.data().extra.lagerChests.clear();
			ref.data().extra.lagerChests.addAll(oldLagerChests);
			ref.data().wanted.clear();
			ref.data().wanted.addAll(oldWanted);
			ref.data().planType = oldPlanType;
			ref.data().planOrigin = oldPlanOrigin;
			worldBefore.restore(level);
			restore(communal, communalBefore);
			ref.dirty();
		}
	}

	private static int checkPhysicalWarehouseAliases(Ctx context, VillageRef ref, BlockPos lagerCenter,
			BlockPos realWarehouse, Container warehouse) throws Exception {
		ServerLevel level = context.level();
		BlockPos left = ref.bell().west(8), right = left.east();
		var world = new MapCellSnapshot(level, List.of(left, right));
		var warehouseBefore = snapshot(warehouse);
		var workerBefore = context.v().position();
		try {
			var chest = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH);
			level.setBlock(left, chest.setValue(ChestBlock.TYPE, ChestType.LEFT), 3);
			level.setBlock(right, chest.setValue(ChestBlock.TYPE, ChestType.RIGHT), 3);
			VillageData data = new VillageData();
			data.chest = Optional.of(right);
			data.extra.lager = Optional.of(lagerCenter);
			data.extra.lagerChests.addAll(List.of(left, right, left, realWarehouse));
			VillageRef isolated = new VillageRef(ref.bell(), data, ref.bellEntity());
			Container communal = isolated.chest(level);
			Container alias = Lager.publicContainerAt(level, left);
			check(communal != null && alias != null && communal != alias && communal.getContainerSize() == 54,
				"both chest halves resolve to distinct wrappers for the same real double chest");
			for (int slot = 0; slot < communal.getContainerSize(); slot++)
				communal.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
			communal.setItem(0, new ItemStack(Items.DIRT));
			for (int slot = 0; slot < warehouse.getContainerSize(); slot++)
				warehouse.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
			warehouse.setItem(0, new ItemStack(Items.OAK_PLANKS));

			Container combined = Lager.combined(level, isolated);
			check(combined != null && combined.getContainerSize() == 54 + warehouse.getContainerSize()
				&& JobUtil.count(combined, stack -> stack.is(Items.DIRT)) == 1
				&& Lager.warehouseSources(level, isolated).equals(List.of(warehouse)),
				"combined storage counts the registered left/right central aliases only once and Workshop excludes them");
			data.chest = Optional.empty();
			check(Lager.combined(level, isolated) == null && Lager.constructionStock(level, isolated) != null,
				"no central chest still means no combined account stock, while construction can reach registered warehouses");
			data.chest = Optional.of(right);

			var fullCommunal = snapshot(communal);
			var fullWarehouse = snapshot(warehouse);
			check(!Lager.freeSlot(communal, List.of(alias), stack -> false) && sameContents(communal, fullCommunal),
				"free-slot defense rejects a separately resolved live wrapper of the same double chest");
			data.wanted.add("minecraft:oak_planks#1");
			context.v().setPos(net.minecraft.world.phys.Vec3.atBottomCenterOf(lagerCenter));
			Ctx worker = new Ctx(level, context.v(), new JobState(), context.mem(), isolated, context.now());
			Method fetch = Workshop.class.getDeclaredMethod("fetchFromLager", Ctx.class, VillageRef.class, Container.class);
			fetch.setAccessible(true);
			int jobs = context.mem().jobsDone;
			check(!(Boolean) fetch.invoke(null, worker, isolated, communal) && context.mem().jobsDone == jobs
				&& sameContents(communal, fullCommunal) && sameContents(warehouse, fullWarehouse),
				"a full genuine warehouse cannot erase the least-needed partial stack through a central alias");

			warehouse.setItem(1, ItemStack.EMPTY);
			check((Boolean) fetch.invoke(null, worker, isolated, communal) && context.mem().jobsDone == jobs + 1
				&& JobUtil.count(communal, stack -> stack.is(Items.OAK_PLANKS)) == 1
				&& JobUtil.count(communal, stack -> stack.is(Items.DIRT)) == 0
				&& JobUtil.count(warehouse, stack -> stack.is(Items.OAK_PLANKS)) == 0
				&& JobUtil.count(warehouse, stack -> stack.is(Items.DIRT)) == 1,
				"opening a real warehouse slot moves the exact dirt and plank stacks rather than deleting either");

			communal.setItem(0, new ItemStack(Items.DIRT, 3));
			warehouse.setItem(0, new ItemStack(Items.COBBLESTONE, 64));
			warehouse.setItem(1, new ItemStack(Items.DIRT, 63));
			check(!Lager.freeSlot(communal, List.of(alias, warehouse), stack -> !stack.is(Items.DIRT))
				&& communal.getItem(0).getCount() == 2 && warehouse.getItem(1).getCount() == 64,
				"a partial legitimate transfer conserves exact counts even when it cannot yet free a slot");
			return 7;
		} finally {
			context.v().setPos(workerBefore);
			restore(warehouse, warehouseBefore);
			world.restore(level);
		}
	}

	private static void checkCargoOwnerSelection(ServerLevel level, VillageRef ref, Ctx context) throws Exception {
		VillageData data = new VillageData();
		VillageRef isolated = new VillageRef(ref.bell(), data, ref.bellEntity());
		UUID missingOwner = UUID.randomUUID();
		BlockPos origin = ref.bell().east(20);
		VillageData.BuildProject noCargo = project(origin, missingOwner, List.of());
		data.buildProjects.add(noCargo);
		VillageData.BuildProject selected = selectProject(context, isolated, data);
		check(selected == noCargo, "an unavailable owner can release an unencumbered project for takeover");

		String cargoRow = UUID.randomUUID() + "|minecraft:oak_planks|1|" + origin.asLong();
		data.buildProjects.set(0, project(origin, missingOwner, List.of(cargoRow)));
		check(selectProject(context, isolated, data) == null,
			"a missing owner does not trigger reassignment while an item-carrying manifest is outstanding");
	}

	private static int terminalReadGuards(ServerLevel level) {
		var common = new Recipe.CommonInfo(true);
		var book = new CraftingRecipe.CraftingBookInfo(CraftingBookCategory.MISC, "");
		var output = new ItemStackTemplate(Items.PAPER);
		var plain = new ShapelessRecipe(common, book, output, List.of(Ingredient.of(Items.STICK)));
		var left = new ChestBlockEntity(BlockPos.ZERO, Blocks.CHEST.defaultBlockState());
		var barrel = new BarrelBlockEntity(BlockPos.ZERO.east(), Blocks.BARREL.defaultBlockState());
		var second = new ChestBlockEntity(BlockPos.ZERO.west(), Blocks.CHEST.defaultBlockState());
		var pair = new CompoundContainer(left, second);
		var named = new ItemStack(Items.STICK, 2);
		named.set(DataComponents.CUSTOM_NAME, Component.literal("terminal fixture"));
		left.setItem(0, named);
		check(!Workshop.terminalRecipeReadUnnecessary(3, plain, left)
			&& Workshop.terminalRecipeReadUnnecessary(4, plain, left)
			&& !Workshop.terminalRecipeReadUnnecessary(5, plain, left),
			"the central recipe read is elided only in the live depth-4 invocation, whose child hits the depth cap");
		check(Workshop.terminalRecipeReadUnnecessary(4, plain, pair)
			&& Workshop.terminalRecipeReadUnnecessary(4, plain, barrel)
			&& !Workshop.terminalRecipeReadUnnecessary(4, plain, new CompoundContainer(pair, barrel))
			&& !Workshop.terminalRecipeReadUnnecessary(4, plain, new SimpleContainer(27)),
			"only known physical vanilla leaves and a one-level vanilla pair have provably inert reads");
		var plainMatch = RecipeCrafting.inputFor(plain, pair, level);
		check(plainMatch != null && ItemStack.isSameItemSameComponents(named, plainMatch.getItem(0))
			&& left.getItem(0) == named && named.getCount() == 2,
			"an elided vanilla match only reads stock; the original stack and its components remain installed");
		var shaped = level.recipeAccess().getRecipes().stream()
			.filter(entry -> entry.id().identifier().toString().equals("minecraft:stick"))
			.map(entry -> (CraftingRecipe) entry.value()).findFirst().orElseThrow();
		check(Workshop.terminalRecipeReadUnnecessary(4, shaped, pair),
			"an exact loaded vanilla shaped recipe also qualifies for the terminal guard");
		var custom = new ShapelessRecipe(common, book, output, List.of(DefaultCustomIngredients.components(named)));
		var derived = new ShapelessRecipe(common, book, output, List.of(Ingredient.of(Items.STICK))) { };
		check(!Workshop.terminalRecipeReadUnnecessary(4, custom, pair)
			&& RecipeCrafting.inputFor(custom, pair, level) != null
			&& !Workshop.terminalRecipeReadUnnecessary(4, derived, pair),
			"a Fabric predicate in an exact vanilla recipe, or a vanilla subclass, still uses the original probe");
		second.setLootTable(BuiltInLootTables.SPAWN_BONUS_CHEST);
		var derivedChest = new ChestBlockEntity(BlockPos.ZERO, Blocks.CHEST.defaultBlockState()) { };
		check(!Workshop.terminalRecipeReadUnnecessary(4, plain, pair)
			&& second.getLootTable() == BuiltInLootTables.SPAWN_BONUS_CHEST
			&& !Workshop.terminalRecipeReadUnnecessary(4, plain, derivedChest),
			"an unresolved opposite-half loot table and a custom physical subclass retain the full old read path");
		return 6;
	}

	private static VillageData.BuildProject project(BlockPos origin, UUID owner, List<String> cargo) {
		return new VillageData.BuildProject(Blueprints.HOUSE, origin, 0, 0, 0, Optional.empty(), 1L,
			Optional.of(owner), 0L, List.of("minecraft:oak_planks#1"),
			new VillageData.ProjectHaul(List.of(), cargo), Optional.empty(), Optional.empty(), Optional.empty(), false, false);
	}

	private static VillageData.BuildProject selectProject(Ctx context, VillageRef ref, VillageData data) throws Exception {
		Method method = Builder.class.getDeclaredMethod("selectProjectForWorker", Ctx.class, VillageRef.class,
			VillageData.class, boolean.class);
		method.setAccessible(true);
		return (VillageData.BuildProject) method.invoke(null, context, ref, data, true);
	}

	private static boolean fetchRecipeInputs(Ctx context, VillageRef ref, Container chest,
		net.minecraft.world.item.Item target) throws Exception {
		Method method = Workshop.class.getDeclaredMethod("fetchRecipeInputsFromLager",
			Ctx.class, VillageRef.class, Container.class, net.minecraft.world.item.Item.class);
		method.setAccessible(true);
		return (Boolean) method.invoke(null, context, ref, chest, target);
	}

	private static List<ItemStack> snapshot(Container container) {
		List<ItemStack> result = new ArrayList<>(container.getContainerSize());
		for (int slot = 0; slot < container.getContainerSize(); slot++) result.add(container.getItem(slot).copy());
		return result;
	}

	private static boolean sameContents(Container container, List<ItemStack> expected) {
		if (container.getContainerSize() != expected.size()) return false;
		for (int slot = 0; slot < expected.size(); slot++) {
			ItemStack actual = container.getItem(slot);
			ItemStack before = expected.get(slot);
			if (actual.isEmpty() != before.isEmpty()) return false;
			if (!actual.isEmpty() && (!ItemStack.isSameItemSameComponents(actual, before)
				|| actual.getCount() != before.getCount())) return false;
		}
		return true;
	}

	private static void restore(Container container, List<ItemStack> contents) {
		for (int slot = 0; slot < contents.size(); slot++) container.setItem(slot, contents.get(slot).copy());
		container.setChanged();
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new IllegalStateException("WORKSHOP SUPPLY CHECK FAILED: " + message);
	}

	private record Cell(BlockState state, CompoundTag data) { }

	private static final class MapCellSnapshot {
		private final java.util.Map<BlockPos, Cell> cells = new java.util.LinkedHashMap<>();
		MapCellSnapshot(ServerLevel level, List<BlockPos> positions) {
			for (BlockPos pos : positions) {
				BlockEntity entity = level.getBlockEntity(pos);
				cells.put(pos, new Cell(level.getBlockState(pos), entity == null ? null : entity.saveWithFullMetadata(level.registryAccess())));
			}
		}
		void restore(ServerLevel level) {
			for (BlockPos pos : cells.keySet()) level.removeBlockEntity(pos);
			cells.forEach((pos, cell) -> level.setBlock(pos, cell.state(), 3));
			cells.forEach((pos, cell) -> {
				if (cell.data() == null) return;
				BlockEntity entity = BlockEntity.loadStatic(pos, cell.state(), cell.data().copy(), level.registryAccess());
				if (entity != null) level.setBlockEntity(entity);
			});
		}
	}
}
