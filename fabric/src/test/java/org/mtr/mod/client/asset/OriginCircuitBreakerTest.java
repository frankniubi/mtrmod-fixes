package org.mtr.mod.client.asset;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;
import java.util.HashSet;
import java.util.Set;

public final class OriginCircuitBreakerTest {

	private static final String ORIGIN = "https://cdn.example:443";

	@Test
	public void opensAfterThreeFailuresAndAdmitsOnlyOneHalfOpenProbe() {
		final AtomicLong now = new AtomicLong(1_000);
		final OriginCircuitBreaker breaker = new OriginCircuitBreaker(now::get, () -> 1D);

		Assertions.assertEquals(36_000, tripAndReadRetry(breaker, now));
		Assertions.assertFalse(breaker.allow(ORIGIN));

		now.set(36_000);
		Assertions.assertTrue(breaker.allow(ORIGIN));
		Assertions.assertFalse(breaker.allow(ORIGIN));
		breaker.onSuccess(ORIGIN);
		Assertions.assertTrue(breaker.allow(ORIGIN));
	}

	@Test
	public void backoffDoublesAndIsCapped() {
		final AtomicLong now = new AtomicLong();
		final OriginCircuitBreaker breaker = new OriginCircuitBreaker(now::get, () -> 1D);

		Assertions.assertEquals(35_000, tripAndReadRetry(breaker, now));
		now.set(35_000);
		Assertions.assertTrue(breaker.allow(ORIGIN));
		breaker.onFailure(ORIGIN);
		Assertions.assertEquals(45_000, breaker.retryAtMillis(ORIGIN));

		now.set(45_000);
		Assertions.assertTrue(breaker.allow(ORIGIN));
		breaker.onFailure(ORIGIN);
		Assertions.assertEquals(65_000, breaker.retryAtMillis(ORIGIN));

		// Continue probing until the five-minute cap is reached.
		long expected = 65_000;
		for (int i = 0; i < 16; i++) {
			now.set(expected);
			Assertions.assertTrue(breaker.allow(ORIGIN));
			breaker.onFailure(ORIGIN);
			expected = breaker.retryAtMillis(ORIGIN);
		}
		Assertions.assertEquals(now.get() + OriginCircuitBreaker.MAX_BACKOFF_MILLIS, expected);
	}

	@Test
	public void jitterIsClampedToTwentyPercent() {
		final AtomicLong now = new AtomicLong();
		final OriginCircuitBreaker upper = new OriginCircuitBreaker(now::get, () -> 2D);
		Assertions.assertEquals(6_000, tripAndReadRetry(upper, now) - now.get());

		final AtomicLong lowerClock = new AtomicLong();
		final OriginCircuitBreaker lower = new OriginCircuitBreaker(lowerClock::get, () -> 0D);
		Assertions.assertEquals(4_000, tripAndReadRetry(lower, lowerClock) - lowerClock.get());
	}

	@Test
	public void notFoundDoesNotCreateFailureStreak() {
		final AtomicLong now = new AtomicLong();
		final OriginCircuitBreaker breaker = new OriginCircuitBreaker(now::get, () -> 1D);

		Assertions.assertTrue(breaker.allow(ORIGIN));
		breaker.onNotFound(ORIGIN);
		Assertions.assertEquals(0, breaker.failureStreak(ORIGIN));
		Assertions.assertTrue(breaker.allow(ORIGIN));
	}

	@Test
	public void revisionNoticeMakesAnOpenCircuitImmediatelyHalfOpen() {
		final AtomicLong now = new AtomicLong();
		final OriginCircuitBreaker breaker = new OriginCircuitBreaker(now::get, () -> 1D);
		tripAndReadRetry(breaker, now);
		Assertions.assertFalse(breaker.allow(ORIGIN));

		breaker.onRevisionNotice();
		Assertions.assertTrue(breaker.allow(ORIGIN));
		Assertions.assertFalse(breaker.allow(ORIGIN));
	}

