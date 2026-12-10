package de.villagerplus.job;

import de.villagerplus.village.VillageData;
import de.villagerplus.VillagerPlus;
import de.villagerplus.build.Blueprints;
import de.villagerplus.village.Specials;
import de.villagerplus.village.VillageRef;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.tags.ItemTags;

/** Checks the loaded recipes and real inventory transaction without supplying the final output. */
public final class PlanStoneSupplyChecks {
 private PlanStoneSupplyChecks() { }
 public static int run(ServerLevel level) {
  Map<BlockPos, Cell> before = new HashMap<>();
  VillageData data = new VillageData();
  data.planType = "granary";
  data.planOrigin = Optional.of(new BlockPos(10, 70, 20));
  data.wanted.add("minecraft:stone_bricks#4");
  SimpleContainer stock = new SimpleContainer(4);
  check(PlanStoneSupply.supports(level, true, true), "loaded stone and brick recipes");
  check(PlanStoneSupply.needsCobble(level, data, stock), "brick shortage requests raw stone");
  stock.setItem(0, new ItemStack(Items.COBBLESTONE, 4));
  check(!PlanStoneSupply.needsCobble(level, data, stock), "existing raw input bounds mining");
  stock.setItem(0, new ItemStack(Items.STONE, 4));
  check(!PlanStoneSupply.needsCobble(level, data, stock), "existing intermediate bounds mining");
  data.wanted.add("minecraft:stone#1");
  check(!PlanStoneSupply.craftRequestedBricks(level, data, stock, true)
    && JobUtil.count(stock, s -> s.is(Items.STONE)) == 4, "separately requested stone is reserved");
  stock.setItem(0, new ItemStack(Items.STONE, 5));
  check(PlanStoneSupply.craftRequestedBricks(level, data, stock, true)
    && JobUtil.count(stock, s -> s.is(Items.STONE)) == 1
    && JobUtil.count(stock, s -> s.is(Items.STONE_BRICKS)) == 4, "real recipe delivers bricks and reserves stone");
  data.wanted.add("minecraft:cobblestone#2");
  stock.setItem(0, new ItemStack(Items.COBBLESTONE, 3));
  check(PlanStoneSupply.planNeedsSmelting(level, data, stock, Items.COBBLESTONE, Items.STONE),
    "plan consumes only cobblestone beyond a separately requested reserve");
  check(!PlanStoneSupply.needsCobble(level, data, stock), "existing cobblestone surplus covers the remaining stone input");
  stock.setItem(0, new ItemStack(Items.COBBLESTONE, 2));
  check(PlanStoneSupply.needsCobble(level, data, stock), "mine starts only after the cobblestone reserve is exhausted");
  stock.setItem(0, new ItemStack(Items.STONE, 5));
  stock.setItem(1, new ItemStack(Items.STONE_BRICKS, 6));
  data.wanted.add("minecraft:cracked_stone_bricks#2");
  check(PlanStoneSupply.planNeedsSmelting(level, data, stock, Items.STONE_BRICKS, Items.CRACKED_STONE_BRICKS),
    "cracking consumes only brick surplus beyond the separately requested amount");
  stock.setItem(1, new ItemStack(Items.STONE_BRICKS, 4));
  check(!PlanStoneSupply.planNeedsSmelting(level, data, stock, Items.STONE_BRICKS, Items.CRACKED_STONE_BRICKS),
    "separately requested stone bricks stay reserved");
  check(PlanStoneSupply.needsFurnace(level, data, stock), "an unmet loaded-recipe stone output asks for a communal furnace");
  BlockPos depot = new BlockPos(180, 80, 180);
  BlockPos furnacePos = depot.east(2);
  level.getChunkAt(depot);
  level.getChunkAt(furnacePos);
  remember(level, before, depot.below());
  remember(level, before, depot);
  remember(level, before, furnacePos.below());
  remember(level, before, furnacePos);
  try {
   level.setBlock(depot.below(), Blocks.STONE.defaultBlockState(), 3);
   level.setBlock(depot, Blocks.CHEST.defaultBlockState(), 3);
   level.setBlock(furnacePos.below(), Blocks.STONE.defaultBlockState(), 3);
   level.setBlock(furnacePos, Blocks.FURNACE.defaultBlockState(), 3);
   BlockEntity blockEntity = level.getBlockEntity(furnacePos);
   if (!(blockEntity instanceof AbstractFurnaceBlockEntity))
    throw new IllegalStateException("PLAN STONE SUPPLY CHECK FAILED: furnace block entity missing");
   AbstractFurnaceBlockEntity furnace = (AbstractFurnaceBlockEntity) blockEntity;
   VillageData inFlight = new VillageData();
   inFlight.planType = "granary";
   inFlight.planOrigin = Optional.of(new BlockPos(200, 80, 200));
   inFlight.chest = Optional.of(depot);
   inFlight.wanted.add("minecraft:stone#1");
   SimpleContainer inFlightStock = new SimpleContainer(4);
   furnace.setAttached(VillagerPlus.COMMUNAL_FURNACE, 0);
   furnace.setAttached(VillagerPlus.SMITH_FURNACE, new ItemStack(Items.STONE));
   furnace.setItem(0, new ItemStack(Items.COBBLESTONE));
   check(!PlanStoneSupply.needsCobble(level, inFlight, inFlightStock)
     && !PlanStoneSupply.needsFurnace(level, inFlight, inFlightStock)
     && !PlanStoneSupply.planNeedsSmelting(level, inFlight, inFlightStock, Items.COBBLESTONE, Items.STONE),
     "the real input and persistent output claim satisfy this plan without duplicate mining or smelting");
   furnace.setItem(0, ItemStack.EMPTY);
   furnace.setItem(2, new ItemStack(Items.STONE));
   check(!PlanStoneSupply.needsCobble(level, inFlight, inFlightStock)
     && !PlanStoneSupply.needsFurnace(level, inFlight, inFlightStock),
     "finished but not yet delivered output remains reserved to the same plan");
   var savedFurnace = furnace.saveWithFullMetadata(level.registryAccess());
   level.removeBlockEntity(furnacePos);
   BlockEntity restored = BlockEntity.loadStatic(furnacePos, level.getBlockState(furnacePos), savedFurnace.copy(), level.registryAccess());
   if (!(restored instanceof AbstractFurnaceBlockEntity))
    throw new IllegalStateException("PLAN STONE SUPPLY CHECK FAILED: restored furnace block entity missing");
   level.setBlockEntity(restored);
   furnace = (AbstractFurnaceBlockEntity) restored;
   check(!PlanStoneSupply.needsCobble(level, inFlight, inFlightStock)
     && !PlanStoneSupply.needsFurnace(level, inFlight, inFlightStock),
     "persisted output claim remains reserved after furnace reload");
   furnace.setAttached(VillagerPlus.COMMUNAL_FURNACE, 1);
   check(PlanStoneSupply.needsCobble(level, inFlight, inFlightStock)
     && PlanStoneSupply.needsFurnace(level, inFlight, inFlightStock),
     "a furnace owned by another communal process cannot satisfy the stone plan");
  } finally {
   restore(level, before);
  }
  SimpleContainer full = new SimpleContainer(2);
  full.setItem(0, new ItemStack(Items.STONE, 5));
  full.setItem(1, new ItemStack(Items.DIRT, 64));
  check(!PlanStoneSupply.craftRequestedBricks(level, data, full, true)
    && JobUtil.count(full, s -> s.is(Items.STONE)) == 5
    && JobUtil.count(full, s -> s.is(Items.DIRT)) == 64, "full storage leaves inputs untouched");
  data.clearPlan();
  check(!PlanStoneSupply.needsCobble(level, data, stock)
    && !PlanStoneSupply.needsFurnace(level, data, stock)
    && !PlanStoneSupply.craftRequestedBricks(level, data, full, true), "abandoned plan stops sourcing and crafting");
  int pickaxeChecks = pickaxeRecipeChecks(level) + metalPickaxeRecipeChecks(level) + storedPickaxeCheck(level);
  return 18 + pickaxeChecks + de.villagerplus.build.CobbleLikeChecks.run();
 }

