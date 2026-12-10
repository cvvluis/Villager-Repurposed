package de.villagerplus.build;

import de.villagerplus.VillagerPlus;
import de.villagerplus.dev.Checks090;
import de.villagerplus.job.BuildHaul;
import de.villagerplus.job.Ctx;
import de.villagerplus.job.JobState;
import de.villagerplus.job.JobUtil;
import de.villagerplus.village.VillageData;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.ZonePolicy;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Real School design step, controlled cursor excerpt and game timestamps, not a full school or native walk proof. */
public final class SchoolEmergencyZoneChecks {
	private static final int FLAGS = 2 | 16 | 32;
	private SchoolEmergencyZoneChecks() { }

	public static int run(ServerLevel level) throws Exception {
		BlockPos bell = new BlockPos(38424, 284, 38424), origin = bell.east(20);
		Direction facing = Direction.EAST;
		int variant = 28;
		Palette palette = new Palette(Blocks.OAK_PLANKS, Blocks.SPRUCE_PLANKS, Blocks.OAK_LOG,
			Blocks.COBBLESTONE, Blocks.OAK_PLANKS, Blocks.SPRUCE_STAIRS, Blocks.SPRUCE_SLAB, Blocks.GLASS_PANE,
			Blocks.OAK_PLANKS, Blocks.OAK_DOOR, Blocks.OAK_FENCE);
		List<Step> realSchool = Architect.build(Architect.designForPlan(Architect.Kind.SCHOOL, variant), palette, origin, facing);
		var roofSteps = realSchool.stream().filter(s -> s.item() == Items.SPRUCE_STAIRS && !s.optional() && s.cost() == 1
			&& s.pos().getY() > origin.getY() + 2).limit(3).toList();
		check(roofSteps.size()==3,"real School blueprint offers three ordinary paid roof stairs");
		Step prior = roofSteps.get(0), target = roofSteps.get(1), following = roofSteps.get(2);
		List<Step> excerpt = List.of(prior, target, following);

		if (Builder.EMERGENCY_MATERIAL_TICKS <= 0) throw new IllegalStateException("School protection probe requires enabled emergency wait");
		Method observe = Builder.class.getDeclaredMethod("observeEmergencyStep", Ctx.class, VillageRef.class, BlockPos.class,
			List.class, Container.class, List.class, boolean.class);
		Method place = Builder.class.getDeclaredMethod("continuePlan", Ctx.class, VillageRef.class, Container.class,
			Container.class, List.class, List.class, int.class, boolean.class, Step.class);
		Method mark = BuildHaul.class.getDeclaredMethod("markForCheck",ItemStack.class,Ctx.class,BlockPos.class,BlockPos.class);
		observe.setAccessible(true); place.setAccessible(true); mark.setAccessible(true);

		Map<BlockPos,BlockState> old = new LinkedHashMap<>();
		Villager mason=null, carrier=null;
		try {
			for (int cx=(bell.getX()-16)>>4; cx<=(origin.getX()+32)>>4; cx++) {
				for (int cz=(origin.getZ()-32)>>4; cz<=(origin.getZ()+32)>>4; cz++) level.getChunk(cx,cz);
			}
			for (int x=-17;x<=18;x++) for (int z=-17;z<=17;z++) put(level,old,origin.offset(x,-1,z),Blocks.STONE.defaultBlockState());
			remember(level,old,bell.below()); remember(level,old,bell);
			if (!old.containsKey(bell.east(3).below())) remember(level,old,bell.east(3).below());
			remember(level,old,bell.east(3));
			var ref=Checks090.fixtureForEquipment(level,bell);
			var data=ref.data();
			var depot=ref.chest(level);
			check(depot!=null&&depot.isEmpty(),"real ordinary public depot is empty");
			// One exact test-supplied stair, never an item produced by the emergency path.
			depot.setItem(0,new ItemStack(Items.SPRUCE_STAIRS));
			put(level,old,prior.pos(),prior.make().apply(Blocks.SPRUCE_STAIRS));
			remember(level,old,target.pos()); remember(level,old,following.pos());
			check(level.getBlockState(target.pos()).isAir()&&level.getBlockState(following.pos()).isAir(),
				"real roof cells not yet built");

			mason=fixtureVillager(level,origin.east(10));
			carrier=fixtureVillager(level,bell.west(2));
			var memory=mason.getAttachedOrCreate(VillagerPlus.MEMORY);
			var state=new JobState();
			var site=new SimpleContainer(5);
			site.setItem(4,new ItemStack(Items.DIRT,11));
			var construction=new ConstructionSite(origin,List.of(),List.of(),true);
			ref.bellEntity().setAttached(VillagerPlus.CONSTRUCTION,construction);
			long start=Math.max(level.getGameTime(),1);
			long due=start+Builder.EMERGENCY_MATERIAL_TICKS;
			data.planType=Blueprints.SCHOOL; data.planOrigin=Optional.of(origin); data.planDir=facing.get2DDataValue();
			data.planVariant=variant; data.planStep=1; data.planProgress=start; data.claimPlanBuilder(mason.getUUID());
			BlockPos source=ref.chestPos(level);
			var carrierCtx=new Ctx(level,carrier,new JobState(),carrier.getAttachedOrCreate(VillagerPlus.MEMORY),ref,start);
			var cargo=(ItemStack)mark.invoke(null,new ItemStack(Items.SPRUCE_STAIRS,2),carrierCtx,origin,source);
			carrier.getInventory().setItem(0,cargo);
			var cargoBefore=cargo.copy();
			String freight=carrier.getUUID()+"|minecraft:spruce_stairs|2|"+source.asLong();
			var manifest=new ArrayList<>(List.of(freight));
			var project=new VillageData.BuildProject(Blueprints.SCHOOL,origin,data.planDir,1,variant,Optional.empty(),start,
				Optional.of(mason.getUUID()),0,List.of(),new VillageData.ProjectHaul(List.of(site.getItem(4)),List.of(freight)),
				Optional.empty(),Optional.of(construction),Optional.of(new VillageData.PlanBounds(origin.getX()-17,origin.getX()+18,
					origin.getZ()-17,origin.getZ()+17)),false,false);
			data.putBuildProject(project);

			var c=new Ctx(level,mason,state,memory,ref,start);
			BlockPos stand=Builder.workStand(c,origin,facing,excerpt);
			check(stand!=null,"real Builder work-stand accepts the prepared roof excerpt");
			mason.setPos(stand.getX()+0.5,stand.getY(),stand.getZ()+0.5); // Controlled arrival, not a walking test.
			check(observe.invoke(null,c,ref,origin,excerpt,site,manifest,false)==null
					&& data.buildProject(origin).orElseThrow().haul().emergencyWait().orElseThrow().blockedSince()==start,
				"actual production observation starts a shortage timer for this paid School roof step");

			var zone=new ZonePolicy.Zone("school-roof-protection","protected",target.pos().getX(),target.pos().getZ(),
				target.pos().getX(),target.pos().getZ());
			ref.bellEntity().setAttached(VillagerPlus.ZONES,List.of(zone));
			check(ZonePolicy.blocksWork(ref,target.pos()),"one-cell placed protection covers the actual roof step");
			var protectedAt=new Ctx(level,mason,state,memory,ref,due-1);
			check(observe.invoke(null,protectedAt,ref,origin,excerpt,site,manifest,false)==null
					&& data.buildProject(origin).orElseThrow().haul().emergencyWait().isEmpty(),
				"newly protected ordinary footprint clears the pre-deadline emergency timer");
			var deadline=new Ctx(level,mason,state,memory,ref,due);
			check(observe.invoke(null,deadline,ref,origin,excerpt,site,manifest,false)==null,
				"old deadline cannot authorize the protected site");
			// Even a stale already-selected emergency step is not permission to change the protected cell.
			place.invoke(null,deadline,ref,depot,site,manifest,excerpt,-1,false,target);
			check(unchanged(level,data,target,following,depot,site,carrier,cargoBefore,manifest,freight,1,0),
				"protected emergency placement leaves real block, stock, marked cargo and cursor untouched");
			site.setItem(0,depot.removeItem(0,1));
			place.invoke(null,new Ctx(level,mason,state,memory,ref,due+1),ref,depot,site,manifest,excerpt,-1,false,null);
			check(unchanged(level,data,target,following,depot,site,carrier,cargoBefore,manifest,freight,0,1),
				"the ordinary fully paid path also stops on the new zone without debiting the real stair");
			depot.setItem(0,site.removeItem(0,1));

			ref.bellEntity().setAttached(VillagerPlus.ZONES,List.of());
			var reopened=new Ctx(level,mason,state,memory,ref,due+2);
			check(observe.invoke(null,reopened,ref,origin,excerpt,site,manifest,false)==null
					&& data.buildProject(origin).orElseThrow().haul().emergencyWait().orElseThrow().blockedSince()==due+2,
				"reopening the shortage begins a fresh wait, not old emergency permission");
			site.setItem(0,depot.removeItem(0,1)); // Existing fixture stock reaches the site.
			var paid=new Ctx(level,mason,state,memory,ref,due+3);
			check(observe.invoke(null,paid,ref,origin,excerpt,site,manifest,true)==null
					&& data.buildProject(origin).orElseThrow().haul().emergencyWait().isEmpty(),
				"real delivered material cancels the renewed shortage before the ordinary placement");
			place.invoke(null,paid,ref,depot,site,manifest,excerpt,-1,false,null);
			check(data.planStep==2&&level.getBlockState(target.pos()).is(Blocks.SPRUCE_STAIRS)
					&& level.getBlockState(following.pos()).isAir()&&stock(depot)==0&&stock(site)==0
					&& JobUtil.count(site,s->s.is(Items.DIRT))==11&&sameCargo(carrier,cargoBefore)
					&& manifest.equals(List.of(freight))&&data.extra.school.isEmpty(),
				"the reopened School consumes exactly one real stair at the same cursor, preserving next step and freight");
			System.out.println("VP_R02_SCHOOL_ZONE ordinary roof="+target.pos().toShortString()+" cursor=1->2 paid=1");
			return 12;
		} finally {
			if (mason!=null) mason.discard();
			if (carrier!=null) carrier.discard();
			for (var e:new ArrayList<>(old.entrySet()).reversed()) level.setBlock(e.getKey(),e.getValue(),FLAGS);
		}
	}

