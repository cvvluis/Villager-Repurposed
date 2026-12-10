package de.villagerplus.village;

import de.villagerplus.VillagerPlus;
import de.villagerplus.net.RequestStockPolicy;
import de.villagerplus.net.SetStockPolicy;
import de.villagerplus.net.StockPolicyData;
import de.villagerplus.net.StockPolicyDataV2;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.tags.ItemTags;
import net.fabricmc.fabric.api.tag.convention.v2.ConventionalItemTags;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;

/** Persistent per-item targets for items delivered into a village's communal storage. */
public final class StockPolicy {
	public static final int MAX_TARGET = 4096;
	public static final int MAX_POLICIES = 256;
	public static final int MAX_ROWS = StockPolicyDataV2.MAX_ROWS;
	public static final int UNLIMITED = -1;
	private static final int MAX_ID_LENGTH = 255;
	private static final int EQUIPMENT_REPLACEMENT_DAMAGE_LIMIT_PERCENT = 75;
	private static final List<String> RAW_SMELTING_SUPPLIES = List.of("raw_iron", "raw_copper", "raw_gold");
	private static final List<String> FARMERS_DELIGHT_WOOD_CABINETS = List.of(
		"acacia_cabinet", "bamboo_cabinet", "birch_cabinet", "cherry_cabinet", "crimson_cabinet",
		"dark_oak_cabinet", "jungle_cabinet", "mangrove_cabinet", "oak_cabinet", "pale_oak_cabinet",
		"spruce_cabinet", "warped_cabinet");
	private static final List<String> OPTIONAL_MATERIAL_TARGET_IDS = FARMERS_DELIGHT_WOOD_CABINETS.stream()
		.map(path -> "farmersdelight:" + path).toList();
	private static final List<Item> TARGETABLE_ITEMS = List.of(
		Items.BREAD, Items.CARROT, Items.POTATO, Items.WHEAT, Items.WHEAT_SEEDS, Items.BEETROOT,
		Items.APPLE, Items.BAKED_POTATO, Items.HAY_BLOCK, Items.EGG,
		Items.OAK_LOG, Items.SPRUCE_LOG, Items.OAK_PLANKS, Items.COBBLESTONE, Items.STONE, Items.GLASS,
		Items.BRICKS, Items.IRON_INGOT, Items.COPPER_INGOT, Items.COAL, Items.STICK, Items.RAIL,
		Items.BUCKET, Items.BOWL, Items.GLASS_BOTTLE,
		Items.WOODEN_PICKAXE, Items.STONE_PICKAXE, Items.IRON_PICKAXE, Items.IRON_AXE, Items.IRON_SHOVEL,
		Items.IRON_HOE, Items.SHEARS, Items.SHIELD, Items.BOW, Items.CROSSBOW,
		Items.GOLDEN_HOE, Items.DIAMOND_HOE, Items.NETHERITE_HOE);
	private StockPolicy() { }

	public enum Category {
		FOOD("food"), MATERIAL("material"), TOOLS("tools"), OTHER("other");
		private final String key;
		Category(String key) { this.key = key; }
		public String key() { return key; }
	}

	public static void register() {
		PayloadTypeRegistry.serverboundPlay().register(RequestStockPolicy.TYPE, RequestStockPolicy.CODEC);
		PayloadTypeRegistry.serverboundPlay().register(SetStockPolicy.TYPE, SetStockPolicy.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(StockPolicyData.TYPE, StockPolicyData.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(StockPolicyDataV2.TYPE, StockPolicyDataV2.CODEC);
		ServerPlayNetworking.registerGlobalReceiver(RequestStockPolicy.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			if (!(player.level() instanceof ServerLevel level) || !validBoard(player, level, payload.board())) return;
			VillageRef ref = Villages.villageNear(level, payload.board(), 96);
			if (ref != null) sendData(player, level, ref);
		});
		ServerPlayNetworking.registerGlobalReceiver(SetStockPolicy.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			if (!(player.level() instanceof ServerLevel level) || !validBoard(player, level, payload.board())) return;
			VillageRef ref = Villages.villageNear(level, payload.board(), 96);
			if (ref == null || payload.itemId().isEmpty() || payload.itemId().length() > MAX_ID_LENGTH
				|| payload.category().length() > 16 || payload.target() < 0 || payload.target() > MAX_TARGET) return;
			Identifier id = Identifier.tryParse(payload.itemId());
			if (id == null || !id.toString().equals(payload.itemId())) return;
			Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(null);
			if (item == null || item == Items.AIR || !category(item).key().equals(payload.category())) return;
			Map<String, Integer> policies = policies(ref);
			if (payload.clear()) {
				policies.remove(id.toString());
			} else {
				if (!policies.containsKey(id.toString()) && policies.size() >= MAX_POLICIES) return;
				policies.put(id.toString(), payload.target());
			}
			ref.bellEntity().setAttached(VillagerPlus.STOCK_POLICIES, Map.copyOf(policies));
			ref.dirty();
			sendData(player, level, ref);
		});
	}

