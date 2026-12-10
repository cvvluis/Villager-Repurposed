package de.villagerplus.mixin;

import de.villagerplus.village.Caravan;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Keep only the vanilla short-range navigation write from overwriting the caravan road guide. */
@Mixin(PathfinderMob.class)
public abstract class CaravanRoadLeashMixin {
	@Redirect(method = "closeRangeLeashBehaviour(Lnet/minecraft/world/entity/Entity;)V", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/ai/navigation/PathNavigation;moveTo(DDDD)Z"), require = 1)
	private boolean villagerplus$keepValidatedCaravanRoad(PathNavigation navigation, double x, double y, double z, double speed,
		Entity holder) {
		if (Caravan.managesRoadDonkeyLeash((PathfinderMob) (Object) this, holder)) return navigation.isInProgress();
		return navigation.moveTo(x, y, z, speed);
	}
}
