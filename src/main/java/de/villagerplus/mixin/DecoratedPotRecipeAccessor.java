package de.villagerplus.mixin;

import net.minecraft.world.item.crafting.DecoratedPotRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Vanilla's special recipe doesn't publish its four directional inputs through PlacementInfo. */
@Mixin(DecoratedPotRecipe.class)
public interface DecoratedPotRecipeAccessor {
	@Accessor("backPattern")
	Ingredient villagerplus$back();

	@Accessor("leftPattern")
	Ingredient villagerplus$left();

	@Accessor("rightPattern")
	Ingredient villagerplus$right();

	@Accessor("frontPattern")
	Ingredient villagerplus$front();
}
