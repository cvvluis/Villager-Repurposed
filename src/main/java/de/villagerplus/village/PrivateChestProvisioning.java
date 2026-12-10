package de.villagerplus.village;

import de.villagerplus.Config;
import de.villagerplus.VillagerMemory;
import de.villagerplus.VillagerPlus;
import de.villagerplus.build.HouseTemplate;
import de.villagerplus.build.Blueprints;
import de.villagerplus.job.Meals;
import de.villagerplus.world.LoadedColumns;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.AABB;

/** Pays for one owner-marked house chest from the village's real, public stock. */
public final class PrivateChestProvisioning {
	private PrivateChestProvisioning() { }

	private static final int HOME_INTERIOR_SCAN_RADIUS = 5;
	private static final int MAX_HOME_INTERIOR_CELLS = 512;
	private static final int MAX_FREESTANDING_ROOM_COLUMNS = 64;
	private static final int MAX_INTERIOR_STAIR_RISE = 6;
	private static final int MAX_LOWER_CIRCULATION_BEDS = 16;
	private static final int MAX_EXTERIOR_PORCH_DEPTH = 4;
	private static final int MAX_HOME_VILLAGE_STARTS = 32;
	private static final int MAX_HOME_VILLAGE_PIECES = 1024;
	private static final int MAX_HOME_WALL_RAY = HOME_INTERIOR_SCAN_RADIUS + 2;
	private static final int HOME_FOOD_RESERVE = 4;
	private enum ExistingChest { FOUND, NONE, INCOMPLETE_SCAN, UNSAFE }
	private record HomeInterior(Set<BlockPos> cells, boolean bounded, HouseTemplate.Footprint footprint,
			boolean generated, boolean verifiedPiece, StairRoute lowerRoute, LowerCirculation lowerCirculation) {
		HomeInterior(Set<BlockPos> cells, boolean bounded, HouseTemplate.Footprint footprint,
				boolean generated, boolean verifiedPiece, StairRoute lowerRoute) {
			this(cells,bounded,footprint,generated,verifiedPiece,lowerRoute,null);
		}
		BlockPos lowerDoor() { return lowerRoute == null ? null : lowerRoute.door(); }
	}
	private record HomeWalkCell(BlockPos pos, Direction ascent) { }
	private record LowerPortal(BlockPos door, BlockPos interior, BlockPos exterior) { }
	private record StairRoute(BlockPos door, Set<BlockPos> mouths, Set<BlockPos> reachableUpperFloor) { }
	private record HomeMetadata(boolean complete, HouseTemplate.Footprint footprint) { }
	private record UpperExit(BlockPos bed, Set<BlockPos> floor, Set<BlockPos> relevantLowerCells) { }
	/** Read-only-world caches for one scan/placement attempt, not retained across ticks or commits. */
	private static final class LowerCirculation {
		Set<BlockPos> doorFloor;
		List<UpperExit> upperExits;
		boolean tooManyBeds;
		final Map<BlockPos,Boolean> candidates = new java.util.HashMap<>();
	}

	@FunctionalInterface
	interface RoomValidation {
		boolean checked(ServerLevel level, BlockPos pos, BlockPos bed, BlockPos door, UUID owner);
	}


	/**
	 * Attempts a bounded home scan and chest placement. Housing.update calls this on its normal resident interval;
	 * a persistent Fabric attachment records an unfulfilled request even before a valid home exists. It survives entity
	 * unload/save, and the same housing path retries after a bed, safe space, or public chest stock becomes available.
	 * False means no chest stock was consumed; the pending marker may still have been updated.
	 */
	public static boolean ensure(ServerLevel level, Villager villager, VillagerMemory memory, VillageRef village) {
		return ensure(level, villager, memory, village, PrivateChestProvisioning::validOwnedHomeChest);
	}

	static boolean ensure(ServerLevel level, Villager villager, VillagerMemory memory, VillageRef village,
			RoomValidation validateRoom) {
		if (!Config.PRIVATE_CHESTS || level == null || villager == null || memory == null || !villager.isAlive()) return false;
		Optional<GlobalPos> home = villager.getBrain().getMemory(MemoryModuleType.HOME);
		BlockPos bed = memory.homeBed.orElse(null);
		if (home.isEmpty() || !home.get().dimension().equals(level.dimension()) || bed == null || !home.get().pos().equals(bed)) {
			// Keep a loaded, verified owner chest as the migration source while HOME is temporarily absent
			// or being reassigned. Once a valid anchor returns, rememberExisting either reuses it or moves
			// it into that home's proven interior. Never let an unverified pointer survive this branch.
			BlockPos remembered = memory.homeChest.orElse(null);
			if (remembered != null && de.villagerplus.world.LoadedColumns.ready(level, remembered)
				&& (!(level.getBlockState(remembered).getBlock() instanceof ChestBlock)
					|| !Ownership.isOwnedBy(level, remembered, villager.getUUID()))) {
				memory.homeChest = Optional.empty();
			}
			setPending(villager, true);
			return recordOutcome(level, villager, village, "noCurrentHome", false);
		}
		// Unlike a transient JobState timer, this attachment survives entity unload/save.
		setPending(villager, true);
		BlockPos door = memory.homeDoor.orElse(null);
		if (!de.villagerplus.world.LoadedColumns.ready(level, bed) || (door != null && !de.villagerplus.world.LoadedColumns.ready(level, door)))
			return recordOutcome(level, villager, village, "anchorUnloaded", false);
		if (!(level.getBlockState(bed).getBlock() instanceof BedBlock)
			|| (door != null && (!(level.getBlockState(door).getBlock() instanceof DoorBlock)
				|| level.getBlockState(door).getValue(DoorBlock.HALF) != net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER))) {
			memory.homeChest = Optional.empty();
			return recordOutcome(level, villager, village, "anchorInvalid", false);
		}
		ExistingChest existingChest = rememberExisting(level, villager.getUUID(), memory, bed, door, validateRoom);
		boolean lowerDoorRequired = door == null || door.getY() < bed.getY();
		if (existingChest == ExistingChest.FOUND) {
			BlockPos homeChest = memory.homeChest.orElseThrow();
			boolean supplied = finishVerifiedChest(level, villager, village, homeChest);
			setPending(villager, !supplied);
			return recordOutcome(level, villager, village, !supplied ? "ownerChanged"
				: lowerDoorRequired ? "reusedUpperRoom" : "reused", supplied);
		}
		// A loaded subset cannot prove that no owned chest exists in the home's nearby chunk columns.
		// Keep both the saved location and the paid public stock untouched until the whole bounded scan is readable.
		if (existingChest != ExistingChest.NONE)
			return recordOutcome(level, villager, village, "ownedScan_" + existingChest.name(), false);
		if (village == null) return false;
		UUID owner = villager.getUUID();

		BlockPos placement = findPlacement(level, bed, door);
		if (placement == null) return recordOutcome(level, villager, village, "noSafeInteriorSlot", false);
		Source source = takePublicChest(level, village);
		if (source == null) return recordOutcome(level, villager, village, lowerDoorRequired ? "upperRoomNoPublicChestItem" : "noPublicChestItem", false);

		// Recheck after reserving stock. Server-thread execution makes this transaction atomic with respect to other mod ticks.
		if (!validPlacement(level, placement, bed, door)) {
			source.refund();
			return false;
		}
		Direction facing = placement.equals(bed) ? Direction.NORTH : Sites.facingTowards(placement, bed);
		BlockState chest = net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, facing);
		if (!level.setBlock(placement, chest, 3)) {
			source.refund();
			return false;
		}
		BlockEntity entity = level.getBlockEntity(placement);
		if (entity == null || !(level.getBlockState(placement).getBlock() instanceof ChestBlock)) {
			level.setBlock(placement, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
			source.refund();
			return false;
		}
		entity.setAttached(VillagerPlus.OWNER, owner);
		entity.setChanged();
		// Validate the actual owner-marked block in the world before clearing the saved request.
		// If placement or a world update changed the candidate, remove it and restore the paid stock.
		if (!validateRoom.checked(level, placement, bed, door, owner)) {
			discardMigrationTarget(level, placement);
			memory.homeChest = Optional.empty();
			setPending(villager, true);
			source.refund();
			return false;
		}
		memory.homeChest = Optional.of(placement.immutable());
		boolean supplied = finishVerifiedChest(level, villager, village, placement);
		setPending(villager, !supplied);
		return recordOutcome(level, villager, village, !supplied ? "placedSuppliesDeferred"
			: lowerDoorRequired ? "placedUpperRoom" : "placed", true);
	}

	/**
	 * Called only after this synchronous ensure call proved the room geometry, with no block writes here.
	 * Keep checking loaded single-chest ownership and the same block-entity identity between parts.
	 * Do not retain the geometry authorization across calls, world ticks, or placement/migration.
	 */
	private static boolean finishVerifiedChest(ServerLevel level, Villager villager, VillageRef village, BlockPos pos) {
		UUID owner = villager.getUUID();
		ChestBlockEntity chest = ownedSingleChest(level, pos, owner);
		if (chest == null) return false;
		labelPrivateChest(chest, villager);
		if (ownedSingleChest(level, pos, owner) != chest) return false;
		transferPersonalItems(villager, chest);
		if (ownedSingleChest(level, pos, owner) != chest) return false;
		provisionHomeFood(level, village, chest);
		return ownedSingleChest(level, pos, owner) == chest;
	}

