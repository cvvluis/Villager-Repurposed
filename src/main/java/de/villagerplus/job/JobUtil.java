package de.villagerplus.job;

import de.villagerplus.village.VillageMessages;
import de.villagerplus.Config;
import de.villagerplus.VillagerMemory;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class JobUtil {
	private static final long APPROACH_RETRY_COOLDOWN = 40L;
	private static final long APPROACH_TASK_COOLDOWN = 4201L;
	private static final long LONG_ROUTE_CACHE_TICKS = 40L;
	private static final long SHARED_STAND_LEASE_TICKS = 80L;
	private static final int MAX_SPECIAL_DELIVERY_STAND_PROBES = 3;
	private static final int[][] DELIVERY_STAND_OFFSETS = {
		{ 3, 0 }, { 2, 2 }, { 0, 3 }, { -2, 2 }, { -3, 0 }, { -2, -2 }, { 0, -3 }, { 2, -2 },
		{ 3, 1 }, { 1, 3 }, { -1, 3 }, { -3, 1 }, { -3, -1 }, { -1, -3 }, { 1, -3 }, { 3, -1 }
	};
	private static final Map<UUID, String> LONG_ROUTE_DIAGNOSTICS = new HashMap<>();
	private static final Map<UUID, LongRouteAttempt> LONG_ROUTE_ATTEMPTS = new HashMap<>();
	private static final Map<ServerLevel, Map<UUID, SharedStandReservation>> SHARED_STAND_RESERVATIONS = new WeakHashMap<>();
	private static long longRouteSearches;
	private static long longRouteCacheReuses;
	private static long longRouteMissCold, longRouteMissGoalChange, longRouteMissExpired, longRouteMissNearWaypoint;
	private record LongRouteAttempt(BlockPos goal, BlockPos waypoint, long retryAt) { }
	/** Consecutive failed long routes (unreachable, at most {@link #STRAND_MAX_ROUTE_NODES} nodes) while the worker stays in place. */
	private record StrandWatch(BlockPos anchor, long firstFail, long lastFail, int failures) { }
	static final int STRAND_MIN_FAILURES = 3;
	static final long STRAND_MIN_TICKS = 600L;
	static final long STRAND_RECENT_TICKS = 400L;
	static final long STRAND_QUIET_TICKS = 1200L;
	static final int STRAND_MAX_ROUTE_NODES = 4;
	/**
	 * An unreachable long route of up to this many nodes counts as a failure for the strand watch. The partial route of a resident
	 * boxed into a small room (observed: a sealed 5x4 kitchen back room behind a counter, route=5 nodes) is longer than the
	 * {@link #STRAND_MAX_ROUTE_NODES} of a pit; the rescue itself still needs the block model to prove there is no way home.
	 */
	static final int STRAND_FAILURE_ROUTE_NODES = 8;

	/** True when an unreachable long route of this many nodes is evidence for a boxed-in worker. */
	static boolean countsAsStrandFailure(int partialRouteNodes) {
		return partialRouteNodes <= STRAND_FAILURE_ROUTE_NODES;
	}
	private static final Map<UUID, StrandWatch> STRAND_WATCH = new HashMap<>();
	private static final Map<UUID, Long> STRAND_QUIET_UNTIL = new HashMap<>();
	private static final Map<UUID, Long> PERCH_NUDGE_AT = new HashMap<>();
	private static final Map<UUID, Integer> PERCH_REPEATS = new HashMap<>();
	static final long PERCH_NUDGE_SPACING = 60L;
	private record SharedStandReservation(BlockPos target, BlockPos stand, long expiresAt) { }

	private JobUtil() {
	}

	public static String lastLongRouteDiagnostic() {
		return LONG_ROUTE_DIAGNOSTICS.values().stream().reduce((first, second) -> second).orElse("");
	}

	public static String lastLongRouteDiagnostic(Villager villager) {
		return villager == null ? "" : LONG_ROUTE_DIAGNOSTICS.getOrDefault(villager.getUUID(), "");
	}

	static boolean shouldReuseLongRoute(BlockPos cachedGoal, BlockPos requestedGoal, BlockPos waypoint,
		long now, long retryAt, Vec3 workerPosition) {
		return cachedGoal != null && requestedGoal != null && cachedGoal.equals(requestedGoal) && now < retryAt
			&& (waypoint == null || workerPosition.distanceToSqr(Vec3.atBottomCenterOf(waypoint)) > 4.0);
	}

	static String longRoutePerf() {
		return "Langweg A*-Suchen " + longRouteSearches + ", Cache-Wiederverwendungen " + longRouteCacheReuses
			+ ", Cache-Fehlgründe [kalt=" + longRouteMissCold + ", Zielwechsel=" + longRouteMissGoalChange
			+ ", abgelaufen=" + longRouteMissExpired + ", Wegpunkt erreicht=" + longRouteMissNearWaypoint + "]";
	}

	static void clearLongRoute(Villager villager) {
		if (villager == null) return;
		LONG_ROUTE_ATTEMPTS.remove(villager.getUUID());
		LONG_ROUTE_DIAGNOSTICS.remove(villager.getUUID());
	}

	/** Cancel only navigation owned by the now-invalid job goal, not an unrelated brain task. */
	static void stopRouteTo(Villager villager, BlockPos goal) {
		LongRouteAttempt cached = LONG_ROUTE_ATTEMPTS.get(villager.getUUID());
		BlockPos waypoint = cached != null && goal.equals(cached.goal()) ? cached.waypoint() : null;
		var brain = villager.getBrain();
		if (brain.getMemory(MemoryModuleType.WALK_TARGET).map(m -> m.getTarget().currentBlockPosition())
				.filter(p -> p.equals(goal) || p.equals(waypoint)).isPresent()) {
			villager.getNavigation().stop();
			brain.eraseMemory(MemoryModuleType.WALK_TARGET);
		}
		if (cached != null && goal.equals(cached.goal())) clearLongRoute(villager);
	}

	/** Return only the current Brain waypoint of a real positive bounded route to this exact goal. */
	static BlockPos currentReachableLongWaypoint(Villager villager, BlockPos goal, long now) {
		LongRouteAttempt attempt = LONG_ROUTE_ATTEMPTS.get(villager.getUUID());
		if (attempt == null || !goal.equals(attempt.goal()) || attempt.waypoint() == null
			|| now < attempt.retryAt() - LONG_ROUTE_CACHE_TICKS || now >= attempt.retryAt()) return null;
		var walk = villager.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
		return walk != null && attempt.waypoint().equals(walk.getTarget().currentBlockPosition()) ? attempt.waypoint() : null;
	}

	public static boolean failedLongRoute(Villager villager, BlockPos goal, long now) {
		LongRouteAttempt attempt = LONG_ROUTE_ATTEMPTS.get(villager.getUUID());
		return attempt != null && attempt.goal().equals(goal) && attempt.waypoint() == null && now < attempt.retryAt();
	}

	static void clearLongRoutes() {
		LONG_ROUTE_ATTEMPTS.clear();
		LONG_ROUTE_DIAGNOSTICS.clear();
		longRouteSearches = 0L;
		longRouteCacheReuses = 0L;
		longRouteMissCold = longRouteMissGoalChange = longRouteMissExpired = longRouteMissNearWaypoint = 0L;
		STRAND_WATCH.clear();
		STRAND_QUIET_UNTIL.clear();
		PERCH_NUDGE_AT.clear();
		PERCH_REPEATS.clear();
		PERCH_LOOPS.clear();
	}

	/** Records one failed long route; a move of more than 2 blocks since the first failure restarts the count. */
	static void noteRouteFailure(UUID id, BlockPos position, long now) {
		StrandWatch watch = STRAND_WATCH.get(id);
		if (STRAND_WATCH.size() > 512) STRAND_WATCH.clear();
		if (watch == null || !sameSpot(watch.anchor(), position) || now - watch.lastFail() > STRAND_RECENT_TICKS) {
			STRAND_WATCH.put(id, new StrandWatch(position.immutable(), now, now, 1));
			return;
		}
		STRAND_WATCH.put(id, new StrandWatch(watch.anchor(), watch.firstFail(), now, watch.failures() + 1));
	}

	static void clearRouteFailures(UUID id) {
		STRAND_WATCH.remove(id);
	}

	/**
	 * True when the worker failed at least {@link #STRAND_MIN_FAILURES} long routes within a window of at least
	 * {@link #STRAND_MIN_TICKS} without leaving its spot (+-2 blocks), the last failure is recent, and no rescue ran lately.
	 * Pure state check; the caller still has to prove with the real blocks that there is no way home.
	 */
	static boolean routeStrandSuspected(UUID id, BlockPos position, long now) {
		StrandWatch watch = STRAND_WATCH.get(id);
		if (watch == null || now < STRAND_QUIET_UNTIL.getOrDefault(id, 0L)) return false;
		return watch.failures() >= STRAND_MIN_FAILURES && now - watch.firstFail() >= STRAND_MIN_TICKS
			&& now - watch.lastFail() <= STRAND_RECENT_TICKS && sameSpot(watch.anchor(), position);
	}

	static void markRescued(UUID id, long now) {
		STRAND_WATCH.remove(id);
		PERCH_LOOPS.remove(id);
		STRAND_QUIET_UNTIL.put(id, now + STRAND_QUIET_TICKS);
	}

	private static boolean sameSpot(BlockPos a, BlockPos b) {
		return Math.abs(a.getX() - b.getX()) <= 2 && Math.abs(a.getZ() - b.getZ()) <= 2 && Math.abs(a.getY() - b.getY()) <= 2;
	}

	/** True while the worker's cached long-route search to exactly this goal found no complete path. */
	public static boolean longRouteKnownUnreachable(Villager villager, BlockPos goal) {
		LongRouteAttempt cached = LONG_ROUTE_ATTEMPTS.get(villager.getUUID());
		return cached != null && cached.waypoint() == null && cached.goal().equals(goal);
	}

	private static void rememberLongRouteDiagnostic(Villager villager, String diagnostic) {
		if (LONG_ROUTE_DIAGNOSTICS.size() > 256) LONG_ROUTE_DIAGNOSTICS.clear();
		String previous = LONG_ROUTE_DIAGNOSTICS.put(villager.getUUID(), diagnostic);
		// Dev aid: surface a worker's changed long-route outcome once instead of keeping it only in memory.
		if (previous == null || !previous.substring(0, Math.min(previous.length(), 12)).equals(diagnostic.substring(0, Math.min(diagnostic.length(), 12)))) {
			StringBuilder from = new StringBuilder();
			for (StackTraceElement frame : new Throwable().getStackTrace()) {
				String cls = frame.getClassName();
				if (cls.endsWith("JobUtil") || cls.endsWith("JobManager")) continue;
				from.append(cls.substring(cls.lastIndexOf('.') + 1)).append('.').append(frame.getMethodName()).append(':').append(frame.getLineNumber()).append(' ');
				if (from.length() > 90) break;
			}
			org.slf4j.LoggerFactory.getLogger("villagerplus").info("Langweg {}: {} via {}", villager.getName().getString(), diagnostic, from.toString().trim());
		}
	}

	/**
	 * Stand position (bottom centre of the feet cell) next to a villager that stands ON a tall collision block (fence, wall, closed
	 * gate: collision height 1.5), or null when it is not perched or no safe spot is near. Vanilla ground navigation cannot start a
	 * path from such a perch (the start cell counts as blocked, so every route fails with a one-node path) although the villager got
	 * up there from a neighbouring full block (step height 0.6), so it stays frozen forever. The spot lies within two blocks, needs
	 * a free body box, a sturdy dry floor that is neither fire, magma, cactus nor a berry bush and at most three blocks lower;
	 * for distance two the cell in between must be free at perch height. A real drop of one block or more is preferred over the
	 * top of a neighbouring block (which is within step height of the post again), then the nearer spot.
	 */
	static Vec3 perchStepOff(ServerLevel level, Villager v) {
		BlockPos feet = v.blockPosition();
		BlockPos support = feet.below();
		if (!de.villagerplus.world.LoadedColumns.ready(level, support)) return null;
		VoxelShape shape = level.getBlockState(support).getCollisionShape(level, support);
		if (shape.isEmpty() || shape.max(Direction.Axis.Y) <= 1.0001) return null;
		double top = support.getY() + shape.max(Direction.Axis.Y);
		if (Math.abs(v.getY() - top) > 0.1) return null;
		Vec3 best = null;
		double bestRank = Double.MAX_VALUE;
		for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
			if (dx == 0 && dz == 0) continue;
			int distance = Math.max(Math.abs(dx), Math.abs(dz));
			if (distance == 2) {
				BlockPos mid = feet.offset(dx / 2, 0, dz / 2);
				if (!de.villagerplus.world.LoadedColumns.ready(level, mid) || !level.getBlockState(mid).getCollisionShape(level, mid).isEmpty()
					|| !level.getBlockState(mid.above()).getCollisionShape(level, mid.above()).isEmpty()) continue;
			}
			BlockPos column = feet.offset(dx, 0, dz);
			if (!de.villagerplus.world.LoadedColumns.ready(level, column)) continue;
			for (int drop = 0; drop <= 3; drop++) {
				BlockPos stand = column.below(drop);
				BlockPos floor = stand.below();
				if (!de.villagerplus.world.LoadedColumns.ready(level, floor)) break;
				if (!level.getBlockState(stand).getFluidState().isEmpty()) break;
				var floorState = level.getBlockState(floor);
				VoxelShape floorShape = floorState.getCollisionShape(level, floor);
				if (floorShape.isEmpty()) {
					// Nothing to stand on yet: only continue when the body can fall through this cell.
					if (!level.getBlockState(stand).getCollisionShape(level, stand).isEmpty()) break;
					continue;
				}
				double standY = floor.getY() + floorShape.max(Direction.Axis.Y);
				boolean safe = floorState.getFluidState().isEmpty() && floorState.isFaceSturdy(level, floor, Direction.UP)
					&& !floorState.is(net.minecraft.world.level.block.Blocks.MAGMA_BLOCK) && !floorState.is(net.minecraft.world.level.block.Blocks.CACTUS)
					&& !floorState.is(net.minecraft.world.level.block.Blocks.CAMPFIRE) && !floorState.is(net.minecraft.world.level.block.Blocks.SOUL_CAMPFIRE)
					&& !floorState.is(net.minecraft.world.level.block.Blocks.SWEET_BERRY_BUSH) && !floorState.is(net.minecraft.tags.BlockTags.FIRE);
				double cx = stand.getX() + 0.5, cz = stand.getZ() + 0.5;
				double down = v.getY() - standY;
				if (safe && down >= -0.01
					&& level.noCollision(v, v.getBoundingBox().move(cx - v.getX(), standY - v.getY(), cz - v.getZ()))) {
					double rank = (down >= 1.0 ? 0.0 : 100.0) + distance * 10.0 + Math.abs(down);
					if (rank < bestRank) {
						bestRank = rank;
						best = new Vec3(cx, standY, cz);
					}
				}
				break;
			}
		}
		return best;
	}

	/**
	 * Sets a villager that stands on a fence-like perch down on the nearest safe floor (at most two blocks sideways, at most three
	 * down). Called when a walk makes no progress; rate limited per villager. Returns true when the villager was moved.
	 */
	static boolean stepOffPerch(Ctx c) {
		Villager v = c.v();
		if (!v.onGround()) return false;
		UUID id = v.getUUID();
		long last = PERCH_NUDGE_AT.getOrDefault(id, -1_000_000L);
		// A villager that climbs back onto a post right after being set down (something keeps sending it there) is moved less and
		// less often: the spacing doubles with every repeat inside 400 ticks, up to 2400 ticks.
		int repeats = c.now() - last <= 400L ? PERCH_REPEATS.getOrDefault(id, 0) : 0;
		if (c.now() - last < Math.min(2400L, PERCH_NUDGE_SPACING << Math.min(repeats, 6))) return false;
		Vec3 stand = perchStepOff(c.level(), v);
		if (stand == null) return false;
		if (PERCH_NUDGE_AT.size() > 512) { PERCH_NUDGE_AT.clear(); PERCH_REPEATS.clear(); }
		PERCH_NUDGE_AT.put(id, c.now());
		PERCH_REPEATS.put(id, c.now() - last <= 400L ? repeats + 1 : 1);
		notePerchNudge(id, v.blockPosition(), c.now());
		Vec3 from = v.position();
		v.getNavigation().stop();
		v.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
		v.setDeltaMovement(Vec3.ZERO);
		v.teleportTo(stand.x, stand.y, stand.z);
		v.resetFallDistance();
		org.slf4j.LoggerFactory.getLogger("villagerplus").info("Villagers: Repurposed: {} stand auf einem Zaunpfosten bei {} und wurde auf den Boden bei {} gesetzt",
			c.mem().name, from, stand);
		return true;
	}

	/** A perch step-off counts towards a loop while the next one follows within this many ticks and within {@link #PERCH_LOOP_RADIUS} blocks. */
	static final long PERCH_LOOP_WINDOW_TICKS = 1500L;
	static final int PERCH_LOOP_RADIUS = 6;
	/** Step-offs in a row from one spot after which the resident is brought back to the village street instead of being set down again. */
	static final int PERCH_LOOP_NUDGES = 3;
	private record PerchLoop(BlockPos spot, long lastAt, int nudges) { }
	private static final Map<UUID, PerchLoop> PERCH_LOOPS = new HashMap<>();

	/**
	 * Records one step-off from a perch. Natural runs (seed 4242): villagers climbed from a barrel onto the fence post beside it, were set
	 * down, and walked straight back onto it 9 to 19 times in a row (about 2500 ticks each time) because the escalating spacing between
	 * step-offs never let the strand watch (three failed routes from one spot) see a stuck resident while he stood on the ground.
	 */
	static void notePerchNudge(UUID id, BlockPos spot, long now) {
		if (PERCH_LOOPS.size() > 512) PERCH_LOOPS.clear();
		PerchLoop previous = PERCH_LOOPS.get(id);
		boolean continues = previous != null && now >= previous.lastAt() && now - previous.lastAt() <= PERCH_LOOP_WINDOW_TICKS
			&& Math.abs(previous.spot().getX() - spot.getX()) <= PERCH_LOOP_RADIUS && Math.abs(previous.spot().getZ() - spot.getZ()) <= PERCH_LOOP_RADIUS;
		PERCH_LOOPS.put(id, new PerchLoop(continues ? previous.spot() : spot.immutable(), now, continues ? previous.nudges() + 1 : 1));
	}

	/** True when the resident was set down from perches at least {@link #PERCH_LOOP_NUDGES} times in a row from one spot and the last time is recent. */
	static boolean perchLoopSuspected(UUID id, long now) {
		PerchLoop loop = PERCH_LOOPS.get(id);
		if (loop == null || now < STRAND_QUIET_UNTIL.getOrDefault(id, 0L)) return false;
		return loop.nudges() >= PERCH_LOOP_NUDGES && now >= loop.lastAt() && now - loop.lastAt() <= PERCH_LOOP_WINDOW_TICKS;
	}

	private static final Map<UUID, Vec3> PIN_CHECK_AT = new HashMap<>();

	/**
	 * A worker that has not moved since the previous stall check although it keeps being sent somewhere is usually pinned by vanilla's
	 * own "go to the potential job site" goal, which overwrites the walk target every brain tick (natural runs: a plan owner sat in a
	 * house doorway for tens of thousands of ticks, 70 blocks from its plan site). Forget that unreachable claim so the task walk wins.
	 */
	static void dropPinningJobSite(Ctx c) {
		Villager v = c.v();
		if (PIN_CHECK_AT.size() > 512) PIN_CHECK_AT.clear();
		Vec3 before = PIN_CHECK_AT.put(v.getUUID(), v.position());
		if (before == null || before.distanceToSqr(v.position()) > 2.25) return;
		if (!v.getBrain().hasMemoryValue(MemoryModuleType.POTENTIAL_JOB_SITE)) return;
		v.getBrain().eraseMemory(MemoryModuleType.POTENTIAL_JOB_SITE);
		org.slf4j.LoggerFactory.getLogger("villagerplus").info("Villagers: Repurposed: {} haengt bei {} fest und wurde vom unerreichbaren Arbeitsplatz-Anspruch geloest",
			c.mem().name, v.blockPosition().toShortString());
	}

	/** A cached failed search must not leave vanilla navigation retrying the same long target each AI tick. */
	private static void clearUnreachableWalkTarget(Villager villager) {
		villager.getNavigation().stop();
		villager.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
	}

	/** Laeuft zum Ziel. Gibt true zurueck, sobald der Dorfbewohner nah genug ist. */
	public static boolean approach(Ctx c, Vec3 pos, double reach) {
		JobState st = c.st();
		if (c.v().position().distanceToSqr(pos) <= reach * reach) {
			st.stuckCount = 0;
			st.walkStart = 0;
			st.bestDist = 0.0;
			return true;
		}
		if (st.walkStart == 0) {
			st.walkStart = c.now();
		} else if (c.now() - st.walkStart > 1500) {
			// Kommt nicht hin: dieses Ziel aufgeben; waehrenddessen bleiben gemeinsame
			// Dorfaufgaben moeglich, und ohne Ersatzarbeit greift anschliessend Staffing.
			abortApproach(c, APPROACH_TASK_COOLDOWN);
			return false;
		}
		// Haengen-Erkennung: kommt der Dorfbewohner dem Ziel ueber lange Zeit nicht merklich naeher (z.B. weil die
		// Wegfindung scheitert und er nur herumirrt), wird er sicher in die Naehe des Ziels gesetzt.
		Vec3 here = c.v().position();
		double dist = here.distanceTo(pos);
		if (st.walkStart == c.now() || st.bestDist <= 0.0 || dist < st.bestDist - 1.5) {
			st.bestDist = dist;
			st.lastMoveAt = c.now();
		} else if (c.now() - st.lastMoveAt > 240) {
			// Anti-Haengetask: kein Teleport mehr. Zwei Neuversuche der Wegfindung, beim dritten Mal wird der Task abgebrochen,
			// bekommt Abklingzeit und der Dorfbewohner waehlt eine andere Aufgabe.
			st.lastMoveAt = c.now();
			st.stuckCount++;
			c.v().getNavigation().stop();
			c.v().getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
			stepOffPerch(c);
			dropPinningJobSite(c);
			if (st.stuckCount >= 3) {
				abortApproach(c, APPROACH_TASK_COOLDOWN);
				return false;
			}
		}		c.v().getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(pos, (float) Math.min(0.55, 0.45 * Skills.speed(c.mem())), 1));
		return false;
	}

	/**
	 * Abandons one unreachable target without freezing the whole villager for its task cooldown.
	 * The global cooldown only yields briefly; task slots stay idle beyond JobManager's idle-role
	 * reassignment threshold, which lets shared market/build work run or lets Staffing choose a role.
	 */
	private static void abortApproach(Ctx c, long taskCooldown) {
		JobState st = c.st();
		c.v().getNavigation().stop();
		c.v().getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
		st.clearTarget();
		st.stuckCount = 0;
		st.bestDist = 0.0;
		st.cooldownUntil = c.now() + APPROACH_RETRY_COOLDOWN;
		st.idleUntil[0] = c.now() + taskCooldown;
		st.idleUntil[1] = c.now() + taskCooldown;
	}

	/** Nahe am Ziel eine Stelle, an der ein Dorfbewohner (2 Bloecke hoch) frei stehen kann und die Luft/Boden hat. */
	public static Vec3 safeSpot(ServerLevel level, Vec3 target) {
		BlockPos base = BlockPos.containing(target);
		for (int dy = 0; dy <= 6; dy++) {
			BlockPos feet = base.above(dy);
			if (!de.villagerplus.world.LoadedColumns.ready(level, feet)) {
				return null;
			}
			if (level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
				&& level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty()
				&& level.getBlockState(feet.below()).isFaceSturdy(level, feet.below(), net.minecraft.core.Direction.UP)) {
				return Vec3.atBottomCenterOf(feet);
			}
		}
		return null;
	}

	public static boolean approach(Ctx c, BlockPos pos, double reach) {
		return approach(c, Vec3.atBottomCenterOf(pos), reach);
	}

	/** Stable resident-specific slot among a distributed ring around a shared delivery point. */
	static int deliveryStandSlot(UUID residentId) {
		long mixed = residentId.getMostSignificantBits()
			^ Long.rotateLeft(residentId.getLeastSignificantBits(), 23);
		mixed ^= mixed >>> 30;
		mixed *= 0xBF58476D1CE4E5B9L;
		mixed ^= mixed >>> 27;
		return (int) Long.remainderUnsigned(mixed, DELIVERY_STAND_OFFSETS.length);
	}

	/**
	 * Picks a loaded, supported, two-block-clear position close enough to interact with the
	 * shared container. Short leases reserve each selected slot; loaded walkers and occupants
	 * also block a slot so a villager does not join an existing queue. No chunk is requested.
	 */
	public static BlockPos sharedStandSpot(Ctx c, BlockPos target, double interactionDistance) {
		return sharedStandSpot(c, target, Vec3.atBottomCenterOf(target), interactionDistance);
	}

	/** Chooses a stand around a block while enforcing range to the actual interacting entity. */
	public static BlockPos sharedStandSpot(Ctx c, BlockPos target, Vec3 interactionPoint, double interactionDistance) {
		long now = c.now();
		UUID resident = c.v().getUUID();
		synchronized (SHARED_STAND_RESERVATIONS) {
			Map<UUID, SharedStandReservation> reservations = SHARED_STAND_RESERVATIONS.computeIfAbsent(c.level(), ignored -> new HashMap<>());
			reservations.values().removeIf(reservation -> reservation.expiresAt() <= now);
			SharedStandReservation own = reservations.get(resident);
			if (own != null && !own.target().equals(target)) {
				reservations.remove(resident);
				own = null;
			}

			Set<BlockPos> occupied = new HashSet<>();
			for (Villager other : c.level().getEntitiesOfClass(Villager.class, new net.minecraft.world.phys.AABB(target).inflate(8.0),
				villager -> villager != c.v() && villager.isAlive())) {
				BlockPos feet = BlockPos.containing(other.position());
				if (feet.distSqr(target) <= 25.0) occupied.add(feet);
				other.getBrain().getMemory(MemoryModuleType.WALK_TARGET)
					.map(WalkTarget::getTarget).map(targetTracker -> targetTracker.currentBlockPosition())
					.filter(walk -> walk.distSqr(target) <= 25.0).ifPresent(occupied::add);
			}

			if (own != null && availableSharedStand(c, target, own.stand(), interactionPoint, interactionDistance,
				reservations, occupied, resident, false)) {
				reservations.put(resident, new SharedStandReservation(target.immutable(), own.stand(), now + SHARED_STAND_LEASE_TICKS));
				return own.stand();
			}
			if (own != null) reservations.remove(resident);

			int rotation = (int) Math.floorMod(now / 20L, DELIVERY_STAND_OFFSETS.length);
			int start = (deliveryStandSlot(resident) + rotation) % DELIVERY_STAND_OFFSETS.length;
			for (int attempt = 0; attempt < DELIVERY_STAND_OFFSETS.length; attempt++) {
				int[] offset = DELIVERY_STAND_OFFSETS[(start + attempt) % DELIVERY_STAND_OFFSETS.length];
				BlockPos candidate = target.offset(offset[0], 0, offset[1]);
				if (!de.villagerplus.world.LoadedColumns.ready(c.level(), candidate)) continue;
				BlockPos surface = de.villagerplus.world.LoadedColumns.heightmapPos(c.level(), net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, candidate);
				Vec3 safe = safeSpot(c.level(), Vec3.atBottomCenterOf(surface));
				if (safe == null || safe.distanceToSqr(interactionPoint) > interactionDistance * interactionDistance) continue;
				BlockPos stand = BlockPos.containing(safe);
				// The freshly returned safeSpot is already the exact center of this stand.
				if (!availableSharedStand(c, target, stand, interactionPoint, interactionDistance,
					reservations, occupied, resident, true)) continue;
				reservations.put(resident, new SharedStandReservation(target.immutable(), stand, now + SHARED_STAND_LEASE_TICKS));
				return stand;
			}
			reservations.remove(resident);
			return null;
		}
	}

	private static boolean availableSharedStand(Ctx c, BlockPos target, BlockPos stand, Vec3 interactionPoint,
		double interactionDistance, Map<UUID, SharedStandReservation> reservations, Set<BlockPos> occupied, UUID resident,
			boolean freshGeometryProven) {
		if (!de.villagerplus.world.LoadedColumns.ready(c.level(), stand) || occupied.contains(stand)
			|| Vec3.atBottomCenterOf(stand).distanceToSqr(interactionPoint) > interactionDistance * interactionDistance) return false;
		if (!freshGeometryProven) {
			Vec3 safe = safeSpot(c.level(), Vec3.atBottomCenterOf(stand));
			if (safe == null || !BlockPos.containing(safe).equals(stand)) return false;
		}
		for (Map.Entry<UUID, SharedStandReservation> entry : reservations.entrySet()) {
			SharedStandReservation reservation = entry.getValue();
			if (!entry.getKey().equals(resident) && reservation.target().equals(target) && reservation.stand().equals(stand)) return false;
		}
		return true;
	}

	private static BlockPos deliveryStandSpot(Ctx c, BlockPos chest) {
		return sharedStandSpot(c, chest, 4.0);
	}

	/** Approaches a stable shared-interaction slot while preserving anti-stuck state for that slot. */
	public static boolean approachShared(Ctx c, BlockPos stand, double reach) {
		if (!stand.equals(c.st().target) || c.st().targetEntity != null) {
			c.st().target = stand.immutable();
			c.st().targetEntity = null;
			c.st().walkStart = 0;
			c.st().bestDist = 0.0;
			c.st().lastMoveAt = 0;
			c.st().stuckCount = 0;
		}
		return approachLong(c, stand, reach);
	}

	/** Uses the builder's bounded long-route search to feed short waypoints to vanilla navigation. */
	public static boolean approachLong(Ctx c, BlockPos pos, double reach) {
		if (approach(c,pos,reach)) {
			LONG_ROUTE_ATTEMPTS.remove(c.v().getUUID());
			clearRouteFailures(c.v().getUUID());
			return true;
		}
		if (c.st().cooldownUntil>c.now()) {
			rememberLongRouteDiagnostic(c.v(), "cooldown from=" + c.v().blockPosition().toShortString() + " goal=" + pos.toShortString());
			return false;
		}
		UUID workerId = c.v().getUUID();
		LongRouteAttempt cached = LONG_ROUTE_ATTEMPTS.get(workerId);
		if (cached != null && shouldReuseLongRoute(cached.goal(), pos, cached.waypoint(), c.now(), cached.retryAt(), c.v().position())) {
			longRouteCacheReuses++;
			if (cached.waypoint() != null) {
				var walk = c.v().getBrain().getMemory(MemoryModuleType.WALK_TARGET);
				if (walk.isPresent()) c.v().getBrain().setMemory(MemoryModuleType.WALK_TARGET,
					new WalkTarget(cached.waypoint(), walk.get().getSpeedModifier(), 1));
			} else clearUnreachableWalkTarget(c.v());
			return false;
		}
		longRouteSearches++;
		// Classify a search that was already going to run; never change cache/rescue policy.
		if (cached == null) longRouteMissCold++;
		else if (!cached.goal().equals(pos)) longRouteMissGoalChange++;
		else if (c.now() >= cached.retryAt()) longRouteMissExpired++;
		else longRouteMissNearWaypoint++;
		var route=de.villagerplus.build.Builder.workPath(c,pos);
		if(route==null||!route.canReach()) {
			LONG_ROUTE_ATTEMPTS.put(workerId, new LongRouteAttempt(pos.immutable(), null, c.now() + LONG_ROUTE_CACHE_TICKS));
			if (route == null || countsAsStrandFailure(route.getNodeCount())) {
				noteRouteFailure(workerId, c.v().blockPosition(), c.now());
				stepOffPerch(c);
			}
			clearUnreachableWalkTarget(c.v());
			rememberLongRouteDiagnostic(c.v(), "unreachable from=" + c.v().blockPosition().toShortString() + " goal=" + pos.toShortString()
				+ " route=" + (route == null ? "null" : route.getNodeCount() + " nodes"));
			return false;
		}
		if (route.getNodeCount() > STRAND_MAX_ROUTE_NODES) clearRouteFailures(workerId);
		BlockPos waypoint = cacheReachableRoute(c, pos, route);
		var walk=c.v().getBrain().getMemory(MemoryModuleType.WALK_TARGET);
		if(walk.isPresent()) c.v().getBrain().setMemory(MemoryModuleType.WALK_TARGET,
			new WalkTarget(waypoint,walk.get().getSpeedModifier(),1));
		rememberLongRouteDiagnostic(c.v(), "reachable from=" + c.v().blockPosition().toShortString() + " goal=" + pos.toShortString()
			+ " waypoint=" + waypoint.toShortString() + " nodes=" + route.getNodeCount());
		return false;
	}

	public static BlockPos cacheReachableRoute(Ctx c, BlockPos pos, net.minecraft.world.level.pathfinder.Path route) {
		BlockPos waypoint=pos;
		for(int i=0;i<route.getNodeCount();i++) {
			BlockPos node=route.getNodePos(i);
			if(c.v().position().distanceToSqr(Vec3.atBottomCenterOf(node))>100.0) break;
			waypoint=node;
		}
		LONG_ROUTE_ATTEMPTS.put(c.v().getUUID(), new LongRouteAttempt(pos.immutable(), waypoint.immutable(), c.now() + LONG_ROUTE_CACHE_TICKS));
		return waypoint;
	}

	public static void swing(Villager v) {
		v.swing(InteractionHand.MAIN_HAND);
	}

	/** Steckt das Item ins Inventar, Reste landen auf dem Boden. */
	public static void give(ServerLevel level, Villager v, ItemStack stack) {
		ItemStack rest = v.getInventory().addItem(stack);
		if (!rest.isEmpty()) {
			v.spawnAtLocation(level, rest);
		}
	}

	public static int count(Container c, Predicate<ItemStack> p) {
		int n = 0;
		for (int i = 0; i < c.getContainerSize(); i++) {
			ItemStack s = c.getItem(i);
			if (!s.isEmpty() && p.test(s)) {
				n += s.getCount();
			}
		}
		return n;
	}

	/** Entnimmt bis zu {@code amount} Items. Gibt die entnommene Menge zurueck. */
	public static int take(Container c, Predicate<ItemStack> p, int amount) {
		int taken = 0;
		for (int i = 0; i < c.getContainerSize() && taken < amount; i++) {
			ItemStack s = c.getItem(i);
			if (!s.isEmpty() && p.test(s)) {
				int n = Math.min(amount - taken, s.getCount());
				c.removeItem(i, n);
				taken += n;
			}
		}
		if (taken > 0) {
			c.setChanged();
		}
		return taken;
	}

	/** Legt Items in einen Behaelter; was nicht passt, faellt neben den Dorfbewohner. */
	public static void insert(Ctx c, Container box, ItemStack stack) {
		ItemStack rest = insertRemainder(c, box, stack);
		if (!rest.isEmpty()) {
			give(c.level(), c.v(), rest);
		}
	}

	/** Performs a quota-aware insert and returns every unaccepted item to the caller. */
	public static ItemStack insertRemainder(Ctx c, Container box, ItemStack stack) {
		return c.village() == null ? HopperBlockEntity.addItem(null, box, stack, null)
			: de.villagerplus.village.StockPolicy.insertVillage(c.level(), c.village(), stack);
	}

	/** Collect fresh job drops. Player throws use the separate nearby offer rules. */
	public static void collectDrops(Ctx c, double radius, int maxAge) {
		List<ItemEntity> items = c.level().getEntitiesOfClass(ItemEntity.class, c.v().getBoundingBox().inflate(radius),
			e -> e.isAlive() && e.getAge() < maxAge && !(e.getOwner() instanceof net.minecraft.world.entity.player.Player)
				&& !LooseItemPickup.isReserved(e, c.now()));
		for (ItemEntity e : items) LooseItemPickup.takeAvailable(c, e);
	}

	/** Dorfkiste der Dorfmitte, sonst eine gemerkte/nahe Truhe. */
	public static BlockPos chest(Ctx c) {
		if (c.village() != null) {
			return communalDeliveryChest(c);
		}
		return findNearbyChest(c);
	}

	public static Container box(Ctx c) {
		BlockPos p = chest(c);
		return p == null ? null : HopperBlockEntity.getContainerAt(c.level(), p);
	}

	private static BlockPos findNearbyChest(Ctx c) {
		ServerLevel level = c.level();
		Villager v = c.v();
		BlockPos best = null;
		double bestDist = Double.MAX_VALUE;
		for (BlockPos p : c.mem().containers) {
			if (de.villagerplus.world.LoadedColumns.ready(level, p) && level.getBlockState(p).getBlock() instanceof ChestBlock && unownedChest(level, p)) {
				double d = p.distSqr(v.blockPosition());
				if (d <= 40.0 * 40.0 && d < bestDist) {
					best = p;
					bestDist = d;
				}
			}
		}
		if (best != null || c.now() < c.st().chestCheckAt) {
			return best;
		}
		c.st().chestCheckAt = c.now() + 600;
		int r = Config.CHEST_SEARCH_RADIUS;
		BlockPos center = v.blockPosition();
		for (BlockPos p : BlockPos.betweenClosed(center.offset(-r, -3, -r), center.offset(r, 4, r))) {
			if (de.villagerplus.world.LoadedColumns.ready(level, p) && level.getBlockState(p).getBlock() instanceof ChestBlock && unownedChest(level, p)) {
				double d = p.distSqr(center);
				if (d < bestDist) {
					best = p.immutable();
					bestDist = d;
				}
			}
		}
		if (best != null) {
			VillagerMemory.remember(c.mem().containers, best, Config.MEMORY_MAX_CONTAINERS);
		}
		return best;
	}

	private static boolean unownedChest(ServerLevel level, BlockPos pos) {
		return de.villagerplus.village.Lager.publicContainerAt(level, pos) != null;
	}

	/**
	 * Bringt Ueberschuss zur Dorfkiste. Gibt true zurueck, solange der Dorfbewohner damit beschaeftigt ist.
	 *
	 * @param keep soviele passende Items behaelt der Dorfbewohner selbst
	 */
	public static boolean depositSurplus(Ctx c, Predicate<ItemStack> requestedMatches, int threshold, int keep) {
		return depositSurplusOutcome(c, requestedMatches, threshold, keep).busy();
	}

	enum DepositOutcome {
		UNAVAILABLE, EN_ROUTE, DELIVERED;

		boolean busy() { return this != UNAVAILABLE; }
	}

	/** Keeps the final stand consistent with the physical one-block arrival test for held plan timber. */
	public static boolean depositWarehousePlanTimber(Ctx c, Predicate<ItemStack> matches) {
		return depositSurplusOutcome(c, matches, 0, 0, true).busy();
	}

	static DepositOutcome depositSurplusOutcome(Ctx c, Predicate<ItemStack> requestedMatches, int threshold, int keep) {
		return depositSurplusOutcome(c, requestedMatches, threshold, keep, false);
	}

	private static DepositOutcome depositSurplusOutcome(Ctx c, Predicate<ItemStack> requestedMatches, int threshold, int keep,
			boolean exactPlanTimber) {
		// Construction freight has a persisted owner/project and may only use its dedicated delivery/refund transaction.
		Predicate<ItemStack> allMatches = stack -> !BuildHaul.isMarkedCargo(stack) && requestedMatches.test(stack);
		int total = count(c.v().getInventory(), allMatches);
		if (total < threshold || total <= keep || c.now() < c.st().depositBlockedUntil) {
			return DepositOutcome.UNAVAILABLE;
		}
		Container inv = c.v().getInventory();
		int toMove = total - keep;
		Predicate<ItemStack> matches = allMatches;
		// The depot is chosen per kind of goods (granary for food, tool room for tools, village chest otherwise): a mixed
		// inventory used to take the depot of its first stack and then fail to hand the other kinds over (20 andesite stayed
		// in the pockets because the first stack was food). Every call now moves exactly one kind; the next call takes the rest.
		String depot = null;
		ItemStack sample = ItemStack.EMPTY;
		java.util.Map<net.minecraft.world.item.Item, Integer> roomByItem = new java.util.IdentityHashMap<>();
		java.util.Map<net.minecraft.world.item.Item, Integer> carriedByItem = new java.util.IdentityHashMap<>();
		if (c.village() != null) {
			java.util.Map<net.minecraft.world.item.Item, Integer> allCarried = new java.util.IdentityHashMap<>();
			for (int i = 0; i < inv.getContainerSize(); i++) {
				ItemStack stack = inv.getItem(i);
				if (stack.isEmpty() || !allMatches.test(stack)) continue;
				allCarried.merge(stack.getItem(), stack.getCount(), Integer::sum);
			}
			var allRooms = de.villagerplus.village.StockPolicy.deliveryRooms(c.level(), c.village(), allCarried.keySet());
			for (int i = 0; i < inv.getContainerSize() && sample.isEmpty(); i++) {
				ItemStack candidate = inv.getItem(i);
				if (!candidate.isEmpty() && allMatches.test(candidate) && allRooms.getOrDefault(candidate.getItem(), Integer.MAX_VALUE) > 0) {
					sample = candidate;
				}
			}
			depot = de.villagerplus.village.Specials.depotType(sample);
			String kind = depot;
			matches = stack -> allMatches.test(stack)
				&& java.util.Objects.equals(de.villagerplus.village.Specials.depotType(stack), kind);
			int kindTotal = 0;
			for (int i = 0; i < inv.getContainerSize(); i++) {
				ItemStack stack = inv.getItem(i);
				if (stack.isEmpty() || !matches.test(stack)) continue;
				carriedByItem.merge(stack.getItem(), stack.getCount(), Integer::sum);
				kindTotal += stack.getCount();
			}
			roomByItem.putAll(allRooms);
			int policyAllowed = 0;
			for (var entry : carriedByItem.entrySet()) policyAllowed += Math.min(entry.getValue(), roomByItem.getOrDefault(entry.getKey(), 0));
			toMove = Math.min(Math.min(toMove, kindTotal), policyAllowed);
		}
		if (toMove <= 0) return DepositOutcome.UNAVAILABLE;
		BlockPos chest;
		BlockPos preselectedStand = null;
		// A registered milestone depot serves its own goods even while the central material chest is unavailable.
		String depotLabel = null;
		boolean foodBridge = false;
		String destinationDepot = null;
		if (c.village() == null) {
			chest = chest(c);
		} else {
			SpecialDelivery special = depot == null ? null : specialDeliveryChest(c, depot, inv, matches, roomByItem);
			if (special != null) {
				// Real compatible depot space that cannot be approached is not a full granary:
				// keep the load rather than opening the temporary food overflow lane.
				if (special.stand() == null) return deferBlockedDeposit(c);
				chest = special.chest();
				preselectedStand = special.stand();
				destinationDepot = depot;
				depotLabel = depot.equals(de.villagerplus.build.Blueprints.GRANARY) ? "bringt Waren zum Kornspeicher" : "bringt Waren zur Werkzeugkammer";
			} else {
				chest = communalDeliveryChest(c);
				foodBridge = de.villagerplus.build.Blueprints.GRANARY.equals(depot);
				// Before a granary has room, the capped food bridge can accept crops in public material storage.
				destinationDepot = foodBridge ? de.villagerplus.build.Blueprints.GRANARY : de.villagerplus.build.Blueprints.STORAGE;
			}
		}
		if (chest == null) return DepositOutcome.UNAVAILABLE;
		// Ist die Dorfkiste voll, geht der Ueberschuss in den Lagerschuppen (falls das Dorf einen hat).
		boolean toLager = false;
		boolean mergeOnlyLager = false;
		Container home = HopperBlockEntity.getContainerAt(c.level(), chest);
		if (depotLabel == null && home != null && !hasEmptySlot(home) && c.village() != null && c.village().data().extra.lager.isPresent()) {
			BlockPos lagerChest = de.villagerplus.village.Lager.chestWithRoom(c.level(), c.village().data());
			// A no-empty-slot warehouse can still merge a compatible public material stack.
			// Keep the existing empty-slot preference and leave food/tool fallback untouched.
			if (lagerChest == null && !foodBridge && !sample.isEmpty()
					&& de.villagerplus.village.StockPolicy.category(sample.getItem())
						== de.villagerplus.village.StockPolicy.Category.MATERIAL
					&& de.villagerplus.village.StockPolicy.acceptsMaterialStoreItem(sample.getItem())) {
				lagerChest = de.villagerplus.village.Lager.chestWithRoom(c.level(), c.village().data(), sample);
				mergeOnlyLager = lagerChest != null;
			}
			if (lagerChest != null) {
				chest = lagerChest;
				toLager = true;
				destinationDepot = de.villagerplus.build.Blueprints.STORAGE;
			}
		}
		BlockPos stand = preselectedStand != null ? preselectedStand : deliveryStandSpot(c, chest);
		if (stand == null) return deferBlockedDeposit(c);
		// Keep the walk/anti-stuck state for this destination across job ticks. Clearing it
		// unconditionally here restarted the movement timer every tick, so a long route
		// could never time out or accumulate the three stuck retries.
		c.setActivity(depotLabel != null ? depotLabel : toLager ? "bringt Waren ins Lager" : "bringt Waren zur Dorfkiste");
		// A merge-only overflow stand has the same exact one-block interaction need as a specialist depot.
		boolean exactDispatchStand = mergeOnlyLager || preselectedStand != null || exactPlanTimber;
		if (!(exactDispatchStand ? approachRegisteredDepot(c, stand) : approachShared(c, stand, 1.0))) {
			// A normal route attempt remains active. Anti-stuck abort clears the target;
			// surface that as a completed attempt so routine stages do not restart it forever.
			return c.st().target == null ? DepositOutcome.UNAVAILABLE : DepositOutcome.EN_ROUTE;
		}
		Container box = preselectedStand == null ? HopperBlockEntity.getContainerAt(c.level(), chest)
			: de.villagerplus.village.Lager.publicStorageContainerAt(c.level(), chest);
		if (box == null) {
			return DepositOutcome.UNAVAILABLE;
		}
		// Stock may have changed while this worker was walking to the chest. Recount at commit time so two
		// workers cannot both consume the same remaining target allowance.
		if (c.village() != null) {
			int plannedBeforeArrival = toMove;
			roomByItem.clear();
			roomByItem.putAll(de.villagerplus.village.StockPolicy.deliveryRooms(c.level(), c.village(), carriedByItem.keySet()));
			toMove = 0;
			for (var entry : carriedByItem.entrySet()) toMove += Math.min(entry.getValue(), roomByItem.getOrDefault(entry.getKey(), 0));
			toMove = Math.min(toMove, plannedBeforeArrival);
		}
		int toMoveAtStart = toMove;
		for (int i = 0; i < inv.getContainerSize() && toMove > 0; i++) {
			ItemStack s = inv.getItem(i);
			if (s.isEmpty() || !matches.test(s)) {
				continue;
			}
			int itemRoom = c.village() == null ? Integer.MAX_VALUE : roomByItem.getOrDefault(s.getItem(), 0);
			int planned = Math.min(toMove, Math.min(s.getCount(), itemRoom));
			if (planned <= 0) continue;
			ItemStack part = s.copyWithCount(planned);
			int before = part.getCount();
			ItemStack rest = c.village() == null ? HopperBlockEntity.addItem(null, box, part, null)
				: foodBridge ? de.villagerplus.village.StockPolicy.insertFoodBridge(c.level(), c.village(), box, part)
				: de.villagerplus.village.StockPolicy.insertInto(c.level(), c.village(), destinationDepot, box, part);
			int moved = before - rest.getCount();
			s.shrink(moved);
			toMove -= moved;
			if (c.village() != null) roomByItem.computeIfPresent(s.getItem(), (item, room) -> Math.max(0, room - moved));
			// A stack the depot refuses (saplings, a full slot run) must not keep the other stacks of the load in the pockets:
			// the next stack may well fit (a refused sapling hand used to hold twenty cobblestones back for a whole delay).
		}
		if (toMoveAtStart <= 0) return DepositOutcome.UNAVAILABLE;
		if (toMove >= toMoveAtStart) {
			// Alles voll (Dorfkiste und ggf. Lager): nichts wird weggeworfen. Spaeter erneut versuchen statt alle Arbeit zu blockieren;
			// das Dorf baut bei voller Kiste vorrangig einen Lagerschuppen.
			c.st().depositBlockedUntil = c.now() + 2400;
			return DepositOutcome.UNAVAILABLE;
		}
		inv.setChanged();
		swing(c.v());
		c.st().cooldownUntil = c.now() + 100;
		c.mem().jobsDone++;
		return DepositOutcome.DELIVERED;
	}

	/** A depot's final one-block reach must not contradict vanilla's one-cell walk tolerance. */
	private static boolean approachRegisteredDepot(Ctx c, BlockPos stand) {
		if (approachShared(c, stand, 1.0)) return true;
		// Keep the long-route waypoint tolerance. Only the reserved, selected final stand is exact.
		var brain = c.v().getBrain();
		var walk = brain.getMemory(MemoryModuleType.WALK_TARGET);
		if (walk.isPresent() && stand.equals(walk.get().getTarget().currentBlockPosition())) {
			brain.setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(stand, walk.get().getSpeedModifier(), 0));
		}
		return false;
	}

	private static DepositOutcome deferBlockedDeposit(Ctx c) {
		// A missing/obstructed stand is not permission to insert remotely. Retain the load.
		c.st().depositBlockedUntil = Math.max(c.st().depositBlockedUntil, c.now() + APPROACH_RETRY_COOLDOWN);
		return DepositOutcome.UNAVAILABLE;
	}

	private record SpecialDelivery(BlockPos chest, BlockPos stand) { }
	private static final SpecialDelivery BLOCKED_SPECIAL_DELIVERY = new SpecialDelivery(null, null);

	private static BlockPos existingDeliveryTarget(Ctx c) {
		synchronized (SHARED_STAND_RESERVATIONS) {
			var reservations = SHARED_STAND_RESERVATIONS.get(c.level());
			var own = reservations == null ? null : reservations.get(c.v().getUUID());
			return own != null && own.expiresAt() > c.now() && own.stand().equals(c.st().target)
				? own.target() : null;
		}
	}

	/** Try every compatible carried stack, but probe each physical depot stand at most once and cap probes. */
	private static SpecialDelivery specialDeliveryChest(Ctx c, String depot, Container inventory, Predicate<ItemStack> matches,
			Map<net.minecraft.world.item.Item, Integer> roomByItem) {
		BlockPos origin = de.villagerplus.village.Specials.get(c.village(), depot);
		if (origin == null) return null;
		var depots = de.villagerplus.village.Specials.locatedContainers(c.level(), c.village(), depot);
		if (depots.size() > 1) {
			var ordered = new java.util.ArrayList<>(depots);
			BlockPos preferred = existingDeliveryTarget(c);
			// Stay on a still-reserved route instead of repeatedly releasing the same stand to
			// try a closer blocked depot. Without a route, preserve nearest-first and old tie order.
			ordered.sort(java.util.Comparator
				.<de.villagerplus.village.Specials.LocatedContainer>comparingInt(d -> d.pos().equals(preferred) ? 0 : 1)
				.thenComparingDouble(d -> origin.distSqr(d.pos())));
			depots = ordered;
		}
		Set<BlockPos> tried = new HashSet<>();
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			ItemStack carried = inventory.getItem(i);
			if (carried.isEmpty() || !matches.test(carried) || roomByItem.getOrDefault(carried.getItem(), 0) <= 0) continue;
			for (var candidate : depots) {
				if (tried.contains(candidate.pos())) continue;
				Container box = candidate.container();
				for (int slot = 0; slot < box.getContainerSize(); slot++) {
					ItemStack stored = box.getItem(slot);
					if (stored.isEmpty() || (ItemStack.isSameItemSameComponents(stored, carried)
							&& stored.getCount() < stored.getMaxStackSize())) {
						tried.add(candidate.pos());
						BlockPos stand = deliveryStandSpot(c, candidate.pos());
						if (stand != null) return new SpecialDelivery(candidate.pos(), stand);
						if (tried.size() >= MAX_SPECIAL_DELIVERY_STAND_PROBES) return BLOCKED_SPECIAL_DELIVERY;
						break;
					}
				}
			}
		}
		return tried.isEmpty() ? null : BLOCKED_SPECIAL_DELIVERY;
	}

	/** Resolves only village-owned storage; a nearby private house chest is never a communal delivery destination. */
	public static BlockPos communalDeliveryChest(Ctx c) {
		if (c.village() == null) return null;
		BlockPos home = c.village().chestPos(c.level());
		if (home != null) return home;
		return de.villagerplus.village.Lager.chestWithRoom(c.level(), c.village().data());
	}

	/** Legt einen Stapel in die Kiste (erst auf gleiche Stapel, dann in freie Plaetze); Rest geht verloren (nur fuer Rueckbau-Material). */
	public static void depositTo(Container box, ItemStack stack) {
		for (int i = 0; i < box.getContainerSize() && !stack.isEmpty(); i++) {
			ItemStack cur = box.getItem(i);
			if (!cur.isEmpty() && ItemStack.isSameItemSameComponents(cur, stack) && cur.getCount() < cur.getMaxStackSize()) {
				int move = Math.min(stack.getCount(), cur.getMaxStackSize() - cur.getCount());
				cur.grow(move);
				stack.shrink(move);
				box.setChanged();
			}
		}
		for (int i = 0; i < box.getContainerSize() && !stack.isEmpty(); i++) {
			if (box.getItem(i).isEmpty()) {
				box.setItem(i, stack.copy());
				stack.setCount(0);
			}
		}
	}

	public static boolean hasEmptySlot(Container box) {
		for (int i = 0; i < box.getContainerSize(); i++) {
			if (box.getItem(i).isEmpty()) {
				return true;
			}
		}
		return false;
	}

	public static void tellNearbyPlayers(ServerLevel level, Entity at, double radius, Component msg) {
		for (ServerPlayer p : level.players()) {
			if (p.distanceToSqr(at) <= radius * radius) {
				VillageMessages.overlay(p, msg);
			}
		}
	}
}
