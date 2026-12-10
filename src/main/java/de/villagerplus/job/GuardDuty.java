package de.villagerplus.job;

import de.villagerplus.VillagerPlus;
import de.villagerplus.build.Blueprints;
import de.villagerplus.village.Market;
import de.villagerplus.village.Network;
import de.villagerplus.village.Roads;
import de.villagerplus.village.Specials;
import de.villagerplus.village.TradeNetwork;
import de.villagerplus.village.VillageRef;
import de.villagerplus.world.LoadedColumns;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.levelgen.Heightmap;

/** Wache, Ausguck und Abenteurer: Türme, Straßen, Bahn, Kampf und Raid-Alarm. */
public final class GuardDuty {
	private static final long POST_REFRESH_TICKS = 200L;
	private static final int MAX_ROAD_POSTS = 24;
	private static final int MAX_RAIL_POSTS = 12;
	private static final int MAX_RAIL_SCAN_RADIUS = 24;
	private static final int MAX_ROAD_PATROL_DISTANCE = 32;
	private static final int MAX_VISIBLE_THREAT_CHECKS = 12;
	/** A guard who reaches a watchtower stays up there this long before the patrol goes on. */
	public static final long TOWER_WATCH_TICKS = 600L;
	private static final long POST_PAUSE_TICKS = 40L;
	private GuardDuty() { }

