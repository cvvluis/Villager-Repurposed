package de.villagerplus.build;

import de.villagerplus.VillagerPlus;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.ZonePolicy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Four rotations of the unmodified real blueprint, with obstructions only in its virtual adult access. */
public final class SchoolEntranceAdmissionChecks {
	private static final int FLAGS=2|16|32;
	private SchoolEntranceAdmissionChecks() { }

	public static int run(ServerLevel level,VillageRef ref) {
		BlockPos center=ref.bell().offset(24,18,24);
		var oldZones=ref.bellEntity().getAttached(VillagerPlus.ZONES);
		Map<BlockPos,BlockState> old=new LinkedHashMap<>();
		int count=0;
		var design=Architect.design(Architect.Kind.SCHOOL,73L,true);
		int role=Architect.withRoleMarkerVersion(Architect.Kind.SCHOOL,73<<2);
		Palette palette=new Palette(Blocks.OAK_PLANKS,Blocks.SPRUCE_PLANKS,Blocks.OAK_LOG,Blocks.COBBLESTONE,
			Blocks.OAK_PLANKS,Blocks.OAK_STAIRS,Blocks.OAK_SLAB,Blocks.GLASS_PANE,Blocks.OAK_PLANKS,Blocks.OAK_DOOR,Blocks.OAK_FENCE);
		check(SchoolEntranceAdmission.applies(Blueprints.SCHOOL,role)
			&& !SchoolEntranceAdmission.applies(Blueprints.SCHOOL,73<<2)
			&& !SchoolEntranceAdmission.applies(Blueprints.HOUSE,role)
			&& !SchoolEntranceAdmission.applies(Blueprints.KITCHEN,role),"new role-school only");
		count++;
		try {
			ref.bellEntity().setAttached(VillagerPlus.ZONES,List.of());
			for (Direction forward:Direction.Plane.HORIZONTAL) {
				var steps=Architect.build(design,palette,center,forward);
				BlockPos door=center.relative(forward,3);
				for (int n=1;n<=5;n++) {
					BlockPos feet=door.relative(forward,n);
					set(level,old,feet,Blocks.AIR.defaultBlockState());
					set(level,old,feet.above(),Blocks.AIR.defaultBlockState());
					set(level,old,feet.below(),(n==1?Blocks.DIRT_PATH:Blocks.GRASS_BLOCK).defaultBlockState());
				}
				BlockPos landing=door.relative(forward,5);
				var usable=SchoolEntranceAdmission.inspect(level,ref,center,forward,steps);
				check(usable.status()==SchoolEntranceAdmission.Status.READY && landing.equals(usable.landing()),
					"adult center corridor extends to the outside of real modeled flank fence and lantern: "+forward);
				count++;
				// Use a real native evaluator from an unspawned adult fixture; never install a path or add a villager.
				for (int n=6;n<=7;n++) {
					BlockPos feet=door.relative(forward,n);
					set(level,old,feet,Blocks.AIR.defaultBlockState());
					set(level,old,feet.above(),Blocks.AIR.defaultBlockState());
					set(level,old,feet.below(),Blocks.GRASS_BLOCK.defaultBlockState());
				}
				var probe=net.minecraft.world.entity.EntityTypes.VILLAGER.create(level,net.minecraft.world.entity.EntitySpawnReason.COMMAND);
				check(probe!=null,"native test evaluator");
				var beginning=net.minecraft.world.phys.Vec3.atBottomCenterOf(door.relative(forward,7));
				probe.setPos(beginning.x,beginning.y,beginning.z);
				probe.setOnGround(true);
				var ctx=new de.villagerplus.job.Ctx(level,probe,new de.villagerplus.job.JobState(),probe.getAttachedOrCreate(VillagerPlus.MEMORY),ref,level.getGameTime());
				check(SchoolEntranceAdmission.confirm(ctx,ref,center,forward,steps)==SchoolEntranceAdmission.Status.READY
					&& probe.position().equals(beginning) && probe.getNavigation().getPath()==null,
					"native exact outer landing admitted without walking or installing a path: "+forward);
				count++;
				BlockPos head=door.relative(forward,4).above();
				BlockState leaf=Blocks.SPRUCE_LEAVES.defaultBlockState();
				set(level,old,head,leaf);
				check(SchoolEntranceAdmission.inspect(level,ref,center,forward,steps).status()==SchoolEntranceAdmission.Status.BLOCKED
					&& level.getBlockState(head).equals(leaf),
					"head-height branches past old porch bounds fail admission without deletion: "+forward);
				count++;
				set(level,old,head,Blocks.AIR.defaultBlockState());
				BlockPos futureHead=door.relative(forward,2).above();
				var blockedPlan=new ArrayList<>(steps);
				blockedPlan.add(Step.block(futureHead,Blocks.OAK_FENCE));
				check(SchoolEntranceAdmission.inspect(level,ref,center,forward,blockedPlan).status()==SchoolEntranceAdmission.Status.BLOCKED
					&& level.getBlockState(futureHead).isAir(),"the route rejects planned, not just live, head-height obstructions");
				count++;
				ref.bellEntity().setAttached(VillagerPlus.ZONES,List.of(new ZonePolicy.Zone("school-admission","protected",
					landing.getX(),landing.getZ(),landing.getX(),landing.getZ())));
				check(SchoolEntranceAdmission.inspect(level,ref,center,forward,steps).status()==SchoolEntranceAdmission.Status.BLOCKED
					&& level.getBlockState(landing).isAir(),"the approved plot may not depend on newly protected approach cells");
				count++;
				ref.bellEntity().setAttached(VillagerPlus.ZONES,List.of());
			}
			return count;
		} finally {
			old.forEach((p,state)->level.setBlock(p,state,FLAGS));
			if (oldZones==null) ref.bellEntity().removeAttached(VillagerPlus.ZONES);
			else ref.bellEntity().setAttached(VillagerPlus.ZONES,oldZones);
			ref.dirty();
		}
	}

	private static void set(ServerLevel level,Map<BlockPos,BlockState> old,BlockPos p,BlockState next) {
		level.getChunkAt(p);
		check(level.getBlockEntity(p)==null,"isolated admission fixture must not replace a block entity");
		old.putIfAbsent(p,level.getBlockState(p));
		level.setBlock(p,next,FLAGS);
	}

	private static void check(boolean value,String why) {
		if (!value) throw new IllegalStateException("School entrance admission: "+why);
	}
}