	@Test
	public void abandonedHalfOpenProbeCanBeRetriedWithoutChangingBackoff() {
		final AtomicLong now = new AtomicLong();
		final OriginCircuitBreaker breaker = new OriginCircuitBreaker(now::get, () -> 1D);
		tripAndReadRetry(breaker, now);
		now.set(breaker.retryAtMillis(ORIGIN));
		Assertions.assertTrue(breaker.allow(ORIGIN));
		Assertions.assertFalse(breaker.allow(ORIGIN));

		breaker.onAbandoned(ORIGIN);

		Assertions.assertTrue(breaker.allow(ORIGIN));
		Assertions.assertEquals(35_000, breaker.retryAtMillis(ORIGIN), "abandonment must not extend or reset the scheduled backoff");
	}

	@Test
	public void failuresStayClosedUntilTheStreakSpansTheStallWindow() {
		final AtomicLong now = new AtomicLong();
		final OriginCircuitBreaker breaker = new OriginCircuitBreaker(now::get, () -> 1D);

		for (int i = 0; i < 20; i++) {
			Assertions.assertTrue(breaker.allow(ORIGIN));
			breaker.onFailure(ORIGIN);
		}
		now.set(OriginCircuitBreaker.STALL_MILLIS - 1);
		breaker.onFailure(ORIGIN);
		Assertions.assertTrue(breaker.allow(ORIGIN), "a burst of failures inside the stall window must not cut the origin off");

		now.set(OriginCircuitBreaker.STALL_MILLIS);
		breaker.onFailure(ORIGIN);
		Assertions.assertFalse(breaker.allow(ORIGIN));
	}

	@Test
	public void aSuccessRestartsTheStallWindow() {
		final AtomicLong now = new AtomicLong();
		final OriginCircuitBreaker breaker = new OriginCircuitBreaker(now::get, () -> 1D);

		breaker.onFailure(ORIGIN);
		breaker.onFailure(ORIGIN);
		now.set(20_000);
		breaker.onSuccess(ORIGIN);
		now.set(31_000);
		breaker.onFailure(ORIGIN);
		breaker.onFailure(ORIGIN);
		breaker.onFailure(ORIGIN);
		Assertions.assertTrue(breaker.allow(ORIGIN), "objects that keep arriving between failures mean the origin is still usable");

		now.set(31_000 + OriginCircuitBreaker.STALL_MILLIS);
		breaker.onFailure(ORIGIN);
		Assertions.assertFalse(breaker.allow(ORIGIN));
	}

	@Test
	public void resetClosesAnOpenCircuit() {
		final AtomicLong now = new AtomicLong();
		final OriginCircuitBreaker breaker = new OriginCircuitBreaker(now::get, () -> 1D);
		tripAndReadRetry(breaker, now);
		Assertions.assertFalse(breaker.allow(ORIGIN));

		breaker.reset();
		Assertions.assertTrue(breaker.allow(ORIGIN));
		Assertions.assertTrue(breaker.allow(ORIGIN), "a reset circuit is closed, not half-open");
		Assertions.assertEquals(0, breaker.failureStreak(ORIGIN));
	}

	@Test
	public void defaultJitterSpreadsOneHundredBackoffSamplesWithinTwentyPercent() {
		final Set<Long> delays = new HashSet<>();
		for (int index = 0; index < 100; index++) {
			final AtomicLong now = new AtomicLong();
			final OriginCircuitBreaker breaker = new OriginCircuitBreaker(now::get);
			final long retryAt = tripAndReadRetry(breaker, now);
			final long delay = retryAt - now.get();
			Assertions.assertTrue(delay >= 4_000 && delay <= 6_000, "delay must stay within +/-20%: " + delay);
			delays.add(delay);
		}
		Assertions.assertTrue(delays.size() > 1, "default jitter must not synchronize every breaker");
	}

	private static long tripAndReadRetry(OriginCircuitBreaker breaker, AtomicLong now) {
		for (int i = 0; i < 3; i++) {
			if (i == 2) now.addAndGet(OriginCircuitBreaker.STALL_MILLIS);
			Assertions.assertTrue(breaker.allow(ORIGIN));
			breaker.onFailure(ORIGIN);
		}
		return breaker.retryAtMillis(ORIGIN);
	}
}
