package de.villagerplus.village;

import de.villagerplus.VillagerPlus;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Display.ItemDisplay;
import net.minecraft.world.entity.ai.goal.RunAroundLikeCrazyGoal;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.entity.npc.wanderingtrader.WanderingTrader;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;

/** Isolated world-backed regression checks for caravan navigation over completed roads. */
public final class CaravanRoadChecks {
	private CaravanRoadChecks() { }

	/**
	 * Caller must supply an already loaded, otherwise unused flat test area centered on {@code at}.
	 * The fixture does not load chunks; it snapshots and restores every block/entity position it edits.
	 */
	public static int run(ServerLevel level, BlockPos at) throws Exception {
		BlockPos source = at.immutable();
		BlockPos east = source.east(40);
		BlockPos south = source.south(40);
		BlockPos remote = source.east(400);
		Set<BlockPos> touched = fixturePositions(source, east, south);
		for (BlockPos pos : touched) {
			if (!level.hasChunkAt(pos)) throw new IllegalStateException("Caravan road check requires preloaded fixture chunks: " + pos);
		}
		if (level.hasChunkAt(remote)) throw new IllegalStateException("Caravan road check remote fallback coordinate must be unloaded: " + remote);

		Map<BlockPos, Cell> before = snapshot(level, touched);
		BlockEntity sourceEntityBefore = level.getBlockEntity(source);
		// Keep the typed attachment values as a second restoration guard alongside the BE metadata.
		Object oldSourceNetwork = attached(sourceEntityBefore, VillagerPlus.NETWORK);
		Object oldSourceRoads = attached(sourceEntityBefore, VillagerPlus.ROADS);
		Object oldSourceVillage = attached(sourceEntityBefore, VillagerPlus.VILLAGE);
		int checks = 0;
		WanderingTrader dummy = null;
		net.minecraft.world.entity.animal.equine.Donkey departureDonkey = null;
		try {
			prepareGround(level, source, east, south);
			VillageRef a = placeVillage(level, source);
			VillageRef b = placeVillage(level, east);
			VillageRef c = placeVillage(level, south);
			String dimension = Network.dim(level);
			TradeNetwork.Link ab = new TradeNetwork.Link(dimension, east, "Ost", 90, true, 0, 0);
			TradeNetwork.Link ac = new TradeNetwork.Link(dimension, south, "Süd", 90, true, 0, 0);
			Network.save(a.bellEntity(), TradeNetwork.create(source).withLinks(List.of(ab, ac)));
			Network.save(b.bellEntity(), TradeNetwork.create(east));
			Network.save(c.bellEntity(), TradeNetwork.create(south));

			Map<String, Long> roadState = new HashMap<>();
			String eastKey = dimension + east.asLong();
			String southKey = dimension + south.asLong();
			check(RoadRoute.ensure(level, source, east, roadState, eastKey, null, null), "east canonical route plans"); checks++;
			check(RoadRoute.ensure(level, source, south, roadState, southKey, null, null), "south canonical route plans"); checks++;
			pave(level, roadState, source, east, eastKey);
			pave(level, roadState, source, south, southKey);
			a.bellEntity().setAttached(VillagerPlus.ROADS, Map.copyOf(roadState));
			a.dirty();
			checks += checkCosmeticRiderGoal(level, source, east, eastKey);

			dummy = EntityTypes.WANDERING_TRADER.create(level, EntitySpawnReason.COMMAND);
			if (dummy == null) throw new IllegalStateException("Could not create caravan navigation fixture trader");
			Object state = caravanState(dummy, level, a, source);
			int eastLength = RoadRoute.length(roadState, eastKey, source, east);
			int inboundIndex = Math.max(8, eastLength / 2);
			BlockPos inboundCurrent = surfaceFeet(level, RoadRoute.point(roadState, eastKey, source, east, inboundIndex));
			unpave(level, roadState, source, east, eastKey);
			check(invokeWaypoint(level, a, inboundCurrent, source, state) == null && roadCursor(state) == -1,
				"a caravan already en route falls back while its saved road is unfinished"); checks++;
			pave(level, roadState, source, east, eastKey);
			BlockPos inbound = invokeWaypoint(level, a, inboundCurrent, source, state);
			int inboundCursor = indexOf(roadState, eastKey, source, east, inbound);
			check(inboundCursor >= 0 && inboundCursor < inboundIndex
				&& inbound.distSqr(source) < inboundCurrent.distSqr(source), "incoming caravan advances along the canonical road toward its village"); checks++;
			BlockPos heldInbound = invokeWaypoint(level, a, inboundCurrent, source, state);
			check(inbound.equals(heldInbound) && roadCursor(state) == inboundCursor,
				"the caravan holds its saved waypoint until it physically reaches it"); checks++;

			// Vanilla wandering traders do not have the custom entity attachment, so their
			// recovery tags must carry the same pending waypoint over a save/re-adoption.
			dummy.setPos(inboundCurrent.getX() + 0.5, inboundCurrent.getY(), inboundCurrent.getZ() + 0.5);
			if (!level.addFreshEntity(dummy)) throw new IllegalStateException("Could not add caravan recovery fixture trader");
			dummy.addTag("vp_caravan");
			dummy.addTag("vp_caravan_bell:" + source.asLong());
			invokePersist(level, state);
			Object recoveredState = invokeAdopt(level, dummy);
			check(recoveredState != null && eastKey.equals(roadKey(recoveredState))
				&& roadCursor(recoveredState) == inboundCursor,
				"vanilla trader recovery preserves the active canonical road and pending cursor"); checks++;
			check(inbound.equals(invokeWaypoint(level, a, inboundCurrent, source, recoveredState)),
				"recovered caravan resumes the same physical road waypoint"); checks++;
			removeActive(dummy);

			// Paved endpoints must not make an unfinished middle section look like a usable road.
			int gapIndex = Math.max(1, inboundIndex / 2);
			BlockPos gap = RoadRoute.point(roadState, eastKey, source, east, gapIndex);
			int savedCursor = roadCursor(state);
			level.setBlock(gap.below(), Blocks.STONE.defaultBlockState(), 3);
			BlockPos gapFallback = invokeWaypoint(level, a, inboundCurrent, source, state);
			check(gapFallback == null && roadCursor(state) == savedCursor && eastKey.equals(roadKey(state)),
				"a newly blocked saved-road segment falls back without losing caravan progress"); checks++;
			pave(level, roadState, source, east, eastKey);
			BlockPos resumedInbound = invokeWaypoint(level, a, inboundCurrent, source, state);
			check(inbound.equals(resumedInbound) && roadCursor(state) == savedCursor,
				"repairing the road resumes the same en-route waypoint"); checks++;
			BlockPos obstructedFeet = surfaceFeet(level, RoadRoute.point(roadState, eastKey, source, east, savedCursor));
			level.setBlock(obstructedFeet, Blocks.STONE.defaultBlockState(), 3);
			check(invokeWaypoint(level, a, inboundCurrent, source, state) == null && roadCursor(state) == savedCursor,
				"a block above the paved surface makes the road physically unusable without discarding progress"); checks++;
			level.setBlock(obstructedFeet, Blocks.AIR.defaultBlockState(), 3);
			check(inbound.equals(invokeWaypoint(level, a, inboundCurrent, source, state)),
				"clearing the obstruction makes the saved waypoint usable again"); checks++;
			BlockPos nextInbound = invokeWaypoint(level, a, surfaceFeet(level,
				RoadRoute.point(roadState, eastKey, source, east, savedCursor)), source, state);
			check(nextInbound != null && roadCursor(state) < savedCursor,
				"reaching a waypoint advances the inbound cursor once, toward the destination"); checks++;

			Object returningState = caravanState(dummy, level, a, source);
			int returningIndex = Math.min(6, eastLength - 8);
			BlockPos returningCurrent = surfaceFeet(level, RoadRoute.point(roadState, eastKey, source, east, returningIndex));
			BlockPos returning = invokeWaypoint(level, a, returningCurrent, east, returningState);
			int returningCursor = indexOf(roadState, eastKey, source, east, returning);
			check(returningCursor > returningIndex && returningCursor <= eastLength
				&& returning.distSqr(east) < returningCurrent.distSqr(east), "departing caravan advances along the same road in the reverse direction"); checks++;

			Caravan.State exitLeg = (Caravan.State) returningState;
			exitLeg.routeBell = east;
			exitLeg.routeDimension = dimension;
			BlockPos pavedEnd = null;
			for (int i = eastLength; i >= 0 && pavedEnd == null; i--) {
				pavedEnd = RoadRoute.walkablePavedFeet(level, RoadRoute.point(roadState, eastKey, source, east, i));
			}
			BlockPos savedOffRoadSpawn = east.offset(-18, 0, -18);
			check(pavedEnd != null && Caravan.roadWaypoint(level, a, pavedEnd, savedOffRoadSpawn, exitLeg, true) == null
				&& exitLeg.roadCursor > eastLength,
				"reaching the real paved return endpoint completes the road leg"); checks++;
			var priorDummyPosition = dummy.position();
			BlockPos awayFromPaving = east.offset(-12, 0, -7);
			dummy.setPos(awayFromPaving.getX() + .5, awayFromPaving.getY(), awayFromPaving.getZ() + .5);
			check(Caravan.roadWaypoint(level, a, awayFromPaving, savedOffRoadSpawn, exitLeg, true) == null
				&& Caravan.routeEndpointNearby(dummy, savedOffRoadSpawn, exitLeg, true),
				"the final safe local leg can leave the endpoint radius without snapping back onto the completed road"); checks++;
			dummy.setPos(priorDummyPosition);


			// A route flag and geometry alone are insufficient: without any paved surface the navigator falls back.
			unpave(level, roadState, source, east, eastKey);
			BlockPos missingFallback = invokeWaypoint(level, a, inboundCurrent, east, caravanState(dummy, level, a, source));
			check(missingFallback == null, "unpaved route falls back to the vanilla destination"); checks++;
			pave(level, roadState, source, east, eastKey);

			// Departure must issue a real donkey navigation path; reaching cleanup keeps freight but releases ownership.
			BlockPos donkeyStart = source.east(3);
			if (!level.hasChunkAt(donkeyStart)) throw new IllegalStateException("Caravan road check donkey fixture chunk must be loaded: " + donkeyStart);
			departureDonkey = EntityTypes.DONKEY.spawn(level, donkeyStart, EntitySpawnReason.COMMAND);
			if (departureDonkey == null) throw new IllegalStateException("Could not spawn caravan departure donkey fixture");
			// A command-spawned fixture has not received its first physics tick; vanilla ground navigation requires support state.
			departureDonkey.setOnGround(true);
			// The caravan origin is the bell; a donkey standing on its own spawn point is inside the two-block
			// trader lane and, by design (safeHomeArrivalCell), not yet arrived. It waits in the 2-to-4-block ring.
			Caravan.State departureState = new Caravan.State(dummy, level, a, source, 0);
			departureState.llamas.add(departureDonkey.getUUID());
			departureDonkey.addTag("vp_caravan");
			departureDonkey.addTag("vp_caravan_bell:" + source.asLong());
			departureDonkey.setPersistenceRequired();
			departureDonkey.setTamed(true);
			departureDonkey.setLeashedTo(dummy, true);
			var departureChest = departureDonkey.getSlot(499);
			if (departureChest == null) throw new IllegalStateException("Departure donkey has no chest SlotAccess 499");
			if (!departureChest.set(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.CHEST)))
				throw new IllegalStateException("Departure donkey rejected chest SlotAccess 499; tamed=" + departureDonkey.isTamed());
			if (!departureDonkey.hasChest()) throw new IllegalStateException("Departure donkey accepted slot 499 but hasChest() is false");
			// Donkey cargo slots are created when its chest is equipped; query them afterward.
			var departureCargo = departureDonkey.getSlot(502);
			if (departureCargo == null) throw new IllegalStateException("Departure donkey has no cargo SlotAccess 502 after equipping its chest");
			if (!departureCargo.set(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BRICK, 3)))
				throw new IllegalStateException("Departure donkey rejected cargo SlotAccess 502 after equipping its chest");
			BlockPos approach = Caravan.safePackDonkeyApproach(level, departureDonkey, dummy);
			check(approach != null && !Caravan.packAnimalsCanKeepUp(level, departureState, dummy),
				"a distant loaded pack donkey requires an approach path before departure can continue"); checks++;
			var positionBeforeGuide = departureDonkey.position();
			var departurePath = departureDonkey.getNavigation().createPath(approach, 1);
			check(departurePath != null && departurePath.canReach(),
				"settled freight donkey has a reachable path to its safe caravan approach [goal=" + approach + "]"); checks++;
			Caravan.guideDepartingDonkeys(level, departureState, dummy, level.getGameTime());
			check(departureDonkey.getLeashHolder() == dummy && departureDonkey.getNavigation().isInProgress()
				&& departureDonkey.position().equals(positionBeforeGuide),
				"departure guides the real donkey with vanilla navigation and does not teleport it"); checks++;
			check(Caravan.packAnimalsAtSpawn(level, departureState), "departure waits until the loaded donkey is physically at its destination"); checks++;
			check(invokeCleanup(level, departureState), "completed departure cleans up after cargo is secured"); checks++;
			check(departureDonkey.isAlive() && departureDonkey.getLeashHolder() == null
				&& !departureDonkey.entityTags().contains("vp_caravan")
				&& !departureDonkey.entityTags().contains("vp_caravan_bell:" + source.asLong())
				&& !departureState.llamas.contains(departureDonkey.getUUID())
				&& departureDonkey.getSlot(502).get().getCount() == 3,
				"destination cleanup releases the freight donkey while preserving its real cargo"); checks++;

