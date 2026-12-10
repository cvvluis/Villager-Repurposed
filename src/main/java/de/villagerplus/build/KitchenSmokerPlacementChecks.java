package de.villagerplus.build;

import de.villagerplus.VillagerPlus;
import de.villagerplus.job.Ctx;
import de.villagerplus.village.VillageData;
import de.villagerplus.village.VillageRef;
import java.util.Optional;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Physical Builder write/receipt seam, with modeled receipts rather than a live construction crew. */
final class KitchenSmokerPlacementChecks {
	private KitchenSmokerPlacementChecks() { }

	static int run(ServerLevel level, BlockPos origin) {
		List<BlockPos> created = new ArrayList<>();
		BlockState state = Blocks.SMOKER.defaultBlockState().setValue(HorizontalDirectionalBlock.FACING, Direction.SOUTH);
		var paid = new Builder.Payment(Items.SMOKER, 1, Blocks.SMOKER);
		int checks = 0;
		try {
			BlockPos fresh = empty(level, origin, created);
			var step = Step.block(fresh, Blocks.SMOKER, block -> state);
			require(Builder.placePaidPlanBlock(level, Blueprints.KITCHEN, step, state, paid, 0, false)
				&& level.getBlockState(fresh).equals(state), "exact new paid smoker is written at its intended facing");
			var smoker = smoker(level, fresh);
			require(Integer.valueOf(0).equals(smoker.getAttached(VillagerPlus.COMMUNAL_FURNACE))
				&& smoker.getAttached(VillagerPlus.SMITH_FURNACE) != null
				&& smoker.getAttached(VillagerPlus.SMITH_FURNACE).isEmpty()
				&& smoker.getAttached(VillagerPlus.OWNER) == null && smoker.isEmpty(),
				"fresh paid kitchen smoker has both empty communal claims and no private owner");
			checks += 2;

			BlockPos neighbor = empty(level, origin.east(), created);
			require(level.setBlock(neighbor, state, 3), "unrelated real smoker");
			var other = smoker(level, neighbor);
			other.setItem(0, new ItemStack(Items.BEEF, 3));
			var owner = UUID.randomUUID();
			other.setAttached(VillagerPlus.OWNER, owner);
			var existing = Step.block(neighbor, Blocks.SMOKER, block -> state);
			require(!Builder.placePaidPlanBlock(level, Blueprints.KITCHEN, existing, state, paid, 0, false)
				&& smoker(level, neighbor) == other && owner.equals(other.getAttached(VillagerPlus.OWNER))
				&& other.getItem(0).is(Items.BEEF) && other.getItem(0).getCount() == 3 && unmarked(other),
				"same-facing pre-existing smoker is never adopted or altered, even with a modeled receipt");
			checks++;

			BlockPos unowned = empty(level, origin.east(2), created);
			require(level.setBlock(unowned, state, 3), "untagged pre-existing smoker");
			var unownedEntity = smoker(level, unowned);
			unownedEntity.setItem(0, new ItemStack(Items.PORKCHOP, 1));
			require(!Builder.placePaidPlanBlock(level, Blueprints.KITCHEN, Step.block(unowned, Blocks.SMOKER), state, paid, 0, false)
				&& smoker(level, unowned) == unownedEntity && unownedEntity.getItem(0).is(Items.PORKCHOP)
				&& unmarked(unownedEntity), "same-facing unmarked smoker is not rediscovered and adopted");
			checks++;

			BlockPos unpaid = empty(level, origin.east(3), created);
			require(Builder.placePaidPlanBlock(level, Blueprints.KITCHEN, Step.block(unpaid, Blocks.SMOKER), state, null, 0, false)
				&& unmarked(smoker(level, unpaid)), "real write without confirmed payment does not acquire communal claims");
			checks++;

			BlockPos repair = empty(level, origin.east(4), created);
			require(Builder.placePaidPlanBlock(level, Blueprints.KITCHEN, Step.block(repair, Blocks.SMOKER), state, paid, 0, true)
				&& unmarked(smoker(level, repair)), "paid repair is outside fresh kitchen admission");
			checks++;

			BlockPos foreignPlan = empty(level, origin.east(5), created);
			require(Builder.placePaidPlanBlock(level, Blueprints.HOUSE, Step.block(foreignPlan, Blocks.SMOKER), state, paid, 0, false)
				&& unmarked(smoker(level, foreignPlan)), "another project type cannot enroll its smoker");
			checks++;

			BlockPos emergency = empty(level, origin.east(6), created);
			BlockPos bellFoot = empty(level, origin.east(8).below(), created);
			BlockPos testBell = empty(level, origin.east(8), created);
			require(level.setBlock(bellFoot, Blocks.STONE.defaultBlockState(), 2)
				&& level.setBlock(testBell, Blocks.BELL.defaultBlockState(), 2), "real supported dedicated fixture bell");
			var bellEntity = level.getBlockEntity(testBell);
			require(bellEntity != null, "fixture bell entity");
			VillageData data = bellEntity.getAttachedOrCreate(VillagerPlus.VILLAGE);
			data.planType = Blueprints.KITCHEN;
			data.planStep = 0;
			var ref = new VillageRef(testBell, data, bellEntity);
			// A genuine paid upper step, with no foundation material obligation in this physical seam test.
			BlockPos planOrigin = emergency.below(2);
			data.planOrigin = Optional.of(planOrigin);
			data.putBuildProject(new VillageData.BuildProject(Blueprints.KITCHEN, planOrigin, data.planDir,
				0, data.planVariant, Optional.empty(), 0L, Optional.empty(), 0L, List.of(),
				VillageData.ProjectHaul.empty(), Optional.empty(), Optional.empty(), Optional.empty(), false, false));
			var emergencyStep = Step.block(emergency, Blocks.SMOKER, block -> state);
			var siteStock = new SimpleContainer(2);
			long start = Math.max(1000L, level.getGameTime());
			long due = start + Builder.EMERGENCY_MATERIAL_TICKS;
			require(Builder.EMERGENCY_MATERIAL_TICKS > 0
				&& observeEmergency(level, ref, planOrigin, emergencyStep, siteStock, start, false) == null
				&& observeEmergency(level, ref, planOrigin, emergencyStep, siteStock, due-1, false) == null
				&& data.buildProject(planOrigin).orElseThrow().haul().emergencyWait().orElseThrow().blockedSince()==start,
				"actual construction eligibility starts a saved shortage and rejects the exact step before its deadline");
			checks++;
			Step authorized = observeEmergency(level, ref, planOrigin, emergencyStep, siteStock, due, false);
			require(authorized == emergencyStep, "only the same observed step is authorized after the existing deadline");
			var emergencyReceipt = Builder.emergencyStepPayment(authorized, siteStock);
			int missing = authorized.cost()-emergencyReceipt.count();
			require(missing==1 && emergencyReceipt.count()==0 && emergencyReceipt.item()==Items.SMOKER
				&& emergencyReceipt.block()==Blocks.SMOKER && siteStock.isEmpty()
				&& Builder.placePaidPlanBlock(level, Blueprints.KITCHEN, authorized, state, emergencyReceipt, missing, false)
				&& level.getBlockState(emergency).equals(state) && markedEmpty(smoker(level, emergency)) && siteStock.isEmpty(),
				"existing earned emergency authority enrolls the exact physical smoker without granting or refunding a stack");
			checks++;

			BlockPos denied = empty(level, origin.east(9), created);
			var deniedStep = Step.block(denied, Blocks.SMOKER, block -> state);
			require(observeEmergency(level, ref, planOrigin, deniedStep, siteStock, due+1, true)==null
				&& Builder.placePaidPlanBlock(level, Blueprints.KITCHEN, deniedStep, state, emergencyReceipt, 0, false)
				&& unmarked(smoker(level, denied)), "denied gate plus bare zero-count receipt cannot enroll a physical write");
			checks++;
			BlockPos bareEmergency = empty(level, origin.east(10), created);
			require(Builder.placePaidPlanBlock(level, Blueprints.KITCHEN, Step.block(bareEmergency, Blocks.SMOKER),
					state, null, 1, false) && unmarked(smoker(level, bareEmergency)),
				"emergency amount alone without the exact receipt does not enroll");
			checks++;
			BlockPos mismatched = empty(level, origin.east(11), created);
			require(Builder.placePaidPlanBlock(level, Blueprints.KITCHEN, Step.block(mismatched, Blocks.SMOKER), state,
					new Builder.Payment(Items.SMOKER,0,Blocks.FURNACE), 1, false) && unmarked(smoker(level, mismatched)),
				"mismatched receipt block cannot mark an emergency smoker");
			checks++;
			require(!Builder.placePaidPlanBlock(level, Blueprints.KITCHEN, existing, state, emergencyReceipt, 1, false)
				&& smoker(level,neighbor)==other && owner.equals(other.getAttached(VillagerPlus.OWNER))
				&& other.getItem(0).is(Items.BEEF) && other.getItem(0).getCount()==3 && unmarked(other),
				"the fresh-write rule still protects the exact private sentinel under emergency enrollment");
			checks++;

			BlockPos impossible = new BlockPos(origin.getX(), level.getMinY() - 1, origin.getZ());
			require(!Builder.placePaidPlanBlock(level, Blueprints.KITCHEN, Step.block(impossible, Blocks.SMOKER), state, paid, 0, false)
				&& !level.getBlockState(impossible).is(Blocks.SMOKER) && level.getBlockEntity(impossible) == null,
				"real rejected write cannot create or mark a smoker");
			checks++;
			return checks;
		} finally {
			for (BlockPos pos : created.reversed()) {
				// Do not drop seeded fixture sentinel stacks.
				if (level.getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity furnace) furnace.clearContent();
				level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
			}
		}
	}