 private static int pickaxeRecipeChecks(ServerLevel level) {
  SimpleContainer stock = new SimpleContainer(4);
  stock.setItem(0, new ItemStack(Items.OAK_PLANKS, 3));
  stock.setItem(1, new ItemStack(Items.STICK, 2));
  SimpleContainer inventory = new SimpleContainer(8);
  check(PlanStoneSupply.craftPlanPickaxe(level, stock, inventory)
    && JobUtil.count(inventory, stack -> stack.is(Items.WOODEN_PICKAXE)) == 1
    && JobUtil.count(stock, stack -> stack.is(Items.OAK_PLANKS) || stack.is(Items.STICK)) == 0,
    "loaded wooden-pickaxe recipe consumes its real plank and stick inputs");
  SimpleContainer shortStock = new SimpleContainer(2);
  shortStock.setItem(0, new ItemStack(Items.OAK_PLANKS, 2));
  shortStock.setItem(1, new ItemStack(Items.STICK, 2));
  SimpleContainer noTool = new SimpleContainer(8);
  check(!PlanStoneSupply.craftPlanPickaxe(level, shortStock, noTool)
    && JobUtil.count(shortStock, stack -> stack.is(Items.OAK_PLANKS)) == 2
    && JobUtil.count(shortStock, stack -> stack.is(Items.STICK)) == 2 && noTool.isEmpty(),
    "insufficient recipe inputs remain untouched and do not create a free pickaxe");
  // Shovel for house-lot clearing without a toolshed: the same real recipe path as the plan pickaxe.
  SimpleContainer shovelStock = new SimpleContainer(4);
  shovelStock.setItem(0, new ItemStack(Items.SPRUCE_PLANKS, 1));
  shovelStock.setItem(1, new ItemStack(Items.STICK, 2));
  SimpleContainer shovelInventory = new SimpleContainer(8);
  check(PlanStoneSupply.craftPlanShovel(level, shovelStock, shovelInventory)
    && JobUtil.count(shovelInventory, stack -> stack.is(Items.WOODEN_SHOVEL)) == 1
    && JobUtil.count(shovelStock, stack -> stack.is(Items.SPRUCE_PLANKS) || stack.is(Items.STICK)) == 0,
    "loaded wooden-shovel recipe consumes one real plank and two sticks from public stock");
  SimpleContainer noShovelStock = new SimpleContainer(2);
  noShovelStock.setItem(0, new ItemStack(Items.DIRT, 5));
  SimpleContainer noShovel = new SimpleContainer(8);
  check(!PlanStoneSupply.craftPlanShovel(level, noShovelStock, noShovel)
    && JobUtil.count(noShovelStock, stack -> stack.is(Items.DIRT)) == 5 && noShovel.isEmpty(),
    "without planks or cobblestone no free shovel appears");
  SimpleContainer emptyPublic = new SimpleContainer(4);
  SimpleContainer carriedLogs = new SimpleContainer(8);
  carriedLogs.setItem(0, new ItemStack(Items.SPRUCE_LOG, 3));
  check(PlanStoneSupply.craftPlanShovel(level, emptyPublic, carriedLogs)
    && JobUtil.count(carriedLogs, stack -> stack.is(Items.SPRUCE_LOG)) == 2
    && JobUtil.count(carriedLogs, stack -> stack.is(Items.SPRUCE_PLANKS)) == 4,
    "a shovel bootstrap converts exactly one unreserved carried log via a loaded recipe");
  check(PlanStoneSupply.craftPlanShovel(level, emptyPublic, carriedLogs)
    && PlanStoneSupply.craftPlanShovel(level, emptyPublic, carriedLogs)
    && JobUtil.count(carriedLogs, stack -> stack.is(Items.WOODEN_SHOVEL)) == 1
    && JobUtil.count(carriedLogs, stack -> stack.is(Items.SPRUCE_LOG)) == 2
    && JobUtil.count(carriedLogs, stack -> stack.is(Items.SPRUCE_PLANKS)) == 1
    && JobUtil.count(emptyPublic, stack -> stack.is(Items.STICK)) == 2,
    "one real log completes the shovel chain and preserves remaining planks, sticks and logs");
  Villager freightWorker = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
  check(freightWorker != null, "freight fixture can construct a villager without adding it to the world");
  BlockPos markerPos = new BlockPos(220, 80, 180);
  VillageRef freightVillage = new VillageRef(markerPos, new VillageData(), null);
  Ctx cargo = new Ctx(level, freightWorker, new JobState(), new de.villagerplus.VillagerMemory(), freightVillage, level.getGameTime());
  SimpleContainer freight = new SimpleContainer(8);
  freight.setItem(0, BuildHaul.markForCheck(new ItemStack(Items.SPRUCE_LOG, 3), cargo, markerPos.east(), markerPos));
  freight.setItem(1, BuildHaul.markForCheck(new ItemStack(Items.SPRUCE_PLANKS, 4), cargo, markerPos.east(), markerPos));
  SimpleContainer freeSticks = new SimpleContainer(new ItemStack(Items.STICK, 2));
  check(!PlanStoneSupply.craftPlanShovel(level, freeSticks, freight)
    && freight.getItem(0).getCount() == 3 && freight.getItem(1).getCount() == 4
    && BuildHaul.isMarkedCargo(freight.getItem(0)) && BuildHaul.isMarkedCargo(freight.getItem(1))
    && freeSticks.getItem(0).getCount() == 2,
    "neither the direct shovel recipe nor log conversion spends a project's reserved freight");
  return 8;
 }

