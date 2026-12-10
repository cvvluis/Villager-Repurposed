package de.villagerplus.job;

import de.villagerplus.Config;
import de.villagerplus.VillagerPlus;
import de.villagerplus.build.Blueprints;
import de.villagerplus.build.Builder;
import de.villagerplus.build.Wall;
import de.villagerplus.net.SetZone;
import de.villagerplus.village.Anchor;
import de.villagerplus.village.Development;
import de.villagerplus.village.Specials;
import de.villagerplus.village.VillageExtent;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.VillageStyle;
import de.villagerplus.village.ZonePolicy;
import de.villagerplus.village.Villages;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.clock.ServerClockManager;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;

/** Bounded G15 integration proof in a prepared private sky site; no direct Builder or job invocation. */
public final class WallFundingLiveChecks {
	private static final BlockPos SITE = new BlockPos(38120, 260, 38120);
	private static final int RESTART_RADIUS = 40;
	private static Stage stage, restartBefore, restartAfter;

	private WallFundingLiveChecks() { }

	public static int run(ServerLevel level) {
		if (stage == null) stage = new Stage(level);
		try {
			if (!stage.ready()) return -1;
			if (stage.mason == null) { stage.setup(); return -1; }
			int count = stage.observe();
			if (count > 0) { stage.cleanup(); stage = null; }
			return count;
		} catch (RuntimeException e) {
			stage.cleanup();
			stage = null;
			throw e;
		}
	}

	/** Only on a disposable world. Leave the protected second column and all persisted state for a real JVM stop. */
	public static int runRestartBefore(ServerLevel level) {
		if (restartBefore == null) restartBefore = new Stage(level, true);
		if (restartBefore.mason == null) {
			if (!restartBefore.ready()) return -1;
			restartBefore.setup();
			return -1;
		}
		restartBefore.keepRestartFixtureLoaded();
		if (restartBefore.promotedAt < 0L && restartBefore.observe() < 0) return -1;
		return restartBefore.observeRestart(false);
	}

	/** Run in a new JVM against the same disposable world, with the printed phase-one owner UUID. */
	public static int runRestartAfter(ServerLevel level) {
		if (restartAfter == null) restartAfter = new Stage(level, true);
		if (restartAfter.mason == null) {
			if (!restartAfter.ready() || !restartAfter.reopen()) return -1;
		}
		restartAfter.keepRestartFixtureLoaded();
		return restartAfter.observeRestart(true);
	}

	private static final class Stage {
		final ServerLevel level;
		final BlockPos bell = SITE.north(3), central = bell.east(3), warehouse = bell.west(8);
		final Set<ChunkPos> chunks = new LinkedHashSet<>();
		final Map<BlockPos, BlockState> previous = new LinkedHashMap<>();
		final List<Villager> actors = new ArrayList<>();
		final long clock;
		final boolean restart;
		Container main, storage;
		Villager mason;
		VillageRef ref;
		Vec3 initial, last;
		long began, requested = -1, crafted = -1, promotedAt = -1;
		long nextFixtureTicketRefresh, nextRestartTrace;
		int checkpointStock, blockedTicks;
		Object emptyRequest;
		double peak;
		int movedCells;

		Stage(ServerLevel level) { this(level, false); }

		Stage(ServerLevel level, boolean restart) {
			this.level = level;
			this.restart = restart;
			this.clock = level.getOverworldClockTime();
			for (int x = (SITE.getX() - (restart ? 43 : 13)) >> 4; x <= (SITE.getX() + 13) >> 4; x++) {
				for (int z = (SITE.getZ() - (restart ? 45 : 8)) >> 4; z <= (SITE.getZ() + 23) >> 4; z++) chunks.add(new ChunkPos(x,z));
			}
		}