	private static void sendData(ServerPlayer player, ServerLevel level, VillageRef ref) {
		if (ServerPlayNetworking.canSend(player, StockPolicyDataV2.TYPE)) ServerPlayNetworking.send(player, dataV2(level, ref));
		else ServerPlayNetworking.send(player, data(level, ref));
	}

	private static boolean validBoard(ServerPlayer player, ServerLevel level, net.minecraft.core.BlockPos board) {
		return !player.isSpectator() && player.blockPosition().distSqr(board) <= 24L * 24L
			&& de.villagerplus.world.LoadedColumns.ready(level, board) && level.getBlockState(board).getBlock() instanceof de.villagerplus.block.DorftafelBlock;
	}

	public static Category category(Item item) {
		ItemStack sample = new ItemStack(item);
		// These are reusable worksite parts or paid road-building stock and belong in shared material storage.
		// Finished brick blocks are paid construction stock even though the builder
		// does not use them as its generic local palette fallback.
		// Wheat seeds are a paid input for the starter farm, so keep them in the Builder-accessible public stock.
		// Exact empty containers return from recipes and are reusable supply for fields, meals and brewing.
		// School supplies must enter public storage without declaring these blocks local palette substitutes.
		if (item == Items.PAPER || item == Items.BOOKSHELF || item == Items.LECTERN
			|| item == Items.WHEAT_SEEDS || item == Items.BRICKS || item == Items.SCAFFOLDING || item == Items.CRAFTING_TABLE || item == Items.LANTERN
			|| item == Items.BUCKET || item == Items.BOWL || item == Items.GLASS_BOTTLE || vanillaWorkstationOutput(item)) {
			return Category.MATERIAL;
		}
		if (sample.isDamageableItem() || sample.is(ConventionalItemTags.TOOLS) || sample.is(ConventionalItemTags.ARMORS)
			|| sample.is(ConventionalItemTags.MELEE_WEAPON_TOOLS) || sample.is(ConventionalItemTags.RANGED_WEAPON_TOOLS)) return Category.TOOLS;
		if (de.villagerplus.job.Meals.isFood(sample) || conventionalFood(sample) || foodIngredient(item)) return Category.FOOD;
		if (isRawSmeltingSupply(item)) return Category.OTHER;
		if (sample.is(ItemTags.SIGNS)) return Category.MATERIAL;
		if (item instanceof net.minecraft.world.item.BlockItem blockItem) {
			if (isOreBlock(item)) return Category.OTHER;
			if (item == Items.CHEST || de.villagerplus.build.Supply.obtainable(blockItem.getBlock()) || supportedModdedBuildingBlock(item)) return Category.MATERIAL;
		}
		if (conventionalMaterial(sample)) return Category.MATERIAL;
		String path = BuiltInRegistries.ITEM.getKey(item).getPath();
		return switch (path) {
			// Non-block ingredients used by village construction and vanilla equipment recipes.
			case "stick", "flint", "brick", "nether_brick", "book", "iron_ingot", "iron_nugget",
				"copper_ingot", "copper_nugget", "gold_ingot", "gold_nugget", "coal", "charcoal",
				"redstone", "quartz", "string", "leather", "feather", "tripwire_hook", "rail", "powered_rail", "activator_rail", "detector_rail",
				"minecart", "chest_minecart", "hopper_minecart", "furnace_minecart", "redstone_block", "lever" -> Category.MATERIAL;
			default -> Category.OTHER;
		};
	}

