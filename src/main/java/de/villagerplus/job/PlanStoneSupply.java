package de.villagerplus.job;

import de.villagerplus.build.Blueprints;
import de.villagerplus.build.Builder;
import de.villagerplus.build.ConstructionSite;
import de.villagerplus.VillagerPlus;
import de.villagerplus.village.ZonePolicy;
import de.villagerplus.village.Lager;
import de.villagerplus.world.LoadedColumns;
import de.villagerplus.village.RecipeIndex;
import de.villagerplus.village.Specials;
import de.villagerplus.village.VillageData;
import de.villagerplus.village.VillageRef;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.WeakHashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.block.entity.HopperBlockEntity;

/** Plan-only quantities for the loaded-recipe cobblestone to cracked-brick chain. */
public final class PlanStoneSupply {
	private PlanStoneSupply() { }

	/** Skip repeated full recipe scans while stock is unchanged and crafting still fails. */
	private static final long PICKAXE_PROBE_TTL = 80L;
	private static final Map<Long, PickaxeCraftProbe> PICKAXE_CRAFT_PROBES = new HashMap<>();

	private record PickaxeCraftProbe(long signature, long validUntil, boolean craftable) { }

	private static final long SUPPORTS_CACHE_TTL = 200L;
	private record SupportsCacheEntry(ResourceKey<Level> dimension, long timeBucket, boolean needsBricks,
			boolean needsCracked, boolean supported) { }
	private static volatile SupportsCacheEntry supportsCache;

	/** True only when missing downstream inputs can usefully be supplied from the real mine. */
	public static boolean needsCobble(ServerLevel level, VillageData data, Container stock) {
		if (!data.hasPlan() || stock == null) return false;
		// Dev aid: a flag file forces stone demand so the mine fallback can be exercised in a natural world.
		if (DevFlags.has("vp-forcestone.flag")) return true;
		int stoneTarget = stoneTarget(data, stock);
		int missingStone = Math.max(0, stoneTarget - plannedCount(level, data, stock, Items.STONE));
		int requestedCobble = wanted(data, Items.COBBLESTONE);
		int spareCobble = Math.max(0, count(stock, Items.COBBLESTONE) - requestedCobble);
		if (missingStone <= spareCobble || missingStone == 0) return false;
		return supports(level, stoneTarget > wanted(data, Items.STONE), wanted(data, Items.CRACKED_STONE_BRICKS) > 0)
			&& spareCobble < Math.min(16, missingStone);
	}

	/** A load of this many cobblestones is worth the walk to the public chest while the plan waits for stone. */
	static final int DELIVERY_LOAD = 12;
	/** A miner keeps a few cobblestones for the one-block floor repairs of its own gallery (nobody else can hand them over underground). */
	public static final int COBBLE_RESERVE = 2;

	/**
	 * Stone the public chest should hold while a plan is being built. The plan only ever asks for its next batch (about 18 pieces),
	 * so a mine that stopped as soon as that batch was covered made every batch wait for a whole new trip (preparation, walk in,
	 * dig, walk out: a working day or more) and the plan crawled at the pace of one trip per batch. With a modest stock in the chest
	 * the next batches are served at once while the miners refill it.
	 */
	public static final int STOCK_FLOOR = 64;

	/** Pieces of cobblestone (or its stand-ins) missing from {@link #STOCK_FLOOR} while a plan or a project that needs cobblestone is under way. */
	public static int stockGap(VillageData data, Container stock) {
		if (data == null || stock == null) return 0;
		boolean wanted = data.hasPlan() && (wanted(data, Items.COBBLESTONE) > 0 || wanted(data, Items.COBBLESTONE_STAIRS) > 0
			|| wanted(data, Items.COBBLESTONE_SLAB) > 0
			|| de.villagerplus.build.Builder.cobbleStepsAhead(data.planOrigin.orElse(null), data.planStep) > 0);
		for (VillageData.BuildProject project : data.buildProjects) {
			if (wanted) break;
			if (!project.active() || project.cleanupOnly()) continue;
			wanted = wantedIn(project.wanted(), "minecraft:cobblestone") > 0 || wantedIn(project.wanted(), "minecraft:cobblestone_stairs") > 0
				|| wantedIn(project.wanted(), "minecraft:cobblestone_slab") > 0
				|| de.villagerplus.build.Builder.cobbleStepsAhead(project.origin(), project.step()) > 0;
		}
		if (!wanted) return 0;
		return Math.max(0, STOCK_FLOOR - JobUtil.count(stock, de.villagerplus.build.CobbleLike::stone));
	}

	/** Cobblestone in public stock beyond the currently recorded plan/project demand. */
	static int availableCobble(VillageData data, Container stock) {
		if (data == null || stock == null) return 0;
		long planDemand = data.hasPlan() ? wanted(data, Items.COBBLESTONE)
			+ (wanted(data, Items.COBBLESTONE_STAIRS) * 3L + 1) / 2
			+ (wanted(data, Items.COBBLESTONE_SLAB) + 1L) / 2 : 0L;
		long projectDemand = 0;
		for (VillageData.BuildProject project : data.buildProjects) {
			if (!project.active() || project.cleanupOnly()) continue;
			projectDemand += wantedIn(project.wanted(), "minecraft:cobblestone");
			projectDemand += (wantedIn(project.wanted(), "minecraft:cobblestone_stairs") * 3L + 1) / 2;
			projectDemand += (wantedIn(project.wanted(), "minecraft:cobblestone_slab") + 1L) / 2;
		}
		long reserved = Math.max(planDemand, projectDemand);
		return (int) Math.max(0L, JobUtil.count(stock, stack -> stack.is(Items.COBBLESTONE)) - reserved);
	}

	/** Cobblestone the plan asks for (directly, or as stairs and slabs to craft) beyond what the public chest holds. */
	static int cobbleShortage(VillageData data, Container stock) {
		if (data == null || stock == null || !data.hasPlan()) return 0;
		int stairs = wanted(data, Items.COBBLESTONE_STAIRS);
		int slabs = wanted(data, Items.COBBLESTONE_SLAB);
		int demand = wanted(data, Items.COBBLESTONE) + (stairs * 3 + 1) / 2 + (slabs + 1) / 2;
		return Math.max(0, demand - count(stock, Items.COBBLESTONE));
	}

	/**
	 * Cobblestone ALL active building projects ask for together (rows hold required stock totals; stairs and slabs count as the
	 * cobblestone they are crafted from) beyond what the public chest holds. The legacy single-plan view only shows the primary
	 * project, so a second plan that waits on stone was invisible to everybody who is not its owner.
	 */
	public static int villageCobbleShortage(VillageData data, Container stock) {
		if (data == null || stock == null) return 0;
		long demand = 0;
		for (VillageData.BuildProject project : data.buildProjects) {
			if (!project.active() || project.cleanupOnly()) continue;
			demand += wantedIn(project.wanted(), "minecraft:cobblestone");
			demand += (wantedIn(project.wanted(), "minecraft:cobblestone_stairs") * 3L + 1) / 2;
			demand += (wantedIn(project.wanted(), "minecraft:cobblestone_slab") + 1L) / 2;
		}
		return (int) Math.max(0, Math.min(Integer.MAX_VALUE, demand - count(stock, Items.COBBLESTONE)));
	}