	private static boolean recordOutcome(ServerLevel level, Villager villager, VillageRef village, String outcome, boolean result) {
		de.villagerplus.dev.G02SupplyTrace.homeChestOutcome(level, villager, village, outcome);
		return result;
	}

	/** Call only for a verified private home chest. Preserve every existing title, item and lock. */
	private static void labelPrivateChest(BlockEntity entity, Villager villager) {
		if (!(entity instanceof ChestBlockEntity chest) || chest.getCustomName() != null
			|| villager.getCustomName() == null || villager.getCustomName().getString().isBlank()) return;
		var name = net.minecraft.network.chat.Component.translatable("gui.villagerplus.private_home_chest", villager.getCustomName());
		var patch = net.minecraft.core.component.DataComponentPatch.builder()
			.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, name).build();
		chest.applyComponents(chest.collectComponents(), patch);
		chest.setChanged();
	}

	/** Moves only miscellaneous items already owned by the resident; food and job stock remain available to routines. */
	private static void transferPersonalItems(Villager villager, ChestBlockEntity chest) {
		if (chest.getAttachedOrElse(VillagerPlus.PRIVATE_CHEST_PERSONAL_ITEMS, false)) return;

		Container inventory = villager.getInventory();
		boolean movedAny = false;
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			ItemStack stack = inventory.getItem(slot);
			if (!personalInventoryItem(stack)) continue;
			ItemStack removed = inventory.removeItem(slot, stack.getCount());
			if (removed.isEmpty()) continue;
			ItemStack remainder = HopperBlockEntity.addItem(null, chest, removed, null);
			movedAny |= removed.getCount() > remainder.getCount();
			if (!remainder.isEmpty()) {
				// The source slot was emptied before insertion, so returning the remainder cannot overwrite goods.
				inventory.setItem(slot, remainder);
			}
		}
		inventory.setChanged();
		chest.setChanged();
		boolean personalItemsRemain = false;
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			ItemStack stack = inventory.getItem(slot);
			if (personalInventoryItem(stack)) {
				personalItemsRemain = true;
				break;
			}
		}
		if (movedAny && !personalItemsRemain) {
			chest.setAttached(VillagerPlus.PRIVATE_CHEST_PERSONAL_ITEMS, true);
			chest.setChanged();
		}
	}

	private static boolean personalInventoryItem(ItemStack stack) {
		return !stack.isEmpty() && StockPolicy.category(stack.getItem()) == StockPolicy.Category.OTHER
			&& !StockPolicy.isRawSmeltingSupply(stack.getItem());
	}

	/** Keeps a small, paid food buffer in verified resident storage; only real public granary stock is moved. */
	private static void provisionHomeFood(ServerLevel level, VillageRef village, ChestBlockEntity destination) {
		if (village == null) return;
		int food = 0;
		for (int slot = 0; slot < destination.getContainerSize(); slot++) {
			ItemStack stack = destination.getItem(slot);
			if (Meals.isFood(stack)) food += stack.getCount();
		}
		int missing = HOME_FOOD_RESERVE - food;
		if (missing <= 0) return;
		for (Specials.LocatedContainer located : Specials.locatedContainers(level, village, Blueprints.GRANARY)) {
			Container source = located.container();
			if (source == destination) continue;
			for (int slot = 0; slot < source.getContainerSize() && missing > 0; slot++) {
				ItemStack stack = source.getItem(slot);
				if (!Meals.isFood(stack)) continue;
				int amount = Math.min(missing, stack.getCount());
				ItemStack removed = source.removeItem(slot, amount);
				if (removed.isEmpty()) continue;
				ItemStack remainder = HopperBlockEntity.addItem(null, destination, removed, null);
				int moved = removed.getCount() - remainder.getCount();
				if (!remainder.isEmpty()) {
					// removeItem may leave a partial stack in place, so merge the unaccepted share back
					// instead of overwriting that paid source remainder.
					ItemStack sourceRemainder = source.getItem(slot);
					if (sourceRemainder.isEmpty()) {
						source.setItem(slot, remainder);
					} else if (ItemStack.isSameItemSameComponents(sourceRemainder, remainder)
						&& sourceRemainder.getCount() + remainder.getCount() <= sourceRemainder.getMaxStackSize()) {
						sourceRemainder.grow(remainder.getCount());
					} else {
						ItemStack unreturned = HopperBlockEntity.addItem(null, source, remainder, null);
						if (!unreturned.isEmpty()) throw new IllegalStateException("Could not return untransferred private-chest food");
					}
					source.setChanged();
				}
				if (moved > 0) {
					missing -= moved;
					source.setChanged();
					destination.setChanged();
				}
			}
			if (missing <= 0) return;
		}
	}

	public static boolean isPending(Villager villager) {
		return villager != null && villager.getAttachedOrElse(VillagerPlus.PRIVATE_CHEST_PENDING, false);
	}

	/** Number of loaded residents in this village with an outstanding persisted private-chest request. */
	public static int pendingResidents(ServerLevel level, VillageRef village) {
		if (level == null || village == null) return 0;
		return Villages.residents(level, village, Config.VILLAGE_RADIUS,
			v -> isPending(v) && !Guests.isGuest(v)).size();
	}

	/** Chests already available to housing in the real, public central depot and material shed. */
	public static int publicChestStock(ServerLevel level, VillageRef village) {
		if (level == null || village == null) return 0;
		Map<BlockPos, Container> containers = new LinkedHashMap<>();
		for (BlockPos pos : Lager.materialChests(level, village)) {
			Container container = Lager.publicContainerAt(level, pos);
			if (container == null) continue;
			BlockPos key = pos;
			BlockState state = level.getBlockState(pos);
			if (state.getBlock() instanceof ChestBlock
				&& state.getValue(ChestBlock.TYPE) == net.minecraft.world.level.block.state.properties.ChestType.RIGHT) {
				key = pos.relative(ChestBlock.getConnectedDirection(state));
			}
			containers.putIfAbsent(key.immutable(), container);
		}
		int total = 0;
		for (Container container : containers.values()) {
			for (int slot = 0; slot < container.getContainerSize(); slot++) {
				ItemStack stack = container.getItem(slot);
				if (!stack.isEmpty() && stack.is(Items.CHEST)) total += stack.getCount();
			}
		}
		return total;
	}

	/** Chest target in the primary depot after accounting for stock already present in other public depots. */
	public static int targetPrimaryStock(int pendingResidents, int otherPublicChests) {
		if (pendingResidents <= 0) return 0;
		return Math.max(0, pendingResidents - Math.max(0, otherPublicChests));
	}

	private static void setPending(Villager villager, boolean pending) {
		villager.setAttached(VillagerPlus.PRIVATE_CHEST_PENDING, pending);
	}

	/** Finds or safely migrates the resident's one owned chest before any public stock can be charged. */
	private static ExistingChest rememberExisting(ServerLevel level, UUID owner, VillagerMemory memory, BlockPos currentBed,
			BlockPos door, RoomValidation validateRoom) {
		BlockPos remembered = memory.homeChest.orElse(null);
		if (remembered != null) {
			// Without a loaded source we cannot distinguish a real owner chest from a stale position.
			// Keep the pointer so the persisted request can retry rather than pay for a duplicate.
			if (!de.villagerplus.world.LoadedColumns.ready(level, remembered)) return ExistingChest.INCOMPLETE_SCAN;
			if (level.getBlockState(remembered).getBlock() instanceof ChestBlock
				&& Ownership.isOwnedBy(level, remembered, owner)) {
				if (validateRoom.checked(level, remembered, currentBed, door, owner)) {
					memory.homeChest = Optional.of(remembered.immutable());
					return ExistingChest.FOUND;
				}
				// A remembered owner chest can outlive its old home or sit outside the short local scan.
				// Migrate only that verified source; unsafe or unavailable destinations leave it retryable.
				BlockPos migrated = migrateOwnedChest(level, remembered, currentBed, door, owner);
				if (migrated == null) return ExistingChest.UNSAFE;
				memory.homeChest = Optional.of(migrated.immutable());
				return ExistingChest.FOUND;
			}
			memory.homeChest = Optional.empty();
		}
		HomeMetadata metadata = loadedHomeMetadata(level, currentBed);
		if (!metadata.complete() || !homeScanComplete(currentBed, pos -> LoadedColumns.ready(level, pos)))
			return ExistingChest.INCOMPLETE_SCAN;
		Set<BlockPos> ownedChests = new java.util.LinkedHashSet<>();
		for (BlockPos pos : BlockPos.betweenClosed(currentBed.offset(-HOME_INTERIOR_SCAN_RADIUS, -1, -HOME_INTERIOR_SCAN_RADIUS),
				currentBed.offset(HOME_INTERIOR_SCAN_RADIUS, 2, HOME_INTERIOR_SCAN_RADIUS))) {
			if (de.villagerplus.world.LoadedColumns.ready(level, pos) && level.getBlockState(pos).getBlock() instanceof ChestBlock
				&& nearCurrentHome(pos, currentBed)
				&& Ownership.isOwnedBy(level, pos, owner)) {
				ownedChests.add(pos.immutable());
			}
		}
		// Metadata homes may legitimately have a chest outside the legacy search radius.
		// Check the full candidate floor before paying for another chest if the saved pointer is absent.
		var footprint = metadata.footprint();
		if (footprint != null) {
			for (BlockPos pos : BlockPos.betweenClosed(footprint.minX() + 1, currentBed.getY(), footprint.minZ() + 1,
					footprint.maxX() - 1, currentBed.getY(), footprint.maxZ() - 1)) {
				if (level.getBlockState(pos).getBlock() instanceof ChestBlock && Ownership.isOwnedBy(level, pos, owner))
					ownedChests.add(pos.immutable());
			}
		}
		if (ownedChests.isEmpty()) return ExistingChest.NONE;
		if (ownedChests.size() > 1) {
			// More than one owner-marked chest makes the source of truth ambiguous. Never migrate or charge stock.
			memory.homeChest = Optional.empty();
			return ExistingChest.UNSAFE;
		}

		BlockPos existing = ownedChests.iterator().next();
		if (validateRoom.checked(level, existing, currentBed, door, owner)) {
			memory.homeChest = Optional.of(existing.immutable());
			return ExistingChest.FOUND;
		}
		BlockPos migrated = migrateOwnedChest(level, existing, currentBed, door, owner);
		if (migrated == null) {
			memory.homeChest = Optional.empty();
			return ExistingChest.UNSAFE;
		}
		memory.homeChest = Optional.of(migrated.immutable());
		return ExistingChest.FOUND;
	}

	/**
	 * Moves one verified owner chest into the bounded room. The source remains intact until the destination has
	 * received and verified every stack and the owner attachment; every failure path rolls back the destination.
	 */
	private static BlockPos migrateOwnedChest(ServerLevel level, BlockPos sourcePos, BlockPos bed, BlockPos door, UUID owner) {
		ChestBlockEntity source = ownedSingleChest(level, sourcePos, owner);
		if (source == null) return null;
		BlockState sourceState = level.getBlockState(sourcePos);
		CompoundTag sourceData = source.saveWithoutMetadata(level.registryAccess());
		List<ItemStack> sourceItems = snapshotContents(source);
		BlockPos targetPos = findPlacement(level, bed, door);
		if (targetPos == null || targetPos.equals(sourcePos) || !validPlacement(level, targetPos, bed, door)) return null;

		Direction facing = Sites.facingTowards(targetPos, bed);
		BlockState targetState = net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState()
			.setValue(ChestBlock.FACING, facing);
		if (!level.setBlock(targetPos, targetState, 3)) return null;
		BlockEntity targetEntity = level.getBlockEntity(targetPos);
		if (!(targetEntity instanceof ChestBlockEntity target)) {
			discardMigrationTarget(level, targetPos);
			return null;
		}

		try {
			target.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), sourceData.copy()));
			target.setAttached(VillagerPlus.OWNER, owner);
			target.setChanged();
		} catch (RuntimeException transferFailure) {
			discardMigrationTarget(level, targetPos);
			return null;
		}

		if (level.getBlockEntity(targetPos) != target
			|| !validOwnedHomeChest(level, targetPos, bed, door, owner)
			|| !contentsMatch(target, sourceItems)
			|| ownedSingleChest(level, sourcePos, owner) != source
			|| !contentsMatch(source, sourceItems)) {
			discardMigrationTarget(level, targetPos);
			return null;
		}

		// Empty before removing the block so the source chest cannot drop a second copy of its inventory.
		for (int slot = 0; slot < source.getContainerSize(); slot++) source.setItem(slot, ItemStack.EMPTY);
		source.setChanged();
		if (!contentsEmpty(source) || !level.setBlock(sourcePos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3)
			|| !level.getBlockState(sourcePos).isAir() || level.getBlockEntity(sourcePos) != null) {
			restoreMigrationSource(level, sourcePos, sourceState, sourceData, sourceItems, owner);
			discardMigrationTarget(level, targetPos);
			return null;
		}
		if (level.getBlockEntity(targetPos) != target || !validOwnedHomeChest(level, targetPos, bed, door, owner)
			|| !contentsMatch(target, sourceItems)) {
			restoreMigrationSource(level, sourcePos, sourceState, sourceData, sourceItems, owner);
			discardMigrationTarget(level, targetPos);
			return null;
		}
		return targetPos.immutable();
	}

	private static List<ItemStack> snapshotContents(Container container) {
		List<ItemStack> contents = new ArrayList<>(container.getContainerSize());
		for (int slot = 0; slot < container.getContainerSize(); slot++) contents.add(container.getItem(slot).copy());
		return contents;
	}

	private static boolean contentsMatch(Container container, List<ItemStack> expected) {
		if (container.getContainerSize() != expected.size()) return false;
		for (int slot = 0; slot < expected.size(); slot++) {
			ItemStack actual = container.getItem(slot);
			ItemStack wanted = expected.get(slot);
			if (actual.getCount() != wanted.getCount() || !ItemStack.isSameItemSameComponents(actual, wanted)) return false;
		}
		return true;
	}

	private static boolean contentsEmpty(Container container) {
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			if (!container.getItem(slot).isEmpty()) return false;
		}
		return true;
	}

	private static void restoreMigrationSource(ServerLevel level, BlockPos pos, BlockState originalState, CompoundTag data,
			List<ItemStack> items, UUID owner) {
		if (level.getBlockState(pos).isAir()) level.setBlock(pos, originalState, 3);
		BlockEntity entity = level.getBlockEntity(pos);
		if (entity instanceof ChestBlockEntity chest) {
			try {
				chest.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), data.copy()));
			} catch (RuntimeException ignored) {
				// Preserve item stacks even if ancillary chest metadata cannot be restored.
				for (int slot = 0; slot < Math.min(chest.getContainerSize(), items.size()); slot++) {
					chest.setItem(slot, items.get(slot).copy());
				}
			}
			chest.setAttached(VillagerPlus.OWNER, owner);
			chest.setChanged();
		}
	}

	private static void discardMigrationTarget(ServerLevel level, BlockPos pos) {
		BlockEntity entity = level.getBlockEntity(pos);
		if (entity instanceof Container container) {
			container.clearContent();
			container.setChanged();
		}
		level.removeBlockEntity(pos);
		if (level.getBlockState(pos).getBlock() instanceof ChestBlock) {
			level.setBlock(pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
		}
	}

	/** All chunk columns that could contain a nearby saved chest must be readable before a new one is paid for. */
	static boolean homeScanComplete(BlockPos bed, Predicate<BlockPos> hasChunkAt) {
		int minX = bed.getX() - HOME_INTERIOR_SCAN_RADIUS, maxX = bed.getX() + HOME_INTERIOR_SCAN_RADIUS;
		int minZ = bed.getZ() - HOME_INTERIOR_SCAN_RADIUS, maxZ = bed.getZ() + HOME_INTERIOR_SCAN_RADIUS;
		for (int chunkX = minX >> 4; chunkX <= maxX >> 4; chunkX++) {
			for (int chunkZ = minZ >> 4; chunkZ <= maxZ >> 4; chunkZ++) {
				BlockPos sample = new BlockPos(Math.max(minX, chunkX << 4), bed.getY(), Math.max(minZ, chunkZ << 4));
				if (!hasChunkAt.test(sample)) return false;
			}
		}
		return true;
	}

	private static boolean nearCurrentHome(BlockPos chest, BlockPos bed) {
		return Math.abs(chest.getX() - bed.getX()) <= HOME_INTERIOR_SCAN_RADIUS
			&& Math.abs(chest.getZ() - bed.getZ()) <= HOME_INTERIOR_SCAN_RADIUS
			&& chest.getY() >= bed.getY() - 1 && chest.getY() <= bed.getY() + 2;
	}

	static BlockPos findPlacement(ServerLevel level, BlockPos bed, BlockPos door) {
		HomeInterior interior = scanHomeInterior(level, bed, door);
		if (!interior.bounded()) return null;
		BlockPos preferred = findPlacement(level, bed, door, interior, bed.offset(-3, 0, -3), bed.offset(3, 0, 3), false);
		if (preferred != null) return preferred;
		var box = interior.footprint();
		BlockPos min = interior.generated() ? new BlockPos(box.minX() + 1, bed.getY(), box.minZ() + 1)
			: bed.offset(-HOME_INTERIOR_SCAN_RADIUS, 0, -HOME_INTERIOR_SCAN_RADIUS);
		BlockPos max = interior.generated() ? new BlockPos(box.maxX() - 1, bed.getY(), box.maxZ() - 1)
			: bed.offset(HOME_INTERIOR_SCAN_RADIUS, 0, HOME_INTERIOR_SCAN_RADIUS);
		BlockPos wall = findPlacement(level, bed, door, interior, min, max, false);
		return wall != null || !interior.verifiedPiece() || door == null || door.getY() != bed.getY()
			? wall : findPlacement(level, bed, door, interior, min, max, true);
	}

	private static BlockPos findPlacement(ServerLevel level, BlockPos bed, BlockPos door, HomeInterior interior,
			BlockPos min, BlockPos max, boolean freestanding) {
		BlockPos best = null;
		double bestScore = Double.MAX_VALUE;
		for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
			if (!validPlacement(level, pos, bed, door, interior, freestanding)) continue;
			int walls = 0;
			for (Direction direction : Direction.Plane.HORIZONTAL) {
				BlockPos neighbor = pos.relative(direction);
				BlockState state = level.getBlockState(neighbor);
				if (state.getBlock() instanceof ChestBlock) {
					walls = -100;
					break;
				}
				if (state.isFaceSturdy(level, neighbor, direction.getOpposite())) walls++;
			}
			if (walls < 0) continue;
			double score = pos.distSqr(bed) - walls * 3.0;
			if (score < bestScore) {
				best = pos.immutable();
				bestScore = score;
			}
		}
		return best;
	}

	static boolean validPlacement(ServerLevel level, BlockPos pos, BlockPos bed, BlockPos door) {
		return validPlacement(level, pos, bed, door, scanHomeInterior(level, bed, door), null);
	}

	private static boolean validPlacement(ServerLevel level, BlockPos pos, BlockPos bed, BlockPos door, HomeInterior interior,
			Boolean freestanding) {
		if (pos.getY() != bed.getY() || !interior.bounded() || !interior.cells().contains(pos)) return false;
		if (door == null) door = interior.lowerDoor();
		BlockPos above = pos.above(), below = pos.below();
		if (!de.villagerplus.world.LoadedColumns.ready(level, pos) || !de.villagerplus.world.LoadedColumns.ready(level, above) || !de.villagerplus.world.LoadedColumns.ready(level, below)) return false;
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			BlockPos neighbor = pos.relative(direction);
			if (!de.villagerplus.world.LoadedColumns.ready(level, neighbor) || level.getBlockState(neighbor).getBlock() instanceof ChestBlock) return false;
		}
		if (!level.getBlockState(pos).isAir() || !level.getBlockState(above).isAir() || occupied(level, pos)) return false;
		if (level.getBlockEntity(pos) != null || level.getBlockEntity(below) != null) return false;
		if (!level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)) return false;
		boolean againstWall = hasAdjacentWall(level, pos);
		if (freestanding != null && againstWall == freestanding) return false;
		return hasNearbyRoof(level, pos) && insideRoom(level, pos, bed, door, interior)
			&& hasSafeRoomAccess(level, pos, bed, interior) && (door == null || pos.distSqr(door) >= 3.0)
			&& preservesUpperBedExits(level, pos, interior)
			&& preservesSameFloorBedExits(level, pos, bed, door, interior)
			&& (againstWall || verifiedFreestandingExit(level, pos, bed, door, interior))
			&& preservesUpstairsFromLowerChest(level, pos, bed, door, interior);
	}

	/** A roof overhang and one outside wall do not constitute the resident's room. */
	private static boolean insideRoom(ServerLevel level, BlockPos pos, BlockPos bed, BlockPos door, HomeInterior interior) {
		if (pos.getY() != bed.getY() || !interior.bounded() || !roomCell(level, pos)
			|| !interior.cells().contains(pos.immutable())
			|| !verifiedHomeInteriorPosition(level, bed, pos, door, interior)) return false;
		return onHomeSideOfDoor(level, pos, bed, door) && boundedByHomeWalls(level, pos);
	}

	/** A coordinate is in a house only when a bounded house envelope has actually been resolved. */
	static boolean withinHomeFootprint(BlockPos pos, HouseTemplate.Footprint footprint) {
		return footprint != null && pos.getX() >= footprint.minX() && pos.getX() <= footprint.maxX()
			&& pos.getY() >= footprint.minY() && pos.getY() <= footprint.maxY()
			&& pos.getZ() >= footprint.minZ() && pos.getZ() <= footprint.maxZ();
	}

	/** A chest must sit inside a resolved house envelope, with the outer block layer reserved for walls and eaves. */
	static boolean withinHomeInteriorFootprint(BlockPos pos, HouseTemplate.Footprint footprint) {
		return footprint != null && pos.getX() > footprint.minX() && pos.getX() < footprint.maxX()
			&& pos.getY() > footprint.minY() && pos.getY() < footprint.maxY()
			&& pos.getZ() > footprint.minZ() && pos.getZ() < footprint.maxZ();
	}

	/** A chest is eligible only when both its bed and candidate lie in a resolved house envelope. */
	private static boolean verifiedHomeInteriorPosition(ServerLevel level, BlockPos bed, BlockPos pos, BlockPos door,
			HomeInterior interior) {
		HouseTemplate.Footprint footprint = interior.footprint();
		// A structure footprint can include porches, connecting pieces, or other exterior space. Without the
		// resident's verified home door there is no reliable way to identify which side belongs to this room.
		// Keep provisioning pending instead of treating a nearby roofed cell as an interior by default.
		if (footprint == null || door == null) return false;
		return withinHomeInteriorFootprint(bed, footprint) && withinHomeInteriorFootprint(pos, footprint)
			&& verifiedHomeDoor(level, door, footprint) && doorConnectsToInterior(level, bed, door, interior);
	}

	private static boolean verifiedHomeDoor(ServerLevel level, BlockPos door, HouseTemplate.Footprint footprint) {
		if (door == null) return true;
		if (footprint == null || !withinHomeFootprint(door, footprint) || !withinHomeFootprint(door.above(), footprint)
			|| !de.villagerplus.world.LoadedColumns.ready(level, door.above())) return false;
		BlockState lower = level.getBlockState(door), upper = level.getBlockState(door.above());
		if (!(lower.getBlock() instanceof DoorBlock) || lower.getValue(DoorBlock.HALF)
				!= net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER
			|| upper.getBlock() != lower.getBlock() || upper.getValue(DoorBlock.HALF)
				!= net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER) return false;
		return true;
	}

	/** A nearby door counts only when its bed-facing threshold is part of the bed-reachable interior component. */
	private static boolean doorConnectsToInterior(ServerLevel level, BlockPos bed, BlockPos door, HomeInterior interior) {
		if (door == null) return true;
		if (door.getY() != bed.getY()) return door.equals(interior.lowerDoor());
		BlockState state = level.getBlockState(door);
		Direction facing = state.getValue(DoorBlock.FACING);
		int bedSide = (bed.getX() - door.getX()) * facing.getStepX() + (bed.getZ() - door.getZ()) * facing.getStepZ();
		if (bedSide == 0) return false;
		BlockPos threshold = door.relative(bedSide > 0 ? facing : facing.getOpposite());
		return interior.cells().contains(threshold.immutable());
	}

	private static boolean onHomeSideOfDoor(ServerLevel level, BlockPos pos, BlockPos bed, BlockPos door) {
		if (door == null) return true;
		if (!de.villagerplus.world.LoadedColumns.ready(level, door) || !(level.getBlockState(door).getBlock() instanceof DoorBlock)
			|| level.getBlockState(door).getValue(DoorBlock.HALF)
				!= net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER) return false;
		if (door != null) {
			Direction facing = level.getBlockState(door).getValue(DoorBlock.FACING);
			int bedSide = (bed.getX() - door.getX()) * facing.getStepX() + (bed.getZ() - door.getZ()) * facing.getStepZ();
			int chestSide = (pos.getX() - door.getX()) * facing.getStepX() + (pos.getZ() - door.getZ()) * facing.getStepZ();
			if (bedSide == 0 || chestSide == 0 || Integer.signum(bedSide) != Integer.signum(chestSide)) return false;
		}
		return true;
	}

	private static boolean boundedByHomeWalls(ServerLevel level, BlockPos pos) {
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			boolean boundary = false;
			// Only accept walls close to the proven room. A distant fence or the wall of a
			// neighboring building must not turn a roofed porch/eave into an interior cell.
			for (int distance = 1; distance <= MAX_HOME_WALL_RAY && !boundary; distance++) {
				BlockPos wall = pos.relative(direction, distance);
				if (!de.villagerplus.world.LoadedColumns.ready(level, wall)) return false;
				for (int height = 0; height <= 1 && !boundary; height++) {
					BlockPos part = wall.above(height);
					BlockState state = level.getBlockState(part);
					if (state.is(net.minecraft.tags.BlockTags.LEAVES)) continue;
					boundary = state.getBlock() instanceof DoorBlock || state.getBlock() instanceof net.minecraft.world.level.block.IronBarsBlock
						|| state.isFaceSturdy(level, part, direction.getOpposite());
				}
			}
			if (!boundary) return false;
		}
		return true;
	}

	/** A saved chest is valid only when its position is adjacent to the proven room component. */
	static boolean validOwnedHomeChest(ServerLevel level, BlockPos pos, BlockPos bed, BlockPos door, UUID owner) {
		ChestBlockEntity chest = ownedSingleChest(level, pos, owner);
		if (chest == null || pos.getY() != bed.getY() || !de.villagerplus.world.LoadedColumns.ready(level, pos.above()) || !de.villagerplus.world.LoadedColumns.ready(level, pos.below())
			|| !level.getBlockState(pos.above()).isAir()
			|| !level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), Direction.UP)
			|| level.getBlockEntity(pos.above()) != null || level.getBlockEntity(pos.below()) != null || occupied(level, pos)) return false;
		HomeInterior interior = scanHomeInterior(level, bed, door);
		if (door == null) door = interior.lowerDoor();
		if (!interior.bounded() || !verifiedHomeInteriorPosition(level, bed, pos, door, interior)) return false;
		boolean connected = false;
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			if (interior.cells().contains(pos.relative(direction).immutable())) {
				connected = true;
				break;
			}
		}
		return connected && hasSafeRoomAccess(level, pos, bed, interior) && hasNearbyRoof(level, pos)
			&& onHomeSideOfDoor(level, pos, bed, door) && boundedByHomeWalls(level, pos)
			&& (hasAdjacentWall(level, pos) || door != null && pos.distSqr(door) >= 3.0
				&& verifiedFreestandingExit(level, pos, bed, door, interior));
	}

	/** Accepts only an owner-marked, single, unopened chest with no deferred loot or adjacent half. */
	private static ChestBlockEntity ownedSingleChest(ServerLevel level, BlockPos pos, UUID owner) {
		if (pos == null || !de.villagerplus.world.LoadedColumns.ready(level, pos)) return null;
		BlockState state = level.getBlockState(pos);
		if (!(state.getBlock() instanceof ChestBlock)
			|| state.getValue(ChestBlock.TYPE) != net.minecraft.world.level.block.state.properties.ChestType.SINGLE
			|| !Ownership.isOwnedBy(level, pos, owner)) return null;
		BlockEntity entity = level.getBlockEntity(pos);
		if (!(entity instanceof ChestBlockEntity chest) || chest.getLootTable() != null || chest.getLootTableSeed() != 0L
			|| chest.getContainerSize() != 27 || ChestBlockEntity.getOpenCount(level, pos) != 0) return null;
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			BlockPos neighbor = pos.relative(direction);
			if (!de.villagerplus.world.LoadedColumns.ready(level, neighbor) || level.getBlockState(neighbor).getBlock() instanceof ChestBlock) return null;
		}
		return chest;
	}

	/** The chest must share a roofed, walkable interior with the resident's bed, not just nearby walls/eaves. */
	static boolean connectedInterior(ServerLevel level, BlockPos bed, BlockPos chest) {
		if (!de.villagerplus.world.LoadedColumns.ready(level, bed) || bed.getY() != chest.getY() || !(level.getBlockState(bed).getBlock() instanceof BedBlock)
			|| !roomCell(level, chest)) return false;
		HomeInterior interior = scanHomeInterior(level, bed, bed);
		return interior.bounded() && interior.footprint() != null && interior.cells().contains(chest.immutable())
			&& withinHomeInteriorFootprint(bed, interior.footprint())
			&& withinHomeInteriorFootprint(chest, interior.footprint());
	}

	/**
	 * Resolve the single village piece containing the bed without loading either reference or start chunks.
	 * An incomplete/ambiguous start is not permission to search a wider floor.
	 */
	private static HomeMetadata loadedHomeMetadata(ServerLevel level, BlockPos bed) {
		var bedChunk = LoadedColumns.full(level, bed.getX(), bed.getZ());
		if (bedChunk == null || !bedChunk.getPersistedStatus().isOrAfter(ChunkStatus.STRUCTURE_REFERENCES))
			return new HomeMetadata(false, null);
		var registry = level.registryAccess().lookupOrThrow(Registries.STRUCTURE);
		HouseTemplate.Footprint candidate = null;
		int starts = 0, pieces = 0;
		for (var reference : bedChunk.getAllReferences().entrySet()) {
			var id = registry.getKey(reference.getKey());
			if (id == null || !id.getPath().contains("village")) continue;
			for (long packed : reference.getValue()) {
				if (++starts > MAX_HOME_VILLAGE_STARTS) return new HomeMetadata(false, null);
				var chunk = level.getChunkSource().getChunkNow(ChunkPos.getX(packed), ChunkPos.getZ(packed));
				if (chunk == null || !chunk.getPersistedStatus().isOrAfter(ChunkStatus.STRUCTURE_STARTS))
					return new HomeMetadata(false, null);
				var start = chunk.getStartForStructure(reference.getKey());
				if (start == null || !start.isValid() || !start.getChunkPos().equals(ChunkPos.unpack(packed)))
					return new HomeMetadata(false, null);
				for (var piece : start.getPieces()) {
					if (++pieces > MAX_HOME_VILLAGE_PIECES) return new HomeMetadata(false, null);
					var bounds = piece.getBoundingBox();
					if (!bounds.isInside(bed) || !Sites.houseBuildingPiece(bounds)) continue;
					if (candidate != null) return new HomeMetadata(false, null);
					candidate = HouseTemplate.boundedFootprint(bounds);
				}
			}
		}
		if (candidate == null) return new HomeMetadata(true, null);
		if (!withinHomeInteriorFootprint(bed, candidate)
			|| (long)(candidate.maxX() - candidate.minX() - 1) * (candidate.maxZ() - candidate.minZ() - 1) > MAX_HOME_INTERIOR_CELLS)
			return new HomeMetadata(false, null);
		for (int x = candidate.minX() >> 4; x <= candidate.maxX() >> 4; x++)
			for (int z = candidate.minZ() >> 4; z <= candidate.maxZ() >> 4; z++)
				if (!LoadedColumns.readyChunk(level, x, z)) return new HomeMetadata(false, null);
		return new HomeMetadata(true, candidate);
	}

	/** Keep the stricter expanded traversal opt-in to a piece whose interior actually crosses the old scan limit. */
	private static boolean crossesLegacyRoomLimit(BlockPos bed, HouseTemplate.Footprint box) {
		return box != null && (bed.getX() - box.minX() - 1 >= HOME_INTERIOR_SCAN_RADIUS
			|| box.maxX() - bed.getX() - 1 >= HOME_INTERIOR_SCAN_RADIUS
			|| bed.getZ() - box.minZ() - 1 >= HOME_INTERIOR_SCAN_RADIUS
			|| box.maxZ() - bed.getZ() - 1 >= HOME_INTERIOR_SCAN_RADIUS);
	}

	/** A missing wall is an exit only when the adjacent exterior column is passable to supported ground. */
	private static boolean traversableShellOpening(ServerLevel level, BlockPos shell, Direction outward) {
		if (!clearRoomBlock(level.getBlockState(shell)) || !clearRoomBlock(level.getBlockState(shell.above()))) return false;
		BlockPos outside = shell.relative(outward);
		// Defer the expanded scan if the exterior cannot be verified without loading it.
		if (!LoadedColumns.ready(level, outside)) return true;
		// Check a one-block ascent and a bounded three-block drop; do not pretend a step can
		// pass through a wall or hang unsupported over the side of an elevated house.
		if (clearRoomBlock(level.getBlockState(outside.above()))
			&& clearRoomBlock(level.getBlockState(outside.above(2)))
			&& level.getBlockState(outside).isFaceSturdy(level, outside, Direction.UP)) return true;
		if (!clearRoomBlock(level.getBlockState(outside.above()))) return false;
		for (int dy = 0; dy >= -3; dy--) {
			BlockPos feet = outside.offset(0, dy, 0);
			BlockState body = level.getBlockState(feet);
			if (!body.getFluidState().isEmpty()) return true; // do not certify a route out into water as an enclosed room
			if (!clearRoomBlock(body)) return false;
			BlockPos floor = feet.below();
			if (level.getBlockState(floor).isFaceSturdy(level, floor, Direction.UP)) return true;
		}
		return false;
	}

	private static HomeInterior scanHomeInterior(ServerLevel level, BlockPos bed, BlockPos door) {
		return scanHomeInterior(level, bed, door, null);
	}

	private static HomeInterior scanHomeInterior(ServerLevel level, BlockPos bed, BlockPos door, Set<BlockPos> relevantLowerCells) {
		if (!LoadedColumns.ready(level, bed) || !(level.getBlockState(bed).getBlock() instanceof BedBlock))
			return new HomeInterior(Set.of(), false, null, false, false, null);
		HomeMetadata metadata = loadedHomeMetadata(level, bed);
		// An unrelated, unavailable village start cannot widen the authorized room. It
		// also must not block a locally proven legacy room or trigger structure loading.
		HouseTemplate.Footprint footprint = metadata.footprint() != null ? metadata.footprint()
			: metadata.complete() ? HouseTemplate.homeSpacingFootprint(level, bed)
			: HouseTemplate.loadedLocalHomeFootprint(level, bed);
		boolean generated = crossesLegacyRoomLimit(bed, metadata.footprint());
		if (footprint == null || !withinHomeInteriorFootprint(bed, footprint))
			return new HomeInterior(Set.of(), false, footprint, generated, false, null);
		ArrayDeque<BlockPos> open = new ArrayDeque<>();
		Set<BlockPos> visited = new HashSet<>();
		Set<BlockPos> cells = new HashSet<>();
		BlockState bedState = level.getBlockState(bed);
		Direction bedFacing = bedState.getValue(BedBlock.FACING);
		BlockPos otherBedPart = bed.relative(bedState.getValue(BedBlock.PART) == BedPart.FOOT
			? bedFacing : bedFacing.getOpposite());
		addBedExitCells(level, bed, bed, footprint, generated, open, visited, cells);
		addBedExitCells(level, otherBedPart, bed, footprint, generated, open, visited, cells);
		while (!open.isEmpty() && visited.size() <= MAX_HOME_INTERIOR_CELLS) {
			BlockPos current = open.removeFirst();
			if (!generated && touchesInteriorScanBoundary(bed, current))
				return new HomeInterior(Set.of(), false, footprint, false, false, null);
			for (Direction direction : Direction.Plane.HORIZONTAL) {
				BlockPos next = current.relative(direction);
				if (!withinHomeInteriorFootprint(next, footprint)) {
					// Never traverse the outer layer. Reject wider approval if this opening really
					// reaches the exterior; an unsupported aperture is still no place for a chest.
					if (generated && withinHomeFootprint(next, footprint) && traversableShellOpening(level, next, direction))
						return new HomeInterior(Set.of(), false, footprint, true, false, null);
					continue;
				}
				if ((!generated && (Math.abs(next.getX() - bed.getX()) > HOME_INTERIOR_SCAN_RADIUS
					|| Math.abs(next.getZ() - bed.getZ()) > HOME_INTERIOR_SCAN_RADIUS)) || !visited.add(next.immutable())) continue;
				if (!roomCell(level, next, generated ? footprint.maxY() : Integer.MAX_VALUE)) continue;
				if (!generated && touchesInteriorScanBoundary(bed, next))
					return new HomeInterior(Set.of(), false, footprint, false, false, null);
				cells.add(next.immutable());
				open.addLast(next.immutable());
			}
		}
		if (!open.isEmpty() || visited.size() > MAX_HOME_INTERIOR_CELLS)
			return new HomeInterior(Set.of(), false, footprint, generated, false, null);
		boolean verifiedPiece = metadata.complete() && metadata.footprint() != null;
		StairRoute lowerRoute = verifiedPiece && (door == null || door.getY() < bed.getY())
			? findLowerRoute(level, bed, door, footprint, cells, null, relevantLowerCells) : null;
		LowerCirculation lowerCirculation = verifiedPiece && door != null && door.getY() == bed.getY()
			? new LowerCirculation() : null;
		return new HomeInterior(Set.copyOf(cells), true, footprint, generated, verifiedPiece, lowerRoute, lowerCirculation);
	}

	/**
	 * Descend from the already proven upper room without adding downstairs cells to storage eligibility.
	 * Only actual dry straight stairs permit changing floors; every traversed cell remains inside this piece.
	 */
	private static StairRoute findLowerRoute(ServerLevel level, BlockPos bed, BlockPos requested,
			HouseTemplate.Footprint box, Set<BlockPos> upstairs, BlockPos blocked, Set<BlockPos> relevantLowerCells) {
		int lowest = Math.max(box.minY() + 1, bed.getY() - MAX_INTERIOR_STAIR_RISE);
		ArrayDeque<HomeWalkCell> open = new ArrayDeque<>();
		Set<HomeWalkCell> seen = new HashSet<>();
		Set<BlockPos> reachableFeet = new HashSet<>();
		Set<LowerPortal> portals = new HashSet<>();
		Map<HomeWalkCell, Set<HomeWalkCell>> predecessors = new HashMap<>();
		Map<HomeWalkCell, Set<BlockPos>> stairMouths = new HashMap<>();
		for (BlockPos pos : upstairs) {
			if (stairRoomFloor(level, pos, box)) addWalkCell(open, seen, pos, null);
		}
		while (!open.isEmpty() && seen.size() <= MAX_HOME_INTERIOR_CELLS) {
			HomeWalkCell cell = open.removeFirst();
			BlockPos pos = cell.pos();
			reachableFeet.add(pos);
			for (Direction side : Direction.Plane.HORIZONTAL) {
				BlockPos neighbor = pos.relative(side);
				if ((!withinHomeInteriorFootprint(neighbor, box) && withinHomeFootprint(neighbor, box)
					&& openStairShell(level, neighbor, side))
					|| (cell.ascent() != null && !withinHomeInteriorFootprint(neighbor.above(), box)
						&& withinHomeFootprint(neighbor.above(), box) && openStairShell(level, neighbor.above(), side))) return null;

				if (cell.ascent() == null && pos.getY() < bed.getY() && !coversBody(pos, blocked)
						&& (requested == null || requested.equals(neighbor))) {
					var portal = lowerPortal(level, bed, pos, neighbor, side, box);
					if (portal != null) portals.add(portal);
				}

				// Descending off a stair can reach its low end or the low half exposed at the side;
				// its high end is reached only from a full upper landing or the next actual stair.
				if ((cell.ascent() == null || side != cell.ascent()) && !coversBody(neighbor, blocked)
						&& stairRoomFloor(level, neighbor, box)) {
					HomeWalkCell next = addWalkCell(open, seen, neighbor, null);
					if (next.pos().getY() < bed.getY()) predecessors.computeIfAbsent(next, ignored -> new HashSet<>()).add(cell);
				}
				if ((cell.ascent() == null || side == cell.ascent().getOpposite())
					&& neighbor.getY() > lowest && !coversBody(neighbor, blocked)
					&& dryStraightStair(level, neighbor.below(), side.getOpposite(), box)) {
					HomeWalkCell next = addWalkCell(open, seen, neighbor.below(), side.getOpposite());
					if (pos.getY() == bed.getY() && upstairs.contains(pos)) {
						stairMouths.computeIfAbsent(next, ignored -> new HashSet<>()).add(pos);
					} else {
						predecessors.computeIfAbsent(next, ignored -> new HashSet<>()).add(cell);
					}
				}
			}
		}
		if (!open.isEmpty() || seen.size() > MAX_HOME_INTERIOR_CELLS || portals.size() != 1) return null;
		LowerPortal portal = portals.iterator().next();
		if (reachableFeet.contains(portal.exterior())) return null;
		// An upstairs cell counts as a usable stair mouth only if that specific flight reaches this proven threshold.
		Set<BlockPos> mouths = new HashSet<>();
		seen.clear();
		addWalkCell(open, seen, portal.interior(), null);
		while (!open.isEmpty()) {
			HomeWalkCell current = open.removeFirst();
			if (relevantLowerCells != null && current.pos().getY() < bed.getY()) {
				BlockPos feet = current.ascent() == null ? current.pos() : current.pos().above();
				relevantLowerCells.add(feet);
				relevantLowerCells.add(feet.above());
			}
			mouths.addAll(stairMouths.getOrDefault(current, Set.of()));
			for (HomeWalkCell prior : predecessors.getOrDefault(current, Set.of())) {
				if (seen.add(prior)) open.addLast(prior);
			}
		}
		return mouths.isEmpty() ? null : new StairRoute(portal.door(), Set.copyOf(mouths),
			Set.copyOf(stairReach(upstairs, mouths, null)));
	}

	private static boolean coversBody(BlockPos feet, BlockPos blocked) {
		return blocked != null && (feet.equals(blocked) || feet.above().equals(blocked));
	}

	private static HomeWalkCell addWalkCell(ArrayDeque<HomeWalkCell> open, Set<HomeWalkCell> seen, BlockPos pos, Direction ascent) {
		HomeWalkCell cell = new HomeWalkCell(pos.immutable(), ascent);
		if (seen.add(cell)) open.addLast(cell);
		return cell;
	}

	private static boolean dryBody(ServerLevel level, BlockPos feet) {
		for (BlockPos part : List.of(feet, feet.above())) {
			BlockState state = LoadedColumns.state(level, part);
			if (state == null || !state.getFluidState().isEmpty() || !state.getCollisionShape(level, part).isEmpty()) return false;
		}
		return true;
	}

	private static boolean stairRoomFloor(ServerLevel level, BlockPos feet, HouseTemplate.Footprint box) {
		return withinHomeInteriorFootprint(feet, box) && dryBody(level, feet) && roomCell(level, feet, box.maxY());
	}

	private static boolean dryStraightStair(ServerLevel level, BlockPos pos, Direction ascent, HouseTemplate.Footprint box) {
		if (!withinHomeInteriorFootprint(pos, box) || pos.getY() + 3 > box.maxY() || !dryBody(level, pos.above())) return false;
		var state = LoadedColumns.state(level, pos);
		if (state == null || !(state.getBlock() instanceof StairBlock) || state.getValue(StairBlock.HALF) != Half.BOTTOM
			|| state.getValue(StairBlock.SHAPE) != StairsShape.STRAIGHT || state.getValue(StairBlock.FACING) != ascent
			|| !state.getFluidState().isEmpty()) return false;
		for (int dy = 3; dy <= 8 && pos.getY() + dy <= box.maxY(); dy++) {
			BlockPos cover = pos.above(dy);
			BlockState stateAbove = level.getBlockState(cover);
			if (!stateAbove.is(net.minecraft.tags.BlockTags.LEAVES) && stateAbove.isFaceSturdy(level, cover, Direction.DOWN)) return true;
		}
		return false;
	}

	private static LowerPortal lowerPortal(ServerLevel level, BlockPos bed, BlockPos inside, BlockPos door,
			Direction outward, HouseTemplate.Footprint box) {
		if (!verifiedHomeDoor(level, door, box)) return null;
		BlockState lower = level.getBlockState(door), upper = level.getBlockState(door.above());
		Direction facing = lower.getValue(DoorBlock.FACING);
		if (!lower.is(net.minecraft.tags.BlockTags.WOODEN_DOORS) || facing.getAxis() != outward.getAxis()
			|| upper.getValue(DoorBlock.FACING) != facing
			|| (bed.getX() - door.getX()) * outward.getStepX() + (bed.getZ() - door.getZ()) * outward.getStepZ() >= 0
			|| !stairRoomFloor(level, inside, box)) return null;
		BlockPos outside = door.relative(outward);
		// An inset porch is possible, but the other side must not be a second plausible indoor threshold.
		if (!dryBody(level, outside) || stairRoomFloor(level, outside, box)) return null;
		BlockPos porch = outside;
		for (int steps = 0; steps <= MAX_EXTERIOR_PORCH_DEPTH; steps++) {
			if (!dryBody(level, porch)) return null;
			if (!porchTread(level, porch.below())) return null;
			if (porch.getY() < box.minY() || porch.getY() > box.maxY()) return null;
			if (porch.getX() <= box.minX() || porch.getX() >= box.maxX()
				|| porch.getZ() <= box.minZ() || porch.getZ() >= box.maxZ()) {
				return hasOutsideStep(level, porch, outward) ? new LowerPortal(door.immutable(), inside.immutable(), outside.immutable()) : null;
			}
			BlockPos next = porch.relative(outward);
			var nextFloor = LoadedColumns.state(level, next.below());
			if (nextFloor == null) return null;
			if (nextFloor.getCollisionShape(level, next.below()).isEmpty()) next = next.below();
			porch = next;
		}
		return null;
	}


	private static boolean openStairShell(ServerLevel level, BlockPos shell, Direction outward) {
		return traversableShellOpening(level, shell, outward)
			|| (dryBody(level, shell) && hasOutsideStep(level, shell, outward));
	}

	private static boolean hasOutsideStep(ServerLevel level, BlockPos shell, Direction outward) {
		BlockPos next = shell.relative(outward);
		return (dryBody(level, next) && porchTread(level, next.below()))
			|| (dryBody(level, next.below()) && porchTread(level, next.below(2)));
	}

	private static boolean porchTread(ServerLevel level, BlockPos floorPos) {
		var floor = LoadedColumns.state(level, floorPos);
		return floor != null && floor.getFluidState().isEmpty()
			&& (floor.isFaceSturdy(level, floorPos, Direction.UP)
				|| floor.is(net.minecraft.world.level.block.Blocks.DIRT_PATH)
				|| (floor.getBlock() instanceof StairBlock && floor.getValue(StairBlock.HALF) == Half.BOTTOM));
	}

	private static boolean touchesInteriorScanBoundary(BlockPos bed, BlockPos pos) {
		return Math.abs(pos.getX() - bed.getX()) >= HOME_INTERIOR_SCAN_RADIUS
			|| Math.abs(pos.getZ() - bed.getZ()) >= HOME_INTERIOR_SCAN_RADIUS;
	}

	/** Starts from ordinary floor cells beside either half of the bed, since the bed itself is not a walk cell. */
	private static void addBedExitCells(ServerLevel level, BlockPos bedPart, BlockPos bedAnchor,
			HouseTemplate.Footprint footprint, boolean generated, ArrayDeque<BlockPos> open, Set<BlockPos> visited, Set<BlockPos> cells) {
		if (generated && !withinHomeInteriorFootprint(bedPart, footprint)) return;
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			BlockPos exit = bedPart.relative(direction);
			if ((!generated && (Math.abs(exit.getX() - bedAnchor.getX()) > HOME_INTERIOR_SCAN_RADIUS
				|| Math.abs(exit.getZ() - bedAnchor.getZ()) > HOME_INTERIOR_SCAN_RADIUS))
				|| !withinHomeInteriorFootprint(exit, footprint)
				|| !roomCell(level, exit, generated ? footprint.maxY() : Integer.MAX_VALUE)) continue;
			BlockPos immutable = exit.immutable();
			if (visited.add(immutable)) {
				cells.add(immutable);
				open.addLast(immutable);
			}
		}
	}

	/** Never put new furniture in the only proven exit from a physical bed, even if it is someone else's. */
	private static boolean preservesUpperBedExits(ServerLevel level, BlockPos chest, HomeInterior interior) {
		StairRoute route = interior.lowerRoute();
		if (route == null || !route.reachableUpperFloor().contains(chest)) return true;
		return preservesBedExits(level, interior, route.reachableUpperFloor(), stairReach(interior.cells(), route.mouths(), chest));
	}

	/** A proven door at bed height is also an exit for any existing roommate, not just for the requesting resident. */
	private static boolean preservesSameFloorBedExits(ServerLevel level, BlockPos chest, BlockPos bed, BlockPos door,
			HomeInterior interior) {
		if (door == null || door.getY() != bed.getY() || interior.lowerRoute() != null) return true;
		BlockState doorState = LoadedColumns.state(level, door);
		if (doorState == null || !(doorState.getBlock() instanceof DoorBlock)) return true;
		Direction facing = doorState.getValue(DoorBlock.FACING);
		int bedSide = (bed.getX() - door.getX()) * facing.getStepX() + (bed.getZ() - door.getZ()) * facing.getStepZ();
		if (bedSide == 0) return true;
		BlockPos threshold = door.relative(bedSide > 0 ? facing : facing.getOpposite());
		if (!interior.cells().contains(threshold)) return true;
		Set<BlockPos> entrances = Set.of(threshold);
		Set<BlockPos> before = stairReach(interior.cells(), entrances, null);
		return !before.contains(chest) || preservesBedExits(level, interior, before, stairReach(interior.cells(), entrances, chest));
	}

	/** A downstairs wall site must not disconnect a previously usable upstairs bed from this same door. */
	private static boolean preservesUpstairsFromLowerChest(ServerLevel level, BlockPos chest, BlockPos bed, BlockPos door,
			HomeInterior interior) {
		var lower = interior.lowerCirculation();
		if (lower == null) return true;
		if (lower.doorFloor == null) {
			Direction facing = level.getBlockState(door).getValue(DoorBlock.FACING);
			int side = (bed.getX() - door.getX()) * facing.getStepX() + (bed.getZ() - door.getZ()) * facing.getStepZ();
			if (side == 0) return true;
			BlockPos threshold = door.relative(side > 0 ? facing : facing.getOpposite());
			lower.doorFloor = stairReach(interior.cells(), Set.of(threshold), null);
		}
		if (!lower.doorFloor.contains(chest)) return true;
		if (lower.upperExits == null) {
			lower.upperExits = new ArrayList<>();
			if (!hasLowerStair(level, interior.footprint(), lower.doorFloor)) return true;
			var box = interior.footprint();
			int max = Math.min(box.maxY()-1, bed.getY()+MAX_INTERIOR_STAIR_RISE);
			if (max > bed.getY()) {
				int discovered = 0;
				for (BlockPos cursor : BlockPos.betweenClosed(box.minX()+1,bed.getY()+1,box.minZ()+1,
						box.maxX()-1,max,box.maxZ()-1)) {
					BlockState state = level.getBlockState(cursor);
					if (!(state.getBlock() instanceof BedBlock) || state.getValue(BedBlock.PART)!=BedPart.HEAD) continue;
					BlockPos head = cursor.immutable();
					BlockPos foot = head.relative(state.getValue(BedBlock.FACING).getOpposite());
					if (!withinHomeInteriorFootprint(foot,box) || !matchingBedPart(LoadedColumns.state(level,foot),state,BedPart.FOOT))
						continue;
					if (++discovered > MAX_LOWER_CIRCULATION_BEDS) {
						lower.tooManyBeds = true;
						break;
					}
					Set<BlockPos> relevant = new HashSet<>();
					var upper = scanHomeInterior(level,head,door,relevant);
					if (upper.lowerRoute()!=null && box.equals(upper.footprint())
							&& hasProvenExit(head,foot,upper.lowerRoute()))
						lower.upperExits.add(new UpperExit(head,upper.cells(),Set.copyOf(relevant)));
				}
			}
		}
		if (lower.tooManyBeds) return false;
		if (lower.upperExits.isEmpty()) return true;
		return lower.candidates.computeIfAbsent(chest.immutable(), blocked -> {
			for (UpperExit upper : lower.upperExits) {
				if (!upper.relevantLowerCells().contains(blocked)) continue;
				BlockPos head = upper.bed();
				var state = level.getBlockState(head);
				BlockPos foot = head.relative(state.getValue(BedBlock.FACING).getOpposite());
				var after = findLowerRoute(level,head,door,interior.footprint(),upper.floor(),blocked,null);
				if (!hasProvenExit(head,foot,after)) return false;
			}
			return true;
		});
	}

	private static boolean hasProvenExit(BlockPos head, BlockPos foot, StairRoute route) {
		return route!=null && (touchesRoute(head,route.reachableUpperFloor()) || touchesRoute(foot,route.reachableUpperFloor()));
	}

	/** The first change of elevation off the door floor needs a neighboring stair at this height or just below. */
	private static boolean hasLowerStair(ServerLevel level, HouseTemplate.Footprint box, Set<BlockPos> floor) {
		for (BlockPos feet : floor) for (Direction side : Direction.Plane.HORIZONTAL) {
			BlockPos next = feet.relative(side);
			if (withinHomeInteriorFootprint(next,box) && level.getBlockState(next).getBlock() instanceof StairBlock
				|| withinHomeInteriorFootprint(next.below(),box) && level.getBlockState(next.below()).getBlock() instanceof StairBlock)
				return true;
		}
		return false;
	}

	/**
	 * Freestanding storage is a last resort in a verified, single-entrance, same-floor room.
	 * Build the bounded floor from the piece, not from the owner's already-connected cells. On
	 * reuse, virtually restore the validated chest's former air cell so a cut-off bed is still
	 * found. No upstairs/landing fallback: interior staircase geometry keeps the wall-only rule.
	 */
	private static boolean verifiedFreestandingExit(ServerLevel level, BlockPos chest, BlockPos bed, BlockPos door,
			HomeInterior interior) {
		if (!interior.verifiedPiece() || door == null || door.getY() != bed.getY()
				|| !verifiedHomeDoor(level, door, interior.footprint())) return false;
		var box = interior.footprint();
		if ((long) (box.maxX() - box.minX() - 1) * (box.maxZ() - box.minZ() - 1)
				> MAX_FREESTANDING_ROOM_COLUMNS) return false;
		Direction facing = level.getBlockState(door).getValue(DoorBlock.FACING);
		int side = (bed.getX() - door.getX()) * facing.getStepX() + (bed.getZ() - door.getZ()) * facing.getStepZ();
		if (side == 0) return false;
		BlockPos threshold = door.relative(side > 0 ? facing : facing.getOpposite());
		Set<BlockPos> floor = new HashSet<>();
		for (BlockPos cursor : BlockPos.betweenClosed(box.minX() + 1, bed.getY(), box.minZ() + 1,
				box.maxX() - 1, bed.getY(), box.maxZ() - 1)) {
			BlockState body = level.getBlockState(cursor), below = level.getBlockState(cursor.below());
			if (body.getBlock() instanceof StairBlock || below.getBlock() instanceof StairBlock
					|| level.getBlockState(cursor.above()).getBlock() instanceof StairBlock) return false;
			if (body.getFluidState().isEmpty() && level.getBlockState(cursor.above()).getFluidState().isEmpty()
					&& roomCell(level, cursor, box.maxY(), cursor.equals(chest))) floor.add(cursor.immutable());
		}
		Set<BlockPos> entrances = Set.of(threshold);
		Set<BlockPos> before = stairReach(floor, entrances, null);
		if (!before.contains(chest) || threshold.equals(chest)) return false;
		for (BlockPos cell : before) {
			for (Direction direction : Direction.Plane.HORIZONTAL) {
				BlockPos next = cell.relative(direction);
				if (next.equals(door)) continue;
				if (level.getBlockState(next).getBlock() instanceof DoorBlock
						|| !withinHomeInteriorFootprint(next, box) && withinHomeFootprint(next, box)
						&& traversableShellOpening(level, next, direction)) return false;
			}
		}
		Set<BlockPos> after = stairReach(floor, entrances, chest);
		return touchesRoute(chest, after) && preservesBedExits(level, interior, before, after);
	}

	private static boolean preservesBedExits(ServerLevel level, HomeInterior interior, Set<BlockPos> before, Set<BlockPos> after) {
		Set<BlockPos> checkedBeds = new HashSet<>();
		for (BlockPos lostExit : before) {
			if (after.contains(lostExit)) continue;
			for (Direction side : Direction.Plane.HORIZONTAL) {
				BlockPos part = lostExit.relative(side);
				if (!withinHomeInteriorFootprint(part, interior.footprint())) continue;
				BlockState state = LoadedColumns.state(level, part);
				if (state == null || !(state.getBlock() instanceof BedBlock)) continue;
				Direction facing = state.getValue(BedBlock.FACING);
				BlockPos head = state.getValue(BedBlock.PART) == BedPart.HEAD ? part : part.relative(facing);
				BlockPos foot = head.relative(facing.getOpposite());
				if (!withinHomeInteriorFootprint(head, interior.footprint()) || !withinHomeInteriorFootprint(foot, interior.footprint())
					|| !checkedBeds.add(head)) continue;
				BlockState headState = LoadedColumns.state(level, head), footState = LoadedColumns.state(level, foot);
				if (!matchingBedPart(headState, state, BedPart.HEAD) || !matchingBedPart(footState, state, BedPart.FOOT)) continue;
				if (!touchesRoute(head, after) && !touchesRoute(foot, after)) return false;
			}
		}
		return true;
	}

	private static boolean matchingBedPart(BlockState candidate, BlockState bed, BedPart part) {
		return candidate != null && candidate.is(bed.getBlock()) && candidate.getValue(BedBlock.PART) == part
			&& candidate.getValue(BedBlock.FACING) == bed.getValue(BedBlock.FACING);
	}

	private static boolean touchesRoute(BlockPos pos, Set<BlockPos> route) {
		for (Direction side : Direction.Plane.HORIZONTAL) if (route.contains(pos.relative(side))) return true;
		return false;
	}

	private static Set<BlockPos> stairReach(Set<BlockPos> floor, Set<BlockPos> mouths, BlockPos blocked) {
		ArrayDeque<BlockPos> open = new ArrayDeque<>();
		Set<BlockPos> reached = new HashSet<>();
		for (BlockPos mouth : mouths) if (!mouth.equals(blocked) && floor.contains(mouth) && reached.add(mouth)) open.addLast(mouth);
		while (!open.isEmpty()) {
			BlockPos pos = open.removeFirst();
			for (Direction side : Direction.Plane.HORIZONTAL) {
				BlockPos next = pos.relative(side);
				if (!next.equals(blocked) && floor.contains(next) && reached.add(next)) open.addLast(next);
			}
		}
		return reached;
	}

	/** The chosen cell must leave at least one bed-reachable walk cell beside the chest after placement. */
	private static boolean hasSafeRoomAccess(ServerLevel level, BlockPos chest, BlockPos bed, HomeInterior interior) {
		BlockState bedState = level.getBlockState(bed);
		if (!(bedState.getBlock() instanceof BedBlock)) return false;
		Direction facing = bedState.getValue(BedBlock.FACING);
		BlockPos otherBedPart = bed.relative(bedState.getValue(BedBlock.PART) == BedPart.FOOT
			? facing : facing.getOpposite());
		ArrayDeque<BlockPos> open = new ArrayDeque<>();
		Set<BlockPos> visited = new HashSet<>();
		addAccessStarts(bed, chest, interior.cells(), open, visited);
		addAccessStarts(otherBedPart, chest, interior.cells(), open, visited);
		while (!open.isEmpty()) {
			BlockPos current = open.removeFirst();
			if (current.distManhattan(chest) == 1) return true;
			for (Direction direction : Direction.Plane.HORIZONTAL) {
				BlockPos next = current.relative(direction);
				if (!next.equals(chest) && interior.cells().contains(next.immutable()) && visited.add(next.immutable())) {
					open.addLast(next.immutable());
				}
			}
		}
		return false;
	}

	private static void addAccessStarts(BlockPos bedPart, BlockPos chest, Set<BlockPos> interior,
			ArrayDeque<BlockPos> open, Set<BlockPos> visited) {
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			BlockPos start = bedPart.relative(direction);
			if (!start.equals(chest) && interior.contains(start.immutable()) && visited.add(start.immutable())) {
				open.addLast(start.immutable());
			}
		}
	}

	/** A room cell has a solid floor, clear body space, and an actual ceiling within the home's bounded height. */
	private static boolean roomCell(ServerLevel level, BlockPos feet) {
		return roomCell(level, feet, Integer.MAX_VALUE);
	}

	private static boolean roomCell(ServerLevel level, BlockPos feet, int maxRoofY) {
		return roomCell(level, feet, maxRoofY, false);
	}

	private static boolean roomCell(ServerLevel level, BlockPos feet, int maxRoofY, boolean virtualAirAtFeet) {
		BlockPos head = feet.above();
		BlockPos floor = feet.below();
		if (!de.villagerplus.world.LoadedColumns.ready(level, feet) || !de.villagerplus.world.LoadedColumns.ready(level, head) || !de.villagerplus.world.LoadedColumns.ready(level, floor)
			|| (!virtualAirAtFeet && !clearRoomBlock(level.getBlockState(feet)))
			|| !clearRoomBlock(level.getBlockState(head))) return false;
		BlockState floorState = level.getBlockState(floor);
		if (!floorState.isFaceSturdy(level, floor, Direction.UP)) return false;
		for (int height = 2; height <= 7 && feet.getY() + height <= maxRoofY; height++) {
			BlockPos roof = feet.above(height);
			if (!de.villagerplus.world.LoadedColumns.ready(level, roof)) return false;
			BlockState roofState = level.getBlockState(roof);
			if (!roofState.is(net.minecraft.tags.BlockTags.LEAVES)
				&& roofState.isFaceSturdy(level, roof, Direction.DOWN)) return true;
		}
		return false;
	}

	private static boolean clearRoomBlock(BlockState state) {
		return state.isAir() || state.canBeReplaced();
	}

	/** Never place a resident chest into the body space of a living entity. */
	private static boolean occupied(ServerLevel level, BlockPos pos) {
		return !level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, new AABB(pos), entity -> entity.isAlive()).isEmpty();
	}

	/** Uses block geometry, not sky-light values that can lag behind block changes or leak under eaves. */
	private static boolean hasNearbyRoof(ServerLevel level, BlockPos pos) {
		for (int y = 2; y <= 8; y++) {
			BlockPos roof = pos.above(y);
			if (!de.villagerplus.world.LoadedColumns.ready(level, roof)) return false;
			if (level.getBlockState(roof).isFaceSturdy(level, roof, Direction.DOWN)) return true;
		}
		return false;
	}

	/** Private storage belongs against an actual room wall instead of a freestanding outdoor overhang. */
	private static boolean hasAdjacentWall(ServerLevel level, BlockPos pos) {
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			BlockPos neighbor = pos.relative(direction);
			if (level.getBlockState(neighbor).isFaceSturdy(level, neighbor, direction.getOpposite())) return true;
		}
		return false;
	}

	private static Source takePublicChest(ServerLevel level, VillageRef village) {
		for (BlockPos pos : Lager.materialChests(level, village)) {
			Container container = Lager.publicContainerAt(level, pos);
			if (container == null) continue;
			for (int slot = 0; slot < container.getContainerSize(); slot++) {
				ItemStack stack = container.getItem(slot);
				if (stack.isEmpty() || !stack.is(Items.CHEST)) continue;
				ItemStack before = stack.copy();
				ItemStack reserved = container.removeItem(slot, 1);
				container.setChanged();
				if (!reserved.isEmpty() && reserved.is(Items.CHEST)) return new Source(container, slot, before);
				if (!reserved.isEmpty()) container.setItem(slot, before);
			}
		}
		return null;
	}

	private record Source(Container container, int slot, ItemStack before) {
		private void refund() {
			container.setItem(slot, before.copy());
			container.setChanged();
		}
	}
}