	/** Exact vanilla station results that village jobs craft and then withdraw from the public materials depot. */
	private static boolean vanillaWorkstationOutput(Item item) {
		return item == Items.FURNACE || item == Items.ANVIL || item == Items.BLAST_FURNACE || item == Items.BREWING_STAND;
	}

	/** Raw metal drops stay public for recipe-driven SmithSmelting, but are not building stock. */
	public static boolean isRawSmeltingSupply(Item item) {
		if (item instanceof net.minecraft.world.item.BlockItem) return false;
		Identifier id = BuiltInRegistries.ITEM.getKey(item);
		return id.getNamespace().equals("minecraft") && RAW_SMELTING_SUPPLIES.contains(id.getPath());
	}

	/** Ore blocks and raw-metal storage blocks are not buildable depot stock. */
	private static boolean isOreBlock(Item item) {
		Identifier id = BuiltInRegistries.ITEM.getKey(item);
		String path = id.getPath();
		return path.endsWith("_ore") || path.startsWith("raw_") && path.endsWith("_block");
	}

	/** Exact, recipe-backed mod furniture used as a durable wood building component in the installed pack. */
	private static boolean supportedModdedBuildingBlock(Item item) {
		Identifier id = BuiltInRegistries.ITEM.getKey(item);
		return id.getNamespace().equals("farmersdelight") && FARMERS_DELIGHT_WOOD_CABINETS.contains(id.getPath());
	}

	private static boolean conventionalFood(ItemStack stack) {
		return stack.is(ConventionalItemTags.FOODS) || stack.is(ConventionalItemTags.ANIMAL_FOODS)
			|| stack.is(ConventionalItemTags.FRUIT_FOODS) || stack.is(ConventionalItemTags.VEGETABLE_FOODS)
			|| stack.is(ConventionalItemTags.BERRY_FOODS) || stack.is(ConventionalItemTags.BREAD_FOODS)
			|| stack.is(ConventionalItemTags.COOKIE_FOODS) || stack.is(ConventionalItemTags.RAW_MEAT_FOODS)
			|| stack.is(ConventionalItemTags.COOKED_MEAT_FOODS) || stack.is(ConventionalItemTags.RAW_FISH_FOODS)
			|| stack.is(ConventionalItemTags.COOKED_FISH_FOODS) || stack.is(ConventionalItemTags.SOUP_FOODS)
			|| stack.is(ConventionalItemTags.CANDY_FOODS) || stack.is(ConventionalItemTags.PIE_FOODS)
			|| stack.is(ConventionalItemTags.CROPS) || stack.is(ConventionalItemTags.SEEDS)
			|| stack.is(ConventionalItemTags.EGGS) || stack.is(ConventionalItemTags.MUSHROOMS)
			|| stack.is(ConventionalItemTags.MILK_BUCKETS);
	}

	private static boolean conventionalMaterial(ItemStack stack) {
		return stack.is(ConventionalItemTags.STONES) || stack.is(ConventionalItemTags.COBBLESTONES)
			|| stack.is(ConventionalItemTags.GRAVELS) || stack.is(ConventionalItemTags.BRICKS)
			|| stack.is(ConventionalItemTags.INGOTS) || stack.is(ConventionalItemTags.NUGGETS)
			|| stack.is(ConventionalItemTags.RAW_MATERIALS) || stack.is(ConventionalItemTags.STRINGS)
			|| stack.is(ConventionalItemTags.LEATHERS)
			|| BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath().equals("coal")
			|| BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath().equals("charcoal");
	}

	private static boolean foodIngredient(Item item) {
		String path = BuiltInRegistries.ITEM.getKey(item).getPath();
		return switch (path) {
			case "wheat", "wheat_seeds", "beetroot_seeds", "melon_seeds", "pumpkin_seeds", "cocoa_beans", "sugar",
				"egg", "milk_bucket", "hay_block", "carrot", "potato", "beetroot", "rice", "rice_panicle", "onion",
				"cabbage", "tomato", "lettuce", "radish", "corn", "flour", "cheese", "ink_sac", "bone" -> true;
			default -> path.endsWith("_seeds") || path.endsWith("_seed") || path.endsWith("_crop") || path.endsWith("_fruit")
				|| path.endsWith("_vegetable") || path.endsWith("_berry") || path.endsWith("_berries");
		};
	}

