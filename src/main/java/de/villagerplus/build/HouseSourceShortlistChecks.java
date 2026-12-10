package de.villagerplus.build;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;

/** Actual ordering parity (including ties), plus query-count evidence, not a TPS or wall-time benchmark. */
public final class HouseSourceShortlistChecks {
	private HouseSourceShortlistChecks() { }

	public static int run() {
		Random random = new Random(9442L);
		int checks = 0;
		for (int round = 0; round < 512; round++) {
			BlockPos site = new BlockPos(random.nextInt(8)-4,random.nextInt(6)-3,random.nextInt(8)-4);
			List<BlockPos> beds = new ArrayList<>();
			int count = round < 12 ? round : random.nextInt(250);
			for (int i = 0; i < count; i++) beds.add(site.offset(random.nextInt(17)-8,random.nextInt(5)-2,random.nextInt(17)-8));
			var sorted = beds.stream().sorted(Comparator.comparingDouble(bed -> bed.distSqr(site))).limit(6).toList();
			var selected = HouseTemplateSelectionCache.nearest(beds,bed->bed.distSqr(site));
			if (!selected.equals(sorted)) throw new IllegalStateException("nearest house source parity on round " + round);
			checks++;
		}
		List<BlockPos> spread = new ArrayList<>();
		for (int i = 0; i < 2048; i++) spread.add(new BlockPos(random.nextInt(301)-150,random.nextInt(41),random.nextInt(301)-150));
		var prior = new AtomicInteger();
		var current = new AtomicInteger();
		var sorted = spread.stream().sorted(Comparator.comparingDouble(bed -> {
			prior.incrementAndGet();
			return bed.distSqr(BlockPos.ZERO);
		})).limit(6).toList();
		var selected = HouseTemplateSelectionCache.nearest(spread,bed -> {
			current.incrementAndGet();
			return bed.distSqr(BlockPos.ZERO);
		});
		if (!selected.equals(sorted) || current.get() != spread.size() || prior.get() <= 2*current.get()) {
			throw new IllegalStateException("distance query count " + prior.get() + " -> " + current.get());
		}
		System.out.println("VP_G09_NEAREST oldDistanceCalls="+prior.get()+" newDistanceCalls="+current.get()+" candidates="+spread.size());
		return checks+1;
	}
}
