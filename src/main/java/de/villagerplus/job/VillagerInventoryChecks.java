package de.villagerplus.job;

import com.mojang.authlib.GameProfile;
import de.villagerplus.VillagerPlus;
import de.villagerplus.block.ModItems;
import de.villagerplus.village.VillageData;
import de.villagerplus.village.VillageRef;
import java.util.Objects;
import java.util.UUID;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;

/** Exercises the registered handoff, the native save path, and the receiving inventory. */
public final class VillagerInventoryChecks {
	private VillagerInventoryChecks() { }

	public static int run(ServerLevel level, BlockPos at) {
		if (!ButcherChecks.prepareEntityTickingFixture(level, at)) return -1;
		try {
			return runReady(level, at);
		} finally {
			ButcherChecks.releaseEntityTickingFixture(level, at);
		}
	}

	private static int runReady(ServerLevel level, BlockPos at) {
		Villager villager = create(level);
		var trader = Objects.requireNonNull(EntityTypes.WANDERING_TRADER.create(level, EntitySpawnReason.COMMAND));
		var player = new FixturePlayer(level);
		Vec3 feet = Vec3.atBottomCenterOf(at);
		villager.setPos(feet);
		player.setPos(feet.add(1.0, 0.0, 0.0));
		player.setShiftKeyDown(true);
		var inventory = villager.getInventory();
		int checks = 0;
		checks += check(inventory.getContainerSize() == 27 && trader.getInventory().getContainerSize() == 8,
			"villagers have 27 native slots while wandering traders keep their standard 8");

		for (int slot = 0; slot < 8; slot++) inventory.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
		Villager legacy = reload(level, villager);
		checks += check(legacy.getInventory().getContainerSize() == 27
			&& legacy.getInventory().countItem(Items.COBBLESTONE) == 512 && legacy.getInventory().getItem(8).isEmpty(),
			"the vanilla Inventory list from an eight-slot save fills the old capacity and leaves new slots available");

		ItemStack namedCopper = new ItemStack(Items.COPPER_INGOT, 7);
		namedCopper.set(DataComponents.CUSTOM_NAME, Component.literal("Handoff copper"));
		checks += check(click(level, player, villager, InteractionHand.MAIN_HAND, namedCopper.copy()) == InteractionResult.SUCCESS
			&& player.getMainHandItem().isEmpty() && ItemStack.matches(inventory.getItem(8), namedCopper),
			"a real non-gift stack moves into the ninth slot with its components");
		checks += check(ItemStack.matches(reload(level, villager).getInventory().getItem(8), namedCopper),
			"the vanilla entity save round-trip preserves stock beyond slot eight");

		BlockPos project = at.east(4);
		var memory = villager.getAttachedOrCreate(VillagerPlus.MEMORY);
		long now = 4000L;
		Ctx context = new Ctx(level, villager, JobManager.state(villager), memory, new VillageRef(at, new VillageData(), null), now);
		ItemStack cargo = BuildHaul.markForCheck(new ItemStack(Items.OAK_PLANKS, 5), context, project, at.west());
		checks += check(click(level, player, villager, InteractionHand.MAIN_HAND, cargo.copy()) == InteractionResult.FAIL
			&& ItemStack.matches(player.getMainHandItem(), cargo) && inventory.getItem(9).isEmpty(),
			"a player cannot move a construction claim into a villager's inventory with handoff");
		inventory.setItem(9, cargo);

		checks += check(click(level, player, villager, InteractionHand.MAIN_HAND, new ItemStack(Items.BREAD, 3)) == InteractionResult.SUCCESS
			&& inventory.countItem(Items.BREAD) == 3 && memory.gifts.getOrDefault(player.getUUID(), 0) == 1,
			"a bread gift deposits real food and retains one credit for the successful gesture");
		checks += check(Meals.eat(context, null) && inventory.countItem(Items.BREAD) == 2 && memory.lastMeal == now
			&& project.equals(BuildHaul.carriedProject(context)) && ItemStack.matches(inventory.getItem(9), cargo),
			"normal meal logic eats the offered bread and the resident's construction claim stays intact");

		for (int slot = 11; slot < inventory.getContainerSize(); slot++) inventory.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
		inventory.setItem(8, namedCopper.copyWithCount(64));
		inventory.setItem(26, namedCopper.copyWithCount(62));
		checks += check(click(level, player, villager, InteractionHand.MAIN_HAND, namedCopper.copy()) == InteractionResult.SUCCESS
			&& ItemStack.matches(player.getMainHandItem(), namedCopper.copyWithCount(5))
			&& ItemStack.matches(inventory.getItem(26), namedCopper.copyWithCount(64)) && inventory.getItem(8).getCount() == 64,
			"only the number that fits is accepted from a held stack");
		checks += check(click(level, player, villager, InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND, 3)) == InteractionResult.FAIL
			&& player.getMainHandItem().getCount() == 3 && memory.gifts.getOrDefault(player.getUUID(), 0) == 1,
			"a full inventory takes nothing and awards no new gift credit");
		checks += check(click(level, player, villager, InteractionHand.MAIN_HAND, new ItemStack(Items.COPPER_INGOT, 1)) == InteractionResult.FAIL
			&& player.getMainHandItem().getCount() == 1,
			"a full inventory cannot merge stacks with different item components");