		boolean ready() {
			boolean ready = true;
			for (ChunkPos cp : chunks) {
				level.getChunkSource().addTicketWithRadius(Anchor.WALL_WORK, cp, 2);
				var chunk = level.getChunkSource().getChunkNow(cp.x(), cp.z());
				if (chunk == null || !chunk.getFullStatus().isOrAfter(FullChunkStatus.ENTITY_TICKING)
						|| !level.isPositionEntityTicking(cp.getMiddleBlockPosition(SITE.getY()))) ready = false;
			}
			if (ready) nextFixtureTicketRefresh = level.getGameTime() + 120;
			return ready;
		}

		/** Startup needs every fixture chunk ready. Later samples never wait on the whole rectangle again. */
		void keepRestartFixtureLoaded() {
			long now = level.getGameTime();
			if (now < nextFixtureTicketRefresh) return;
			for (ChunkPos cp : chunks) level.getChunkSource().addTicketWithRadius(Anchor.WALL_WORK, cp, 2);
			nextFixtureTicketRefresh = now + 120;
		}

		void setup() {
			String biome = level.getBiome(bell).unwrapKey().map(k -> k.identifier().getPath()).orElse("plains");
			require(biome.contains("beach") || !(biome.contains("desert") || biome.contains("badlands")),
				"loaded wall fixture must use a non-desert live biome; found " + biome);
			require(!level.isRaining() && !level.isThundering(), "clear weather for ordinary mason work");
			for (int x=-12; x<=12; x++) for (int z=-7; z<=23; z++)
				put(SITE.offset(x,-1,z), Blocks.STONE.defaultBlockState());
			if (restart) {
				// Close only the needed northwest corridor and its connection to the ordinary village floor.
				for (int x=-43; x<=-13; x++) for (int z=-44; z<=-5; z++)
					put(SITE.offset(x,-1,z), Blocks.STONE.defaultBlockState());
				for (int x=-12; x<=12; x++) for (int z=-44; z<=-8; z++)
					put(SITE.offset(x,-1,z), Blocks.STONE.defaultBlockState());
			}
			put(bell, Blocks.BELL.defaultBlockState());
			put(central, Blocks.CHEST.defaultBlockState());
			put(warehouse, Blocks.BARREL.defaultBlockState());
			var be = (BellBlockEntity) level.getBlockEntity(bell);
			var data = be.getAttachedOrCreate(VillagerPlus.VILLAGE);
			ref = new VillageRef(bell,data,be);
			data.chest = Optional.of(central);
			data.extra.lager = Optional.of(warehouse);
			data.extra.lagerChests.add(warehouse);
			data.extra.school = Optional.of(bell.west(7).south(3));
			Specials.set(ref, Blueprints.GRANARY,bell.west(7).south(1));
			Specials.set(ref, Blueprints.TOOLSHED,bell.west(7).south(2));
			Specials.set(ref, Blueprints.KITCHEN,bell.west(7).south(4));
			data.wellBuilt = true;
			data.townHallBuilt = true;
			data.popAtLastHouse = Config.WALL_POP;
			if (restart) {
				protect(columnPos(1));
				protect(columnPos(2));
				protect(workStand(0));
			}

			int edge = Config.WALL_MIN_VILLAGE_RADIUS;
			be.setAttached(VillagerPlus.VILLAGE_EXTENT, VillageExtent.of(new BoundingBox(
				bell.getX()-edge, bell.getY()-1, bell.getZ()-edge, bell.getX()+edge, bell.getY()+2, bell.getZ()+edge)));
			main = (Container) level.getBlockEntity(central);
			storage = (Container) level.getBlockEntity(warehouse);
			require(main!=null && storage!=null && main.isEmpty() && storage.isEmpty(), "new registered public central chest and warehouse barrel");
			main.setItem(0,new ItemStack(Items.STONE_BRICKS,4));
			main.setItem(1,new ItemStack(Items.STONE,4));
			storage.setItem(0,new ItemStack(Items.STONE_BRICKS,64));
			storage.setItem(1,new ItemStack(Items.STONE_BRICKS,64));
			storage.setItem(2,new ItemStack(Items.STONE_BRICKS,56));
			main.setChanged(); storage.setChanged();

			var beds = new ArrayList<BlockPos>();
			for (int z=7; z<=22 && beds.size()<=Config.WALL_POP; z+=3) {
				for (int x=-9; x<=9 && beds.size()<=Config.WALL_POP; x+=3) {
					BlockPos head = SITE.offset(x,0,z), foot = head.south();
					var bed = net.minecraft.world.level.block.Block.byItem(Items.BED.white()).defaultBlockState().setValue(BedBlock.FACING,Direction.NORTH);
					put(foot,bed.setValue(BedBlock.PART,BedPart.FOOT));
					put(head,bed.setValue(BedBlock.PART,BedPart.HEAD));
					if (level.getPoiManager().getType(head).isEmpty()) level.getPoiManager().add(head,
						net.minecraft.core.registries.BuiltInRegistries.POINT_OF_INTEREST_TYPE.getOrThrow(PoiTypes.HOME));
					beds.add(head);
				}
			}
			require(beds.size()==Config.WALL_POP+1,"distinct physical beds plus one unassigned POI");
			long now = level.getGameTime();
			for (int i=0; i<Config.WALL_POP; i++) {
				BlockPos bed = beds.get(i);
				var ticket = level.getPoiManager().take(h->h.is(PoiTypes.HOME),(h,pos)->bed.equals(pos),bed,1);
				require(ticket.filter(bed::equals).isPresent(),"physical bedtime reservation "+bed);
				Villager resident = EntityTypes.VILLAGER.create(level,EntitySpawnReason.COMMAND);
				require(resident!=null,"adult fixture resident");
				actors.add(resident);
				boolean active = i==0;
				BlockPos feet = active ? central.south(8) : bed.east();
				var p = Vec3.atBottomCenterOf(feet);
				resident.setPos(p.x,p.y,p.z);
				resident.setOnGround(true);
				resident.setNoAi(!active);
				resident.setPersistenceRequired();
				resident.addTag("vp090_fixture");
				resident.setVillagerData(resident.getVillagerData().withProfession(level.registryAccess(),
					active ? VillagerProfession.MASON : VillagerProfession.NITWIT));
				resident.setVillagerXp(1);
				require(level.addFreshEntity(resident),"registered ordinary resident "+i);
				Villages.bindResident(level,ref,resident,bed);
				var state = JobManager.state(resident);
				state.nextHousing = now+1000;
				if (!active) state.cooldownUntil = now+1000;
				resident.getAttachedOrCreate(VillagerPlus.MEMORY).lastMeal = Math.max(1,now);
				if (active) mason = resident;
			}
			require(Villages.residents(level,ref,Config.VILLAGE_RADIUS,v->true).size()==Config.WALL_POP
				&& Builder.nextSpecial(ref,Config.WALL_POP)==null && Development.neededWallRadius(level,ref)>0,
				"ordinary 36-person wall eligibility with civic prerequisites and a sufficient saved extent");
			require(level.getPoiManager().exists(beds.getLast(),h->h.is(PoiTypes.HOME)),
				"extra home POI is actually present");
			emptyRequest = data.wallStockRequest(now);
			setClock(Math.floorDiv(clock,24000L)*24000L+1400);
			began = now;
			initial = last = mason.position();
			if (restart) System.out.println("VP_G15_RESTART_READY BEFORE tick="+began+" owner="+mason.getUUID());
		}

