package de.villagerplus.job;

import de.villagerplus.VillagerPlus;
import de.villagerplus.dev.Checks090;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Isolated development fixture for golem triage and physical material spending. */
public final class SmithGolemChecks {
	private SmithGolemChecks() { }

	public static int run(ServerLevel level, BlockPos center) {
		Map<BlockPos, BlockState> before = new LinkedHashMap<>();
		Villager smith = null;
		IronGolem low = null, yard = null, occluded = null;
		try {
			for (int x = -4; x <= 10; x++) for (int z = -4; z <= 4; z++)
				write(level, before, center.offset(x, -1, z), Blocks.STONE.defaultBlockState());
			// A low chamber, no stairs or path from the supported surface.
			BlockPos bottom = center.offset(3, -13, 0);
			for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++)
				for (int y = -1; y <= 3; y++) if (y == -1 || y == 3 || Math.abs(x) == 2 || Math.abs(z) == 2)
					write(level, before, bottom.offset(x, y, z), Blocks.STONE.defaultBlockState());

			smith = EntityTypes.VILLAGER.spawn(level, center, EntitySpawnReason.COMMAND);
			low = EntityTypes.IRON_GOLEM.spawn(level, bottom, EntitySpawnReason.COMMAND);
			yard = EntityTypes.IRON_GOLEM.spawn(level, center.east(6), EntitySpawnReason.COMMAND);
			if (smith == null || low == null || yard == null) throw new IllegalStateException("Could not spawn golem triage fixture");
			smith.setOnGround(true);
			low.setNoAi(true); low.setHealth(50);
			yard.setNoAi(true); yard.setHealth(95);
			JobState state = new JobState();
			var memory = smith.getAttachedOrCreate(VillagerPlus.MEMORY);
			smith.getInventory().setItem(0, new ItemStack(Items.IRON_INGOT, 2));
			long now = level.getGameTime();
			SmithJob job = new SmithJob();
			boolean walking = job.primary(new Ctx(level, smith, state, memory, null, now));
			var walk = smith.getBrain().getMemory(MemoryModuleType.WALK_TARGET);
			Checks090.assertEquipment(walking && walk.isPresent()
				&& walk.get().getTarget().currentBlockPosition().getY() == center.getY()
				&& low.getHealth() == 50 && yard.getHealth() == 95 && smith.getInventory().getItem(0).getCount() == 2,
				"golem triage selects a path to the less injured surface golem without healing or spending from afar");

			boolean initiallyDeferred = SmithGolemCare.deferred(new Ctx(level, smith, state, memory, null, now+1), low);

			BlockPos approach = center.east(4);
			smith.teleportTo(approach.getX()+.5, approach.getY(), approach.getZ()+.5);
			smith.setOnGround(true);
			Checks090.assertEquipment(job.primary(new Ctx(level, smith, state, memory, null, now+20))
				&& low.getHealth() == 50 && yard.getHealth() > 95 && smith.getInventory().getItem(0).getCount() == 1,
				"repair on arrival heals only the reachable golem and spends one real ingot");
			Checks090.assertEquipment(initiallyDeferred
				&& !SmithGolemCare.deferred(new Ctx(level, smith, state, memory, null, now+399), low),
				"an incomplete golem route is deferred briefly, not rejected permanently");

			yard.setHealth(yard.getMaxHealth());
			Checks090.assertEquipment(!job.primary(new Ctx(level, smith, state, memory, null, now+400))
				&& low.getHealth() == 50 && smith.getInventory().getItem(0).getCount() == 1,
				"only an inaccessible low golem yields the primary slot without spending");

			// An opaque wall in a separate case: range alone never authorizes repair.
			BlockPos barrier = center.west(1);
			for (int y = 0; y <= 2; y++) for (int z = -2; z <= 2; z++)
				write(level, before, barrier.offset(0,y,z), Blocks.STONE.defaultBlockState());
			smith.teleportTo(center.getX()+.5,center.getY(),center.getZ()+.5);
			smith.setOnGround(true);
			occluded = EntityTypes.IRON_GOLEM.spawn(level, center.west(2), EntitySpawnReason.COMMAND);
			if (occluded == null) throw new IllegalStateException("Could not spawn occluded golem fixture");
			occluded.setNoAi(true); occluded.setHealth(80);
			var wallState = new JobState();
			job.primary(new Ctx(level, smith, wallState, memory, null, now+1000));
			Checks090.assertEquipment(occluded.getHealth() == 80 && smith.getInventory().getItem(0).getCount() == 1,
				"the smith cannot repair or spend an ingot through an opaque wall even inside range");
			for (int y = 0; y <= 2; y++) write(level, before, barrier.above(y), Blocks.AIR.defaultBlockState());
			Checks090.assertEquipment(job.primary(new Ctx(level, smith, wallState, memory, null, now+1600))
				&& occluded.getHealth() > 80 && smith.getInventory().getItem(0).isEmpty(),
				"a golem behind a previously blocked sight line remains eligible once a real opening exists");
			return 6;
		} finally {
			if (occluded != null) occluded.discard();
			if (yard != null) yard.discard();
			if (low != null) low.discard();
			if (smith != null) { JobUtil.clearLongRoute(smith); smith.discard(); }
			before.forEach((p, state) -> level.setBlock(p, state, 2));
		}
	}

	private static void write(ServerLevel level, Map<BlockPos, BlockState> before, BlockPos p, BlockState state) {
		level.getChunkAt(p);
		before.putIfAbsent(p.immutable(), level.getBlockState(p));
		level.setBlock(p, state, 2);
	}
}
