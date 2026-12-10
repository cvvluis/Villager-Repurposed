package de.villagerplus.village;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import de.villagerplus.Config;
import de.villagerplus.VillagerPlus;
import de.villagerplus.build.Blueprints;
import de.villagerplus.world.LoadedColumns;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.HitResult;

public final class LagerCommand {
	private LagerCommand() {}

	public static LiteralArgumentBuilder<CommandSourceStack> command() {
		return Commands.literal("lager")
			.requires(src -> Commands.LEVEL_GAMEMASTERS.check(src.permissions()))
			.then(Commands.literal("add").executes(ctx -> change(ctx.getSource(), true)))
			.then(Commands.literal("remove").executes(ctx -> change(ctx.getSource(), false)));
	}

	private static int change(CommandSourceStack src, boolean add) {
		var player = src.getPlayer();
		ServerLevel level = src.getLevel();
		if (player == null || player.isSpectator() || player.level() != level) return fail(src, "look");
		var eye = player.getEyePosition();
		var end = eye.add(player.getLookAngle().scale(Math.min(5.0, player.blockInteractionRange())));
		BlockPos from = BlockPos.containing(eye), to = BlockPos.containing(end);
		if (!LoadedColumns.readyRectangle(level, from.getX(), from.getZ(), to.getX(), to.getZ())) return fail(src, "look");
		var hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
		if (hit.getType() != HitResult.Type.BLOCK) return fail(src, "look");
		List<BlockPos> halves = chestHalves(level, hit.getBlockPos());
		if (halves.isEmpty() || halves.stream().anyMatch(pos -> !player.mayInteract(level, pos))) return fail(src, "excluded");
		List<VillageRef> villages = loadedVillages(level, halves.getFirst());
		VillageRef ref;
		if (add) {
			ref = villages.stream().filter(v -> withinVillage(v, halves.getFirst())).findFirst().orElse(null);
			if (ref == null) return fail(src, "village");
		} else {
			List<VillageRef> registered = villages.stream()
				.filter(v -> v.data().extra.lagerChests.stream().anyMatch(halves::contains)).toList();
			if (registered.isEmpty()) return fail(src, "missing");
			if (registered.size() != 1) return fail(src, "excluded");
			ref = registered.getFirst();
			if (!withinVillage(ref, halves.getFirst())) return fail(src, "village");
		}
		String result = edit(level, ref, villages, hit.getBlockPos(), add);
		if (result != null) return fail(src, result);
		src.sendSuccess(() -> Component.translatable(key(add ? "added" : "removed"),
			halves.getFirst().toShortString(), ref.bell().toShortString()), false);
		return 1;
	}

	private static int fail(CommandSourceStack src, String reason) {
		src.sendFailure(Component.translatable(key(reason)));
		return 0;
	}

	private static String key(String reason) {
		return switch (reason) {
			case "look" -> "message.villagerplus.lager_command.look";
			case "excluded" -> "message.villagerplus.lager_command.excluded";
			case "village" -> "message.villagerplus.lager_command.village";
			case "duplicate" -> "message.villagerplus.lager_command.duplicate";
			case "missing" -> "message.villagerplus.lager_command.missing";
			case "added" -> "message.villagerplus.lager_command.added";
			case "removed" -> "message.villagerplus.lager_command.removed";
			default -> throw new IllegalArgumentException(reason);
		};
	}

	/** One physical chest, either a single or both already-loaded, reciprocal halves. */
	private static List<BlockPos> chestHalves(ServerLevel level, BlockPos lookedAt) {
		var looked = LoadedColumns.state(level, lookedAt);
		if (looked == null || !looked.is(Blocks.CHEST)) return List.of();
		BlockPos left = Lager.canonicalStoragePosition(level, lookedAt);
		if (left == null) return List.of();
		var state = LoadedColumns.state(level, left);
		if (state.getValue(ChestBlock.TYPE) == ChestType.SINGLE) return List.of(left);
		return List.of(left, left.relative(ChestBlock.getConnectedDirection(state)));
	}

