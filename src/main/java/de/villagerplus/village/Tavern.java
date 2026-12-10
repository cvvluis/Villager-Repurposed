package de.villagerplus.village;

import de.villagerplus.VillagerPlus;
import de.villagerplus.build.Blueprints;
import de.villagerplus.build.Builder;
import de.villagerplus.world.LoadedColumns;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.WeakHashMap;
import de.villagerplus.job.Ctx;
import de.villagerplus.job.JobUtil;
import de.villagerplus.job.Meals;
import de.villagerplus.mixin.SinglePoolElementTemplateAccessor;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.Container;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;

/** Optional evening stop at a generated Village Taverns structure. */
public final class Tavern {
	private static final String MOD_ID = "village_taverns";
	private static final Identifier TAVERN_BARREL = Identifier.fromNamespaceAndPath(MOD_ID, "barrel");
	private static final Set<Identifier> TAVERN_TEMPLATES = Set.of(
		Identifier.fromNamespaceAndPath(MOD_ID, "village/plains/tavern"),
		Identifier.fromNamespaceAndPath(MOD_ID, "village/desert/tavern"),
		Identifier.fromNamespaceAndPath(MOD_ID, "village/savanna/tavern"),
		Identifier.fromNamespaceAndPath(MOD_ID, "village/snowy/tavern"),
		Identifier.fromNamespaceAndPath(MOD_ID, "village/taiga/tavern"));
	// Exact CTOV templates shipped by its optional Village Taverns integration.
	// Missing templates and CTOV's ordinary village buildings are not tavern identities.
	private static final Set<String> CTOV_TAVERN_PATHS = java.util.stream.Stream.of(
		"beach", "christmas", "desert", "desert_oasis", "jungle", "jungle_tree", "mesa", "mesa_fortified",
		"mountain", "mountain_alpine", "mushroom", "plains", "plains_fortified", "savanna", "savanna_na",
		"snowy_igloo", "swamp", "swamp_fortified", "taiga", "taiga_fortified")
		.map(theme -> "village/" + theme + "/jobsite/tavern")
		.collect(java.util.stream.Collectors.toUnmodifiableSet());
	private record StartKey(Identifier id, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) { }
	private record CacheKey(Identifier dimension, BlockPos bell) { }
	private record Site(BlockPos marker, BoundingBox bounds, Identifier template) { }
	private record Found(List<Site> sites, long checkedAt) { }
	private record Journey(CacheKey village, TavernSpot spot, long startedAt, long seenAt) { }
	private record Payment(Container source, int slot, net.minecraft.world.item.ItemStack before) { }
	static record TavernSpot(BlockPos marker, BlockPos stand, BoundingBox bounds, Identifier template) {
		TavernSpot(BlockPos marker, BlockPos stand, BoundingBox bounds) { this(marker, stand, bounds, null); }
	}
	private static final Map<CacheKey, Found> CACHE = new HashMap<>();
	private static final Map<Villager, Journey> JOURNEYS = new WeakHashMap<>();
	private static final long RESCAN_TICKS = 1200;
	private static final long EMPTY_RESCAN_TICKS = 100;
	private static final long JOURNEY_TICKS = 1200;
	private static final int MAX_SEATS = 32;
	private static final double MAX_MARKER_DISTANCE_SQ = 96 * 96;
	private static final String NO_TAVERN_ROUTE = "tavern-interior-route";

	private Tavern() { }

	/** true means the villager is travelling, being served, or waiting for its service cooldown. */
	public static boolean visit(Ctx c) {
		VillageRef ref = c.village();
		// Leave first-meal initialization to the normal household routine; hungry() initializes an unset clock.
		if (ref == null || c.mem().lastMeal == 0 || !Meals.hungry(c) || !canAfford(c) || !hasPantryFood(c.level(), ref)) {
			JOURNEYS.remove(c.v());
			return false;
		}
		TavernSpot tavern = routeToInterior(c);
		if (tavern == null) return false;

		c.setActivity("geht zur Taverne");
		long primary = c.st().idleUntil[0], secondary = c.st().idleUntil[1];
		if (!approachInterior(c, tavern)) {
			if (!JobUtil.failedLongRoute(c.v(), tavern.stand(), c.now())
					&& !(c.st().walkStart == 0L && c.st().cooldownUntil > c.now())) return true;
			// Failure falls back to the evening routine, without penalizing the resident's daytime job.
			JOURNEYS.remove(c.v());
			c.st().idleUntil[0] = primary;
			c.st().idleUntil[1] = secondary;
			c.st().rememberNoWork(NO_TAVERN_ROUTE, routeFingerprint(c), c.now());
			return false;
		}
		JOURNEYS.remove(c.v());

		c.setActivity("isst in der Taverne");
		List<Container> pantry = Specials.containers(c.level(), ref, Blueprints.GRANARY);
		for (Container box : pantry) {
			if (serve(c, box)) {
				c.mem().jobsDone++;
				c.st().cooldownUntil = c.now() + 200;
				return true;
			}
		}
		return false;
	}

