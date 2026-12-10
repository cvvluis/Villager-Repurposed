package de.villagerplus.village;

import de.villagerplus.build.Builder;
import de.villagerplus.job.Lighting;
import de.villagerplus.world.LoadedColumns;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;

/** Read-only street access for a new overland route whose bell is not on its walking surface. */
final class RoadAccess {
	private static final int STREET_RADIUS = 8;
	private static final int STREET_DEPTH = 24;
	private static final int ANCHOR_RADIUS = 18;
	private static final int MIN_ANCHOR_DISTANCE = 7;
	private static final int MAX_STEPS = 24;
	private static final int MAX_WALK_CELLS = 640;
	private static final Direction[] DIRECTIONS = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
	private static final int[] STEP_HEIGHTS = {0, -1, 1};

	private RoadAccess() { }

	/**
	 * Finds an actual loaded street, then walks its local usable terrain graph. The returned feet
	 * are at the exposed surface suitable for the normal road search, not on a roof or under it.
	 * No blocks, chunk tickets, or saved route data are changed.
	 */
	static BlockPos find(ServerLevel level, VillageRef ref, BlockPos peerBell) {
		if (level == null || ref == null || peerBell == null || !LoadedColumns.ready(level, ref.bell())) return null;
		BlockPos bell = ref.bell();
		int initialRemaining = horizontalDistance(bell, peerBell);
		if (initialRemaining <= MIN_ANCHOR_DISTANCE) return null;
		BlockPos suggested = Builder.villageReturn(level, bell);
		if (!existingStreet(level, suggested)) suggested = null;
		BlockPos fromSuggested = suggested == null ? null : walkFromStreet(level, ref, peerBell, suggested, initialRemaining);
		if (fromSuggested != null) return fromSuggested;
		BlockPos street = streetFeet(level, bell, peerBell, suggested);
		return street == null ? null : walkFromStreet(level, ref, peerBell, street, initialRemaining);
	}

	private static BlockPos walkFromStreet(ServerLevel level, VillageRef ref, BlockPos peerBell, BlockPos street, int initialRemaining) {
		BlockPos bell = ref.bell();
		ArrayDeque<Walk> open = new ArrayDeque<>();
		Set<Long> seen = new HashSet<>();
		open.addLast(new Walk(street, 0));
		seen.add(street.asLong());
		BlockPos best = null;
		int bestRemaining = initialRemaining, bestSteps = Integer.MAX_VALUE;
		while (!open.isEmpty()) {
			Walk here = open.removeFirst();
			BlockPos feet = here.feet();
			int remaining = horizontalDistance(feet, peerBell);
			int bellDistance = horizontalDistance(feet, bell);
			if (bellDistance >= MIN_ANCHOR_DISTANCE && remaining <= initialRemaining - 4
					&& (remaining < bestRemaining || remaining == bestRemaining && here.steps() < bestSteps)
					&& exposedAnchor(level, ref, feet) && outwardStep(level, ref, feet, peerBell, remaining)) {
				best = feet;
				bestRemaining = remaining;
				bestSteps = here.steps();
			}
			if (here.steps() >= MAX_STEPS || seen.size() >= MAX_WALK_CELLS) continue;
			for (Direction direction : DIRECTIONS) {
				if (seen.size() >= MAX_WALK_CELLS) break;
				for (int dy : STEP_HEIGHTS) {
					BlockPos next = feet.relative(direction).above(dy);
					if (horizontalDistance(next, bell) > ANCHOR_RADIUS || Math.abs(next.getY() - street.getY()) > 8) continue;
					if (!seen.contains(next.asLong()) && canStep(level, feet, next)) {
						seen.add(next.asLong());
						open.addLast(new Walk(next, here.steps() + 1));
						if (seen.size() >= MAX_WALK_CELLS) break;
					}
				}
			}
		}
		return best;
	}

	private static BlockPos streetFeet(ServerLevel level, BlockPos bell, BlockPos peerBell, BlockPos alreadyTried) {
		BlockPos best = null;
		long bestScore = Long.MAX_VALUE;
		for (int dx = -STREET_RADIUS; dx <= STREET_RADIUS; dx++) for (int dz = -STREET_RADIUS; dz <= STREET_RADIUS; dz++) {
			BlockPos column = bell.offset(dx, 0, dz);
			Integer top = LoadedColumns.height(level, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column.getX(), column.getZ());
			if (top == null) continue;
			int high = Math.min(top, bell.getY() + 4);
			int low = Math.max(level.getMinY() + 1, bell.getY() - STREET_DEPTH);
			for (int y = high; y >= low; y--) {
				BlockPos feet = column.atY(y);
				long score = (long) (dx * dx + dz * dz) + Math.abs(y - bell.getY())
					+ 6L * horizontalDistance(feet, peerBell);
				if (score < bestScore && !feet.equals(alreadyTried) && existingStreet(level, feet)) {
					best = feet;
					bestScore = score;
				}
			}
		}
		return best;
	}

