package de.villagerplus.job;

import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.core.GlobalPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.schedule.Activity;
import org.jspecify.annotations.Nullable;

/** A short resident-local lease on one exact published recipe walk, never on a POI claim itself. */
public final class CookPotWalkPriority {
	private static final long WALK_LEASE_TICKS = 12L;
	private static final AttachmentType<Lease> LEASE =
		AttachmentRegistry.create(Identifier.fromNamespaceAndPath("villagerplus", "cook_pot_walk_priority"));
	private record Lease(GlobalPos potential, WalkTarget walk, long from, long expires) { }
	private CookPotWalkPriority() { }

	static @Nullable GlobalPos potential(ServerLevel level, Villager villager) {
		var potential = villager.getBrain().getMemory(MemoryModuleType.POTENTIAL_JOB_SITE).orElse(null);
		return potential != null && potential.dimension().equals(level.dimension()) ? potential : null;
	}

	static void clear(Villager villager) {
		if (villager.hasAttached(LEASE)) villager.removeAttached(LEASE);
	}

	static void claim(ServerLevel level, Villager villager, GlobalPos potential) {
		var walk = villager.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
		if (walk == null || walk.getTarget().currentBlockPosition().equals(potential.pos())) return;
		long now = level.getGameTime();
		villager.setAttached(LEASE, new Lease(potential, walk, now, now + WALK_LEASE_TICKS));
	}

	public static boolean yieldExactPotentialWalk(ServerLevel level, Villager villager, long now) {
		Lease lease = villager.getAttached(LEASE);
		if (lease == null) return false;
		var brain = villager.getBrain();
		if (now < lease.from() || now >= lease.expires() || !lease.potential().equals(potential(level, villager))
			|| brain.getMemory(MemoryModuleType.WALK_TARGET).orElse(null) != lease.walk()
			|| !(brain.isActive(Activity.WORK) || brain.isActive(Activity.IDLE))
			|| brain.isActive(Activity.PANIC) || brain.isActive(Activity.RAID) || brain.isActive(Activity.PRE_RAID)
			|| brain.isActive(Activity.HIDE) || brain.isActive(Activity.FIGHT) || brain.isActive(Activity.REST)) {
			clear(villager);
			return false;
		}
		return true;
	}
}
