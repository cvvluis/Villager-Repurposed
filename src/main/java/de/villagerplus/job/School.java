package de.villagerplus.job;

import de.villagerplus.Config;
import de.villagerplus.VillagerMemory;
import de.villagerplus.VillagerPlus;
import de.villagerplus.village.Expedition;
import de.villagerplus.village.Guests;
import de.villagerplus.village.Journal;
import de.villagerplus.village.VillageRef;
import de.villagerplus.village.Villages;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;

/** Children attend the real school room, with qualification XP awarded only for an active teacher-led lesson. */
public final class School {
	private static final int LESSON_TICKS = 200;
	private static final String TEACHING_ACTIVITY = "unterrichtet die Kinder am Lehrerpult";
	private static final int LESSON_WINDOW_TICKS = 400;
	private static final int TEACHER_CACHE_TICKS = 100;
	private static final int FURNISH_RETRY_TICKS = 40;

	private record LocationKey(ResourceKey<Level> dimension, long position) {}
	private record TeacherCache(long checkedAt, UUID teacher) {}
	private record Lesson(UUID teacher, long gameTime, long lectern) {}
	/** The last lecture controls cadence across restart; it is not a live lecture by itself. */
	public record LessonClock(long lectern, long gameTime) {
		public static final com.mojang.serialization.Codec<LessonClock> CODEC =
			com.mojang.serialization.codecs.RecordCodecBuilder.create(instance -> instance.group(
				com.mojang.serialization.Codec.LONG.fieldOf("lectern").forGetter(LessonClock::lectern),
				com.mojang.serialization.Codec.LONG.fieldOf("game_time").forGetter(LessonClock::gameTime)
			).apply(instance, LessonClock::new));
		boolean blocks(long sameLectern, long now) {
			return lectern == sameLectern && now >= gameTime && now - gameTime < LESSON_TICKS;
		}
	}

	private record Seat(BlockPos bench, BlockPos stand) {}
	private record StudentSeat(Villager child, Seat seat) {}
	private record Classroom(BlockPos school, BlockPos lectern, Direction facing, List<Seat> seats) {}

	private static final Map<LocationKey, BlockPos> LECTERNS = new HashMap<>();
	private static final Map<LocationKey, Long> FURNISH_TRIED = new HashMap<>();
	private static final Map<LocationKey, TeacherCache> TEACHERS = new HashMap<>();
	private static final Map<LocationKey, Lesson> TAUGHT = new HashMap<>();
	private static final Map<LocationKey, Long> JOURNAL_DAY = new HashMap<>();

	private School() {}

	static boolean isSchoolActivity(String activity) {
		return activity != null && activity.startsWith("lernt ");
	}

	/** Slows natural ageing by retaining a fraction of the ticks that vanilla removes. */
	public static void slowGrowth(Villager villager) {
		int age = villager.getAge();
		if (age < 0 && Config.GROWTH_FACTOR > 1) {
			int back = (int) (Config.JOB_INTERVAL * (1.0 - 1.0 / Config.GROWTH_FACTOR));
			villager.setAge(age - back);
		}
	}

	/** Finds an existing lectern inside the registered school footprint without adopting a porch or placing free furniture. */
	public static BlockPos lectern(ServerLevel level, BlockPos school) {
		if (school == null || !schoolFootprintLoaded(level, school)) return null;
		LocationKey key = new LocationKey(level.dimension(), school.asLong());
		BoundingBox box = schoolBox(school);
		BlockPos cached = LECTERNS.get(key);
		if (cached != null && box.isInside(cached) && de.villagerplus.world.LoadedColumns.ready(level, cached)
			&& level.getBlockState(cached).getBlock() instanceof LecternBlock
			&& de.villagerplus.build.Furnisher.isSchoolInterior(level, cached)) {
			return cached;
		}
		LECTERNS.remove(key);
		BlockPos existing = findLectern(level, box);
		if (existing != null) {
			LECTERNS.put(key, existing);
			return existing;
		}
		return null;
	}

	private static boolean ensureFurnished(Ctx c, VillageRef ref) {
		BlockPos school = ref.data().extra.school.orElse(null);
		if (school == null || !schoolFootprintLoaded(c.level(), school)) return false;
		LocationKey key = new LocationKey(c.level().dimension(), school.asLong());
		if (c.now() < FURNISH_TRIED.getOrDefault(key, Long.MIN_VALUE)) return false;
		FURNISH_TRIED.put(key, c.now() + FURNISH_RETRY_TICKS);
		return de.villagerplus.build.Furnisher.furnishSchool(c, ref, schoolBox(school), null);
	}

