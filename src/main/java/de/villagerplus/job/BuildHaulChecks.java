package de.villagerplus.job;

import de.villagerplus.VillagerPlus;
import de.villagerplus.village.VillageData;
import de.villagerplus.village.Lager;
import de.villagerplus.village.VillageRef;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.nbt.CompoundTag;

/** Deterministic, explicitly-gated checks for real construction cargo accounting. */
public final class BuildHaulChecks {
	private BuildHaulChecks() { }

	public static int run(ServerLevel level, VillageRef ref) {
		BlockPos spawn = ref.bell().offset(2, 2, 0);
		level.getChunkAt(spawn);
		Villager carrier = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
		if (carrier == null) throw new IllegalStateException("BUILD HAUL CHECK FAILED: cannot create carrier fixture");
		carrier.setPos(spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5);
		carrier.setNoAi(true);
		if (!level.addFreshEntity(carrier)) throw new IllegalStateException("BUILD HAUL CHECK FAILED: cannot register carrier fixture");
		carrier.addTag("vp090_fixture");
		BlockPos origin = ref.bell().offset(29, 3, 17).immutable();
		BlockPos source = ref.bell().offset(-3, 0, 2).immutable();
		Ctx context = new Ctx(level, carrier, new JobState(), carrier.getAttachedOrCreate(VillagerPlus.MEMORY), ref, level.getGameTime());
		VillageData villageData = ref.data();
		List<VillageData.BuildProject> oldProjects = List.copyOf(villageData.buildProjects);
		Optional<BlockPos> oldPlanOrigin = villageData.planOrigin;
		long oldPlanProgress = villageData.planProgress;
		int oldProjectVersion = villageData.buildProjectVersion;
		List<BlockPos> oldLagerMore = List.copyOf(villageData.extra.lagerMore);
		BlockPos barrelPos = null;
		BlockState oldBarrelState = null;
		boolean barrelPlaced = false;
		int checks = 0;
		try {
			List<BlockPos> storageCandidates = new java.util.ArrayList<>();
			for (int index = 0; index < 80; index++) storageCandidates.add(new BlockPos(index, 64, 0));
			BlockPos distantStock = storageCandidates.getLast();
			check(BuildHaul.stockedSources(storageCandidates, distantStock::equals).equals(List.of(distantStock)),
				"more than 64 nearer empty storage candidates no longer hide a farther public source with demanded material"); checks++;

			barrelPos = emptyStorageFixturePos(level, ref.bell());
			oldBarrelState = level.getBlockState(barrelPos);
			BlockPos storageCenter = barrelPos.offset(-8, 0, 0).immutable();
			villageData.extra.lagerMore.add(storageCenter);
			level.setBlock(barrelPos, Blocks.BARREL.defaultBlockState(), 3);
			barrelPlaced = level.getBlockState(barrelPos).is(Blocks.BARREL);
			Container barrel = Lager.publicContainerAt(level, barrelPos);
			check(barrelPlaced && barrel != null, "registered storage fixture creates a public barrel source"); checks++;
			if (barrel != null) {
				barrel.setItem(0, new ItemStack(Items.STRIPPED_BIRCH_LOG, 1));
				check(BuildHaul.selectsSourceForCheck(context, List.of("minecraft:stripped_birch_log#1"),
					barrelPos, Items.STRIPPED_BIRCH_LOG),
					"wanted item in a public barrel eight blocks from its storage origin is discovered"); checks++;
				level.getChunkAt(origin);
				BlockPos atPickup = barrelPos.east(2);
				BlockPos footing = atPickup.below(), wall = barrelPos.east();
				var pickupPoint = net.minecraft.world.phys.Vec3.atBottomCenterOf(atPickup);
				carrier.setPos(pickupPoint.x, pickupPoint.y, pickupPoint.z);
				SimpleContainer hauledStock = new SimpleContainer(4);
				var demand = List.of("minecraft:stripped_birch_log#1");
				// The old fixture placed the worker in midair next to a floating test barrel.
				// Seeing it within range is not enough to pay for a physical pickup.
				check(level.getBlockState(footing).isAir() && barrelPos.equals(pickupCollider(context, barrelPos)),
					"the unsupported stand still has a direct real collider ray to the public barrel"); checks++;
				BuildHaul.tick(context, origin, origin, demand, true, hauledStock);
				check(barrel.getItem(0).getCount() == 1 && carrier.getInventory().isEmpty()
					&& hauledStock.isEmpty() && carrier.position().equals(pickupPoint),
					"an unsupported worker cannot debit even a registered visible public barrel"); checks++;
				BlockState oldFooting = level.getBlockState(footing), oldWall = level.getBlockState(wall),
					oldUpperWall = level.getBlockState(wall.above());
				try {
					level.setBlock(footing, Blocks.STONE.defaultBlockState(), 2);
					level.setBlock(wall, Blocks.STONE.defaultBlockState(), 2);
					level.setBlock(wall.above(), Blocks.STONE.defaultBlockState(), 2);
					BlockPos blocker = pickupCollider(context, barrelPos);
					check((wall.equals(blocker) || wall.above().equals(blocker))
						&& level.getBlockState(footing).isFaceSturdy(level, footing, Direction.UP)
						&& level.getBlockState(atPickup).isAir() && level.getBlockState(atPickup.above()).isAir(),
						"the obstruction really intercepts the live eye ray without blocking or removing the stand"); checks++;
					BuildHaul.tick(context, origin, origin, demand, true, hauledStock);
					check(barrel.getItem(0).getCount() == 1 && carrier.getInventory().isEmpty()
						&& hauledStock.isEmpty() && carrier.position().equals(pickupPoint),
						"a supported worker cannot debit through the actual collider wall"); checks++;
					level.setBlock(wall, oldWall, 2);
					level.setBlock(wall.above(), oldUpperWall, 2);
					boolean pickedUp = barrelPos.equals(pickupCollider(context, barrelPos))
						&& BuildHaul.tick(context, origin, origin, demand, true, hauledStock);
					check(pickedUp && barrel.getItem(0).isEmpty() && JobUtil.count(carrier.getInventory(),
						stack -> stack.is(Items.STRIPPED_BIRCH_LOG)) == 1
						&& BuildHaul.isMarkedCargo(carrier.getInventory().getItem(0))
						&& BuildHaul.visibleCargo(carrier).is(Items.STRIPPED_BIRCH_LOG)
						&& carrier.position().equals(pickupPoint),
						"the production haul tick atomically removes public stock, reserves the real visible load, and leaves the carrier at the pickup point"); checks++;
				} finally {
					level.setBlock(wall, oldWall, 2);
					level.setBlock(wall.above(), oldUpperWall, 2);
					level.setBlock(footing, oldFooting, 2);
				}
				carrier.setPos(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5);
				boolean deliveredByTick = BuildHaul.tick(context, origin, origin,
					List.of("minecraft:stripped_birch_log#1", "minecraft:spruce_log#23"), true, hauledStock,
					new BuildHaul.CursorNeed(origin, 177, Items.SPRUCE_LOG, 1));
				check(deliveredByTick && JobUtil.count(carrier.getInventory(), stack -> stack.is(Items.STRIPPED_BIRCH_LOG)) == 0
					&& JobUtil.count(hauledStock, stack -> stack.is(Items.STRIPPED_BIRCH_LOG)) == 1
					&& BuildHaul.manifest(context, origin, List.of()).isEmpty(),
					"the real marked cargo is delivered and cleared before considering a different next-block material"); checks++;

				barrel.setItem(0, new ItemStack(Items.COBBLESTONE, 8));
				barrel.setItem(1, new ItemStack(Items.STRIPPED_BIRCH_LOG, 24));
				List<String> sameDemand = List.of("minecraft:cobblestone#4", "minecraft:stripped_birch_log#23");
				var need = new BuildHaul.CursorNeed(origin, 177, Items.STRIPPED_BIRCH_LOG, 1);
				check(BuildHaul.selectionForCheck(context, sameDemand, origin, null).startsWith("minecraft:cobblestone#")
					&& BuildHaul.selectionForCheck(context, sameDemand, origin, need).equals("minecraft:stripped_birch_log#23")
					&& sameDemand.getFirst().equals("minecraft:cobblestone#4"),
					"a fresh current-block hint selects the ordinary useful batch without rewriting normal ordering"); checks++;
				JobState attempt = new JobState();
				check(BuildHaul.hasPriorityAttempt(attempt, need, 1000), "the first exact cursor attempt is allowed"); checks++;
				BuildHaul.rememberPriorityAttempt(attempt, need, 1000);
				check(!BuildHaul.hasPriorityAttempt(attempt, need, 1050)
					&& BuildHaul.hasPriorityAttempt(attempt, need, 1300)
					&& BuildHaul.hasPriorityAttempt(attempt, new BuildHaul.CursorNeed(origin, 178, Items.STRIPPED_BIRCH_LOG, 1), 1050),
					"a temporary priority rejection does not persist across actual cursor progress or pin a worker"); checks++;
				check(BuildHaul.selectionForCheck(context, List.of("minecraft:cobblestone#4"), origin, need).startsWith("minecraft:cobblestone#")
					&& BuildHaul.selectionForCheck(context, sameDemand, origin,
						new BuildHaul.CursorNeed(origin.above(), 177, Items.STRIPPED_BIRCH_LOG, 1)).startsWith("minecraft:cobblestone#"),
					"a missing fresh wish or a different project cannot override regular pickup"); checks++;
				BlockState priorityFooting = level.getBlockState(footing);
				try {
					level.setBlock(footing, Blocks.STONE.defaultBlockState(), 2);
					carrier.setPos(pickupPoint.x, pickupPoint.y, pickupPoint.z);
					Ctx fresh = new Ctx(level, carrier, new JobState(), context.mem(), ref, context.now());
					check(BuildHaul.tick(fresh, origin, origin, sameDemand, true, hauledStock, need)
						&& barrel.getItem(1).getCount() == 1 && barrel.getItem(0).getCount() == 8
						&& JobUtil.count(carrier.getInventory(), stack -> stack.is(Items.STRIPPED_BIRCH_LOG)) == 23
						&& BuildHaul.manifest(fresh, origin, List.of()).size() == 1,
						"the actual supported registered-barrel pickup debits only the demanded batch of the immediately useful log"); checks++;
					carrier.setPos(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5);
					check(BuildHaul.tick(fresh, origin, origin, sameDemand, true, hauledStock, need)
						&& JobUtil.count(hauledStock, stack -> stack.is(Items.STRIPPED_BIRCH_LOG)) == 24
						&& BuildHaul.manifest(fresh, origin, List.of()).isEmpty(),
						"the same priority load commits once at the site, clearing its reservation"); checks++;

					barrel.setItem(1, new ItemStack(Items.STRIPPED_BIRCH_LOG, 24));
					carrier.setPos(pickupPoint.x, pickupPoint.y, pickupPoint.z);
					JobState expired = new JobState();
					expired.buildHaulProject = origin;
					expired.buildHaulSource = barrelPos;
					expired.buildHaulItemId = "minecraft:stripped_birch_log";
					expired.buildHaulPriorityCursor = 177;
					expired.buildHaulPriorityStarted = context.now() - 361;
					expired.buildHaulPriorityProgress = context.now() - 1;
					BuildHaul.rememberPriorityAttempt(expired, need, context.now() - 361);
					Ctx expiredCtx = new Ctx(level, carrier, expired, context.mem(), ref, context.now());
					check(BuildHaul.tick(expiredCtx, origin, origin, sameDemand, true, hauledStock, need)
						&& expired.buildHaulPriorityCursor == -1 && barrel.getItem(1).getCount() == 24
						&& JobUtil.count(carrier.getInventory(), stack -> stack.is(Items.COBBLESTONE)) == 4
						&& !BuildHaul.hasPriorityAttempt(expired, need, context.now()),
						"hard expiry really hands off to ordinary physical pickup even with recent progress"); checks++;
					carrier.setPos(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5);
					check(BuildHaul.tick(expiredCtx, origin, origin, sameDemand, true, hauledStock, need)
						&& BuildHaul.manifest(expiredCtx, origin, List.of()).isEmpty(),
						"the ordinary load after expiry remains authoritative and deposits once"); checks++;

					for (int i = 0; i < carrier.getInventory().getContainerSize(); i++) carrier.getInventory().setItem(i, new ItemStack(Items.COBBLESTONE, 64));
					carrier.setPos(pickupPoint.x, pickupPoint.y, pickupPoint.z);
					Ctx full = new Ctx(level, carrier, new JobState(), context.mem(), ref, context.now());
					check(!BuildHaul.tick(full, origin, origin, sameDemand, true, hauledStock, need)
						&& barrel.getItem(1).getCount() == 24 && full.st().buildHaulPriorityCursor == -1
						&& !BuildHaul.hasPriorityAttempt(full.st(), need, context.now())
						&& BuildHaul.manifest(full, origin, List.of()).isEmpty(),
						"a full carrier abandons priority at the actual face without any debit or false marked cargo"); checks++;
					carrier.getInventory().clearContent();
				} finally {
					level.setBlock(footing, priorityFooting, 2);
					barrel.clearContent();
				}
			}

			if (barrel != null) {
				// Two civic projects share the public stock: the one with the open wish list that leads keeps what it asks for.
				List<VillageData.BuildProject> savedProjects = List.copyOf(villageData.buildProjects);
				try {
					BlockPos leadOrigin = origin.offset(60, 0, 0).immutable(), otherOrigin = origin.offset(-60, 0, 0).immutable();
					long now = level.getGameTime();
					villageData.buildProjects.clear();
					villageData.buildProjects.add(new VillageData.BuildProject("granary", leadOrigin, 0, 0, 0, Optional.empty(), now,
						Optional.empty(), 0L, List.of("minecraft:cobblestone#6"), VillageData.ProjectHaul.empty(), Optional.empty(),
						Optional.empty(), Optional.empty(), false, false));
					villageData.buildProjects.add(new VillageData.BuildProject("storage", otherOrigin, 0, 0, 0, Optional.empty(), now,
						Optional.empty(), 0L, List.of("minecraft:cobblestone#10"), VillageData.ProjectHaul.empty(), Optional.empty(),
						Optional.empty(), Optional.empty(), false, false));
					barrel.clearContent();
					barrel.setItem(0, new ItemStack(Items.COBBLESTONE, 8));
					check(BuildHaul.leadReservationForCheck(context, leadOrigin).isEmpty()
						&& BuildHaul.leadReservationForCheck(context, otherOrigin).getOrDefault(Items.COBBLESTONE, 0) == 6,
						"the leading civic project reserves its open wish list against the other project"); checks++;
					check(BuildHaul.pickupCountForCheck(context, List.of("minecraft:cobblestone#10"), otherOrigin) == 2
						&& BuildHaul.pickupCountForCheck(context, List.of("minecraft:cobblestone#10"), leadOrigin) == 8,
						"the other project takes only what is above the reservation, the lead takes the stock"); checks++;
					villageData.buildProjects.set(0, new VillageData.BuildProject("granary", leadOrigin, 0, 0, 0, Optional.empty(), now,
						Optional.empty(), 0L, List.of("minecraft:cobblestone#6", "minecraft:stripped_birch_log#2"), VillageData.ProjectHaul.empty(),
						Optional.empty(), Optional.empty(), Optional.empty(), false, false));
					barrel.setItem(1, new ItemStack(Items.STRIPPED_BIRCH_LOG, 2));
					check(BuildHaul.selectionForCheck(context, List.of("minecraft:cobblestone#10", "minecraft:stripped_birch_log#1"),
						otherOrigin, new BuildHaul.CursorNeed(otherOrigin, 177, Items.STRIPPED_BIRCH_LOG, 1)).equals("minecraft:cobblestone#2")
						&& barrel.getItem(1).getCount() == 2,
						"an immediate need cannot touch the lead project's reserved logs and falls back normally"); checks++;
					villageData.buildProjects.set(0, new VillageData.BuildProject("granary", leadOrigin, 0, 0, 0, Optional.empty(),
						now - BuildHaul.LEAD_STALE_TICKS - 1L, Optional.empty(), 0L, List.of("minecraft:cobblestone#6"),
						VillageData.ProjectHaul.empty(), Optional.empty(), Optional.empty(), Optional.empty(), false, false));
					check(BuildHaul.leadReservationForCheck(context, otherOrigin).isEmpty(), "a lead that has not moved for a long time gives the reservation up"); checks++;
					barrel.clearContent();
				} finally {
					villageData.buildProjects.clear();
					villageData.buildProjects.addAll(savedProjects);
				}
			}

			ItemStack original = new ItemStack(Items.OAK_PLANKS, 5);
			CompoundTag unrelated = new CompoundTag();
			unrelated.putString("keep_me", "payload");
			original.set(DataComponents.CUSTOM_DATA, CustomData.of(unrelated));
			ItemStack marked = BuildHaul.markForCheck(original, context, origin, source);
			carrier.getInventory().setItem(0, marked);
			Anim.apply(carrier, context.st(), level.getGameTime());
			CustomData displayedData = carrier.getMainHandItem().get(DataComponents.CUSTOM_DATA);
			CustomData carriedData = carrier.getInventory().getItem(0).get(DataComponents.CUSTOM_DATA);
			check(carrier.getMainHandItem().is(Items.OAK_PLANKS) && carrier.getMainHandItem().getCount() == 1
				&& carrier.getInventory().getItem(0).getCount() == 5 && displayedData != null && carriedData != null
				&& !displayedData.copyTag().contains("vp_build_haul_project")
				&& displayedData.copyTag().getStringOr("keep_me", "").equals("payload")
				&& carriedData.copyTag().contains("vp_build_haul_project"),
				"visual cargo is a marker-free one-item copy while the real full cargo retains its route marker"); checks++;
			ItemStack unmarked = BuildHaul.clearMarkerForCheck(marked);
			CustomData unmarkedData = unmarked.get(DataComponents.CUSTOM_DATA);
			check(unmarkedData != null && unmarkedData.copyTag().getStringOr("keep_me", "").equals("payload"),
				"clearing haul metadata preserves unrelated item custom data"); checks++;

			List<String> loadedManifest = BuildHaul.manifest(context, origin, List.of());
			check(loadedManifest.size() == 1 && loadedManifest.getFirst().startsWith(carrier.getUUID() + "|minecraft:oak_planks|5|"),
				"loaded carrier inventory reconstructs the persisted item manifest"); checks++;
			Map<Item, Integer> loadedTotals = BuildHaul.inTransit(loadedManifest);
			check(loadedTotals.getOrDefault(Items.OAK_PLANKS, 0) == 5,
				"manifest demand reservation equals the real carried stack"); checks++;
			carrier.getInventory().setItem(0, marked.copyWithCount(6));
			List<String> refreshedManifest = BuildHaul.manifest(context, origin, loadedManifest);
			check(BuildHaul.inTransit(refreshedManifest).getOrDefault(Items.OAK_PLANKS, 0) == 6,
				"current carrier inventory replaces a stale same-tick manifest snapshot"); checks++;
			carrier.getInventory().setItem(0, marked.copy());

			String unresolved = UUID.randomUUID() + "|minecraft:oak_planks|3|" + source.asLong();
			List<String> reconciled = BuildHaul.manifest(context, origin, List.of(unresolved));
			check(reconciled.size() == 2 && BuildHaul.inTransit(reconciled).getOrDefault(Items.OAK_PLANKS, 0) == 8,
				"unloaded carrier reservation survives while loaded cargo is reconstructed"); checks++;
			check(BuildHaul.inTransit(List.of("bad", UUID.randomUUID() + "|minecraft:missing_item|9|0" )).isEmpty(),
				"malformed and unknown-item manifest rows are ignored safely"); checks++;

			SimpleContainer siteStock = new SimpleContainer(4);
			int moved = BuildHaul.deliverToStockForCheck(carrier.getInventory(), siteStock, context, origin);
			check(moved == 5 && carrier.getInventory().getItem(0).isEmpty()
				&& JobUtil.count(siteStock, stack -> stack.is(Items.OAK_PLANKS)) == 5,
				"delivery transfers the exact real count from carrier inventory into project stock"); checks++;
		List<String> afterDeliveryManifest = BuildHaul.manifest(context, origin, loadedManifest);
		check(afterDeliveryManifest.isEmpty(),
			"depositing the real load clears its persisted reservation so crew assignment can resume"); checks++;
			ItemStack delivered = siteStock.getItem(0);
			check(delivered.get(DataComponents.CUSTOM_DATA) != null
				&& delivered.get(DataComponents.CUSTOM_DATA).copyTag().getStringOr("keep_me", "").equals("payload")
				&& !delivered.get(DataComponents.CUSTOM_DATA).copyTag().contains("vp_build_haul_project"),
				"project stock consolidates delivery by stripping only the haul marker"); checks++;

			carrier.getInventory().setItem(0, BuildHaul.markForCheck(new ItemStack(Items.OAK_PLANKS, 5), context, origin, source));
			SimpleContainer partialStock = new SimpleContainer(1);
			partialStock.setItem(0, new ItemStack(Items.OAK_PLANKS, 63));
			int partial = BuildHaul.deliverToStockForCheck(carrier.getInventory(), partialStock, context, origin);
			check(partial == 1 && partialStock.getItem(0).getCount() == 64
				&& JobUtil.count(carrier.getInventory(), stack -> stack.is(Items.OAK_PLANKS)) == 4,
				"partial project-stock capacity preserves the undelivered real cargo"); checks++;

			carrier.getInventory().clearContent();
			carrier.getInventory().setItem(0, BuildHaul.markForCheck(new ItemStack(Items.OAK_PLANKS, 5), context, origin, source));
			SimpleContainer fullStock = new SimpleContainer(1);
			fullStock.setItem(0, new ItemStack(Items.DIRT, 64));
			int blocked = BuildHaul.deliverToStockForCheck(carrier.getInventory(), fullStock, context, origin);
			check(blocked == 0 && JobUtil.count(carrier.getInventory(), stack -> stack.is(Items.OAK_PLANKS)) == 5,
				"full project stock leaves all real cargo with its carrier for retry"); checks++;

			carrier.getInventory().clearContent();
			check(BuiltInRegistries.ITEM.getKey(Items.OAK_PLANKS).equals(Identifier.parse("minecraft:oak_planks")),
				"manifest item identifiers use the registered vanilla item id"); checks++;

			long progressNow = Math.max(1L, level.getGameTime());
			long staleProgress = Math.max(0L, progressNow - 72_000L);
			String inTransit = carrier.getUUID() + "|minecraft:oak_planks|5|" + source.asLong();
			VillageData.BuildProject haulingProject = new VillageData.BuildProject("house", origin, 0, 7, 0,
				Optional.empty(), staleProgress, Optional.of(carrier.getUUID()), 0L, List.of(),
				new VillageData.ProjectHaul(List.of(), List.of(inTransit)), Optional.empty(), Optional.empty(),
				Optional.empty(), false, false);
			villageData.buildProjects.clear();
			villageData.buildProjects.add(haulingProject);
			villageData.planOrigin = Optional.of(origin);
			villageData.planProgress = staleProgress;
			boolean progressTouched = BuildHaul.touchProjectProgressForHaul(villageData, origin, progressNow);
			VillageData.BuildProject progressedProject = villageData.buildProject(origin).orElse(null);
			check(progressTouched && progressedProject != null && progressedProject.progress() == progressNow
				&& progressedProject.wanted().isEmpty() && progressedProject.cargoManifest().equals(List.of(inTransit))
				&& villageData.planProgress == progressNow,
				"real haul progress refreshes stalled project clocks while preserving the in-transit reservation"); checks++;
			check(!BuildHaul.touchProjectProgressForHaul(villageData, origin, progressNow),
				"same-tick haul heartbeat does not dirty project progress repeatedly"); checks++;
			checks += siteWorkshopChecks(level, ref, carrier, barrelPos, origin);
			checks += constructionContinuationChecks(level, carrier, barrelPos.above(5));
			return checks;
		} finally {
			if (barrelPlaced && barrelPos != null && oldBarrelState != null) level.setBlock(barrelPos, oldBarrelState, 3);
			villageData.extra.lagerMore.clear();
			villageData.extra.lagerMore.addAll(oldLagerMore);
			villageData.buildProjects.clear();
			villageData.buildProjects.addAll(oldProjects);
			villageData.planOrigin = oldPlanOrigin;
			villageData.planProgress = oldPlanProgress;
			villageData.buildProjectVersion = oldProjectVersion;
			ref.dirty();
			carrier.discard();
		}
	}

