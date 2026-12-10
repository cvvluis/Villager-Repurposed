package de.villagerplus.job;

import de.villagerplus.Config;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/** Calculates the full output of an extraction before any source block or inventory is changed. */
final class ResourceYield {
	private ResourceYield() { }

	static List<ItemStack> scale(Ctx context, BlockPos source, List<ItemStack> drops) {
		return scale(drops, Config.RESOURCE_YIELD_PERCENT, extractionSeed(context, source));
	}

	static List<ItemStack> scaleExcavated(Ctx context, BlockPos source, Item unchangedBlock, List<ItemStack> drops) {
		return scaleExcavated(unchangedBlock, drops, Config.RESOURCE_YIELD_PERCENT, extractionSeed(context, source));
	}

	static List<ItemStack> scaleExcavated(Item unchangedBlock, List<ItemStack> drops, int percent, long seed) {
		// Native self-drops and Silk Touch blocks can be placed and mined again; never amplify them.
		return drops.stream().anyMatch(stack -> stack.is(unchangedBlock)) ? drops : scale(drops, percent, seed);
	}

	private static long extractionSeed(Ctx context, BlockPos source) {
		return extractionSeed(context.v().getUUID(), source, context.mem().jobsDone);
	}

	static long extractionSeed(java.util.UUID worker, BlockPos source, int jobsDone) {
		// Failed or abandoned removals do not advance the extraction's fractional rounding seed themselves.
		return source.asLong() ^ worker.getMostSignificantBits() ^ worker.getLeastSignificantBits()
			^ (0x9E3779B97F4A7C15L * jobsDone);
	}

	static List<ItemStack> scale(List<ItemStack> drops, int percent, long seed) {
		List<ItemStack> result = new ArrayList<>();
		RandomSource rounding = RandomSource.create(seed);
		for (ItemStack drop : drops) {
			if (drop.isEmpty()) continue;
			long hundredths = (long) drop.getCount() * percent;
			long count = hundredths / 100;
			int remainder = (int) (hundredths % 100);
			if (remainder > 0 && rounding.nextInt(100) < remainder) count++;
			while (count > 0) {
				int stackSize = (int) Math.min(count, drop.getMaxStackSize());
				result.add(drop.copyWithCount(stackSize));
				count -= stackSize;
			}
		}
		return result;
	}

	static boolean fits(Container inventory, List<ItemStack> drops) {
		SimpleContainer simulation = new SimpleContainer(inventory.getContainerSize());
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			simulation.setItem(slot, inventory.getItem(slot).copy());
		}
		for (ItemStack drop : drops) {
			if (!simulation.addItem(drop.copy()).isEmpty()) return false;
		}
		return true;
	}
}
