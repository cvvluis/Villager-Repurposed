package de.villagerplus.job;

import de.villagerplus.build.Blueprints;
import de.villagerplus.build.Builder;
import de.villagerplus.world.LoadedColumns;
import java.util.LinkedHashSet;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import de.villagerplus.village.Balance;
import de.villagerplus.village.Specials;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;

/** Repairs one damaged depot item at an actual anvil in the village toolshed. */
public final class EquipmentMaintenance {
	private static final long ANVIL_SCAN_INTERVAL = 200L;
	private static final long NO_WORK_INTERVAL = 300L;
	private static final double REPAIR_REACH = 2.8;

	private EquipmentMaintenance() {
	}

	public static boolean repairAtToolshed(Ctx c) {
		if (c.now() < c.st().toolRepairNextWorkAt || c.village() == null || !Specials.has(c.village(), Blueprints.TOOLSHED)) {
			return false;
		}
		List<Container> toolsheds = Specials.containers(c.level(), c.village(), Blueprints.TOOLSHED);
		if (toolsheds.isEmpty()) {
			return false;
		}

		BlockPos anvil = findAnvil(c);
		if (anvil == null) {
			return false;
		}
		List<Container> supplies = Balance.storage(c.level(), c.village());
		RepairTarget target = findTarget(toolsheds, supplies);
		if (target == null) {
			c.st().toolRepairNextWorkAt = c.now() + NO_WORK_INTERVAL;
			return false;
		}

		c.setActivity("repariert Ausrüstung an der Werkzeugkammer");
		Anim.hold(c, target.ingredient());
		if (!canReachAnvil(c, anvil, c.v().position(), c.v().getEyePosition())) {
			return startOrContinueWalk(c, anvil);
		}
		// The cached target can become stale while the smith is walking. Never spend a repair
		// ingredient unless the worker has reached a still-loaded, still-usable anvil.
		if (!de.villagerplus.world.LoadedColumns.ready(c.level(), anvil) || !isAnvil(c.level().getBlockState(anvil))) {
			c.st().toolRepairAnvil = null;
			c.st().toolRepairStand = null;
			c.st().toolRepairNextWorkAt = c.now() + ANVIL_SCAN_INTERVAL;
			c.st().clearTarget();
			c.st().cooldownUntil = c.now() + 40;
			return true;
		}

		// Rebuild both inventories after walking. In particular, a formerly public toolshed
		// container may have become private while this smith was en route; never mutate the
		// stale Container reference selected before the walk.
		List<Container> currentToolsheds = Specials.containers(c.level(), c.village(), Blueprints.TOOLSHED);
		List<Container> currentSupplies = Balance.storage(c.level(), c.village());
		RepairTarget currentTarget = findTarget(currentToolsheds, currentSupplies);
		if (currentTarget == null) {
			c.st().clearTarget();
			c.st().toolRepairNextWorkAt = c.now() + NO_WORK_INTERVAL;
			c.st().cooldownUntil = c.now() + 40;
			return true;
		}
		ItemStack damaged = currentTarget.depot().getItem(currentTarget.slot());
		RepairMaterial material = findRepairMaterial(damaged, currentSupplies);
		if (damaged.isEmpty() || !damaged.isDamaged() || material == null) {
			c.st().clearTarget();
			c.st().toolRepairNextWorkAt = c.now() + NO_WORK_INTERVAL;
			c.st().cooldownUntil = c.now() + 40;
			return true;
		}

		int restored = Math.max(1, damaged.getMaxDamage() / 4);
		int before = damaged.getDamageValue();
		if (consumeOne(material)) {
			damaged.setDamageValue(Math.max(0, before - restored));
			currentTarget.depot().setChanged();
			c.level().playSound(null, anvil, SoundEvents.ANVIL_USE, SoundSource.BLOCKS, 0.8F, 1.0F);
			c.level().sendParticles(ParticleTypes.CRIT, anvil.getX() + 0.5, anvil.getY() + 1.0, anvil.getZ() + 0.5, 5, 0.25, 0.15, 0.25, 0.02);
			JobUtil.swing(c.v());
			c.mem().jobsDone++;
		}
		c.st().toolRepairStand = null;
		c.st().clearTarget();
		c.st().cooldownUntil = c.now() + 160;
		return true;
	}