	/** Read real registered bell data without creating a village or loading terrain. */
	private static List<VillageRef> loadedVillages(ServerLevel level, BlockPos pos) {
		// Old public-chest recognition searched 256 blocks. Check that full radius for existing foreign registrations.
		final int range = 256;
		List<VillageRef> result = new ArrayList<>();
		for (int x = (pos.getX() - range) >> 4; x <= (pos.getX() + range) >> 4; x++) {
			for (int z = (pos.getZ() - range) >> 4; z <= (pos.getZ() + range) >> 4; z++) {
				var chunk = level.getChunkSource().getChunkNow(x, z);
				if (chunk == null) continue;
				for (var be : chunk.getBlockEntities().values()) {
					if (!(be instanceof BellBlockEntity) || be.getBlockPos().distSqr(pos) > range * range) continue;
					VillageData data = be.getAttached(VillagerPlus.VILLAGE);
					if (data != null) result.add(new VillageRef(be.getBlockPos(), data, be));
				}
			}
		}
		result.sort(Comparator.comparingDouble((VillageRef v) -> v.bell().distSqr(pos)).thenComparingLong(v -> v.bell().asLong()));
		return result;
	}

	/** The actual administrative transaction. The command separately enforces caller, ray and interaction permissions. */
	public static String edit(ServerLevel level, VillageRef ref, List<VillageRef> nearby, BlockPos target, boolean add) {
		List<BlockPos> halves = chestHalves(level, target);
		if (halves.isEmpty()) return "excluded";
		BlockPos canonical = halves.getFirst();
		if (!withinVillage(ref, canonical)) return "village";
		for (BlockPos pos : halves) {
			if (!(level.getBlockEntity(pos) instanceof ChestBlockEntity chest)) return "excluded";
			// A lock or private tag blocks adoption, not removal of a stale public registration.
			// Removal does not open the chest, resolve loot or alter ownership/access attachments.
			if (add && (chest.isLocked() || chest.getLootTable() != null || chest.getLootTableSeed() != 0L
				|| chest.getAttached(VillagerPlus.OWNER) != null || chest.getAttached(VillagerPlus.CHEST_INSTANCE_ID) != null))
				return "excluded";
		}
		if (claimed(ref, halves)) return "excluded";
		for (VillageRef other : nearby) {
			if (other.bell().equals(ref.bell())) continue;
			if (claimed(other, halves) || other.data().extra.lagerChests.stream().anyMatch(halves::contains)) return "excluded";
		}
		List<BlockPos> registered = ref.data().extra.lagerChests;
		if (add) {
			if (registered.stream().anyMatch(halves::contains)) return "duplicate";
			registered.add(canonical);
		} else if (!registered.removeIf(halves::contains)) return "missing";
		ref.dirty();
		return null;
	}

	private static boolean withinVillage(VillageRef ref, BlockPos pos) {
		return ref.bell().distSqr(pos) <= Config.VILLAGE_RADIUS * Config.VILLAGE_RADIUS;
	}

	private static boolean claimed(VillageRef ref, List<BlockPos> halves) {
		if (ref.data().chest.filter(halves::contains).isPresent()
			|| Market.of(ref).shops().stream().anyMatch(shop -> halves.contains(Market.stockPos(shop)))) return true;
		for (BlockPos pos : halves) {
			if (ZonePolicy.blocksWork(ref, pos)) return true;
			// A generated warehouse's own depot must not be re-registered or removed by this command.
			for (BlockPos center : Lager.centers(ref.data()))
				if (within(pos, center, 5, -1, 4)) return true;
			for (var special : Specials.all(ref).entrySet()) {
				String type = special.getKey();
				if ((Blueprints.GRANARY.equals(type) || Blueprints.TOOLSHED.equals(type) || Blueprints.KITCHEN.equals(type)
					|| Blueprints.SCHOOL.equals(type)) && within(pos, special.getValue(), 9, -2, 8)) return true;
			}
		}
		return false;
	}

	private static boolean within(BlockPos p, BlockPos center, int horizontal, int lowY, int highY) {
		int dy = p.getY() - center.getY();
		return Math.abs(p.getX() - center.getX()) <= horizontal && Math.abs(p.getZ() - center.getZ()) <= horizontal
			&& dy >= lowY && dy <= highY;
	}
}
