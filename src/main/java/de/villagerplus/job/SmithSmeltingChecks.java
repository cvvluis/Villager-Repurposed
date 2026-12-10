package de.villagerplus.job;

import de.villagerplus.VillagerPlus;
import de.villagerplus.build.Blueprints;
import de.villagerplus.village.Lager;
import de.villagerplus.village.Specials;
import de.villagerplus.village.VillageRef;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.Container;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;

/** Checks live recipe lookup and ownership boundaries against a real furnace block entity. */
public final class SmithSmeltingChecks {
	private SmithSmeltingChecks() { }

	public static int run(ServerLevel level, VillageRef ref) {
		BlockPos pos = ref.bell().offset(86, 0, 78);
		level.getChunkAt(pos);
		var old = level.getBlockState(pos);
		List<Container> outputStores = List.of();
		List<ContainerSnapshot> savedStores = List.of();
		int checks = 0;
		var emptyClaimData = ItemStack.OPTIONAL_CODEC.encodeStart(NbtOps.INSTANCE, ItemStack.EMPTY).result();
		check(emptyClaimData.isPresent(), "an empty furnace claim serializes without a block-entity save error"); checks++;
		var emptyClaimRoundTrip = emptyClaimData.flatMap(tag -> ItemStack.OPTIONAL_CODEC.parse(NbtOps.INSTANCE, tag).result());
		check(emptyClaimRoundTrip.isPresent() && emptyClaimRoundTrip.get().isEmpty(), "an empty furnace claim restores as empty"); checks++;
		var registryOps = RegistryOps.create(NbtOps.INSTANCE, level.registryAccess());
		ItemStack savedClaim = new ItemStack(Items.IRON_INGOT, 4);
		var optionalClaimData = ItemStack.OPTIONAL_CODEC.encodeStart(registryOps, savedClaim).result();
		var standardClaimData = ItemStack.CODEC.encodeStart(registryOps, savedClaim).result();
		check(optionalClaimData.isPresent() && optionalClaimData.equals(standardClaimData),
			"non-empty furnace claims keep their existing saved format"); checks++;
		try {
			level.getChunkAt(pos);
			level.setBlock(pos.below(), Blocks.STONE.defaultBlockState(), 3);
			level.setBlock(pos, Blocks.FURNACE.defaultBlockState(), 3);
			if (!(level.getBlockEntity(pos) instanceof FurnaceBlockEntity furnace)) {
				throw new IllegalStateException("SMITH SMELTING CHECK FAILED: furnace block entity missing");
			}
			furnace.setAttached(VillagerPlus.COMMUNAL_FURNACE, 0);
			furnace.setAttached(VillagerPlus.SMITH_FURNACE, ItemStack.EMPTY);
			var furnaceSave = furnace.saveWithFullMetadata(level.registryAccess());
			check(furnaceSave.contains("fabric:attachments"), "a furnace with an empty smith claim saves its persistent attachments"); checks++;
			var recipe = SmithSmelting.matchingRecipeForCheck(level, new ItemStack(Items.RAW_IRON));
			check(recipe != null && recipe.assemble(new net.minecraft.world.item.crafting.SingleRecipeInput(new ItemStack(Items.RAW_IRON)))
				.is(Items.IRON_INGOT), "the loaded smelting registry resolves raw iron to its current output"); checks++;
			ItemStack outputSample = recipe == null ? ItemStack.EMPTY
				: recipe.assemble(new net.minecraft.world.item.crafting.SingleRecipeInput(new ItemStack(Items.RAW_IRON)));
			outputStores = deliveryStores(level, ref, outputSample);
			savedStores = snapshot(outputStores);
			check(recipe != null && SmithSmelting.claimBatch(furnace, new ItemStack(Items.RAW_IRON), recipe)
				&& furnace.getItem(0).is(Items.RAW_IRON)
				&& furnace.getAttached(VillagerPlus.SMITH_FURNACE).is(Items.IRON_INGOT),
				"the expected recipe output is persisted before the real furnace input is exposed"); checks++;
			furnace.setItem(0, ItemStack.EMPTY);
			furnace.setAttached(VillagerPlus.SMITH_FURNACE, ItemStack.EMPTY);
			furnace.setAttached(VillagerPlus.COMMUNAL_FURNACE, 1);
			check(recipe != null && !SmithSmelting.claimBatch(furnace, new ItemStack(Items.RAW_IRON), recipe)
				&& furnace.getItem(0).isEmpty(), "smithing never claims a furnace owned by a pending charcoal batch"); checks++;
			furnace.setAttached(VillagerPlus.COMMUNAL_FURNACE, 0);
			furnace.setItem(0, new ItemStack(Items.COBBLESTONE));
			check(recipe != null && !SmithSmelting.claimBatch(furnace, new ItemStack(Items.RAW_IRON), recipe)
				&& furnace.getItem(0).is(Items.COBBLESTONE), "smithing never overwrites foreign furnace input"); checks++;
			furnace.setItem(0, ItemStack.EMPTY);
			furnace.setAttached(VillagerPlus.COMMUNAL_FURNACE, 0);
			furnace.setAttached(VillagerPlus.SMITH_FURNACE, new ItemStack(Items.IRON_INGOT, 4));
			furnace.setItem(2, new ItemStack(Items.IRON_INGOT, 4));
			for (Container destination : outputStores) {
				for (int i = 0; i < destination.getContainerSize(); i++) destination.setItem(i, new ItemStack(Items.DIRT, 64));
				destination.setChanged();
			}
			check(SmithSmelting.deliverClaimedOutput(level, ref, furnace) == 0
				&& furnace.getItem(2).getCount() == 4
				&& furnace.getAttached(VillagerPlus.SMITH_FURNACE).getCount() == 4,
				"full village storage retains both the real furnace output and its ownership claim"); checks++;
			if (outputStores.isEmpty()) throw new IllegalStateException("SMITH SMELTING CHECK FAILED: recipe output has no registered delivery store");
			Container partialStore = outputStores.get(0);
			partialStore.setItem(0, new ItemStack(Items.IRON_INGOT, 63));
			partialStore.setChanged();
			check(SmithSmelting.deliverClaimedOutput(level, ref, furnace) == 1
				&& furnace.getItem(2).getCount() == 3
				&& partialStore.getItem(0).getCount() == 64
				&& furnace.getAttached(VillagerPlus.SMITH_FURNACE).getCount() == 3,
				"partial routed storage capacity commits only the inserted item and retains the remainder"); checks++;
			partialStore.clearContent();
			check(SmithSmelting.deliverClaimedOutput(level, ref, furnace) == 3
				&& furnace.getItem(2).isEmpty()
				&& furnace.getAttached(VillagerPlus.SMITH_FURNACE).isEmpty()
				&& partialStore.getItem(0).getCount() == 3,
				"remaining output is committed once and releases its persistent furnace claim"); checks++;
			partialStore.clearContent();
			furnace.setAttached(VillagerPlus.SMITH_FURNACE, new ItemStack(Items.IRON_INGOT, 1));
			furnace.setItem(2, new ItemStack(Items.IRON_INGOT, 3));
			check(SmithSmelting.deliverClaimedOutput(level, ref, furnace) == 1
				&& furnace.getItem(2).getCount() == 2 && furnace.getAttached(VillagerPlus.SMITH_FURNACE).isEmpty(),
				"only the persisted batch amount is delivered, leaving unrelated excess untouched"); checks++;
			// Fuel selection: public charcoal is burnt before coal, coal remains the fallback, nothing else is touched.
			net.minecraft.world.SimpleContainer mixed = new net.minecraft.world.SimpleContainer(9);
			mixed.setItem(0, new ItemStack(Items.COAL, 5));
			mixed.setItem(1, new ItemStack(Items.CHARCOAL, 3));
			mixed.setItem(2, new ItemStack(Items.IRON_INGOT, 2));
			ItemStack burnt = SmithSmelting.withdrawFuel(mixed);
			check(burnt.is(Items.CHARCOAL) && burnt.getCount() == 1 && countOf(mixed, Items.CHARCOAL) == 2
				&& countOf(mixed, Items.COAL) == 5 && countOf(mixed, Items.IRON_INGOT) == 2,
				"a smelt takes charcoal, not the earlier coal stack, when both are in public stock"); checks++;
			net.minecraft.world.SimpleContainer coalOnly = new net.minecraft.world.SimpleContainer(9);
			coalOnly.setItem(0, new ItemStack(Items.COAL, 2));
			net.minecraft.world.SimpleContainer charcoalOnly = new net.minecraft.world.SimpleContainer(9);
			charcoalOnly.setItem(4, new ItemStack(Items.CHARCOAL, 1));
			ItemStack acrossStores = SmithSmelting.withdrawFuel(List.<Container>of(coalOnly, charcoalOnly));
			check(acrossStores.is(Items.CHARCOAL) && countOf(coalOnly, Items.COAL) == 2 && countOf(charcoalOnly, Items.CHARCOAL) == 0,
				"charcoal wins over coal even when the coal sits in an earlier public store"); checks++;
			ItemStack fallback = SmithSmelting.withdrawFuel(List.<Container>of(coalOnly, charcoalOnly));
			check(fallback.is(Items.COAL) && countOf(coalOnly, Items.COAL) == 1
				&& SmithSmelting.withdrawFuel(new net.minecraft.world.SimpleContainer(3)).isEmpty(),
				"without charcoal coal is still burnt, and an empty store yields no fuel"); checks++;
			checks += checkPreKitchenPlanIron(level, ref);
			return checks;
		} finally {
			restore(savedStores);
			level.setBlock(pos, old, 3);
		}
	}