	/** Short public status for the village overview; incomplete furnishing retries from public stock. */
	public static String furnishingStatus(ServerLevel level, BlockPos school) {
		if (school == null) return "Schule fehlt";
		if (!schoolFootprintLoaded(level, school)) return "Schule nicht geladen";
		BoundingBox box = schoolBox(school);
		int lecterns = findLectern(level, box) == null ? 0 : 1;
		int shelves = 0;
		for (BlockPos pos : BlockPos.betweenClosed(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ())) {
			if (!de.villagerplus.build.Furnisher.isSchoolInterior(level, pos)) continue;
			if (level.getBlockState(pos).is(net.minecraft.world.level.block.Blocks.BOOKSHELF)) shelves++;
		}
		var benches = de.villagerplus.build.Furnisher.schoolBenchPlan(level, box);
		int capacity = benches.capacity();
		int usable = benches.existing().size();
		boolean complete = lecterns > 0 && shelves >= 12 && capacity > 0 && usable >= capacity;
		return (complete ? "eingerichtet" : "Einrichtung offen") + " (Pult " + lecterns + "/1, Regale "
			+ Math.min(12, shelves) + "/12, Bänke " + usable + "/" + capacity
			+ (capacity == 0 ? ", kein sicherer Sitz-/Zugangspfad" : "") + ")";
	}

	private static BlockPos findLectern(ServerLevel level, BoundingBox box) {
		for (BlockPos pos : BlockPos.betweenClosed(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ())) {
			if (level.getBlockState(pos).getBlock() instanceof LecternBlock
				&& de.villagerplus.build.Furnisher.isSchoolInterior(level, pos)) {
				return pos.immutable();
			}
		}
		return null;
	}

	private static BoundingBox schoolBox(BlockPos school) {
		// The generated school is seven by five blocks, centered on its registered origin.
		return new BoundingBox(school.getX() - 3, school.getY() - 1, school.getZ() - 3,
			school.getX() + 3, school.getY() + 3, school.getZ() + 3);
	}

	private static boolean schoolFootprintLoaded(ServerLevel level, BlockPos school) {
		BoundingBox box = schoolBox(school);
		return de.villagerplus.world.LoadedColumns.ready(level, school)
			&& de.villagerplus.world.LoadedColumns.ready(level, new BlockPos(box.minX(), school.getY(), box.minZ()))
			&& de.villagerplus.world.LoadedColumns.ready(level, new BlockPos(box.minX(), school.getY(), box.maxZ()))
			&& de.villagerplus.world.LoadedColumns.ready(level, new BlockPos(box.maxX(), school.getY(), box.minZ()))
			&& de.villagerplus.world.LoadedColumns.ready(level, new BlockPos(box.maxX(), school.getY(), box.maxZ()));
	}

	private static Classroom classroom(ServerLevel level, VillageRef ref) {
		Optional<BlockPos> registered = ref.data().extra.school;
		if (registered.isEmpty()) return null;
		BlockPos school = registered.get();
		BlockPos lectern = lectern(level, school);
		// lectern() revalidates the shared loaded, enclosed classroom geometry on both cache hits
		// and discovery. Do not impose a separate low-ceiling assumption on generated classrooms.
		if (lectern == null) return null;
		Direction facing = level.getBlockState(lectern).getValue(LecternBlock.FACING);
		List<Seat> seats = classroomSeats(level, school, lectern);
		return seats.isEmpty() ? null : new Classroom(school, lectern, facing, seats);
	}

	/** Returns only usable stand positions beside actual stair benches inside the built school footprint. */
	private static List<Seat> classroomSeats(ServerLevel level, BlockPos school, BlockPos lectern) {
		BoundingBox box = schoolBox(school);
		return de.villagerplus.build.Furnisher.schoolBenchPlan(level, box).existing().stream()
			.map(seat -> new Seat(seat.position(), seat.stand())).toList();
	}

	private static boolean safeStand(ServerLevel level, BlockPos feet) {
		return de.villagerplus.world.LoadedColumns.ready(level, feet) && de.villagerplus.world.LoadedColumns.ready(level, feet.above()) && de.villagerplus.world.LoadedColumns.ready(level, feet.below())
			&& level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
			&& level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty()
			&& level.getBlockState(feet.below()).isFaceSturdy(level, feet.below(), Direction.UP);
	}

	private static List<Villager> children(ServerLevel level, VillageRef ref) {
		List<Villager> children = Villages.residents(level, ref, Config.VILLAGE_RADIUS,
			villager -> villager.isBaby() && !Guests.isGuest(villager) && !Expedition.isAway(villager));
		children.sort(Comparator.comparing(Villager::getUUID));
		return children;
	}