	/** A dirt path must connect to another dirt path, not just be an isolated decorative block. */
	private static boolean existingStreet(ServerLevel level, BlockPos feet) {
		if (!streetCell(level, feet)) return false;
		for (Direction direction : DIRECTIONS) {
			for (int dy : STEP_HEIGHTS) {
				BlockPos next = feet.relative(direction).above(dy);
				if (streetCell(level, next) && canStep(level, feet, next)) return true;
			}
		}
		return false;
	}

	private static boolean streetCell(ServerLevel level, BlockPos feet) {
		return feet != null && LoadedColumns.ready(level, feet)
			&& level.getBlockState(feet.below()).is(Blocks.DIRT_PATH) && standable(level, feet);
	}

	private static boolean outwardStep(ServerLevel level, VillageRef ref, BlockPos feet, BlockPos peer, int remaining) {
		for (Direction direction : DIRECTIONS) {
			for (int dy : STEP_HEIGHTS) {
				BlockPos next = feet.relative(direction).above(dy);
				if (horizontalDistance(next, peer) < remaining && exposedAnchor(level, ref, next)
						&& canStep(level, feet, next) && RoadRoute.anchorLink(level, feet, next)) return true;
			}
		}
		return false;
	}

	private static boolean exposedAnchor(ServerLevel level, VillageRef ref, BlockPos feet) {
		Integer top = LoadedColumns.height(level, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, feet.getX(), feet.getZ());
		if (top == null || top != feet.getY() || !standable(level, feet)) return false;
		BlockPos floor = feet.below();
		var ground = level.getBlockState(floor);
		// DIRT_PATH proves an existing walking connector, but isn't necessarily a legal
		// paving column in the non-exempt overland search. Join ordinary terrain instead.
		return !ground.is(Blocks.DIRT_PATH) && !Roads.isProtectedLaneCell(level, floor) && !Lighting.protectedVillageCell(level, ref, floor)
			&& (ground.is(Blocks.GRAVEL) || Roads.repairable(level, new Roads.Repair(floor, Blocks.GRAVEL.defaultBlockState())));
	}

	/** Symmetric one-block walking graph, accounting for dirt-path and slab surface heights. */
	private static boolean canStep(ServerLevel level, BlockPos from, BlockPos to) {
		if (!standable(level, to) || Math.abs(surfaceY(level, from) - surfaceY(level, to)) > 1.0) return false;
		if (from.getY() == to.getY()) return true;
		BlockPos lower = from.getY() < to.getY() ? from : to;
		return clear(level, lower.above(2));
	}

	private static boolean standable(ServerLevel level, BlockPos feet) {
		if (!LoadedColumns.ready(level, feet) || feet.getY() <= level.getMinY() || feet.getY() >= level.getMaxY() - 1) return false;
		BlockPos floor = feet.below();
		var state = level.getBlockState(floor);
		return state.getFluidState().isEmpty() && !state.hasBlockEntity() && !state.is(Blocks.FARMLAND)
			&& (state.is(Blocks.DIRT_PATH) || state.is(BlockTags.SLABS)
				|| state.isFaceSturdy(level, floor, Direction.UP))
			&& !state.getCollisionShape(level, floor).isEmpty()
			&& clear(level, feet) && clear(level, feet.above());
	}

	private static boolean clear(ServerLevel level, BlockPos pos) {
		var state = level.getBlockState(pos);
		return !state.hasBlockEntity() && state.getFluidState().isEmpty() && state.getCollisionShape(level, pos).isEmpty();
	}

	private static double surfaceY(ServerLevel level, BlockPos feet) {
		BlockPos floor = feet.below();
		return floor.getY() + level.getBlockState(floor).getCollisionShape(level, floor).max(Direction.Axis.Y);
	}

	private static int horizontalDistance(BlockPos a, BlockPos b) {
		return Math.abs(a.getX() - b.getX()) + Math.abs(a.getZ() - b.getZ());
	}

	private record Walk(BlockPos feet, int steps) { }
}