	private static int checkPreKitchenPlanIron(ServerLevel level, VillageRef ref) {
		BlockPos depot = ref.chestPos(level);
		Container stock = ref.chest(level);
		if (depot == null || stock == null) throw new IllegalStateException("Plan iron check needs public village storage");
		BlockPos paid = depot.offset(3, 0, 0), unmarked = depot.offset(1, 0, 0), floor = paid.south().below();
		var blocks = new java.util.LinkedHashMap<BlockPos, net.minecraft.world.level.block.state.BlockState>();
		var entities = new java.util.HashMap<BlockPos, net.minecraft.nbt.CompoundTag>();
		BlockPos bench = floor.above().east();
		for (BlockPos pos : List.of(paid, unmarked, floor, floor.above(), floor.above(2), bench)) {
			level.getChunkAt(pos);
			blocks.put(pos, level.getBlockState(pos));
			var entity = level.getBlockEntity(pos);
			if (entity != null) entities.put(pos, entity.saveWithFullMetadata(level.registryAccess()));
		}
		var storage = snapshot(List.of(stock));
		var specials = ref.bellEntity().getAttached(VillagerPlus.SPECIALS);
		var policies = ref.bellEntity().getAttached(VillagerPlus.STOCK_POLICIES);
		String lastType = ref.data().planType;
		var lastOrigin = ref.data().planOrigin;
		var lastWanted = List.copyOf(ref.data().wanted);
		var lastProjects = List.copyOf(ref.data().buildProjects);
		net.minecraft.world.entity.npc.villager.Villager worker = null;
		try {
			Specials.remove(ref, de.villagerplus.build.Blueprints.KITCHEN);
			ref.bellEntity().setAttached(VillagerPlus.STOCK_POLICIES, java.util.Map.of());
			ref.data().planType = de.villagerplus.build.Blueprints.TOOLSHED;
			ref.data().planOrigin = java.util.Optional.of(depot.south(18));
			ref.data().wanted.clear();
			stock.clearContent();
			stock.setItem(0, new ItemStack(Items.RAW_IRON, 2));
			stock.setItem(1, new ItemStack(Items.COAL, 1));
			level.setBlock(floor, Blocks.STONE.defaultBlockState(), 3);
			level.setBlock(floor.above(), Blocks.AIR.defaultBlockState(), 3);
			level.setBlock(floor.above(2), Blocks.AIR.defaultBlockState(), 3);
			level.setBlock(paid, Blocks.FURNACE.defaultBlockState(), 3);
			level.setBlock(unmarked, Blocks.FURNACE.defaultBlockState(), 3);
			var furnace = (FurnaceBlockEntity) level.getBlockEntity(paid);
			var other = (FurnaceBlockEntity) level.getBlockEntity(unmarked);
			furnace.setAttached(VillagerPlus.COMMUNAL_FURNACE, 0);
			furnace.setAttached(VillagerPlus.SMITH_FURNACE, ItemStack.EMPTY);
			other.setItem(0, new ItemStack(Items.COBBLESTONE));
			worker = net.minecraft.world.entity.EntityTypes.VILLAGER.spawn(level, floor.above(), net.minecraft.world.entity.EntitySpawnReason.COMMAND);
			if (worker == null) throw new IllegalStateException("No plan furnace fixture worker");
			worker.setNoAi(true);
			worker.addTag("vp090_fixture");
			var mem = worker.getAttachedOrCreate(VillagerPlus.MEMORY);
			var state = new JobState();
			long now = level.getGameTime();
			Ctx start = new Ctx(level, worker, state, mem, ref, now);
			check(!SmithSmelting.workPlanMaterials(start, ref, stock) && countOf(stock, Items.RAW_IRON) == 2,
				"no active plan anvil request means the temporary material furnace must not take raw iron");
			ref.data().wanted.add("minecraft:anvil#1");
			check(Workshop.hasPlanAnvilOre(start, stock) && SmithSmelting.workPlanMaterials(start, ref, stock)
				&& countOf(stock, Items.RAW_IRON) == 1 && furnace.getItem(0).is(Items.RAW_IRON)
				&& furnace.getAttached(VillagerPlus.SMITH_FURNACE).is(Items.IRON_INGOT),
				"before the kitchen exists, a paid anvil request feeds exactly one public raw iron to the marked furnace");
			Ctx fuel = new Ctx(level, worker, state, mem, ref, now + 100);
			check(SmithSmelting.workPlanMaterials(fuel, ref, stock) && countOf(stock, Items.COAL) == 0
				&& furnace.getItem(1).is(Items.COAL), "processing the claimed batch withdraws real public coal once");
			for (int tick = 0; tick < 240 && furnace.getItem(2).isEmpty(); tick++) {
				net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity.serverTick(level, paid, level.getBlockState(paid), furnace);
			}
			check(furnace.getItem(2).is(Items.IRON_INGOT) && furnace.getItem(2).getCount() == 1 && furnace.getItem(0).isEmpty(),
				"the actual loaded furnace recipe completes the paid single-ore batch");
			ref.data().wanted.clear();
			Ctx deliver = new Ctx(level, worker, state, mem, ref, now + 440);
			check(SmithSmelting.workPlanMaterials(deliver, ref, stock) && countOf(stock, Items.IRON_INGOT) == 1
				&& furnace.getItem(2).isEmpty() && furnace.getAttached(VillagerPlus.SMITH_FURNACE).isEmpty()
				&& !SmithSmelting.workPlanMaterials(deliver, ref, stock),
				"the completed iron claim can finish after demand clears but cannot be delivered twice");
			check(other.getItem(0).is(Items.COBBLESTONE) && other.getAttached(VillagerPlus.SMITH_FURNACE) == null,
				"the closer unmarked furnace is neither adopted nor changed");
			int stone = checkPaidPlanStoneBatch(level, ref, stock, paid, furnace, worker, mem, now + 800);
			return 6 + stone + checkSchoolGlass(level, ref, stock, paid, bench, worker, mem, now + 2800)
				+ checkKitchenGlass(level, ref, stock, paid, bench, worker, mem, now + 4800)
				+ checkDirectHouseGlass(level, ref, stock, paid, worker, mem, now + 6800);
		} finally {
			if (worker != null) worker.discard();
			ref.data().planType = lastType;
			ref.data().planOrigin = lastOrigin;
			ref.data().wanted.clear();
			ref.data().wanted.addAll(lastWanted);
			ref.data().buildProjects.clear();
			ref.data().buildProjects.addAll(lastProjects);
			ref.bellEntity().setAttached(VillagerPlus.SPECIALS, specials);
			ref.bellEntity().setAttached(VillagerPlus.STOCK_POLICIES, policies);
			restore(storage);
			for (var row : blocks.entrySet()) {
				level.setBlock(row.getKey(), row.getValue(), 3);
				var nbt = entities.get(row.getKey());
				if (nbt == null) continue;
				var entity = net.minecraft.world.level.block.entity.BlockEntity.loadStatic(row.getKey(), row.getValue(), nbt.copy(), level.registryAccess());
				if (entity != null) level.setBlockEntity(entity);
			}
		}
	}
	private static int checkPaidPlanStoneBatch(ServerLevel level, VillageRef ref, Container stock, BlockPos pos,
			FurnaceBlockEntity furnace, net.minecraft.world.entity.npc.villager.Villager worker, de.villagerplus.VillagerMemory memory, long now) {
		stock.clearContent();
		stock.setItem(0, new ItemStack(Items.COBBLESTONE, 8));
		stock.setItem(1, new ItemStack(Items.COAL, 1));
		ref.data().wanted.add("minecraft:stone_bricks#4");
		ref.data().wanted.add("minecraft:cobblestone#4");
		var state = new JobState();
		check(SmithSmelting.workPlanMaterials(new Ctx(level, worker, state, memory, ref, now), ref, stock)
			&& countOf(stock, Items.COBBLESTONE) == 4 && furnace.getItem(0).getCount() == 4
			&& furnace.getAttached(VillagerPlus.SMITH_FURNACE).is(Items.STONE)
			&& furnace.getAttached(VillagerPlus.SMITH_FURNACE).getCount() == 4,
			"one real stone-brick-sized batch pays four unreserved cobblestone and leaves four direct-plan materials");
		SmithSmelting.workPlanMaterials(new Ctx(level, worker, state, memory, ref, now + 100), ref, stock);
		net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity.serverTick(level, pos, level.getBlockState(pos), furnace);
		int jobsBeforeWait = memory.jobsDone;
		long cooldownBeforeWait = state.cooldownUntil;
		check(level.getBlockState(pos).getValue(net.minecraft.world.level.block.FurnaceBlock.LIT)
			&& furnace.getItem(2).isEmpty()
			&& !SmithSmelting.workPlanMaterials(new Ctx(level, worker, state, memory, ref, now + 110), ref, stock)
			&& furnace.getItem(0).getCount() == 4 && furnace.getAttached(VillagerPlus.SMITH_FURNACE).getCount() == 4
			&& memory.jobsDone == jobsBeforeWait && state.cooldownUntil == cooldownBeforeWait,
			"a healthy burning plan-stone batch with no output does not hold a worker or change paid stock");
		for (int tick = 0; tick < 450 && furnace.getItem(2).getCount() < 2; tick++) {
			net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity.serverTick(level, pos, level.getBlockState(pos), furnace);
		}
		check(furnace.getItem(0).getCount() == 2 && furnace.getItem(2).getCount() == 2
			&& furnace.getAttached(VillagerPlus.SMITH_FURNACE).getCount() == 4,
			"halfway through the vanilla smelt the paid claim matches pending input plus actual output");
		int priorStone = de.villagerplus.village.StockPolicy.communalCount(level, ref, Items.STONE);
		ref.bellEntity().setAttached(VillagerPlus.STOCK_POLICIES, java.util.Map.of("minecraft:stone", priorStone + 1));
		check(SmithSmelting.workPlanMaterials(new Ctx(level, worker, state, memory, ref, now + 550), ref, stock)
			&& de.villagerplus.village.StockPolicy.communalCount(level, ref, Items.STONE) == priorStone + 1
			&& furnace.getItem(0).getCount() == 2 && furnace.getItem(2).getCount() == 1
			&& furnace.getAttached(VillagerPlus.SMITH_FURNACE).getCount() == 3,
			"a one-unit public allowance reduces the physical output and its claim by exactly one");
		check(!SmithSmelting.workPlanMaterials(new Ctx(level, worker, state, memory, ref, now + 640), ref, stock)
			&& furnace.getItem(2).getCount() == 1 && furnace.getAttached(VillagerPlus.SMITH_FURNACE).getCount() == 3,
			"a blocked depot leaves the completed stone and the rest of the paid batch intact");
		ref.bellEntity().setAttached(VillagerPlus.STOCK_POLICIES, java.util.Map.of());
		ref.data().wanted.clear();
		for (int tick = 0; tick < 450 && !furnace.getItem(0).isEmpty(); tick++) {
			net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity.serverTick(level, pos, level.getBlockState(pos), furnace);
		}
		check(SmithSmelting.workPlanMaterials(new Ctx(level, worker, state, memory, ref, now + 1100), ref, stock)
			&& de.villagerplus.village.StockPolicy.communalCount(level, ref, Items.STONE) == priorStone + 4
			&& countOf(stock, Items.COBBLESTONE) == 4 && furnace.getItem(2).isEmpty()
			&& furnace.getAttached(VillagerPlus.SMITH_FURNACE).isEmpty(),
			"reopened storage delivers exactly the paid remainder even after the plan no longer requests new batches");
		return 6;
	}

