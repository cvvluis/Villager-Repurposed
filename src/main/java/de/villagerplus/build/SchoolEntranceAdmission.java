package de.villagerplus.build;

import de.villagerplus.job.Ctx;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.ZonePolicy;
import de.villagerplus.world.LoadedColumns;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;

/** Read-only admission of a new generated school; never used to recover or repair a saved build. */
public final class SchoolEntranceAdmission {
	private static final int RUNOUT = 5; // Two porch rows plus three center cells beyond the decoration.
	public enum Status { READY, BLOCKED, UNLOADED }
	public record Lane(Status status, BlockPos landing) { }

	private SchoolEntranceAdmission() { }

	static boolean applies(String type,int variant) {
		return Blueprints.SCHOOL.equals(type) && Architect.hasRoleMarkerVersion(Architect.Kind.SCHOOL,variant);
	}

	/** One straight two-high approach to the actual paired planned door, ignoring off-axis porch decorations. */
	public static Lane inspect(ServerLevel level,VillageRef ref,BlockPos origin,Direction outside,List<Step> steps) {
		if (steps==null || steps.isEmpty() || outside==null || !outside.getAxis().isHorizontal()) return blocked();
		var doors=new ArrayList<BlockPos>(1);
		for (Step step:steps) {
			if (step.pos().getY()==origin.getY() && step.item() instanceof BlockItem item
				&& item.getBlock() instanceof DoorBlock && DoorBlock.isWoodenDoor(item.getBlock().defaultBlockState())) doors.add(step.pos());
		}
		if (doors.size()!=1) return blocked();
		BlockPos door=doors.getFirst();
		BlockPos top=door.above();
		boolean paired=false;
		for (Step step:steps) {
			BlockPos cell=step.pos();
			paired |= cell.equals(top) && door.equals(step.linkedTo());
			int dx=cell.getX()-door.getX(), dz=cell.getZ()-door.getZ();
			int distance=dx*outside.getStepX()+dz*outside.getStepZ();
			if (distance>=1 && distance<=RUNOUT && (outside.getAxis()==Direction.Axis.X ? dz==0 : dx==0)
				&& (cell.getY()==door.getY() || cell.getY()==top.getY())) return blocked();
		}
		if (!paired) return blocked();
		for (int depth=1;depth<=RUNOUT;depth++) {
			BlockPos feet=door.relative(outside,depth), head=feet.above(), floor=feet.below();
			if (!LoadedColumns.ready(level,feet)) return new Lane(Status.UNLOADED,null);
			if (ZonePolicy.blocksWork(ref,feet) || !level.getWorldBorder().isWithinBounds(feet)) return blocked();
			var under=level.getBlockState(floor);
			var body=level.getBlockState(feet);
			var upper=level.getBlockState(head);
			if ((!under.is(Blocks.DIRT_PATH) && !under.isFaceSturdy(level,floor,Direction.UP))
				|| !under.getFluidState().isEmpty() || !body.getFluidState().isEmpty() || !upper.getFluidState().isEmpty()
				|| !body.getCollisionShape(level,feet).isEmpty() || !upper.getCollisionShape(level,head).isEmpty()) return blocked();
		}
		return new Lane(Status.READY,door.relative(outside,RUNOUT));
	}

	/** Only the final school admission spends one exact native exterior path probe. */
	static Status confirm(Ctx c,VillageRef ref,BlockPos origin,Direction outside,List<Step> steps) {
		Lane lane=inspect(c.level(),ref,origin,outside,steps);
		if (lane.status()!=Status.READY) return lane.status();
		BlockPos end=lane.landing();
		var path=Builder.workPathToStands(c,end,Set.of(end));
		if (path==null || !path.canReach() || path.getEndNode()==null || !end.equals(path.getEndNode().asBlockPos())) return Status.BLOCKED;
		Set<BlockPos> planned=new HashSet<>();
		for (Step step:steps) planned.add(step.pos());
		for (int n=0;n<path.getNodeCount();n++) {
			BlockPos node=path.getNodePos(n);
			if (!LoadedColumns.ready(c.level(),node)) return Status.UNLOADED;
			// A path through a future building wall/door is not exterior access after the school is built.
			if (planned.contains(node) || planned.contains(node.above())) return Status.BLOCKED;
		}
		return Status.READY;
	}

	private static Lane blocked() { return new Lane(Status.BLOCKED,null); }
}