 private static int storedPickaxeCheck(ServerLevel level) {
  Map<BlockPos, Cell> before = new HashMap<>();
  Villager worker = null;
  BlockPos bellPos = new BlockPos(220, 80, 180);
  BlockPos toolshedPos = bellPos.east(3);
  try {
   level.getChunkAt(bellPos);
   level.getChunkAt(toolshedPos);
   remember(level, before, bellPos);
   remember(level, before, toolshedPos);
   level.setBlock(bellPos, Blocks.BELL.defaultBlockState().setValue(
     net.minecraft.world.level.block.BellBlock.FACING, Direction.NORTH), 3);
   if (!(level.getBlockEntity(bellPos) instanceof BellBlockEntity bell))
    throw new IllegalStateException("PLAN STONE SUPPLY CHECK FAILED: bell block entity missing");
   level.setBlock(toolshedPos, Blocks.CHEST.defaultBlockState(), 3);
   if (!(level.getBlockEntity(toolshedPos) instanceof net.minecraft.world.Container toolshed))
    throw new IllegalStateException("PLAN STONE SUPPLY CHECK FAILED: toolshed container missing");
   VillageData data = new VillageData();
   data.planType = "granary";
   data.planOrigin = Optional.of(bellPos.east(10));
   data.planStep = 9;
   data.wanted.add("minecraft:stone_bricks#4");
   data.extra.planMaterialWait = Optional.of("waits for the same active plan");
   VillageRef ref = new VillageRef(bellPos, data, bell);
   Specials.set(ref, Blueprints.TOOLSHED, toolshedPos);
   toolshed.setItem(0, new ItemStack(Items.IRON_PICKAXE));
   worker = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
   if (worker == null) throw new IllegalStateException("PLAN STONE SUPPLY CHECK FAILED: villager missing");
   worker.setPos(toolshedPos.getX() + .5, toolshedPos.getY(), toolshedPos.getZ() + .5);
   worker.setNoAi(true);
   worker.setInvulnerable(true);
   worker.addTag("vp090_fixture");
   level.addFreshEntity(worker);
   Ctx context = new Ctx(level, worker, new JobState(),
     worker.getAttachedOrCreate(VillagerPlus.MEMORY), ref, level.getGameTime());
   check(PlanStoneSupply.supplyMiningPickaxe(context, new SimpleContainer(4))
     && JobUtil.count(worker.getInventory(), stack -> stack.is(Items.IRON_PICKAXE)) == 1
     && JobUtil.count(toolshed, stack -> stack.is(Items.IRON_PICKAXE)) == 0,
     "plan mining withdraws and debits a real pickaxe from its public toolshed");
   check(data.planStep == 9 && data.wanted.contains("minecraft:stone_bricks#4")
     && data.extra.planMaterialWait.equals(Optional.of("waits for the same active plan")),
     "tool preparation preserves the plan cursor, demand, and saved wait state");
   // Use a physically clear, supported stand, not the solid chest cell used by the legacy pickaxe check.
   BlockPos stand=toolshedPos.south();
   for (BlockPos p : List.of(stand.below(),stand,stand.above())) {
    remember(level,before,p);
    level.setBlock(p,(p.equals(stand.below())?Blocks.STONE:Blocks.AIR).defaultBlockState(),3);
   }
   worker.setPos(stand.getX()+.5,stand.getY(),stand.getZ()+.5);
   toolshed.setItem(0, new ItemStack(Items.IRON_SHOVEL));
   check(PlanStoneSupply.supplyPlanShovel(context, new SimpleContainer(4))
     && JobUtil.count(worker.getInventory(), stack -> stack.is(Items.IRON_SHOVEL)) == 1
     && JobUtil.count(toolshed, stack -> stack.is(Items.IRON_SHOVEL)) == 0,
     "an adjacent dry exact-chest stand withdraws precisely one paid public shovel");
   check(!PlanStoneSupply.supplyPlanShovel(context, new SimpleContainer(4)),
     "a worker who already carries a shovel is not supplied with a second one");
   worker.getInventory().clearContent();
   toolshed.setItem(0,new ItemStack(Items.IRON_SHOVEL));
   // Solid enclosure makes all local legal chest stands impossible; actor is still within the old building-origin radius.
   for(int dx=-2;dx<=2;dx++) for(int dz=-2;dz<=2;dz++) for(int dy=-1;dy<=2;dy++) {
    BlockPos p=toolshedPos.offset(dx,dy,dz);
    if(p.equals(toolshedPos)||p.equals(bellPos))continue;
    level.getChunkAt(p);
    remember(level,before,p);
    level.setBlock(p,Blocks.STONE.defaultBlockState(),3);
   }
   BlockPos outside=toolshedPos.south(3);
   for (BlockPos p : List.of(outside.below(),outside,outside.above())) {
    remember(level,before,p);
    level.setBlock(p,(p.equals(outside.below())?Blocks.STONE:Blocks.AIR).defaultBlockState(),3);
   }
   worker.setPos(outside.getX()+.5,outside.getY(),outside.getZ()+.5);
   SimpleContainer publicStock = new SimpleContainer(4);
   publicStock.setItem(0, new ItemStack(Items.SPRUCE_PLANKS, 2));
   publicStock.setItem(1, new ItemStack(Items.STICK, 4));
   check(PlanStoneSupply.supplyPlanShovel(context, publicStock)
     && JobUtil.count(worker.getInventory(), stack -> stack.is(Items.WOODEN_SHOVEL)) == 1
     && toolshed.getItem(0).is(Items.IRON_SHOVEL)
     && JobUtil.count(publicStock, stack -> stack.is(Items.SPRUCE_PLANKS)) == 1
     && JobUtil.count(publicStock, stack -> stack.is(Items.STICK)) == 2,
     "a sealed stocked toolshed cannot be charged remotely and falls through to the exact paid wooden recipe");
   worker.getInventory().clearContent();
   level.setBlock(stand,Blocks.AIR.defaultBlockState(),3);
   level.setBlock(stand.above(),Blocks.AIR.defaultBlockState(),3);
   // Reopen the actual descending eye ray, not just the resident's two feet/head cells.
   level.setBlock(toolshedPos.above(),Blocks.AIR.defaultBlockState(),3);
   worker.setPos(stand.getX()+.5,stand.getY(),stand.getZ()+.5);
   check(!PlanStoneSupply.supplyPlanShovel(context,new SimpleContainer(4))
     && toolshed.getItem(0).is(Items.IRON_SHOVEL),
     "an unchanged retry during the short failed-route memo cannot withdraw or chase an old goal");
   BlockEntity depot=level.getBlockEntity(toolshedPos);
   depot.setAttached(VillagerPlus.OWNER,java.util.UUID.fromString("00000000-0000-0000-0000-000000000221"));
   Ctx afterMemo=new Ctx(level, worker, context.st(), context.mem(), ref, context.now()+161);
   check(!PlanStoneSupply.supplyPlanShovel(afterMemo,new SimpleContainer(4))
     && toolshed.getItem(0).is(Items.IRON_SHOVEL),
     "a private replacement authority cannot be used even at the reopened legal stand");
   depot.removeAttached(VillagerPlus.OWNER);
   Ctx afterPrivate=new Ctx(level, worker, context.st(), context.mem(), ref, context.now()+322);
   check(PlanStoneSupply.supplyPlanShovel(afterPrivate,new SimpleContainer(4))
     && toolshed.getItem(0).isEmpty()
     && JobUtil.count(worker.getInventory(), stack -> stack.is(Items.IRON_SHOVEL)) == 1,
     "the same reopened exact public stand can debit once after the bounded negative memo");
   check(data.planStep == 9 && data.wanted.contains("minecraft:stone_bricks#4"),
     "shovel supply leaves the plan cursor and demand alone");
   worker.getInventory().clearContent();
   worker.getInventory().setItem(0, new ItemStack(Items.WOODEN_PICKAXE));
   toolshed.setItem(0, new ItemStack(Items.WOODEN_PICKAXE));
   toolshed.setItem(1, new ItemStack(Items.IRON_PICKAXE));
   check(PlanStoneSupply.supplyMetalMiningPickaxe(context, new SimpleContainer(4))
     && worker.getInventory().getItem(0).is(Items.WOODEN_PICKAXE)
     && PlanStoneSupply.metalMiningPickaxe(worker.getInventory()).is(Items.IRON_PICKAXE)
     && toolshed.getItem(0).is(Items.WOODEN_PICKAXE) && toolshed.getItem(1).isEmpty(),
     "paid metal supply skips unsuitable stored wood and preserves the resident's existing wooden pick");
   toolshed.setItem(1, new ItemStack(Items.IRON_PICKAXE));
   check(!PlanStoneSupply.supplyMetalMiningPickaxe(context, new SimpleContainer(4))
     && toolshed.getItem(1).is(Items.IRON_PICKAXE), "metal supply does not withdraw a duplicate suitable pick");
   return 11;
  } finally {
   if (worker != null) worker.discard();
   restore(level, before);
  }
 }

