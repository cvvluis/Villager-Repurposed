package de.villagerplus.job;

import de.villagerplus.Config;
import de.villagerplus.build.Builder;
import de.villagerplus.village.VillageRef;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Maurer: baut das Dorf aus (Haeuser nach dem Vorbild der Nachbarhaeuser, Brunnen, Wege), stellt Materialien her
 * (Steinmetzarbeiten) und baut Stein in der Dorfmine WIRKLICH ab. Vormittags zuerst Bauen, nachmittags zuerst Mine.
 */
public class MasonJob implements Job {
	@Override
	public Predicate<ItemStack> produce() {
		return s -> !Meals.isFood(s);
	}

	@Override
	public boolean primary(Ctx c) {
		return GravelQuarry.work(c) || build(c) || workshop(c) || mine(c) || placeTorch(c);
	}

	@Override
	public boolean secondary(Ctx c) {
		if (GravelQuarry.work(c)) {
			return true;
		}
		if (c.village() != null && c.village().data().hasPlan() && build(c)) {
			return true;
		}
		return RoadBuilderJob.work(c) || mine(c) || workshop(c) || build(c) || placeTorch(c);
	}

	private static boolean build(Ctx c) {
		return Builder.tick(c, true);
	}

	private static boolean workshop(Ctx c) {
		return Workshop.tick(c);
	}

	private boolean mine(Ctx c) {
		if (c.village() == null) {
			return false;
		}
		// Volles Inventar vorher zur Dorfkiste bringen.
		if (!Mining.holdLoadUnderground(c, JobUtil.count(c.v().getInventory(), de.villagerplus.build.CobbleLike::stone))
			&& JobUtil.depositSurplus(c, produce(), 64, 0)) {
			return true;
		}
		var village = c.village();
		var publicStock = village.chest(c.level());
		if (shouldMinePaidAnvil(c.level(), village, publicStock)) {
			// Once stone is covered, independent miners can supply the paid construction anvil too.
			return Mining.tick(c, Mining.Need.METAL);
		}
		if (Mining.tick(c, Mining.Need.STONE)) {
			return true;
		}
		// No mine to work in (none could be laid out, lanes full, no kit): break exposed stone like a plan owner does, so a
		// mason without a plan of his own still delivers cobblestone to the plans that wait for it.
		var box = c.village().chest(c.level());
		return box != null && Mining.needed(c.level(), c.village(), c.village().data(), box, Mining.Need.STONE)
			&& StoneHands.surfaceStep(c, box);
	}

	/** Match the mine's real iron hand-in scope; a missing background workbench does not redirect the mason. */
	static boolean shouldMinePaidAnvil(ServerLevel level, VillageRef village, Container publicStock) {
		return level != null && village != null && publicStock != null
			&& Mining.hasActivePaidAnvilRequest(village.data())
			&& Workstation.anvilIronShortage(level, village, village.data(), publicStock) > 0
			&& !Mining.needed(level, village, village.data(), publicStock, Mining.Need.STONE);
	}

	private static boolean placeTorch(Ctx c) {
		JobState st = c.st();
		if (c.now() < st.lightAt) {
			return false;
		}
		st.lightAt = c.now() + Config.TORCH_COOLDOWN;
		Container box = JobUtil.box(c);
		if (box == null || JobUtil.count(box, s -> s.is(Items.TORCH)) == 0) {
			return false;
		}
		int x = c.v().getBlockX() + c.v().getRandom().nextInt(29) - 14;
		int z = c.v().getBlockZ() + c.v().getRandom().nextInt(29) - 14;
		if (!de.villagerplus.world.LoadedColumns.ready(c.level(), new BlockPos(x, c.v().getBlockY(), z))) {
			return false;
		}
		BlockPos p = new BlockPos(x, de.villagerplus.world.LoadedColumns.heightOrMinY(c.level(), Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
		BlockPos below = p.below();
		if (c.level().getBrightness(LightLayer.BLOCK, p) != 0 || !c.level().getBlockState(p).isAir()
			|| !c.level().getBlockState(below).isFaceSturdy(c.level(), below, Direction.UP)
			|| !c.level().getBlockState(below).getFluidState().isEmpty()) {
			return false;
		}
		if (JobUtil.take(box, s -> s.is(Items.TORCH), 1) == 1) {
			c.level().setBlock(p, Blocks.TORCH.defaultBlockState(), 3);
			Anim.blockPlace(c.level(), p, Blocks.TORCH.defaultBlockState(), 0.7F, 1.0F);
			Anim.hold(c, Items.TORCH);
			JobUtil.swing(c.v());
			c.setActivity("stellt Fackeln auf");
		}
		return false;
	}
}