	/**
	 * True when a resident who carries {@code carried} cobblestones should bring them to the public chest now: the plan (or its
	 * stone chain) is short of cobblestone and the load is either a full delivery or covers the whole shortage.
	 */
	public static boolean cobbleDeliveryDue(ServerLevel level, VillageData data, Container stock, int carried) {
		int spare = carried - COBBLE_RESERVE;
		if (spare <= 0 || data == null || stock == null || !(data.hasPlan() || data.activeBuildProjectCount() > 0)) return false;
		int shortage = Math.max(Math.max(cobbleShortage(data, stock), villageCobbleShortage(data, stock)), stockGap(data, stock));
		if (shortage <= 0 && !needsCobble(level, data, stock)) return false;
		return carried >= DELIVERY_LOAD || (shortage > 0 && spare >= shortage);
	}

	/**
	 * A miner who is down in the gallery only turns back for a bigger load: the way out and back (the gallery runs up to 20 blocks
	 * deep, with single-file passing) costs far more than the few blocks that one more section yields, and a full load of twelve
	 * used to send him up after every second section. A load that covers the whole shortage still goes up at once, and a pocket
	 * that cannot take the next section sends him up through the capacity check in {@code Mining.dig} anyway.
	 */
	public static final int DEEP_DELIVERY_LOAD = 36;

	/** The underground load that justifies the walk out never exceeds this, however deep the gallery runs (pockets, not the plan, set the limit). */
	public static final int DEEP_DELIVERY_MAX = 192;
	/** A resident carries at least this much before the stone of the whole gallery crew may send him up. */
	public static final int CREW_SHARE_MIN = 24;

	/** The walk out of a gallery {@code depth} cells deep costs about a minute of working time per 15 cells: the deeper the face, the bigger the load that is worth it. */
	public static int deepDeliveryLoad(int depth) {
		return Math.max(DEEP_DELIVERY_LOAD, Math.min(DEEP_DELIVERY_MAX, DEEP_DELIVERY_LOAD + 4 * Math.max(0, depth - 6)));
	}

	/**
	 * {@link #cobbleDeliveryDue(ServerLevel, VillageData, Container, int, boolean)} for a miner at {@code depth} cells, where the whole
	 * crew in the gallery carries {@code crewCarried}. Several miners share the digging, so none of them alone reaches the whole
	 * shortage although together they hold it: the crew's stone counts too (each miner still brings a fair share, at least
	 * {@link #CREW_SHARE_MIN}).
	 */
	public static boolean cobbleDeliveryDue(ServerLevel level, VillageData data, Container stock, int carried, boolean underground,
			int depth, int crewCarried) {
		if (!cobbleDeliveryDue(level, data, stock, carried)) return false;
		if (!underground || carried >= deepDeliveryLoad(depth)) return true;
		int shortage = Math.max(Math.max(cobbleShortage(data, stock), villageCobbleShortage(data, stock)), stockGap(data, stock));
		if (shortage <= 0) return false;
		if (carried - COBBLE_RESERVE >= shortage) return true;
		return carried >= CREW_SHARE_MIN && crewCarried - COBBLE_RESERVE >= shortage;
	}

	/** {@link #cobbleDeliveryDue(ServerLevel, VillageData, Container, int)} for a resident who may be underground (needs {@link #DEEP_DELIVERY_LOAD} there). */
	public static boolean cobbleDeliveryDue(ServerLevel level, VillageData data, Container stock, int carried, boolean underground) {
		if (!cobbleDeliveryDue(level, data, stock, carried)) return false;
		if (!underground || carried >= DEEP_DELIVERY_LOAD) return true;
		int shortage = Math.max(Math.max(cobbleShortage(data, stock), villageCobbleShortage(data, stock)), stockGap(data, stock));
		return shortage > 0 && carried - COBBLE_RESERVE >= shortage;
	}

	/** Whether the actual unreserved load can fund a live direct request without spending the mine reserve. */
	public static boolean projectRequestFunded(VillageData data, Container stock, Container carried) {
		if (data == null || stock == null || carried == null) return false;
		if (data.buildProjects.isEmpty()) {
			return data.hasPlan() && fundsDirectRequest(stock, carried, wanted(data, Items.COBBLESTONE), false);
		}
		for (VillageData.BuildProject project : data.buildProjects) {
			if (!project.active() || project.cleanupOnly()) continue;
			int requested = wantedIn(project.wanted(), "minecraft:cobblestone");
			if (requested <= 0) continue;
			boolean variants = de.villagerplus.build.Builder.stoneVariantsFitRequest(project, requested);
			if (fundsDirectRequest(stock, carried, requested, variants)) return true;
		}
		return false;
	}

	private static boolean fundsDirectRequest(Container stock, Container carried, int requested, boolean variants) {
		if (requested <= 0) return false;
		java.util.function.Predicate<ItemStack> usable = stack -> !BuildHaul.isMarkedCargo(stack)
			&& (stack.is(Items.COBBLESTONE) || variants && de.villagerplus.build.CobbleLike.variant(stack));
		int missing = Math.max(0, requested - JobUtil.count(stock, usable));
		return missing > 0 && JobUtil.count(carried, usable) - COBBLE_RESERVE >= missing;
	}

	/** Starts plan mining with an actual stored pickaxe or one paid from loaded recipes and public stock. */
	public static boolean supplyMiningPickaxe(Ctx c, Container stock) {
		return supplyMiningPickaxe(c, stock, false);
	}

	/** {@code force} skips the mine-based cobble need check (used when the plan asks for cobblestone directly). */
	public static boolean supplyMiningPickaxe(Ctx c, Container stock, boolean force) {
		if (c == null || c.village() == null || stock == null || (!force && !needsCobble(c.level(), c.village().data(), stock))
			|| !Mining.pickaxe(c.v().getInventory()).isEmpty()) return false;
		StoredTool stored = storedTool(c.level(), c.village());
		if (stored != null) {
			c.setActivity("holt eine Spitzhacke aus der Werkzeugkammer für den Bauplan");
			if (!JobUtil.approachLong(c, stored.origin(), 8.0)) return true;
			if (!Mining.pickaxe(c.v().getInventory()).isEmpty()) return false;
			ItemStack available = stored.container().getItem(stored.slot());
			if (!usablePickaxe(available)) return false;
			SimpleContainer preview = copy(c.v().getInventory());
			if (!HopperBlockEntity.addItem(null, preview, available.copyWithCount(1), null).isEmpty()) return false;
			ItemStack paid = stored.container().removeItem(stored.slot(), 1);
			if (paid.isEmpty()) return false;
			if (!usablePickaxe(paid)) {
				stored.container().setItem(stored.slot(), paid);
				stored.container().setChanged();
				return false;
			}
			stored.container().setChanged();
			ItemStack left = HopperBlockEntity.addItem(null, c.v().getInventory(), paid, null);
			if (!left.isEmpty()) {
				HopperBlockEntity.addItem(null, stored.container(), left, null);
				return false;
			}
			c.st().cooldownUntil = c.now() + 40;
			c.mem().jobsDone++;
			Anim.hold(c, paid.getItem());
			return true;
		}

		if (tryCraftPlanPickaxe(c.level(), stock, c.v().getInventory(), c.village().bell().asLong(), c.now())) {
			c.setActivity("fertigt eine Spitzhacke aus Dorfmaterial für den Bauplan");
			c.st().cooldownUntil = c.now() + 80;
			c.mem().jobsDone++;
			Anim.hold(c, Mining.pickaxe(c.v().getInventory()).getItem());
			return true;
		}
		return false;
	}

