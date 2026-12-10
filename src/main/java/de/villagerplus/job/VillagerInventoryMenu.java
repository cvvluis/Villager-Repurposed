package de.villagerplus.job;

import de.villagerplus.Compat;
import de.villagerplus.mixin.MerchantMenuAccessorMixin;
import de.villagerplus.world.LoadedColumns;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/** Native container sync over the villager's actual save-backed stock; only the server handles clicks. */
public final class VillagerInventoryMenu extends AbstractContainerMenu {
	private static final int GRID_SIZE = 27;
	private final ServerPlayer editor;
	private final Villager villager;
	private final Container inventory;

	VillagerInventoryMenu(int id, Inventory playerInventory, ServerPlayer editor, Villager villager) {
		super(MenuType.GENERIC_9x3, id);
		this.editor = editor;
		this.villager = villager;
		this.inventory = villager.getInventory();
		Container padding = new SimpleContainer(1); // Never shown as real stock or writable if another mod has fewer slots.
		for (int slot = 0; slot < GRID_SIZE; slot++) {
			boolean real = slot < inventory.getContainerSize();
			addSlot(new StockSlot(real ? inventory : padding, real ? slot : 0, 8 + (slot % 9) * 18, 18 + (slot / 9) * 18, real));
		}
		addStandardInventorySlots(playerInventory, 8, 84);
	}

	public static void openFromTrade(ServerPlayer player, int requestedId) {
		if (!editorPermission(player)) {
			player.sendOverlayMessage(Component.translatable("gui.villagerplus.inventory_requires_admin"));
			return;
		}
		Villager target = tradeTarget(player, requestedId);
		if (target == null) {
			player.sendOverlayMessage(Component.translatable("gui.villagerplus.inventory_unavailable"));
			return;
		}
		player.openMenu(new SimpleMenuProvider((id, pinv, owner) ->
			canEdit(player, target) ? new VillagerInventoryMenu(id, pinv, player, target) : null,
			Component.translatable("gui.villagerplus.inventory_title", target.getDisplayName())));
	}

	static Villager tradeTarget(ServerPlayer player, int requestedId) {
		if (requestedId <= 0 || !(player.containerMenu instanceof MerchantMenu trade)
				|| trade.containerId != requestedId || !trade.stillValid(player)) return null;
		return ((MerchantMenuAccessorMixin) trade).villagerplus$getTrader() instanceof Villager target
			&& target.getTradingPlayer() == player && canEdit(player, target) ? target : null;
	}

	private static boolean editorPermission(ServerPlayer player) {
		return player.isAlive() && !player.isSpectator()
			&& (player.isCreative() || player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER));
	}

	private static boolean canEdit(ServerPlayer player, Villager target) {
		if (!editorPermission(player) || !(player.level() instanceof ServerLevel level) || target.level() != level
				|| !target.isAlive() || Compat.ignored(target) || level.getEntity(target.getUUID()) != target
				|| (target.getTradingPlayer() != null && target.getTradingPlayer() != player)
				|| player.distanceToSqr(target) > 36.0 || !player.isWithinEntityInteractionRange(target, 0.0)) return false;
		BlockPos eye = BlockPos.containing(player.getEyePosition());
		BlockPos other = target.blockPosition();
		return LoadedColumns.readyRectangle(level, Math.min(eye.getX(), other.getX()), Math.min(eye.getZ(), other.getZ()),
			Math.max(eye.getX(), other.getX()), Math.max(eye.getZ(), other.getZ())) && player.hasLineOfSight(target);
	}

	@Override
	public boolean stillValid(Player player) {
		return player == editor && villager.getInventory() == inventory && canEdit(editor, villager);
	}

	@Override
	public void clicked(int index, int button, ContainerInput input, Player player) {
		if (!stillValid(player)
				|| (input == ContainerInput.QUICK_CRAFT && (getQuickcraftType(button) == 2 || reserved(getCarried())))
				|| (index >= 0 && index < GRID_SIZE && (input == ContainerInput.CLONE
					|| ((StockSlot) slots.get(index)).locked()
					|| (input == ContainerInput.SWAP && (button < 0 || button > 8 && button != Inventory.SLOT_OFFHAND
						|| reserved(player.getInventory().getItem(button))))
					|| (input == ContainerInput.PICKUP && reserved(getCarried()))))) {
			resetQuickCraft();
			return;
		}
		super.clicked(index, button, input, player);
	}

	@Override
	public boolean canTakeItemForPickAll(ItemStack stack, Slot slot) {
		return !(slot instanceof StockSlot stock) || (!stock.locked() && !reserved(stack));
	}

	@Override
	public boolean canDragTo(Slot slot) {
		return !(slot instanceof StockSlot stock) || !stock.locked();
	}

	@Override
	public ItemStack quickMoveStack(Player player, int index) {
		if (!stillValid(player) || index < 0 || index >= slots.size()) return ItemStack.EMPTY;
		Slot slot = slots.get(index);
		if (!slot.mayPickup(player) || !slot.hasItem()) return ItemStack.EMPTY;
		ItemStack stack = slot.getItem();
		if (reserved(stack)) return ItemStack.EMPTY;
		ItemStack original = stack.copy();
		boolean moved = index < GRID_SIZE ? moveItemStackTo(stack, GRID_SIZE, slots.size(), true)
			: moveItemStackTo(stack, 0, GRID_SIZE, false);
		if (!moved) return ItemStack.EMPTY;
		if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY);
		else slot.setChanged();
		slot.onTake(player, stack);
		return original;
	}

	private static boolean reserved(ItemStack stack) {
		if (stack.isEmpty()) return false;
		var data = stack.get(DataComponents.CUSTOM_DATA);
		if (data == null) return false;
		var keys = data.copyTag().keySet();
		// School furnishing uses a distinct saved receipt from construction freight. Reject even incomplete marker families.
		return keys.stream().anyMatch(key -> key.startsWith("vp_build_haul_") || key.startsWith("vp_school_furnish_"));
	}

	private final class StockSlot extends Slot {
		private final boolean real;

		StockSlot(Container container, int index, int x, int y, boolean real) {
			super(container, index, x, y);
			this.real = real;
		}

		boolean locked() { return !real || reserved(super.getItem()); }

		/** A locked stack's private transaction tokens never get sent by native container sync. */
		@Override
		public ItemStack getItem() { return locked() ? ItemStack.EMPTY : super.getItem(); }

		@Override
		public boolean mayPickup(Player player) { return !locked() && stillValid(player); }

		@Override
		public boolean mayPlace(ItemStack stack) {
			return !locked() && !reserved(stack) && stack.isItemEnabled(villager.level().enabledFeatures());
		}

		@Override
		public boolean isActive() { return real; }

		@Override
		public int getMaxStackSize(ItemStack stack) { return mayPlace(stack) ? super.getMaxStackSize(stack) : 0; }

		@Override
		public void set(ItemStack stack) {
			if (!locked() && (stack.isEmpty() || mayPlace(stack))) super.set(stack);
		}

		@Override
		public ItemStack remove(int count) { return locked() ? ItemStack.EMPTY : super.remove(count); }
	}
}
