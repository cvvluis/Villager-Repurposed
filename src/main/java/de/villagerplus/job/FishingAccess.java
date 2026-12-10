package de.villagerplus.job;

import de.villagerplus.build.Builder;
import de.villagerplus.world.LoadedColumns;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Bounded, loaded, dry shoreline approach; neither proximity nor a path ending in the water is a cast. */
final class FishingAccess {
	private static final int GOAL_LIMIT = 12;
	private static final int GOALS_PER_WATER = 2;
	private static final double CAST_RANGE = 4;
	record Spot(BlockPos water, BlockPos stand) { }

	private FishingAccess() { }

	/** Inexpensive shortlist gate: a water target must have at least one nearby candidate bank. */
	static boolean potentialBank(Ctx c, BlockPos water) {
		for (Direction direction : Direction.Plane.HORIZONTAL) for (int step = 1; step <= 2; step++) {
			BlockPos p = water.relative(direction, step);
			if (dry(c, p) || dry(c, p.above())) return true;
		}
		return false;
	}

	static Spot choose(Ctx c, List<BlockPos> surfaces) {
		var goals = new LinkedHashMap<BlockPos, Spot>();
		for (BlockPos water : surfaces) {
			List<BlockPos> dryBanks = new ArrayList<>();
			for (Direction direction : Direction.Plane.HORIZONTAL) for (int step = 1; step <= 3; step++) {
				for (int dy = 0; dy <= 2; dy++) {
					BlockPos stand = water.relative(direction, step).above(dy);
					if (goals.containsKey(stand) || !dry(c, stand)) continue;
					Vec3 at = Vec3.atBottomCenterOf(stand);
					if (visible(c, water, at, at.add(0, c.v().getEyeHeight(), 0))) dryBanks.add(stand);
				}
			}
			dryBanks.sort(Comparator.comparingDouble(stand -> c.v().position().distanceToSqr(Vec3.atBottomCenterOf(stand))));
			for (int index = 0; index < Math.min(GOALS_PER_WATER, dryBanks.size()) && goals.size() < GOAL_LIMIT; index++) {
				BlockPos stand = dryBanks.get(index);
				goals.put(stand, new Spot(water, stand));
			}
			if (goals.size() >= GOAL_LIMIT) break;
		}
		if (goals.isEmpty()) return null;
		Spot here = goals.get(c.v().blockPosition());
		if (here != null && canCast(c, here)) return here;
		Path path = c.v().getNavigation().createPath(goals.keySet(), 0);
		if (!exact(c, path, goals)) {
			BlockPos farthest = goals.keySet().stream().max(Comparator.comparingDouble(p -> p.distSqr(c.v().blockPosition()))).orElseThrow();
			path = Builder.workPathToStands(c, farthest, goals.keySet());
			if (!exact(c, path, goals)) return null;
		}
		BlockPos stand = path.getTarget();
		JobUtil.cacheReachableRoute(c, stand, path);
		return goals.get(stand);
	}

	private static boolean exact(Ctx c, Path path, java.util.Map<BlockPos, Spot> goals) {
		if (path == null || !path.canReach() || !goals.containsKey(path.getTarget()) || path.getEndNode() == null
				|| !path.getTarget().equals(path.getEndNode().asBlockPos())) return false;
		for (int i = 0; i < path.getNodeCount(); i++)
			if (!LoadedColumns.ready(c.level(), path.getNodePos(i))) return false;
		return true;
	}

	static boolean usable(Ctx c, Spot spot) {
		return FishermanJob.isOpenLoadedWater(c.level(), spot.water()) && dry(c, spot.stand());
	}

	static boolean canCast(Ctx c, Spot spot) {
		return c.v().onGround() && c.v().blockPosition().equals(spot.stand()) && usable(c, spot)
			&& visible(c, spot.water(), c.v().position(), c.v().getEyePosition());
	}

	static boolean dry(Ctx c, BlockPos stand) {
		var level = c.level();
		BlockPos floor = stand.below(), head = stand.above();
		var support = LoadedColumns.state(level, floor);
		var body = LoadedColumns.state(level, stand);
		var upper = LoadedColumns.state(level, head);
		return support != null && body != null && upper != null && support.isFaceSturdy(level, floor, Direction.UP)
			&& support.getFluidState().isEmpty() && body.getFluidState().isEmpty() && upper.getFluidState().isEmpty()
			&& !support.is(Blocks.MAGMA_BLOCK) && !support.is(Blocks.CAMPFIRE) && !support.is(Blocks.SOUL_CAMPFIRE)
			&& !support.is(Blocks.CACTUS) && !body.is(BlockTags.FIRE) && !body.is(Blocks.SWEET_BERRY_BUSH)
			&& body.getCollisionShape(level, stand).isEmpty() && upper.getCollisionShape(level, head).isEmpty();
	}

	private static boolean visible(Ctx c, BlockPos water, Vec3 feet, Vec3 eyes) {
		Vec3 surface = Vec3.atBottomCenterOf(water).add(0, 0.98, 0);
		if (feet.distanceToSqr(surface) > CAST_RANGE * CAST_RANGE) return false;
		BlockPos eye = BlockPos.containing(eyes);
		for (int x = Math.min(eye.getX(), water.getX()) >> 4; x <= Math.max(eye.getX(), water.getX()) >> 4; x++) {
			for (int z = Math.min(eye.getZ(), water.getZ()) >> 4; z <= Math.max(eye.getZ(), water.getZ()) >> 4; z++) {
				if (!LoadedColumns.readyChunk(c.level(), x, z)) return false;
			}
		}
		return c.level().clip(new ClipContext(eyes, surface, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, c.v()))
			.getType() == HitResult.Type.MISS;
	}
}
