package de.villagerplus.build;

import de.villagerplus.VillagerPlus;
import de.villagerplus.village.Lager;
import de.villagerplus.village.Market;
import de.villagerplus.village.Roads;
import de.villagerplus.village.Sites;
import de.villagerplus.village.Specials;
import de.villagerplus.village.VillageData;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.ZonePolicy;
import de.villagerplus.world.LoadedColumns;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/** Read-only, fail-closed admission for a standalone 5×7 watch deck. */
public final class WatchDeckSites {
	private static final int HALF_WIDTH = 2;
	private static final int HALF_LENGTH = 3;
	private static final int HEADROOM = 6;
	private static final int CLEARANCE = 2;
	private static final int MAX_REFERENCES = 96;
	private static final int MAX_PIECES = 2048;

	private WatchDeckSites() { }

	/** Center is three blocks uphill from the level street entrance. Use only before the build is published. */
	public static boolean admissible(ServerLevel level, VillageRef ref, BlockPos center, Direction uphill) {
		if (level == null || ref == null || center == null || uphill == null || uphill.getAxis().isVertical()
				|| ref.bellEntity().getLevel() != level || !LoadedColumns.ready(level, ref.bell())
				|| center.getY() <= level.getMinY() || (long) center.getY() + HEADROOM - 1 > level.getMaxY()) return false;
		int halfX = uphill.getAxis() == Direction.Axis.X ? HALF_LENGTH : HALF_WIDTH;
		int halfZ = uphill.getAxis() == Direction.Axis.Z ? HALF_LENGTH : HALF_WIDTH;
		VillageData.PlanBounds plot = bounds(center, halfX, halfZ);
		VillageData.PlanBounds margin = bounds(center, halfX + CLEARANCE, halfZ + CLEARANCE);
		if (!allowsZones(ref, margin) || Market.reserved(level, ref, center, HALF_LENGTH + CLEARANCE)
				|| reservedByVillage(ref, margin, null)) return false;

		// Exact equal-height front landing, with no leveling, terrain edits, or remote claim.
		BlockPos landing = center.relative(uphill.getOpposite(), HALF_LENGTH + 1);
		if (!level.getWorldBorder().isWithinBounds(landing) || ZonePolicy.blocksWork(ref, landing)
				|| !Builder.safeWorkFloor(level, landing)
				|| Roads.isProtectedLaneCell(level, landing.below())) return false;

		var civicRoad = Roads.savedVillagePathGrounds(level, ref);
		for (BlockPos cell : civicRoad) if (contains(plot, cell)) return false;
		var cursor = new BlockPos.MutableBlockPos();
		for (int x = plot.minX(); x <= plot.maxX(); x++) for (int z = plot.minZ(); z <= plot.maxZ(); z++) {
			BlockPos ground = new BlockPos(x, center.getY() - 1, z);
			if (!level.getWorldBorder().isWithinBounds(ground) || !naturalSupport(level, ground)
					|| Roads.isProtectedLaneCell(level, ground)) return false;
			for (int y = 0; y < HEADROOM; y++) {
				var state = LoadedColumns.state(level, cursor.set(x, center.getY() + y, z));
				// Air only: never replace vegetation, rail, fences, storage or ordinary furnishings.
				if (state == null || !state.isAir() || !state.getFluidState().isEmpty()) return false;
			}
		}

		// References include starts owned by other villages, and start chunks can lie outside this parcel.
		if (!clearOfGeneratedPieces(level, margin)) return false;
		return !Sites.touchesBuilding(level, center, -halfX, halfX, -halfZ, halfZ, HEADROOM);
	}

