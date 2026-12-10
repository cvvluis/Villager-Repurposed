package de.villagerplus.build;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import de.villagerplus.world.LoadedColumns;

/** A paid standalone lookout deck. Local z increases uphill from the level street entrance. */
public final class WatchDeckLayout {
	public static final int HALF_WIDTH = 2;
	public static final int LENGTH = 7;
	public static final int HEADROOM = 6;
	public static final int SOLID_COST = 20;
	public static final int STAIR_COST = 3;
	public static final int FENCE_COST = 7;
	public static final int LANTERN_COST = 1;

	private static final Set<Block> SOLID_MATERIALS = Set.of(Blocks.COBBLESTONE, Blocks.COBBLED_DEEPSLATE,
		Blocks.STONE_BRICKS, Blocks.DEEPSLATE_BRICKS, Blocks.SANDSTONE, Blocks.RED_SANDSTONE,
		Blocks.OAK_PLANKS, Blocks.SPRUCE_PLANKS, Blocks.BIRCH_PLANKS, Blocks.ACACIA_PLANKS, Blocks.DARK_OAK_PLANKS,
		Blocks.MANGROVE_PLANKS, Blocks.JUNGLE_PLANKS, Blocks.CHERRY_PLANKS);

	public record Plan(BlockPos entry, Direction uphill, Block solid, Block stair, Block fence, List<Step> steps) {
		public Plan {
			entry = entry.immutable();
			steps = List.copyOf(steps);
		}

		/** A clear floor cell beside the capped fence marker, reachable from the center stair. */
		public BlockPos watchFeet() { return cell(entry, uphill, 0, 5, 3); }
		public BlockPos lantern() { return cell(entry, uphill, -1, 5, 4); }
		public BlockPos plotCenter() { return cell(entry, uphill, 0, 3, 0); }
	}

	private WatchDeckLayout() { }

	public static Plan atCenter(Palette palette, BlockPos center, Direction uphill) {
		return build(palette, center.relative(uphill.getOpposite(), LENGTH / 2), uphill);
	}

	/** Includes the exterior approach column as well as the entire construction. */
	static boolean loaded(ServerLevel level, BlockPos center, Direction uphill) {
		BlockPos outer = center.relative(uphill.getOpposite(), LENGTH / 2 + 1);
		BlockPos end = center.relative(uphill, LENGTH / 2);
		Direction side = uphill.getClockWise();
		outer = outer.relative(side.getOpposite(), HALF_WIDTH);
		end = end.relative(side, HALF_WIDTH);
		for (int x = Math.min(outer.getX(), end.getX()) >> 4; x <= Math.max(outer.getX(), end.getX()) >> 4; x++) {
			for (int z = Math.min(outer.getZ(), end.getZ()) >> 4; z <= Math.max(outer.getZ(), end.getZ()) >> 4; z++) {
				if (!LoadedColumns.readyChunk(level, x, z)) return false;
			}
		}
		return true;
	}

	static boolean completed(ServerLevel level, Plan plan) {
		for (Step step : plan.steps()) {
			BlockState actual = LoadedColumns.state(level, step.pos());
			Block wanted = Block.byItem(step.item());
			if (actual == null || !actual.is(wanted) || !actual.getFluidState().isEmpty()) return false;
			if (wanted instanceof StairBlock && actual != step.make().apply(wanted)) return false;
			if (wanted instanceof LanternBlock && actual.getValue(LanternBlock.HANGING)) return false;
		}
		if (!Builder.safeWorkFloor(level, plan.entry())
			|| !Builder.safeWorkFloor(level, plan.entry().relative(plan.uphill().getOpposite()))
			|| !Builder.safeWorkFloor(level, plan.watchFeet())) return false;
		// The back rail is intentional. Check only the stair flight and the two walkable platform cells.
		for (int run = 1; run <= 5; run++) {
			BlockPos feet = cell(plan.entry(), plan.uphill(), 0, run, Math.min(run, 3));
			BlockState body = LoadedColumns.state(level, feet), head = LoadedColumns.state(level, feet.above());
			if (body == null || head == null || !body.isAir() || !head.isAir()) return false;
		}
		return true;
	}

