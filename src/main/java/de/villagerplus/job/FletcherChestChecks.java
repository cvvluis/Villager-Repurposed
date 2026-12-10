package de.villagerplus.job;

import de.villagerplus.VillagerPlus;
import de.villagerplus.build.Blueprints;
import de.villagerplus.dev.Checks090;
import de.villagerplus.village.PrivateChestProvisioning;
import de.villagerplus.village.Villages;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Loaded-recipe and exact-inventory checks for on-demand resident chest supply. */
public final class FletcherChestChecks {
	private FletcherChestChecks() { }

	public static int run(ServerLevel level) {
		CraftingRecipe chestRecipe = level.recipeAccess().getRecipes().stream()
			.filter(holder -> holder.id().identifier().toString().equals("minecraft:chest"))
			.map(holder -> holder.value())
			.filter(CraftingRecipe.class::isInstance)
			.map(CraftingRecipe.class::cast)
			.findFirst()
			.orElseThrow(() -> new IllegalStateException("FLETCHER CHESTS: loaded minecraft:chest recipe is missing"));

		SimpleContainer shortStock = new SimpleContainer(1);
		shortStock.setItem(0, new ItemStack(Items.OAK_PLANKS, 7));
		check(RecipeCrafting.inputFor(chestRecipe, shortStock, level) == null
			&& JobUtil.count(shortStock, stack -> stack.is(Items.OAK_PLANKS)) == 7,
			"seven real planks cannot produce a chest and remain untouched");

		SimpleContainer stocked = new SimpleContainer(1);
		stocked.setItem(0, new ItemStack(Items.OAK_PLANKS, 8));
		var input = RecipeCrafting.inputFor(chestRecipe, stocked, level);
		check(input != null && chestRecipe.matches(input, level) && chestRecipe.assemble(input).is(Items.CHEST),
			"woodcutter uses the loaded vanilla chest recipe with a valid crafting grid");
		if (input != null) {
			ItemStack output = chestRecipe.assemble(input);
			List<ItemStack> remainders = chestRecipe.getRemainingItems(input);
			check(RecipeCrafting.commit(stocked, input, output, remainders)
				&& JobUtil.count(stocked, stack -> stack.is(Items.OAK_PLANKS)) == 0
				&& JobUtil.count(stocked, stack -> stack.is(Items.CHEST)) == 1,
				"exactly eight planks are consumed and one real chest enters the stock transaction");
		}
		return (input == null ? 2 : 3) + professionPriority(level);
	}

