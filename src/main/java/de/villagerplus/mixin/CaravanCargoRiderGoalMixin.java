package de.villagerplus.mixin;

import de.villagerplus.village.Caravan;
import net.minecraft.world.entity.ai.goal.RunAroundLikeCrazyGoal;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A render-only passenger must not trigger untamed-rider movement over a caravan's validated path. */
@Mixin(RunAroundLikeCrazyGoal.class)
public abstract class CaravanCargoRiderGoalMixin {
	@Shadow @Final private AbstractHorse horse;

	@Inject(method = {"canUse()Z", "canContinueToUse()Z"}, at = @At("HEAD"), cancellable = true, require = 2, allow = 2)
	private void villagerplus$ignoreOnlyManagedCargoRider(CallbackInfoReturnable<Boolean> ci) {
		if (Caravan.hasOnlyManagedCargoRider(horse)) ci.setReturnValue(false);
	}
}