		inventory.setItem(11, ItemStack.EMPTY);
		player.getAbilities().instabuild = true;
		checks += check(click(level, player, villager, InteractionHand.MAIN_HAND, new ItemStack(Items.EMERALD, 2)) == InteractionResult.SUCCESS
			&& player.getMainHandItem().isEmpty() && inventory.countItem(Items.EMERALD) == 2,
			"creative handoff moves the held items without making a second copy");
		checks += check(click(level, player, villager, InteractionHand.MAIN_HAND, new ItemStack(ModItems.CHEST_ACCESS)) == InteractionResult.SUCCESS
			&& player.getMainHandItem().is(ModItems.CHEST_ACCESS) && villager.getUUID().equals(player.getAttached(VillagerPlus.CHEST_ACCESS_TARGET)),
			"the chest tool keeps its existing selection action");
		checks += check(click(level, player, villager, InteractionHand.MAIN_HAND, new ItemStack(Items.NAME_TAG)) == InteractionResult.PASS
			&& click(level, player, villager, InteractionHand.MAIN_HAND, new ItemStack(Items.VILLAGER_SPAWN_EGG)) == InteractionResult.PASS,
			"vanilla entity-use items keep their interaction");
		checks += check(click(level, player, villager, InteractionHand.OFF_HAND, new ItemStack(Items.DIAMOND)) == InteractionResult.PASS
			&& player.getOffhandItem().getCount() == 1,
			"the off hand cannot start a second handoff");
		player.spectator = true;
		checks += check(click(level, player, villager, InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND)) == InteractionResult.PASS
			&& player.getMainHandItem().getCount() == 1, "spectators cannot supply items");
		player.spectator = false;
		player.setPos(feet.add(20.0, 0.0, 0.0));
		checks += check(click(level, player, villager, InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND)) == InteractionResult.FAIL
			&& player.getMainHandItem().getCount() == 1, "a server-side out-of-range handoff cannot move items");
		return checks + editorChecks(level, at, cargo);
	}

	private static int editorChecks(ServerLevel level, BlockPos at, ItemStack cargo) {
		level.getChunkAt(at);
		var villager = create(level);
		var player = new FixturePlayer(level);
		var intruder = new FixturePlayer(level);
		var feet = Vec3.atBottomCenterOf(at);
		var stock = villager.getInventory();
		var wall = at.east().above();
		var oldWall = level.getBlockState(wall);
		villager.setPos(feet);
		villager.setNoAi(true);
		player.setPos(feet.add(2, 0, 0));
		intruder.setPos(feet.add(2, 0, 0));
		if (!level.addFreshEntity(villager)) throw new IllegalStateException("Inventory editor fixture could not register villager");
		try {
			int checks = 0;
			var menu = new VillagerInventoryMenu(27, player.getInventory(), player, villager);
			villager.setTradingPlayer(player);
			player.containerMenu = new net.minecraft.world.inventory.MerchantMenu(26, player.getInventory(), villager);
			checks += check(!menu.stillValid(player) && VillagerInventoryMenu.tradeTarget(player, 26) == null,
				"ordinary Survival cannot open or act in the villager inventory editor");
			player.operator = true;
			checks += check(level.getEntity(villager.getUUID()) == villager,
				"editor fixture villager is reachable in the live server entity index");
			checks += check(player.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER)
				&& !player.isCreative() && !player.isSpectator(), "fixture player is a non-Creative game-master operator");
			checks += check(player.isWithinEntityInteractionRange(villager, 0.0) && player.hasLineOfSight(villager),
				"operator and real villager are within vanilla interaction range and have a clear sight line");
			checks += check(menu.stillValid(player) && !menu.stillValid(intruder),
				"only the qualifying operator can use this open editor instance");
			checks += check(player.containerMenu.stillValid(player) && villager.getTradingPlayer() == player
				&& VillagerInventoryMenu.tradeTarget(player, 26) == villager && VillagerInventoryMenu.tradeTarget(player, 25) == null,
				"only the exact current trade id resolves the live villager from its own merchant session");
			player.operator = false;
			player.creative = true;
			checks += check(menu.stillValid(player), "Creative mode can edit without operator permission");
			player.spectator = true;
			checks += check(!menu.stillValid(player), "spectators cannot edit even if the player also has Creative authority");
			player.spectator = false;
			villager.setTradingPlayer(intruder);
			checks += check(!menu.stillValid(player) && VillagerInventoryMenu.tradeTarget(player, 26) == null,
				"another player's live trade cannot authorize this player");
			villager.setTradingPlayer(null);
			player.containerMenu = menu;

			var copper = new ItemStack(Items.COPPER_INGOT, 7);
			copper.set(DataComponents.CUSTOM_NAME, Component.literal("Editor copper"));
			var pickup = net.minecraft.world.inventory.ContainerInput.PICKUP;
			var quickMove = net.minecraft.world.inventory.ContainerInput.QUICK_MOVE;
			menu.setCarried(copper.copy());
			menu.clicked(26, 0, pickup, player);
			var reloadedStock = reload(level, villager).getInventory();
			// Vanilla stores nonempty item stacks in order and compacts empty slots on reload.
			checks += check(menu.getCarried().isEmpty() && ItemStack.matches(stock.getItem(26), copper)
				&& ItemStack.matches(reloadedStock.getItem(0), copper) && reloadedStock.countItem(Items.COPPER_INGOT) == 7,
				"native slot edit writes the real 27th slot and vanilla reload preserves its stack and components");
			menu.clicked(26, 0, pickup, player);
			checks += check(stock.getItem(26).isEmpty() && ItemStack.matches(menu.getCarried(), copper),
				"normal removal transfers the same stack without making a copy");
			menu.setCarried(ItemStack.EMPTY);
			player.getInventory().setItem(0, copper.copy());
			menu.clicked(54, 0, quickMove, player);
			menu.clicked(0, 0, quickMove, player);
			checks += check(stock.countItem(Items.COPPER_INGOT) == 0
				&& player.getInventory().countItem(Items.COPPER_INGOT) == 7,
				"shift-click moves ordinary items both ways without loss or duplication");

			stock.setItem(9, cargo.copy());
			var schoolCargo = new ItemStack(Items.GLASS, 2);
			var schoolTag = new net.minecraft.nbt.CompoundTag();
			schoolTag.putString("vp_school_furnish_dimension", level.dimension().identifier().toString());
			schoolCargo.set(DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(schoolTag));
			stock.setItem(10, schoolCargo.copy());
			for (var mode : new net.minecraft.world.inventory.ContainerInput[]{
					pickup, quickMove, net.minecraft.world.inventory.ContainerInput.SWAP,
					net.minecraft.world.inventory.ContainerInput.CLONE, net.minecraft.world.inventory.ContainerInput.THROW,
					net.minecraft.world.inventory.ContainerInput.PICKUP_ALL}) {
				menu.clicked(9, 0, mode, player);
				menu.clicked(10, 0, mode, player);
			}
			checks += check(menu.getSlot(9).getItem().isEmpty() && menu.getSlot(10).getItem().isEmpty()
				&& ItemStack.matches(stock.getItem(9), cargo) && ItemStack.matches(stock.getItem(10), schoolCargo)
				&& menu.getCarried().isEmpty() && player.getInventory().countItem(Items.OAK_PLANKS) == 0,
				"reserved construction and furnishing stacks remain unchanged and expose no receipt data to the client");

			player.getInventory().setItem(0, cargo.copy());
			menu.clicked(54, 0, quickMove, player);
			menu.clicked(11, 0, net.minecraft.world.inventory.ContainerInput.SWAP, player);
			menu.setCarried(schoolCargo.copy());
			menu.clicked(11, 0, pickup, player);
			menu.clicked(-999, 0, net.minecraft.world.inventory.ContainerInput.QUICK_CRAFT, player);
			menu.clicked(11, 1, net.minecraft.world.inventory.ContainerInput.QUICK_CRAFT, player);
			menu.clicked(-999, 2, net.minecraft.world.inventory.ContainerInput.QUICK_CRAFT, player);
			checks += check(stock.getItem(11).isEmpty() && ItemStack.matches(player.getInventory().getItem(0), cargo)
				&& ItemStack.matches(menu.getCarried(), schoolCargo) && !menu.getSlot(11).mayPlace(schoolCargo),
				"shift-click, hotbar swap, pickup and drag cannot inject transaction-marked stock");

			menu.setCarried(copper.copy());
			menu.clicked(-999, 8, net.minecraft.world.inventory.ContainerInput.QUICK_CRAFT, player);
			menu.clicked(11, 9, net.minecraft.world.inventory.ContainerInput.QUICK_CRAFT, player);
			menu.clicked(-999, 10, net.minecraft.world.inventory.ContainerInput.QUICK_CRAFT, player);
			menu.clicked(11, 0, pickup, player);
			menu.clicked(11, 0, net.minecraft.world.inventory.ContainerInput.CLONE, player);
			checks += check(ItemStack.matches(stock.getItem(11), copper) && menu.getCarried().isEmpty(),
				"Creative fill or clone cannot multiply ordinary stacks through the villager editor");

			level.setBlock(wall, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), 2);
			menu.clicked(11, 0, pickup, player);
			checks += check(!menu.stillValid(player) && ItemStack.matches(stock.getItem(11), copper),
				"a wall built between player and villager invalidates the open menu before a click");
			level.setBlock(wall, oldWall, 2);
			player.setPos(feet.add(20, 0, 0));
			menu.clicked(11, 0, pickup, player);
			checks += check(!menu.stillValid(player) && menu.getCarried().isEmpty()
				&& ItemStack.matches(stock.getItem(11), copper),
				"moving away invalidates an already open editor and cannot change the real villager stock");
			return checks;
		} finally {
			level.setBlock(wall, oldWall, 2);
			villager.discard();
		}
	}

	private static Villager create(ServerLevel level) {
		return Objects.requireNonNull(EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND));
	}

	private static Villager reload(ServerLevel level, Villager villager) {
		TagValueOutput save = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
		villager.saveWithoutId(save);
		Villager loaded = create(level);
		loaded.load(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), save.buildResult()));
		return loaded;
	}

	private static InteractionResult click(ServerLevel level, ServerPlayer player, Villager villager, InteractionHand hand, ItemStack stack) {
		player.setItemInHand(hand, stack);
		return UseEntityCallback.EVENT.invoker().interact(player, level, hand, villager, null);
	}

	private static int check(boolean passes, String label) {
		if (!passes) throw new IllegalStateException("CHECK FAILED: " + label);
		return 1;
	}

	private static final class FixturePlayer extends ServerPlayer {
		boolean spectator;
		boolean operator;
		boolean creative;

		FixturePlayer(ServerLevel level) {
			super(level.getServer(), level, new GameProfile(UUID.randomUUID(), "HandoffFixture"), ClientInformation.createDefault());
		}

		@Override
		public boolean isSpectator() {
			return spectator;
		}

		@Override
		public boolean isCreative() {
			return creative;
		}

		@Override
		public net.minecraft.server.permissions.PermissionSet permissions() {
			return operator ? net.minecraft.server.permissions.PermissionSet.ALL_PERMISSIONS
				: net.minecraft.server.permissions.PermissionSet.NO_PERMISSIONS;
		}

		@Override
		public void sendOverlayMessage(Component message) {
			// The fixture only exercises server-side state and has no network connection.
		}
	}
}