	/** Rotates excess children through the real seats once per day; children never share a bench assignment. */
	private static List<StudentSeat> roster(ServerLevel level, VillageRef ref, Classroom classroom) {
		List<Villager> children = children(level, ref);
		if (children.isEmpty() || classroom.seats().isEmpty()) return List.of();
		int assigned = Math.min(children.size(), classroom.seats().size());
		long day = Math.floorDiv(level.getOverworldClockTime(), 24000L);
		int offset = (int) Math.floorMod(day, children.size());
		List<StudentSeat> roster = new ArrayList<>(assigned);
		for (int i = 0; i < assigned; i++) {
			Villager child = children.get((offset + i) % children.size());
			roster.add(new StudentSeat(child, classroom.seats().get(i)));
		}
		return List.copyOf(roster);
	}

	private static boolean atAssignedSeat(Villager villager, Seat seat) {
		return villager.position().distanceToSqr(Vec3.atBottomCenterOf(seat.stand())) <= 1.25 * 1.25;
	}

	/** Selects an adult librarian or cleric assigned to this exact village, never a nearby settlement's teacher. */
	private static Villager teacher(ServerLevel level, VillageRef ref) {
		LocationKey key = villageKey(level, ref);
		long now = level.getGameTime();
		TeacherCache cached = TEACHERS.get(key);
		if (cached != null && now >= cached.checkedAt() && now - cached.checkedAt() < TEACHER_CACHE_TICKS) {
			if (cached.teacher() == null) return null;
			if (level.getEntity(cached.teacher()) instanceof Villager villager && eligibleTeacher(villager)
				&& assignedTo(villager, level, ref)) return villager;
			TEACHERS.remove(key);
		}
		Villager selected = Villages.residents(level, ref, Config.VILLAGE_RADIUS, School::eligibleTeacher).stream()
			.min(Comparator.comparingInt(School::teacherPriority).thenComparing(Villager::getUUID)).orElse(null);
		TEACHERS.put(key, new TeacherCache(now, selected == null ? null : selected.getUUID()));
		return selected;
	}

	private static boolean eligibleTeacher(Villager villager) {
		if (!villager.isAlive() || villager.isBaby() || villager.isSleeping() || villager.isTrading()
			|| Guests.isGuest(villager) || Expedition.isAway(villager)) return false;
		String profession = professionPath(villager);
		return profession.equals("librarian") || profession.equals("cleric");
	}

	private static int teacherPriority(Villager villager) {
		return professionPath(villager).equals("librarian") ? 0 : 1;
	}

	private static String professionPath(Villager villager) {
		return villager.getVillagerData().profession().unwrapKey().map(key -> key.identifier().getPath()).orElse("");
	}

	private static boolean assignedTo(Villager villager, ServerLevel level, VillageRef ref) {
		Optional<GlobalPos> meeting = villager.getBrain().getMemory(MemoryModuleType.MEETING_POINT);
		if (meeting.isPresent()) {
			return meeting.get().dimension().equals(level.dimension()) && meeting.get().pos().equals(ref.bell());
		}
		if (villager.blockPosition().distSqr(ref.bell()) > (long) Config.VILLAGE_RADIUS * Config.VILLAGE_RADIUS) return false;
		VillageRef assigned = Villages.find(level, villager);
		return assigned != null && assigned.bell().equals(ref.bell());
	}

	private static LocationKey villageKey(ServerLevel level, VillageRef ref) {
		return new LocationKey(level.dimension(), ref.bell().asLong());
	}

	private static boolean atLectern(Villager teacher, Classroom classroom) {
		BlockPos stand = classroom.lectern().relative(classroom.facing());
		return teacher.position().distanceToSqr(Vec3.atBottomCenterOf(stand)) <= 1.8 * 1.8;
	}

	private static Lesson activeLesson(ServerLevel level, VillageRef ref, Classroom classroom, Villager teacher) {
		if (teacher == null || !eligibleTeacher(teacher) || !assignedTo(teacher, level, ref) || !atLectern(teacher, classroom)) return null;
		Lesson lesson = TAUGHT.get(villageKey(level, ref));
		long now = level.getGameTime();
		if (lesson == null || !lesson.teacher().equals(teacher.getUUID()) || lesson.lectern() != classroom.lectern().asLong() || now < lesson.gameTime()
			|| now - lesson.gameTime() > LESSON_WINDOW_TICKS) return null;
		return lesson;
	}

