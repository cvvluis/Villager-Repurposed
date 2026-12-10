package de.villagerplus.mixin;

import de.villagerplus.world.PlacedNaturalLogs;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
public abstract class PlacedLogChunkMutationMixin {
	@Inject(method = "setBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Lnet/minecraft/world/level/block/state/BlockState;",
		at = @At("RETURN"), require = 1)
	private void villagerplus$forgetReplacedLog(BlockPos pos, BlockState pending, int flags, CallbackInfoReturnable<BlockState> ci) {
		LevelChunk chunk = (LevelChunk)(Object)this;
		if (ci.getReturnValue() != null && chunk.getLevel() instanceof ServerLevel) PlacedNaturalLogs.forgetNonLog(chunk, pos);
	}
}
