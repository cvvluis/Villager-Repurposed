package de.villagerplus.job;

import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.behavior.GoToPotentialJobSite;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.level.Level;

/** Exact lease/mixin seam. Unspawned actors and in-memory values; no terrain, POI or server-clock changes. */
public final class CookPotWalkPriorityChecks {
	private CookPotWalkPriorityChecks() { }

	public static int run(ServerLevel level) {
		Villager worker = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
		Villager bystander = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
		if (worker == null || bystander == null) throw new IllegalStateException("G07 pot authority fixture actors");
		var brain = worker.getBrain();
		brain.getActiveActivities().clear();
		brain.getActiveActivities().add(Activity.WORK);
		BlockPos pot = new BlockPos(4, 201, 4), stand = pot.east(8);
		GlobalPos potential = GlobalPos.of(level.dimension(), pot);
		GlobalPos other = GlobalPos.of(level.dimension(), pot.north(3));
		long now = level.getGameTime();
		var nativeStep = new NativeStep();
		int checks = 0;
		try {
			WalkTarget leased = seed(worker, potential, stand);
			CookPotWalkPriority.claim(level, worker, potential);
			check(CookPotWalkPriority.yieldExactPotentialWalk(level, worker, now), "exact WORK walk has current authority");
			check(nativeStep.run(level, worker, now) == leased && memory(worker).equals(potential),
				"actual native tick leaves exact recipe walk and independent POI claim untouched");
			checks += 2;

			seed(bystander, potential, stand);
			check(nativeStep.run(level, bystander, now).getTarget().currentBlockPosition().equals(pot)
				&& memory(bystander).equals(potential), "same kitchen POI does not acquire another resident's authority");
			checks++;

			WalkTarget replacement = new WalkTarget(stand, 0.45F, 1);
			brain.setMemory(MemoryModuleType.WALK_TARGET, replacement);
			check(replacement != leased && nativeStep.run(level, worker, now).getTarget().currentBlockPosition().equals(pot),
				"different WALK_TARGET object with identical coordinates no longer cancels actual vanilla claim walk");
			brain.setMemory(MemoryModuleType.WALK_TARGET, leased);
			check(!CookPotWalkPriority.yieldExactPotentialWalk(level, worker, now),
				"old WALK_TARGET object cannot resurrect an invalidated lease");
			checks += 2;

			leased = seed(worker, potential, stand);
			CookPotWalkPriority.claim(level, worker, potential);
			brain.setMemory(MemoryModuleType.POTENTIAL_JOB_SITE, other);
			check(nativeStep.run(level, worker, now).getTarget().currentBlockPosition().equals(other.pos())
				&& memory(worker).equals(other), "changed exact potential position resumes native walk to the new claim");
			brain.setMemory(MemoryModuleType.POTENTIAL_JOB_SITE, potential);
			brain.setMemory(MemoryModuleType.WALK_TARGET, leased);
			check(!CookPotWalkPriority.yieldExactPotentialWalk(level, worker, now),
				"restoring old POI and walk after replacement does not resurrect authority");
			checks += 2;

			seed(worker, potential, stand);
			CookPotWalkPriority.claim(level, worker, potential);
			var otherDimension = GlobalPos.of(level.dimension().equals(Level.NETHER) ? Level.OVERWORLD : Level.NETHER, pot);
			brain.setMemory(MemoryModuleType.POTENTIAL_JOB_SITE, otherDimension);
			check(!CookPotWalkPriority.yieldExactPotentialWalk(level, worker, now) && memory(worker).equals(otherDimension),
				"same coordinates in another dimension lose authority without clearing the claim");
			checks++;

			leased = seed(worker, potential, stand);
			CookPotWalkPriority.claim(level, worker, potential);
			check(nativeStep.run(level, worker, now + 11) == leased, "exact lease survives strictly before its expiry");
			check(nativeStep.run(level, worker, now + 12).getTarget().currentBlockPosition().equals(pot)
				&& memory(worker).equals(potential), "12th tick expires lease and restores ordinary vanilla routing");
			checks += 2;

			for (Activity interruption : new Activity[]{Activity.REST, Activity.RAID, Activity.PRE_RAID,
					Activity.PANIC, Activity.HIDE, Activity.FIGHT}) {
				leased = seed(worker, potential, stand);
				CookPotWalkPriority.claim(level, worker, potential);
				// Keep WORK set to prove even a stale positive activity does not override emergency/rest.
				brain.getActiveActivities().add(interruption);
				check(!CookPotWalkPriority.yieldExactPotentialWalk(level, worker, now)
					&& brain.getMemory(MemoryModuleType.WALK_TARGET).orElseThrow() == leased
					&& memory(worker).equals(potential), interruption + " invalidates without touching native memory");
				brain.getActiveActivities().remove(interruption);
				check(!CookPotWalkPriority.yieldExactPotentialWalk(level, worker, now),
					interruption + " cannot resume the stale authority after returning to WORK");
				checks += 2;
			}

			seed(worker, potential, pot);
			CookPotWalkPriority.claim(level, worker, potential);
			check(!CookPotWalkPriority.yieldExactPotentialWalk(level, worker, now)
				&& nativeStep.run(level, worker, now).getTarget().currentBlockPosition().equals(pot),
				"walking toward the claimed pot itself never takes alternate-walk authority");
			return checks + 1;
		} finally {
			CookPotWalkPriority.clear(worker);
			CookPotWalkPriority.clear(bystander);
		}
	}

	private static WalkTarget seed(Villager worker, GlobalPos potential, BlockPos stand) {
		WalkTarget walk = new WalkTarget(stand, 0.45F, 1);
		worker.getBrain().setMemory(MemoryModuleType.POTENTIAL_JOB_SITE, potential);
		worker.getBrain().setMemory(MemoryModuleType.WALK_TARGET, walk);
		return walk;
	}

	private static GlobalPos memory(Villager worker) {
		return worker.getBrain().getMemory(MemoryModuleType.POTENTIAL_JOB_SITE).orElseThrow();
	}

	/** Exposes the mapped protected vanilla tick, including the production mixin. Does not start a vanilla activity. */
	private static final class NativeStep extends GoToPotentialJobSite {
		NativeStep() { super(0.5F); }
		WalkTarget run(ServerLevel level, Villager worker, long now) {
			super.tick(level, worker, now);
			return worker.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElseThrow();
		}
	}

	private static void check(boolean good, String message) {
		if (!good) throw new IllegalStateException("G07 pot authority: " + message);
	}
}