	/** True only while the assigned teacher is still at the school lectern after a recent lesson. */
	public static boolean taught(ServerLevel level, VillageRef ref) {
		Classroom classroom = classroom(level, ref);
		if (classroom == null) return false;
		return activeLesson(level, ref, classroom, teacher(level, ref)) != null;
	}

	/** Teacher work: hold a real lesson at the classroom lectern when at least one assigned pupil is seated. */
	public static boolean teach(Ctx c, Phase phase) {
		VillageRef ref = c.village();
		if (ref == null || ref.data().extra.school.isEmpty() || phase.routine || phase == Phase.NIGHT) return false;
		Villager teacher = teacher(c.level(), ref);
		if (teacher == null || !teacher.getUUID().equals(c.v().getUUID())) return false;
		Classroom classroom = classroom(c.level(), ref);
		boolean seated = classroom != null && roster(c.level(), ref, classroom).stream()
			.anyMatch(pupil -> pupil.child().isAlive() && !pupil.child().isSleeping() && atAssignedSeat(pupil.child(), pupil.seat()));
		// A waiting pupil in a usable room takes priority over a new optional furniture pickup.
		// Existing paid school cargo can finish, and unrelated construction cargo stays protected.
		boolean schoolCargo = de.villagerplus.build.Furnisher.carriesSchoolCargo(c.v(), ref.data().extra.school.get(), c.level());
		if ((schoolCargo || (!seated && !BuildHaul.carrying(c.v()))) && ensureFurnished(c, ref)) return true;
		if (!seated) return false;

		c.setActivity(TEACHING_ACTIVITY);
		Anim.hold(c, Items.WRITTEN_BOOK);
		BlockPos teacherStand = classroom.lectern().relative(classroom.facing());
		if (!approachSchoolStand(c, teacherStand, 1.0)) return true;
		c.v().getLookControl().setLookAt(classroom.lectern().getX() + 0.5, c.v().getEyeY(), classroom.lectern().getZ() + 0.5);
		long lectern = classroom.lectern().asLong();
		var receipt = ref.bellEntity().getAttached(VillagerPlus.LAST_SCHOOL_LESSON);
		if (c.now() >= c.st().cooldownUntil && (receipt == null || !receipt.blocks(lectern, c.now()))) {
			ref.bellEntity().setAttached(VillagerPlus.LAST_SCHOOL_LESSON, new LessonClock(lectern, c.now()));
			ref.dirty();
			JobUtil.swing(c.v());
			c.mem().jobsDone++;
			c.st().cooldownUntil = c.now() + LESSON_TICKS;
			TAUGHT.put(villageKey(c.level(), ref), new Lesson(c.v().getUUID(), c.now(), lectern));
			c.level().sendParticles(net.minecraft.core.particles.ParticleTypes.ENCHANT,
				classroom.lectern().getX() + 0.5, classroom.lectern().getY() + 1.4, classroom.lectern().getZ() + 0.5,
				12, 0.3, 0.2, 0.3, 0.5);
			long day = c.now() / 24000L;
			LocationKey key = villageKey(c.level(), ref);
			if (!Long.valueOf(day).equals(JOURNAL_DAY.get(key))) {
				JOURNAL_DAY.put(key, day);
				Journal.add(c.level(), ref, "Befinden", c.mem().name, "unterrichtet die Dorfkinder in der Schule", 0);
			}
		}
		return true;
	}

	/** Teacher cooldown limits the next lecture; it must not hand the current lecture back to vanilla wandering. */
	static boolean holdTeaching(Ctx c, Phase phase) {
		VillageRef ref = c.village();
		if (ref == null || phase.routine || phase == Phase.NIGHT || !TEACHING_ACTIVITY.equals(c.st().activity)) return false;
		Lesson lesson = TAUGHT.get(villageKey(c.level(), ref));
		if (lesson == null || !lesson.teacher().equals(c.v().getUUID()) || c.now() < lesson.gameTime()
			|| c.now() - lesson.gameTime() >= LESSON_TICKS || !eligibleTeacher(c.v()) || !assignedTo(c.v(), c.level(), ref)) return false;
		Classroom classroom = classroom(c.level(), ref);
		if (classroom == null || classroom.lectern().asLong() != lesson.lectern()) return false;
		Anim.hold(c, Items.WRITTEN_BOOK);
		if (approachSchoolStand(c, classroom.lectern().relative(classroom.facing()), 1.0)) {
			c.v().getLookControl().setLookAt(classroom.lectern().getX() + 0.5, c.v().getEyeY(), classroom.lectern().getZ() + 0.5);
		}
		return true;
	}

