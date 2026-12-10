package de.villagerplus.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import de.villagerplus.job.Mining;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.behavior.SetWalkTargetFromBlockMemory;
import net.minecraft.world.entity.ai.behavior.declarative.MemoryAccessor;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(SetWalkTargetFromBlockMemory.class)
public abstract class MineJobSiteWalkMixin {
	// The two WALK_TARGET writes (near POI and random intermediate point), not the POI release/timeout writes.
	@WrapOperation(method = "lambda$create$2", at = {
		@At(value = "INVOKE", target = "Lnet/minecraft/world/entity/ai/behavior/declarative/MemoryAccessor;set(Ljava/lang/Object;)V", ordinal = 2),
		@At(value = "INVOKE", target = "Lnet/minecraft/world/entity/ai/behavior/declarative/MemoryAccessor;set(Ljava/lang/Object;)V", ordinal = 3)
	}, require = 2, allow = 2)
	private static void villagerplus$yieldJobSiteWalk(MemoryAccessor<?, ?> memory, Object target, Operation<Void> original,
			@Local(argsOnly = true) MemoryModuleType<?> source, @Local(argsOnly = true) ServerLevel level,
			@Local(argsOnly = true) Villager villager) {
		if (source != MemoryModuleType.JOB_SITE || !Mining.holdsMineIngress(level, villager)) original.call(memory, target);
	}
}