	private static int checkSchoolGlass(ServerLevel level, VillageRef ref, Container stock, BlockPos pos, BlockPos bench,
			net.minecraft.world.entity.npc.villager.Villager worker, de.villagerplus.VillagerMemory memory, long now) {
		level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
		level.setBlock(pos, Blocks.FURNACE.defaultBlockState(), 3);
		level.setBlock(bench, Blocks.CRAFTING_TABLE.defaultBlockState(), 3);
		var furnace = (FurnaceBlockEntity) level.getBlockEntity(pos);
		furnace.setAttached(VillagerPlus.COMMUNAL_FURNACE, 0);
		furnace.setAttached(VillagerPlus.SMITH_FURNACE, ItemStack.EMPTY);
		stock.clearContent();
		stock.setItem(0, new ItemStack(Items.SAND, 4));
		stock.setItem(1, new ItemStack(Items.RED_SAND, 4));
		var state = new JobState();
		var c = new Ctx(level, worker, state, memory, ref, now);
		var data = ref.data();
		data.buildProjects.clear();
		data.planType = de.villagerplus.build.Blueprints.HOUSE;
		data.planOrigin = java.util.Optional.of(pos.west(2));
		var house = glassProject(data.planType, data.planOrigin.orElseThrow(), List.of("minecraft:sand#1", "minecraft:red_sand#1"));
		var school = glassProject(de.villagerplus.build.Blueprints.SCHOOL, pos.east(3), List.of("minecraft:glass_pane#8"));
		level.getChunkAt(school.origin());
		data.buildProjects.add(house);
		data.wanted.clear();
		data.wanted.add("minecraft:glass_pane#8");
		stock.setItem(2, new ItemStack(Items.COAL));
		check(!SmithSmelting.workPlanMaterials(c, ref, stock) && furnace.getItem(0).isEmpty()
			&& countOf(stock, Items.SAND) == 4 && countOf(stock, Items.RED_SAND) == 4,
			"a general pane wishlist does not divert sand without the active school that requested it");
		data.buildProjects.add(school);
		stock.setItem(2, ItemStack.EMPTY);
		check(!SmithSmelting.workPlanMaterials(c, ref, stock) && furnace.getItem(0).isEmpty(), "school smelting won't reserve sand without real public fuel");
		stock.setItem(2, new ItemStack(Items.COAL));
		ref.bellEntity().setAttached(VillagerPlus.STOCK_POLICIES, java.util.Map.of("minecraft:glass_pane", 15));
		check(!SmithSmelting.workPlanMaterials(c, ref, stock) && furnace.getItem(0).isEmpty(),
			"one loaded pane recipe won't start if its 16-item output could not fit the public limit");
		ref.bellEntity().setAttached(VillagerPlus.STOCK_POLICIES, java.util.Map.of());
		check(SmithSmelting.workPlanMaterials(c, ref, stock) && furnace.getItem(0).is(Items.SAND)
			&& furnace.getItem(0).getCount() == 3 && countOf(stock, Items.SAND) == 1
			&& furnace.getAttached(VillagerPlus.SMITH_FURNACE).is(Items.GLASS),
			"parallel school reserves and pays three plain regular sand while keeping the house's direct sand");
		check(SmithSmelting.workPlanMaterials(c, ref, stock) && countOf(stock, Items.COAL) == 0,
			"a worker feeds one actual public coal to the active paid glass claim");
		for (int tick = 0; tick < 240 && furnace.getItem(2).isEmpty(); tick++) {
			net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity.serverTick(level, pos, level.getBlockState(pos), furnace);
		}
		var saved = furnace.saveWithFullMetadata(level.registryAccess());
		furnace = (FurnaceBlockEntity) net.minecraft.world.level.block.entity.BlockEntity.loadStatic(pos, level.getBlockState(pos), saved, level.registryAccess());
		level.setBlockEntity(furnace);
		check(furnace.getAttached(VillagerPlus.SMITH_FURNACE).getCount() == 3 && furnace.getItem(0).getCount() == 2
			&& furnace.getItem(2).is(Items.GLASS) && furnace.getItem(2).getCount() == 1,
			"paid glass claim and the two real furnace sides survive block-entity codec restoration");
		for (int tick = 0; tick < 450 && !furnace.getItem(0).isEmpty(); tick++) {
			net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity.serverTick(level, pos, level.getBlockState(pos), furnace);
		}
		check(SmithSmelting.workPlanMaterials(c, ref, stock) && countOf(stock, Items.GLASS) == 3
			&& furnace.getAttached(VillagerPlus.SMITH_FURNACE).isEmpty(),
			"restored claim is found and all three real outputs are returned once");
		check(SmithSmelting.workPlanMaterials(c, ref, stock) && furnace.getItem(0).is(Items.RED_SAND)
			&& furnace.getItem(0).getCount() == 3 && countOf(stock, Items.RED_SAND) == 1,
			"red sand pays the three remaining blocks without consuming either reserved sand block");
		for (int tick = 0; tick < 650 && !furnace.getItem(0).isEmpty(); tick++) {
			net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity.serverTick(level, pos, level.getBlockState(pos), furnace);
		}
		check(SmithSmelting.workPlanMaterials(c, ref, stock) && countOf(stock, Items.GLASS) == 6
			&& countOf(stock, Items.COAL) == 0 && furnace.getItem(2).isEmpty()
			&& !SmithSmelting.workPlanMaterials(c, ref, stock),
			"six real glass complete one recipe's inputs without buying or starting an extra batch");
		ref.bellEntity().setAttached(VillagerPlus.STOCK_POLICIES, java.util.Map.of("minecraft:glass_pane", 15));
		check(!RecipeCrafting.craft(c, stock, bench, stack -> stack.is(Items.GLASS_PANE), 8) && countOf(stock, Items.GLASS) == 6,
			"public pane room is rechecked at the real recipe transaction");
		ref.bellEntity().setAttached(VillagerPlus.STOCK_POLICIES, java.util.Map.of());
		check(RecipeCrafting.craft(c, stock, bench, stack -> stack.is(Items.GLASS_PANE), 8)
			&& countOf(stock, Items.GLASS_PANE) == 16 && countOf(stock, Items.GLASS) == 0,
			"the real loaded bench recipe makes sixteen panes after exact sand and coal debit");
		return 11;
	}

