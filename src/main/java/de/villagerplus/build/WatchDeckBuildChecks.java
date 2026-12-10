package de.villagerplus.build;

import de.villagerplus.VillagerPlus;
import de.villagerplus.job.ButcherChecks;
import de.villagerplus.job.Ctx;
import de.villagerplus.job.GuardDuty;
import de.villagerplus.job.JobManager;
import de.villagerplus.job.JobUtil;
import de.villagerplus.village.Lager;
import de.villagerplus.village.Specials;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.Villages;
import de.villagerplus.village.ZonePolicy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;

/** Production admission, payment and persistence on a loaded controlled development fixture. */
public final class WatchDeckBuildChecks {
	private static final BlockPos SITE = new BlockPos(30504, 281, 30504);
	private static final Direction UP = Direction.SOUTH;
	private WatchDeckBuildChecks() { }

	public static int run(ServerLevel level) {
		if (!ButcherChecks.prepareEntityTickingFixture(level, SITE)) return -1;
		var original = new LinkedHashMap<BlockPos, BlockState>();
		var plan = WatchDeckLayout.atCenter(null, SITE, UP);
		var costs = WatchDeckLayout.requiredItems(plan);
		var bell = SITE.north(10);
		var chest = bell.east(2);
		var warehouse = bell.west(18); // clear the watch deck plus the warehouse reservation margin
		var pairLeft = bell.east(4);
		var pairRight = pairLeft.east();
		Villager mason = null;
		int count = 0;
		try {
			for (int x = -20; x <= 8; x++) for (int z = -13; z <= 9; z++)
				put(level, SITE.offset(x, -1, z), Blocks.STONE.defaultBlockState(), original);
			put(level, bell, Blocks.BELL.defaultBlockState(), original);
			put(level, chest, Blocks.CHEST.defaultBlockState(), original);
			put(level, warehouse, Blocks.BARREL.defaultBlockState(), original);
			var chestState = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH);
			put(level, pairLeft, chestState.setValue(ChestBlock.TYPE, ChestType.LEFT), original);
			put(level, pairRight, chestState.setValue(ChestBlock.TYPE, ChestType.RIGHT), original);
			var be = (BellBlockEntity) level.getBlockEntity(bell);
			var ref = new VillageRef(bell, be.getAttachedOrCreate(VillagerPlus.VILLAGE), be);
			var registrations = ref.data().extra.lagerChests;
			ref.data().chest = java.util.Optional.of(pairRight);
			registrations.addAll(List.of(pairLeft, pairRight, pairLeft));
			Container pair = Lager.publicContainerAt(level, pairLeft);
			require(pair != null && pair.getContainerSize() == 54, "fixture creates one physical double chest");
			pair.setItem(0, new ItemStack(Items.COBBLESTONE, 2));
			Container once = Lager.constructionStock(level, ref);
			require(once != null && once.getContainerSize() == 54 && count(once, Items.COBBLESTONE) == 2,
				"left, right, repeated registration and central alias count one double chest once");
			count++;
			var otherHalf = level.getBlockEntity(pairRight);
			otherHalf.setAttached(VillagerPlus.OWNER, java.util.UUID.randomUUID());
			require(Lager.constructionStock(level, ref) == null && count(pair, Items.COBBLESTONE) == 2,
				"foreign-owner marker on a single half excludes all aliases without debiting its stock");
			count++;
			otherHalf.removeAttached(VillagerPlus.OWNER);
			registrations.clear();
			registrations.addAll(List.of(warehouse, warehouse));
			ref.data().extra.lager = java.util.Optional.of(warehouse);
			// A real local chest exists, but this village has no available registered centre.
			var remote = bell.offset(100000, 0, 100000);
			ref.data().chest = java.util.Optional.of(remote);
			Container excludedCenter = Lager.publicStorageContainerAt(level, chest);
			require(excludedCenter != null, "unregistered nearby chest exists");
			excludedCenter.setItem(0, new ItemStack(Items.COBBLESTONE, 4));
			Container box = Lager.publicStorageContainerAt(level, warehouse);
			require(ref.chest(level) == null && Lager.combined(level, ref) == null
					&& box != null && Lager.constructionStock(level, ref) == box
					&& !de.villagerplus.world.LoadedColumns.ready(level, remote),
				"only the registered warehouse is usable; the unavailable centre is neither loaded nor replaced");
			count++;
			require(WatchDeckSites.admissible(level, ref, SITE, UP),
				"loaded flat dry site is a candidate with no generated or player building");
			count++;

			be.setAttached(VillagerPlus.ZONES,
				List.of(new ZonePolicy.Zone("watchdeck-fixture", "protected", SITE.getX(), SITE.getZ(), SITE.getX(), SITE.getZ())));
			require(!WatchDeckSites.admissible(level, ref, SITE, UP),
				"registered protected land is not a candidate");
			be.removeAttached(VillagerPlus.ZONES);
			var obstruction = plan.watchFeet().above();
			put(level, obstruction, Blocks.DIAMOND_BLOCK.defaultBlockState(), original);
			require(!WatchDeckSites.admissible(level, ref, SITE, UP) && level.getBlockState(obstruction).is(Blocks.DIAMOND_BLOCK),
				"a headspace obstruction is not selected or removed");
			level.setBlock(obstruction, original.remove(obstruction), 2);
			count += 2;

			require(!Builder.requestWatchDeck(level, ref, SITE, UP) && ref.data().activeBuildProjectCount() == 0,
				"unfunded deck is not admitted");
			count++;
			for (Step step : plan.steps()) {
				var previous = level.getBlockState(step.pos());
				require(previous.isAir() && level.getBlockEntity(step.pos()) == null
					&& original.putIfAbsent(step.pos(), previous) == null, "fixture prepares only clean deck cells");
			}
			int slot = 0;
			for (var cost : costs.entrySet()) box.setItem(slot++, new ItemStack(cost.getKey(), cost.getValue()));
			var warehouseBlock = level.getBlockEntity(warehouse);
			warehouseBlock.setAttached(VillagerPlus.OWNER, java.util.UUID.randomUUID());
			require(!Builder.requestWatchDeck(level, ref, SITE, UP) && ref.data().activeBuildProjectCount() == 0
					&& costs.entrySet().stream().allMatch(entry -> count(box, entry.getKey()) == entry.getValue()),
				"public funding cannot be obtained from a private registered warehouse");
			count++;
			warehouseBlock.removeAttached(VillagerPlus.OWNER);
			require(Builder.requestWatchDeck(level, ref, SITE, UP) && ref.data().activeBuildProjectCount() == 1
				&& !Specials.has(ref, Blueprints.WATCH_DECK), "one warehouse-funded project is registered but not a finished post");
			require(!Builder.requestWatchDeck(level, ref, SITE.east(7), UP)
				&& ref.data().activeBuildProjectCount() == 1, "a second deck cannot crowd out the pending plan");
			count += 2;
			require(WatchDeckSites.stillReserved(level, ref, SITE, UP), "the exact active reservation does not block itself");
			be.setAttached(VillagerPlus.ZONES,
				List.of(new ZonePolicy.Zone("watchdeck-live-protection", "protected", SITE.getX(), SITE.getZ(), SITE.getX(), SITE.getZ())));
			require(!WatchDeckSites.stillReserved(level, ref, SITE, UP), "new protection blocks even a live deck reservation");
			be.removeAttached(VillagerPlus.ZONES);
			count += 2;

			mason = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
			require(mason != null, "fixture mason exists");
			var stand = plan.entry().north(2);
			mason.setPos(stand.getX() + 0.5, stand.getY(), stand.getZ() + 0.5);
			mason.setNoAi(true);
			mason.addTag("vp090_fixture");
			mason.setVillagerData(mason.getVillagerData().withProfession(level.registryAccess(), VillagerProfession.MASON).withLevel(2));
			require(level.addFreshEntity(mason), "fixture mason is loaded");
			mason.setOnGround(true);
			Villages.bindResident(level, ref, mason, null);
			var state = JobManager.state(mason);
			var mem = mason.getAttachedOrCreate(VillagerPlus.MEMORY);
			long start = level.getGameTime();
			var first = plan.steps().getFirst().pos();
			level.setBlock(first, Blocks.DIAMOND_BLOCK.defaultBlockState(), 2);
			Builder.tick(new Ctx(level, mason, state, mem, ref, start), true);
			require(level.getBlockState(first).is(Blocks.DIAMOND_BLOCK) && !Specials.has(ref, Blueprints.WATCH_DECK)
				&& ref.data().buildProject(SITE).filter(project -> project.step() == 0).isPresent(),
				"live construction waits rather than counting or overwriting an intervening block");
			level.setBlock(first, Blocks.AIR.defaultBlockState(), 2);
			count++;

			int targetedStandAdjustments = 0, dispatches = 0;
			boolean cursorRestored = false, deliveredStandaloneCargo = false;
			for (int i = 0; i < 96 && !Specials.has(ref, Blueprints.WATCH_DECK); i++) {
				dispatches++;
				var ctx = new Ctx(level, mason, state, mem, ref, start + 80L * (i + 1));
				if (SITE.equals(de.villagerplus.job.BuildHaul.carriedProject(ctx))) {
					// The production dispatcher prioritizes this exact path after a real pickup.
					// Calling Builder.tick again would bypass that route and hide a stalled deck.
					require(Builder.deliverConstructionCargo(ctx), "active standalone deck accepts its cargo through the normal continuation");
					if (de.villagerplus.job.BuildHaul.carriedProject(ctx) == null) deliveredStandaloneCargo = true;
				} else Builder.tick(ctx, true);
				var active = ref.data().buildProject(SITE);
				if (!cursorRestored && active.isPresent() && active.get().step() > 0) {
					int cursor = active.get().step();
					var snapshot = be.saveWithFullMetadata(level.registryAccess());
					var stagedCopy = BlockEntity.loadStatic(bell, level.getBlockState(bell), snapshot, level.registryAccess());
					require(stagedCopy instanceof BellBlockEntity, "partial paid project bell saves");
					var copiedRef = new VillageRef(bell, stagedCopy.getAttachedOrCreate(VillagerPlus.VILLAGE), stagedCopy);
					Builder.forgetStepsForCheck(SITE);
					var replay = Builder.stepsForCheck(level, copiedRef, SITE, UP);
					require(copiedRef.data().buildProject(SITE).filter(project -> project.step() == cursor).isPresent()
						&& replay != null && replay.size() == plan.steps().size()
						&& java.util.stream.IntStream.range(0, replay.size()).allMatch(n -> replay.get(n).pos().equals(plan.steps().get(n).pos())
							&& replay.get(n).item() == plan.steps().get(n).item()),
						"partial NBT cursor restores the exact same paid geometry without palette cache");
					cursorRestored = true;
				}

				var walk = mason.getBrain().getMemory(MemoryModuleType.WALK_TARGET);
				if (walk.isPresent() && targetedStandAdjustments < 60) {
					BlockPos dest = walk.get().getTarget().currentBlockPosition();
					// Only native-requested destinations on our own prepared test floor, now including the separate warehouse.
					int dx = dest.getX()-SITE.getX(), dz = dest.getZ()-SITE.getZ();
					if (!mason.blockPosition().equals(dest) && dx >= -20 && dx <= 8 && dz >= -13 && dz <= 9
						&& dest.getY() == SITE.getY() && Builder.safeWorkFloor(level, dest)
						&& !plan.steps().stream().anyMatch(step -> step.pos().equals(dest))) {
						// This fixture verifies real Builder transactions, not the physical workplace commute.
						System.out.println("VP_WATCHDECK_FIXTURE_STAND activity="+state.activity+" from="+mason.blockPosition()+" dest="+dest);
						mason.teleportTo(dest.getX()+0.5, dest.getY(), dest.getZ()+0.5);
						mason.setOnGround(true);
						targetedStandAdjustments++;
					}
				}
			}
			BlockPos marked = Specials.get(ref, Blueprints.WATCH_DECK);
			System.out.println("VP_WATCHDECK_PAID dispatches="+dispatches+" start="+start+" standAdjustments="+targetedStandAdjustments
				+" active="+ref.data().activeBuildProjectCount()+" step="+ref.data().planStep+" activity="+state.activity+" marker="+marked
				+" available="+costs.keySet().stream().map(item -> item+":"+count(box,item)).toList());
			require(cursorRestored, "observed a persisted paid non-zero cursor before completion");
			require(deliveredStandaloneCargo, "a real reserved load was delivered through the standalone continuation gate");
			count+=2;
			require(plan.watchFeet().equals(marked) && GuardDuty.isTowerPost(level, marked),
				"real Builder finalizes the exact walkable post");
			for (Step step : plan.steps()) {
				var expected = step.make().apply(Block.byItem(step.item()));
				require(level.getBlockState(step.pos()).is(expected.getBlock()), "material was placed at "+step.pos());
			}
			for (Item item : costs.keySet()) require(count(box,item) == 0, "the exact reserved warehouse cost was consumed for "+item);
			require(count(excludedCenter, Items.COBBLESTONE) == 4 && count(pair, Items.COBBLESTONE) == 2
					&& ref.data().chest.orElseThrow().equals(remote) && ref.chest(level) == null
					&& !de.villagerplus.world.LoadedColumns.ready(level, remote),
				"ordinary paid construction consumes only the warehouse shipment and does not recreate or load the centre");
			count++;
			require(!ref.data().wellBuilt, "finishing deck does not mark the well");
			require(marked.equals(GuardDuty.registeredWatchPost(level, ref)) && GuardDuty.posts(level, ref).contains(marked),
				"the ordinary guard reads the village's paid post as a destination");
			var lamp = plan.lantern();
			var lampState = level.getBlockState(lamp);
			level.setBlock(lamp, Blocks.AIR.defaultBlockState(), 2);
			require(GuardDuty.registeredWatchPost(level, ref) == null && Specials.has(ref, Blueprints.WATCH_DECK),
				"a broken paid post stays identified for repair but no longer qualifies as a watch destination");
			level.setBlock(lamp, lampState, 2);
			count += 5;

			var saved = be.saveWithFullMetadata(level.registryAccess());
			var loaded = BlockEntity.loadStatic(bell, level.getBlockState(bell), saved, level.registryAccess());
			require(loaded instanceof BellBlockEntity copy
				&& plan.watchFeet().equals(Specials.get(new VillageRef(bell, copy.getAttachedOrCreate(VillagerPlus.VILLAGE), copy), Blueprints.WATCH_DECK)),
				"ordinary bell save/reload preserves the village's actual post marker");
			count++;
			return count;
		} finally {
			if (mason != null) { Villages.forget(mason.getUUID()); mason.discard(); }
			for (var entry : new ArrayList<>(original.entrySet()).reversed()) level.setBlock(entry.getKey(), entry.getValue(), 2);
			Lager.invalidate();
			ButcherChecks.releaseEntityTickingFixture(level, SITE);
		}
	}

	private static int count(Container box, Item item) { return JobUtil.count(box, stack -> stack.is(item)); }
	private static void require(boolean ok, String s) {
		if (!ok) throw new IllegalStateException("WATCH DECK CHECK: " + s);
	}
	private static void put(ServerLevel level, BlockPos pos, BlockState state, Map<BlockPos, BlockState> original) {
		require(de.villagerplus.world.LoadedColumns.ready(level, pos), "fixture cell must be loaded: " + pos);
		var old = level.getBlockState(pos);
		require(old.isAir() && level.getBlockEntity(pos) == null && original.putIfAbsent(pos, old) == null,
			"fixture refuses to overwrite an existing block at " + pos);
		require(level.setBlock(pos,state,2), "fixture could not prepare its clean area");
	}
}
