package de.villagerplus.job;

import de.villagerplus.Config;
import de.villagerplus.world.LoadedColumns;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Bounded, temporary triage for injured golems; no incomplete path can reserve a smith's work. */
final class SmithGolemCare {
	private static final double REACH = 2.8;
	private static final int MAX_PROBES = 3;
	private static final int MAX_DEFERRED = 16;
	private static final long RETRY_TICKS = 160;
	private static final long SCAN_INTERVAL = 20;
	private static final Map<Villager, Care> CARE = new WeakHashMap<>();

	record Choice(IronGolem golem, boolean moving) { }
	private record Plan(UUID golem, BlockPos stand) { }
	private record Deferred(BlockPos smith, BlockPos golem, long retryAt) { }
	private static final class Care {
		final Map<UUID, Deferred> deferred = new LinkedHashMap<>();
		Plan plan;
		long nextScan;
	}

	private SmithGolemCare() { }

	static Choice choose(Ctx c) {
		Villager smith = c.v();
		Care care = CARE.computeIfAbsent(smith, ignored -> new Care());
		var nearby = smith.getBoundingBox().inflate(Config.GOLEM_RADIUS);
		var st = c.st();
		Plan plan = care.plan;
		if (plan != null && st.targetEntity instanceof IronGolem active && plan.golem().equals(active.getUUID())) {
			if (active.isAlive() && active.getHealth() < active.getMaxHealth() && nearby.intersects(active.getBoundingBox())) {
				if (canRepairNow(c, active)) return new Choice(active, false);
				if (repairStand(c, active, plan.stand())) {
					if (walk(c, active, plan.stand())) return new Choice(active, true);
					defer(c, care, active);
				}
			}
			release(c, care);
		} else {
			care.plan = null;
		}

		if (c.now() < care.nextScan) return null;
		care.nextScan = c.now() + SCAN_INTERVAL;
		var injured = new java.util.ArrayList<>(c.level().getEntitiesOfClass(IronGolem.class, nearby,
			g -> g.isAlive() && g.getHealth() <= g.getMaxHealth() - 5.0F));
		injured.sort(Comparator.comparingDouble(g -> g.getHealth() / g.getMaxHealth()));
		int probes = 0;
		for (IronGolem golem : injured) {
			if (canRepairNow(c, golem)) return new Choice(golem, false);
			if (deferred(c, care, golem)) continue;
			if (probes == MAX_PROBES) break;
			probes++;
			BlockPos center = golem.blockPosition();
			var stands = new LinkedHashSet<BlockPos>();
			for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
				BlockPos feet = center.offset(dx, dy, dz);
				if (repairStand(c, golem, feet)) stands.add(feet);
			}
			var path = stands.isEmpty() ? null : smith.getNavigation().createPath(stands, 0);
			if (path == null || !path.canReach() || !stands.contains(path.getTarget()) || path.getEndNode() == null
					|| !path.getTarget().equals(path.getEndNode().asBlockPos())) {
				defer(c, care, golem);
				continue;
			}
			boolean loaded = true;
			for (int i = 0; i < path.getNodeCount(); i++) {
				if (!LoadedColumns.ready(c.level(), path.getNodePos(i))) { loaded = false; break; }
			}
			if (!loaded) {
				defer(c, care, golem);
				continue;
			}
			BlockPos stand = path.getTarget();
			care.plan = new Plan(golem.getUUID(), stand.immutable());
			st.clearTarget();
			st.targetEntity = golem;
			JobUtil.cacheReachableRoute(c, stand, path);
			if (walk(c, golem, stand)) return new Choice(golem, true);
			defer(c, care, golem);
			release(c, care);
		}
		return null;
	}

	static boolean canRepairNow(Ctx c, IronGolem golem) {
		return golem.isAlive() && golem.getHealth() < golem.getMaxHealth()
			&& golem.level() == c.level() && interaction(c, golem, c.v().position(), c.v().getEyePosition());
	}

	static boolean deferred(Ctx c, IronGolem golem) {
		Care care = CARE.get(c.v());
		return care != null && deferred(c, care, golem);
	}

	static void completed(Ctx c) {
		Care care = CARE.get(c.v());
		if (care != null && care.plan != null) release(c, care);
		else c.st().clearTarget();
	}

	private static boolean walk(Ctx c, IronGolem golem, BlockPos stand) {
		var st = c.st();
		long primary = st.idleUntil[0], secondary = st.idleUntil[1], cooldown = st.cooldownUntil;
		boolean reached = JobUtil.approachLong(c, stand, 0.35);
		if (!reached && st.targetEntity == golem && !JobUtil.failedLongRoute(c.v(), stand, c.now())) {
			var brain = c.v().getBrain();
			var target = brain.getMemory(MemoryModuleType.WALK_TARGET);
			if (target.isPresent() && stand.equals(target.get().getTarget().currentBlockPosition())) {
				brain.setMemory(MemoryModuleType.WALK_TARGET,
					new net.minecraft.world.entity.ai.memory.WalkTarget(stand, target.get().getSpeedModifier(), 0));
			}
			return true;
		}
		// The approach watchdog may back off both job lanes. Only the failed golem is deferred.
		st.idleUntil[0] = primary;
		st.idleUntil[1] = secondary;
		st.cooldownUntil = cooldown;
		return false;
	}

	private static void release(Ctx c, Care care) {
		Plan plan = care.plan;
		care.plan = null;
		if (plan == null) return;
		JobUtil.clearLongRoute(c.v());
		if (c.st().targetEntity instanceof IronGolem target && plan.golem().equals(target.getUUID())) {
			c.st().clearTarget();
			c.v().getNavigation().stop();
			c.v().getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
		}
	}

	private static boolean deferred(Ctx c, Care care, IronGolem golem) {
		Deferred miss = care.deferred.get(golem.getUUID());
		if (miss == null) return false;
		if (c.now() >= miss.retryAt() || c.now() < miss.retryAt() - RETRY_TICKS
				|| miss.smith().distSqr(c.v().blockPosition()) > 4 || miss.golem().distSqr(golem.blockPosition()) > 4) {
			care.deferred.remove(golem.getUUID());
			return false;
		}
		return true;
	}

	private static void defer(Ctx c, Care care, IronGolem golem) {
		if (care.deferred.size() >= MAX_DEFERRED) {
			var entries = care.deferred.keySet().iterator();
			entries.next();
			entries.remove();
		}
		care.deferred.put(golem.getUUID(), new Deferred(c.v().blockPosition().immutable(),
			golem.blockPosition().immutable(), c.now() + RETRY_TICKS));
	}

	private static boolean repairStand(Ctx c, IronGolem golem, BlockPos feet) {
		Vec3 pos = Vec3.atBottomCenterOf(feet);
		if (pos.distanceToSqr(golem.position()) > REACH * REACH) return false;
		var smith = c.v();
		if (golem.getBoundingBox().intersects(smith.getBoundingBox().move(pos.subtract(smith.position())))) return false;
		var level = c.level();
		BlockPos floor = feet.below(), head = feet.above();
		var support = LoadedColumns.state(level, floor);
		var body = LoadedColumns.state(level, feet);
		var upper = LoadedColumns.state(level, head);
		if (support == null || body == null || upper == null || !support.getFluidState().isEmpty()
				|| !body.getFluidState().isEmpty() || !upper.getFluidState().isEmpty()
				|| !(support.isFaceSturdy(level, floor, Direction.UP) || support.is(Blocks.DIRT_PATH))
				|| support.is(Blocks.MAGMA_BLOCK) || support.is(Blocks.CACTUS)
				|| support.is(Blocks.CAMPFIRE) || support.is(Blocks.SOUL_CAMPFIRE)
				|| body.is(Blocks.SWEET_BERRY_BUSH) || body.is(BlockTags.FIRE)
				|| !body.getCollisionShape(level, feet).isEmpty() || !upper.getCollisionShape(level, head).isEmpty()) return false;
		return interaction(c, golem, pos, pos.add(0, smith.getEyeHeight(), 0));
	}

	private static boolean interaction(Ctx c, IronGolem golem, Vec3 feet, Vec3 eyes) {
		if (feet.distanceToSqr(golem.position()) > REACH * REACH) return false;
		Vec3 torso = golem.getBoundingBox().getCenter();
		BlockPos from = BlockPos.containing(eyes), to = BlockPos.containing(torso);
		for (int x = Math.min(from.getX(), to.getX()) >> 4; x <= Math.max(from.getX(), to.getX()) >> 4; x++) {
			for (int z = Math.min(from.getZ(), to.getZ()) >> 4; z <= Math.max(from.getZ(), to.getZ()) >> 4; z++) {
				if (!LoadedColumns.readyChunk(c.level(), x, z)) return false;
			}
		}
		return c.level().clip(new ClipContext(eyes, torso, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, c.v()))
			.getType() == HitResult.Type.MISS;
	}
}