	/** Keep the normal navigation watchdog but do not finish the walk one cell outside the seat. */
	static boolean approachInterior(Ctx c, TavernSpot tavern) {
		if (arrivedInside(c.level(), tavern, c.v())) return true;
		if (c.v().blockPosition().distSqr(tavern.stand()) > 8 * 8) {
			JobUtil.approachShared(c, tavern.stand(), 0.4);
		} else {
			JobUtil.approach(c, tavern.stand(), 0.4);
		}
		var brain = c.v().getBrain();
		var walk = brain.getMemory(MemoryModuleType.WALK_TARGET);
		if (walk.isPresent() && tavern.stand().equals(walk.get().getTarget().currentBlockPosition())) {
			brain.setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(tavern.stand(), walk.get().getSpeedModifier(), 0));
		}
		return false;
	}

	/** Residents may spend emeralds from their own remembered home chest as well as their carried inventory. */
	static boolean canAfford(Ctx c) {
		for (Container wallet : Market.wallet(c.level(), c.v())) {
			if (JobUtil.count(wallet, stack -> stack.is(Items.EMERALD)) > 0) return true;
		}
		return false;
	}

	/** Charges once for a real prepared meal; failed service refunds the resident's emerald to its original slot. */
	static boolean serve(Ctx c, Container pantry) {
		Payment payment = takeMealPayment(c);
		if (payment == null) return false;
		if (!Meals.eatFrom(c, pantry, stack -> Meals.isPreparedFood(c.level(), stack))) {
			payment.source().setItem(payment.slot(), payment.before().copy());
			payment.source().setChanged();
			return false;
		}
		long revenue = c.village().bellEntity().getAttachedOrElse(VillagerPlus.TAVERN_REVENUE, 0L);
		if (revenue < Long.MAX_VALUE) c.village().bellEntity().setAttached(VillagerPlus.TAVERN_REVENUE, revenue + 1L);
		c.village().dirty();
		return true;
	}

	private static Payment takeMealPayment(Ctx c) {
		for (Container wallet : Market.wallet(c.level(), c.v())) {
			for (int slot = 0; slot < wallet.getContainerSize(); slot++) {
				var stack = wallet.getItem(slot);
				if (!stack.is(Items.EMERALD)) continue;
				net.minecraft.world.item.ItemStack before = stack.copy();
				if (wallet.removeItem(slot, 1).isEmpty()) continue;
				wallet.setChanged();
				return new Payment(wallet, slot, before);
			}
		}
		return null;
	}

	private static boolean hasPantryFood(net.minecraft.server.level.ServerLevel level, VillageRef ref) {
		for (Container box : Specials.containers(level, ref, Blueprints.GRANARY)) {
			if (JobUtil.count(box, stack -> Meals.isPreparedFood(level, stack)) > 0) return true;
		}
		return false;
	}

	/** One multi-goal search for a new resident journey, never one search per possible seat or per tick. */
	static TavernSpot routeToInterior(Ctx c) {
		if (c.village() == null) return null;
		CacheKey key = new CacheKey(c.level().dimension().identifier(), c.village().bell());
		Journey journey = JOURNEYS.get(c.v());
		if (journey != null && journey.village().equals(key) && c.now() >= journey.seenAt() && c.now() - journey.seenAt() <= 100) {
			TavernSpot spot = journey.spot();
			if (c.now() - journey.startedAt() >= JOURNEY_TICKS || !markerStillPresent(c.level(), spot.marker())
					|| !safeSeat(c.level(), spot.bounds(), spot.template(), spot.stand())
					|| JobUtil.failedLongRoute(c.v(), spot.stand(), c.now())) {
				JOURNEYS.remove(c.v());
				c.st().rememberNoWork(NO_TAVERN_ROUTE, routeFingerprint(c), c.now());
				return null;
			}
			JOURNEYS.put(c.v(), new Journey(key, spot, journey.startedAt(), c.now()));
			return spot;
		}
		JOURNEYS.remove(c.v());
		int fingerprint = routeFingerprint(c);
		if (c.st().knownNoWork(NO_TAVERN_ROUTE, fingerprint, c.now())) return null;
		Map<BlockPos, Site> candidates = new LinkedHashMap<>();
		var sites = findSites(c.level(), c.village(), c.now()).stream()
			.filter(site -> site.marker().distSqr(c.v().blockPosition()) <= MAX_MARKER_DISTANCE_SQ)
			.sorted(Comparator.comparingDouble(site -> site.marker().distSqr(c.v().blockPosition()))).limit(4).toList();
		for (Site site : sites) {
			Set<BlockPos> seats = seats(c.level(), site);
			if (seats.contains(c.v().blockPosition())) {
				return rememberJourney(c, key, site, c.v().blockPosition());
			}
			int budget = MAX_SEATS / sites.size();
			seats.stream().limit(budget).forEach(seat -> candidates.putIfAbsent(seat, site));
		}
		if (!candidates.isEmpty()) {
			BlockPos reference = sites.getFirst().marker();
			var path = Builder.workPathToStands(c, reference, candidates.keySet());
			if (path != null && path.canReach() && candidates.containsKey(path.getTarget()) && path.getEndNode() != null
					&& path.getTarget().equals(path.getEndNode().asBlockPos())) {
				boolean loaded = true;
				for (int i = 0; i < path.getNodeCount(); i++) {
					if (!LoadedColumns.ready(c.level(), path.getNodePos(i))) { loaded = false; break; }
				}
				if (loaded) {
					BlockPos stand = path.getTarget();
					JobUtil.cacheReachableRoute(c, stand, path);
					return rememberJourney(c, key, candidates.get(stand), stand);
				}
			}
		}
		c.st().rememberNoWork(NO_TAVERN_ROUTE, fingerprint, c.now());
		return null;
	}

	private static TavernSpot rememberJourney(Ctx c, CacheKey key, Site site, BlockPos stand) {
		var spot = new TavernSpot(site.marker(), stand, site.bounds(), site.template());
		JOURNEYS.put(c.v(), new Journey(key, spot, c.now(), c.now()));
		return spot;
	}

	private static int routeFingerprint(Ctx c) {
		BlockPos feet = c.v().blockPosition();
		return java.util.Objects.hash(c.level().dimension(), c.village().bell(), feet.getX() >> 2, feet.getY() >> 2, feet.getZ() >> 2);
	}

	/** Short-range inspection for the structure fixture, not the resident travel path. */
	static TavernSpot find(net.minecraft.server.level.ServerLevel level, VillageRef ref, Villager villager, long now) {
		TavernSpot found = null;
		for (Site site : findSites(level, ref, now)) {
			if (site.marker().distSqr(villager.blockPosition()) > MAX_MARKER_DISTANCE_SQ) continue;
			if (found == null) found = new TavernSpot(site.marker(), null, site.bounds(), site.template());
			for (BlockPos stand : seats(level, site)) {
				if (reachableFloor(level, villager, stand)) return new TavernSpot(site.marker(), stand, site.bounds(), site.template());
			}
		}
		return found;
	}

	private static List<Site> findSites(net.minecraft.server.level.ServerLevel level, VillageRef ref, long now) {
		if (ref == null || !isVillageTavernsLoaded()) return List.of();
		CacheKey key = new CacheKey(level.dimension().identifier(), ref.bell());
		Found cached = CACHE.get(key);
		if (cached != null && now >= cached.checkedAt()
				&& now - cached.checkedAt() < (cached.sites().isEmpty() ? EMPTY_RESCAN_TICKS : RESCAN_TICKS)
				&& cached.sites().stream().allMatch(site -> markerStillPresent(level, site.marker()))) return cached.sites();

		BlockPos center = Market.of(ref).plaza().orElse(ref.bell());
		int minChunkX = (center.getX() - 64) >> 4, maxChunkX = (center.getX() + 64) >> 4;
		int minChunkZ = (center.getZ() - 64) >> 4, maxChunkZ = (center.getZ() + 64) >> 4;
		var structures = level.registryAccess().lookupOrThrow(Registries.STRUCTURE);
		Block markerBlock = BuiltInRegistries.BLOCK.getOptional(TAVERN_BARREL).orElse(null);
		Set<StartKey> visited = new HashSet<>();
		List<Site> found = new ArrayList<>();
		for (int cx = minChunkX; cx <= maxChunkX; cx++) for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
			var chunk = level.getChunkSource().getChunkNow(cx, cz);
			if (chunk == null) continue;
			for (var entry : chunk.getAllStarts().entrySet()) {
				StructureStart start = entry.getValue();
				Identifier id = structures.getKey(entry.getKey());
				if (!start.isValid() || id == null || !isVillageStructure(id)) continue;
				BoundingBox bounds = start.getBoundingBox();
				StartKey signature = new StartKey(id, bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ());
				if (!visited.add(signature) || !Development.ownsVillageStart(bounds, ref.bell())) continue;
				for (StructurePiece piece : start.getPieces()) {
					if (!(piece instanceof PoolElementStructurePiece pool)) continue;
					Identifier template = tavernTemplate(pool.getElement());
					if (template == null) continue;
					BoundingBox tavern = piece.getBoundingBox();
					BlockPos marker = markerInLoadedPart(level, tavern, center, markerBlock);
					if (marker != null) found.add(new Site(marker, tavern, template));
				}
			}
		}
		var snapshot = List.copyOf(found);
		if (CACHE.size() >= 256 && !CACHE.containsKey(key)) CACHE.clear();
		CACHE.put(key, new Found(snapshot, now));
		return snapshot;
	}

	static boolean isTavernPoolElement(StructurePoolElement element) { return tavernTemplate(element) != null; }

	private static Identifier tavernTemplate(StructurePoolElement element) {
		if (!(element instanceof SinglePoolElement) && FabricLoader.getInstance().isModLoaded("lithostitched")) {
			element = LithostitchedTavern.unwrapLimited(element);
		}
		if (!(element instanceof SinglePoolElement single)) return null;
		Identifier id = ((SinglePoolElementTemplateAccessor) (Object) single).villagerplus$getTemplate().left().orElse(null);
		return id != null && isVillageTavernTemplate(id) ? id : null;
	}

	/** Village Taverns uses this optional wrapper when its Lithostitched pack is present. */
	private static final class LithostitchedTavern {
		private LithostitchedTavern() { }

		static StructurePoolElement unwrapLimited(StructurePoolElement element) {
			return element instanceof dev.worldgen.lithostitched.worldgen.poolelement.legacy.LimitedPoolElement limited
				? limited.delegate() : element;
		}
	}

	static BlockPos markerInLoadedPart(net.minecraft.server.level.ServerLevel level, BoundingBox bounds, BlockPos center, Block markerBlock) {
		int minX = Math.max(bounds.minX(), center.getX() - 64), maxX = Math.min(bounds.maxX(), center.getX() + 64);
		int minZ = Math.max(bounds.minZ(), center.getZ() - 64), maxZ = Math.min(bounds.maxZ(), center.getZ() + 64);
		if (minX > maxX || minZ > maxZ) return null;
		for (int cx = minX >> 4; cx <= maxX >> 4; cx++) for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
			if (level.getChunkSource().getChunkNow(cx, cz) == null) continue;
			int x0 = Math.max(minX, cx << 4), x1 = Math.min(maxX, (cx << 4) + 15);
			int z0 = Math.max(minZ, cz << 4), z1 = Math.min(maxZ, (cz << 4) + 15);
			for (int y = bounds.minY(); y <= bounds.maxY(); y++) {
				for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) {
					BlockPos pos = new BlockPos(x, y, z);
					if (level.getBlockState(pos).getBlock() == markerBlock) return pos;
				}
			}
		}
		return null;
	}

	private static boolean isVillageStructure(Identifier id) {
		return id.getPath().toLowerCase(java.util.Locale.ROOT).contains("village");
	}

	private static boolean markerStillPresent(net.minecraft.server.level.ServerLevel level, BlockPos marker) {
		return de.villagerplus.world.LoadedColumns.ready(level, marker) && isTavernMarker(level.getBlockState(marker));
	}

	static BlockPos reachableStand(net.minecraft.server.level.ServerLevel level, Villager villager, BlockPos marker, BoundingBox bounds) {
		for (BlockPos stand : seats(level, new Site(marker, bounds, null))) {
			if (reachableFloor(level, villager, stand)) return stand;
		}
		return null;
	}

	private static Set<BlockPos> seats(net.minecraft.server.level.ServerLevel level, Site site) {
		Set<BlockPos> out = new java.util.LinkedHashSet<>();
		for (int radius = 1; radius <= 4; radius++) {
			for (int dy = -1; dy <= 1; dy++) for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
				if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
				BlockPos feet = site.marker().offset(dx, dy, dz);
				if (safeSeat(level, site.bounds(), site.template(), feet)) out.add(feet);
			}
		}
		return out;
	}

	static boolean arrivedInside(net.minecraft.server.level.ServerLevel level, TavernSpot spot, Villager villager) {
		BlockPos feet = spot.stand();
		return feet != null && feet.equals(villager.blockPosition()) && safeSeat(level, spot.bounds(), spot.template(), feet);
	}

	static boolean safeSeat(net.minecraft.server.level.ServerLevel level, BoundingBox bounds, Identifier template, BlockPos feet) {
		if (!interiorFeet(level, bounds, feet) || !standingFloor(level, feet)) return false;
		var floor = level.getBlockState(feet.below());
		if (floor.hasBlockEntity() || isTavernMarker(floor)) return false;
		// These two CTOV variants have verified built dining-room floors and natural eaves.
		// Do not apply this policy to variants such as snowy igloos that have a genuine dirt floor.
		if (template != null && "ctov".equals(template.getNamespace())
				&& Set.of("village/taiga/jobsite/tavern", "village/taiga_fortified/jobsite/tavern").contains(template.getPath())) {
			return feet.getX() > bounds.minX() && feet.getX() < bounds.maxX()
				&& feet.getZ() > bounds.minZ() && feet.getZ() < bounds.maxZ()
				&& !floor.is(BlockTags.DIRT) && !floor.is(Blocks.DIRT_PATH) && !floor.is(Blocks.SNOW_BLOCK)
				&& !floor.is(Blocks.GRASS_BLOCK) && !floor.is(BlockTags.SAND) && !floor.is(Blocks.GRAVEL);
		}
		return true;
	}

	private static boolean interiorFeet(net.minecraft.server.level.ServerLevel level, BoundingBox bounds, BlockPos feet) {
		if (feet == null || !bounds.isInside(feet) || !bounds.isInside(feet.above())
				|| !de.villagerplus.world.LoadedColumns.ready(level, feet)) return false;
		for (int up = 2; up <= 5; up++) {
			BlockPos roof = feet.above(up);
			if (!bounds.isInside(roof)) break;
			BlockState state = level.getBlockState(roof);
			if (state.getFluidState().isEmpty() && !state.is(BlockTags.LEAVES)
					&& (state.isFaceSturdy(level, roof, Direction.DOWN) || state.is(BlockTags.SLABS) || state.is(BlockTags.STAIRS))) return true;
		}
		return false;
	}

	/** A tavern destination must be a supported, empty feet/head position with an actual navigation path. */
	static boolean reachableFloor(net.minecraft.server.level.ServerLevel level, Villager villager, BlockPos feet) {
		if (!standingFloor(level, feet)) return false;
		if (feet.equals(villager.blockPosition())) return true;
		var path = villager.getNavigation().createPath(feet, 0);
		return path != null && path.canReach();
	}

	private static boolean standingFloor(net.minecraft.server.level.ServerLevel level, BlockPos feet) {
		BlockPos below = feet.below(), head = feet.above();
		if (!de.villagerplus.world.LoadedColumns.ready(level, feet) || !de.villagerplus.world.LoadedColumns.ready(level, below) || !de.villagerplus.world.LoadedColumns.ready(level, head)) return false;
		var floor = level.getBlockState(below);
		if (!floor.isFaceSturdy(level, below, net.minecraft.core.Direction.UP) || !floor.getFluidState().isEmpty()) return false;
		var body = level.getBlockState(feet);
		var upper = level.getBlockState(head);
		return body.getFluidState().isEmpty() && upper.getFluidState().isEmpty()
			&& body.getCollisionShape(level, feet).isEmpty() && upper.getCollisionShape(level, head).isEmpty();
	}

	static boolean isVillageTavernsLoaded() {
		return FabricLoader.getInstance().isModLoaded(MOD_ID) && BuiltInRegistries.BLOCK.containsKey(TAVERN_BARREL);
	}

	static boolean isVillageTavernTemplate(Identifier template) {
		return TAVERN_TEMPLATES.contains(template)
			|| ("ctov".equals(template.getNamespace()) && FabricLoader.getInstance().isModLoaded("ctov")
				&& CTOV_TAVERN_PATHS.contains(template.getPath()));
	}

	static boolean isTavernMarker(BlockState state) {
		return TAVERN_BARREL.equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()));
	}
}