	/** The observed roof stall: logs already delivered to the site must be usable there, without moving public goods. */
	private static int siteWorkshopChecks(ServerLevel level, VillageRef ref, Villager worker, BlockPos bench, BlockPos origin) {
		var data = ref.data();
		var oldOrigin = data.planOrigin;
		String oldType = data.planType;
		var oldWanted = List.copyOf(data.wanted);
		BlockState oldBench = level.getBlockState(bench);
		int checks = 0;
		try {
			data.planOrigin = Optional.of(origin);
			data.planType = "granary";
			data.wanted.clear();
			data.wanted.add("minecraft:spruce_stairs#24");
			var site = new de.villagerplus.build.ConstructionSite(origin,
				List.of(new de.villagerplus.build.ConstructionSite.TemporaryBlock(bench, true)), List.of(), true);
			SimpleContainer stock = new SimpleContainer(27);
			stock.setItem(0, new ItemStack(Items.SPRUCE_LOG, 14));
			level.setBlock(bench, Blocks.CRAFTING_TABLE.defaultBlockState(), 3);
			worker.setPos(bench.getX() + 1.5, bench.getY(), bench.getZ() + 0.5);
			Ctx c = new Ctx(level, worker, new JobState(), worker.getAttachedOrCreate(VillagerPlus.MEMORY), ref, level.getGameTime());
			int publicBefore = JobUtil.count(ref.chest(level), stack -> true);
			checks += siteWorkshopReviewChecks(c, site, bench);
			check(!Workshop.tickAtSite(c, new de.villagerplus.build.ConstructionSite(origin, site.temporary()), stock, Map.of())
				&& !Workshop.tickAtSite(c, new de.villagerplus.build.ConstructionSite(origin.east(), site.temporary(), List.of(), true), stock, Map.of())
				&& JobUtil.count(stock, stack -> stack.is(Items.SPRUCE_LOG)) == 14,
				"unprepared or foreign project sites cannot consume the selected project's materials"); checks++;
			worker.setPos(bench.getX() + 12.5, bench.getY(), bench.getZ() + 0.5);
			Workshop.tickAtSite(c, site, stock, Map.of());
			check(JobUtil.count(stock, stack -> stack.is(Items.SPRUCE_LOG)) == 14
				&& JobUtil.count(stock, stack -> stack.is(Items.SPRUCE_PLANKS)) == 0,
				"a distant worker cannot consume site stock or craft remotely"); checks++;
			worker.setPos(bench.getX() + 1.5, bench.getY(), bench.getZ() + 0.5);
			check(Workshop.tickAtSite(c, site, stock, Map.of()), "site logs must start the loaded plank/stair recipe chain at the real site workbench"); checks++;
			for (int attempt = 0; attempt < 8 && JobUtil.count(stock, stack -> stack.is(Items.SPRUCE_STAIRS)) < 24; attempt++) {
				int missing = 24 - JobUtil.count(stock, stack -> stack.is(Items.SPRUCE_STAIRS));
				data.wanted.clear();
				data.wanted.add("minecraft:spruce_stairs#" + missing);
				Workshop.tickAtSite(c, site, stock, Map.of());
			}
			int stairs = JobUtil.count(stock, stack -> stack.is(Items.SPRUCE_STAIRS));
			int planks = JobUtil.count(stock, stack -> stack.is(Items.SPRUCE_PLANKS));
			int logs = JobUtil.count(stock, stack -> stack.is(Items.SPRUCE_LOG));
			check(stairs == 24 && 3 * stairs + 2 * planks + 8 * logs == 112,
				"twenty-four site stairs conserve all fourteen logs through loaded recipes, including leftover planks [stairs=" + stairs + ", planks=" + planks + ", logs=" + logs + "]"); checks++;
			check(JobUtil.count(ref.chest(level), stack -> true) == publicBefore,
				"site crafting does not withdraw from or deposit into public storage"); checks++;
			data.wanted.clear();
			check(!Workshop.tickAtSite(c, site, stock, Map.of()), "a satisfied site does not keep crafting"); checks++;
			SimpleContainer full = new SimpleContainer(2);
			full.setItem(0, new ItemStack(Items.SPRUCE_LOG, 64));
			full.setItem(1, new ItemStack(Items.COBBLESTONE, 64));
			data.wanted.clear();
			data.wanted.add("minecraft:spruce_stairs#4");
			check(!Workshop.tickAtSite(c, site, full, Map.of()) && full.getItem(0).getCount() == 64 && full.getItem(1).getCount() == 64,
				"a full site rejects an intermediate recipe without losing logs or unrelated materials"); checks++;
			data.wanted.add("minecraft:spruce_stairs#4");
			level.setBlock(bench, Blocks.AIR.defaultBlockState(), 3);
			check(!Workshop.tickAtSite(c, site, stock, Map.of()) && JobUtil.count(stock, stack -> stack.is(Items.SPRUCE_STAIRS)) == stairs,
				"a removed site workbench prevents crafting without consuming any stock"); checks++;
			return checks;
		} finally {
			level.setBlock(bench, oldBench, 3);
			data.planOrigin = oldOrigin;
			data.planType = oldType;
			data.wanted.clear();
			data.wanted.addAll(oldWanted);
		}
	}