	/** Exercise the real afternoon role: no competing free goods and no priority override. */
	private static int professionPriority(ServerLevel level) {
		// Isolate this village vertically from the private-home fixture using the same test chunks.
		BlockPos bell = new BlockPos(19600, 217, 19600);
		BlockPos depot = bell.east(3), table = depot.north(2), stand = depot.north();
		BlockPos residentSpot = bell.south(2);
		Map<BlockPos, BlockState> before = new LinkedHashMap<>();
		for (BlockPos anchor : List.of(bell, depot, table, stand, residentSpot)) {
			for (int dy = -1; dy <= 1; dy++) {
				BlockPos pos = anchor.offset(0, dy, 0).immutable();
				level.getChunkAt(pos);
				BlockState state = level.getBlockState(pos);
				if (!state.isAir() || level.getBlockEntity(pos) != null)
					throw new IllegalStateException("Fletcher priority fixture requires an empty cell at " + pos.toShortString());
				before.put(pos, state);
			}
		}

		Villager worker = null, resident = null;
		try {
			var ref = Checks090.fixtureForEquipment(level, bell);
			for (BlockPos anchor : List.of(table, stand, residentSpot)) {
				level.setBlock(anchor.below(), Blocks.STONE.defaultBlockState(), 3);
			}
			level.setBlock(table, Blocks.CRAFTING_TABLE.defaultBlockState(), 3);
			Container stock = ref.chest(level);
			if (stock == null) throw new IllegalStateException("Fletcher priority fixture needs its physical village depot");
			worker = spawnResident(level, stand);
			resident = spawnResident(level, residentSpot);
			worker.setVillagerData(worker.getVillagerData().withProfession(level.registryAccess(), VillagerProfession.FLETCHER));
			Villages.bindResident(level, ref, worker, null);
			Villages.bindResident(level, ref, resident, null);
			var residentMemory = resident.getAttachedOrCreate(VillagerPlus.MEMORY);
			check(!PrivateChestProvisioning.ensure(level, resident, residentMemory, ref)
				&& PrivateChestProvisioning.isPending(resident)
				&& PrivateChestProvisioning.pendingResidents(level, ref) == 1
				&& PrivateChestProvisioning.publicChestStock(level, ref) == 0,
				"the real housing path leaves one loaded resident pending with zero public chests");

			stock.setItem(0, new ItemStack(Items.SPRUCE_PLANKS, 14));
			stock.setItem(1, new ItemStack(Items.COBBLESTONE, 2));
			ref.data().planType = Blueprints.GRANARY;
			ref.data().planOrigin = Optional.of(bell.north(24));
			ref.data().wanted.add("minecraft:spruce_stairs#4");
			var workerMemory = worker.getAttachedOrCreate(VillagerPlus.MEMORY);
			JobState state = JobManager.state(worker);
			long now = level.getGameTime();
			var fletcher = new FletcherJob();
			boolean worked = fletcher.secondary(new Ctx(level, worker, state, workerMemory, ref, now));
			check(worked && count(stock, Items.SPRUCE_STAIRS) == 4 && count(stock, Items.SPRUCE_PLANKS) == 8
				&& count(stock, Items.CHEST) == 0 && count(stock, Items.COBBLESTONE) == 2,
				"with sufficient planks for either recipe, the real fletcher pays six for four needed construction stairs first"
					+ " [worked=" + worked + ", stairs=" + count(stock, Items.SPRUCE_STAIRS)
					+ ", planks=" + count(stock, Items.SPRUCE_PLANKS) + ", chests=" + count(stock, Items.CHEST) + "]");

			// The builder has now accepted that request. Leave the regular job ordering and the physical depot unchanged.
			ref.data().wanted.clear();
			long nextWork = Math.max(now + 1, state.cooldownUntil + 1);
			boolean chestWork = fletcher.secondary(new Ctx(level, worker, state, workerMemory, ref, nextWork));
			check(chestWork && count(stock, Items.SPRUCE_PLANKS) == 0 && count(stock, Items.SPRUCE_STAIRS) == 4
				&& count(stock, Items.CHEST) == 1 && count(stock, Items.COBBLESTONE) == 2
				&& PrivateChestProvisioning.publicChestStock(level, ref) == 1 && PrivateChestProvisioning.isPending(resident)
				&& count(worker.getInventory(), Items.CHEST) == 0 && count(resident.getInventory(), Items.CHEST) == 0,
				"after the construction demand clears, exactly eight real planks become one paid public chest for the pending resident"
					+ " [worked=" + chestWork + ", planks=" + count(stock, Items.SPRUCE_PLANKS)
					+ ", chests=" + count(stock, Items.CHEST) + "]");
			return 3;
		} finally {
			discard(worker);
			discard(resident);
			before.keySet().forEach(level::removeBlockEntity);
			before.forEach((pos, state) -> level.setBlock(pos, state, 3));
		}
	}

	private static Villager spawnResident(ServerLevel level, BlockPos pos) {
		Villager villager = EntityTypes.VILLAGER.spawn(level, pos, EntitySpawnReason.COMMAND);
		if (villager == null) throw new IllegalStateException("Could not spawn real fletcher fixture resident at " + pos.toShortString());
		villager.addTag("vp090_fixture");
		villager.setInvulnerable(true);
		villager.setNoAi(true);
		villager.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
		return villager;
	}

	private static void discard(Villager villager) {
		if (villager == null) return;
		Villages.forget(villager.getUUID());
		villager.discard();
	}

	private static int count(Container container, Item item) {
		return JobUtil.count(container, stack -> stack.is(item));
	}

	private static void check(boolean condition, String label) {
		if (!condition) throw new IllegalStateException("FLETCHER CHEST CHECK FAILED: " + label);
		System.out.println("FLETCHER CHEST PASS " + label);
	}
}