 private static int metalPickaxeRecipeChecks(ServerLevel level) {
  SimpleContainer tools = new SimpleContainer(new ItemStack(Items.WOODEN_PICKAXE), ItemStack.EMPTY, ItemStack.EMPTY);
  SimpleContainer stock = new SimpleContainer(new ItemStack(Items.COBBLESTONE, 6), new ItemStack(Items.STICK, 4));
  check(PlanStoneSupply.metalMiningPickaxe(tools).isEmpty() && PlanStoneSupply.craftMetalPickaxe(level, stock, tools)
     && tools.getItem(0).is(Items.WOODEN_PICKAXE) && PlanStoneSupply.metalMiningPickaxe(tools).is(Items.STONE_PICKAXE)
     && stock.getItem(0).getCount() == 3 && stock.getItem(1).getCount() == 2,
     "real metal tool replaces the need, not the existing wooden pick, and pays three cobble and two sticks");
  check(!PlanStoneSupply.craftMetalPickaxe(level, stock, tools)
    && stock.getItem(0).getCount() == 3 && stock.getItem(1).getCount() == 2,
    "working metal pick inhibits duplicate crafting even with enough ingredients");
  SimpleContainer wood = new SimpleContainer(new ItemStack(Items.OAK_PLANKS, 5), ItemStack.EMPTY);
  SimpleContainer noMetal = new SimpleContainer(new ItemStack(Items.WOODEN_PICKAXE), ItemStack.EMPTY);
  check(!PlanStoneSupply.craftMetalPickaxe(level, wood, noMetal)
    && wood.getItem(0).getCount() == 5 && noMetal.getItem(1).isEmpty(),
    "without stone neither a wooden tool nor an unfunded preparatory stick craft is committed");
  SimpleContainer full = new SimpleContainer(new ItemStack(Items.WOODEN_PICKAXE), new ItemStack(Items.DIRT, 64));
  check(!PlanStoneSupply.craftMetalPickaxe(level, stock, full) && full.getItem(1).getCount() == 64
     && stock.getItem(0).getCount() == 3 && stock.getItem(1).getCount() == 2,
     "full pockets leave stock and unrelated items intact");
  SimpleContainer bootstrap = new SimpleContainer(new ItemStack(Items.COBBLESTONE, 3), new ItemStack(Items.OAK_PLANKS, 2));
  SimpleContainer bootstrapWorker = new SimpleContainer(new ItemStack(Items.WOODEN_PICKAXE), ItemStack.EMPTY, ItemStack.EMPTY);
  check(PlanStoneSupply.craftMetalPickaxe(level, bootstrap, bootstrapWorker) && bootstrap.isEmpty()
     && PlanStoneSupply.metalMiningPickaxe(bootstrapWorker).is(Items.STONE_PICKAXE)
     && JobUtil.count(bootstrapWorker, stack -> stack.is(Items.STICK)) == 2,
     "loaded planks-to-sticks bootstrap and stone pick are paid atomically with remaining sticks retained");
  Villager freightWorker = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
  check(freightWorker != null, "metal freight fixture can construct a villager without adding it to the world");
  BlockPos markerPos = new BlockPos(220, 80, 180);
  Ctx cargo = new Ctx(level, freightWorker, new JobState(), new de.villagerplus.VillagerMemory(),
    new VillageRef(markerPos, new VillageData(), null), level.getGameTime());
  ItemStack marked = BuildHaul.markForCheck(new ItemStack(Items.COBBLESTONE, 3), cargo, markerPos.east(), markerPos);
  SimpleContainer reservedStock = new SimpleContainer(marked, new ItemStack(Items.STICK, 2));
  check(!PlanStoneSupply.craftMetalPickaxe(level, reservedStock, noMetal)
    && BuildHaul.isMarkedCargo(reservedStock.getItem(0)) && reservedStock.getItem(0).getCount() == 3
    && reservedStock.getItem(1).getCount() == 2 && noMetal.getItem(1).isEmpty(),
    "saved construction freight never funds metal tool crafting");
  return 7;
 }
 private record Cell(net.minecraft.world.level.block.state.BlockState state, net.minecraft.nbt.CompoundTag blockEntity) { }
 private static void remember(ServerLevel level, Map<BlockPos, Cell> before, BlockPos pos) {
  if (before.containsKey(pos)) return;
  BlockEntity entity = level.getBlockEntity(pos);
  before.put(pos, new Cell(level.getBlockState(pos), entity == null ? null : entity.saveWithFullMetadata(level.registryAccess())));
 }
 private static void restore(ServerLevel level, Map<BlockPos, Cell> before) {
  for (Map.Entry<BlockPos, Cell> entry : before.entrySet()) {
   BlockPos pos = entry.getKey();
   Cell cell = entry.getValue();
   level.setBlock(pos, cell.state(), 2);
   if (cell.blockEntity() == null) {
    if (level.getBlockEntity(pos) != null) level.removeBlockEntity(pos);
   } else {
    BlockEntity restored = BlockEntity.loadStatic(pos, cell.state(), cell.blockEntity().copy(), level.registryAccess());
    if (restored != null) level.setBlockEntity(restored);
   }
  }
 }
 private static void check(boolean value, String message) {
  if (!value) throw new IllegalStateException("PLAN STONE SUPPLY CHECK FAILED: " + message);
 }
}