	/** Select a genuine interaction stand instead of walking to the coordinates of the solid anvil. */
	private static boolean startOrContinueWalk(Ctx c, BlockPos anvil) {
		var state = c.st();
		BlockPos stand = state.toolRepairStand;
		if (stand == null || !repairStand(c, anvil, stand) || JobUtil.failedLongRoute(c.v(), stand, c.now())) {
			var candidates = new LinkedHashSet<BlockPos>();
			for (int dy = -1; dy <= 1; dy++) for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
				BlockPos feet = anvil.offset(dx, dy, dz);
				if (!feet.equals(anvil) && repairStand(c, anvil, feet)) candidates.add(feet);
			}
			var path = Builder.workPathToStands(c, anvil, candidates);
			if (path == null || !path.canReach() || !candidates.contains(path.getTarget()) || path.getEndNode() == null
					|| !path.getTarget().equals(path.getEndNode().asBlockPos())) {
				state.toolRepairStand = null;
				state.toolRepairNextWorkAt = c.now() + NO_WORK_INTERVAL;
				return false;
			}
			for (int i = 0; i < path.getNodeCount(); i++) {
				if (!LoadedColumns.ready(c.level(), path.getNodePos(i))) {
					state.toolRepairStand = null;
					state.toolRepairNextWorkAt = c.now() + NO_WORK_INTERVAL;
					return false;
				}
			}
			stand = path.getTarget();
			state.toolRepairStand = stand;
			JobUtil.cacheReachableRoute(c, stand, path);
		}
		if (c.v().blockPosition().distSqr(stand) > 8 * 8) {
			JobUtil.approachShared(c, stand, 0.4);
		} else {
			JobUtil.approach(c, stand, 0.4);
			var brain = c.v().getBrain();
			var walk = brain.getMemory(MemoryModuleType.WALK_TARGET);
			if (walk.isPresent() && stand.equals(walk.get().getTarget().currentBlockPosition())) {
				brain.setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(stand, walk.get().getSpeedModifier(), 0));
			}
		}
		return true;
	}

	private static boolean repairStand(Ctx c, BlockPos anvil, BlockPos feet) {
		var level = c.level();
		BlockPos floor = feet.below(), head = feet.above();
		var support = LoadedColumns.state(level, floor);
		var body = LoadedColumns.state(level, feet);
		var upper = LoadedColumns.state(level, head);
		if (support == null || body == null || upper == null || !support.getFluidState().isEmpty()
				|| !body.getFluidState().isEmpty() || !upper.getFluidState().isEmpty()
				|| !(support.isFaceSturdy(level, floor, Direction.UP) || support.is(Blocks.DIRT_PATH))
				|| !body.getCollisionShape(level, feet).isEmpty() || !upper.getCollisionShape(level, head).isEmpty()) return false;
		Vec3 pos = Vec3.atBottomCenterOf(feet);
		return canReachAnvil(c, anvil, pos, pos.add(0, c.v().getEyeHeight(), 0));
	}

	private static boolean canReachAnvil(Ctx c, BlockPos anvil, Vec3 feet, Vec3 eyes) {
		if (feet.distanceToSqr(Vec3.atBottomCenterOf(anvil)) > REPAIR_REACH * REPAIR_REACH) return false;
		BlockPos from = BlockPos.containing(eyes);
		for (int x = Math.min(from.getX(), anvil.getX()) >> 4; x <= Math.max(from.getX(), anvil.getX()) >> 4; x++) {
			for (int z = Math.min(from.getZ(), anvil.getZ()) >> 4; z <= Math.max(from.getZ(), anvil.getZ()) >> 4; z++) {
				if (!LoadedColumns.readyChunk(c.level(), x, z)) return false;
			}
		}
		var hit = c.level().clip(new ClipContext(eyes, Vec3.atCenterOf(anvil), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, c.v()));
		return hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(anvil);
	}

	private static BlockPos findAnvil(Ctx c) {
		JobState state = c.st();
		BlockPos cached = state.toolRepairAnvil;
		if (cached != null && de.villagerplus.world.LoadedColumns.ready(c.level(), cached) && isAnvil(c.level().getBlockState(cached))) {
			return cached;
		}
		state.toolRepairAnvil = null;
		state.toolRepairStand = null;
		if (c.now() < state.toolRepairCheckAt) {
			return null;
		}
		state.toolRepairCheckAt = c.now() + ANVIL_SCAN_INTERVAL;
		BlockPos origin = Specials.get(c.village(), Blueprints.TOOLSHED);
		if (origin == null || !de.villagerplus.world.LoadedColumns.ready(c.level(), origin)) {
			return null;
		}
		for (BlockPos pos : BlockPos.betweenClosed(origin.offset(-9, -2, -9), origin.offset(9, 8, 9))) {
			if (de.villagerplus.world.LoadedColumns.ready(c.level(), pos) && isAnvil(c.level().getBlockState(pos))) {
				state.toolRepairAnvil = pos.immutable();
				return state.toolRepairAnvil;
			}
		}
		return null;
	}

	private static boolean isAnvil(net.minecraft.world.level.block.state.BlockState state) {
		return state.is(Blocks.ANVIL) || state.is(Blocks.CHIPPED_ANVIL) || state.is(Blocks.DAMAGED_ANVIL);
	}

	private static RepairTarget findTarget(List<Container> toolsheds, List<Container> supplies) {
		for (Container depot : toolsheds) {
			for (int slot = 0; slot < depot.getContainerSize(); slot++) {
				ItemStack candidate = depot.getItem(slot);
				if (candidate.isEmpty() || !candidate.isDamageableItem() || !candidate.isDamaged()) continue;
				RepairMaterial part = findRepairMaterial(candidate, supplies);
				if (part != null) return new RepairTarget(depot, slot, part.container().getItem(part.slot()).getItem());
			}
		}
		return null;
	}

	private static RepairMaterial findRepairMaterial(ItemStack damaged, List<Container> supplies) {
		if (damaged.isEmpty() || !damaged.isDamageableItem() || !damaged.isDamaged()) {
			return null;
		}
		for (Container box : supplies) {
			for (int slot = 0; slot < box.getContainerSize(); slot++) {
				ItemStack candidate = box.getItem(slot);
				// An anvil also accepts another item of the same kind, but spending that item here can
				// destroy valuable equipment stored beside the damaged target. Only consume actual,
				// non-damageable repair ingredients from the village's loaded item rules.
				if (!candidate.isEmpty() && !candidate.isDamageableItem() && damaged.isValidRepairItem(candidate)) {
					return new RepairMaterial(box, slot);
				}
			}
		}
		return null;
	}

	private static boolean consumeOne(RepairMaterial material) {
		if (material.slot() >= material.container().getContainerSize()) return false;
		ItemStack stack = material.container().getItem(material.slot());
		if (stack.isEmpty()) return false;
		material.container().removeItem(material.slot(), 1);
		material.container().setChanged();
		return true;
	}

	private record RepairTarget(Container depot, int slot, Item ingredient) {
	}

	private record RepairMaterial(Container container, int slot) {
	}
}
