package de.villagerplus.job;

import de.villagerplus.village.RecipeIndex;
import de.villagerplus.village.VillageData;
import de.villagerplus.village.VillageRef;

import de.villagerplus.VillagerPlus;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.item.crafting.CraftingRecipe;

/**
 * Berufe holen einen echten Arbeitsblock aus der Gemeinschaftskiste, craften ihn an einer Werkbank,
 * wenn die Zutaten reichen, und stellen ihn selbst auf.
 */
public final class Workstation {
	private Workstation() { }

	public static BlockPos find(net.minecraft.server.level.ServerLevel level, BlockPos origin, Block block, int radius) {
		for (BlockPos pos : BlockPos.betweenClosed(origin.offset(-radius, -2, -radius), origin.offset(radius, 4, radius))) {
			if (de.villagerplus.world.LoadedColumns.ready(level, pos) && level.getBlockState(pos).is(block)) return pos.immutable();
		}
		return null;
	}

	/** @return true while crafting, walking or placing; false when the block is already available or impossible */
	public static boolean ensure(Ctx c, Block block) {
		if (c.village() == null || block == null || block == Blocks.AIR) return false;
		if (block == Blocks.ANVIL) return ensureAnvil(c);
		BlockPos chestPos = c.village().chestPos(c.level());
		return ensure(c, block, chestPos);
	}

	/**
	 * Ensures a station in the village region anchored at {@code anchor}, while all crafting inputs and results stay in
	 * the real communal depot. This lets a profession build a missing appliance in its marked kitchen rather than placing
	 * an unreachable duplicate beside the village chest.
	 */
	public static boolean ensure(Ctx c, Block block, BlockPos anchor) {
		if (c.village() == null || block == null || block == Blocks.AIR) return false;
		if (block == Blocks.ANVIL) return ensureAnvil(c);
		BlockPos chestPos = c.village().chestPos(c.level());
		if (chestPos == null) return false;
		BlockPos origin = anchor == null ? chestPos : anchor.immutable();
		if (!de.villagerplus.world.LoadedColumns.ready(c.level(), origin) || find(c.level(), origin, block, 8) != null) return false;
		Container chest = communal(c);
		if (chest == null) return false;
		Item item = block.asItem();
		if (item == null || item == Items.AIR) return false;
		BlockPos table = find(c.level(), origin, Blocks.CRAFTING_TABLE, 8);
		if (block != Blocks.CRAFTING_TABLE && table == null) {
			if (ensure(c, Blocks.CRAFTING_TABLE, origin)) return true;
			table = find(c.level(), origin, Blocks.CRAFTING_TABLE, 8);
			if (table == null) return false;
		}
		Predicate<ItemStack> match = stack -> stack.is(item);
		BlockState state = block.defaultBlockState();
		if (state.hasProperty(HorizontalDirectionalBlock.FACING)) {
			state = state.setValue(HorizontalDirectionalBlock.FACING, Direction.NORTH);
		}
		if (JobUtil.count(chest, match) == 0) {
			if (block == Blocks.CRAFTING_TABLE) {
				if (JobUtil.count(chest, stack -> stack.is(net.minecraft.tags.ItemTags.PLANKS)) < 4
					&& RecipeCrafting.craft(c, chest, null, stack -> stack.is(net.minecraft.tags.ItemTags.PLANKS), 16)) return true;
				return RecipeCrafting.craft(c, chest, null, match, 1);
			}
			BlockPos plannedSite = site(c, origin, state);
			if (plannedSite == null) {
				c.setActivity("wartet auf einen freien Platz für den Arbeitsblock");
				return false;
			}
			return table != null && RecipeCrafting.craft(c, chest, table, match, 1);
		}
		PlacementSite placement = placementSite(c, origin, state);
		if (placement == null) return false;
		BlockPos spot = placement.spot();
		c.setActivity("stellt einen Arbeitsblock auf");
		Anim.hold(c, item);
		if (placement.stand() != null) {
			long primary = c.st().idleUntil[0], secondary = c.st().idleUntil[1];
			if (!JobUtil.approachShared(c, placement.stand(), 0.35)
				&& !JobUtil.failedLongRoute(c.v(), placement.stand(), c.now()) && c.st().target != null) return true;
			c.st().idleUntil[0] = primary;
			c.st().idleUntil[1] = secondary;
			c.st().rememberNoWork(PLACEMENT_ROUTE, placementFingerprint(c, origin, state), c.now());
		}
		if (!canPlace(c, spot, state) || !canReachPlacement(c, spot, c.v().position(), c.v().getEyePosition())
			|| JobUtil.count(chest, match) <= 0) return false;
		if (!c.level().setBlock(spot, state, 3) || !c.level().getBlockState(spot).is(block)) return false;
		if (block == Blocks.FURNACE || block == Blocks.SMOKER || block == Blocks.BLAST_FURNACE) {
			var entity = c.level().getBlockEntity(spot);
			if (entity != null) entity.setAttached(VillagerPlus.COMMUNAL_FURNACE, 0);
		}
		if (JobUtil.take(chest, match, 1) != 1) {
			// The server tick is single-threaded, but keep the world and the depot atomic if an inventory hook rejects the debit.
			if (c.level().getBlockState(spot).is(block)) c.level().setBlock(spot, Blocks.AIR.defaultBlockState(), 3);
			return false;
		}
		Anim.blockPlace(c.level(), spot, state, 0.8F, 1.0F);
		JobUtil.swing(c.v());
		c.mem().jobsDone++;
		c.st().cooldownUntil = c.now() + 20;
		return true;
	}