	private static int siteWorkshopReviewChecks(Ctx c, de.villagerplus.build.ConstructionSite site, BlockPos bench) {
		var data = c.village().data();
		var wanted = List.copyOf(data.wanted);
		long progress = data.planProgress;
		List<String> failures = new java.util.ArrayList<>();
		try {
			SimpleContainer partial = new SimpleContainer(8);
			partial.setItem(0, new ItemStack(Items.SPRUCE_STAIRS, 4));
			partial.setItem(1, new ItemStack(Items.SPRUCE_PLANKS, 6));
			data.wanted.clear(); data.wanted.add("minecraft:spruce_stairs#1");
			Workshop.tickAtSite(c, site, partial, Map.of());
			if (JobUtil.count(partial, stack -> stack.is(Items.SPRUCE_STAIRS)) != 8) failures.add("partial final stair batch rejected");

			SimpleContainer logs = new SimpleContainer(8);
			logs.setItem(0, new ItemStack(Items.SPRUCE_LOG, 8));
			data.wanted.clear(); data.wanted.add("minecraft:spruce_stairs#4");
			var directLogs = List.of(
				new de.villagerplus.build.Step(bench.above(5), Items.OAK_LOG, net.minecraft.tags.ItemTags.LOGS, 6, false, null, b -> b.defaultBlockState()),
				new de.villagerplus.build.Step(bench.above(6), Items.SPRUCE_STAIRS, null, 4, false, null, b -> b.defaultBlockState()));
			var reserves = de.villagerplus.build.Builder.sitePlacementReservations(c.level(), directLogs, 0, logs);
			if (reserves.getOrDefault(Items.SPRUCE_LOG, 0) != 6) failures.add("log tag alternatives not reserved for direct steps");
			Workshop.tickAtSite(c, site, logs, reserves);
			if (JobUtil.count(logs, stack -> stack.is(Items.SPRUCE_LOG)) < 6) failures.add("direct log placement reserve consumed");

			SimpleContainer planks = new SimpleContainer(8);
			planks.setItem(0, new ItemStack(Items.SPRUCE_PLANKS, 12));
			data.wanted.clear(); data.wanted.add("minecraft:spruce_stairs#8");
			Workshop.tickAtSite(c, site, planks, Map.of(Items.SPRUCE_PLANKS, 6));
			if (JobUtil.count(planks, stack -> stack.is(Items.SPRUCE_PLANKS)) < 6) failures.add("direct plank placement reserve consumed");

			SimpleContainer stone = new SimpleContainer(8);
			stone.setItem(0, new ItemStack(Items.STONE_BRICKS, 1));
			data.wanted.clear(); data.wanted.add("minecraft:stone_brick_stairs#1");
			if (Workshop.tickAtSite(c, site, stone, Map.of()) || stone.getItem(0).getCount() != 1
				|| !stone.getItem(0).is(Items.STONE_BRICKS)) failures.add("crafting table executed stonecutter recipe");

			SimpleContainer distant = new SimpleContainer(8);
			distant.setItem(0, new ItemStack(Items.SPRUCE_PLANKS, 6));
			data.wanted.clear(); data.wanted.add("minecraft:spruce_stairs#4");
			c.v().setPos(bench.getX() + 12.5, bench.getY(), bench.getZ() + 0.5);
			if (Workshop.tickAtSite(c, site, distant, Map.of())) failures.add("unreachable suspended bench monopolizes owner");
			c.v().setPos(bench.getX() + 1.5, bench.getY(), bench.getZ() + 0.5);

			SimpleContainer fresh = new SimpleContainer(8);
			fresh.setItem(0, new ItemStack(Items.SPRUCE_PLANKS, 6));
			data.planProgress = c.now() - 40_000;
			Workshop.tickAtSite(c, site, fresh, Map.of());
			if (data.planProgress != c.now()) failures.add("committed craft leaves progress clock stale");
			check(failures.isEmpty(), String.join("; ", failures));
			return 7;
		} finally {
			data.wanted.clear(); data.wanted.addAll(wanted);
			data.planProgress = progress;
		}
	}