	private static int checkKitchenGlass(ServerLevel level, VillageRef ref, Container stock, BlockPos pos, BlockPos bench,
			net.minecraft.world.entity.npc.villager.Villager worker, de.villagerplus.VillagerMemory memory, long now) {
		// In the same paid fixture, replace the used furnace so inherited heat cannot fund this batch.
		level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
		level.setBlock(pos, Blocks.FURNACE.defaultBlockState(), 3);
		var furnace = (FurnaceBlockEntity) level.getBlockEntity(pos);
		furnace.setAttached(VillagerPlus.COMMUNAL_FURNACE, 0);
		furnace.setAttached(VillagerPlus.SMITH_FURNACE, ItemStack.EMPTY);
		stock.clearContent();
		stock.setItem(0, new ItemStack(Items.SAND, 6));
		stock.setItem(1, new ItemStack(Items.COAL));
		var c = new Ctx(level, worker, new JobState(), memory, ref, now);
		var data = ref.data();
		data.buildProjects.clear();
		data.planType = Blueprints.HOUSE;
		data.planOrigin = java.util.Optional.of(pos.west(2));
		var house = glassProject(Blueprints.HOUSE, data.planOrigin.orElseThrow(), List.of("minecraft:glass_pane#2"));
		var kitchen = glassProject(Blueprints.KITCHEN, pos.east(3), List.of("minecraft:glass_pane#2"));
		level.getChunkAt(kitchen.origin());
		data.buildProjects.add(house);
		data.wanted.clear();
		data.wanted.add("minecraft:glass_pane#2");

		var sand = new ItemStack(Items.SAND);
		var smeltingInput = new SingleRecipeInput(sand);
		var thermal = level.recipeAccess().getRecipeFor(RecipeType.SMELTING, smeltingInput, level);
		var glass = SmithSmelting.matchingRecipeForCheck(level, sand);
		var paneGrid = CraftingInput.of(3, 2, java.util.Collections.nCopies(6, new ItemStack(Items.GLASS)));
		boolean vanillaThermal = thermal.filter(h -> h.id().identifier().toString().equals("minecraft:glass")
			&& h.value() == glass && ItemStack.matches(h.value().assemble(smeltingInput), new ItemStack(Items.GLASS))).isPresent();
		boolean vanillaPanes = level.recipeAccess().getRecipes().stream().anyMatch(h ->
			h.id().identifier().toString().equals("minecraft:glass_pane")
				&& h.value() instanceof ShapedRecipe shape && shape.matches(paneGrid, level)
				&& ItemStack.matches(shape.assemble(paneGrid), new ItemStack(Items.GLASS_PANE, 16))
				&& shape.getRemainingItems(paneGrid).stream().allMatch(ItemStack::isEmpty));
		check(vanillaThermal && vanillaPanes,
			"loaded vanilla glass and 3x2 pane recipes are present for the exact funded kitchen chain"
				+ " (active thermal=" + thermal.map(h -> h.id().identifier().toString()).orElse("none")
				+ ", same selected thermal=" + thermal.filter(h -> h.value() == glass).isPresent()
				+ ", exact shaped pane=" + vanillaPanes + ")");

		check(!SmithSmelting.workPlanMaterials(c, ref, stock) && furnace.getItem(0).isEmpty()
			&& countOf(stock, Items.SAND) == 6 && countOf(stock, Items.COAL) == 1,
			"same funded parallel stock and a house/global pane request do not authorize a new batch");

		data.buildProjects.add(kitchen);
		stock.setItem(0, new ItemStack(Items.SAND, 5));
		check(!SmithSmelting.workPlanMaterials(c, ref, stock) && furnace.getItem(0).isEmpty()
			&& countOf(stock, Items.SAND) == 5 && countOf(stock, Items.COAL) == 1,
			"parallel kitchen cannot debit any sand if its complete pane batch is still unfunded");

		stock.setItem(0, ItemStack.EMPTY);
		var foreign = new net.minecraft.world.SimpleContainer(new ItemStack(Items.SAND, 6));
		check(!SmithSmelting.workPlanMaterials(c, ref, foreign) && furnace.getItem(0).isEmpty()
			&& countOf(foreign, Items.SAND) == 6 && countOf(stock, Items.SAND) == 0 && countOf(stock, Items.COAL) == 1,
			"even a funded caller-supplied foreign container cannot bypass the fresh central source check");

		stock.setItem(0, new ItemStack(Items.SAND, 6));
		check(SmithSmelting.workPlanMaterials(c, ref, stock) && countOf(stock, Items.SAND) == 2
			&& furnace.getItem(0).is(Items.SAND) && furnace.getItem(0).getCount() == 4
			&& furnace.getAttached(VillagerPlus.SMITH_FURNACE).is(Items.GLASS)
			&& furnace.getAttached(VillagerPlus.SMITH_FURNACE).getCount() == 4,
			"adding the active parallel kitchen authorizes exactly the first bounded four-sand claim");
		check(SmithSmelting.workPlanMaterials(c, ref, stock) && countOf(stock, Items.COAL) == 0
			&& furnace.getItem(1).is(Items.COAL), "the new furnace uses one exact real public fuel item");

		tickPaidGlass(level, pos, furnace, 850);
		check(furnace.getItem(2).is(Items.GLASS) && furnace.getItem(2).getCount() == 4
			&& SmithSmelting.workPlanMaterials(c, ref, stock) && countOf(stock, Items.GLASS) == 4
			&& furnace.getAttached(VillagerPlus.SMITH_FURNACE).isEmpty()
			&& SmithSmelting.workPlanMaterials(c, ref, stock) && countOf(stock, Items.SAND) == 0
			&& furnace.getItem(0).is(Items.SAND) && furnace.getItem(0).getCount() == 2
			&& furnace.getAttached(VillagerPlus.SMITH_FURNACE).getCount() == 2,
			"real furnace returns four glass and reserves exactly the remaining two using its existing heat");

		tickPaidGlass(level, pos, furnace, 450);
		check(furnace.getItem(2).is(Items.GLASS) && furnace.getItem(2).getCount() == 2
			&& SmithSmelting.workPlanMaterials(c, ref, stock) && countOf(stock, Items.GLASS) == 6
			&& furnace.getItem(2).isEmpty() && furnace.getAttached(VillagerPlus.SMITH_FURNACE).isEmpty()
			&& !SmithSmelting.workPlanMaterials(c, ref, stock),
			"all six exact paid glass return once and cannot fund another furnace claim");

		// Builder's temporary plan projection when the kitchen owner visits the real workshop.
		data.planType = Blueprints.KITCHEN;
		data.planOrigin = java.util.Optional.of(kitchen.origin());
		check(RecipeCrafting.craft(c, stock, bench, stack -> stack.is(Items.GLASS_PANE), 2)
			&& countOf(stock, Items.GLASS_PANE) == 16 && countOf(stock, Items.GLASS) == 0
			&& !RecipeCrafting.craft(c, stock, bench, stack -> stack.is(Items.GLASS_PANE), 2),
			"the unchanged recipe path pays all six kitchen glass for one vanilla batch of 16 panes, despite demand of two");
		return 9;
	}

