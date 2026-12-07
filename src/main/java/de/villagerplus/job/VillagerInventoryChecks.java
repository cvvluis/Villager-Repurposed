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
		return checks;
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

		FixturePlayer(ServerLevel level) {
			super(level.getServer(), level, new GameProfile(UUID.randomUUID(), "HandoffFixture"), ClientInformation.createDefault());
		}

		@Override
		public boolean isSpectator() {
			return spectator;
		}

		@Override
		public void sendOverlayMessage(Component message) {
			// The fixture only exercises server-side state and has no network connection.
		}
	}
}