	public static int target(VillageRef ref, Item item) {
		String id = BuiltInRegistries.ITEM.getKey(item).toString();
		Integer target = ref.bellEntity().getAttachedOrElse(VillagerPlus.STOCK_POLICIES, Map.of()).get(id);
		return target != null && target >= 0 && target <= MAX_TARGET ? target : UNLIMITED;
	}

	/** Maximum count of this item the villager can currently deliver to communal storage. */
	public static int deliveryRoom(ServerLevel level, VillageRef ref, Item item) {
		int target = target(ref, item);
		if (target == UNLIMITED) return Integer.MAX_VALUE;
		return Math.max(0, target - serviceableCommunalCount(level, ref, item));
	}

	/** Damaged equipment beyond the replacement threshold does not satisfy a village's usable-stock target. */
	public static boolean isServiceableEquipment(ItemStack stack) {
		if (stack == null || stack.isEmpty() || category(stack.getItem()) != Category.TOOLS) return false;
		return !stack.isDamageableItem()
			|| (long)stack.getDamageValue() * 100L < (long)stack.getMaxDamage() * EQUIPMENT_REPLACEMENT_DAMAGE_LIMIT_PERCENT;
	}

	private static int serviceableCommunalCount(ServerLevel level, VillageRef ref, Item item) {
		long count = 0;
		for (Container box : Balance.storage(level, ref)) {
			if (box == null) continue;
			for (int slot = 0; slot < box.getContainerSize(); slot++) {
				ItemStack stack = box.getItem(slot);
				if (stack.isEmpty() || !stack.is(item)) continue;
				if (category(item) == Category.TOOLS && stack.isDamageableItem() && !isServiceableEquipment(stack)) continue;
				count += stack.getCount();
			}
		}
		return (int)Math.min(Integer.MAX_VALUE, count);
	}

	/** Inserts into a recognized communal store while respecting its remaining per-item allowance. */
	public static ItemStack insert(ServerLevel level, VillageRef ref, Container destination, ItemStack offered) {
		String depot = depotType(level, ref, destination);
		return insertInto(level, ref, depot, destination, offered);
	}

	/** Inserts into a known village depot without relying on container wrapper identity (double chests create fresh wrappers). */
	public static ItemStack insertInto(ServerLevel level, VillageRef ref, String depot, Container destination, ItemStack offered) {
		if (offered.isEmpty()) return offered;
		// Unknown containers are not village depots. Fail closed so a private or foreign target cannot
		// accept goods through the generic hopper path without being counted against the village quota.
		if (depot == null) return offered.copy();
		if (!accepts(depot, offered.getItem())) return offered.copy();
		int allowed = Math.min(offered.getCount(), deliveryRoom(level, ref, offered.getItem()));
		if (allowed <= 0) return offered.copy();
		// Insert in pieces no larger than the item's own stack size: a hand-built oversized stack of an unstackable
		// item (milk bucket x2) was silently truncated by the container and one item vanished.
		int moved = 0;
		int piece = Math.max(1, offered.getMaxStackSize());
		while (moved < allowed) {
			int chunk = Math.min(piece, allowed - moved);
			ItemStack chunkRest = net.minecraft.world.level.block.entity.HopperBlockEntity.addItem(null, destination, offered.copyWithCount(chunk), null);
			moved += chunk - chunkRest.getCount();
			if (!chunkRest.isEmpty()) break;
		}
		return offered.copyWithCount(offered.getCount() - moved);
	}

	/** True only inside {@link #insertFoodBridge}: the registered public material chests then accept food on this controlled path. */
	private static boolean foodBridgeOpen;
	private static final ThreadLocal<Container> PLAYER_CHEST_INPUT = new ThreadLocal<>();