	private static boolean unchanged(ServerLevel level,VillageData data,Step target,Step following,Container depot,Container site,
			Villager carrier,ItemStack before,List<String> manifest,String freight,int depotCount,int siteCount) {
		return data.planStep==1&&level.getBlockState(target.pos()).isAir()&&level.getBlockState(following.pos()).isAir()
			&& stock(depot)==depotCount&&stock(site)==siteCount&&JobUtil.count(site,s->s.is(Items.DIRT))==11
			&& sameCargo(carrier,before)&&manifest.equals(List.of(freight));
	}
	private static boolean sameCargo(Villager carrier,ItemStack before) {
		var actual=carrier.getInventory().getItem(0);
		return actual.getCount()==before.getCount()&&ItemStack.isSameItemSameComponents(before,actual);
	}
	private static int stock(Container c) { return JobUtil.count(c,s->s.is(Items.SPRUCE_STAIRS)); }
	private static Villager fixtureVillager(ServerLevel level,BlockPos feet) {
		var v=EntityTypes.VILLAGER.spawn(level,feet,EntitySpawnReason.COMMAND);
		check(v!=null,"control villager spawned");
		v.setNoAi(true); v.addTag("vp090_fixture");
		return v;
	}
	private static void remember(ServerLevel level,Map<BlockPos,BlockState> old,BlockPos pos) {
		var state=level.getBlockState(pos);
		check(state.isAir()&&old.putIfAbsent(pos.immutable(),state)==null,"isolated empty fixture cell "+pos);
	}
	private static void put(ServerLevel level,Map<BlockPos,BlockState> old,BlockPos pos,BlockState state) {
		remember(level,old,pos);
		check(level.setBlock(pos,state,FLAGS),"fixture placed "+pos);
	}
	private static void check(boolean value,String what) {
		if (!value) throw new IllegalStateException("School emergency Zone: "+what);
	}
}
