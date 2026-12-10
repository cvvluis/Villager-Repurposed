package de.villagerplus.mixin;

import net.minecraft.world.item.crafting.FireworkRocketRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Loaded roles of the rocket recipe are not exposed through PlacementInfo. */
@Mixin(FireworkRocketRecipe.class)
public interface FireworkRocketRecipeAccessor {
	@Accessor("shell")
	Ingredient villagerplus$shell();

	@Accessor("fuel")
	Ingredient villagerplus$fuel();

	@Accessor("star")
	Ingredient villagerplus$star();
}