	/** Restricts manual intake to the real chest used by the current server-side menu click. */
	public static void withPlayerChestInput(Container chest, Runnable click) {
		Container previous = PLAYER_CHEST_INPUT.get();
		PLAYER_CHEST_INPUT.set(chest);
		try {
			click.run();
		} finally {
			if (previous == null) PLAYER_CHEST_INPUT.remove();
			else PLAYER_CHEST_INPUT.set(previous);
		}
	}

	/** Food count the public material chests may hold on the pre-granary bridge: about a dozen portions per resident, at least 48. */
	public static int foodBridgeRoom(ServerLevel level, VillageRef ref) {
		int residents = Villages.residents(level, ref, de.villagerplus.Config.VILLAGE_RADIUS, v -> true).size();
		long stored = 0;
		// Only the public material chests count: food in a registered granary must not close the overflow route.
		for (BlockPos pos : Lager.materialChests(level, ref)) {
			Container box = Lager.publicContainerAt(level, pos);
			if (box == null) continue;
			for (int slot = 0; slot < box.getContainerSize(); slot++) {
				ItemStack stack = box.getItem(slot);
				if (!stack.isEmpty() && category(stack.getItem()) == Category.FOOD) stored += stack.getCount();
			}
		}
		return (int) Math.max(0L, Math.max(48L, 12L * residents) - stored);
	}

	/**
	 * Pre-granary food route: a village without a registered granary that has room would otherwise never be able to
	 * store harvested food at all (the material chests refuse it), so the farmers' bread and crops stayed in their pockets while
	 * residents starved. The caller passes an already resolved village chest or lager chest (JobUtil.communalDeliveryChest).
	 * Real stacks only, bounded by {@link #foodBridgeRoom} and the saved
	 * stock policy; hopper insertion and {@link #insertVillage} keep refusing food in material stores.
	 */
	public static ItemStack insertFoodBridge(ServerLevel level, VillageRef ref, Container destination, ItemStack offered) {
		if (offered.isEmpty() || destination == null || category(offered.getItem()) != Category.FOOD) return offered.copy();
		int allowed = Math.min(offered.getCount(), Math.min(deliveryRoom(level, ref, offered.getItem()), foodBridgeRoom(level, ref)));
		if (allowed <= 0) return offered.copy();
		ItemStack moving = offered.copyWithCount(allowed);
		ItemStack insertRemainder;
		boolean previous = foodBridgeOpen;
		foodBridgeOpen = true;
		try {
			insertRemainder = net.minecraft.world.level.block.entity.HopperBlockEntity.addItem(null, destination, moving, null);
		} finally {
			foodBridgeOpen = previous;
		}
		int moved = allowed - insertRemainder.getCount();
		return offered.copyWithCount(offered.getCount() - moved);
	}

	/** Routes a village delivery to its category depot and returns every item that could not be stored. */
	public static ItemStack insertVillage(ServerLevel level, VillageRef ref, ItemStack offered) {
		if (offered.isEmpty()) return offered;
		if (category(offered.getItem()) == Category.OTHER && !isRawSmeltingSupply(offered.getItem())) return offered.copy();
		String special = de.villagerplus.village.Specials.depotType(offered);
		if (special != null) {
			ItemStack rest = offered.copy();
			for (Container depot : Specials.containers(level, ref, special)) {
				if (rest.isEmpty()) break;
				rest = insertInto(level, ref, special, depot, rest);
			}
			// Repair goods are also ordinary public material: a missing or full tool chamber must not strand them.
			if (rest.isEmpty() || category(offered.getItem()) != Category.MATERIAL) return rest;
			return insertPublicMaterial(level, ref, rest);
		}
		return insertPublicMaterial(level, ref, offered.copy());
	}

	private static ItemStack insertPublicMaterial(ServerLevel level, VillageRef ref, ItemStack offered) {
		ItemStack rest = offered;
		Container home = ref.chest(level);
		if (home != null) rest = insertInto(level, ref, de.villagerplus.build.Blueprints.STORAGE, home, rest);
		for (Container lager : Lager.containers(level, ref.data())) {
			if (rest.isEmpty()) break;
			rest = insertInto(level, ref, de.villagerplus.build.Blueprints.STORAGE, lager, rest);
		}
		return rest;
	}