	public static Plan build(Palette palette, BlockPos entry, Direction uphill) {
		if (uphill.getAxis().isVertical()) throw new IllegalArgumentException("The deck must face a horizontal direction");
		Block solid = palette != null && palette.base() != null && SOLID_MATERIALS.contains(palette.base()) ? palette.base() : Blocks.COBBLESTONE;
		Block stair = palette != null && palette.roofStair() instanceof StairBlock && palette.roofStair().asItem() != Items.AIR
			? palette.roofStair() : Blocks.COBBLESTONE_STAIRS;
		// The current watchtower recognizer permits exactly these two fence blocks.
		Block fence = palette != null && palette.fence() == Blocks.SPRUCE_FENCE ? Blocks.SPRUCE_FENCE : Blocks.OAK_FENCE;
		List<Step> steps = new ArrayList<>();
		for (int run = 1; run <= 3; run++) {
			int rise = run - 1;
			for (int y = 0; y < rise; y++) steps.add(Step.block(cell(entry, uphill, 0, run, y), solid));
			steps.add(Step.block(cell(entry, uphill, 0, run, rise), stair,
				block -> block.defaultBlockState().setValue(StairBlock.FACING, uphill).setValue(StairBlock.HALF, Half.BOTTOM)));
		}
		for (int side : new int[] {-1, 1}) for (int end : new int[] {4, 6}) {
			for (int y = 0; y < 2; y++) steps.add(Step.block(cell(entry, uphill, side, end, y), solid));
		}
		for (int side = -1; side <= 1; side++) for (int run = 4; run <= 6; run++) {
			steps.add(Step.block(cell(entry, uphill, side, run, 2), solid));
		}
		for (int side : new int[] {-1, 1}) for (int run = 4; run <= 6; run++) {
			steps.add(Step.block(cell(entry, uphill, side, run, 3), fence));
		}
		steps.add(Step.block(cell(entry, uphill, 0, 6, 3), fence));
		steps.add(Step.block(cell(entry, uphill, -1, 5, 4), Blocks.LANTERN,
			block -> block.defaultBlockState().setValue(LanternBlock.HANGING, false)));
		steps.sort(Comparator.comparingInt(step -> step.pos().getY()));

		Plan plan = new Plan(entry, uphill, solid, stair, fence, steps);
		if (!validLayoutCost(plan)) throw new IllegalStateException("Invalid lookout deck construction cost or footprint");
		return plan;
	}

	/** Exact item totals to check against public stock; caller still uses the normal paid placement transaction. */
	public static Map<Item, Integer> requiredItems(Plan plan) {
		Map<Item, Integer> out = new LinkedHashMap<>();
		for (Step step : plan.steps()) {
			if (step.item() != null) out.merge(step.item(), step.cost(), Integer::sum);
		}
		return Map.copyOf(out);
	}

	/** No free, optional or duplicate position is accepted; entry, stair flight and selected deck feet remain open. */
	public static boolean validLayoutCost(Plan plan) {
		Set<BlockPos> occupied = new HashSet<>();
		for (Step step : plan.steps()) {
			if (!occupied.add(step.pos()) || step.item() == null || step.item() == Items.AIR || step.tag() != null
					|| step.cost() != 1 || step.optional() || step.linkedTo() != null) return false;
		}
		Map<Item, Integer> expected = new LinkedHashMap<>();
		expected.put(plan.solid().asItem(), SOLID_COST);
		expected.put(plan.stair().asItem(), STAIR_COST);
		expected.put(plan.fence().asItem(), FENCE_COST);
		expected.put(Items.LANTERN, LANTERN_COST);
		if (expected.size() != 4) return false;
		if (!requiredItems(plan).equals(expected) || !occupied.contains(plan.lantern())) return false;
		if (occupied.contains(plan.entry()) || occupied.contains(plan.entry().above())
				|| occupied.contains(plan.watchFeet()) || occupied.contains(plan.watchFeet().above())) return false;
		for (int run = 1; run <= 3; run++) {
			BlockPos stair = cell(plan.entry(), plan.uphill(), 0, run, run - 1);
			if (occupied.contains(stair.above()) || occupied.contains(stair.above(2))) return false;
			var paid = plan.steps().stream().filter(step -> step.pos().equals(stair)).findFirst().orElse(null);
			if (paid == null || paid.item() != plan.stair().asItem()) return false;
			var state = paid.make().apply(plan.stair());
			if (!(state.getBlock() instanceof StairBlock) || state.getValue(StairBlock.FACING) != plan.uphill()
					|| state.getValue(StairBlock.HALF) != Half.BOTTOM) return false;
		}
		var light = plan.steps().stream().filter(step -> step.pos().equals(plan.lantern())).findFirst().orElse(null);
		return light != null && light.item() == Items.LANTERN
			&& !light.make().apply(Blocks.LANTERN).getValue(LanternBlock.HANGING);
	}

	private static BlockPos cell(BlockPos entry, Direction uphill, int side, int run, int y) {
		return entry.relative(uphill.getClockWise(), side).relative(uphill, run).above(y);
	}
}