	private static void checkVanillaWorkstationNavigation(ServerLevel level, Villager worker, BlockPos stand, BlockPos potential, long now)
			throws ReflectiveOperationException {
		var brain = worker.getBrain();
		var pending = net.minecraft.world.entity.ai.memory.MemoryModuleType.POTENTIAL_JOB_SITE;
		var walk = net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET;
		var oldPending = brain.getMemory(pending);
		var oldWalk = brain.getMemory(walk);
		var paid = worker.getInventory().getItem(0).copy();
		try {
			var site = net.minecraft.core.GlobalPos.of(level.dimension(), potential);
			brain.setMemory(pending, site);
			brain.setMemory(walk, new net.minecraft.world.entity.ai.memory.WalkTarget(stand, 0.4F, 1));
			var type = net.minecraft.world.entity.ai.behavior.GoToPotentialJobSite.class;
			var tick = type.getDeclaredMethod("tick", ServerLevel.class, Villager.class, long.class);
			tick.setAccessible(true);
			var behavior = new net.minecraft.world.entity.ai.behavior.GoToPotentialJobSite(0.5F);
			tick.invoke(behavior, level, worker, now);
			check(brain.getMemory(walk).orElseThrow().getTarget().currentBlockPosition().equals(stand)
				&& brain.getMemory(pending).filter(site::equals).isPresent()
				&& net.minecraft.world.item.ItemStack.matches(paid, worker.getInventory().getItem(0)),
				"the real vanilla behavior leaves another walk and the pending unclaimed POI intact while actual reserved cargo is carried");
			brain.setMemory(walk, new net.minecraft.world.entity.ai.memory.WalkTarget(potential, 0.5F, 1));
			tick.invoke(behavior, level, worker, now + 1);
			check(brain.getMemory(walk).isEmpty() && brain.getMemory(pending).filter(site::equals).isPresent(),
				"only the stale matching potential-workstation walk clears while hauling");
			worker.getInventory().setItem(0, BuildHaul.clearMarkerForCheck(paid));
			tick.invoke(behavior, level, worker, now + 2);
			check(brain.getMemory(walk).orElseThrow().getTarget().currentBlockPosition().equals(potential),
				"normal worksite navigation returns immediately with an unmarked inventory stack");
		} finally {
			worker.getInventory().setItem(0, paid);
			brain.setMemory(pending, oldPending);
			brain.setMemory(walk, oldWalk);
		}
	}

