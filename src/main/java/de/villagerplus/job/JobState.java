package de.villagerplus.job;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;

/** Fluechtiger Laufzeit-Zustand eines Jobs (geht beim Neustart bewusst verloren). */
public class JobState {
 public int builderRelocations;
 public de.villagerplus.village.Roads.Repair roadRepair;
 public long roadScanAt;
 public long roadBuildScanAt;
 public boolean roadBuilding;
 public long nextHousing;
	/** Rotierendes Wellbeing-Arbeitsviertel pro tatsaechlichem Berufsversuch (unabhaengig von Weltzeit). */
	public int workQuarterCursor;
	/** Nach einer Aktion: bis dahin passiert nichts. */
	public long cooldownUntil;
	/** Pro Teilaufgabe (0 = primaer, 1 = sekundaer): bis dahin wurde nichts zu tun gefunden. */
	public final long[] idleUntil = new long[2];
	/**
	 * Negative memo for recipe-heavy work searches: a search that found nothing for a given input fingerprint is not
	 * repeated until the fingerprint changes, the recipes reload, or {@link #NO_WORK_TTL} ticks pass.
	 */
	private final java.util.HashMap<String, long[]> noWork = new java.util.HashMap<>();
	public static final long NO_WORK_TTL = 100;

	/** true = the same search already came up empty for this fingerprint recently; skip it. */
	public boolean knownNoWork(String key, int fingerprint, long now) {
		long[] memo = noWork.get(key);
		return memo != null && memo[0] == fingerprint && memo[1] == de.villagerplus.village.RecipeIndex.generation()
			&& now >= memo[2] - NO_WORK_TTL && now < memo[2];
	}

	public void rememberNoWork(String key, int fingerprint, long now) {
		if (noWork.size() > 64) noWork.clear();
		noWork.put(key, new long[] {fingerprint, de.villagerplus.village.RecipeIndex.generation(), now + NO_WORK_TTL});
	}

	public void forgetNoWork(String key) {
		noWork.remove(key);
	}

	/** Cheap content hash of a container: item, count and components of every non-empty slot. */
	public static int fingerprint(net.minecraft.world.Container box) {
		int h = box.getContainerSize();
		for (int slot = 0; slot < box.getContainerSize(); slot++) {
			net.minecraft.world.item.ItemStack stack = box.getItem(slot);
			if (stack.isEmpty()) continue;
			h = 31 * h + slot;
			h = 31 * h + stack.getItem().hashCode();
			h = 31 * h + stack.getCount();
			h = 31 * h + stack.getComponents().hashCode();
		}
		return h;
	}
	private static final long CONSTRUCTION_STAND_RETRY_TICKS = 64L;
	private record ConstructionStandMiss(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,
			BlockPos project, BlockPos worker, int step, long at) { }
	private ConstructionStandMiss constructionStandMiss;

	/** A failed exact construction-stand search is cheap to retry after movement or a short world-change window. */
	public boolean waitsForConstructionStand(net.minecraft.server.level.ServerLevel level, BlockPos project, BlockPos worker, int step, long now) {
		var miss = constructionStandMiss;
		return miss != null && miss.dimension().equals(level.dimension()) && miss.project().equals(project)
			&& miss.worker().equals(worker) && miss.step() == step && now >= miss.at() && now - miss.at() < CONSTRUCTION_STAND_RETRY_TICKS;
	}

	public void noteConstructionStandMiss(net.minecraft.server.level.ServerLevel level, BlockPos project, BlockPos worker, int step, long now) {
		constructionStandMiss = new ConstructionStandMiss(level.dimension(), project.immutable(), worker.immutable(), step, now);
	}

	public void clearConstructionStandMiss() {
		constructionStandMiss = null;
	}

	/** A timber-route witness is deliberately runtime-only; keep its watermark even after expiry. */
	record TimberRouteClaim(net.minecraft.server.level.ServerLevel level, BlockPos root, BlockPos waypoint,
			net.minecraft.world.entity.npc.villager.VillagerData professionState, double closest, long progressedAt) { }
	TimberRouteClaim timberRouteClaim;

	/** B01: next tick a profession may retry replacing its missing work block (not persisted). */
	public long workBlockIdleUntil;
	KitchenVessels.Need vesselDelivery;
	FishingAccess.Spot fishingSpot;
	net.minecraft.server.level.ServerLevel fishingLevel;
	java.util.LinkedHashMap<BlockPos, Long> fishingRetry;
	long fishingWalkSince;
	long fishingWalkBudget;
	public BlockPos target;
	BlockPos harvestStand;
	/** First work check with a small crop load; ripening/blocked crops must not hold that load indefinitely. */
	long cropBatchStartedAt = Long.MIN_VALUE;
	private java.util.LinkedHashMap<BlockPos, Long> harvestRetry;

	boolean waitingToRetryHarvest(BlockPos cropPos, long now) {
		return harvestRetry != null && now < harvestRetry.getOrDefault(cropPos, Long.MIN_VALUE);
	}