	public static boolean work(Ctx c) {
		if (c.village() == null) return false;
		if (alarm(c)) return true;
		if (fight(c)) return true;
		if (c.st().guardPatrolPostsCheckAt <= c.now()) {
			c.st().guardPatrolPosts = posts(c.level(), c.village());
			c.st().guardPatrolPostsCheckAt = c.now() + POST_REFRESH_TICKS;
			c.st().guardDeferredTower = null;
		}
		List<BlockPos> points = c.st().guardPatrolPosts;
		if (points.isEmpty()) return false;
		int index = Math.floorMod(c.st().patrolIndex, points.size());
		if (points.get(index).equals(c.st().guardDeferredTower)) {
			if (points.size() == 1) return false;
			index = (index + 1) % points.size();
			c.st().patrolIndex = index;
		}
		BlockPos target = points.get(index);
		c.st().target = target;
		boolean tower = isTowerPost(c.level(), target);
		c.setActivity(tower ? "hält Ausschau auf dem Turm" : "patrouilliert Straßen und Bahn");
		Anim.hold(c, Items.IRON_SWORD);
		if (tower) {
			// A nearby roof edge or a position below the platform is not a watchtower arrival.
			if (!target.equals(c.v().blockPosition()) || !c.v().onGround()) {
				long primaryIdle = c.st().idleUntil[0], secondaryIdle = c.st().idleUntil[1];
				JobUtil.approach(c, target, 0.4);
				if (!target.equals(c.st().target)) {
					// The ordinary approach timed out. Resume the next real post without counting any watch here.
					c.st().idleUntil[0] = primaryIdle;
					c.st().idleUntil[1] = secondaryIdle;
					c.st().guardDeferredTower = target;
					c.st().patrolIndex = (index + 1) % points.size();
					c.st().guardPatrolPostsCheckAt = c.now() + POST_REFRESH_TICKS;
					c.setActivity("setzt die Patrouille fort");
					return true;
				}
				var brain = c.v().getBrain();
				var walk = brain.getMemory(MemoryModuleType.WALK_TARGET);
				if (walk.isPresent() && target.equals(walk.get().getTarget().currentBlockPosition())) {
					brain.setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(target, walk.get().getSpeedModifier(), 0));
				}
				return true;
			}
		} else if (!JobUtil.approach(c, target, 2.5)) return true;
		c.st().patrolIndex = (index + 1) % points.size();
		c.st().clearTarget();
		c.st().cooldownUntil = c.now() + postPauseTicks(tower);
		c.st().guardWatchUntil = tower ? c.st().cooldownUntil : 0L;
		c.mem().jobsDone++;
		return true;
	}

	/** A watch post is safe standing space beside a lantern-capped fence, not atop the lantern. */
	public static boolean isTowerPost(ServerLevel level, BlockPos post) {
		if (!towerStandingSpace(level, post)) return false;
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			if (towerMarker(level, post.relative(direction))) return true;
		}
		return false;
	}

	private static boolean towerMarker(ServerLevel level, BlockPos fence) {
		var base = LoadedColumns.state(level, fence);
		var lamp = LoadedColumns.state(level, fence.above());
		return base != null && lamp != null && (base.is(Blocks.OAK_FENCE) || base.is(Blocks.SPRUCE_FENCE))
			&& lamp.is(Blocks.LANTERN) && base.getFluidState().isEmpty() && lamp.getFluidState().isEmpty();
	}

	private static boolean towerStandingSpace(ServerLevel level, BlockPos feet) {
		BlockPos floor = feet.below(), head = feet.above();
		var support = LoadedColumns.state(level, floor);
		var body = LoadedColumns.state(level, feet);
		var upper = LoadedColumns.state(level, head);
		return support != null && body != null && upper != null && support.isFaceSturdy(level, floor, Direction.UP)
			&& support.getFluidState().isEmpty() && body.getFluidState().isEmpty() && upper.getFluidState().isEmpty()
			&& !support.is(Blocks.MAGMA_BLOCK) && !support.is(Blocks.CAMPFIRE) && !support.is(Blocks.SOUL_CAMPFIRE)
			&& !body.is(BlockTags.FIRE) && !body.is(Blocks.SWEET_BERRY_BUSH)
			&& body.getCollisionShape(level, feet).isEmpty() && upper.getCollisionShape(level, head).isEmpty();
	}

	public static long postPauseTicks(boolean tower) {
		return tower ? TOWER_WATCH_TICKS : POST_PAUSE_TICKS;
	}

	public static boolean raidNearby(ServerLevel level, BlockPos bell) {
		var raids = level.getRaids();
		var raid = raids == null ? null : raids.getNearbyRaid(bell, 96 * 96);
		return raid != null && raid.isStarted() && raid.isActive() && !raid.isStopped();
	}

	/** The village's recorded paid lookout, and only while its actual marker and footing still exist. */
	public static BlockPos registeredWatchPost(ServerLevel level, VillageRef ref) {
		BlockPos post = Specials.get(ref, Blueprints.WATCH_DECK);
		return post != null && isTowerPost(level, post) ? post : null;
	}

	public static List<BlockPos> posts(ServerLevel level, VillageRef ref) {
		List<BlockPos> points = new ArrayList<>();
		BlockPos center = Market.of(ref).plaza().orElse(ref.bell());
		points.add(walk(level, center));
		points.add(walk(level, ref.bell()));
		BlockPos lookout = registeredWatchPost(level, ref);
		if (lookout != null) points.add(lookout);
		points.addAll(towers(level, ref.bell()));
		BlockPos station = Specials.get(ref, Blueprints.STATION);
		if (station != null && de.villagerplus.world.LoadedColumns.ready(level, station)) points.add(walk(level, station));
		addLocalRoadPosts(level, center, points);
		addLinkedRoadPosts(level, ref, points);
		if (station != null) addRailPosts(level, station, points);
		return points.stream().filter(point -> de.villagerplus.world.LoadedColumns.ready(level, point)).distinct().toList();
	}

	/** A real raid can end a tower watch, but cannot override an unrelated job or rest cooldown. */
	public static boolean interruptWatchForRaid(Ctx c) {
		var st = c.st();
		if (!watching(c) || c.village() == null || st.guardRaidAlarmAt > c.now()
			|| !raidNearby(c.level(), c.village().bell()) || !ringBell(c)) return false;
		st.guardWatchUntil = 0L;
		st.cooldownUntil = c.now();
		st.guardRaidAlarmAt = c.now() + POST_REFRESH_TICKS;
		c.setActivity("läutet Raid-Alarm");
		return true;
	}

	static boolean watching(Ctx c) {
		return c.st().guardWatchUntil > c.now() && c.st().cooldownUntil == c.st().guardWatchUntil;
	}

	private static boolean alarm(Ctx c) {
		boolean raid = raidNearby(c.level(), c.village().bell());
		if (raid) {
			if (c.now() < c.st().guardRaidAlarmAt) return false;
			ringBell(c);
			c.st().guardRaidAlarmAt = c.now() + POST_REFRESH_TICKS;
			c.setActivity("läutet Raid-Alarm");
			return true;
		}
		boolean hostile = !c.level().getEntitiesOfClass(Monster.class, c.v().getBoundingBox().inflate(24), Monster::isAlive).isEmpty();
		if (!hostile || c.now() < c.st().lightAt) return false;
		ringBell(c);
		c.st().lightAt = c.now() + POST_REFRESH_TICKS;
		c.setActivity("schlägt bei Gefahr Alarm");
		return true;
	}

	private static boolean ringBell(Ctx c) {
		var bellPos = c.village().bell();
		var state = LoadedColumns.state(c.level(), bellPos);
		return state != null && state.getBlock() instanceof BellBlock bell
			&& bell.attemptToRing(c.v(), c.level(), bellPos, null);
	}

	private static boolean fight(Ctx c) {
		var guard = c.v();
		var bounds = guard.getBoundingBox().inflate(16);
		Monster hostile = c.st().targetEntity instanceof Monster monster
			&& bounds.intersects(monster.getBoundingBox()) && visibleThreat(c, monster) ? monster : null;
		if (hostile == null) {
			clearCombatTarget(c);
			hostile = c.level().getEntitiesOfClass(Monster.class, bounds, Monster::isAlive).stream()
				.sorted(Comparator.comparingDouble(monster -> monster.distanceToSqr(guard)))
				.limit(MAX_VISIBLE_THREAT_CHECKS).filter(monster -> visibleThreat(c, monster)).findFirst().orElse(null);
			if (hostile == null) return false;
			c.st().clearTarget();
			c.st().targetEntity = hostile;
		}
		c.setActivity("bekämpft ein Monster");
		Anim.hold(c, Items.IRON_SWORD);
		if (!JobUtil.approach(c, hostile.position(), 2.4)) return c.st().targetEntity == hostile;
		if (!visibleThreat(c, hostile)) {
			clearCombatTarget(c);
			return false;
		}
		hostile.hurtServer(c.level(), c.level().damageSources().mobAttack(guard), 6.0F);
		JobUtil.swing(guard);
		c.mem().jobsDone++;
		if (!hostile.isAlive()) clearCombatTarget(c);
		c.st().cooldownUntil = c.now() + 20;
		return true;
	}

	private static boolean visibleThreat(Ctx c, Monster hostile) {
		if (!hostile.isAlive() || hostile.level() != c.level()) return false;
		BlockPos from = c.v().blockPosition(), to = hostile.blockPosition();
		// Vanilla's eye-to-eye collider ray can read blocks; gate every column it can cross first.
		for (int x = Math.min(from.getX(), to.getX()) >> 4; x <= Math.max(from.getX(), to.getX()) >> 4; x++) {
			for (int z = Math.min(from.getZ(), to.getZ()) >> 4; z <= Math.max(from.getZ(), to.getZ()) >> 4; z++) {
				if (!LoadedColumns.readyChunk(c.level(), x, z)) return false;
			}
		}
		return c.v().hasLineOfSight(hostile);
	}

	private static void clearCombatTarget(Ctx c) {
		if (!(c.st().targetEntity instanceof Monster)) return;
		c.st().clearTarget();
		c.v().getNavigation().stop();
		c.v().getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
	}

	private static List<BlockPos> towers(ServerLevel level, BlockPos bell) {
		List<BlockPos> markers = new ArrayList<>();
		BlockPos low = bell.offset(-24, 3, -24), high = bell.offset(24, 16, 24);
		int minY = Math.max(level.getMinY(), low.getY()), maxY = Math.min(level.getMaxY(), high.getY());
		if (minY > maxY) return List.of();
		for (int cx = low.getX() >> 4; cx <= high.getX() >> 4; cx++) {
			for (int cz = low.getZ() >> 4; cz <= high.getZ() >> 4; cz++) {
				var chunk = level.getChunkSource().getChunkNow(cx, cz);
				if (chunk == null) continue;
				int x0 = Math.max(low.getX(), cx << 4), x1 = Math.min(high.getX(), (cx << 4) + 15);
				int z0 = Math.max(low.getZ(), cz << 4), z1 = Math.min(high.getZ(), (cz << 4) + 15);
				for (int section = chunk.getSectionIndex(minY); section <= chunk.getSectionIndex(maxY); section++) {
					var layer = chunk.getSection(section);
					if (!layer.maybeHas(state -> state.is(Blocks.LANTERN))) continue;
					int sectionY = chunk.getSectionYFromSectionIndex(section) << 4;
					for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) {
						for (int y = Math.max(minY, sectionY); y <= Math.min(maxY, sectionY + 15); y++) {
							if (!layer.getBlockState(x & 15, y & 15, z & 15).is(Blocks.LANTERN)) continue;
							BlockPos fence = new BlockPos(x, y - 1, z);
							if (towerMarker(level, fence)) markers.add(fence);
						}
					}
				}
			}
		}
		markers.sort(Comparator.<BlockPos>comparingInt(p -> p.getZ()).thenComparingInt(p -> p.getY()).thenComparingInt(p -> p.getX()));
		List<BlockPos> posts = new ArrayList<>();
		for (BlockPos marker : markers) {
			for (Direction direction : Direction.Plane.HORIZONTAL) {
				BlockPos feet = marker.relative(direction);
				if (towerStandingSpace(level, feet)) { posts.add(feet); break; }
			}
		}
		return posts;
	}

	private static void addLocalRoadPosts(ServerLevel level, BlockPos center, List<BlockPos> points) {
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			for (int distance = 4; distance <= 24; distance += 4) {
				BlockPos post = pavedWalkPosition(level, center.relative(direction, distance));
				if (post != null) points.add(post);
			}
		}
	}

	private static void addLinkedRoadPosts(ServerLevel level, VillageRef ref, List<BlockPos> points) {
		String dimension = Network.dim(level);
		Map<String, Long> roads = ref.bellEntity().getAttachedOrElse(VillagerPlus.ROADS, Map.of());
		List<TradeNetwork.Link> links = Network.of(ref.bellEntity()).links().stream()
			.filter(link -> (link.route() || link.relation() >= Roads.TRADE_PARTNER) && link.dimension().equals(dimension))
			.sorted(Comparator.comparingLong((TradeNetwork.Link link) -> link.bell().asLong())).toList();
		int added = 0;
		for (TradeNetwork.Link link : links) {
			if (added >= MAX_ROAD_POSTS) break;
			String key = link.dimension() + link.bell().asLong();
			long storedCount = roads.getOrDefault(key + ":routeCount", 0L);
			int length = storedCount > 1L ? (int) Math.min(688L, storedCount - 1L)
				: Math.abs(link.bell().getX() - ref.bell().getX()) + Math.abs(link.bell().getZ() - ref.bell().getZ());
			if (length < 4) continue;
			for (int cursor = 8; cursor < Math.min(length, MAX_ROAD_PATROL_DISTANCE) && added < MAX_ROAD_POSTS; cursor += 8) {
				BlockPos lane = Roads.laneCell(roads, key, ref.bell(), link.bell(), cursor, 0);
				BlockPos post = pavedWalkPosition(level, lane);
				if (post != null) {
					points.add(post);
					added++;
				}
			}
		}
	}

	private static void addRailPosts(ServerLevel level, BlockPos station, List<BlockPos> points) {
		if (!de.villagerplus.world.LoadedColumns.ready(level, station)) return;
		List<BlockPos> rails = new ArrayList<>();
		for (int x = station.getX() - MAX_RAIL_SCAN_RADIUS; x <= station.getX() + MAX_RAIL_SCAN_RADIUS; x++) {
			for (int z = station.getZ() - MAX_RAIL_SCAN_RADIUS; z <= station.getZ() + MAX_RAIL_SCAN_RADIUS; z++) {
				for (int y = station.getY() - 4; y <= station.getY() + 4; y++) {
					BlockPos rail = new BlockPos(x, y, z);
					if (de.villagerplus.world.LoadedColumns.ready(level, rail) && level.getBlockState(rail).is(BlockTags.RAILS)) rails.add(rail);
				}
			}
		}
		rails.sort(Comparator.comparingDouble((BlockPos rail) -> rail.distSqr(station)).thenComparingLong(BlockPos::asLong));
		int stride = Math.max(1, (rails.size() + MAX_RAIL_POSTS - 1) / MAX_RAIL_POSTS);
		int added = 0;
		for (int i = 0; i < rails.size() && added < MAX_RAIL_POSTS; i += stride) {
			BlockPos post = besideRail(level, rails.get(i));
			if (post != null) {
				points.add(post);
				added++;
			}
		}
	}

	private static BlockPos besideRail(ServerLevel level, BlockPos rail) {
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			BlockPos beside = rail.relative(direction);
			if (!de.villagerplus.world.LoadedColumns.ready(level, beside)) continue;
			BlockPos feet = de.villagerplus.world.LoadedColumns.heightmapPos(level, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, beside);
			if (Math.abs(feet.getY() - rail.getY()) > 2 || !level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
				|| !level.getBlockState(feet).getFluidState().isEmpty()
				|| !level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty()
				|| !level.getBlockState(feet.above()).getFluidState().isEmpty()
				|| !level.getBlockState(feet.below()).isFaceSturdy(level, feet.below(), Direction.UP)) continue;
			return feet.immutable();
		}
		return null;
	}

	private static BlockPos pavedWalkPosition(ServerLevel level, BlockPos route) {
		if (!de.villagerplus.world.LoadedColumns.ready(level, route)) return null;
		int x = route.getX(), z = route.getZ();
		BlockPos ground = new BlockPos(x, de.villagerplus.world.LoadedColumns.heightOrMinY(level, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1, z);
		var surface = level.getBlockState(ground);
		boolean nativePath = surface.is(Blocks.DIRT_PATH);
		if (!nativePath && !surface.is(Blocks.GRAVEL) && !surface.is(Blocks.COBBLESTONE)
			&& !surface.is(Blocks.SANDSTONE) && !surface.is(Blocks.SMOOTH_SANDSTONE)
			&& !surface.is(Blocks.SPRUCE_PLANKS)) return null;
		BlockPos feet = ground.above();
		// Native village streets are real patrol surfaces, but a floating or wet path is not a stand.
		if (nativePath) {
			BlockPos support = ground.below();
			var under = level.getBlockState(support);
			if (!under.isFaceSturdy(level, support, Direction.UP) || !under.getFluidState().isEmpty()
				|| !surface.getFluidState().isEmpty() || !level.getBlockState(feet.above()).getFluidState().isEmpty()) return null;
		}
		if (!level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
			|| !level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty()
			|| !level.getBlockState(feet).getFluidState().isEmpty()) return null;
		return feet.immutable();
	}

	private static BlockPos walk(ServerLevel level, BlockPos pos) {
		if (!de.villagerplus.world.LoadedColumns.ready(level, pos)) return pos;
		return de.villagerplus.world.LoadedColumns.heightmapPos(level, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, pos);
	}
}
