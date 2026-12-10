package de.villagerplus.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import de.villagerplus.world.PlacedNaturalLogs;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(BlockItem.class)
public abstract class PlayerPlacedLogMixin {
	@WrapOperation(method = "place(Lnet/minecraft/world/item/context/BlockPlaceContext;)Lnet/minecraft/world/InteractionResult;",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/Block;setPlacedBy(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/ItemStack;)V"), require = 1)
	private void villagerplus$identifyPlacedLog(Block block, Level level, BlockPos pos, BlockState placed,
			LivingEntity placer, ItemStack stack, Operation<Void> vanilla) {
		vanilla.call(block, level, pos, placed, placer, stack);
		if (level instanceof ServerLevel server && placer instanceof ServerPlayer
			&& ((BlockItem)(Object)this).getBlock() == block && placed.is(BlockTags.OVERWORLD_NATURAL_LOGS)) {
			PlacedNaturalLogs.markPlacement(server, pos, block);
		}
	}
}