		int observe() {
			long now = level.getGameTime(), elapsed = now-began;
			if (elapsed%100==0) System.out.println("VP_G15_WALL_TRACE elapsed="+elapsed+" request="+requested+" crafted="+crafted
				+" pos="+mason.position()+" activity="+JobManager.activityOf(mason,level));
			var pos = mason.position();
			peak = Math.max(peak,last.distanceTo(pos));
			if (!last.equals(pos) && !BlockPos.containing(last).equals(mason.blockPosition())) movedCells++;
			last=pos;
			require(mason.isAlive() && peak<1.6,"normal unteleported mason navigation");
			int centralBricks = JobUtil.count(main,s->s.is(Items.STONE_BRICKS));
			int warehouseBricks = JobUtil.count(storage,s->s.is(Items.STONE_BRICKS));
			int stone = JobUtil.count(main,s->s.is(Items.STONE));
			var data = ref.data();
			require(warehouseBricks==184,"warehouse brick share stays untouched during funding");
			var demand = data.wallStockRequest(now);
			if (requested<0 && !Objects.equals(demand,emptyRequest)) {
				require(!data.hasPlan() && data.buildProjects.isEmpty() && data.wanted.isEmpty()
					&& data.marketDemands.isEmpty() && centralBricks+warehouseBricks==188 && stone==4,
					"real scheduler publishes isolated unfunded stock request before drafting a wall");
				requested=elapsed;
				System.out.println("VP_G15_WALL_REQUEST elapsed="+elapsed+" request="+demand+" total=188");
			}
			if (crafted<0 && (centralBricks!=4 || stone!=4)) {
				require(requested>=0 && centralBricks==8 && stone==0
					&& pos.distanceTo(Vec3.atBottomCenterOf(central))<=4 && initial.distanceTo(pos)>=3 && movedCells>=3,
					"only one native physically reached public craft moved 188 to 192 using four stone");
				crafted=elapsed;
				System.out.println("VP_G15_WALL_PAID elapsed="+elapsed+" requested="+requested+" at="+pos+" stock=192 peak="+peak);
			}
			var wall = data.buildProjects.stream().filter(p->p.active() && Blueprints.WALL.equals(p.type())).findFirst().orElse(null);
			if (wall!=null || Blueprints.WALL.equals(data.planType) && data.hasPlan()) {
				int step = wall==null?data.planStep:wall.step();
				require(step==0 && crafted>=requested && crafted>=0 && centralBricks+warehouseBricks==192
					&& stone==0 && Objects.equals(demand,emptyRequest) && !data.wallBuilt && data.marketDemands.isEmpty(),
					"real wall promoted at step zero only after exact funding, without spending a block twice");
				if (restart) {
					require(wall != null && isSameWall(wall), "promoted wall has exact radius, saved origin and mason");
					promotedAt = now;
					initial = last = pos;
					peak = 0.0;
				}
				System.out.println("VP_G15_WALL_PROMOTE elapsed="+elapsed+" requested="+requested+" crafted="+crafted+" cursor="+step);
				return 5;
			}
			if (elapsed>=440) throw new IllegalStateException("G15 natural-dispatch fixture timed out: "
				+" request="+requested+" craft="+crafted+" bricks="+(centralBricks+warehouseBricks)+" stone="+stone
				+" pos="+pos+" activity="+JobManager.state(mason).activity+" queued="+data.buildProjects);
			return -1;
		}

