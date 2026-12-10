package de.villagerplus.job;

import de.villagerplus.VillagerPlus;
import de.villagerplus.build.Blueprints;
import de.villagerplus.village.Anchor;
import de.villagerplus.village.Specials;
import de.villagerplus.village.VillageRef;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.clock.ServerClockManager;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import vectorwing.farmersdelight.common.block.entity.CookingPotBlockEntity;
import vectorwing.farmersdelight.common.crafting.CookingPotRecipe;

/** Direct pot dispatch on a controlled cadence, with only native movement after worker spawn. */
public final class DelightPotWalkChecks {
	private static final BlockPos HUB = new BlockPos(39848, 295, 39848);
	private static final BlockPos POT = HUB.east(15), PANTRY = HUB.south(2), START = HUB.east(2);
	private static Stage stage;
	private DelightPotWalkChecks() { }

	public static int run(ServerLevel level) {
		require(FabricLoader.getInstance().isDevelopmentEnvironment()
			&& Set.of("vp-featurebundle63-verify","vp-ctov-headless","vp-delight-pot-walk")
				.contains(level.getServer().getWorldData().getLevelName()),
			"run only in an explicitly named disposable development world");
		if (stage==null) stage=new Stage(level);
		try {
			if (!stage.ready()) return -1;
			if (stage.worker==null) { stage.setup(); return -1; }
			int count=stage.sample();
			if (count>0) { stage.cleanup(); stage=null; }
			return count;
		} catch (RuntimeException e) {
			stage.cleanup();
			stage=null;
			throw e;
		}
	}

	private static final class Stage {
		final ServerLevel level;
		final Map<BlockPos,BlockState> old=new LinkedHashMap<>();
		final Set<ChunkPos> chunks=new LinkedHashSet<>();
		final JobState direct=new JobState();
		final List<ItemStack> remainder=new ArrayList<>();
		final long clock, boot;
		Villager worker;
		VillageRef ref;
		Container pantry;
		CookingPotRecipe recipe;
		List<ItemStack> before;
		ItemStack result;
		Vec3 initial, previous;
		long began, cooked=-1;
		int jobs, moved;
		double peak;
		boolean opened, approach;
		Stage(ServerLevel level) {
			this.level=level; clock=level.getOverworldClockTime(); boot=level.getGameTime();
			for (int x=-3;x<=20;x++) for (int z=-3;z<=3;z++) chunks.add(ChunkPos.containing(HUB.offset(x,0,z)));
		}

		boolean ready() {
			boolean ok=true;
			for (var p:chunks) {
				level.getChunkSource().addTicketWithRadius(Anchor.WALL_WORK,p,2);
				var c=level.getChunkSource().getChunkNow(p.x(),p.z());
				if (c==null || !c.getFullStatus().isOrAfter(FullChunkStatus.ENTITY_TICKING)
						|| !level.isPositionEntityTicking(p.getMiddleBlockPosition(HUB.getY()))) ok=false;
			}
			require(worker!=null || level.getGameTime()-boot<340,"fixture terrain did not load");
			return ok;
		}