	/** Recheck policy and loaded foundations during work, ignoring only this exact active deck reservation. */
	public static boolean stillReserved(ServerLevel level, VillageRef ref, BlockPos center, Direction uphill) {
		if (level == null || ref == null || center == null || uphill == null || uphill.getAxis().isVertical()
				|| ref.bellEntity().getLevel() != level || !LoadedColumns.ready(level, ref.bell())
				|| center.getY() <= level.getMinY() || (long) center.getY() + HEADROOM - 1 > level.getMaxY()) return false;
		int halfX = uphill.getAxis() == Direction.Axis.X ? HALF_LENGTH : HALF_WIDTH;
		int halfZ = uphill.getAxis() == Direction.Axis.Z ? HALF_LENGTH : HALF_WIDTH;
		var plot = bounds(center, halfX, halfZ);
		var margin = bounds(center, halfX + CLEARANCE, halfZ + CLEARANCE);
		if (!allowsZones(ref, margin) || Market.reserved(level, ref, center, HALF_LENGTH + CLEARANCE)
				|| reservedByVillage(ref, margin, center)) return false;
		for (int x = plot.minX(); x <= plot.maxX(); x++) for (int z = plot.minZ(); z <= plot.maxZ(); z++) {
			BlockPos ground = new BlockPos(x, center.getY() - 1, z);
			if (!level.getWorldBorder().isWithinBounds(ground) || !naturalSupport(level, ground)) return false;
		}
		return true;
	}

	private static boolean naturalSupport(ServerLevel level, BlockPos ground) {
		BlockState state = LoadedColumns.state(level, ground);
		if (state == null || !state.getFluidState().isEmpty() || state.hasBlockEntity()
				|| state.is(Blocks.DIRT_PATH) || state.is(Blocks.FARMLAND) || state.is(Blocks.GRAVEL)
				|| !state.isFaceSturdy(level, ground, Direction.UP)) return false;
		return state.is(BlockTags.DIRT) || state.is(BlockTags.GRASS_BLOCKS) || state.is(BlockTags.BASE_STONE_OVERWORLD)
			|| state.is(BlockTags.BADLANDS_TERRACOTTA) || state.is(BlockTags.MOSS_BLOCKS)
			|| state.is(Blocks.CLAY) || state.is(Blocks.SNOW_BLOCK);
	}

	private static boolean allowsZones(VillageRef ref, VillageData.PlanBounds margin) {
		boolean requiresWorkZone = false, fitsWorkZone = false;
		for (ZonePolicy.Zone zone : ref.bellEntity().getAttachedOrElse(VillagerPlus.ZONES, java.util.List.of())) {
			if (!ZonePolicy.validBounds(ref, zone.kind(), zone.minX(), zone.minZ(), zone.maxX(), zone.maxZ())) continue;
			var area = new VillageData.PlanBounds(zone.minX(), zone.maxX(), zone.minZ(), zone.maxZ());
			if ("work".equals(zone.kind())) {
				requiresWorkZone = true;
				fitsWorkZone |= area.minX() <= margin.minX() && area.maxX() >= margin.maxX()
					&& area.minZ() <= margin.minZ() && area.maxZ() >= margin.maxZ();
			} else if (margin.overlaps(area)) return false;
		}
		return !requiresWorkZone || fitsWorkZone;
	}

	private static boolean reservedByVillage(VillageRef ref, VillageData.PlanBounds target, BlockPos ownDeck) {
		var data = ref.data();
		boolean ignoredOwn = false;
		for (var project : data.buildProjects) {
			if (!project.active() && !project.cleanupOnly()) continue;
			if (!ignoredOwn && ownDeck != null && project.active() && Blueprints.WATCH_DECK.equals(project.type())
					&& ownDeck.equals(project.origin())) {
				ignoredOwn = true;
				continue;
			}
			if (project.bounds().isEmpty() || target.overlaps(project.bounds().orElseThrow())) return true;
		}
		if (data.hasPlan() && data.buildProjects.stream().noneMatch(project -> project.active()
				&& project.origin().equals(data.planOrigin.orElseThrow()))) return true;
		var expansion = Roads.preparedExpansionParcel(ref).orElse(null);
		if (expansion != null && target.overlaps(bounds(expansion.center(), expansion.half(), expansion.half()))) return true;
		for (Built built : Builder.builtOf(ref)) {
			int half = recordedHalf(built);
			if (target.overlaps(bounds(built.origin(), half, half))) return true;
		}
		for (BlockPos origin : Lager.centers(data)) if (target.overlaps(bounds(origin, 12, 12))) return true;
		for (var special : Specials.all(ref).entrySet()) {
			int half = Blueprints.WATCH_DECK.equals(special.getKey()) ? 5 : 12;
			if (target.overlaps(bounds(special.getValue(), half, half))) return true;
		}
		for (BlockPos origin : new BlockPos[] {ref.bell(), data.chest.orElse(null), data.extra.school.orElse(null),
				data.extra.board.orElse(null), data.extra.pen.orElse(null)}) {
			if (origin != null && target.overlaps(bounds(origin, 4, 4))) return true;
		}
		return false;
	}