	private static String depotType(ServerLevel level, VillageRef ref, Container destination) {
		for (String type : new String[] {de.villagerplus.build.Blueprints.GRANARY, de.villagerplus.build.Blueprints.TOOLSHED,
			de.villagerplus.build.Blueprints.STATION}) {
			if (Specials.containers(level, ref, type).contains(destination)) return type;
		}
		if (ref.chest(level) == destination || Lager.containers(level, ref.data()).contains(destination)) return de.villagerplus.build.Blueprints.STORAGE;
		return null;
	}

	private static boolean accepts(String depot, Item item) {
		Category category = category(item);
		return switch (depot) {
			case de.villagerplus.build.Blueprints.GRANARY -> category == Category.FOOD
				|| item == Items.BOWL || item == Items.GLASS_BOTTLE; // Kitchen serving supplies also fit in the pantry.
			case de.villagerplus.build.Blueprints.TOOLSHED -> category == Category.TOOLS || Specials.isRepairGood(new ItemStack(item));
			case de.villagerplus.build.Blueprints.STORAGE, de.villagerplus.build.Blueprints.STATION ->
				category == Category.MATERIAL || isRawSmeltingSupply(item);
			default -> true;
		};
	}

	/** Whether a village depot of this blueprint type accepts the item by StockPolicy category. */
	public static boolean depotAccepts(String depot, Item item) {
		return depot != null && item != null && accepts(depot, item);
	}

	/** Whether the public material store's existing delivery filter permits this item type. */
	public static boolean acceptsMaterialStoreItem(Item item) {
		return item != null && accepts(de.villagerplus.build.Blueprints.STORAGE, item);
	}

	/**
	 * Returns whether a direct vanilla inventory insertion must be refused at this position.
	 * Only registered public material chests are filtered; private and unrelated containers keep
	 * their own insertion behavior. Recipe-backed raw smelting inputs remain accepted like they are
	 * through the village delivery router.
	 */
	public static boolean rejectsDirectMaterialStoreInsert(ServerLevel level, BlockPos pos, ItemStack offered) {
		if (level == null || pos == null || offered == null || offered.isEmpty()
			|| acceptsMaterialStoreItem(offered.getItem())) return false;
		if (foodBridgeOpen && category(offered.getItem()) == Category.FOOD) return false;

		return isRegisteredMaterialStore(level, pos) && !isPlayerChestInput(level, pos);
	}

	/** Identifies registered public material storage independently of the current insertion context. */
	public static boolean isRegisteredMaterialStore(ServerLevel level, BlockPos pos) {
		if (!de.villagerplus.world.LoadedColumns.ready(level, pos)) return false;
		BlockState state = level.getBlockState(pos);
		VillageRef ref = publicChestVillage(level, pos, state);
		return ref != null && (matchesCenterChest(ref, pos, state)
			|| matchesRegisteredMaterialStorePosition(pos, state, ref.data().extra.lagerChests));
	}

	private static boolean matchesCenterChest(VillageRef ref, BlockPos pos, BlockState state) {
		BlockPos center = ref.data().chest.orElse(null);
		return center != null && matchesRegisteredMaterialStorePosition(pos, state, List.of(center));
	}

	private static boolean isPlayerChestInput(ServerLevel level, BlockPos pos) {
		Container chest = PLAYER_CHEST_INPUT.get();
		if (chest == null) return false;
		var entity = level.getBlockEntity(pos);
		return chest == entity || chest instanceof CompoundContainer pair
			&& entity instanceof Container half && pair.contains(half);
	}