	/**
	 * An anvil is expensive enough that it must use the vanilla three-block/four-ingot recipe, and its materials must stay
	 * in the communal depot until both a real recipe transaction and a valid placement are possible. RecipeCrafting's
	 * commit is the reservation boundary: it removes the exact recipe inputs and inserts the crafted anvil atomically.
	 */
	private static final java.util.Map<Long, java.util.Map.Entry<java.util.UUID, Long>> ANVIL_CLAIMS = new java.util.HashMap<>();
	private static final long ANVIL_CLAIM_TICKS = 1200L;
	private record AnvilNeedCache(long signature, long validUntil, int shortage) { }
	private static final java.util.Map<String, AnvilNeedCache> ANVIL_NEED_CACHE = new java.util.HashMap<>();

	/** Exact public ingot shortage for the real three-block/four-ingot anvil recipe, without loading chunks. */
	static int anvilIronShortage(ServerLevel level, VillageRef ref, VillageData data, Container chest) {
		if (level == null || ref == null || chest == null) return 0;
		int anvils = JobUtil.count(chest, stack -> stack.is(Items.ANVIL));
		int blocks = JobUtil.count(chest, stack -> stack.is(Items.IRON_BLOCK));
		int ingots = JobUtil.count(chest, stack -> stack.is(Items.IRON_INGOT));
		int planDemand = data == null ? 0 : PlanStoneSupply.wanted(data, Items.ANVIL);
		if (data != null) {
			int projectDemand = 0;
			for (VillageData.BuildProject project : data.buildProjects) {
				if (!project.active() || project.cleanupOnly()) continue;
				projectDemand += PlanStoneSupply.wantedIn(project.wanted(), "minecraft:anvil");
			}
			planDemand = Math.max(planDemand, projectDemand);
		}
		long signature = (((long) anvils) << 48) ^ (((long) blocks) << 32) ^ (((long) ingots) << 16) ^ planDemand;
		String key = level.dimension().identifier() + ":" + ref.bell().asLong();
		AnvilNeedCache cached = ANVIL_NEED_CACHE.get(key);
		if (cached != null && cached.signature() == signature && level.getGameTime() < cached.validUntil()) return cached.shortage();
		BlockPos chestPos = ref.chestPos(level);
		int missingAnvils = Math.max(0, planDemand - anvils);
		if (planDemand == 0 && chestPos != null && find(level, chestPos, Blocks.ANVIL, 8) == null && anvils == 0) missingAnvils = 1;
		int recipeIngots = Math.max(0, missingAnvils * 31 - blocks * 9);
		int shortage = chestPos == null ? 0 : Math.max(0, recipeIngots - ingots);
		ANVIL_NEED_CACHE.put(key, new AnvilNeedCache(signature, level.getGameTime() + 100L, shortage));
		return shortage;
	}

	/** Only one resident per village fetches or crafts the shared anvil; the others keep their own work. */
	private static boolean claimAnvilWork(Ctx c) {
		long key = c.village().bell().asLong();
		var claim = ANVIL_CLAIMS.get(key);
		if (claim != null && c.now() < claim.getValue() && !claim.getKey().equals(c.v().getUUID())
			&& c.level().getEntity(claim.getKey()) != null) return false;
		ANVIL_CLAIMS.put(key, java.util.Map.entry(c.v().getUUID(), c.now() + ANVIL_CLAIM_TICKS));
		return true;
	}