	static boolean tryCraftPlanPickaxe(final ServerLevel level, final Container stock, final Container inventory,
			final long villageBell, final long now) {
		long signature = pickaxeIngredientSignature(stock, inventory);
		PickaxeCraftProbe cached = PICKAXE_CRAFT_PROBES.get(villageBell);
		if (cached != null && cached.signature() == signature && now < cached.validUntil() && !cached.craftable()) {
			return false;
		}
		boolean crafted = craftPlanPickaxe(level, stock, inventory);
		PICKAXE_CRAFT_PROBES.put(villageBell, new PickaxeCraftProbe(signature, now + PICKAXE_PROBE_TTL, crafted));
		return crafted;
	}

	/** Use the real required mining tier, not just the presence of a pickaxe or the loot table output. */
	private static boolean usableMetalPickaxe(ItemStack stack) {
		return usablePickaxe(stack) && !BuildHaul.isMarkedCargo(stack)
			&& stack.isCorrectToolForDrops(Blocks.IRON_ORE.defaultBlockState())
			&& stack.isCorrectToolForDrops(Blocks.DEEPSLATE_IRON_ORE.defaultBlockState());
	}

	static ItemStack metalMiningPickaxe(Container inventory) {
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			ItemStack tool = inventory.getItem(slot);
			if (usableMetalPickaxe(tool)) return tool;
		}
		return ItemStack.EMPTY;
	}

	/** A metal worker may already carry a wooden pick; that does not block obtaining a paid iron-capable one. */
	static boolean supplyMetalMiningPickaxe(Ctx c, Container stock) {
		if (c == null || c.village() == null || stock == null) return false;
		Container inventory = c.v().getInventory();
		if (!metalMiningPickaxe(inventory).isEmpty()) return false;
		StoredTool stored = storedTool(c.level(), c.village(), PlanStoneSupply::usableMetalPickaxe);
		if (stored != null) {
			c.setActivity("holt eine für Eisenerz geeignete Spitzhacke aus der Werkzeugkammer");
			if (!JobUtil.approachLong(c, stored.origin(), 8.0)) return true;
			if (!metalMiningPickaxe(inventory).isEmpty()) return false;
			ItemStack available = stored.container().getItem(stored.slot());
			if (!usableMetalPickaxe(available)) return false;
			ItemStack before = available.copy();
			SimpleContainer preview = copy(inventory);
			if (!HopperBlockEntity.addItem(null, preview, before.copyWithCount(1), null).isEmpty()) return false;
			ItemStack paid = stored.container().removeItem(stored.slot(), 1);
			if (paid.getCount() != 1 || !ItemStack.isSameItemSameComponents(before, paid)) {
				stored.container().setItem(stored.slot(), before);
				stored.container().setChanged();
				return false;
			}
			stored.container().setChanged();
			applyToolTransaction(inventory, preview);
			c.st().cooldownUntil = c.now() + 40;
		} else {
			// Different eligibility and ingredient set than the ordinary stone/wood supply. Keep the
			// negative probe on the worker, including real capacity and recipe reload generation.
			int signature = 31 * JobState.fingerprint(stock) + JobState.fingerprint(inventory);
			if (c.st().knownNoWork("metal-mining-pickaxe", signature, c.now())) return false;
			if (!craftMetalPickaxe(c.level(), stock, inventory)) {
				c.st().rememberNoWork("metal-mining-pickaxe", signature, c.now());
				return false;
			}
			c.st().forgetNoWork("metal-mining-pickaxe");
			c.setActivity("fertigt eine Steinspitzhacke für Eisenerz aus Dorfmaterial");
			c.st().cooldownUntil = c.now() + 80;
		}
		c.mem().jobsDone++;
		Anim.hold(c, metalMiningPickaxe(inventory).getItem());
		return true;
	}

	/** The loaded stone recipe (and, if needed, its real sticks) is paid as one transaction. */
	static boolean craftMetalPickaxe(ServerLevel level, Container stock, Container inventory) {
		if (level == null || stock == null || inventory == null || stock == inventory || !metalMiningPickaxe(inventory).isEmpty()) return false;
		SimpleContainer paidStock = copy(stock), paidInventory = copy(inventory);
		if (!craftMetalToolStep(level, paidStock, paidInventory, Items.STONE_PICKAXE, PlanStoneSupply::usableMetalPickaxe)) {
			int sticks = JobUtil.count(new CompoundContainer(inventory, stock), stack -> stack.is(Items.STICK) && !BuildHaul.isMarkedCargo(stack));
			if (sticks >= 2 || !craftMetalToolStep(level, paidStock, paidInventory, Items.STICK, stack -> stack.is(Items.STICK))
				|| !craftMetalToolStep(level, paidStock, paidInventory, Items.STONE_PICKAXE, PlanStoneSupply::usableMetalPickaxe)) return false;
		}
		applyToolTransaction(stock, paidStock);
		applyToolTransaction(inventory, paidInventory);
		return true;
	}

	private static boolean craftMetalToolStep(ServerLevel level, Container stock, Container inventory, Item item,
			java.util.function.Predicate<ItemStack> usable) {
		SimpleContainer available = copy(new CompoundContainer(inventory, stock));
		for (int slot = 0; slot < available.getContainerSize(); slot++) {
			if (BuildHaul.isMarkedCargo(available.getItem(slot))) available.setItem(slot, ItemStack.EMPTY);
		}
		for (var holder : RecipeIndex.producing(item)) {
			CraftingRecipe recipe = holder.value();
			CraftingInput input = RecipeCrafting.inputFor(recipe, available, level);
			if (input == null || !recipe.matches(input, level)) continue;
			ItemStack result = recipe.assemble(input);
			if (!result.is(item) || !usable.test(result) || (item != Items.STICK && result.getCount() != 1)) continue;
			SimpleContainer stockPreview = copy(stock), inventoryPreview = copy(inventory);
			boolean paid = true;
			for (ItemStack cost : costs(input)) {
				java.util.function.Predicate<ItemStack> match = stack -> !BuildHaul.isMarkedCargo(stack)
					&& ItemStack.isSameItemSameComponents(stack, cost);
				int fromStock = cost.getCount() - JobUtil.take(inventoryPreview, match, cost.getCount());
				if (fromStock > 0 && JobUtil.take(stockPreview, match, fromStock) != fromStock) {
					paid = false;
					break;
				}
			}
			List<ItemStack> output = new ArrayList<>(recipe.getRemainingItems(input));
			output.add(result);
			for (ItemStack stack : output) {
				if (paid && !stack.isEmpty() && !HopperBlockEntity.addItem(null, inventoryPreview, stack.copy(), null).isEmpty()) paid = false;
			}
			if (!paid) continue;
			applyToolTransaction(stock, stockPreview);
			applyToolTransaction(inventory, inventoryPreview);
			return true;
		}
		return false;
	}

	private static void applyToolTransaction(Container target, Container updated) {
		for (int slot = 0; slot < target.getContainerSize(); slot++) {
			if (!ItemStack.matches(target.getItem(slot), updated.getItem(slot))) target.setItem(slot, updated.getItem(slot).copy());
		}
		target.setChanged();
	}

	/** Public-stock shovel crafting is retried only when its ingredients changed (same idea as {@link #PICKAXE_CRAFT_PROBES}). */
	private static final java.util.Map<Long, PickaxeCraftProbe> SHOVEL_CRAFT_PROBES = new java.util.HashMap<>();

	/**
	 * A resident who has to level natural earth for a house lot needs a real shovel in his own inventory. Shovels only ever came out
	 * of the toolshed, which no natural village had finished: a house plan then waited on "wartet auf eine Schaufel" for the rest of
	 * the run (natural run, seed 4242: the first house stayed at step 0 from tick 24,200 to the end at 303,000). Like the plan
	 * pickaxe, he now takes a stored shovel from the toolshed when there is one and otherwise crafts a plain wooden or stone shovel
	 * from real public stock (planks or cobblestone plus sticks). Returns true while busy fetching or crafting.
	 */
	public static boolean supplyPlanShovel(Ctx c, Container stock) {
		return supplyPlanShovel(c, stock, null, null);
	}

	/** Only the ordinary WAITING_FOR_TOOL branch can bind a fresh exact pickup to a live plan. */
	public static boolean supplyPlanShovel(Ctx c, Container stock, BlockPos origin, BlockPos obstacle) {
		if (c == null || c.village() == null || stock == null || hasShovel(c)) return false;
		var intent = origin == null ? null : shovelIntent(c, origin, obstacle);
		if (!BuildHaul.carrying(c.v()) && fetchStoredShovel(c, intent, false)) return true;
		long bell = c.village().bell().asLong();
		long signature = pickaxeIngredientSignature(stock, c.v().getInventory());
		// In the log-only bootstrap path, additions/removals to carried stock invalidate the negative recipe probe.
		signature = 31L * signature + JobState.fingerprint(c.v().getInventory());
		PickaxeCraftProbe cached = SHOVEL_CRAFT_PROBES.get(bell);
		if (cached != null && cached.signature() == signature && c.now() < cached.validUntil() && !cached.craftable()) return false;
		boolean crafted = craftPlanShovel(c.level(), stock, c.v().getInventory());
		SHOVEL_CRAFT_PROBES.put(bell, new PickaxeCraftProbe(signature, c.now() + PICKAXE_PROBE_TTL, crafted));
		if (!crafted) return false;
		c.st().cooldownUntil = c.now() + 80;
		c.mem().jobsDone++;
		for (int slot = 0; slot < c.v().getInventory().getContainerSize(); slot++) {
			ItemStack held = c.v().getInventory().getItem(slot);
			if (held.is(ItemTags.SHOVELS)) {
				c.setActivity("fertigt eine Schaufel aus Dorfmaterial für den Hausbauplatz");
				Anim.hold(c, held.getItem());
				return true;
			}
		}
		c.setActivity("fertigt Holzteile für die Schaufel am Hausbauplatz");
		return true;
	}

	private static boolean usableTool(ItemStack stack) {
		return !stack.isEmpty() && (!stack.isDamageableItem() || stack.getDamageValue() < stack.getMaxDamage());
	}

	/** Counts sticks, planks, and cobblestone in village stock plus the worker inventory — the pickaxe chain's real inputs. */
	private static long pickaxeIngredientSignature(final Container stock, final Container inventory) {
		Container available = new CompoundContainer(inventory, stock);
		long signature = 17L;
		signature = signature * 31L + JobUtil.count(available, stack -> stack.is(Items.STICK));
		signature = signature * 31L + JobUtil.count(available, stack -> stack.is(ItemTags.PLANKS));
		signature = signature * 31L + JobUtil.count(available, stack -> stack.is(Items.COBBLESTONE));
		return signature;
	}

	/** A real loaded wooden/stone pickaxe recipe, paid from the worker's carried items and public village stock. */
	static boolean craftPlanPickaxe(ServerLevel level, Container stock, Container inventory) {
		return craftPlanTool(level, stock, inventory, ItemTags.PICKAXES, Items.WOODEN_PICKAXE, Items.STONE_PICKAXE);
	}

	/** A real loaded wooden/stone shovel recipe, paid from the worker's carried items and public village stock. */
	static boolean craftPlanShovel(ServerLevel level, Container stock, Container inventory) {
		if (craftPlanTool(level, stock, inventory, ItemTags.SHOVELS, Items.WOODEN_SHOVEL, Items.STONE_SHOVEL)) return true;
		if (level == null || stock == null || inventory == null) return false;
		Container available = new CompoundContainer(inventory, stock);
		int planks = JobUtil.count(available, s -> s.is(ItemTags.PLANKS) && !BuildHaul.isMarkedCargo(s));
		int sticks = JobUtil.count(available, s -> s.is(Items.STICK) && !BuildHaul.isMarkedCargo(s));
		// A single carried log can bootstrap the plank-and-stick chain. Do not spend public or already marked freight.
		if (planks >= (sticks >= 2 ? 1 : 3)) return false;
		var outputs = net.minecraft.world.item.crafting.Ingredient.of(net.minecraft.core.registries.BuiltInRegistries.ITEM.getOrThrow(ItemTags.PLANKS));
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			ItemStack log = inventory.getItem(slot);
			if (log.isEmpty() || !log.is(ItemTags.LOGS) || BuildHaul.isMarkedCargo(log)) continue;
			CraftingInput grid = CraftingInput.of(1, 1, List.of(log.copyWithCount(1)));
			for (var holder : RecipeIndex.producing(outputs)) {
				CraftingRecipe recipe = holder.value();
				if (!recipe.matches(grid, level)) continue;
				ItemStack output = recipe.assemble(grid);
				if (!output.is(ItemTags.PLANKS) || output.getCount() < 3) continue;
				if (RecipeCrafting.commit(inventory, grid, output, recipe.getRemainingItems(grid))) return true;
			}
		}
		return false;
	}

	private static boolean craftPlanTool(ServerLevel level, Container stock, Container inventory,
			net.minecraft.tags.TagKey<Item> family, Item wooden, Item stone) {
		if (level == null || stock == null || inventory == null) return false;
		SimpleContainer available = copy(new CompoundContainer(inventory, stock));
		for (int slot = 0; slot < available.getContainerSize(); slot++) {
			if (BuildHaul.isMarkedCargo(available.getItem(slot))) available.setItem(slot, ItemStack.EMPTY);
		}
		// Last resort: no sticks anywhere but planks in stock -> craft sticks first, the tool follows on the next call.
		boolean noSticks = JobUtil.count(available, stack -> stack.is(Items.STICK)) < 2;
		for (Item target : noSticks ? new Item[] {wooden, stone, Items.STICK}
				: new Item[] {wooden, stone}) {
			boolean stickStep = target == Items.STICK;
			for (var holder : RecipeIndex.producing(target)) {
				CraftingRecipe recipe = holder.value();
				CraftingInput input = RecipeCrafting.inputFor(recipe, available, level);
				if (input == null) continue;
				ItemStack output = recipe.assemble(input);
				if (!output.is(target)) continue;
				if (!stickStep && (!output.is(family) || output.getCount() != 1 || !output.isDamageableItem())) continue;
				List<ItemStack> costs = costs(input);
				List<ItemStack> missing = missing(inventory, costs);
				SimpleContainer preview = copy(inventory);
				boolean fits = true;
				for (ItemStack ingredient : missing) {
					if (JobUtil.count(stock, stack -> ItemStack.isSameItemSameComponents(stack, ingredient)) < ingredient.getCount()
						|| !HopperBlockEntity.addItem(null, preview, ingredient.copy(), null).isEmpty()) {
						fits = false;
						break;
					}
				}
				List<ItemStack> remainders = recipe.getRemainingItems(input);
				if (!fits || !RecipeCrafting.commit(preview, input, output, remainders)) continue;

				for (ItemStack ingredient : missing) {
					int taken = JobUtil.take(stock,
						stack -> ItemStack.isSameItemSameComponents(stack, ingredient), ingredient.getCount());
					if (taken > 0) {
						ItemStack left = HopperBlockEntity.addItem(null, inventory,
							ingredient.copyWithCount(taken), null);
						if (!left.isEmpty()) HopperBlockEntity.addItem(null, stock, left, null);
					}
					if (taken != ingredient.getCount()) return false;
				}
				int sticksBefore = JobUtil.count(inventory, stack -> stack.is(Items.STICK));
				boolean crafted = RecipeCrafting.commit(inventory, input, output, remainders);
				if (crafted && stickStep) {
					// Sticks are public village stock, so whichever worker comes next can finish the tool.
					// Only the sticks just crafted move; the worker's own sticks stay in the inventory.
					int crafted0 = Math.max(0, JobUtil.count(inventory, stack -> stack.is(Items.STICK)) - sticksBefore);
					int made = crafted0 == 0 ? 0 : JobUtil.take(inventory, stack -> stack.is(Items.STICK), crafted0);
					if (made > 0) {
						ItemStack left = HopperBlockEntity.addItem(null, stock, new ItemStack(Items.STICK, made), null);
						if (!left.isEmpty()) HopperBlockEntity.addItem(null, inventory, left, null);
					}
				}
				return crafted;
			}
		}
		return false;
	}

	/** Do not create a new fetch or craft here: the saved site has not been reached this dispatch. */
	public static boolean resumePlanShovel(Ctx c, BlockPos origin) {
		var fetch = SHOVEL_FETCHES.get(c.v());
		if (fetch == null || fetch.intent == null || !fetch.intent.origin().equals(origin)) return false;
		var intent = shovelIntent(c, origin, fetch.intent.obstacle());
		if (intent == null || !fetch.intent.matches(intent) || hasShovel(c)) {
			SHOVEL_FETCHES.remove(c.v());
			return false;
		}
		if (BuildHaul.carrying(c.v())) return false; // do not invert an already paid reserved delivery
		return fetchStoredShovel(c, intent, true);
	}

	private static boolean hasShovel(Ctx c) {
		return JobUtil.count(c.v().getInventory(), PlanStoneSupply::shovel) > 0;
	}

	private record ShovelIntent(BlockPos origin, String type, int dir, int variant, BlockPos obstacle, BlockState state,
			ConstructionSite construction, List<ZonePolicy.Zone> zones) {
		boolean matches(ShovelIntent other) {
			return other != null && construction == other.construction && equals(other);
		}
	}

	private static ShovelIntent shovelIntent(Ctx c, BlockPos origin, BlockPos obstacle) {
		var ref = c.village();
		if (ref == null || obstacle == null || !LoadedColumns.ready(c.level(), ref.bell())
			|| c.level().getBlockEntity(ref.bell()) != ref.bellEntity()
			|| !LoadedColumns.ready(c.level(), origin) || !LoadedColumns.ready(c.level(), obstacle)
			|| ZonePolicy.blocksWork(ref, obstacle)) return null;
		var d = ref.data();
		if (!(Blueprints.HOUSE.equals(d.planType) || Blueprints.SCHOOL.equals(d.planType)
			|| Blueprints.STORAGE.equals(d.planType) || Blueprints.special(d.planType))) return null;
		if (d.planStep != 0 || !d.planOrigin.filter(origin::equals).isPresent()
			|| !d.planBuilder().filter(c.v().getUUID()::equals).isPresent()) return null;
		var project = d.buildProject(origin).orElse(null);
		if (project == null || !project.active() || project.repair() || project.step() != 0
			|| !project.type().equals(d.planType) || project.variant() != d.planVariant || project.dir() != d.planDir
			|| !project.owner().filter(c.v().getUUID()::equals).isPresent()) return null;
		var construction = project.construction().orElse(null);
		// Changing/recreating the construction record, a zone edit, or a changed obstacle requires the normal
		// on-site preflight again. These guards do not repeat the expensive clearance/footprint scan en route.
		if (construction == null) return null;
		return new ShovelIntent(origin.immutable(), d.planType, d.planDir, d.planVariant, obstacle.immutable(),
			c.level().getBlockState(obstacle), construction,
			List.copyOf(ref.bellEntity().getAttachedOrElse(VillagerPlus.ZONES, List.of())));
	}

	/** An explicitly aborted origin cannot later resume even if the same geometry is planned anew. */
	public static void forgetPlanShovel(VillageRef ref, BlockPos origin) {
		SHOVEL_FETCHES.entrySet().removeIf(entry -> {
			var fetch = entry.getValue();
			var worker = entry.getKey();
			return worker != null && worker.level() == ref.bellEntity().getLevel() && fetch.intent != null
				&& fetch.bell.equals(ref.bell()) && fetch.intent.origin().equals(origin);
		});
	}

	// A lease belongs to this resident instance and exact public toolshed; never hold a borrowed Container across ticks.
	private static final long SHOVEL_NO_ROUTE_RETRY = 160L;
	private static final long SHOVEL_NO_PROGRESS = 160L;
	private static final double SHOVEL_REACH = 3.0;
	private static final Map<Villager, ShovelFetch> SHOVEL_FETCHES = new WeakHashMap<>();

	private static final class ShovelFetch {
		final BlockPos bell, toolshed, chest, stand;
		final WeakReference<BlockEntity> entity;
		final int slot;
		ShovelIntent intent;
		long progressAt, retryAt;
		double nearest;
		final java.util.Set<Long> visited = new java.util.HashSet<>();
		ShovelFetch(BlockPos bell, BlockPos toolshed, BlockPos chest, BlockPos stand, BlockEntity entity, int slot,
				long now, double nearest) {
			this.bell=bell; this.toolshed=toolshed; this.chest=chest; this.stand=stand; this.entity=new WeakReference<>(entity); this.slot=slot;
			this.progressAt=now; this.nearest=nearest;
		}
	}

	private static boolean shovel(ItemStack stack) {
		return stack.is(ItemTags.SHOVELS) && usableTool(stack);
	}

	private static boolean fetchStoredShovel(Ctx c, ShovelIntent intent, boolean resumeOnly) {
		var level=c.level();
		var ref=c.village();
		BlockPos toolshed=Specials.get(ref, Blueprints.TOOLSHED);
		var fetch=SHOVEL_FETCHES.get(c.v());
		if (toolshed==null || !LoadedColumns.ready(level, toolshed)) {
			SHOVEL_FETCHES.remove(c.v());
			return false;
		}
		if (fetch != null && (!fetch.bell.equals(ref.bell()) || !fetch.toolshed.equals(toolshed))) {
			SHOVEL_FETCHES.remove(c.v());
			fetch=null;
		}
		if (fetch != null && fetch.chest != null && (fetch.intent == null ? intent != null : !fetch.intent.matches(intent))) {
			SHOVEL_FETCHES.remove(c.v());
			fetch = null;
		}
		if (fetch != null && fetch.chest == null) {
			if (resumeOnly || c.now() < fetch.retryAt) return false;
			fetch=null;
		}
		if (fetch == null) {
			if (resumeOnly) return false;
			fetch=selectStoredShovel(c, toolshed);
			if (fetch == null) return failShovelFetch(c, toolshed, null);
			fetch.intent = intent;
			SHOVEL_FETCHES.put(c.v(), fetch);
		}
		var chest=fetch.chest;
		Container stock=Lager.publicStorageContainerAt(level, chest);
		if (stock==null || level.getBlockEntity(chest)!=fetch.entity.get() || fetch.slot>=stock.getContainerSize()
			|| !shovel(stock.getItem(fetch.slot)) || !shovelStand(c, chest, fetch.stand)) {
			return failShovelFetch(c, toolshed, fetch);
		}
		var inv=c.v().getInventory();
		if (canReachShovel(c, chest, c.v().position(), c.v().getEyePosition()) && shovelStand(c, chest, c.v().blockPosition())) {
			// Revalidation above uses the actual canonical nonprivate chest and slot, including both halves.
			ItemStack available=stock.getItem(fetch.slot);
			SimpleContainer preview=copy(inv);
			if (!HopperBlockEntity.addItem(null, preview, available.copyWithCount(1), null).isEmpty()) {
				return failShovelFetch(c, toolshed, fetch);
			}
			ItemStack paid=stock.removeItem(fetch.slot, 1);
			if (paid.isEmpty()) return failShovelFetch(c, toolshed, fetch);
			ItemStack left=HopperBlockEntity.addItem(null, inv, paid, null);
			if (!left.isEmpty()) {
				HopperBlockEntity.addItem(null, stock, left, null);
				stock.setChanged();
				return failShovelFetch(c, toolshed, fetch);
			}
			stock.setChanged();
			SHOVEL_FETCHES.remove(c.v());
			c.st().cooldownUntil=c.now()+40;
			c.mem().jobsDone++;
			Anim.hold(c, paid.getItem());
			c.setActivity("holt eine Schaufel aus der Werkzeugkammer für den Hausbauplatz");
			return true;
		}
		double distance=c.v().position().distanceTo(Vec3.atBottomCenterOf(fetch.stand));
		BlockPos feet=c.v().blockPosition();
		// New cells count as progress on a real detour; revisiting the same two cells cannot hold the job forever.
		if (distance < fetch.nearest-.4 || fetch.visited.size()<128 && fetch.visited.add(feet.asLong())) {
			fetch.nearest=Math.min(fetch.nearest,distance);
			fetch.progressAt=c.now();
		}
		if (c.now()-fetch.progressAt>=SHOVEL_NO_PROGRESS) return failShovelFetch(c, toolshed, fetch);
		c.setActivity("holt eine Schaufel aus der Werkzeugkammer für den Hausbauplatz");
		// In the final cell vanilla may finish the walk just outside strict chest reach.
		// Only nudge naturally inside this already verified safe stand; the payment check remains exact.
		if (feet.equals(fetch.stand) && distance > .04 && distance <= .4 && c.v().onGround()) {
			var center = Vec3.atBottomCenterOf(fetch.stand);
			var space = c.v().getBoundingBox().move(center.subtract(c.v().position())).inflate(.05);
			if (c.level().getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, space,
					other -> other.isAlive() && other != c.v()).isEmpty()) {
				c.v().getMoveControl().setWantedPosition(center.x, center.y, center.z, .4);
			}
			return true;
		}
		JobUtil.approachShared(c, fetch.stand, .4);
		var brain=c.v().getBrain();
		var walk=brain.getMemory(MemoryModuleType.WALK_TARGET);
		if (walk.isPresent() && fetch.stand.equals(walk.get().getTarget().currentBlockPosition())) {
			brain.setMemory(MemoryModuleType.WALK_TARGET,new WalkTarget(fetch.stand,walk.get().getSpeedModifier(),0));
		}
		return true;
	}

	private static boolean failShovelFetch(Ctx c, BlockPos toolshed, ShovelFetch fetch) {
		if (fetch!=null && fetch.stand.equals(c.st().target)) {
			var brain=c.v().getBrain();
			var walk=brain.getMemory(MemoryModuleType.WALK_TARGET);
			if (walk.isPresent() && fetch.stand.equals(walk.get().getTarget().currentBlockPosition())) {
				brain.eraseMemory(MemoryModuleType.WALK_TARGET);
				c.v().getNavigation().stop();
			}
			c.st().clearTarget();
		}
		var noRoute=new ShovelFetch(c.village().bell(),toolshed,null,null,null,-1,c.now(),0);
		noRoute.retryAt=c.now()+SHOVEL_NO_ROUTE_RETRY;
		SHOVEL_FETCHES.put(c.v(),noRoute);
		return false; // allow the unchanged paid recipe path now
	}

	private static ShovelFetch selectStoredShovel(Ctx c, BlockPos toolshed) {
		for (var depot:Specials.locatedContainers(c.level(),c.village(),Blueprints.TOOLSHED)) {
			var chest=depot.pos();
			for (int slot=0;slot<depot.container().getContainerSize();slot++) {
				if (!shovel(depot.container().getItem(slot))) continue;
				var candidates=new LinkedHashSet<BlockPos>();
				BlockPos feet=c.v().blockPosition();
				if (shovelStand(c,chest,feet)) candidates.add(feet);
				for (int dy=-1;dy<=1;dy++) for(int dx=-2;dx<=2;dx++) for(int dz=-2;dz<=2;dz++) {
					BlockPos stand=chest.offset(dx,dy,dz);
					if (shovelStand(c,chest,stand)) candidates.add(stand);
				}
				BlockPos stand=null;
				if (candidates.contains(feet) && canReachShovel(c,chest,c.v().position(),c.v().getEyePosition())) {
					stand=feet;
				} else if (!candidates.isEmpty()) {
					var path=Builder.workPathToStands(c,chest,candidates);
					if (path!=null && path.canReach() && path.getEndNode()!=null && candidates.contains(path.getTarget())
						&& path.getTarget().equals(path.getEndNode().asBlockPos()) && shovelPathLoaded(c.level(),path)) {
						stand=path.getTarget();
						JobUtil.cacheReachableRoute(c,stand,path);
					}
				}
				// The old behavior inspected only the first stocked slot; keep the same bounded search scope.
				if (stand==null) return null;
				var result=new ShovelFetch(c.village().bell(),toolshed,chest,stand,c.level().getBlockEntity(chest),slot,
					c.now(),c.v().position().distanceTo(Vec3.atBottomCenterOf(stand)));
				result.visited.add(feet.asLong());
				return result;
			}
		}
		return null;
	}

	private static boolean shovelPathLoaded(ServerLevel level, net.minecraft.world.level.pathfinder.Path path) {
		for (int i=0;i<path.getNodeCount();i++) if (!LoadedColumns.ready(level,path.getNodePos(i))) return false;
		return true;
	}

	private static boolean shovelStand(Ctx c, BlockPos chest, BlockPos feet) {
		var level=c.level();
		var body=LoadedColumns.state(level,feet);
		var head=LoadedColumns.state(level,feet.above());
		var floor=LoadedColumns.state(level,feet.below());
		if (body==null || head==null || floor==null || !body.getFluidState().isEmpty()
			|| !head.getFluidState().isEmpty() || !floor.getFluidState().isEmpty()
			|| !body.getCollisionShape(level,feet).isEmpty() || !head.getCollisionShape(level,feet.above()).isEmpty()
			|| !(floor.isFaceSturdy(level,feet.below(),Direction.UP) || floor.is(Blocks.DIRT_PATH))) return false;
		Vec3 pos=Vec3.atBottomCenterOf(feet);
		return canReachShovel(c,chest,pos,pos.add(0,c.v().getEyeHeight(),0));
	}

	private static boolean canReachShovel(Ctx c, BlockPos chest, Vec3 feet, Vec3 eyes) {
		if (feet.distanceToSqr(Vec3.atBottomCenterOf(chest))>SHOVEL_REACH*SHOVEL_REACH) return false;
		BlockPos eye=BlockPos.containing(eyes);
		if (!LoadedColumns.readyRectangle(c.level(), eye.getX(),eye.getZ(),chest.getX(),chest.getZ())) return false;
		var hit=c.level().clip(new ClipContext(eyes,Vec3.atCenterOf(chest),ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,c.v()));
		return hit.getType()==HitResult.Type.BLOCK && hit.getBlockPos().equals(chest);
	}

	private record StoredTool(Container container, int slot, BlockPos origin) { }

	private static StoredTool storedTool(ServerLevel level, VillageRef ref) {
		return storedTool(level, ref, PlanStoneSupply::usablePickaxe);
	}

	private static StoredTool storedTool(ServerLevel level, VillageRef ref, java.util.function.Predicate<ItemStack> wanted) {
		BlockPos origin = Specials.get(ref, Blueprints.TOOLSHED);
		if (origin == null || !de.villagerplus.world.LoadedColumns.ready(level, origin)) return null;
		for (Container container : Specials.containers(level, ref, Blueprints.TOOLSHED)) {
			for (int slot = 0; slot < container.getContainerSize(); slot++) {
				if (wanted.test(container.getItem(slot))) return new StoredTool(container, slot, origin);
			}
		}
		return null;
	}

	private static boolean usablePickaxe(ItemStack stack) {
		return !stack.isEmpty() && stack.is(ItemTags.PICKAXES)
			&& (!stack.isDamageableItem() || stack.getDamageValue() < stack.getMaxDamage());
	}

	private static List<ItemStack> costs(CraftingInput input) {
		List<ItemStack> costs = new ArrayList<>();
		for (int slot = 0; slot < input.size(); slot++) {
			ItemStack ingredient = input.getItem(slot);
			if (ingredient.isEmpty()) continue;
			ItemStack matching = costs.stream()
				.filter(existing -> ItemStack.isSameItemSameComponents(existing, ingredient)).findFirst().orElse(null);
			if (matching == null) costs.add(ingredient.copyWithCount(1));
			else matching.grow(1);
		}
		return costs;
	}

	private static List<ItemStack> missing(Container inventory, List<ItemStack> costs) {
		List<ItemStack> missing = new ArrayList<>();
		for (ItemStack cost : costs) {
			int amount = cost.getCount() - JobUtil.count(inventory,
				stack -> ItemStack.isSameItemSameComponents(stack, cost));
			if (amount > 0) missing.add(cost.copyWithCount(amount));
		}
		return missing;
	}

	private static SimpleContainer copy(Container source) {
		SimpleContainer copy = new SimpleContainer(source.getContainerSize());
		for (int slot = 0; slot < source.getContainerSize(); slot++) copy.setItem(slot, source.getItem(slot).copy());
		return copy;
	}

	/** Whether an unmet stone-family plan output still needs one or more conversion stages. */
	public static boolean needsFurnace(ServerLevel level, VillageData data, Container stock) {
		if (!data.hasPlan() || stock == null) return false;
		boolean stone = plannedCount(level, data, stock, Items.STONE) < wanted(data, Items.STONE);
		boolean bricks = count(stock, Items.STONE_BRICKS) < wanted(data, Items.STONE_BRICKS);
		boolean cracked = plannedCount(level, data, stock, Items.CRACKED_STONE_BRICKS) < wanted(data, Items.CRACKED_STONE_BRICKS);
		if (!stone && !bricks && !cracked) return false;
		return supports(level, bricks || cracked, cracked);
	}

	/**
	 * Crafts one real loaded stone-brick batch. Separately requested stone remains reserved, and the recipe's actual
	 * remainders and output must fit the same real depot transaction before anything is consumed.
	 */
	static boolean craftRequestedBricks(ServerLevel level, VillageData data, Container stock, boolean commit) {
		if (!data.hasPlan() || stock == null || count(stock, Items.STONE_BRICKS) >= brickTarget(data, stock)
		|| count(stock, Items.STONE) - wanted(data, Items.STONE)
			- claimedOutput(level, data, Items.STONE) < 4) return false;
		for (var holder : RecipeIndex.producing(Items.STONE_BRICKS)) {
			CraftingRecipe recipe = holder.value();
			var input = RecipeCrafting.inputFor(recipe, stock, level);
			if (input == null || input.size() != 4) continue;
			boolean onlyStone = true;
			for (int i = 0; i < input.size(); i++) if (!input.getItem(i).is(Items.STONE)) onlyStone = false;
			ItemStack output = recipe.assemble(input);
			if (!onlyStone || !output.is(Items.STONE_BRICKS) || output.getCount() != 4) continue;
			if (!commit) return true;
			return RecipeCrafting.commit(stock, input, output, recipe.getRemainingItems(input));
		}
		return false;
	}

	static boolean planNeedsSmelting(ServerLevel level, VillageData data, Container stock, Item input, Item output) {
		if (!data.hasPlan() || stock == null || input == null || output == null) return false;
		if (input == Items.COBBLESTONE && output == Items.STONE) {
			return plannedCount(level, data, stock, Items.STONE) < stoneTarget(data, stock)
				&& count(stock, Items.COBBLESTONE) > wanted(data, Items.COBBLESTONE)
				&& supports(level, stoneTarget(data, stock) > wanted(data, Items.STONE), wanted(data, Items.CRACKED_STONE_BRICKS) > 0);
		}
		if (input == Items.STONE_BRICKS && output == Items.CRACKED_STONE_BRICKS) {
			return plannedCount(level, data, stock, Items.CRACKED_STONE_BRICKS) < wanted(data, Items.CRACKED_STONE_BRICKS)
				&& count(stock, Items.STONE_BRICKS) > wanted(data, Items.STONE_BRICKS)
				&& supports(level, true, true);
		}
		return false;
	}

	/** Checks that every step uses the server's currently loaded recipe registry. */
	static boolean supports(ServerLevel level, boolean needsBricks, boolean needsCracked) {
		long bucket = level.getGameTime() / SUPPORTS_CACHE_TTL;
		SupportsCacheEntry cached = supportsCache;
		if (cached != null && cached.dimension() == level.dimension() && cached.timeBucket() == bucket
			&& cached.needsBricks() == needsBricks && cached.needsCracked() == needsCracked) {
			return cached.supported();
		}
		boolean supported = computeSupports(level, needsBricks, needsCracked);
		supportsCache = new SupportsCacheEntry(level.dimension(), bucket, needsBricks, needsCracked, supported);
		return supported;
	}

	private static boolean computeSupports(ServerLevel level, boolean needsBricks, boolean needsCracked) {
		var stoneRecipe = SmithSmelting.matchingRecipeForCheck(level, new ItemStack(Items.COBBLESTONE));
		if (stoneRecipe == null) return false;
		ItemStack stoneResult = stoneRecipe.assemble(new SingleRecipeInput(new ItemStack(Items.COBBLESTONE)));
		if (!stoneResult.is(Items.STONE) || stoneResult.getCount() != 1) return false;
		if (needsBricks) {
			SimpleContainer input = new SimpleContainer(4);
			for (int i = 0; i < 4; i++) input.setItem(i, new ItemStack(Items.STONE));
			boolean found = false;
			for (var holder : RecipeIndex.producing(Items.STONE_BRICKS)) {
				CraftingRecipe recipe = holder.value();
				var grid = RecipeCrafting.inputFor(recipe, input, level);
				if (grid == null || grid.size() != 4) continue;
				ItemStack result = recipe.assemble(grid);
				if (result.is(Items.STONE_BRICKS) && result.getCount() == 4) { found = true; break; }
			}
			if (!found) return false;
		}
		if (needsCracked) {
			var recipe = SmithSmelting.matchingRecipeForCheck(level, new ItemStack(Items.STONE_BRICKS));
			if (recipe == null) return false;
			ItemStack result = recipe.assemble(new SingleRecipeInput(new ItemStack(Items.STONE_BRICKS)));
			if (!result.is(Items.CRACKED_STONE_BRICKS) || result.getCount() != 1) return false;
		}
		return true;
	}

	/** One brick recipe worth of real inputs; respect both the current reserve and live claimed output. */
	static int planStoneBatchLimit(ServerLevel level, VillageData data, Container stock) {
		int missing = Math.max(0, stoneTarget(data, stock) - plannedCount(level, data, stock, Items.STONE));
		return Math.min(4, Math.min(missing, availableCobble(data, stock)));
	}

	private static int stoneTarget(VillageData data, Container stock) {
		int brickBatches = divideRoundUp(Math.max(0, brickTarget(data, stock) - count(stock, Items.STONE_BRICKS)), 4);
		return saturatingAdd(wanted(data, Items.STONE), brickBatches * 4);
	}

	/** Requested bricks plus one real recipe input for each cracked brick still missing. */
	private static int brickTarget(VillageData data, Container stock) {
		int missingCracked = Math.max(0, wanted(data, Items.CRACKED_STONE_BRICKS) - count(stock, Items.CRACKED_STONE_BRICKS));
		return saturatingAdd(wanted(data, Items.STONE_BRICKS), missingCracked);
	}

	private static int divideRoundUp(int value, int divisor) {
		return value <= 0 ? 0 : 1 + (value - 1) / divisor;
	}

	private static int saturatingAdd(int a, int b) {
		long sum = (long) a + b;
		return (int) Math.min(Integer.MAX_VALUE, sum);
	}

	public static int wanted(VillageData data, Item item) {
		String id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item).toString();
		return wanted(data, id);
	}

	static int wanted(VillageData data, String id) {
		return wantedIn(data.wanted, id);
	}

	static int wantedIn(Iterable<String> rows, String id) {
		int total = 0;
		for (String entry : rows) {
			if (entry == null) continue;
			String[] parts = entry.split("#", 2);
			if (!parts[0].equals(id)) continue;
			try { total = Math.max(total, Math.max(0, parts.length == 2 ? Integer.parseInt(parts[1]) : 1)); }
			catch (NumberFormatException ignored) { }
		}
		return total;
	}

	private static int count(Container container, Item item) {
		return JobUtil.count(container, stack -> stack.is(item));
	}

	/** Counts a still-owned plan batch in the village's marked furnace as already reserved output. */
	private static int plannedCount(ServerLevel level, VillageData data, Container stock, Item item) {
		long total = (long) count(stock, item) + claimedOutput(level, data, item);
		return (int) Math.min(Integer.MAX_VALUE, total);
	}

	private static int claimedOutput(ServerLevel level, VillageData data, Item item) {
		return data == null || !data.hasPlan() ? 0 : physicalClaimedOutput(level, data, item);
	}

	static int physicalClaimedOutput(ServerLevel level, VillageData data, Item item) {
		if (level == null || data == null || data.chest.isEmpty() || item == null) return 0;
		BlockPos depot = data.chest.get();
		int total = 0;
		for (BlockPos pos : BlockPos.betweenClosed(depot.offset(-8, -2, -8), depot.offset(8, 4, 8))) {
			if (!de.villagerplus.world.LoadedColumns.ready(level, pos) || !level.getBlockState(pos).is(net.minecraft.world.level.block.Blocks.FURNACE)
				|| !(level.getBlockEntity(pos) instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace)
				|| !Integer.valueOf(0).equals(furnace.getAttached(de.villagerplus.VillagerPlus.COMMUNAL_FURNACE))) continue;
			ItemStack claim = furnace.getAttached(de.villagerplus.VillagerPlus.SMITH_FURNACE);
			if (claim == null || claim.isEmpty() || !claim.is(item)) continue;
			ItemStack input = furnace.getItem(0);
			ItemStack output = furnace.getItem(2);
			if (!output.isEmpty() && !ItemStack.isSameItemSameComponents(output, claim)) continue;
			long physical = output.getCount();
			if (!input.isEmpty()) {
				var unit = input.copyWithCount(1);
				var recipe = SmithSmelting.matchingRecipe(level, unit, net.minecraft.world.item.crafting.RecipeType.SMELTING);
				if (recipe == null) continue;
				var product = recipe.assemble(new net.minecraft.world.item.crafting.SingleRecipeInput(unit));
				if (!ItemStack.isSameItemSameComponents(product, claim)) continue;
				physical += (long) product.getCount() * input.getCount();
			}
			total = (int) Math.min(Integer.MAX_VALUE, (long) total + Math.min(claim.getCount(), physical));
		}
		return total;
	}
}