	/** Exercise the dispatcher continuation against real marked inventory, funded placements, and a cancelled order. */
	private static int constructionContinuationChecks(ServerLevel level, Villager worker, BlockPos bell) {
		Map<BlockPos, BlockState> before = new java.util.LinkedHashMap<>();
		BlockPos origin = bell.south(4), source = bell.east();
		List<de.villagerplus.build.Step> oldSteps = null;
		Map<Long, List<de.villagerplus.build.Step>> cachedSteps = null;
		try {
			for (int dx = -12; dx <= 12; dx++) for (int dz = -12; dz <= 12; dz++) for (int dy = -1; dy <= 2; dy++) {
				BlockPos pos = bell.offset(dx, dy, dz);
				level.getChunkAt(pos);
				if (level.getBlockEntity(pos) != null) throw new IllegalStateException("cargo continuation fixture overlaps a block entity");
				before.put(pos, level.getBlockState(pos));
				level.setBlock(pos, dy == -1 ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState(), 2);
			}
			level.setBlock(bell, Blocks.BELL.defaultBlockState(), 2);
			level.setBlock(source, Blocks.CHEST.defaultBlockState(), 2);
			var bellEntity = (net.minecraft.world.level.block.entity.BellBlockEntity) level.getBlockEntity(bell);
			VillageData data = new VillageData();
			data.chest = Optional.of(source);
			bellEntity.setAttached(VillagerPlus.VILLAGE, data);
			VillageRef ref = new VillageRef(bell, data, bellEntity);
			de.villagerplus.village.Villages.noteChunk(level.getChunkAt(bell));
			worker.setVillagerData(worker.getVillagerData().withProfession(level.registryAccess(),
				net.minecraft.world.entity.npc.villager.VillagerProfession.FARMER));
			worker.setNoAi(false);
			de.villagerplus.village.Villages.bindResident(level, ref, worker, null);
			worker.getInventory().clearContent();
			worker.setPos(origin.getX() + 0.5, origin.getY(), origin.getZ() + 5.5);
			Ctx c = new Ctx(level, worker, new JobState(), worker.getAttachedOrCreate(VillagerPlus.MEMORY), ref, level.getGameTime());
			var field = de.villagerplus.build.Builder.class.getDeclaredField("STEPS");
			field.setAccessible(true);
			@SuppressWarnings("unchecked") var map = (Map<Long, List<de.villagerplus.build.Step>>) field.get(null);
			cachedSteps = map;
			oldSteps = map.put(origin.asLong(), List.of(de.villagerplus.build.Step.block(origin, Blocks.OAK_PLANKS)));
			var project = new VillageData.BuildProject("house", origin, 0, 0, 0, Optional.empty(), 1L,
				Optional.empty(), 0L, List.of(), new VillageData.ProjectHaul(List.of(new ItemStack(Items.OAK_PLANKS, 1)), List.of()),
				Optional.empty(), Optional.of(new de.villagerplus.build.ConstructionSite(origin, List.of(), List.of(), true)),
				Optional.empty(), false, false);
			data.putBuildProject(project);
			worker.getInventory().setItem(0, BuildHaul.markForCheck(new ItemStack(Items.OAK_PLANKS, 5), c, origin, source));
			checkVanillaWorkstationNavigation(level, worker, origin, source, c.now());
			check(JobManager.continueConstructionHaul(c), "a non-porter resumes its real reserved cargo without needing a crew assignment");
			BlockPos stuck = worker.blockPosition();
			long retryBase = c.now();
			c.st().noteConstructionStandMiss(level, origin, stuck, 0, retryBase);
			check(c.st().waitsForConstructionStand(level, origin, stuck, 0, retryBase + 63)
				&& !c.st().waitsForConstructionStand(level, origin, stuck, 0, retryBase + 64)
				&& !c.st().waitsForConstructionStand(level, origin, stuck, 0, retryBase - 1),
				"an unchanged failed cargo stand is briefly deferred, then retried even if the actor has not moved");
			check(!c.st().waitsForConstructionStand(level, origin, stuck.east(), 0, retryBase + 1)
				&& !c.st().waitsForConstructionStand(level, origin.east(), stuck, 0, retryBase + 1)
				&& !c.st().waitsForConstructionStand(level, origin, stuck, 1, retryBase + 1),
				"walking out of the trap, a different project, or a cursor change lifts the negative stand memo immediately");
			c.st().clearConstructionStandMiss();
			var delivered = data.buildProject(origin).orElseThrow();
			int siteCount = delivered.siteStock().stream().filter(stack -> stack.is(Items.OAK_PLANKS)).mapToInt(ItemStack::getCount).sum();
			check(siteCount == 6 && worker.getInventory().isEmpty() && delivered.step() == 0 && level.getBlockState(origin).isAir(),
				"delivery comes before construction even when the next placement is funded; all five planks join the real site stock");

			data.buildProjects.clear();
			data.putBuildProject(new VillageData.BuildProject(project.type(), origin, 0, 0, 0, Optional.empty(), 1L,
				Optional.empty(), 0L, List.of(), VillageData.ProjectHaul.empty(), Optional.empty(), Optional.empty(), Optional.empty(), false, true));
			worker.getInventory().setItem(0, BuildHaul.markForCheck(new ItemStack(Items.OAK_PLANKS, 7), c, origin, source));
			worker.setPos(source.getX() + 1.5, source.getY(), source.getZ() + 0.5);
			check(JobManager.continueConstructionHaul(c) && worker.getInventory().isEmpty()
				&& JobUtil.count(ref.chest(level), stack -> stack.is(Items.OAK_PLANKS)) == 7,
				"a farmer physically returns all reserved goods after cancellation instead of retaining orphan cargo");
			worker.getInventory().setItem(0, new ItemStack(Items.OAK_PLANKS, 3));
			check(!JobManager.continueConstructionHaul(c) && worker.getInventory().getItem(0).getCount() == 3,
				"unmarked personal goods never start the construction continuation");
			BlockPos unloadedOrigin = new BlockPos(500_000, 280, 500_000);
			check(!de.villagerplus.world.LoadedColumns.ready(level, unloadedOrigin),
				"the continuation retry fixture uses an unloaded destination without loading its chunk");
			data.buildProjects.clear();
			data.putBuildProject(new VillageData.BuildProject("house", unloadedOrigin, 0, 0, 0, Optional.empty(), 1L,
				Optional.empty(), 0L, List.of(), VillageData.ProjectHaul.empty(), Optional.empty(),
				Optional.of(new de.villagerplus.build.ConstructionSite(unloadedOrigin, List.of(), List.of(), true)),
				Optional.empty(), false, false));
			worker.getInventory().setItem(0, BuildHaul.markForCheck(new ItemStack(Items.SPRUCE_LOG, 1), c, unloadedOrigin, source));
			check(JobManager.continueConstructionHaul(c)
				&& JobUtil.count(worker.getInventory(), BuildHaul::isMarkedCargo) == 1
				&& !de.villagerplus.world.LoadedColumns.ready(level, unloadedOrigin),
				"an unavailable cargo destination keeps ownership of the work attempt and preserves its reserved log without a chunk load");
			worker.getInventory().clearContent();
			data.buildProjects.clear();
			data.putBuildProject(new VillageData.BuildProject("farm", origin, 0, 1, 10, Optional.empty(), c.now(),
				Optional.of(worker.getUUID()), 0L, List.of("minecraft:spruce_fence#1"), VillageData.ProjectHaul.empty(),
				Optional.empty(), Optional.empty(), Optional.empty(), false, false));
			cachedSteps.put(origin.asLong(), List.of(
				de.villagerplus.build.Step.block(origin.below(), Blocks.STONE),
				de.villagerplus.build.Step.block(origin, Blocks.SPRUCE_FENCE)));
			Container chest = ref.chest(level);
			chest.setItem(1, new ItemStack(Items.SPRUCE_FENCE, 1));
			worker.setPos(source.getX() + 1.5, source.getY(), source.getZ() + 0.5);
			JobState farmJob = new JobState();
			Ctx farm = new Ctx(level, worker, farmJob, c.mem(), ref, c.now());
			check(de.villagerplus.build.Builder.tick(farm, false) && chest.getItem(1).isEmpty()
				&& JobUtil.count(worker.getInventory(), BuildHaul::isMarkedCargo) == 1
				&& data.buildProject(origin).orElseThrow().step() == 1,
				"the field owner withdraws a real fence from public stock for its saved open perimeter step");
			worker.setPos(origin.getX() + 0.5, origin.getY(), origin.getZ() + 5.5);
			check(JobManager.continueConstructionHaul(farm) && worker.getInventory().isEmpty()
				&& data.buildProject(origin).orElseThrow().siteStock().stream().anyMatch(stack -> stack.is(Items.SPRUCE_FENCE))
				&& level.getBlockState(origin).isAir(),
				"the ordinary dispatcher delivers the field owner's reserved fence before planting or building");
			int completedFields = data.farms;
			check(de.villagerplus.build.Builder.tick(farm, false) && level.getBlockState(origin).is(Blocks.SPRUCE_FENCE)
				&& data.buildProject(origin).isEmpty() && data.farms == completedFields + 1
				&& worker.getInventory().isEmpty() && chest.getItem(1).isEmpty(),
				"the final paid fence completes the field without leaving a duplicate in storage or inventory");
			// A source ID persisted in an approach or paid-load marker is not a permanent storage permission.
			BlockPos former = bell.offset(-7, 0, 3), left = bell.offset(5, 0, 5), right = left.east();
			level.setBlock(former, Blocks.BARREL.defaultBlockState(), 2);
			var chestState = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH);
			level.setBlock(left, chestState.setValue(ChestBlock.TYPE, ChestType.LEFT), 2 | 16 | 32);
			level.setBlock(right, chestState.setValue(ChestBlock.TYPE, ChestType.RIGHT), 2 | 16 | 32);
			Container formerStore = Lager.publicContainerAt(level, former);
			Container fallback = Lager.publicContainerAt(level, right);
			check(formerStore != null && fallback != null && fallback.getContainerSize() == 54,
				"authorization fixture uses a real former barrel and double warehouse chest");
			data.chest = Optional.empty();
			data.extra.lagerChests.add(former);
			data.extra.lagerChests.add(right); // a compatible old-save alias, not a canonical registration
			formerStore.setItem(0, new ItemStack(Items.SPRUCE_FENCE, 2));
			worker.setPos(former.getX() + 1.5, former.getY(), former.getZ() + 0.5);
			JobState route = new JobState();
			route.buildHaulProject = origin;
			route.buildHaulSource = former;
			route.buildHaulItemId = "minecraft:spruce_fence";
			Ctx authorized = new Ctx(level, worker, route, c.mem(), ref, c.now());
			check(BuildHaul.selectsSourceForCheck(authorized, List.of("minecraft:spruce_fence#1"), former, Items.SPRUCE_FENCE),
				"the cached source was originally an authorized public warehouse");
			data.extra.lagerChests.remove(former);
			SimpleContainer authorizedCargo = new SimpleContainer(4);
			check(Lager.publicStorageAt(level, former)
				&& !BuildHaul.tick(authorized, origin, origin, List.of("minecraft:spruce_fence#1"), true, authorizedCargo)
				&& formerStore.getItem(0).getCount() == 2 && worker.getInventory().isEmpty(),
				"an unmarked but deregistered warehouse cannot be debited through a stale cached pickup");
			fallback.setItem(0, new ItemStack(Items.SPRUCE_FENCE, 1));
			worker.setPos(left.getX() + 0.5, left.getY(), left.getZ() + 1.5);
			check(BuildHaul.tick(authorized, origin, origin, List.of("minecraft:spruce_fence#1"), true, authorizedCargo)
				&& formerStore.getItem(0).getCount() == 2 && fallback.getItem(0).isEmpty()
				&& JobUtil.count(worker.getInventory(), BuildHaul::isMarkedCargo) == 1,
				"only the current public warehouse is debited when the centre is unavailable");
			worker.getInventory().clearContent();
			var offered = new ItemStack(Items.OAK_PLANKS, 4);
			check(BuildHaul.returnToPublicStorage(level, ref, former, offered).isEmpty()
				&& JobUtil.count(formerStore, stack -> stack.is(Items.OAK_PLANKS)) == 0
				&& JobUtil.count(fallback, stack -> stack.is(Items.OAK_PLANKS)) == 4,
				"the on-death refund transaction skips the stale source and credits the registered right-half alias once");
			level.getBlockEntity(right).setAttached(VillagerPlus.OWNER, UUID.randomUUID());
			var remaining = BuildHaul.returnToPublicStorage(level, ref, right, new ItemStack(Items.OAK_PLANKS, 3));
			check(remaining.getCount() == 3 && JobUtil.count(fallback, stack -> stack.is(Items.OAK_PLANKS)) == 4
				&& JobUtil.count(formerStore, stack -> stack.is(Items.OAK_PLANKS)) == 0,
				"a privately owned half excludes the whole warehouse and returns real remainder for the normal death drop");
			// The callback may already see a real drop for part of the same carried stack. An unresolved
			// original village (here in another dimension) must not duplicate it or pay a local store.
			var marked = BuildHaul.markForCheck(new ItemStack(Items.LAPIS_LAZULI, 2), authorized, origin, former);
			var otherDimension = marked.get(DataComponents.CUSTOM_DATA).copyTag();
			otherDimension.putString("vp_build_haul_dimension","minecraft:the_nether");
			marked.set(DataComponents.CUSTOM_DATA,CustomData.of(otherDimension));
			worker.getInventory().setItem(0,marked);
			var area = worker.getBoundingBox().inflate(2.0);
			var droppedType = net.minecraft.world.entity.item.ItemEntity.class;
			var existingIds = level.getEntitiesOfClass(droppedType,area).stream()
				.map(net.minecraft.world.entity.Entity::getUUID).collect(java.util.stream.Collectors.toSet());
			var visible = new net.minecraft.world.entity.item.ItemEntity(level,worker.getX(),worker.getY()+.5,worker.getZ(),
				marked.copyWithCount(1));
			check(level.addFreshEntity(visible), "death settlement pre-existing drop is a real entity");
			try {
				BuildHaul.settleDeadCarrier(level,worker);
				var drops = level.getEntitiesOfClass(droppedType,area,drop->!existingIds.contains(drop.getUUID()));
				check(worker.getInventory().isEmpty() && drops.stream().allMatch(drop->drop.getItem().is(Items.LAPIS_LAZULI)
						&& !BuildHaul.isMarkedCargo(drop.getItem())) && drops.stream().mapToInt(drop->drop.getItem().getCount()).sum()==2
						&& JobUtil.count(fallback,stack->stack.is(Items.LAPIS_LAZULI))==0,
					"when the original village is unreachable, keep exactly the loose remainder after crediting a known carrier's existing drop");
			} finally {
				level.getEntitiesOfClass(droppedType,area,drop->!existingIds.contains(drop.getUUID()))
					.forEach(net.minecraft.world.entity.Entity::discard);
			}
			// Exercise the real Fabric death hook as well as the pre-drop accounting unit above.
			level.getBlockEntity(right).removeAttached(VillagerPlus.OWNER);
			var casualty = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
			check(casualty!=null,"native death fixture creates a carrier");
			casualty.setPos(left.getX()+0.5,left.getY(),left.getZ()+2.5);
			casualty.setNoAi(true);
			casualty.addTag("vp090_fixture");
			var deathArea=casualty.getBoundingBox().inflate(2);
			var beforeDeath=level.getEntitiesOfClass(droppedType,deathArea).stream()
				.map(net.minecraft.world.entity.Entity::getUUID).collect(java.util.stream.Collectors.toSet());
			try {
				check(level.addFreshEntity(casualty),"native death fixture carrier is registered");
				var casualtyCtx=new Ctx(level,casualty,new JobState(),casualty.getAttachedOrCreate(VillagerPlus.MEMORY),ref,c.now());
				casualty.getInventory().setItem(0,BuildHaul.markForCheck(new ItemStack(Items.GOLD_INGOT,3),casualtyCtx,origin,former));
				boolean damage=casualty.hurtServer(level,level.damageSources().generic(),1000.0F);
				var real=level.getEntitiesOfClass(droppedType,deathArea,drop->!beforeDeath.contains(drop.getUUID())&&drop.getItem().is(Items.GOLD_INGOT));
				int loose=real.stream().mapToInt(drop->drop.getItem().getCount()).sum();
				int paid=JobUtil.count(fallback,stack->stack.is(Items.GOLD_INGOT));
				check(damage&&!casualty.isAlive()&&paid+loose==3
						&& real.stream().noneMatch(drop->BuildHaul.isMarkedCargo(drop.getItem()))
						&& JobUtil.count(casualty.getInventory(),BuildHaul::isMarkedCargo)==0
						&& JobUtil.count(formerStore,stack->stack.is(Items.GOLD_INGOT))==0,
					"actual death callback conserves the reserved load, excludes stale source and removes only route markers");
				System.out.println("VP_G02_NATIVE_DEATH_REFUND stored="+paid+" loose="+loose+" stale=0");
			} finally {
				casualty.discard();
				level.getEntitiesOfClass(droppedType,deathArea,drop->!beforeDeath.contains(drop.getUUID())&&drop.getItem().is(Items.GOLD_INGOT))
					.forEach(net.minecraft.world.entity.Entity::discard);
			}
			return 25;
		} catch (ReflectiveOperationException failure) {
			throw new IllegalStateException("cargo continuation step fixture unavailable", failure);
		} finally {
			if (cachedSteps != null) {
				if (oldSteps == null) cachedSteps.remove(origin.asLong()); else cachedSteps.put(origin.asLong(), oldSteps);
			}
			before.forEach((pos, state) -> level.setBlock(pos, state, 2));
		}
	}

	/** Real unmodified collider ray used only to prove fixture layout. */
	private static BlockPos pickupCollider(Ctx c, BlockPos barrel) {
		var hit = c.level().clip(new net.minecraft.world.level.ClipContext(c.v().getEyePosition(),
			net.minecraft.world.phys.Vec3.atCenterOf(barrel), net.minecraft.world.level.ClipContext.Block.COLLIDER,
			net.minecraft.world.level.ClipContext.Fluid.NONE, c.v()));
		return hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK ? hit.getBlockPos() : null;
	}

	private static BlockPos emptyStorageFixturePos(ServerLevel level, BlockPos bell) {
		for (int y = 5; y <= 20; y++) {
			for (int dx = -6; dx <= 6; dx++) {
				for (int dz = -6; dz <= 6; dz++) {
					BlockPos pos = bell.offset(dx, y, dz);
					if (List.of(pos, pos.east(), pos.east().above(), pos.east(2), pos.east(2).above(),
						pos.east(2).below()).stream().allMatch(cell -> de.villagerplus.world.LoadedColumns.ready(level, cell)
							&& level.getBlockState(cell).isAir() && level.getBlockEntity(cell) == null)) return pos.immutable();
				}
			}
		}
		throw new IllegalStateException("BUILD HAUL CHECK FAILED: no loaded air position for barrel fixture");
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new IllegalStateException("BUILD HAUL CHECK FAILED: " + message);
	}
}