	/** Resolves only nearby loaded public chests, with both loaded halves checked for ownership. */
	private static VillageRef publicChestVillage(ServerLevel level, BlockPos pos, BlockState state) {
		if (!(state.getBlock() instanceof ChestBlock) || level.getBlockEntity(pos) == null) return null;
		BlockPos connectedHalf = null;
		boolean connectedHalfLoaded = false;
		if (state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
			connectedHalf = pos.relative(ChestBlock.getConnectedDirection(state)).immutable();
			if (de.villagerplus.world.LoadedColumns.ready(level, connectedHalf)) {
				BlockState otherState = level.getBlockState(connectedHalf);
				ChestType type = state.getValue(ChestBlock.TYPE);
				if (!(otherState.getBlock() instanceof ChestBlock)
					|| otherState.getValue(ChestBlock.FACING) != state.getValue(ChestBlock.FACING)
					|| otherState.getValue(ChestBlock.TYPE) == ChestType.SINGLE
					|| otherState.getValue(ChestBlock.TYPE) == type
					|| level.getBlockEntity(connectedHalf) == null) return null;
				connectedHalfLoaded = true;
			}
		}

		// A split-ownership pair is private if either real half that is currently loaded has an owner.
		if (Ownership.ownerAt(level, pos) != null
			|| connectedHalfLoaded && Ownership.ownerAt(level, connectedHalf) != null) return null;

		return Villages.villageNear(level, pos, 256);
	}

	/** Matches a loaded chest half against persistent registrations without inspecting or loading its partner chunk. */
	public static boolean matchesRegisteredMaterialStorePosition(BlockPos pos, BlockState state, List<BlockPos> registered) {
		if (pos == null || state == null || registered == null || !(state.getBlock() instanceof ChestBlock)) return false;

		BlockPos canonical = pos;
		BlockPos connected = null;
		ChestType type = state.getValue(ChestBlock.TYPE);
		if (type != ChestType.SINGLE) {
			connected = pos.relative(ChestBlock.getConnectedDirection(state)).immutable();
			if (type == ChestType.RIGHT) canonical = connected;
		}
		for (BlockPos registeredPos : registered) {
			if (registeredPos != null && (registeredPos.equals(canonical) || registeredPos.equals(pos)
				|| connected != null && registeredPos.equals(connected))) return true;
		}
		return false;
	}

	/** Counts only village-owned shared stores; private shop chests and villager inventory are excluded. */
	public static int communalCount(ServerLevel level, VillageRef ref, Item item) {
		long count = 0;
		for (Container box : Balance.storage(level, ref)) {
			if (box == null) continue;
			for (int slot = 0; slot < box.getContainerSize(); slot++) {
				ItemStack stack = box.getItem(slot);
				if (!stack.isEmpty() && stack.is(item)) count += stack.getCount();
			}
		}
		return (int)Math.min(Integer.MAX_VALUE, count);
	}

	/** Computes delivery room for a worker's distinct carried item types in one communal-storage scan. */
	public static Map<Item, Integer> deliveryRooms(ServerLevel level, VillageRef ref, java.util.Collection<Item> items) {
		Map<String, Integer> saved = sanitized(ref);
		Map<Item, Integer> targets = new java.util.IdentityHashMap<>();
		Map<Item, Integer> counts = new java.util.IdentityHashMap<>();
		for (Item item : items) {
			String id = BuiltInRegistries.ITEM.getKey(item).toString();
			int target = saved.getOrDefault(id, UNLIMITED);
			if (target != UNLIMITED) {
				targets.put(item, target);
				counts.put(item, 0);
			}
		}
		if (!targets.isEmpty()) for (Container box : Balance.storage(level, ref)) {
			if (box == null) continue;
			for (int slot = 0; slot < box.getContainerSize(); slot++) {
				ItemStack stack = box.getItem(slot);
				if (stack.isEmpty() || !targets.containsKey(stack.getItem())) continue;
				Item item = stack.getItem();
				if (category(item) == Category.TOOLS && stack.isDamageableItem() && !isServiceableEquipment(stack)) continue;
				counts.merge(item, stack.getCount(), (a, b) -> (int)Math.min(Integer.MAX_VALUE, (long)a + b));
			}
		}
		Map<Item, Integer> rooms = new java.util.IdentityHashMap<>();
		for (Item item : items) {
			Integer target = targets.get(item);
			rooms.put(item, target == null ? Integer.MAX_VALUE : Math.max(0, target - counts.getOrDefault(item, 0)));
		}
		return rooms;
	}

	private static Map<String, Integer> policies(VillageRef ref) {
		return new LinkedHashMap<>(sanitized(ref));
	}