	private static int recordedHalf(Built built) {
		var kind = switch (built.type()) {
			case Blueprints.HOUSE -> Architect.Kind.HOUSE;
			case Blueprints.SCHOOL -> Architect.Kind.SCHOOL;
			case Blueprints.STORAGE -> Architect.Kind.STORAGE;
			case Blueprints.GRANARY -> Architect.Kind.GRANARY;
			case Blueprints.TOOLSHED -> Architect.Kind.TOOLSHED;
			case Blueprints.KITCHEN -> Architect.Kind.KITCHEN;
			case Blueprints.STATION -> Architect.Kind.STATION;
			default -> null;
		};
		if (kind != null) return Math.max(12, Architect.designForPlan(kind, built.variant()).half() + 3);
		if (Blueprints.FARM.equals(built.type())) return Math.max(5, built.variant() / 10 + 2);
		return 8;
	}

	private record Reference(Structure structure, long chunk) { }

	private static boolean clearOfGeneratedPieces(ServerLevel level, VillageData.PlanBounds margin) {
		Set<Reference> references = new HashSet<>();
		Set<StructureStart> starts = Collections.newSetFromMap(new IdentityHashMap<>());
		int referencesVisited = 0;
		for (int cx = margin.minX() >> 4; cx <= margin.maxX() >> 4; cx++) {
			for (int cz = margin.minZ() >> 4; cz <= margin.maxZ() >> 4; cz++) {
				var chunk = level.getChunkSource().getChunkNow(cx, cz);
				if (chunk == null || !chunk.getPersistedStatus().isOrAfter(ChunkStatus.STRUCTURE_REFERENCES)) return false;
				for (StructureStart start : chunk.getAllStarts().values()) {
					if (++referencesVisited > MAX_REFERENCES) return false;
					if (start.isValid()) starts.add(start);
				}
				for (var entry : chunk.getAllReferences().entrySet()) for (long packed : entry.getValue()) {
					if (++referencesVisited > MAX_REFERENCES) return false;
					if (!references.add(new Reference(entry.getKey(), packed))) continue;
					var source = level.getChunkSource().getChunkNow(ChunkPos.getX(packed), ChunkPos.getZ(packed));
					if (source == null || !source.getPersistedStatus().isOrAfter(ChunkStatus.STRUCTURE_STARTS)) return false;
					var start = source.getStartForStructure(entry.getKey());
					if (start == null || !start.isValid() || !start.getChunkPos().equals(ChunkPos.unpack(packed))) return false;
					starts.add(start);
				}
			}
		}
		int inspected = 0;
		for (StructureStart start : starts) {
			if (!overlaps(margin, start.getBoundingBox())) continue;
			for (var piece : start.getPieces()) {
				if (++inspected > MAX_PIECES || overlaps(margin, piece.getBoundingBox())) return false;
			}
		}
		return true;
	}

	private static boolean overlaps(VillageData.PlanBounds bounds, BoundingBox box) {
		return bounds.minX() <= box.maxX() && bounds.maxX() >= box.minX()
			&& bounds.minZ() <= box.maxZ() && bounds.maxZ() >= box.minZ();
	}

	private static boolean contains(VillageData.PlanBounds bounds, BlockPos pos) {
		return pos.getX() >= bounds.minX() && pos.getX() <= bounds.maxX()
			&& pos.getZ() >= bounds.minZ() && pos.getZ() <= bounds.maxZ();
	}

	private static VillageData.PlanBounds bounds(BlockPos center, int halfX, int halfZ) {
		return new VillageData.PlanBounds(center.getX() - halfX, center.getX() + halfX,
			center.getZ() - halfZ, center.getZ() + halfZ);
	}
}