	private static int checkDirectHouseGlass(ServerLevel level, VillageRef ref, Container stock, BlockPos pos,
			net.minecraft.world.entity.npc.villager.Villager worker, de.villagerplus.VillagerMemory memory, long now) {
		level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
		level.setBlock(pos, Blocks.FURNACE.defaultBlockState(), 3);
		var furnace = (FurnaceBlockEntity) level.getBlockEntity(pos);
		furnace.setAttached(VillagerPlus.COMMUNAL_FURNACE, 0);
		furnace.setAttached(VillagerPlus.SMITH_FURNACE, ItemStack.EMPTY);
		stock.clearContent();
		stock.setItem(0, new ItemStack(Items.SAND, 6));
		stock.setItem(1, new ItemStack(Items.COAL));
		stock.setItem(2, new ItemStack(Items.GLASS));
		furnace.setItem(1, new ItemStack(Items.COAL));
		var data = ref.data();
		data.buildProjects.clear();
		data.planType = Blueprints.HOUSE;
		data.planOrigin = java.util.Optional.of(pos.west(2));
		var house = glassProject(Blueprints.HOUSE, data.planOrigin.orElseThrow(), List.of("minecraft:glass#3", "minecraft:sand#1"));
		var school = glassProject(Blueprints.SCHOOL, pos.east(3), List.of("minecraft:glass_pane#8"));
		level.getChunkAt(house.origin());
		level.getChunkAt(school.origin());
		data.buildProjects.add(house);
		data.buildProjects.add(school);
		data.wanted.clear();
		data.wanted.add("minecraft:glass_pane#8");
		ref.bellEntity().setAttached(VillagerPlus.STOCK_POLICIES, java.util.Map.of());
		var ctx = new Ctx(level, worker, new JobState(), memory, ref, now);
		check(SmithSmelting.workPlanMaterials(ctx, ref, stock)
			&& countOf(stock, Items.SAND) == 4 && furnace.getItem(0).getCount() == 2
			&& furnace.getAttached(VillagerPlus.SMITH_FURNACE).is(Items.GLASS)
			&& furnace.getAttached(VillagerPlus.SMITH_FURNACE).getCount() == 2,
			"a parallel house can fund only its two missing real glass while an active school waits for panes");
		tickPaidGlass(level, pos, furnace, 450);
		check(SmithSmelting.deliverClaimedOutput(level, ref, furnace) == 2 && countOf(stock, Items.GLASS) == 3
			&& !SmithSmelting.workPlanMaterials(ctx, ref, stock) && countOf(stock, Items.SAND) == 4,
			"paid house windows reach storage once; fulfilled public glass cannot trigger further sand withdrawal");
		stock.setItem(2, new ItemStack(Items.GLASS, 6));
		check(!RecipeCrafting.craft(ctx, stock, null, stack -> stack.is(Items.GLASS_PANE), 8)
			&& countOf(stock, Items.GLASS) == 6 && countOf(stock, Items.GLASS_PANE) == 0,
			"concurrent pane order cannot consume the real glass awaiting house freight");
		data.buildProjects.remove(house);
		check(RecipeCrafting.craft(ctx, stock, null, stack -> stack.is(Items.GLASS_PANE), 8)
			&& countOf(stock, Items.GLASS) == 0 && countOf(stock, Items.GLASS_PANE) == 16,
			"real pane crafting resumes after the direct house order clears");
		return 4;
	}