		void setup() {
			require(FabricLoader.getInstance().isModLoaded("farmersdelight"),"Farmer's Delight installed");
			recipe=DelightKitchenCrafting.preparedPotRecipe(level,Identifier.parse("farmersdelight:cooking/vegetable_soup"),Meals::isPreparedFood);
			require(recipe!=null,"exact loaded Farmer's Delight vegetable soup");
			for (int x=-3;x<=20;x++) for (int z=-3;z<=3;z++) put(HUB.offset(x,-1,z),Blocks.STONE.defaultBlockState());
			put(HUB,Blocks.BELL.defaultBlockState()); put(PANTRY,Blocks.CHEST.defaultBlockState());
			var entity=(BellBlockEntity)level.getBlockEntity(HUB);
			ref=new VillageRef(HUB,entity.getAttachedOrCreate(VillagerPlus.VILLAGE),entity);
			Specials.set(ref,Blueprints.GRANARY,PANTRY); Specials.set(ref,Blueprints.KITCHEN,POT);
			pantry=(Container)level.getBlockEntity(PANTRY);
			require(pantry!=null && pantry.isEmpty(),"real new empty communal granary chest");
			int seeded=DelightKitchenCrafting.seedIngredients(pantry,recipe);
			require(seeded>0,"one exact batch of real loaded ingredients");
			result=recipe.result().create();
			for (var input:contents(pantry)) {
				if (input.isEmpty()) continue;
				var declared=input.getCraftingRemainder();
				if (declared!=null) {
					var stack=declared.create(); if (!stack.isEmpty()) remainder.add(stack);
				} else {
					var override=CookingPotBlockEntity.INGREDIENT_REMAINDER_OVERRIDES.get(input.getItem());
					if (override!=null) remainder.add(override.getDefaultInstance());
				}
			}
			var serving=DelightKitchenCrafting.servingContainer(recipe);
			require(serving.is(net.minecraft.world.item.Items.BOWL), "the actual loaded vegetable soup requires a serving bowl");
			pantry.setItem(seeded, serving.copyWithCount(result.getCount()+1));
			before=contents(pantry);
			remainder.add(serving.copyWithCount(1));
			var block=BuiltInRegistries.BLOCK.getOptional(Identifier.parse("farmersdelight:cooking_pot")).orElseThrow();
			put(POT,block.defaultBlockState());
			for (int dx=-1;dx<=1;dx++) for (int dz=-1;dz<=1;dz++) for (int y=0;y<=2;y++) {
				if (dx==0 && dz==0 && y<2) continue;
				put(POT.offset(dx,y,dz),Blocks.STONE.defaultBlockState());
			}
			worker=EntityTypes.VILLAGER.create(level,EntitySpawnReason.COMMAND);
			require(worker!=null,"real vanilla villager");
			initial=previous=Vec3.atBottomCenterOf(START);
			worker.setPos(initial.x,initial.y,initial.z);
			worker.setOnGround(true); worker.setNoAi(true); worker.setPersistenceRequired(); worker.addTag("vp090_fixture");
			worker.setVillagerData(worker.getVillagerData().withProfession(level.registryAccess(),VillagerProfession.BUTCHER));
			worker.setVillagerXp(1);
			require(level.addFreshEntity(worker),"spawned cook");
			began=level.getGameTime();
			var normal=JobManager.state(worker);
			normal.cooldownUntil=began+900; normal.nextHousing=began+900;
			var mem=worker.getAttachedOrCreate(VillagerPlus.MEMORY);
			mem.lastMeal=Math.max(1,began); jobs=mem.jobsDone;
			setClock(Math.floorDiv(clock,24000L)*24000L+1300);
		}