	private static boolean approachSchoolStand(Ctx c, BlockPos stand, double reach) {
		var brain = c.v().getBrain();
		if (JobUtil.approachLong(c, stand, reach)) {
			c.v().getNavigation().stop();
			brain.eraseMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET);
			return true;
		}
		// At an assigned bench vanilla's one-block Manhattan tolerance can stop outside the real reach.
		// Preserve long route waypoints. Only the chosen final classroom cell has zero tolerance.
		var target = brain.getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET);
		if (target.isPresent() && stand.equals(target.get().getTarget().currentBlockPosition())) {
			brain.setMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET,
				new net.minecraft.world.entity.ai.memory.WalkTarget(stand, target.get().getSpeedModifier(), 0));
		}
		return false;
	}

	/** Children use an actual bench, and earn XP once per fresh lesson only while their teacher is present. */
	public static boolean attend(Ctx c, Phase phase) {
		VillageRef ref = c.village();
		if (ref == null || ref.data().extra.school.isEmpty() || phase.routine || phase == Phase.NIGHT) return false;
		Classroom classroom = classroom(c.level(), ref);
		if (classroom == null) {
			// A child may trigger furnishing work, but that does not make an empty room a
			// classroom or count as school attendance for this work cycle.
			ensureFurnished(c, ref);
			return false;
		}
		StudentSeat assigned = roster(c.level(), ref, classroom).stream()
			.filter(pupil -> pupil.child().getUUID().equals(c.v().getUUID())).findFirst().orElse(null);
		Villager teacher = teacher(c.level(), ref);
		// Once the actual pupil is already at its bench, don't start another trip
		// for optional furniture while its own teacher is coming. Finish real paid cargo.
		boolean seatedForTeacher = assigned != null && teacher != null && atAssignedSeat(c.v(), assigned.seat());
		boolean alreadyCarrying = de.villagerplus.build.Furnisher.carriesSchoolCargo(
			c.v(), ref.data().extra.school.get(), c.level());
		if ((!seatedForTeacher || alreadyCarrying) && ensureFurnished(c, ref)) return true;
		if (assigned == null) return false;
		Lesson lesson = activeLesson(c.level(), ref, classroom, teacher);
		String apprenticeship = Apprentices.activity(c.level(), c.v());
		c.setActivity(apprenticeship != null ? apprenticeship
			: lesson != null ? teacherActivity(teacher)
			: teacher == null ? "lernt in der Schule (Lehrer fehlt)" : "lernt in der Schule (wartet auf Unterricht)");
		Anim.hold(c, Items.BOOK);
		if (!(teacher == null ? JobUtil.approachLong(c, assigned.seat().stand(), 0.75)
			: approachSchoolStand(c, assigned.seat().stand(), 0.75))) return true;
		c.v().getLookControl().setLookAt(classroom.lectern().getX() + 0.5, c.v().getEyeY(), classroom.lectern().getZ() + 0.5);
		if (lesson == null || c.now() < c.st().cooldownUntil) return true;

		Apprentices.Progress progress = Apprentices.get(c.v());
		if (progress.lastLessonAt() == lesson.gameTime()) {
			c.st().cooldownUntil = c.now() + LESSON_TICKS;
			return true;
		}
		int lessonXp = 3;
		c.mem().jobsDone += lessonXp;
		Apprentices.awardLesson(c.v(), lessonXp, lesson.gameTime());
		c.level().sendParticles(net.minecraft.core.particles.ParticleTypes.HAPPY_VILLAGER,
			c.v().getX(), c.v().getY() + 1.4, c.v().getZ(), 2, 0.2, 0.1, 0.2, 0.0);
		c.st().cooldownUntil = c.now() + LESSON_TICKS;
		return true;
	}

	private static String teacherActivity(Villager teacher) {
		VillagerMemory memory = teacher.getAttachedOrCreate(VillagerPlus.MEMORY);
		return memory.name == null || memory.name.isBlank() ? "lernt beim Lehrer" : "lernt beim Lehrer " + memory.name;
	}

	/** Lets the grouped in-world checks discard per-process school state after restoring their fixture. */
	static void clearTransientStateForChecks(ServerLevel level, VillageRef ref, BlockPos school) {
		if (school != null) {
			LocationKey schoolKey = new LocationKey(level.dimension(), school.asLong());
			LECTERNS.remove(schoolKey);
			FURNISH_TRIED.remove(schoolKey);
		}
		if (ref != null) {
			LocationKey key = villageKey(level, ref);
			TEACHERS.remove(key);
			TAUGHT.remove(key);
			JOURNAL_DAY.remove(key);
		}
	}
}
