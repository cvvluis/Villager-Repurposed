package de.villagerplus.job;

import de.villagerplus.build.Blueprints;
import de.villagerplus.village.Lager;
import de.villagerplus.village.Specials;
import de.villagerplus.village.StockPolicy;
import java.util.LinkedHashSet;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;

/** Moves one already-requested serving batch through the cook's actual inventory. */
final class KitchenVessels {
	record Need(BlockPos pantry, ItemStack sample, int count) { }

	private KitchenVessels() { }

	static boolean resupply(Ctx c, List<Need> needs) {
		if (c.village() == null) return false;
		var reserved = c.st().vesselDelivery;
		if (reserved != null) {
			for (Need need : needs) {
				if (need.pantry().equals(reserved.pantry()) && same(need.sample(), reserved.sample())) return deliver(c, need);
			}
			// The recipe or pantry disappeared while travelling. Keep the actual cargo,
			// and don't silently drop it off at another pantry on this work turn.
			c.st().vesselDelivery = null;
			return false;
		}
		for (Need need : needs) {
			Container pantry = livePantry(c, need.pantry());
			if (pantry == null || room(pantry, need.sample(), need.count()) < need.count()) continue;
			if (JobUtil.count(c.v().getInventory(), item -> same(item, need.sample())) > 0) {
				c.st().vesselDelivery = need;
				if (deliver(c, need)) return true;
				continue;
			}
			if (pickup(c, need)) return true;
		}
		return false;
	}

	private static boolean pickup(Ctx c, Need need) {
		var inventory = c.v().getInventory();
		if (room(inventory, need.sample(), need.count()) < need.count()) return false;
		var pantryPositions = new LinkedHashSet<BlockPos>();
		for (var pantry : Specials.locatedContainers(c.level(), c.village(), Blueprints.GRANARY)) pantryPositions.add(pantry.pos());
		var positions = new LinkedHashSet<BlockPos>();
		for (BlockPos candidate : Lager.materialChests(c.level(), c.village())) {
			BlockPos pos = Lager.canonicalStoragePosition(c.level(), candidate);
			if (pos != null && !pantryPositions.contains(pos)) positions.add(pos);
		}
		for (BlockPos pos : positions) {
			Container source = Lager.publicStorageContainerAt(c.level(), pos);
			if (source == null || JobUtil.count(source, item -> same(item, need.sample())) < need.count()) continue;
			var approach = RecipeCrafting.approachCraftStock(c, pos);
			if (approach == RecipeCrafting.CraftApproach.BLOCKED) continue;
			c.setActivity("holt Geschirr aus dem öffentlichen Lager");
			if (approach == RecipeCrafting.CraftApproach.MOVING) return true;
			source = Lager.publicStorageContainerAt(c.level(), pos);
			Container pantry = livePantry(c, need.pantry());
			if (source == null || pantry == null || room(pantry, need.sample(), need.count()) < need.count()
					|| JobUtil.count(source, item -> same(item, need.sample())) < need.count()) continue;
			ItemStack remainder = inventory.addItem(need.sample().copyWithCount(need.count()));
			int moved = need.count() - remainder.getCount();
			if (moved <= 0) return false;
			JobUtil.take(source, item -> same(item, need.sample()), moved);
			c.st().vesselDelivery = need;
			return true;
		}
		return false;
	}

	private static boolean deliver(Ctx c, Need need) {
		var inventory = c.v().getInventory();
		int carried = JobUtil.count(inventory, item -> same(item, need.sample()));
		Container pantry = livePantry(c, need.pantry());
		if (carried <= 0 || pantry == null || room(pantry, need.sample(), need.count()) <= 0
				|| StockPolicy.deliveryRoom(c.level(), c.village(), need.sample().getItem()) <= 0) {
			c.st().vesselDelivery = null;
			return false;
		}
		var approach = RecipeCrafting.approachCraftStock(c, need.pantry());
		if (approach == RecipeCrafting.CraftApproach.BLOCKED) {
			c.st().vesselDelivery = null;
			return false;
		}
		c.setActivity("bringt Geschirr zum Kornspeicher");
		if (approach == RecipeCrafting.CraftApproach.MOVING) return true;
		pantry = livePantry(c, need.pantry());
		if (pantry == null) return false;
		int offered = Math.min(carried, need.count());
		ItemStack remainder = StockPolicy.insertInto(c.level(), c.village(), Blueprints.GRANARY, pantry,
			need.sample().copyWithCount(offered));
		int moved = offered - remainder.getCount();
		if (moved > 0) JobUtil.take(inventory, item -> same(item, need.sample()), moved);
		c.st().vesselDelivery = null;
		return moved > 0;
	}

	private static Container livePantry(Ctx c, BlockPos pos) {
		for (var pantry : Specials.locatedContainers(c.level(), c.village(), Blueprints.GRANARY)) {
			if (pantry.pos().equals(pos)) return pantry.container();
		}
		return null;
	}

	private static boolean same(ItemStack a, ItemStack b) {
		return !a.isEmpty() && ItemStack.isSameItemSameComponents(a, b);
	}

	private static int room(Container box, ItemStack sample, int cap) {
		int room = 0;
		for (int slot = 0; slot < box.getContainerSize() && room < cap; slot++) {
			ItemStack old = box.getItem(slot);
			if (!(old.isEmpty() || same(old, sample)) || !box.canPlaceItem(slot, sample)) continue;
			room += Math.max(0, Math.min(box.getMaxStackSize(), sample.getMaxStackSize()) - old.getCount());
		}
		return room;
	}
}
