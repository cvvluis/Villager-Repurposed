package de.villagerplus.job;

import de.villagerplus.Config;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Fischer: sucht Wasser in der Naehe seines Arbeitsplatzes, angelt dort in festen Abstaenden und liefert Fische ab. */
public class FishermanJob implements Job {
	@Override
	public Predicate<ItemStack> produce() {
		return s -> s.is(ItemTags.FISHES);
	}

	@Override
	public boolean primary(Ctx c) {
		if (c.idle(0)) {
			return false;
		}
		if (JobUtil.depositSurplus(c, produce(), 4, 0)) {
			// A real delivery trip ends this fishing approach, not the delivery's own target.
			c.st().fishingSpot = null;
			return true;
		}
		JobState st = c.st();
		if (st.fishingLevel != c.level()) {
			st.fishingRetry = null;
			st.fishingSpot = null;
			st.fishingLevel = c.level();
		}
		var spot = st.fishingSpot;
		if (spot != null && !FishingAccess.usable(c, spot)) {
			defer(c, spot.water());
			st.fishingSpot = null;
			spot = null;
		}
		if (spot == null) {
			st.clearTarget();
			spot = findFishingSpot(c);
			if (spot == null) {
				c.setIdle(0, 240);
				return false;
			}
			st.fishingSpot = spot;
			st.fishingWalkSince = c.now();
			st.fishingWalkBudget = Math.clamp((long) (160 + 15 * c.v().position().distanceTo(Vec3.atBottomCenterOf(spot.stand()))), 300, 900);
		}
		if (!c.v().blockPosition().equals(spot.stand()) || !c.v().onGround()) {
			if (c.now() - st.fishingWalkSince > st.fishingWalkBudget || JobUtil.failedLongRoute(c.v(), spot.stand(), c.now())) {
				defer(c, spot.water());
				st.fishingSpot = null;
				st.clearTarget();
				c.setIdle(0, 40);
				return false;
			}
			c.setActivity("geht zum Angelplatz am Ufer");
			JobUtil.approachShared(c, spot.stand(), 0.32);
			// The ordinary reach of one block is right for stock pickup, but stops a
			// villager next to rather than on the exact dry casting stand.
			var brain = c.v().getBrain();
			var walk = brain.getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
			if (walk != null && walk.getTarget().currentBlockPosition().equals(spot.stand()) && walk.getCloseEnoughDist() != 0) {
				brain.setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(spot.stand(), walk.getSpeedModifier(), 0));
			}
			return true;
		}
		if (!FishingAccess.canCast(c, spot)) {
			defer(c, spot.water());
			st.fishingSpot = null;
			st.clearTarget();
			c.setIdle(0, 40);
			return false;
		}
		st.fishingWalkSince = c.now();
		BlockPos water = spot.water();
		c.setActivity("angelt am Wasser");
		Anim.hold(c, Items.FISHING_ROD);
		// Bis zum naechsten Fang steht der Fischer einfach da und angelt.
		JobUtil.swing(c.v());
		c.level().sendParticles(net.minecraft.core.particles.ParticleTypes.FISHING, water.getX() + 0.5, water.getY() + 1.0, water.getZ() + 0.5, 2, 0.25, 0.0, 0.25, 0.02);
		if (c.v().getRandom().nextInt(Math.max(1, (int) (Config.FISH_INTERVAL / Config.JOB_INTERVAL / Skills.speed(c.mem())))) == 0) {
			List<ItemStack> catchItems = ResourceYield.scale(c, water, List.of(roll(c)));
			if (!ResourceYield.fits(c.v().getInventory(), catchItems)) {
				c.setActivity("wartet auf freien Inventarplatz");
				return false;
			}
			for (ItemStack catchItem : catchItems) JobUtil.give(c.level(), c.v(), catchItem);
			c.level().playSound(null, water, SoundEvents.FISHING_BOBBER_SPLASH, SoundSource.NEUTRAL, 0.6F, 1.0F);
			c.mem().jobsDone++;
		}
		return true;
	}

	@Override
	public boolean secondary(Ctx c) {
		return primary(c);
	}

	private static ItemStack roll(Ctx c) {
		int r = c.v().getRandom().nextInt(100);
		if (r < 55) {
			return new ItemStack(Items.COD);
		} else if (r < 85) {
			return new ItemStack(Items.SALMON);
		} else if (r < 95) {
			return new ItemStack(Items.TROPICAL_FISH);
		}
		return new ItemStack(Items.PUFFERFISH);
	}

	private static FishingAccess.Spot findFishingSpot(Ctx c) {
		BlockPos center = c.v().blockPosition();
		GlobalPos job = c.v().getBrain().getMemory(MemoryModuleType.JOB_SITE).orElse(null);
		if (job != null && job.dimension() == c.level().dimension()) center = job.pos();
		var local = nearbyOpenWater(center, c.level().getChunkSource()::getChunkNow,
			pos -> !deferred(c, pos) && FishingAccess.potentialBank(c, pos), 8);
		var spot = FishingAccess.choose(c, local);
		if (spot != null) return spot;
		for (BlockPos rejected : local) defer(c, rejected);
		if (c.village() == null) return null;
		var wide = findWideWater(c);
		spot = FishingAccess.choose(c, wide);
		if (spot == null) for (BlockPos rejected : wide) defer(c, rejected);
		return spot;
	}

	private static void defer(Ctx c, BlockPos water) {
		if (c.st().fishingRetry == null) c.st().fishingRetry = new java.util.LinkedHashMap<>();
		var ignored = c.st().fishingRetry;
		if (ignored.size() >= 16) ignored.pollFirstEntry();
		ignored.put(water.immutable(), c.now() + 320);
	}

	private static boolean deferred(Ctx c, BlockPos water) {
		return c.st().fishingRetry != null && c.st().fishingRetry.getOrDefault(water, Long.MIN_VALUE) > c.now();
	}

	@FunctionalInterface
	interface LoadedWaterChunks {
		LevelChunk at(int x, int z);
	}

	static boolean isOpenLoadedWater(ServerLevel level, BlockPos pos) {
		LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
		return chunk != null && isOpenWater(chunk, pos);
	}

	private static boolean isOpenWater(LevelChunk chunk, BlockPos pos) {
		return chunk.getBlockState(pos).getFluidState().is(FluidTags.WATER)
			&& chunk.getBlockState(pos.above()).isAir();
	}

	/** One loaded-chunk lookup per affected column of chunks, never requesting terrain. */
	static BlockPos findNearbyOpenWater(BlockPos center, LoadedWaterChunks chunks) {
		var first = nearbyOpenWater(center, chunks, ignored -> true, 1);
		return first.isEmpty() ? null : first.getFirst();
	}

	private static List<BlockPos> nearbyOpenWater(BlockPos center, LoadedWaterChunks chunks, Predicate<BlockPos> use, int limit) {
		int r = Config.FISH_RADIUS;
		int minX = center.getX() - r, maxX = center.getX() + r;
		int minZ = center.getZ() - r, maxZ = center.getZ() + r;
		int minY = center.getY() - 3, maxY = center.getY() + 2;
		var best = new ArrayList<BlockPos>(limit);
		var order = waterOrder(center);
		for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
			for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
				LevelChunk chunk = chunks.at(cx, cz);
				if (chunk == null) continue;
				int startX = Math.max(minX, cx << 4), endX = Math.min(maxX, (cx << 4) + 15);
				int startZ = Math.max(minZ, cz << 4), endZ = Math.min(maxZ, (cz << 4) + 15);
				for (BlockPos pos : BlockPos.betweenClosed(startX, minY, startZ, endX, maxY, endZ)) {
					if (best.size() == limit && order.compare(pos, best.getLast()) >= 0) continue;
					if (isOpenWater(chunk, pos) && use.test(pos)) offer(best, order, pos, limit);
				}
			}
		}
		return best;
	}

	private static Comparator<BlockPos> waterOrder(BlockPos center) {
		return Comparator.<BlockPos>comparingDouble(p -> p.distSqr(center))
			.thenComparingInt(BlockPos::getZ).thenComparingInt(BlockPos::getY).thenComparingInt(BlockPos::getX);
	}

	private static void offer(List<BlockPos> best, Comparator<BlockPos> order, BlockPos pos, int limit) {
		int index = java.util.Collections.binarySearch(best, pos, order);
		if (index >= 0) return;
		best.add(-index - 1, pos.immutable());
		if (best.size() > limit) best.removeLast();
	}

	/** Existing wide search stays loaded only and keeps its village-relative ordering. */
	private static List<BlockPos> findWideWater(Ctx c) {
		BlockPos bell = c.village().bell();
		var best = new ArrayList<BlockPos>(8);
		var order = waterOrder(bell);
		int r = 56;
		BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
		for (int dx = -r; dx <= r; dx += 2) {
			for (int dz = -r; dz <= r; dz += 2) {
				int x = bell.getX() + dx, z = bell.getZ() + dz;
				var chunk = c.level().getChunkSource().getChunkNow(x >> 4, z >> 4);
				if (chunk == null) continue;
				int top = chunk.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, x, z);
				if (Math.abs(top - bell.getY()) > 14) continue;
				probe.set(x, top, z);
				if (best.size() == 8 && order.compare(probe, best.getLast()) >= 0) continue;
				if (isOpenWater(chunk, probe) && !deferred(c, probe) && FishingAccess.potentialBank(c, probe))
					offer(best, order, probe, 8);
			}
		}
		return best;
	}
}