			// A stored route may cross unknown chunks. The test destination stays remote and must never be loaded.
			TradeNetwork.Link remoteLink = new TradeNetwork.Link(dimension, remote, "Fern", 90, true, 0, 0);
			Network.save(a.bellEntity(), TradeNetwork.create(source).withLinks(List.of(remoteLink, ac)));
			String remoteKey = dimension + remote.asLong();
			Map<String, Long> remoteRoadState = new HashMap<>(roadState);
			List<BlockPos> remotePoints = new java.util.ArrayList<>();
			for (int x = source.getX(); x <= remote.getX(); x++) remotePoints.add(new BlockPos(x, 0, source.getZ()));
			storeCanonical(remoteRoadState, remoteKey, source, remote, remotePoints);
			check(RoadRoute.ensure(level, source, remote, remoteRoadState, remoteKey, null, null)
				&& !level.hasChunkAt(remote), "remote canonical route geometry is accepted without loading its endpoint chunk"); checks++;
			a.bellEntity().setAttached(VillagerPlus.ROADS, Map.copyOf(remoteRoadState)); a.dirty();
			BlockPos unloadedFallback = invokeWaypoint(level, a, inboundCurrent, remote, caravanState(dummy, level, a, source));
			check(unloadedFallback == null && !level.hasChunkAt(remote), "unloaded route section uses vanilla fallback without forced chunk loading"); checks++;
		} finally {
			if (dummy != null) removeActive(dummy);
			if (dummy != null) dummy.discard();
			if (departureDonkey != null) {
				var cargo = departureDonkey.getSlot(502);
				if (cargo != null) cargo.set(net.minecraft.world.item.ItemStack.EMPTY);
				Caravan.syncCargoVisual(level, departureDonkey);
				departureDonkey.discard();
			}
			restore(level, before);
			BlockEntity restored = level.getBlockEntity(source);
			if (restored != null) {
				restoreAttachment(restored, VillagerPlus.NETWORK, oldSourceNetwork);
				restoreAttachment(restored, VillagerPlus.ROADS, oldSourceRoads);
				restoreAttachment(restored, VillagerPlus.VILLAGE, oldSourceVillage);
				restored.setChanged();
			}
		}
		return checks;
	}

	private static int checkCosmeticRiderGoal(ServerLevel level, BlockPos source, BlockPos peer, String roadKey) {
		var trader = de.villagerplus.entity.ModEntities.CARAVAN_TRADER.create(level, EntitySpawnReason.COMMAND);
		var donkey = EntityTypes.DONKEY.create(level, EntitySpawnReason.COMMAND);
		var foreignDisplay = EntityTypes.ITEM_DISPLAY.create(level, EntitySpawnReason.COMMAND);
		var ordinaryHorse = EntityTypes.HORSE.create(level, EntitySpawnReason.COMMAND);
		var rider = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
		if (trader == null || donkey == null || foreignDisplay == null || ordinaryHorse == null || rider == null) {
			throw new IllegalStateException("Could not create cosmetic cargo rider fixtures");
		}
		int checks = 0;
		try {
			trader.setPos(Vec3.atBottomCenterOf(source.east(3)));
			donkey.setPos(Vec3.atBottomCenterOf(source.east(6)));
			ordinaryHorse.setPos(Vec3.atBottomCenterOf(source.east(14)));
			foreignDisplay.setPos(trader.position());
			rider.setPos(trader.position());
			for (var fixture : List.of(trader, donkey, foreignDisplay, ordinaryHorse, rider)) {
				if (!level.addFreshEntity(fixture)) throw new IllegalStateException("Could not add cargo rider fixture " + fixture.getType());
			}
			var visit = new Caravan.State(trader.getUUID(), level.dimension(), source, source, -1, level.getGameTime());
			visit.routeBell = peer;
			visit.routeDimension = Network.dim(level);
			visit.roadKey = roadKey;
			visit.llamas.add(donkey.getUUID());
			Caravan.registerActiveStateForChecks(visit);
			donkey.setLeashedTo(trader, true);
			check(donkey.getSlot(AbstractHorse.CHEST_SLOT_OFFSET).set(new ItemStack(Items.CHEST))
				&& donkey.getSlot(AbstractHorse.INVENTORY_SLOT_OFFSET + 2).set(new ItemStack(Items.BRICK, 3)),
				"real chest-backed cargo prepares a cosmetic display"); checks++;
			Caravan.syncCargoVisual(level, donkey);
			if (!(donkey.getFirstPassenger() instanceof ItemDisplay display)) throw new IllegalStateException("Cargo sync did not mount its own display");
			Path path = installGoalFixturePath(level, donkey, source.east(6));
			check(!donkey.isTamed() && donkey.getNavigation().getPath() == path && !donkey.getNavigation().isDone(),
				"untamed pack has an installed controlled two-node path before checking its native goal"); checks++;
			var goal = new RunAroundLikeCrazyGoal(donkey, 1.2);
			check(Caravan.hasOnlyManagedCargoRider(donkey) && !goal.canUse() && !goal.canContinueToUse()
				&& donkey.getNavigation().getPath() == path && !donkey.isTamed() && display.getVehicle() == donkey
				&& donkey.getSlot(AbstractHorse.INVENTORY_SLOT_OFFSET + 2).get().getCount() == 3,
				"native untamed-rider goal yields only to tracked cosmetic cargo, without changing navigation, taming or the real freight"); checks++;
			visit.roadKey = null;
			check(!Caravan.hasOnlyManagedCargoRider(donkey) && goal.canContinueToUse(),
				"the same tracked visual outside managed linked travel does not change the native goal"); checks++;
			visit.roadKey = roadKey;
			check(rider.startRiding(donkey, true, true) && rider.getVehicle() == donkey
				&& donkey.getPassengers().size() == 2 && donkey.getPassengers().contains(rider)
				&& donkey.getPassengers().contains(display) && display.getVehicle() == donkey
				&& !Caravan.hasOnlyManagedCargoRider(donkey) && goal.canContinueToUse(),
				"an additional actual living rider preserves the vanilla goal even with the tracked visual"); checks++;
			rider.stopRiding();
			display.stopRiding();
			foreignDisplay.addTag("vp_caravan_cargo_visual");
			foreignDisplay.addTag("vp_caravan_cargo_owner:" + donkey.getUUID());
			check(foreignDisplay.startRiding(donkey, true, true) && donkey.getPassengers().size() == 1
				&& donkey.getFirstPassenger() == foreignDisplay && !Caravan.hasOnlyManagedCargoRider(donkey) && goal.canContinueToUse(),
				"an untracked lookalike passenger is never accepted from tags alone"); checks++;
			foreignDisplay.stopRiding();
			installGoalFixturePath(level, ordinaryHorse, source.east(14));
			check(foreignDisplay.startRiding(ordinaryHorse, true, true) && ordinaryHorse.getPassengers().size() == 1
				&& ordinaryHorse.getFirstPassenger() == foreignDisplay && !Caravan.hasOnlyManagedCargoRider(ordinaryHorse)
				&& new RunAroundLikeCrazyGoal(ordinaryHorse, 1.2).canContinueToUse(),
				"the same native goal still runs on an ordinary untamed horse"); checks++;
			return checks;
		} finally {
			Caravan.removeActiveStateForChecks(trader.getUUID());
			foreignDisplay.discard();
			rider.discard();
			var cargo = donkey.getSlot(AbstractHorse.INVENTORY_SLOT_OFFSET + 2);
			if (cargo != null) cargo.set(ItemStack.EMPTY);
			Caravan.syncCargoVisual(level, donkey);
			donkey.discard();
			ordinaryHorse.discard();
			trader.discard();
		}
	}

	/** Direct goal test: install a short synthetic path only on the already prepared, loaded road fixture. */
	private static Path installGoalFixturePath(ServerLevel level, AbstractHorse actor, BlockPos start) {
		BlockPos end = start.east();
		check(actor.blockPosition().equals(start) && CaravanSites.canStand(level, actor, start, List.of())
			&& CaravanSites.canStand(level, actor, end, List.of()), "controlled goal path uses two loaded, supported road cells");
		actor.setOnGround(true);
		Path path = new Path(List.of(new Node(start.getX(), start.getY(), start.getZ()),
			new Node(end.getX(), end.getY(), end.getZ())), end, true);
		check(actor.getNavigation().moveTo(path, 1.0) && actor.getNavigation().getPath() == path && !actor.getNavigation().isDone(),
			"vanilla navigation accepts the controlled path for the direct goal test");
		return path;
	}

	private static Set<BlockPos> fixturePositions(BlockPos a, BlockPos b, BlockPos c) {
		Set<BlockPos> positions = new HashSet<>();
		corridor(positions, a, b);
		corridor(positions, a, c);
		return positions;
	}

	private static void corridor(Set<BlockPos> positions, BlockPos from, BlockPos to) {
		int dx = Integer.compare(to.getX(), from.getX()), dz = Integer.compare(to.getZ(), from.getZ());
		for (int i = 0; i <= Math.abs(to.getX() - from.getX()) + Math.abs(to.getZ() - from.getZ()); i++) {
			int x = from.getX() + dx * i, z = from.getZ() + dz * i;
			for (int side = -1; side <= 1; side++) {
				int px = x + (dx != 0 ? 0 : side), pz = z + (dz != 0 ? 0 : side);
				for (int y = from.getY() - 2; y <= from.getY() + 2; y++) positions.add(new BlockPos(px, y, pz));
			}
		}
	}

	private static Map<BlockPos, Cell> snapshot(ServerLevel level, Set<BlockPos> positions) {
		Map<BlockPos, Cell> snapshot = new HashMap<>();
		for (BlockPos pos : positions) {
			BlockEntity entity = level.getBlockEntity(pos);
			snapshot.put(pos.immutable(), new Cell(level.getBlockState(pos), entity == null ? null : entity.saveWithFullMetadata(level.registryAccess())));
		}
		return snapshot;
	}

	private static void prepareGround(ServerLevel level, BlockPos a, BlockPos b, BlockPos c) {
		Set<BlockPos> positions = fixturePositions(a, b, c);
		for (BlockPos pos : positions) {
			if (pos.getY() == a.getY() - 1) level.setBlock(pos, Blocks.GRASS_BLOCK.defaultBlockState(), 3);
			else if (pos.getY() == a.getY() - 2) level.setBlock(pos, Blocks.STONE.defaultBlockState(), 3);
			else level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
		}
	}

	private static VillageRef placeVillage(ServerLevel level, BlockPos pos) {
		level.setBlock(pos, Blocks.BELL.defaultBlockState(), 3);
		BlockEntity entity = level.getBlockEntity(pos);
		if (!(entity instanceof BellBlockEntity bell)) throw new IllegalStateException("Fixture bell was not created at " + pos);
		VillageData data = new VillageData();
		bell.setAttached(VillagerPlus.VILLAGE, data);
		return new VillageRef(pos, data, bell);
	}

	private static void pave(ServerLevel level, Map<String, Long> roads, BlockPos a, BlockPos b, String key) {
		int length = RoadRoute.length(roads, key, a, b);
		for (int i = 0; i <= length; i++) {
			BlockPos point = RoadRoute.point(roads, key, a, b, i);
			boolean alongX = RoadRoute.alongX(roads, key, a, b, i);
			for (int side = -1; side <= 1; side++) {
				BlockPos paving = point.offset(alongX ? 0 : side, -1, alongX ? side : 0);
				level.setBlock(paving, Blocks.GRAVEL.defaultBlockState(), 3);
			}
		}
	}

	private static void storeCanonical(Map<String, Long> roads, String key, BlockPos a, BlockPos b, List<BlockPos> points) throws Exception {
		Method store = RoadRoute.class.getDeclaredMethod("store", Map.class, String.class, BlockPos.class, BlockPos.class,
			List.class, long.class, Map.class);
		store.setAccessible(true);
		store.invoke(null, roads, key, a, b, points, 3L, Map.of());
	}

	private static void unpave(ServerLevel level, Map<String, Long> roads, BlockPos a, BlockPos b, String key) {
		int length = RoadRoute.length(roads, key, a, b);
		for (int i = 0; i <= length; i++) {
			BlockPos point = RoadRoute.point(roads, key, a, b, i);
			boolean alongX = RoadRoute.alongX(roads, key, a, b, i);
			for (int side = -1; side <= 1; side++) {
				BlockPos paving = point.offset(alongX ? 0 : side, -1, alongX ? side : 0);
				level.setBlock(paving, Blocks.STONE.defaultBlockState(), 3);
			}
		}
	}

	private static BlockPos surfaceFeet(ServerLevel level, BlockPos point) {
		return new BlockPos(point.getX(), point.getY(), point.getZ());
	}

	private static Object caravanState(WanderingTrader trader, ServerLevel level, VillageRef ref, BlockPos spawn) throws Exception {
		Class<?> stateType = Class.forName("de.villagerplus.village.Caravan$State");
		Constructor<?> constructor = stateType.getDeclaredConstructor(WanderingTrader.class, ServerLevel.class, VillageRef.class, BlockPos.class, int.class);
		constructor.setAccessible(true);
		return constructor.newInstance(trader, level, ref, spawn, 0);
	}

	private static BlockPos invokeWaypoint(ServerLevel level, VillageRef ref, BlockPos current, BlockPos destination, Object state) throws Exception {
		Method method = Caravan.class.getDeclaredMethod("roadWaypoint", ServerLevel.class, VillageRef.class, BlockPos.class, BlockPos.class, state.getClass());
		method.setAccessible(true);
		return (BlockPos) method.invoke(null, level, ref, current, destination, state);
	}

	private static void invokePersist(ServerLevel level, Object state) throws Exception {
		Method method = Caravan.class.getDeclaredMethod("persistVisitState", ServerLevel.class, state.getClass());
		method.setAccessible(true);
		method.invoke(null, level, state);
	}

	private static boolean invokeCleanup(ServerLevel level, Caravan.State state) throws Exception {
		Method method = Caravan.class.getDeclaredMethod("cleanup", ServerLevel.class, Caravan.State.class);
		method.setAccessible(true);
		return Boolean.TRUE.equals(method.invoke(null, level, state));
	}

	private static Object invokeAdopt(ServerLevel level, WanderingTrader trader) throws Exception {
		Method method = Caravan.class.getDeclaredMethod("adoptTaggedCaravan", ServerLevel.class,
			net.minecraft.world.entity.npc.villager.AbstractVillager.class);
		method.setAccessible(true);
		if (!Boolean.TRUE.equals(method.invoke(null, level, trader))) return null;
		return activeState(trader);
	}

	private static Object activeState(WanderingTrader trader) throws Exception {
		Field field = Caravan.class.getDeclaredField("ACTIVE");
		field.setAccessible(true);
		return ((Map<?, ?>) field.get(null)).get(trader.getUUID());
	}

	private static void removeActive(WanderingTrader trader) {
		try {
			Field field = Caravan.class.getDeclaredField("ACTIVE");
			field.setAccessible(true);
			((Map<?, ?>) field.get(null)).remove(trader.getUUID());
		} catch (ReflectiveOperationException exception) {
			throw new IllegalStateException("Could not clear adopted caravan fixture", exception);
		}
	}

	private static int indexOf(Map<String, Long> state, String key, BlockPos a, BlockPos b, BlockPos waypoint) {
		if (waypoint == null) return -1;
		int length = RoadRoute.length(state, key, a, b);
		for (int i = 0; i <= length; i++) {
			BlockPos point = RoadRoute.point(state, key, a, b, i);
			if (point.getX() == waypoint.getX() && point.getZ() == waypoint.getZ()) return i;
		}
		return -1;
	}

	private static String roadKey(Object state) throws Exception {
		Field field = state.getClass().getDeclaredField("roadKey");
		field.setAccessible(true);
		return (String) field.get(state);
	}

	private static int roadCursor(Object state) throws Exception {
		Field field = state.getClass().getDeclaredField("roadCursor");
		field.setAccessible(true);
		return field.getInt(state);
	}

	private static void restore(ServerLevel level, Map<BlockPos, Cell> before) {
		for (BlockPos pos : before.keySet()) level.removeBlockEntity(pos);
		before.forEach((pos, cell) -> level.setBlock(pos, cell.state(), 3));
		before.forEach((pos, cell) -> {
			if (cell.data() == null) return;
			BlockEntity entity = BlockEntity.loadStatic(pos, cell.state(), cell.data().copy(), level.registryAccess());
			if (entity != null) level.setBlockEntity(entity);
		});
	}

	private static <T> T attached(BlockEntity entity, AttachmentType<T> type) {
		return entity == null ? null : entity.getAttached(type);
	}

	private static <T> void restoreAttachment(BlockEntity entity, AttachmentType<T> type, Object value) {
		if (value == null) entity.removeAttached(type);
		else entity.setAttached(type, (T) value);
	}

	private static void check(boolean value, String message) {
		if (!value) throw new IllegalStateException("Caravan road: " + message);
	}

	private record Cell(BlockState state, CompoundTag data) { }
}