	private static boolean ensureAnvil(Ctx c) {
		BlockPos chestPos = c.village().chestPos(c.level());
		if (chestPos == null || find(c.level(), chestPos, Blocks.ANVIL, 8) != null) return false;
		Container chest = communal(c);
		if (chest == null) return false;
		if (!claimAnvilWork(c)) return false;

		BlockPos table = find(c.level(), chestPos, Blocks.CRAFTING_TABLE, 8);
		if (table == null) {
			if (ensure(c, Blocks.CRAFTING_TABLE)) return true;
			table = find(c.level(), chestPos, Blocks.CRAFTING_TABLE, 8);
			if (table == null) return false;
		}

		// Do not commit scarce iron while the village has nowhere safe to place the result. The raw ingredients remain
		// untouched in the real depot and can be retried when terrain or an obstruction changes.
		BlockPos spot = site(c, chestPos);
		if (spot == null) {
			c.setActivity("wartet auf einen freien Platz für den Amboss");
			return false;
		}

		Predicate<ItemStack> anvil = stack -> stack.is(Items.ANVIL);
		if (JobUtil.count(chest, anvil) == 0) {
			int ironBlocks = JobUtil.count(chest, stack -> stack.is(Items.IRON_BLOCK));
			int ironIngots = JobUtil.count(chest, stack -> stack.is(Items.IRON_INGOT));
			if (ironBlocks < 3) {
				if (ironIngots >= 9) return craftVanillaIronBlock(c, chest, table);
				c.setActivity("wartet auf neun Eisenbarren für den nächsten Ambossblock");
				return false;
			}
			if (ironIngots < 4) {
				c.setActivity("wartet auf vier Eisenbarren für den Amboss");
				return false;
			}
			return craftVanillaAnvil(c, chest, table);
		}

		c.setActivity("bringt den Amboss zum freien Platz");
		Anim.hold(c, Items.ANVIL);
		if (!JobUtil.approachLong(c, spot, 3.0)) return true;
		BlockState state = Blocks.ANVIL.defaultBlockState();
		if (state.hasProperty(HorizontalDirectionalBlock.FACING)) {
			state = state.setValue(HorizontalDirectionalBlock.FACING, Direction.NORTH);
		}
		if (!validAnvilSite(c, spot, state) || JobUtil.count(chest, anvil) <= 0) return false;
		if (!c.level().setBlock(spot, state, 3) || !c.level().getBlockState(spot).is(Blocks.ANVIL)) return false;
		if (JobUtil.take(chest, anvil, 1) != 1) {
			// The server tick is single-threaded, but roll back defensively if another inventory hook changed the depot.
			if (c.level().getBlockState(spot).is(Blocks.ANVIL)) c.level().setBlock(spot, Blocks.AIR.defaultBlockState(), 3);
			return false;
		}
		Anim.blockPlace(c.level(), spot, state, 0.8F, 1.0F);
		JobUtil.swing(c.v());
		c.mem().jobsDone++;
		c.st().cooldownUntil = c.now() + 20;
		return true;
	}

	private static boolean craftVanillaAnvil(Ctx c, Container chest, BlockPos table) {
		for (var holder : RecipeIndex.producing(Items.ANVIL)) {
			if (!(holder.value() instanceof CraftingRecipe recipe)
				|| !holder.id().identifier().getNamespace().equals("minecraft")
				|| !holder.id().identifier().getPath().equals("anvil")) continue;
			var input = RecipeCrafting.inputFor(recipe, chest, c.level());
			if (input == null || input.size() != 9 || !vanillaAnvilPattern(input)) continue;
			ItemStack output = recipe.assemble(input);
			if (!output.is(Items.ANVIL) || output.getCount() != 1) continue;
			var remainder = recipe.getRemainingItems(input);
			c.setActivity("schmiedet einen Amboss aus drei Eisenblöcken und vier Eisenbarren");
			if (!JobUtil.approachLong(c, table, 3.0)) return true;
			if (!RecipeCrafting.commit(chest, input, output, remainder)) {
				c.setActivity("wartet auf die reservierten Eisenmaterialien und freien Lagerplatz");
				return false;
			}
			Anim.hold(c, Items.IRON_INGOT);
			JobUtil.swing(c.v());
			c.mem().jobsDone++;
			c.st().cooldownUntil = c.now() + 100;
			return true;
		}
		c.setActivity("wartet auf das Vanilla-Ambossrezept");
		return false;
	}