	private static Step observeEmergency(ServerLevel level, VillageRef ref, BlockPos origin, Step step,
			Container stock, long now, boolean siteReady) {
		try {
			var gate = Builder.class.getDeclaredMethod("observeEmergencyStep", Ctx.class, VillageRef.class,
				BlockPos.class, List.class, Container.class, List.class, boolean.class);
			gate.setAccessible(true);
			// An upper step never reaches worker/terrain palette logic; this drives only the real admission and write seam.
			return (Step)gate.invoke(null, new Ctx(level, null, null, null, ref, now), ref, origin, List.of(step),
				stock, List.of(), siteReady);
		} catch (ReflectiveOperationException error) {
			throw new IllegalStateException("Could not run exact existing kitchen emergency gate", error);
		}
	}

	private static boolean markedEmpty(AbstractFurnaceBlockEntity smoker) {
		return Integer.valueOf(0).equals(smoker.getAttached(VillagerPlus.COMMUNAL_FURNACE))
			&& smoker.getAttached(VillagerPlus.SMITH_FURNACE) != null
			&& smoker.getAttached(VillagerPlus.SMITH_FURNACE).isEmpty()
			&& smoker.getAttached(VillagerPlus.OWNER) == null && smoker.isEmpty();
	}

	private static boolean unmarked(AbstractFurnaceBlockEntity smoker) {
		return smoker.getAttached(VillagerPlus.COMMUNAL_FURNACE) == null
			&& smoker.getAttached(VillagerPlus.SMITH_FURNACE) == null;
	}

	private static AbstractFurnaceBlockEntity smoker(ServerLevel level, BlockPos pos) {
		BlockEntity be = level.getBlockEntity(pos);
		if (be instanceof AbstractFurnaceBlockEntity furnace) return furnace;
		throw new IllegalStateException("missing physical smoker at " + pos);
	}

	private static BlockPos empty(ServerLevel level, BlockPos pos, List<BlockPos> created) {
		level.getChunkAt(pos);
		require(level.getBlockState(pos).equals(Blocks.AIR.defaultBlockState()) && level.getBlockEntity(pos) == null,
			"disposable sky fixture must start with ordinary air: " + pos);
		created.add(pos);
		return pos;
	}

	private static void require(boolean ok, String label) {
		if (!ok) throw new IllegalStateException("Paid kitchen smoker: " + label);
	}
}
