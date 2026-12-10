package de.villagerplus.job;

import de.villagerplus.VillagerMemory;
import de.villagerplus.VillagerPlus;
import de.villagerplus.build.Blueprints;
import de.villagerplus.dev.Checks090;
import de.villagerplus.village.Specials;
import de.villagerplus.village.StockPolicy;
import de.villagerplus.village.VillageRef;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Fixture checks for the P4 food chain (m11 hunger): remote field harvest, the pre-granary food bridge and the farm-plan
 * priority of a pen without a site. Synthetic fixtures; not evidence for a natural village.
 */
public final class FoodChainChecks {
	private FoodChainChecks() { }

	public static int run(ServerLevel level, BlockPos at) {
		int checks = 0;
		level.getChunkAt(at);
		Map<BlockPos, BlockState> before = new LinkedHashMap<>();
		Villager carrier = null;
		Map<String, Integer> oldPolicies = null;
		VillageRef ref = null;
		try {
			ref = Checks090.fixtureForEquipment(level, at);
			oldPolicies = ref.bellEntity().getAttachedOrElse(VillagerPlus.STOCK_POLICIES, Map.of());
			ref.bellEntity().setAttached(VillagerPlus.STOCK_POLICIES, Map.of());
			// ---- remote field cells and the nearest ripe crop
			BlockPos ripe = at.east(60), young = at.east(61), far = at.east(110), bare = at.east(62);
			for (BlockPos p : new BlockPos[] {ripe, young, far, bare}) level.getChunkAt(p);
			plant(level, before, ripe, 7);
			plant(level, before, young, 2);
			plant(level, before, far, 7);
			remember(level, before, bare.below());
			remember(level, before, bare);
			level.setBlock(bare.below(), Blocks.DIRT.defaultBlockState(), 3);
			level.setBlock(bare, Blocks.WHEAT.defaultBlockState(), 3);
			FarmerJob.clearCropScans();
			List<BlockPos> cells = FarmerJob.villageCropCells(level, ref);
			check(cells.contains(ripe) && cells.contains(young)
				&& !cells.contains(far) && !cells.contains(bare),
				"the village crop scan lists planted field cells inside the scan radius, not far-away or unsoiled crops"); checks++;
			check(ripe.equals(FarmerJob.nearestRipeVillageCrop(level, ref, at, List.of())),
				"a farmer without job site or work memory finds the ripe generated-field crop 60 blocks away, not the unripe one"); checks++;
			level.setBlock(ripe, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 0), 3);
			check(FarmerJob.nearestRipeVillageCrop(level, ref, at, List.of()) == null,
				"a harvested (replanted age 0) crop is not offered again until it ripens"); checks++;
			check(!de.villagerplus.build.Builder.penSiteRetryPending(ref, level.getGameTime())
				&& !de.villagerplus.build.Builder.penSiteRetryPending(null, level.getGameTime()),
				"a village without a failed pen search has no pen-site retry pending"); checks++;

			check(FarmerJob.keepHarvesting(true, 1, true) && FarmerJob.keepHarvesting(true, 5, true)
				&& !FarmerJob.keepHarvesting(true, 6, true) && !FarmerJob.keepHarvesting(true, 3, false)
				&& !FarmerJob.keepHarvesting(false, 3, true) && !FarmerJob.keepHarvesting(true, 0, true),
				"a deficit farmer keeps harvesting a small load while ripe crops remain and delivers a full batch or the last load"); checks++;
			JobState batching = new JobState();
			check(FarmerJob.cropBatchWindowOpen(batching, 100, true, 1, false)
				&& FarmerJob.cropBatchWindowOpen(batching, 699, true, 2, false)
				&& !FarmerJob.cropBatchWindowOpen(batching, 700, true, 3, false)
				&& !FarmerJob.cropBatchWindowOpen(batching, 900, true, 3, false),
				"a small harvest cannot keep restarting its wait window when an extra crop ripens or a route is retried"); checks++;
			check(!FarmerJob.cropBatchWindowOpen(batching, 901, true, 0, false)
				&& FarmerJob.cropBatchWindowOpen(batching, 902, true, 1, false)
				&& !FarmerJob.cropBatchWindowOpen(batching, 903, true, 1, true),
				"an emptied crop load starts a fresh batch but an existing delivery always takes priority"); checks++;
			net.minecraft.world.SimpleContainer woodStock = new net.minecraft.world.SimpleContainer(9);
			check(FarmerJob.woodSignature(List.of(woodStock)) == 0, "an empty depot has no fence wood"); checks++;
			woodStock.setItem(0, new ItemStack(Items.OAK_LOG, 3));
			woodStock.setItem(1, new ItemStack(Items.SPRUCE_PLANKS, 5));
			woodStock.setItem(2, new ItemStack(Items.STICK, 2));
			woodStock.setItem(3, new ItemStack(Items.OAK_FENCE, 4));
			woodStock.setItem(4, new ItemStack(Items.COBBLESTONE, 40));
			check(FarmerJob.woodSignature(List.of(woodStock)) == 14, "the fence-wood signature counts logs, planks, sticks and fences only"); checks++;

			// ---- pre-granary food bridge
			BlockPos chestPos = ref.chestPos(level);
			Container chest = HopperBlockEntity.getContainerAt(level, chestPos);
			chest.clearContent();
			check(HopperBlockEntity.addItem(null, chest, new ItemStack(Items.BREAD, 1), null).getCount() == 1,
				"direct hopper insertion of food stays refused at the registered public chest"); checks++;
			ItemStack nonFood = StockPolicy.insertFoodBridge(level, ref, chest, new ItemStack(Items.OAK_LOG, 4));
			check(nonFood.getCount() == 4 && JobUtil.count(chest, s -> s.is(Items.OAK_LOG)) == 0,
				"the food bridge never accepts construction material"); checks++;
			ItemStack bridged = StockPolicy.insertFoodBridge(level, ref, chest, new ItemStack(Items.BREAD, 4));
			check(bridged.isEmpty() && JobUtil.count(chest, s -> s.is(Items.BREAD)) == 4,
				"the food bridge moves a real food stack into the public chest"); checks++;
			check(HopperBlockEntity.addItem(null, chest, new ItemStack(Items.BREAD, 1), null).getCount() == 1,
				"the bridge closes again: direct food insertion is still refused afterwards"); checks++;
			ItemStack capped = StockPolicy.insertFoodBridge(level, ref, chest, new ItemStack(Items.BREAD, 64));
			check(capped.getCount() == 20 && JobUtil.count(chest, s -> s.is(Items.BREAD)) == 48
				&& StockPolicy.foodBridgeRoom(level, ref) == 0,
				"the food bridge stops at its per-village cap and returns the remainder"); checks++;
			chest.clearContent();
			ref.bellEntity().setAttached(VillagerPlus.STOCK_POLICIES, Map.of("minecraft:bread", 2));
			ItemStack policy = StockPolicy.insertFoodBridge(level, ref, chest, new ItemStack(Items.BREAD, 4));
			check(policy.getCount() == 2 && JobUtil.count(chest, s -> s.is(Items.BREAD)) == 2,
				"a saved stock-policy target limits the food bridge"); checks++;
			ref.bellEntity().setAttached(VillagerPlus.STOCK_POLICIES, Map.of());
			chest.clearContent();

			// ---- the real delivery path (JobUtil.depositSurplus) of a carrier
			for (int dx = -4; dx <= 4; dx++) for (int dz = -4; dz <= 4; dz++) {
				if (dx == 0 && dz == 0) continue;
				BlockPos floor = chestPos.offset(dx, -1, dz);
				remember(level, before, floor);
				remember(level, before, floor.above());
				remember(level, before, floor.above(2));
				level.setBlock(floor, Blocks.STONE.defaultBlockState(), 3);
				level.setBlock(floor.above(), Blocks.AIR.defaultBlockState(), 3);
				level.setBlock(floor.above(2), Blocks.AIR.defaultBlockState(), 3);
			}
			carrier = EntityTypes.VILLAGER.spawn(level, chestPos.south(2), EntitySpawnReason.COMMAND);
			if (carrier == null) throw new IllegalStateException("food chain carrier did not spawn");
			carrier.addTag("vp090_fixture");
			carrier.setNoAi(true);
			carrier.setInvulnerable(true);
			VillagerMemory memory = carrier.getAttachedOrCreate(VillagerPlus.MEMORY);
			memory.name = "FoodCarrier";

			// A seed carrier with one established field keeps harvesting while a ripe crop remains.
			// Its seed check and harvest selection formerly performed the same real remote scan twice.
			int farmsBeforeScan = ref.data().farms;
			try {
				ref.data().farms = 1;
				level.setBlock(ripe, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7), 3);
				carrier.getInventory().setItem(0, new ItemStack(Items.WHEAT_SEEDS));
				int[] searches = {0};
				BlockPos[] found = {null};
				var harvest = new Ctx(level, carrier, new JobState(), memory, ref, level.getGameTime());
				new FarmerJob().primary(harvest, ctx -> {
					searches[0]++;
					found[0] = FarmerJob.find(ctx);
					return found[0];
				});
				check(searches[0] == 1 && ripe.equals(found[0]),
					"seed batching and harvest selection share one actual remote crop search [searches=" + searches[0] + ", crop=" + found[0] + "]"); checks++;
				check(level.getBlockState(ripe).getValue(CropBlock.AGE) == 7 && chest.isEmpty()
					&& JobUtil.count(carrier.getInventory(), stack -> stack.is(Items.WHEAT_SEEDS)) == 1,
					"remote crop selection does not harvest before arrival or start an unnecessary seed delivery"); checks++;
			} finally {
				ref.data().farms = farmsBeforeScan;
				carrier.getInventory().setItem(0, ItemStack.EMPTY);
				level.setBlock(ripe, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 0), 3);
				JobUtil.clearLongRoute(carrier);
				carrier.getBrain().eraseMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET);
			}
			var village = net.minecraft.core.GlobalPos.of(level.dimension(), ref.bell());
			memory.cropDeliveryVillage = Optional.of(village);
			var memoryOps = net.minecraft.resources.RegistryOps.create(com.mojang.serialization.JsonOps.INSTANCE, level.registryAccess());
			var serialized = VillagerMemory.CODEC.encodeStart(memoryOps, memory).getOrThrow();
			var reloaded = VillagerMemory.CODEC.parse(memoryOps, serialized).getOrThrow();
			long now = level.getGameTime();
			check(reloaded.cropDeliveryVillage.equals(Optional.of(village))
				&& FarmerJob.cropDeliveryInProgress(new Ctx(level, carrier, new JobState(), reloaded, ref, now))
				&& !FarmerJob.keepHarvesting(true, 5, true, true),
				"a five-unit deficit delivery resumes after reload even when fresh crops are ripe"); checks++;
			check(!FarmerJob.cropDeliveryInProgress(new Ctx(level, carrier, new JobState(), reloaded, null, now))
				&& reloaded.cropDeliveryVillage.isEmpty() && FarmerJob.keepHarvesting(true, 5, true, false),
				"leaving the committed village clears the route and restores ordinary crop batching"); checks++;
			memory.cropDeliveryVillage = Optional.empty();
			carrier.getInventory().setItem(0, new ItemStack(Items.BREAD, 5));
			carrier.getInventory().setItem(1, new ItemStack(Items.CARROT, 3));
			boolean delivered = deliver(level, ref, carrier, memory, level.getGameTime() + 10);
			check(delivered,
				"a farmer's harvest reaches the public chest through the real delivery path while no granary exists");
			checks++;
			check(JobUtil.count(carrier.getInventory(), Meals::isFood) == 0
				&& JobUtil.count(chest, s -> s.is(Items.BREAD)) == 5 && JobUtil.count(chest, s -> s.is(Items.CARROT)) == 3,
				"every carried food unit arrives as the same real stack (no food created or lost)"); checks++;

			// a registered granary with room still wins over the chest
			BlockPos granary = at.north(14);
			level.getChunkAt(granary);
			remember(level, before, granary.below());
			remember(level, before, granary);
			level.setBlock(granary.below(), Blocks.STONE.defaultBlockState(), 3);
			level.setBlock(granary, Blocks.CHEST.defaultBlockState(), 3);
			Specials.set(ref, Blueprints.GRANARY, granary);
			BlockPos[] trialDepots = {granary.offset(2, 1, -3), granary.offset(-2, 0, 3),
				granary.offset(2, 0, -3), granary.offset(1, 0, 3), granary.offset(10, 0, 0)};
			for (BlockPos pos : trialDepots) {
				level.getChunkAt(pos);
				remember(level, before, pos);
				level.setBlock(pos, Blocks.BARREL.defaultBlockState(), 3);
			}
			level.getBlockEntity(trialDepots[3]).setAttached(VillagerPlus.OWNER, carrier.getUUID());
			List<BlockPos> referenceDepots = new java.util.ArrayList<>();
			for (BlockPos pos : BlockPos.betweenClosed(granary.offset(-9, -2, -9), granary.offset(9, 8, 9))) {
				if (de.villagerplus.village.Lager.publicStorageAt(level, pos)) referenceDepots.add(pos.immutable());
			}
			check(Specials.locatedContainers(level, ref, Blueprints.GRANARY).stream().map(Specials.LocatedContainer::pos).toList()
					.equals(referenceDepots) && !referenceDepots.contains(trialDepots[3]) && !referenceDepots.contains(trialDepots[4]),
				"loaded block entity discovery matches original depot order and excludes owned and out-of-volume barrels"); checks++;
			for (BlockPos pos : trialDepots) level.setBlock(pos, before.get(pos), 3);

			Container pantry = HopperBlockEntity.getContainerAt(level, granary);
			pantry.clearContent();
			chest.clearContent();
			carrier.getInventory().setItem(0, new ItemStack(Items.BREAD, 5));
			carrier.getInventory().setItem(1, ItemStack.EMPTY);
			BlockPos granaryStand = granary.south(2);
			carrier.setPos(granaryStand.getX() + 0.5, granaryStand.getY(), granaryStand.getZ() + 0.5);
			for (int dx = -4; dx <= 4; dx++) for (int dz = -4; dz <= 4; dz++) {
				if (dx == 0 && dz == 0) continue;
				BlockPos floor = granary.offset(dx, -1, dz);
				remember(level, before, floor);
				remember(level, before, floor.above());
				remember(level, before, floor.above(2));
				level.setBlock(floor, Blocks.STONE.defaultBlockState(), 3);
				level.setBlock(floor.above(), Blocks.AIR.defaultBlockState(), 3);
				level.setBlock(floor.above(2), Blocks.AIR.defaultBlockState(), 3);
			}
			deliver(level, ref, carrier, memory, level.getGameTime() + 5000);
			check(JobUtil.count(pantry, s -> s.is(Items.BREAD)) == 5 && JobUtil.count(chest, s -> s.is(Items.BREAD)) == 0,
				"a registered granary with room still receives the food and the public chest stays free of it"); checks++;

			// A temporary loss of the central material chest must not disable an independent working granary.
			var rememberedChest = ref.data().chest;
			try {
				ref.data().chest = Optional.empty();
				check(JobUtil.communalDeliveryChest(new Ctx(level, carrier, new JobState(), memory, ref, level.getGameTime())) == null,
					"the physical granary test does not have a central or warehouse delivery fallback"); checks++;
				carrier.getInventory().setItem(0, new ItemStack(Items.CARROT, 2));
				deliver(level, ref, carrier, memory, level.getGameTime() + 5200);
				check(JobUtil.count(pantry, stack -> stack.is(Items.CARROT)) == 2
					&& JobUtil.count(carrier.getInventory(), stack -> stack.is(Items.CARROT)) == 0,
					"a real granary accepts the same crop stack even with no working central delivery chest"); checks++;
			} finally {
				ref.data().chest = rememberedChest;
			}

			pantry.clearContent();
			pantry.setItem(0, new ItemStack(Items.WHEAT, 8));
			FarmerJob farmer = new FarmerJob();
			long bakingTime = level.getGameTime() + 5500;
			carrier.setPos(chestPos.getX() + 0.5, chestPos.getY(), chestPos.getZ() + 2.5);
			farmer.secondary(new Ctx(level, carrier, new JobState(), memory, ref, bakingTime));
			check(JobUtil.count(pantry, s -> s.is(Items.WHEAT)) == 8 && JobUtil.count(pantry, s -> s.is(Items.BREAD)) == 0,
				"the farmer cannot change the granary inventory from the distant village chest"); checks++;

			carrier.setPos(granaryStand.getX() + 0.5, granaryStand.getY(), granaryStand.getZ() + 0.5);
			JobState farmerState = new JobState();
			Ctx baker = new Ctx(level, carrier, farmerState, memory, ref, bakingTime + 100);
			check(farmer.secondary(baker)
				&& JobUtil.count(pantry, s -> s.is(Items.WHEAT)) == 5
				&& JobUtil.count(pantry, s -> s.is(Items.BREAD)) == 1
				&& chest.isEmpty() && carrier.getInventory().isEmpty(),
				"normal farmer work turns three real wheat in the granary into edible bread stored there"); checks++;
			ref.bellEntity().setAttached(VillagerPlus.STOCK_POLICIES, Map.of("minecraft:bread", 1));
			farmer.secondary(new Ctx(level, carrier, new JobState(), memory, ref, bakingTime + 200));
			check(JobUtil.count(pantry, s -> s.is(Items.WHEAT)) == 5 && JobUtil.count(pantry, s -> s.is(Items.BREAD)) == 1,
				"the village bread target prevents overproduction and preserves the wheat"); checks++;
			ref.bellEntity().setAttached(VillagerPlus.STOCK_POLICIES, Map.of());

			for (int slot = 0; slot < pantry.getContainerSize(); slot++) pantry.setItem(slot, new ItemStack(Items.WHEAT, 64));
			pantry.setItem(0, new ItemStack(Items.WHEAT, 63));
			carrier.getInventory().setItem(0, new ItemStack(Items.CARROT));
			carrier.getInventory().setItem(1, new ItemStack(Items.WHEAT));
			var mixedState = new JobState();
			boolean committed = false;
			for (int attempt = 0; attempt < 20 && !committed; attempt++) {
				var mixed = new Ctx(level, carrier, mixedState, memory, ref, bakingTime + 250 + attempt);
				var result = JobUtil.depositSurplusOutcome(mixed, stack -> stack.is(Items.WHEAT) || stack.is(Items.CARROT), 1, 0);
				committed = result == JobUtil.DepositOutcome.DELIVERED;
				if (!committed && mixedState.target != null) {
					BlockPos stand = mixedState.target;
					carrier.setPos(stand.getX() + 0.5, stand.getY(), stand.getZ() + 0.5);
				}
			}
			check(committed && pantry.getItem(0).is(Items.WHEAT) && pantry.getItem(0).getCount() == 64
				&& JobUtil.count(carrier.getInventory(), stack -> stack.is(Items.WHEAT)) == 0
				&& JobUtil.count(carrier.getInventory(), stack -> stack.is(Items.CARROT)) == 1 && chest.isEmpty(),
				"a mixed harvest fills the matching granary stack before using any material overflow"); checks++;
			pantry.setItem(0, ItemStack.EMPTY);
			check(deliver(level, ref, carrier, memory, bakingTime + 275)
				&& JobUtil.count(pantry, stack -> stack.is(Items.CARROT)) == 1 && chest.isEmpty(),
				"the retained crop reaches the same granary after a compatible slot becomes available"); checks++;

			// a full granary overflows into the bridge instead of leaving the food in the farmer's pocket
			for (int slot = 0; slot < pantry.getContainerSize(); slot++) pantry.setItem(slot, new ItemStack(Items.WHEAT, 64));
			farmer.secondary(new Ctx(level, carrier, new JobState(), memory, ref, bakingTime + 300));
			check(JobUtil.count(pantry, s -> s.is(Items.WHEAT)) == 64 * pantry.getContainerSize()
				&& JobUtil.count(pantry, s -> s.is(Items.BREAD)) == 0,
				"granary baking preserves all wheat when the output has nowhere to go"); checks++;
			carrier.getInventory().setItem(0, new ItemStack(Items.BREAD, 5));
			carrier.setPos(chestPos.getX() + 0.5, chestPos.getY(), chestPos.getZ() + 2.5);
			deliver(level, ref, carrier, memory, level.getGameTime() + 10000);
			check(JobUtil.count(chest, s -> s.is(Items.BREAD)) == 5 && JobUtil.count(carrier.getInventory(), s -> s.is(Items.BREAD)) == 0,
				"a full granary overflows into the capped public food bridge"); checks++;
			checks += alternateGranaryStands(level, ref, carrier, memory, granary, pantry, chest, before, bakingTime + 30000);
			return checks;
		} finally {
			if (carrier != null) carrier.discard();
			if (ref != null) {
				Specials.remove(ref, Blueprints.GRANARY);
				ref.bellEntity().setAttached(VillagerPlus.STOCK_POLICIES, oldPolicies == null ? Map.of() : oldPolicies);
				Container chest = HopperBlockEntity.getContainerAt(level, ref.chestPos(level));
				if (chest != null) chest.clearContent();
			}
			FarmerJob.clearCropScans();
			before.forEach((pos, state) -> level.setBlock(pos, state, 3));
		}
	}

	/** Runs the delivery until the carrier holds no food or 60 attempts passed; the carrier is set on each stand the way a walk would. */
	private static int alternateGranaryStands(ServerLevel level, VillageRef ref, Villager carrier, VillagerMemory memory,
			BlockPos origin, Container nearest, Container central, Map<BlockPos, BlockState> before, long now) {
		BlockPos second = origin.east(8);
		nearest.clearContent();
		central.clearContent();
		for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) {
			BlockPos feet = second.offset(x, 0, z);
			level.getChunkAt(feet);
			remember(level, before, feet.below());
			remember(level, before, feet);
			remember(level, before, feet.above());
			level.setBlock(feet.below(), Blocks.STONE.defaultBlockState(), 3);
			level.setBlock(feet, Blocks.AIR.defaultBlockState(), 3);
			level.setBlock(feet.above(), Blocks.AIR.defaultBlockState(), 3);
		}
		level.setBlock(second, Blocks.BARREL.defaultBlockState(), 3);
		Container alternate = HopperBlockEntity.getContainerAt(level, second);
		check(alternate != null, "an alternate public barrel has a real inventory");
		alternate.clearContent();
		overheadNoStand(level, before, origin);
		carrier.getInventory().clearContent();
		carrier.getInventory().setItem(0, new ItemStack(Items.CARROT, 3));
		carrier.getInventory().setItem(1, new ItemStack(Items.BREAD, 2));
		carrier.setPos(second.getX() + 4.5, second.getY(), second.getZ() + 3.5);
		JobState route = new JobState();
		Ctx c = new Ctx(level, carrier, route, memory, ref, now);
		check(JobUtil.sharedStandSpot(c, origin, 4.0) == null, "the nearest room has no loaded legal interaction stand");
		check(JobUtil.depositSurplusOutcome(c, Meals::isFood, 1, 0) == JobUtil.DepositOutcome.EN_ROUTE
			&& route.target != null && route.target.distSqr(second) <= 16.0 && alternate.isEmpty(),
			"the closer blocked barrel is bypassed but nothing is transferred before arrival");
		BlockPos stand = route.target;
		check(JobUtil.depositSurplusOutcome(new Ctx(level, carrier, route, memory, ref, now + 20), Meals::isFood, 1, 0)
			== JobUtil.DepositOutcome.EN_ROUTE && stand.equals(route.target) && alternate.isEmpty(),
			"the alternate stand remains leased even after the time-based stand preference rotates");
		carrier.setPos(stand.getX() + 0.5, stand.getY(), stand.getZ() + 0.5);
		check(JobUtil.depositSurplusOutcome(new Ctx(level, carrier, route, memory, ref, now + 40), Meals::isFood, 1, 0)
			== JobUtil.DepositOutcome.DELIVERED && nearest.isEmpty() && central.isEmpty()
			&& JobUtil.count(alternate, stack -> stack.is(Items.CARROT)) == 3
			&& JobUtil.count(alternate, stack -> stack.is(Items.BREAD)) == 2 && carrier.getInventory().isEmpty(),
			"the safe alternate barrel receives exactly three carried carrots and two bread, without bridging");
		overheadNoStand(level, before, second);
		carrier.getInventory().setItem(0, new ItemStack(Items.CARROT, 2));
		var blocked = new Ctx(level, carrier, new JobState(), memory, ref, now + 250);
		check(JobUtil.depositSurplusOutcome(blocked, stack -> stack.is(Items.CARROT), 1, 0) == JobUtil.DepositOutcome.UNAVAILABLE
			&& blocked.st().depositBlockedUntil > blocked.now() && nearest.isEmpty() && central.isEmpty()
			&& JobUtil.count(alternate, stack -> stack.is(Items.CARROT)) == 3
			&& JobUtil.count(alternate, stack -> stack.is(Items.BREAD)) == 2
			&& JobUtil.count(carrier.getInventory(), stack -> stack.is(Items.CARROT)) == 2,
			"two blocked but compatible barrels keep every carried crop, without overflow or remote insertion");
		System.out.println("VP_G04_DEPOT_STAND alternateCarrots=3 alternateBread=2 bothBlockedRetained=2");
		return 6;
	}

	/** Put the heightmap surfaces outside the four-block interaction radius without affecting stock cells. */
	private static void overheadNoStand(ServerLevel level, Map<BlockPos, BlockState> before, BlockPos origin) {
		for (int dx = -3; dx <= 3; dx++) for (int dz = -3; dz <= 3; dz++) {
			BlockPos roof = origin.offset(dx, 7, dz);
			level.getChunkAt(roof);
			remember(level, before, roof);
			level.setBlock(roof, Blocks.STONE.defaultBlockState(), 3);
		}
	}

	private static boolean deliver(ServerLevel level, VillageRef ref, Villager carrier, VillagerMemory memory, long start) {
		JobState state = JobManager.state(carrier);
		state.clearTarget();
		state.depositBlockedUntil = 0;
		state.cooldownUntil = 0;
		state.walkStart = 0;
		for (int attempt = 0; attempt < 60; attempt++) {
			Ctx ctx = new Ctx(level, carrier, state, memory, ref, start + attempt);
			state.cooldownUntil = 0;
			boolean busy = JobUtil.depositSurplus(ctx, Meals::isFood, 1, 0);
			if (JobUtil.count(carrier.getInventory(), Meals::isFood) == 0) return true;
			if (state.target != null) carrier.setPos(state.target.getX() + 0.5, state.target.getY(), state.target.getZ() + 0.5);
			if (!busy && state.depositBlockedUntil > ctx.now()) return false;
		}
		return JobUtil.count(carrier.getInventory(), Meals::isFood) == 0;
	}

	private static void plant(ServerLevel level, Map<BlockPos, BlockState> before, BlockPos crop, int age) {
		remember(level, before, crop.below());
		remember(level, before, crop);
		level.setBlock(crop.below(), Blocks.FARMLAND.defaultBlockState(), 3);
		level.setBlock(crop, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, age), 3);
	}

	private static void remember(ServerLevel level, Map<BlockPos, BlockState> before, BlockPos pos) {
		before.putIfAbsent(pos.immutable(), level.getBlockState(pos));
	}

	private static void check(boolean ok, String message) {
		if (!ok) throw new IllegalStateException("FOOD CHAIN CHECK FAILED: " + message);
	}
}