	private static boolean craftVanillaIronBlock(Ctx c, Container chest, BlockPos table) {
		for (var holder : RecipeIndex.producing(Items.IRON_BLOCK)) {
			if (!(holder.value() instanceof CraftingRecipe recipe)
				|| !holder.id().identifier().getNamespace().equals("minecraft")
				|| !holder.id().identifier().getPath().equals("iron_block")) continue;
			var input = RecipeCrafting.inputFor(recipe, chest, c.level());
			if (input == null || input.size() != 9 || !vanillaIronBlockPattern(input)) continue;
			ItemStack output = recipe.assemble(input);
			if (!output.is(Items.IRON_BLOCK) || output.getCount() != 1) continue;
			var remainder = recipe.getRemainingItems(input);
			c.setActivity("schmiedet einen Eisenblock aus neun Eisenbarren für den Amboss");
			if (!JobUtil.approachLong(c, table, 3.0)) return true;
			if (!RecipeCrafting.commit(chest, input, output, remainder)) {
				c.setActivity("wartet auf die reservierten Eisenbarren und freien Lagerplatz");
				return false;
			}
			Anim.hold(c, Items.IRON_INGOT);
			JobUtil.swing(c.v());
			c.mem().jobsDone++;
			c.st().cooldownUntil = c.now() + 100;
			return true;
		}
		c.setActivity("wartet auf das Vanilla-Eisenblockrezept");
		return false;
	}

	private static boolean vanillaAnvilPattern(net.minecraft.world.item.crafting.CraftingInput input) {
		return input.getItem(0).is(Items.IRON_BLOCK) && input.getItem(1).is(Items.IRON_BLOCK)
			&& input.getItem(2).is(Items.IRON_BLOCK) && input.getItem(3).isEmpty()
			&& input.getItem(4).is(Items.IRON_INGOT) && input.getItem(5).isEmpty()
			&& input.getItem(6).is(Items.IRON_INGOT) && input.getItem(7).is(Items.IRON_INGOT)
			&& input.getItem(8).is(Items.IRON_INGOT);
	}

	private static boolean vanillaIronBlockPattern(net.minecraft.world.item.crafting.CraftingInput input) {
		for (int slot = 0; slot < 9; slot++) if (!input.getItem(slot).is(Items.IRON_INGOT)) return false;
		return true;
	}