	void delayHarvestRetry(BlockPos cropPos, long retryAt) {
		if (harvestRetry == null) harvestRetry = new java.util.LinkedHashMap<>();
		if (harvestRetry.size() >= 16 && !harvestRetry.containsKey(cropPos)) harvestRetry.pollFirstEntry();
		harvestRetry.put(cropPos.immutable(), retryAt);
	}
	/** Runtime-only target while a farmer walks to a safe wild-grass seed source. */
	public BlockPos forageTarget;
	/** Next game time at which a forager may run the wide (far meadow) seed-grass search again. */
	public long forageFarSearchAt;
	/** Game time of this forager's latest seed-grass roll (a forager that has stopped rolling delivers what it carries). */
	public long forageLastRollAt;
	/** Last safe grass patch that yielded no seeds; avoid immediately retrying the same low-yield spot. */
	public BlockPos forageRejectedTarget;
	public Entity targetEntity;
	public long walkStart;
	/** Next small-radius search for player-thrown offerings. */
	long nextOfferedItemScan;
	/** A nearby player drop the resident is currently walking toward (runtime only). */
	public ItemEntity offeredItemTarget;
	/** Start time for abandoning a drop that cannot be reached. */
	public long offeredItemTargetSince;
	/** Expires the item entity claim if this resident becomes unavailable. */
	/** Next bounded check for food in an explicitly assigned chest. */
	public long nextAssignedMealCheckAt;
	BlockPos replantTarget;
	long replantCheckAt;
	/** Next search for bread ingredients in the public granary. */
	long granaryBreadCheckAt;
	public long chestCheckAt;
	public long lightAt;
	/** Cached public tool-shed chest while the lamplighter fetches a real shovel for saved-road repair. */
	public BlockPos pathShovelSource;
	public long buildCheckAt;
	public long mineCheckAt;
	/** Cached anvil in the registered tool shed and next equipment-repair scan. */
	public BlockPos toolRepairAnvil;
	public BlockPos toolRepairStand;
	public long toolRepairCheckAt;
	public long toolRepairNextWorkAt;
	public BlockPos toolCraftBench;
	public long toolCraftScanAt;
	/** Dorfkiste war voll: bis dahin nicht erneut versuchen, Waren abzuliefern. */
	public long depositBlockedUntil;
	/** Zuletzt bekannte Fertigkeitsstufe (-1 = noch nicht gesetzt) fuer die Aufstiegsmeldung. */
	public int lastSkill = -1;
	/** Fuer die Haengen-Erkennung beim Hinlaufen. */
	public net.minecraft.world.phys.Vec3 lastPos;
	public long lastMoveAt;
	/** Seit wann der Dorfbewohner nichts Sinnvolles zu tun hat (0 = beschaeftigt); Grundlage des Job-Timeouts. */
	public long idleSince;
	/** Fehlversuche beim Hinlaufen zum selben Ziel (Anti-Haengetask: beim dritten wird abgebrochen). */
	public int stuckCount;
	/** Next patrol waypoint for custom guard/lookout jobs. */
	public int patrolIndex;
	/** Short-lived in-memory patrol route and next bounded scan time for a guard. */
	public List<BlockPos> guardPatrolPosts = List.of();
	public long guardPatrolPostsCheckAt;
	/** Unreachable tower to bypass until this guard's bounded route is refreshed. */
	public BlockPos guardDeferredTower;
	/** Raid bell cooldown, separate from the ordinary danger bell cooldown. */
	public long guardRaidAlarmAt;
	/** An exact watch duration, distinct from a skill-scaled job pause. */
	public long guardWatchUntil;
	public double bestDist;
	/** Bis dahin zaehlt der Dorfbewohner als arbeitender Bergmann (darf in der Mine bleiben). */
	public long miningUntil;
	/** Runtime-only ownership of a mine approach between regular worker polls, never saved. */
	Mining.MineIngress mineIngress;
	public long woodCheckAt;
	/** Bau wartet auf Material: bis dahin wird die (teure) Materialpruefung nicht wiederholt. */
	public long materialWaitUntil;
	/** Runtime-only route cache for the current construction-material pickup; the item-stack marker survives reloads. */
	public BlockPos buildHaulProject;
	public BlockPos buildHaulSource;
	public String buildHaulItemId = "";
	int buildHaulPriorityCursor = -1;
	long buildHaulPriorityStarted;
	long buildHaulPriorityProgress;
	BlockPos buildHaulPriorityAttemptProject;
	int buildHaulPriorityAttemptCursor = -1;
	long buildHaulPriorityAttemptAt;
	/** Werkzeug/Gegenstand, der dem Dorfbewohner gerade in der Hand gezeigt wird (Animation). */
	public net.minecraft.world.item.Item tool;
	public long toolUntil;
	public boolean holding;
	public Phase routinePhase;
	public int stage;
	public net.minecraft.world.entity.npc.villager.Villager chatPartner;
	public boolean chatInitiator;
	public long chatUntil;
	/** Stable safe meeting block chosen once for this pair, so crowd changes cannot make them orbit between spots. */
	public BlockPos chatMeetingSpot;
	public long chatCooldown;
	/** Next bounded retry after an unsuccessful nearby partner search (runtime-only). */
	public long chatSearchAt;
	public String activity = "";

	public void clearTarget() {
		target = null;
		harvestStand = null;
		targetEntity = null;
		walkStart = 0;
	}
}