	private static void tickPaidGlass(ServerLevel level, BlockPos pos, FurnaceBlockEntity furnace, int limit) {
		for (int tick = 0; tick < limit && !furnace.getItem(0).isEmpty(); tick++) {
			net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity.serverTick(level, pos, level.getBlockState(pos), furnace);
		}
	}

	private static de.villagerplus.village.VillageData.BuildProject glassProject(String type, BlockPos pos, List<String> wanted) {
		return new de.villagerplus.village.VillageData.BuildProject(type, pos, 0, 0, 0, java.util.Optional.empty(), 0L,
			java.util.Optional.empty(), 0L, wanted, de.villagerplus.village.VillageData.ProjectHaul.empty(),
			java.util.Optional.empty(), java.util.Optional.empty(), java.util.Optional.empty(), false, false);
	}

	private static List<ContainerSnapshot> snapshot(List<Container> containers) {
		List<ContainerSnapshot> saved = new ArrayList<>();
		for (Container container : containers) {
			List<ItemStack> items = new ArrayList<>();
			for (int slot = 0; slot < container.getContainerSize(); slot++) items.add(container.getItem(slot).copy());
			saved.add(new ContainerSnapshot(container, items));
		}
		return saved;
	}

	private static void restore(List<ContainerSnapshot> snapshots) {
		for (ContainerSnapshot snapshot : snapshots) {
			for (int slot = 0; slot < snapshot.items().size(); slot++) snapshot.container().setItem(slot, snapshot.items().get(slot).copy());
			snapshot.container().setChanged();
		}
	}

	private record ContainerSnapshot(Container container, List<ItemStack> items) { }

	private static List<Container> deliveryStores(ServerLevel level, VillageRef ref, ItemStack output) {
		String special = Specials.depotType(output);
		if (special != null) return Specials.containers(level, ref, special);
		List<Container> stores = new ArrayList<>();
		Container home = ref.chest(level);
		if (home != null) stores.add(home);
		stores.addAll(Lager.containers(level, ref.data()));
		return stores;
	}

	private static int countOf(Container container, net.minecraft.world.item.Item item) {
		return JobUtil.count(container, stack -> stack.is(item));
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new IllegalStateException("SMITH SMELTING CHECK FAILED: " + message);
	}
}