		private BlockPos columnPos(int cursor) {
			int[] offset = Wall.ringOffset(RESTART_RADIUS, cursor);
			return bell.offset(offset[0], 0, offset[1]);
		}

		private BlockPos workStand(int cursor) {
			return columnPos(cursor).relative(Wall.inward(RESTART_RADIUS, cursor),11);
		}

		private void protect(BlockPos pos) {
			SetZone add = new SetZone(bell,pos.getX(),pos.getZ(),pos.getX(),pos.getZ(),"protected",false);
			require(ZonePolicy.actionFailure(ref, add) == null && ZonePolicy.apply(ref,add)
				&& ZonePolicy.blocksWork(ref,pos), "fixture protection registered at "+pos);
		}

		private List<Wall.Cell> cells(int cursor) {
			var style = VillageStyle.detect(level,bell,mason);
			var cells = Wall.column(level,bell,Blocks.STONE_BRICKS,Blocks.STONE_BRICK_STAIRS,style.fence(),RESTART_RADIUS,cursor);
			require(!cells.isEmpty(),"loaded bounded wall column "+cursor);
			return cells;
		}

		private boolean untouched(int cursor) {
			BlockPos base=columnPos(cursor);
			var inward=Wall.inward(RESTART_RADIUS,cursor);
			for (int depth=0;depth<Wall.THICK;depth++) for (int height=0;height<=11;height++) {
				BlockPos pos=base.relative(inward,depth).above(height);
				if (!de.villagerplus.world.LoadedColumns.ready(level,pos) || !level.getBlockState(pos).isAir()) return false;
			}
			return true;
		}

