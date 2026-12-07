package de.villagerplus;

import de.villagerplus.village.VillageMessages;
import de.villagerplus.village.ChestAccess;
import de.villagerplus.block.ModItems;
import de.villagerplus.job.BuildHaul;
import de.villagerplus.village.VillagerInfo;
import de.villagerplus.village.Wellbeing;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.ai.gossip.GossipType;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SpawnEggItem;

/** Player actions for chest access, villager inspection, and direct handoffs. */
public final class Interactions {
	private Interactions() {
	}

	public static void register() {
		UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
			if (hand != InteractionHand.MAIN_HAND || !(world instanceof ServerLevel level)
				|| !player.getItemInHand(hand).is(ModItems.CHEST_ACCESS)) return InteractionResult.PASS;
			var targetId = player.getAttached(VillagerPlus.CHEST_ACCESS_TARGET);
			if (targetId == null) return InteractionResult.PASS;
			var target = level.getEntity(targetId);
			if (!(target instanceof Villager villager) || !villager.isAlive()) {
				player.removeAttached(VillagerPlus.CHEST_ACCESS_TARGET);
				VillageMessages.overlay(player, Component.translatable("message.villagerplus.chest_access.missing_villager"));
				return InteractionResult.FAIL;
			}
			var pos = hit.getBlockPos();
			var currentAccess = villager.getAttached(VillagerPlus.CHEST_ACCESS);
			if (player.isSpectator()) {
				player.removeAttached(VillagerPlus.CHEST_ACCESS_TARGET);
				return InteractionResult.FAIL;
			}
			if (player.isShiftKeyDown() && currentAccess != null && currentAccess.grantedBy().equals(player.getUUID())
				&& ChestAccess.includes(level, villager, pos)) {
				ChestAccess.revoke(villager, player.getUUID());
				player.removeAttached(VillagerPlus.CHEST_ACCESS_TARGET);
				VillageMessages.overlay(player, Component.translatable("message.villagerplus.chest_access.revoked", villager.getName()));
				return InteractionResult.SUCCESS;
			}
			if (player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) > 256.0
				|| villager.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) > 256.0
				|| player.isSpectator() || !(player instanceof ServerPlayer serverPlayer)
				|| !serverPlayer.mayInteract(level, pos)
				|| !(level.getBlockState(pos).getBlock() instanceof net.minecraft.world.level.block.ChestBlock)) {
				player.removeAttached(VillagerPlus.CHEST_ACCESS_TARGET);
				VillageMessages.overlay(player, Component.translatable("message.villagerplus.chest_access.invalid_chest"));
				return InteractionResult.FAIL;
			}
			if (!ChestAccess.mayManage(villager, serverPlayer.getUUID())) {
				player.removeAttached(VillagerPlus.CHEST_ACCESS_TARGET);
				VillageMessages.overlay(player, Component.translatable("message.villagerplus.chest_access.already_granted"));
				return InteractionResult.FAIL;
			}
			if (!ChestAccess.assign(level, pos, serverPlayer, villager)) {
				player.removeAttached(VillagerPlus.CHEST_ACCESS_TARGET);
				VillageMessages.overlay(player, Component.translatable("message.villagerplus.chest_access.invalid_chest"));
				return InteractionResult.FAIL;
			}
			player.removeAttached(VillagerPlus.CHEST_ACCESS_TARGET);
			level.sendParticles(ParticleTypes.HAPPY_VILLAGER, villager.getX(), villager.getY() + 1.6, villager.getZ(), 6, 0.3, 0.3, 0.3, 0.0);
			VillageMessages.overlay(player, Component.translatable("message.villagerplus.chest_access.granted", villager.getName()));
			return InteractionResult.SUCCESS;
		});
		UseEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
			if (hand == InteractionHand.MAIN_HAND && world instanceof ServerLevel && !player.isSpectator() && player.isShiftKeyDown()
				&& player.getItemInHand(hand).is(ModItems.CHEST_ACCESS) && entity instanceof Villager villager) {
				ChestAccess access = villager.getAttached(VillagerPlus.CHEST_ACCESS);
				if (access != null) {
					if (!ChestAccess.revoke(villager, player.getUUID())) {
						player.removeAttached(VillagerPlus.CHEST_ACCESS_TARGET);
						VillageMessages.overlay(player, Component.translatable("message.villagerplus.chest_access.already_granted"));
						return InteractionResult.FAIL;
					}
					player.removeAttached(VillagerPlus.CHEST_ACCESS_TARGET);
					VillageMessages.overlay(player, Component.translatable("message.villagerplus.chest_access.revoked", villager.getName()));
					return InteractionResult.SUCCESS;
				}
			}
			if (hand == InteractionHand.MAIN_HAND && !player.isSpectator() && world instanceof ServerLevel level && entity instanceof Villager villager
				&& player.getItemInHand(hand).is(ModItems.CHEST_ACCESS)) {
				player.setAttached(VillagerPlus.CHEST_ACCESS_TARGET, villager.getUUID());
				VillageMessages.overlay(player, Component.translatable("message.villagerplus.chest_access.select_chest", villager.getName()));
				return InteractionResult.SUCCESS;
			}
			if (hand == InteractionHand.MAIN_HAND && !player.isShiftKeyDown() && entity instanceof Villager tired && world instanceof ServerLevel tl
				&& !tired.isBaby() && Wellbeing.refusesTrade(Wellbeing.of(tl, tired, tired.getAttachedOrCreate(VillagerPlus.MEMORY)))) {
				VillageMessages.overlay(player, Component.translatable("message.villagerplus.villager_exhausted"));
				return InteractionResult.FAIL;
			}
			if (hand != InteractionHand.MAIN_HAND || !player.isShiftKeyDown() || player.isSpectator()
				|| !(entity instanceof Villager villager) || !villager.isAlive()) return InteractionResult.PASS;
			ItemStack held = player.getItemInHand(hand);
			if (held.is(Items.NAME_TAG) || held.getItem() instanceof SpawnEggItem) return InteractionResult.PASS;
			// Claim the client action so a usable held item cannot also run its local vanilla interaction.
			if (world.isClientSide()) return InteractionResult.SUCCESS;
			if (!(world instanceof ServerLevel level) || !(player instanceof ServerPlayer serverPlayer)
				|| player.level() != level || villager.level() != level
				|| !serverPlayer.isWithinEntityInteractionRange(villager.getBoundingBox(), 0.0)) return InteractionResult.FAIL;
			if (held.isEmpty()) {
				inspect(level, player, villager);
				return InteractionResult.SUCCESS;
			}
			return give(level, serverPlayer, villager, held);
		});
	}

	private static InteractionResult give(ServerLevel level, ServerPlayer player, Villager villager, ItemStack held) {
		if (!held.isItemEnabled(level.enabledFeatures()) || BuildHaul.isMarkedCargo(held)) {
			VillageMessages.overlay(player, Component.translatable("message.villagerplus.handoff_reserved"));
			return InteractionResult.FAIL;
		}
		var inventory = villager.getInventory();
		int offered = Math.min(held.getCount(), inventory.getMaxStackSize(held));
		ItemStack remainder = inventory.addItem(held.copyWithCount(offered));
		int accepted = offered - remainder.getCount();
		if (accepted <= 0) {
			VillageMessages.overlay(player, Component.translatable("message.villagerplus.handoff_full", villager.getName()));
			return InteractionResult.FAIL;
		}
		ItemStack received = held.copyWithCount(accepted);
		// A handoff moves real stock even in creative. Only the amount accepted leaves the hand.
		held.shrink(accepted);
		player.getInventory().setChanged();
		boolean gift = rememberGift(player, villager, received);
		if (gift) {
			level.sendParticles(ParticleTypes.HAPPY_VILLAGER, villager.getX(), villager.getY() + 1.6, villager.getZ(), 8, 0.4, 0.4, 0.4, 0.0);
		}
		VillageMessages.overlay(player, Component.translatable(gift
			? "message.villagerplus.handoff_gift" : "message.villagerplus.handoff_received",
			villager.getName(), accepted, received.getHoverName()));
		return InteractionResult.SUCCESS;
	}

	private static boolean rememberGift(Player player, Villager villager, ItemStack received) {
		GossipType type;
		int amount;
		if (received.is(Items.DIAMOND)) {
			type = GossipType.MAJOR_POSITIVE;
			amount = 4;
		} else if (received.is(Items.EMERALD)) {
			type = GossipType.MINOR_POSITIVE;
			amount = 8;
		} else if (received.is(Items.BREAD) || received.is(Items.GOLDEN_CARROT) || received.is(Items.CAKE)) {
			type = GossipType.MINOR_POSITIVE;
			amount = 4;
		} else {
			return false;
		}
		villager.getGossips().add(player.getUUID(), type, amount);
		villager.getAttachedOrCreate(VillagerPlus.MEMORY).gifts.merge(player.getUUID(), 1, Integer::sum);
		return true;
	}

	private static void inspect(ServerLevel level, Player player, Villager villager) {
		StringBuilder sb = new StringBuilder();
		for (String line : VillagerInfo.lines(level, villager, player)) {
			String[] p = line.split("\\|", 3);
			if (p.length >= 2 && !p[0].equals("Gespräche") && !p[0].equals("Preise") && !p[0].equals("Geschenke")) {
				sb.append(sb.length() == 0 ? "" : " | ").append(p[0]).append(": ").append(p[1]);
			}
		}
		VillageMessages.overlay(player, Component.literal(sb.toString()));
	}
}
