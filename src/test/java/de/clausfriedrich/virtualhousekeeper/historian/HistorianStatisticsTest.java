package de.clausfriedrich.virtualhousekeeper.historian;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.triggers.Condition;
import de.clausfriedrich.virtualhousekeeper.triggers.TimePoint;
import de.clausfriedrich.virtualhousekeeper.triggers.Trigger;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerRepository;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;

class HistorianStatisticsTest {

	@TempDir
	Path dataDir;

	@Test
	void fetchesTheConditionsOfTheTriggersAndForgetsOldValues() {
		Instant[] now = { Instant.parse("2026-12-13T10:00:00Z") };
		Clock clock = new Clock() {
			@Override
			public ZoneOffset getZone() {
				return ZoneOffset.UTC;
			}

			@Override
			public Clock withZone(java.time.ZoneId zone) {
				return this;
			}

			@Override
			public Instant instant() {
				return now[0];
			}
		};
		VariableRegistry registry = VariableRegistry.open(dataDir, List.of(new VariableDefinition("light", "L",
				VariableType.BOOLEAN, null, true, Visibility.PUBLIC, "false", null)), clock);
		TriggerRepository triggers = TriggerRepository.open(dataDir, registry);
		TimePoint at = new TimePoint(TimePoint.Kind.TIME, LocalTime.of(18, 0), 0, 0);
		triggers.save(new Trigger("t", "T", true, false, false, EnumSet.allOf(DayOfWeek.class), "light", "true", "",
				at, at, null, Condition.parseLines("historian:32 min 24h < 5\nhistorian:40 mean 2h > 1\n"
						+ "historian:32 delta 1d < 10\nhistorian:41 delta 1d < 10")));
		List<String> calls = new ArrayList<>();
		boolean[] fail = { false };
		HistorianClient client = new HistorianClient() {
			@Override
			public Map<Long, Statistics> statistics(List<Long> ids, int hours) {
				calls.add(ids + "/" + hours);
				if (fail[0]) {
					throw new IllegalStateException("down");
				}
				return Map.of(ids.get(0), new Statistics(BigDecimal.ONE, BigDecimal.TEN, new BigDecimal("5")));
			}

			@Override
			public Map<Long, BigDecimal> counterDelta(List<Long> ids, int hours) {
				calls.add("delta " + ids + "/" + hours);
				if (fail[0]) {
					throw new IllegalStateException("down");
				}
				return Map.of(32L, new BigDecimal("0.9"));
			}

			@Override
			public void close() {
			}
		};
		HistorianStatistics s = new HistorianStatistics(client, triggers, clock);
		s.refresh();
		assertEquals(List.of("[40]/2", "[32]/24", "delta [32, 41]/24"), calls);
		assertEquals(Optional.of(new BigDecimal("0.9")), s.statistic(32, Condition.Statistic.DELTA, 24));
		assertEquals(Optional.empty(), s.statistic(41, Condition.Statistic.DELTA, 24));
		assertEquals(Optional.of(BigDecimal.ONE), s.statistic(32, Condition.Statistic.MIN, 24));
		assertEquals(Optional.of(new BigDecimal("5")), s.statistic(40, Condition.Statistic.MEAN, 2));
		assertEquals(Optional.empty(), s.statistic(32, Condition.Statistic.MIN, 12));

		fail[0] = true;
		now[0] = now[0].plusSeconds(31 * 60);
		s.refresh();
		assertEquals(Optional.empty(), s.statistic(32, Condition.Statistic.MIN, 24));
		assertEquals("down", s.status().error());
		assertNotNull(s.status().lastError());
		assertTrue(s.status().enabled());
	}

}