		int sample() {
			long now=level.getGameTime(), elapsed=now-began;
			var pos=worker.position();
			if (!BlockPos.containing(previous).equals(worker.blockPosition())) moved++;
			peak=Math.max(peak,previous.distanceTo(pos)); previous=pos;
			require(worker.isAlive() && peak<1.6,"no scripted movement; per-tick displacement="+peak);
			double distance=pos.distanceTo(Vec3.atBottomCenterOf(POT));
			var mem=worker.getAttachedOrCreate(VillagerPlus.MEMORY);
			if (cooked>=0) {
				require(exact() && mem.jobsDone==jobs+1,"no new debits or duplication after recipe");
				if (elapsed%8==0) require(!craft(now),"direct retry with exhausted actual ingredients cannot craft again");
				if (elapsed-cooked>=24) return 5;
				return -1;
			}
			require(same(before,contents(pantry)) && mem.jobsDone==jobs,"untouched input and job counter until commit");
			if (!opened) {
				require(distance>10 && !craft(now) && direct.target==null && same(before,contents(pantry)),
					"sealed actual pot isn't false busy and cannot debit the waiting distant pantry");
				for (int dy=0;dy<=2;dy++) level.setBlock(POT.west().above(dy),Blocks.AIR.defaultBlockState(),3);
				worker.setNoAi(false);
				opened=true;
				return -1;
			}
			if (elapsed%4==0) {
				boolean working=craft(now);
				if (working && distance>3 && mem.jobsDone==jobs) approach=true;
				if (mem.jobsDone!=jobs || !same(before,contents(pantry))) {
					var hit=level.clip(new ClipContext(worker.getEyePosition(),Vec3.atCenterOf(POT),ClipContext.Block.COLLIDER,
						ClipContext.Fluid.NONE,worker));
					var feet=worker.blockPosition();
					require(working && approach && moved>=4 && pos.distanceTo(initial)>=8 && distance<=3.0
						&& worker.onGround() && level.getFluidState(feet).isEmpty()
						&& level.getBlockState(feet.below()).is(Blocks.STONE)
						&& (hit.getType()==HitResult.Type.MISS || hit.getBlockPos().equals(POT))
						&& exact() && mem.jobsDone==jobs+1,
						"one exact recipe commits only after native walking to a dry visible reachable stand");
					cooked=elapsed;
					System.out.println("VP_G07_POT_WALK elapsed="+elapsed+" displacement="+pos.distanceTo(initial)
						+" reach="+distance+" peak="+peak+" output="+result);
				}
			}
			require(elapsed<315,"walk timed out pos="+pos+" target="+direct.target
				+" nav="+worker.getBrain().getMemory(MemoryModuleType.WALK_TARGET));
			return -1;
		}

		boolean craft(long now) {
			return DelightKitchenCrafting.cookFromPot(new Ctx(level,worker,direct,worker.getAttachedOrCreate(VillagerPlus.MEMORY),ref,now),
				pantry,POT,Meals::isPreparedFood,24,recipe);
		}

		boolean exact() {
			var wanted=new ArrayList<>(remainder);
			wanted.add(result);
			var live=contents(pantry).stream().filter(s->!s.isEmpty()).toList();
			int total=live.stream().mapToInt(ItemStack::getCount).sum();
			return total==wanted.stream().mapToInt(ItemStack::getCount).sum()
				&& wanted.stream().allMatch(item -> live.stream().filter(s->ItemStack.isSameItemSameComponents(s,item))
					.mapToInt(ItemStack::getCount).sum()==wanted.stream().filter(s->ItemStack.isSameItemSameComponents(s,item))
					.mapToInt(ItemStack::getCount).sum());
		}

		void put(BlockPos pos,BlockState state) {
			var prior=level.getBlockState(pos);
			require(prior.isAir() && old.putIfAbsent(pos,prior)==null && level.setBlock(pos,state,2),"untouched isolated patio cell "+pos);
		}

		void setClock(long value) {
			var key=level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
			((ServerClockManager)level.getServer().overworld().clockManager()).setTotalTicks(key,value);
		}

		void cleanup() {
			if (worker!=null) worker.discard();
			if (pantry!=null) pantry.clearContent();
			for (var e:new ArrayList<>(old.entrySet()).reversed()) level.setBlock(e.getKey(),e.getValue(),2);
			setClock(clock);
			for (var p:chunks) level.getChunkSource().removeTicketWithRadius(Anchor.WALL_WORK,p,2);
		}
	}

	private static List<ItemStack> contents(Container pantry) {
		return java.util.stream.IntStream.range(0,pantry.getContainerSize()).mapToObj(i->pantry.getItem(i).copy()).toList();
	}
	private static boolean same(List<ItemStack> a,List<ItemStack> b) {
		for (int i=0;i<a.size();i++) if (!ItemStack.matches(a.get(i),b.get(i))) return false;
		return true;
	}
	private static void require(boolean value,String message) {
		if (!value) throw new IllegalStateException("Delight pot native walk fixture: "+message);
	}
}
