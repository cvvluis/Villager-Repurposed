package de.villagerplus.mixin;

import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keeps the real InventoryCarrier container and its existing save format. */
@Mixin(AbstractVillager.class)
public abstract class VillagerInventoryMixin {
	@Shadow @Final @Mutable private SimpleContainer inventory;

	@Inject(method = "<init>", at = @At("TAIL"))
	private void villagerplus$expandInventory(CallbackInfo ci) {
		if (!((Object) this instanceof Villager) || inventory.getContainerSize() >= 27) return;
		SimpleContainer expanded = new SimpleContainer(27);
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			expanded.setItem(slot, inventory.getItem(slot));
		}
		inventory = expanded;
	}
}
