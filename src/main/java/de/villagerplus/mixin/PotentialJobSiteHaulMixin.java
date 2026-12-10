package de.villagerplus.mixin;

import de.villagerplus.job.BuildHaul;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.behavior.GoToPotentialJobSite;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GoToPotentialJobSite.class)
public abstract class PotentialJobSiteHaulMixin {
	/** Do not replace real delivery or shelter navigation with a walk to an unclaimed profession POI. */
	@Inject(method = "tick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/npc/villager/Villager;J)V",
		at = @At("HEAD"), cancellable = true, require = 0)
	private void villagerplus$yieldToReservedCargo(ServerLevel level, Villager villager, long now, CallbackInfo ci) {
		if (!BuildHaul.hasOwnedCargoForNavigation(level, villager)) {
			if (de.villagerplus.job.CookPotWalkPriority.yieldExactPotentialWalk(level, villager, now)) ci.cancel();
			return;
		}
		var brain = villager.getBrain();
		var potential = brain.getMemory(MemoryModuleType.POTENTIAL_JOB_SITE);
		var walk = brain.getMemory(MemoryModuleType.WALK_TARGET);
		if (potential.isPresent() && potential.get().dimension().equals(level.dimension()) && walk.isPresent()
			&& walk.get().getTarget().currentBlockPosition().equals(potential.get().pos())) {
			villager.getNavigation().stop();
			brain.eraseMemory(MemoryModuleType.WALK_TARGET);
		}
		ci.cancel();
	}
}