	private static boolean validAnvilSite(Ctx c, BlockPos spot, BlockState state) {
		BlockPos floor = spot.below();
		return de.villagerplus.world.LoadedColumns.ready(c.level(), spot) && de.villagerplus.world.LoadedColumns.ready(c.level(), spot.above()) && de.villagerplus.world.LoadedColumns.ready(c.level(), floor)
			&& c.level().getBlockState(spot).isAir() && c.level().getBlockState(spot.above()).isAir()
			&& c.level().getBlockState(floor).isFaceSturdy(c.level(), floor, Direction.UP)
			&& state.canSurvive(c.level(), spot)
			&& c.level().getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
				new net.minecraft.world.phys.AABB(spot).expandTowards(0, 2, 0), entity -> entity.isAlive() && entity != c.v()).isEmpty();
	}

	/**
	 * Ensures a plan-processing furnace owned by this village. Unlike the general workstation lookup, this never adopts an
	 * unmarked structure furnace: it either reuses a marked communal furnace or crafts/places one from real depot stock.
	 */
	public static boolean ensurePlanStoneFurnace(Ctx c) {
		if (c.village() == null || !c.village().data().hasPlan()) return false;
		BlockPos chestPos = c.village().chestPos(c.level());
		if (chestPos == null || findMarkedFurnace(c, chestPos) != null) return false;
		Container chest = communal(c);
		if (chest == null) return false;
		BlockPos table = find(c.level(), chestPos, Blocks.CRAFTING_TABLE, 8);
		if (table == null) {
			if (ensure(c, Blocks.CRAFTING_TABLE)) return true;
			table = find(c.level(), chestPos, Blocks.CRAFTING_TABLE, 8);
			if (table == null) return false;
		}
		if (JobUtil.count(chest, stack -> stack.is(Items.FURNACE)) == 0) {
			return craftPlanFurnace(c, chest, table);
		}
		BlockPos spot = site(c, chestPos);
		if (spot == null) return false;
		c.setActivity("stellt einen eigenen Ofen für den Bauplan auf");
		Anim.hold(c, Items.FURNACE);
		if (!JobUtil.approachLong(c, spot, 3.0)) return true;
		if (!c.level().getBlockState(spot).isAir() || JobUtil.count(chest, stack -> stack.is(Items.FURNACE)) <= 0) return false;
		c.level().setBlock(spot, Blocks.FURNACE.defaultBlockState(), 3);
		if (!(c.level().getBlockEntity(spot) instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace)) {
			c.level().setBlock(spot, Blocks.AIR.defaultBlockState(), 3);
			return false;
		}
		if (JobUtil.take(chest, stack -> stack.is(Items.FURNACE), 1) != 1) {
			c.level().setBlock(spot, Blocks.AIR.defaultBlockState(), 3);
			return false;
		}
		furnace.setAttached(VillagerPlus.COMMUNAL_FURNACE, 0);
		furnace.setAttached(VillagerPlus.SMITH_FURNACE, ItemStack.EMPTY);
		furnace.setChanged();
		Anim.blockPlace(c.level(), spot, Blocks.FURNACE.defaultBlockState(), 0.8F, 1.0F);
		JobUtil.swing(c.v());
		c.mem().jobsDone++;
		c.st().cooldownUntil = c.now() + 20;
		return true;
	}

	private static BlockPos findMarkedFurnace(Ctx c, BlockPos chest) {
		for (BlockPos pos : BlockPos.betweenClosed(chest.offset(-8, -2, -8), chest.offset(8, 4, 8))) {
			if (!de.villagerplus.world.LoadedColumns.ready(c.level(), pos) || !c.level().getBlockState(pos).is(Blocks.FURNACE)
				|| !(c.level().getBlockEntity(pos) instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace)
				|| furnace.getAttached(VillagerPlus.COMMUNAL_FURNACE) == null) continue;
			if (furnace.getAttached(VillagerPlus.SMITH_FURNACE) == null) {
				furnace.setAttached(VillagerPlus.SMITH_FURNACE, ItemStack.EMPTY);
				furnace.setChanged();
			}
			return pos.immutable();
		}
		return null;
	}

	private static boolean craftPlanFurnace(Ctx c, Container chest, BlockPos table) {
		for (var holder : RecipeIndex.producing(Items.FURNACE)) {
			if (!(holder.value() instanceof CraftingRecipe recipe)) continue;
			ItemStack preview = RecipeCrafting.preview(recipe);
			if (preview == null || !preview.is(Items.FURNACE) || preview.getCount() != 1) continue;
			var input = RecipeCrafting.inputFor(recipe, chest, c.level());
			if (input == null || input.size() != 9) continue;
			int cobble = 0;
			boolean exactRecipe = true;
			for (int i = 0; i < input.size(); i++) {
				ItemStack ingredient = input.getItem(i);
				if (ingredient.isEmpty()) continue;
				if (!ingredient.is(Items.COBBLESTONE) || ingredient.getCount() != 1) exactRecipe = false;
				else cobble++;
			}
			ItemStack output = recipe.assemble(input);
			if (!exactRecipe || cobble != 8 || !output.is(Items.FURNACE) || output.getCount() != 1) continue;
			if (!JobUtil.approachLong(c, table, 3.0)) return true;
			if (!RecipeCrafting.commit(chest, input, output, recipe.getRemainingItems(input))) return false;
			c.setActivity("stellt einen Ofen aus acht Bruchstein her");
			Anim.hold(c, Items.COBBLESTONE);
			JobUtil.swing(c.v());
			c.mem().jobsDone++;
			c.st().cooldownUntil = c.now() + 100;
			return true;
		}
		return false;
	}

	private static Container communal(Ctx c) {
		BlockPos pos = c.village().chestPos(c.level());
		if (pos == null) return null;
		var entity = c.level().getBlockEntity(pos);
		if (entity != null && entity.getAttached(VillagerPlus.OWNER) != null) return null;
		return c.village().chest(c.level());
	}

	private static BlockPos site(Ctx c, BlockPos chest) {
		for (int radius = 2; radius <= 4; radius++) {
			for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
				if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
				BlockPos spot = chest.offset(dx, 0, dz);
				if (canPlace(c, spot)) {
					return spot;
				}
			}
		}
		return null;
	}

	private static BlockPos site(Ctx c, BlockPos center, BlockState state) {
		for (int radius = 2; radius <= 4; radius++) {
			for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
				if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
				BlockPos spot = center.offset(dx, 0, dz);
				if (canPlace(c, spot, state)) return spot;
			}
		}
		return null;
	}

	private static final int PLACEMENT_REACH = 3;
	private static final int PLACEMENT_ROUTE_SITES = 4;
	private static final String PLACEMENT_ROUTE = "regular-workstation-placement";
	private record PlacementSite(BlockPos spot, BlockPos stand) { }

	private static int placementFingerprint(Ctx c, BlockPos origin, BlockState state) {
		BlockPos from = c.v().blockPosition();
		return Objects.hash(origin, state.getBlock(), from.getX() >> 1, from.getY() >> 1, from.getZ() >> 1);
	}

	private static PlacementSite placementSite(Ctx c, BlockPos origin, BlockState state) {
		Vec3 feet = c.v().position(), eyes = c.v().getEyePosition();
		int fingerprint = placementFingerprint(c, origin, state);
		boolean mayRoute = !c.st().knownNoWork(PLACEMENT_ROUTE, fingerprint, c.now());
		Map<BlockPos, BlockPos> stands = new LinkedHashMap<>();
		int routeSites = 0;
		for (int radius = 2; radius <= 4; radius++) {
			for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
				if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
				BlockPos spot = origin.offset(dx, 0, dz);
				if (!canPlace(c, spot, state)) continue;
				if (canReachPlacement(c, spot, feet, eyes)) return new PlacementSite(spot, null);
				if (!mayRoute || routeSites == PLACEMENT_ROUTE_SITES) continue;
				int before = stands.size();
				for (Direction side : Direction.Plane.HORIZONTAL) for (int dy = -1; dy <= 1; dy++) {
					BlockPos stand = spot.relative(side).above(dy);
					Vec3 at = Vec3.atBottomCenterOf(stand);
					if (canPlace(c, stand) && canReachPlacement(c, spot, at, at.add(0, c.v().getEyeHeight(), 0))) {
						stands.putIfAbsent(stand, spot);
					}
				}
				if (stands.size() != before) routeSites++;
			}
		}
		if (!mayRoute) return null;
		BlockPos previous = c.st().target;
		if (previous != null && stands.containsKey(previous) && !JobUtil.failedLongRoute(c.v(), previous, c.now())
			&& c.v().getBrain().getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET).isPresent()) {
			return new PlacementSite(stands.get(previous), previous);
		}
		var path = de.villagerplus.build.Builder.workPathToStands(c, origin, stands.keySet());
		if (path == null || !path.canReach() || !stands.containsKey(path.getTarget())) {
			c.st().rememberNoWork(PLACEMENT_ROUTE, fingerprint, c.now());
			return null;
		}
		BlockPos stand = path.getTarget();
		JobUtil.cacheReachableRoute(c, stand, path);
		return new PlacementSite(stands.get(stand), stand);
	}

	private static boolean canReachPlacement(Ctx c, BlockPos spot, Vec3 feet, Vec3 eyes) {
		if (feet.distanceToSqr(Vec3.atBottomCenterOf(spot)) > PLACEMENT_REACH * PLACEMENT_REACH) return false;
		BlockPos eye = BlockPos.containing(eyes);
		for (int x = Math.min(eye.getX(), spot.getX()) >> 4; x <= Math.max(eye.getX(), spot.getX()) >> 4; x++) {
			for (int z = Math.min(eye.getZ(), spot.getZ()) >> 4; z <= Math.max(eye.getZ(), spot.getZ()) >> 4; z++) {
				if (!de.villagerplus.world.LoadedColumns.readyChunk(c.level(), x, z)) return false;
			}
		}
		return c.level().clip(new ClipContext(eyes, Vec3.atCenterOf(spot), ClipContext.Block.COLLIDER,
			ClipContext.Fluid.NONE, c.v())).getType() == HitResult.Type.MISS;
	}

	private static boolean canPlace(Ctx c, BlockPos spot) {
		BlockPos floor = spot.below();
		return de.villagerplus.world.LoadedColumns.ready(c.level(), spot) && de.villagerplus.world.LoadedColumns.ready(c.level(), spot.above()) && de.villagerplus.world.LoadedColumns.ready(c.level(), floor)
			&& c.level().getBlockState(spot).isAir() && c.level().getBlockState(spot.above()).isAir()
			&& c.level().getBlockState(floor).isFaceSturdy(c.level(), floor, Direction.UP)
			&& c.level().getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
				new net.minecraft.world.phys.AABB(spot).expandTowards(0, 2, 0), entity -> entity.isAlive() && entity != c.v()).isEmpty();
	}

	private static boolean canPlace(Ctx c, BlockPos spot, BlockState state) {
		return canPlace(c, spot) && state.canSurvive(c.level(), spot);
	}
}