		private boolean isSameWall(de.villagerplus.village.VillageData.BuildProject p) {
			return p.active() && Blueprints.WALL.equals(p.type()) && p.origin().equals(bell)
				&& Development.wallPlanRadius(p.variant()) == RESTART_RADIUS
				&& p.owner().filter(mason.getUUID()::equals).isPresent();
		}

		boolean reopen() {
			String ownerText = System.getenv("VP_G15_EXPECTED_OWNER");
			require(ownerText != null && !ownerText.isBlank(), "restart uses UUID printed by first JVM");
			UUID owner = UUID.fromString(ownerText);
			var be = level.getBlockEntity(bell);
			require(be instanceof BellBlockEntity,"same saved bell");
			var data = be.getAttached(VillagerPlus.VILLAGE);
			require(data != null,"saved village attachment");
			var saved = data.buildProject(bell).orElseThrow();
			require(saved.owner().filter(owner::equals).isPresent() && saved.step()==1,"saved wall holds the exact first-JVM owner and cursor");
			if (!(level.getEntity(owner) instanceof Villager actor)) return false;
			mason=actor;
			ref=new VillageRef(bell,data,be);
			// Normal plaza work can relocate the now-empty central chest between the marker and the save.
			// Reload the actual saved public chest, not the fixture's original crafting position.
			main=ref.chest(level);
			storage=(Container)level.getBlockEntity(warehouse);
			require(main!=null && storage!=null && data.extra.lagerChests.contains(warehouse),
				"saved public central chest and registered warehouse barrel loaded");
			require(isSameWall(saved) && be.getAttachedOrElse(Wall.PROFILES,Map.of()).containsKey(RESTART_RADIUS+":0"),
				"same origin, radius, wall profile and owner loaded");
			var first = cells(0);
			require(first.stream().allMatch(cell -> Wall.matches(cell, level.getBlockState(cell.pos())))
				&& untouched(1)
				&& ZonePolicy.blocksWork(ref,columnPos(1)) && ZonePolicy.blocksWork(ref,columnPos(2))
				&& ZonePolicy.blocksWork(ref,workStand(0)), "first column survived reload and second/third still have live protection");
			checkpointStock=bricks();
			require(checkpointStock == 192 - paid(first) && JobUtil.count(main,s->s.is(Items.STONE))==0,
				"first paid block cost persisted without item regeneration");
			var target = columnPos(1);
			var zone = be.getAttachedOrElse(VillagerPlus.ZONES,List.of()).stream()
				.filter(z -> z.minX()==target.getX() && z.minZ()==target.getZ() && z.maxX()==target.getX() && z.maxZ()==target.getZ())
				.findFirst().orElseThrow();
			require(ZonePolicy.apply(ref,new SetZone(bell,target.getX(),target.getZ(),target.getX(),target.getZ(),zone.id(),true))
				&& !ZonePolicy.blocksWork(ref,target), "remove only the resumption fixture zone");
			this.promotedAt=level.getGameTime();
			initial=last=mason.position();
			System.out.println("VP_G15_RESTART_READY AFTER tick="+promotedAt+" owner="+mason.getUUID());
			return true;
		}

		private long paid(List<Wall.Cell> cells) { return cells.stream().filter(Wall.Cell::paid).count(); }
		private int bricks() {
			return JobUtil.count(main,s->s.is(Items.STONE_BRICKS))+JobUtil.count(storage,s->s.is(Items.STONE_BRICKS));
		}

