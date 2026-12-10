package de.villagerplus.village;

import com.mojang.authlib.GameProfile;
import de.villagerplus.VillagerPlus;
import de.villagerplus.block.DorftafelBlock;
import de.villagerplus.block.ModBlocks;
import de.villagerplus.world.LoadedColumns;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

public final class VillageMapLinkChecks {
	private static Run run;
	private VillageMapLinkChecks() {}

	public static int runCold(ServerLevel level, BlockPos at) {
		if (run == null) run = new Run(level, at);
		try {
			int result = run.tick();
			if (result > 0) { run.close(); run = null; }
			return result;
		} catch (RuntimeException | Error failure) {
			run.close();
			run = null;
			throw failure;
		}
	}

	private static final class Run {
		final ServerLevel level;
		final BlockPos board, destination, origin;
		final ChunkPos here, there;
		final TicketType fixture = new TicketType(0L, TicketType.FLAG_LOADING | TicketType.FLAG_KEEP_DIMENSION_ACTIVE);
		final Map<BlockPos, BlockState> before = new LinkedHashMap<>();
		final int began;
		int stage, started, count;
		boolean holdsOrigin = true;
		Actor actor;
		ItemStack card;
		BellBlockEntity target;
		UUID originIdentity;

		Run(ServerLevel level, BlockPos at) {
			this.level = level;
			board = at;
			destination = at.east(8);
			origin = at.east(4096);
			here = ChunkPos.containing(board);
			there = ChunkPos.containing(origin);
			began = now();
			level.getChunkSource().addTicketWithRadius(fixture, here, 1);
			level.getChunkSource().addTicketWithRadius(fixture, there, 0);
		}

		int now() { return level.getServer().getTickCount(); }

		int tick() {
			require(now() - began < 1500, "private fixture readiness bound");
			if (stage == 0) {
				if (!LoadedColumns.readyRectangle(level, board.getX()-3, board.getZ(), destination.getX()+1, board.getZ()+3)
					|| !LoadedColumns.ready(level, origin)) return -1;
				BlockState facing = ModBlocks.DORFTAFEL.defaultBlockState().setValue(DorftafelBlock.FACING, Direction.SOUTH);
				for (BlockPos part : DorftafelBlock.parts(facing, board)) { remember(part); remember(part.above()); }
				DorftafelBlock.placeAll(level, board, facing);
				for (int y=0;y<=2;y++) for (int z=1;z<=2;z++) put(board.south(z).above(y), Blocks.AIR);
				put(origin.below(), Blocks.STONE);
				put(destination.below(), Blocks.STONE);
				put(origin, Blocks.BELL);
				put(destination, Blocks.BELL);
				BellBlockEntity first = (BellBlockEntity)level.getBlockEntity(origin);
				target = (BellBlockEntity)level.getBlockEntity(destination);
				var ref = new VillageRef(origin, first.getAttachedOrCreate(VillagerPlus.VILLAGE), first);
				target.getAttachedOrCreate(VillagerPlus.VILLAGE);
				Villages.noteChunk(level.getChunkAt(destination));
				card = Network.createCard(level, ref);
				originIdentity = first.getAttached(VillagerPlus.MAP_BELL_ID);
				check(originIdentity != null && level.getServer().overworld().getAttached(VillagerPlus.MAP_LINK_SECRET) != null,
					"real board-issued item has persistent home-world authority and exact bell identity");
				level.getServer().saveEverything(true, true, true);
				level.getChunkSource().removeTicketWithRadius(fixture, there, 0);
				holdsOrigin = false;
				stage = 1;
				return -1;
			}
			if (stage == 1) {
				if (LoadedColumns.ready(level, origin)) return -1;
				actor = new Actor(level, Vec3.atBottomCenterOf(board.south(2)));
				var bogus = card.copy();
				var tag = bogus.get(DataComponents.CUSTOM_DATA).copyTag();
				tag.putInt("z", origin.getZ()+4096);
				bogus.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
				redeem(bogus);
				check(!VillageMapLinks.loading(actor) && bogus.getCount() == 1 && !LoadedColumns.ready(level, origin),
					"altered coordinates cannot load a chunk or spend a map");
				var old = card.copy();
				tag = old.get(DataComponents.CUSTOM_DATA).copyTag();
				tag.remove("vp_bell_id"); tag.remove("vp_seal");
				old.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
				redeem(old);
				check(!VillageMapLinks.loading(actor) && old.getCount() == 1, "cold legacy map stays in hand without loading");
				redeem(card);
				check(VillageMapLinks.loading(actor) && card.getCount() == 1,
					"ordinary player queues a real signed origin over four thousand blocks away without spending it yet");
				redeem(card);
				check(VillageMapLinks.loading(actor) && card.getCount() == 1, "duplicate use does not spend the card");
				stage = 2;
				started = now();
				return -1;
			}
			if (VillageMapLinks.loading(actor)) {
				require(now() - started < 210, "native cold source reload remained inside its bound");
				return -1;
			}
			check(card.isEmpty(), "card is spent once, after authentic origin was loaded; note=" + actor.last + " sameHand=" + (actor.getMainHandItem()==card)
				+ " loaded=" + LoadedColumns.ready(level,origin) + " currentTarget=" + Villages.villageNear(level,board,96));
			check(level.getBlockEntity(origin) instanceof BellBlockEntity source && originIdentity.equals(source.getAttached(VillagerPlus.MAP_BELL_ID)),
				"actual saved bell returns with identical identity");
			var source = (BellBlockEntity)level.getBlockEntity(origin);
			String dim = Network.dim(level);
			var from = Network.of(source);
			var to = Network.of(target);
			int ai = from.linkIndex(dim, destination);
			int bi = to.linkIndex(dim, origin);
			check(ai >= 0 && bi >= 0 && from.links().get(ai).mapped() && to.links().get(bi).mapped()
				&& !from.links().get(ai).route() && !to.links().get(bi).route(),
				"both real villages receive a persisted map link without enabling a permanent road");
			return count;
		}

		void check(boolean ok, String label) { require(ok, label); count++; }
		void redeem(ItemStack stack) {
			actor.setItemInHand(InteractionHand.MAIN_HAND, stack);
			VillageMapLinks.redeem(level, actor, board, stack);
		}
		void remember(BlockPos pos) { before.putIfAbsent(pos, level.getBlockState(pos)); }
		void put(BlockPos pos, net.minecraft.world.level.block.Block block) {
			remember(pos); level.setBlock(pos, block.defaultBlockState(), 2);
		}
		void close() {
			if (actor != null) VillageMapLinks.cancel(actor);
			before.forEach((p,state)->{ if (LoadedColumns.ready(level,p)) level.setBlock(p,state,2); });
			if (holdsOrigin) level.getChunkSource().removeTicketWithRadius(fixture, there, 0);
			level.getChunkSource().removeTicketWithRadius(fixture, here, 1);
		}
	}

	private static void require(boolean ok, String label) {
		if (!ok) throw new IllegalStateException("FAR MAP CHECK FAILED: " + label);
	}

	private static final class Actor extends ServerPlayer {
		String last;
		Actor(ServerLevel level, Vec3 at) {
			super(level.getServer(), level, new GameProfile(UUID.randomUUID(), "VillageMapQA"), ClientInformation.createDefault());
			setPos(at);
		}
		@Override public void sendSystemMessage(Component component) { last=component.getString(); }
	}
}
