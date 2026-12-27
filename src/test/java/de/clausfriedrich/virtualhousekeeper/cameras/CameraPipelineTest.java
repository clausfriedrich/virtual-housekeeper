package de.clausfriedrich.virtualhousekeeper.cameras;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.astro.Location;
import de.clausfriedrich.virtualhousekeeper.triggers.SunTimesSource;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;

/**
 * Normalization, filter and hold time with a clock the test moves forward; the pipeline runs its
 * work directly on the test thread, so nothing waits for real time.
 */
class CameraPipelineTest {

	/** A clock the test sets. */
	private static final class TestClock extends Clock {

		Instant now = Instant.parse("2026-12-12T10:00:00Z");

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}

		void advance(int seconds) {
			now = now.plusSeconds(seconds);
		}

	}

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	@TempDir
	Path dataDir;

	private final TestClock clock = new TestClock();

	private VariableRegistry registry;

	private CameraRepository repository;

	private CameraPipeline pipeline;

	/** Every change the registry reports, as "key=value source". */
	private final List<String> changes = new ArrayList<>();

	@BeforeEach
	void setUp() {
		registry = VariableRegistry.open(dataDir, List.of(), clock);
		for (String key : List.of("camera.keller_person", "camera.keller_vehicle", "camera.person_outside")) {
			registry.addCustom(VariableDefinition.custom(key, "Cameras", VariableType.BOOLEAN, Visibility.PUBLIC, null));
		}
		registry.addCustom(VariableDefinition.custom("camera.count", "Cameras", VariableType.NUMBER, Visibility.PUBLIC,
				null));
		registry.addChangeListener((v, source) -> changes.add(v.definition().key() + "=" + v.value().value() + " "
				+ source));
		repository = CameraRepository.open(dataDir, registry);
		Map<String, CameraCategory> types = new LinkedHashMap<>(CameraSettings.defaults().types());
		types.put("DOG_CAT", CameraCategory.TIER);
		repository.save(new CameraSettings(List.of("keller", "terrasse"), types,
				List.of(new CameraSettings.Assignment("keller", CameraCategory.PERSON, "camera.keller_person", 60),
						new CameraSettings.Assignment("keller", CameraCategory.FAHRZEUG, "camera.keller_vehicle", 60)),
				true));
		pipeline = pipeline(Optional.of(new Location(52.52, 13.405)));
		changes.clear();
	}

	private CameraPipeline pipeline(Optional<Location> location) {
		return new CameraPipeline(repository, registry, SunTimesSource.calculated(location, BERLIN), BERLIN, clock,
				Runnable::run);
	}

	private void detect(String camera, String type) {
		pipeline.accept(new CameraDetection(camera, type, clock.instant(), "2026-12-12T10:00:00.000+0000"));
	}

	private String value(String key) {
		return registry.get(key).orElseThrow().value().value();
	}

	// --- normalization -----------------------------------------------------------------------------

	@Test
	void normalizesTypesByTheTable() {
		CameraSettings s = repository.settings();
		Instant t = clock.instant();
		assertEquals(CameraCategory.PERSON,
				CameraPipeline.normalize(new CameraDetection("keller", "PEOPLE", t, null), s).category());
		assertEquals(CameraCategory.FAHRZEUG,
				CameraPipeline.normalize(new CameraDetection("keller", "vehicle ", t, null), s).category());
		assertEquals(CameraCategory.TIER,
				CameraPipeline.normalize(new CameraDetection("keller", "DOG_CAT", t, null), s).category());
	}

	@Test
	void unknownMissingAndMotionTypesAreSonstiges() {
		CameraSettings s = repository.settings();
		Instant t = clock.instant();
		for (String type : new String[] { "MD", "TEST", "VISITOR", "", null }) {
			assertEquals(CameraCategory.SONSTIGES,
					CameraPipeline.normalize(new CameraDetection("keller", type, t, null), s).category(), type);
		}
	}

	@Test
	void keepsReceiptTimeAndCameraTime() {
		CameraEvent e = CameraPipeline.normalize(
				new CameraDetection("keller", "PEOPLE", clock.instant(), "2026-12-12T09:59:58.000+0000"),
				repository.settings());
		assertEquals(clock.instant(), e.receivedAt());
		assertEquals("2026-12-12T09:59:58.000+0000", e.cameraTime());
		assertEquals("PEOPLE", e.type());
	}

	// --- filter ------------------------------------------------------------------------------------

	@Test
	void motionTestAndUnknownTypesSetNothingButAreRemembered() {
		detect("keller", "MD");
		detect("keller", "TEST");
		detect("keller", "SOMETHING_NEW");
		assertEquals(List.of(), changes);
		assertEquals(3, pipeline.recentEvents().size());
		assertEquals(CameraCategory.SONSTIGES, pipeline.recentEvents().get(0).category());
	}

	@Test
	void unknownCameraSetsNothing() {
		detect("garage", "PEOPLE");
		assertEquals(List.of(), changes);
		assertTrue(pipeline.recentEvents().isEmpty());
	}

	@Test
	void categoryWithoutAssignmentSetsNothing() {
		detect("terrasse", "PEOPLE");
		detect("keller", "DOG_CAT");
		assertEquals(List.of(), changes);
	}

	// --- hold time ---------------------------------------------------------------------------------

	@Test
	void detectionSetsTrueAndFallsBackAfterTheHoldTime() {
		detect("keller", "PEOPLE");
		assertEquals("true", value("camera.keller_person"));
		assertEquals(List.of("camera.keller_person=true CAMERA"), changes);

		clock.advance(59);
		pipeline.tick();
		assertEquals("true", value("camera.keller_person"));

		clock.advance(1);
		pipeline.tick();
		assertEquals("false", value("camera.keller_person"));
		assertEquals(List.of("camera.keller_person=true CAMERA", "camera.keller_person=false CAMERA"), changes);
		assertTrue(pipeline.active().isEmpty());
	}

	@Test
	void everyDetectionStartsTheHoldTimeAgainAndWritesOnlyOnChange() {
		detect("keller", "PEOPLE");
		// Like the Duo 2V: a new message every 20 to 41 s while the person stays.
		for (int gap : new int[] { 20, 41, 20, 29, 23 }) {
			clock.advance(gap);
			pipeline.tick();
			detect("keller", "PEOPLE");
		}
		clock.advance(59);
		pipeline.tick();
		assertEquals("true", value("camera.keller_person"));
		clock.advance(1);
		pipeline.tick();
		assertEquals("false", value("camera.keller_person"));
		// One change to true, one back: the CCU is written only on a change of state.
		assertEquals(List.of("camera.keller_person=true CAMERA", "camera.keller_person=false CAMERA"), changes);
	}

	@Test
	void categoriesOfOneCameraHoldIndependently() {
		detect("keller", "PEOPLE");
		clock.advance(30);
		detect("keller", "VEHICLE");
		clock.advance(30);
		pipeline.tick();
		assertEquals("false", value("camera.keller_person"));
		assertEquals("true", value("camera.keller_vehicle"));
		clock.advance(30);
		pipeline.tick();
		assertEquals("false", value("camera.keller_vehicle"));
	}

	@Test
	void sharedVariableFallsBackOnlyWhenNoPairHoldsIt() {
		repository.save(new CameraSettings(List.of("keller", "terrasse"), repository.settings().types(),
				List.of(new CameraSettings.Assignment("keller", CameraCategory.PERSON, "camera.person_outside", 60),
						new CameraSettings.Assignment("terrasse", CameraCategory.PERSON, "camera.person_outside", 60)),
				true));
		detect("keller", "PEOPLE");
		clock.advance(40);
		detect("terrasse", "PEOPLE");
		clock.advance(20);
		pipeline.tick();
		assertEquals("true", value("camera.person_outside"), "terrasse still holds it");
		clock.advance(40);
		pipeline.tick();
		assertEquals("false", value("camera.person_outside"));
	}

	@Test
	void holdTimeComesFromTheAssignment() {
		repository.save(new CameraSettings(List.of("keller"), repository.settings().types(),
				List.of(new CameraSettings.Assignment("keller", CameraCategory.PERSON, "camera.keller_person", 90)),
				true));
		detect("keller", "PEOPLE");
		clock.advance(89);
		pipeline.tick();
		assertEquals("true", value("camera.keller_person"));
		clock.advance(1);
		pipeline.tick();
		assertEquals("false", value("camera.keller_person"));
	}

	@Test
	void removedAssignmentEndsAtOnce() {
		detect("keller", "PEOPLE");
		repository.save(new CameraSettings(List.of("keller"), repository.settings().types(), List.of(), true));
		assertEquals("false", value("camera.keller_person"));
		assertTrue(pipeline.active().isEmpty());
	}

	@Test
	void activeShowsWhenTheHoldEnds() {
		detect("keller", "PEOPLE");
		assertEquals(List.of(new CameraPipeline.ActiveHold("keller", CameraCategory.PERSON, "camera.keller_person",
				clock.instant().plus(Duration.ofSeconds(60)))), pipeline.active());
	}

	// --- several assignments of one camera and category --------------------------------------------

	private static CameraSettings.Assignment person(String variable, int hold, String counter, SwitchTime time) {
		return new CameraSettings.Assignment("keller", CameraCategory.PERSON, variable, hold, counter, time);
	}

	private void saveAssignments(CameraSettings.Assignment... assignments) {
		repository.save(new CameraSettings(List.of("keller"), repository.settings().types(), List.of(assignments),
				true));
	}

	@Test
	void oneDetectionSetsAllVariablesEachWithItsOwnHoldTime() {
		saveAssignments(person("camera.keller_person", 300, null, SwitchTime.ALWAYS),
				person("camera.person_outside", 120, null, SwitchTime.ALWAYS));
		detect("keller", "PEOPLE");
		assertEquals("true", value("camera.keller_person"));
		assertEquals("true", value("camera.person_outside"));
		assertEquals(2, pipeline.active().size());

		clock.advance(120);
		pipeline.tick();
		assertEquals("true", value("camera.keller_person"));
		assertEquals("false", value("camera.person_outside"));

		detect("keller", "PEOPLE");
		assertEquals("true", value("camera.person_outside"), "on again");
		clock.advance(299);
		pipeline.tick();
		assertEquals("true", value("camera.keller_person"), "extended by the second detection");
		clock.advance(1);
		pipeline.tick();
		assertEquals("false", value("camera.keller_person"));
	}

	@Test
	void theSwitchTimeCountsPerAssignment() {
		saveAssignments(person("camera.person_outside", 60, "camera.count", SwitchTime.DARK),
				person("camera.keller_person", 60, null, SwitchTime.ALWAYS));
		clock.now = Instant.parse("2026-12-22T11:00:00Z");
		detect("keller", "PEOPLE");
		assertEquals("true", value("camera.keller_person"));
		assertFalse("true".equals(value("camera.person_outside")), "daylight");
		assertFalse("1".equals(value("camera.count")), "not counted in daylight");

		clock.now = Instant.parse("2026-12-22T20:00:00Z");
		detect("keller", "PEOPLE");
		assertEquals("true", value("camera.person_outside"));
		assertEquals("1", value("camera.count"));
	}

	@Test
	void removingOneAssignmentLeavesTheOtherRunning() {
		CameraSettings.Assignment stays = person("camera.keller_person", 60, null, SwitchTime.ALWAYS);
		saveAssignments(stays, person("camera.person_outside", 60, null, SwitchTime.ALWAYS));
		detect("keller", "PEOPLE");
		saveAssignments(stays);
		assertEquals("true", value("camera.keller_person"));
		assertEquals("false", value("camera.person_outside"));
		assertEquals(List.of("camera.keller_person"),
				pipeline.active().stream().map(CameraPipeline.ActiveHold::variable).toList());
	}

	@Test
	void severalAssignmentsSurviveARestart() {
		saveAssignments(person("camera.keller_person", 300, null, SwitchTime.ALWAYS),
				person("camera.person_outside", 120, null, SwitchTime.DARK));
		assertEquals(repository.settings(), CameraRepository.open(dataDir, registry).settings());
	}

	@Test
	void sameVariableOrCounterTwiceForOneCameraAndCategoryIsRejected() {
		assertThrows(IllegalArgumentException.class,
				() -> saveAssignments(person("camera.keller_person", 60, null, SwitchTime.ALWAYS),
						person("camera.keller_person", 90, null, SwitchTime.DARK)));
		assertThrows(IllegalArgumentException.class,
				() -> saveAssignments(person("camera.keller_person", 60, "camera.count", SwitchTime.ALWAYS),
						person("camera.person_outside", 60, "camera.count", SwitchTime.ALWAYS)));
	}

	// --- counter -----------------------------------------------------------------------------------

	private void saveWithCounter() {
		repository.save(new CameraSettings(List.of("keller"), repository.settings().types(),
				List.of(new CameraSettings.Assignment("keller", CameraCategory.PERSON, "camera.keller_person", 60,
						"camera.count")),
				true));
	}

	@Test
	void counterCountsVisitsNotMessages() {
		saveWithCounter();
		detect("keller", "PEOPLE");
		for (int i = 0; i < 5; i++) {
			clock.advance(25);
			detect("keller", "PEOPLE");
		}
		assertEquals("1", value("camera.count"), "one visit, six messages");
		clock.advance(60);
		pipeline.tick();
		detect("keller", "PEOPLE");
		assertEquals("2", value("camera.count"));
	}

	@Test
	void counterIsNotResetAtStart() {
		saveWithCounter();
		registry.set("camera.count", "41", ChangeSource.ADMIN);
		pipeline.resetAll();
		detect("keller", "PEOPLE");
		assertEquals("42", value("camera.count"));
	}

	@Test
	void counterMustBeAWritableNumberVariable() {
		CameraSettings base = repository.settings();
		assertThrows(IllegalArgumentException.class, () -> repository.save(new CameraSettings(base.cameras(),
				base.types(), List.of(new CameraSettings.Assignment("keller", CameraCategory.PERSON,
						"camera.keller_person", 60, "camera.keller_vehicle")), true)));
		assertThrows(IllegalArgumentException.class, () -> repository.save(new CameraSettings(base.cameras(),
				base.types(), List.of(new CameraSettings.Assignment("keller", CameraCategory.PERSON,
						"camera.keller_person", 60, "camera.keller_person")), true)));
	}

	// --- switch time -------------------------------------------------------------------------------

	/** In Berlin on 2026-12-22 the sun rises about 08:15 and sets about 15:54 local time (UTC+1). */
	private void saveWithSwitchTime(SwitchTime time) {
		repository.save(new CameraSettings(List.of("keller"), repository.settings().types(),
				List.of(new CameraSettings.Assignment("keller", CameraCategory.PERSON, "camera.keller_person", 60,
						"camera.count", time)),
				true));
	}

	private boolean switchesAt(String utc) {
		clock.now = Instant.parse(utc);
		detect("keller", "PEOPLE");
		boolean on = "true".equals(value("camera.keller_person"));
		clock.advance(60);
		pipeline.tick();
		return on;
	}

	@Test
	void onlyInTheDarkSwitchesFromSunsetToSunrise() {
		saveWithSwitchTime(SwitchTime.DARK);
		assertTrue(switchesAt("2026-12-21T23:30:00Z"), "after midnight");
		assertTrue(switchesAt("2026-12-22T07:05:00Z"), "before sunrise");
		assertFalse(switchesAt("2026-12-22T07:25:00Z"), "after sunrise");
		assertFalse(switchesAt("2026-12-22T14:41:00Z"), "before sunset");
		assertTrue(switchesAt("2026-12-22T15:05:00Z"), "after sunset");
		assertEquals("3", value("camera.count"), "counts only what switches");
		assertEquals(5, pipeline.recentEvents().size(), "all are remembered");
	}

	@Test
	void onlyInDaylightIsTheOpposite() {
		saveWithSwitchTime(SwitchTime.DAYLIGHT);
		assertFalse(switchesAt("2026-12-22T07:05:00Z"));
		assertTrue(switchesAt("2026-12-22T07:25:00Z"));
		assertTrue(switchesAt("2026-12-22T14:41:00Z"));
		assertFalse(switchesAt("2026-12-22T15:05:00Z"));
	}

	@Test
	void aRunningHoldTimeIsNotExtendedOutsideTheSwitchTime() {
		saveWithSwitchTime(SwitchTime.DARK);
		Instant sunrise = SunTimesSource.calculated(Optional.of(new Location(52.52, 13.405)), BERLIN)
			.sunTimes(java.time.LocalDate.of(2026, 12, 22)).orElseThrow().sunrise().orElseThrow().toInstant();
		clock.now = sunrise.minusSeconds(10);
		detect("keller", "PEOPLE");
		clock.advance(30);
		detect("keller", "PEOPLE");
		assertEquals("true", value("camera.keller_person"), "the first hold time still runs");
		clock.advance(30);
		pipeline.tick();
		assertEquals("false", value("camera.keller_person"));
	}

	@Test
	void withoutLocationItSwitchesAtAnyTime() {
		saveWithSwitchTime(SwitchTime.DARK);
		pipeline = pipeline(Optional.empty());
		assertTrue(switchesAt("2026-12-22T11:00:00Z"));
	}

	@Test
	void switchTimeSurvivesARestartAndIsAlwaysInOldFiles() throws Exception {
		assertEquals(SwitchTime.ALWAYS, repository.settings().assignments().get(0).switchTime());
		assertFalse(java.nio.file.Files.readString(dataDir.resolve(CameraStore.FILE)).contains("switchTime"));
		assertEquals(SwitchTime.ALWAYS,
				CameraRepository.open(dataDir, registry).settings().assignments().get(0).switchTime());
		saveWithSwitchTime(SwitchTime.DARK);
		assertEquals(repository.settings(), CameraRepository.open(dataDir, registry).settings());
	}

	// --- catch-all row -------------------------------------------------------------------------------

	@Test
	void emptyTypeCatchesEveryTypeNotListed() {
		Map<String, CameraCategory> types = new LinkedHashMap<>(CameraSettings.defaults().types());
		types.put(CameraSettings.ANY_OTHER_TYPE, CameraCategory.PERSON);
		repository.save(new CameraSettings(List.of("keller"), types, repository.settings().assignments(), true));
		CameraSettings s = repository.settings();
		assertEquals(CameraCategory.PERSON, s.categoryOf("SOMETHING_NEW"));
		assertEquals(CameraCategory.PERSON, s.categoryOf(null));
		assertEquals(CameraCategory.FAHRZEUG, s.categoryOf("VEHICLE"), "listed rows win");
		assertEquals(CameraCategory.SONSTIGES, s.categoryOf("MD"), "motion is listed as SONSTIGES");
		assertEquals(CameraCategory.SONSTIGES, s.categoryOf("TEST"));

		detect("keller", "MD");
		assertTrue(changes.isEmpty(), "pure motion sets nothing");
		detect("keller", "SOMETHING_NEW");
		assertEquals("true", value("camera.keller_person"));
	}

	@Test
	void withoutMdRowMotionFallsUnderTheCatchAll() {
		Map<String, CameraCategory> types = new LinkedHashMap<>(CameraSettings.defaults().types());
		types.remove("MD");
		types.put(CameraSettings.ANY_OTHER_TYPE, CameraCategory.PERSON);
		repository.save(new CameraSettings(List.of("keller"), types, repository.settings().assignments(), true));
		detect("keller", "MD");
		assertEquals("true", value("camera.keller_person"));
	}

	@Test
	void catchAllSurvivesARestart() {
		Map<String, CameraCategory> types = new LinkedHashMap<>(CameraSettings.defaults().types());
		types.put(CameraSettings.ANY_OTHER_TYPE, CameraCategory.TIER);
		repository.save(new CameraSettings(List.of("keller"), types, List.of(), true));
		assertEquals(CameraCategory.TIER, CameraRepository.open(dataDir, registry).settings().categoryOf("X"));
	}

	// --- start and errors --------------------------------------------------------------------------

	@Test
	void resetAtStartTellsTheCcuEvenIfTheValueIsAlreadyFalse() {
		registry.set("camera.keller_vehicle", "true", ChangeSource.CCU);
		changes.clear();
		pipeline.resetAll();
		// keller_person was already false: still reported, so the CCU sync writes it again.
		assertEquals(List.of("camera.keller_person=false CAMERA", "camera.keller_vehicle=false CAMERA"), changes);
		assertEquals("false", value("camera.keller_vehicle"));
	}

	@Test
	void aFailingWriteDoesNotStopThePipeline() {
		registry.addChangeListener((v, source) -> {
			throw new IllegalStateException("CCU down");
		});
		detect("keller", "PEOPLE");
		assertEquals("true", value("camera.keller_person"));
		clock.advance(60);
		pipeline.tick();
		assertEquals("false", value("camera.keller_person"));
	}

	// --- settings ----------------------------------------------------------------------------------

	@Test
	void assignmentNeedsAWritableBooleanVariable() {
		CameraSettings base = repository.settings();
		assertThrows(IllegalArgumentException.class, () -> repository.save(new CameraSettings(base.cameras(),
				base.types(), List.of(new CameraSettings.Assignment("keller", CameraCategory.PERSON, "camera.count", 60)),
				true)));
		assertThrows(IllegalArgumentException.class, () -> repository.save(new CameraSettings(base.cameras(),
				base.types(), List.of(new CameraSettings.Assignment("keller", CameraCategory.PERSON, "nope", 60)),
				true)));
		assertThrows(IllegalArgumentException.class, () -> repository.save(new CameraSettings(base.cameras(),
				base.types(), List.of(new CameraSettings.Assignment("keller", CameraCategory.SONSTIGES,
						"camera.keller_person", 60)), true)));
		assertThrows(IllegalArgumentException.class, () -> repository.save(new CameraSettings(base.cameras(),
				base.types(), List.of(new CameraSettings.Assignment("keller", CameraCategory.PERSON,
						"camera.keller_person", 0)), true)));
		assertThrows(IllegalArgumentException.class, () -> repository.save(new CameraSettings(List.of("Keller"),
				base.types(), List.of(), true)));
	}

	@Test
	void settingsSurviveARestart() {
		CameraSettings reloaded = CameraRepository.open(dataDir, registry).settings();
		assertEquals(repository.settings(), reloaded);
		assertEquals(CameraCategory.TIER, reloaded.categoryOf("DOG_CAT"));
	}

	@Test
	void defaultsWithoutFile(@TempDir Path empty) {
		CameraSettings s = CameraRepository.open(empty, registry).settings();
		assertEquals(CameraCategory.PERSON, s.categoryOf("PEOPLE"));
		assertEquals(CameraCategory.FAHRZEUG, s.categoryOf("VEHICLE"));
		assertEquals(CameraCategory.SONSTIGES, s.categoryOf("DOG_CAT"));
		assertEquals(CameraCategory.SONSTIGES, s.categoryOf("MD"));
		assertTrue(s.rawLog());
		assertTrue(s.cameras().isEmpty());
	}

	// --- shared hold rule and blocked targets ------------------------------------------------------

	@Test
	void aTriggerHoldKeepsTheVariableOnAfterTheHoldTime() {
		detect("keller", "PEOPLE");
		registry.holds().hold("camera.keller_person", "trigger t");
		clock.advance(61);
		pipeline.tick();
		assertEquals("true", value("camera.keller_person"));
		assertFalse(registry.holds().release("camera.keller_person", "camera keller/PERSON"));
		assertTrue(registry.holds().release("camera.keller_person", "trigger t"));
	}

	@Test
	void resetAtStartLeavesHeldVariablesAlone() {
		registry.set("camera.keller_person", "true", ChangeSource.ADMIN);
		registry.holds().hold("camera.keller_person", "trigger t");
		pipeline.resetAll();
		assertEquals("true", value("camera.keller_person"));
		assertEquals("false", value("camera.keller_vehicle"));
	}

	@Test
	void theMainSwitchIsNeverACameraTarget() {
		registry.addCustom(VariableDefinition.custom(Variables.PRESENCE_SIMULATION, "Presence", VariableType.BOOLEAN,
				Visibility.PUBLIC, null));
		CameraSettings base = repository.settings();
		assertThrows(IllegalArgumentException.class, () -> repository.save(new CameraSettings(base.cameras(),
				base.types(), List.of(new CameraSettings.Assignment("keller", CameraCategory.PERSON,
						Variables.PRESENCE_SIMULATION, 60)), true)));
	}

	@Test
	void theCameraNeverEndsWhatAnotherSourceHolds() {
		registry.holds().hold("camera.keller_person", "presence detection");
		detect("keller", "PEOPLE");
		clock.advance(60);
		pipeline.tick();
		assertEquals("true", value("camera.keller_person"));
	}

}
