package de.clausfriedrich.virtualhousekeeper.climate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import de.clausfriedrich.virtualhousekeeper.triggers.Condition;

class ClimateServiceTest {

	private Instant now = Instant.parse("2026-12-27T10:00:00Z");

	private final Clock clock = new Clock() {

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

	};

	private int calls;

	private SensiboException failure;

	private List<AirConditioner> devices = List.of(device("Wohnzimmer", true), device("Büro", false),
			device("Bad", true), device("bad", true));

	private final ClimateService service = new ClimateService(() -> {
		calls++;
		if (failure != null) {
			throw failure;
		}
		return devices;
	}, clock);

	private static AirConditioner device(String name, boolean online) {
		return new AirConditioner(name, name, online, true, "cool", new BigDecimal("22"), "C", "auto",
				new BigDecimal("24.5"), new BigDecimal("48"));
	}

	private void after(Duration d) {
		now = now.plus(d);
		service.tick();
	}

	@Test
	void givesTheValuesOfARoom() {
		assertEquals(Optional.empty(), service.on("Wohnzimmer"), "not read yet");
		service.tick();
		assertEquals(Optional.of(new BigDecimal("24.5")), service.number("wohnzimmer", Condition.Climate.TEMP));
		assertEquals(Optional.of(new BigDecimal("48")), service.number("Wohnzimmer", Condition.Climate.HUMIDITY));
		assertEquals(Optional.of(true), service.on("Wohnzimmer"));
		assertEquals(Optional.empty(), service.on("Büro"), "offline");
		assertEquals(Optional.empty(), service.on("Bad"), "two devices with this name");
		assertEquals(Optional.empty(), service.on("Keller"), "no such room");
	}

	@Test
	void readsEveryFiveMinutesAndForgetsOldValues() {
		service.tick();
		after(Duration.ofMinutes(4));
		assertEquals(1, calls);
		failure = new SensiboException("HTTP 500");
		after(Duration.ofMinutes(1));
		assertEquals(2, calls);
		assertEquals("HTTP 500", service.status().error());
		assertTrue(service.on("Wohnzimmer").isPresent(), "the last state still counts");
		after(Duration.ofMinutes(12));
		assertTrue(service.on("Wohnzimmer").isEmpty());
		assertTrue(service.status().devices().isEmpty());
		failure = null;
		after(Duration.ofMinutes(5));
		assertTrue(service.on("Wohnzimmer").isPresent());
		assertEquals(null, service.status().error());
	}

	@Test
	void waitsAsLongAsSensiboAsks() {
		failure = new SensiboException("too many requests (HTTP 429)", Duration.ofMinutes(20), null);
		service.tick();
		after(Duration.ofMinutes(19));
		assertEquals(1, calls);
		after(Duration.ofMinutes(1));
		assertEquals(2, calls);
	}

	@Test
	void withoutSensiboNothingIsRead() {
		ClimateService off = new ClimateService(null, clock);
		off.start();
		off.tick();
		assertFalse(off.status().configured());
		assertEquals(Optional.empty(), off.on("Wohnzimmer"));
		off.close();
	}

}