		int observeRestart(boolean afterRestart) {
			long elapsed=level.getGameTime()-promotedAt;
			Vec3 pos=mason.position();
			peak=Math.max(peak,last.distanceTo(pos));
			last=pos;
			require(mason.isAlive() && peak<1.6,"no relocation during physical wall work");
			var data=ref.data();
			var wall=data.buildProject(bell).orElseThrow();
			if (elapsed >= nextRestartTrace) {
				nextRestartTrace = elapsed + 100;
				var walk = mason.getBrain().getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET)
					.map(target -> target.getTarget().currentBlockPosition().toShortString()).orElse("-");
				System.out.println("VP_G15_RESTART_WORK "+(afterRestart?"AFTER":"BEFORE")+" elapsed="+elapsed
					+" cursor="+wall.step()+" bricks="+bricks()+" pos="+pos+" walk="+walk
					+" activity="+JobManager.activityOf(mason,level));
			}
			require(isSameWall(wall) && !data.wallBuilt && JobUtil.count(main,s->s.is(Items.STONE))==0,
				"ordinary work never rewrites the saved wall identity or crafts extra material");
			int want=afterRestart?2:1;
			require(wall.step()<=want && ZonePolicy.blocksWork(ref,columnPos(want)) && untouched(want),
				"protected next column untouched and not skipped");
			if (wall.step()==want) {
				var profiles=ref.bellEntity().getAttachedOrElse(Wall.PROFILES,Map.of());
				require(profiles.containsKey(RESTART_RADIUS+":0") && (!afterRestart || profiles.containsKey(RESTART_RADIUS+":1")),
					"official builder already persisted the profile(s) before observation");
				var first=cells(0);
				var second=afterRestart ? cells(1) : List.<Wall.Cell>of();
				long physicallyPaid=paid(first)+paid(second);
				require(java.util.stream.Stream.concat(first.stream(),second.stream())
					.allMatch(cell -> Wall.matches(cell,level.getBlockState(cell.pos())))
					&& bricks()+physicallyPaid==192
					&& bricks()==(afterRestart ? checkpointStock-paid(second) : 192-paid(first)),
					"exact charge for only newly finished column");

				// The actor may walk across protection after processing this tick's legal placement.
				// Confirm the physical approach and that the preferred stand stayed protected, not the later foot sample's zoning.
				if (!afterRestart) require(initial.distanceTo(pos)>=3 && pos.distanceTo(Vec3.atBottomCenterOf(columnPos(0)))<=18
						&& ZonePolicy.blocksWork(ref,workStand(0)),
					"ordinary mason walked to the completed wall while the preferred stand stayed protected [pos="+pos+", initial="+initial+"]");
				if (++blockedTicks<24) return -1;
				System.out.println("VP_G15_RESTART_"+(afterRestart?"AFTER":"BEFORE")+" owner="+mason.getUUID()+" origin="+bell.toShortString()
					+" radius="+RESTART_RADIUS+" cursor="+wall.step()+" bricks="+bricks()+" paid="+physicallyPaid+" peak="+peak);
				return afterRestart?6:9;
			}
			if (elapsed>=2100) throw new IllegalStateException("G15 restart work timeout: after="+afterRestart
				+" cursor="+wall.step()+" bricks="+bricks()+" mason="+pos+" activity="+JobManager.activityOf(mason,level));
			return -1;
		}

		void put(BlockPos pos, BlockState state) {
			var old = level.getBlockState(pos);
			require(old.isAir() && previous.putIfAbsent(pos.immutable(),old)==null,"clear isolated sky cell "+pos);
			require(level.setBlock(pos,state,3),"placed fixture "+pos);
		}

		void setClock(long value) {
			var key = level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
			((ServerClockManager)level.getServer().overworld().clockManager()).setTotalTicks(key,value);
		}

		void cleanup() {
			for (Villager resident : actors) { Villages.forget(resident.getUUID()); resident.discard(); }
			if (main!=null) main.clearContent();
			if (storage!=null) storage.clearContent();
			for (var e:new ArrayList<>(previous.entrySet()).reversed()) level.setBlock(e.getKey(),e.getValue(),3);
			setClock(clock);
			for (ChunkPos cp:chunks) level.getChunkSource().removeTicketWithRadius(Anchor.WALL_WORK,cp,2);
		}
	}

	private static void require(boolean valid,String message) {
		if (!valid) throw new IllegalStateException("G15 live wall funding: "+message);
	}
}
