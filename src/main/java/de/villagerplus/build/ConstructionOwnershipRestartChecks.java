package de.villagerplus.build;

import de.villagerplus.VillagerPlus;
import de.villagerplus.job.JobUtil;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;

/** A disposable two-JVM test for the independent work-order and chunk ownership records. */
public final class ConstructionOwnershipRestartChecks {
	private static final String WORLD = "vp-k04-fresh18-2026-10-30";
	private static final BlockPos SITE = new BlockPos(34904, 281, 34904);
	private static final BlockPos BELL = SITE.west(6);
	private static final BlockPos REPLACEMENT = SITE.east(2);
	private static final BlockPos CONTROL = SITE.west(3);

	private ConstructionOwnershipRestartChecks() { }

	public static int run(ServerLevel level, boolean restart) {
		require(WORLD.equals(level.getServer().getWorldData().getLevelName()), "restart test is restricted to its own disposable world");
		int cx = SITE.getX() >> 4, cz = SITE.getZ() >> 4;
		level.setChunkForced(cx, cz, true);
		if (!level.isPositionEntityTicking(SITE)) return -1;
		if (restart) {
			int checks = verify(level);
			level.setChunkForced(cx, cz, false);
			level.getServer().saveEverything(true, true, true);
			return checks;
		}
		return prepare(level);
	}

	private static int prepare(ServerLevel level) {
		for (int dx = -6; dx <= 6; dx++) for (int dz = -3; dz <= 3; dz++) {
			BlockPos pos = SITE.offset(dx, -1, dz);
			require(level.getBlockState(pos).isAir(), "disposable platform cells initially free");
			level.setBlock(pos, Blocks.STONE.defaultBlockState(), 2);
		}
		require(level.getBlockState(BELL).isAir() && level.getBlockState(REPLACEMENT).isAir()
			&& level.getBlockState(CONTROL).isAir(), "both paid fixture devices and bell start in free cells");
		level.setBlock(BELL, Blocks.BELL.defaultBlockState(), 2);
		require(level.getBlockEntity(BELL) instanceof BellBlockEntity, "actual temporary-site bell is present");
		var stock = new SimpleContainer(new ItemStack(Items.CRAFTING_TABLE, 2));
		List<ConstructionSite.TemporaryBlock> written = new ArrayList<>();
		for (BlockPos origin : List.of(SITE, SITE.west(5))) {
			var site = new ConstructionSite(origin, List.of()).waiveScaffolding();
			var result = ConstructionSite.prepare(level, site, List.of(Step.block(origin, Blocks.COBBLESTONE)),
				origin, Direction.EAST, stock);
			written.add(result.temporary().getFirst());
		}
		require(stock.isEmpty() && written.get(0).pos().equals(REPLACEMENT) && written.get(1).pos().equals(CONTROL),
			"two real paid placements made at expected cells");
		for (var item : written) require(item.ownershipToken().orElseThrow().equals(TemporarySiteOwnership.token(level, item.pos())),
			"each real work-order mark matches its separately persisted chunk mark");
		var playerTable = level.getBlockState(REPLACEMENT);
		level.setBlock(REPLACEMENT, Blocks.AIR.defaultBlockState(), 2);
		TemporarySiteOwnership.afterPlayerBreak(level, REPLACEMENT, playerTable);
		level.setBlock(REPLACEMENT, playerTable, 2);
		require(TemporarySiteOwnership.token(level, REPLACEMENT) == null && level.getBlockState(REPLACEMENT) == playerTable,
			"simulated proper break callback revoked replacement mark before identical re-placement");
		var bell = level.getBlockEntity(BELL);
		bell.setAttached(VillagerPlus.CONSTRUCTION, new ConstructionSite(SITE, written));
		bell.setChanged();
		level.getServer().saveEverything(true, true, true);
		System.out.println("VP_B02_OWNERSHIP_SAVED replacement=unmarked untouchedControl=marked paidTables=2");
		return 5;
	}

	private static int verify(ServerLevel level) {
		require(level.getBlockEntity(BELL) instanceof BellBlockEntity, "same actual bell loaded after restart");
		var bell = level.getBlockEntity(BELL);
		var recorded = bell.getAttached(VillagerPlus.CONSTRUCTION);
		require(recorded != null && recorded.temporary().size() == 2, "both saved work-order rows reloaded");
		var replaced = recorded.temporary().stream().filter(row -> row.pos().equals(REPLACEMENT)).findFirst().orElseThrow();
		var control = recorded.temporary().stream().filter(row -> row.pos().equals(CONTROL)).findFirst().orElseThrow();
		require(replaced.ownershipToken().isPresent() && !replaced.ownershipToken().equals(control.ownershipToken())
			&& TemporarySiteOwnership.token(level, REPLACEMENT) == null
			&& control.ownershipToken().orElseThrow().equals(TemporarySiteOwnership.token(level, CONTROL)),
			"real JVM preserved the distinct bell tokens and the independently marked chunk state");
		var readBack = new SimpleContainer(4);
		var after = ConstructionSite.cleanup(level, recorded, readBack);
		ConstructionSite.cleanup(level, after, readBack);
		require(level.getBlockState(REPLACEMENT).is(Blocks.CRAFTING_TABLE) && level.getBlockState(CONTROL).isAir()
			&& after.temporary().isEmpty() && JobUtil.count(readBack, s -> s.is(Items.CRAFTING_TABLE)) == 1
			&& TemporarySiteOwnership.token(level, CONTROL) == null,
			"after real restart identical substitute remains and the still-owned old table refunds exactly once");
		bell.removeAttached(VillagerPlus.CONSTRUCTION);
		bell.setChanged();
		System.out.println("VP_B02_OWNERSHIP_RESTART replacementPreserved=1 otherRefund=1");
		return 4;
	}

	private static void require(boolean valid, String evidence) {
		if (!valid) throw new IllegalStateException("Construction identity restart: " + evidence);
	}
}