	private static Map<String, Integer> sanitized(VillageRef ref) {
		Map<String, Integer> saved = ref.bellEntity().getAttachedOrElse(VillagerPlus.STOCK_POLICIES, Map.of());
		Map<String, Integer> valid = new LinkedHashMap<>();
		for (var entry : saved.entrySet()) {
			String raw = entry.getKey();
			if (raw == null || raw.isEmpty() || raw.length() > MAX_ID_LENGTH || entry.getValue() == null
				|| entry.getValue() < 0 || entry.getValue() > MAX_TARGET) continue;
			Identifier id = Identifier.tryParse(raw);
			if (id == null || !id.toString().equals(raw) || BuiltInRegistries.ITEM.getOptional(id).isEmpty()) continue;
			valid.put(raw, entry.getValue());
			if (valid.size() >= MAX_POLICIES) break;
		}
		return valid;
	}

	public static StockPolicyData data(ServerLevel level, VillageRef ref) {
		return new StockPolicyData(List.copyOf(snapshot(level, ref, false).rows()));
	}

	public static StockPolicyDataV2 dataV2(ServerLevel level, VillageRef ref) {
		var view = snapshot(level, ref, true);
		return new StockPolicyDataV2(view.rows(), view.usableRows());
	}

	private record StockSnapshot(List<String> rows, List<String> usableRows) { }

	private static StockSnapshot snapshot(ServerLevel level, VillageRef ref, boolean includeUsable) {
		Map<String, Integer> saved = sanitized(ref);
		Map<String, Integer> counts = new TreeMap<>();
		Map<String, Integer> unavailableTools = new java.util.HashMap<>();
		for (Container box : Balance.storage(level, ref)) {
			if (box == null) continue;
			for (int slot = 0; slot < box.getContainerSize(); slot++) {
				ItemStack stack = box.getItem(slot);
				if (stack.isEmpty()) continue;
				String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
				counts.merge(id, stack.getCount(), (a, b) -> (int)Math.min(Integer.MAX_VALUE, (long)a + b));
				if (includeUsable && stack.isDamageableItem() && category(stack.getItem()) == Category.TOOLS && !isServiceableEquipment(stack)) {
					unavailableTools.merge(id, stack.getCount(), (a, b) -> (int)Math.min(Integer.MAX_VALUE, (long)a + b));
				}
			}
		}
		List<String> ids = new ArrayList<>(saved.keySet());
		counts.keySet().stream().filter(id -> !saved.containsKey(id)).forEach(ids::add);
		List<String> catalogIds = new ArrayList<>(TARGETABLE_ITEMS.stream()
			.filter(item -> category(item) != Category.OTHER)
			.map(item -> BuiltInRegistries.ITEM.getKey(item).toString())
			.filter(id -> !ids.contains(id))
			.toList());
		for (String optionalId : OPTIONAL_MATERIAL_TARGET_IDS) {
			Identifier id = Identifier.parse(optionalId);
			Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(null);
			if (item != null && category(item) == Category.MATERIAL && !ids.contains(optionalId)) catalogIds.add(optionalId);
		}
		catalogIds.sort(String::compareTo);
		ids.addAll(catalogIds);
		// Keep saved targets and actual stock visible first. The compact catalogue only fills
		// otherwise-empty space, so a village can set its first target before it owns the item.
		ids.sort(Comparator.comparing((String id) -> !saved.containsKey(id))
			.thenComparing(id -> !counts.containsKey(id)).thenComparing(id -> id));
		List<String> rows = new ArrayList<>(), usableRows = new ArrayList<>();
		for (String raw : ids) {
			if (rows.size() >= MAX_ROWS) break;
			Identifier id = Identifier.tryParse(raw);
			if (id == null) continue;
			Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(null);
			if (item == null || item == Items.AIR) continue;
			int communal = counts.getOrDefault(raw, 0);
			int target = saved.getOrDefault(raw, UNLIMITED);
			Category category = category(item);
			rows.add(raw + "|" + category.key() + "|" + communal + "|" + target);
			if (includeUsable && category == Category.TOOLS) {
				int unavailable = unavailableTools.getOrDefault(raw, 0);
				usableRows.add(raw + "|" + Math.max(0, communal - unavailable));
			}
		}
		// At most one usable-count entry for each included regular tool row: each list is independently bounded.
		return new StockSnapshot(rows, usableRows);
	}
}
