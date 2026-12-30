package org.mtr.mod.resource;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

public final class CachedResourceTest {

	@Test
	public void invalidateClearsValueAndForcesRebuildOnNextFetch() {
		final AtomicInteger builds = new AtomicInteger();
		final CachedResource<String> cache = new CachedResource<>(() -> "v" + builds.incrementAndGet(), 60000);

		CachedResource.tick();
		Assertions.assertEquals("v1", cache.getData(false));
		Assertions.assertEquals(1, builds.get());

		// Cached value is reused while valid
		Assertions.assertEquals("v1", cache.getData(false));
		Assertions.assertEquals(1, builds.get());

		// After invalidation, data is cleared and waits for canFetchCache or force
		cache.invalidate();
		Assertions.assertNull(cache.getData(false));
		Assertions.assertEquals(1, builds.get());

		// Once tick opens the gate, a fresh instance is built
		CachedResource.tick();
		Assertions.assertEquals("v2", cache.getData(false));
		Assertions.assertEquals(2, builds.get());

		// Forced fetch after invalidate rebuilds immediately even with canFetchCache=false
		cache.invalidate();
		Assertions.assertEquals("v3", cache.getData(true));
		Assertions.assertEquals(3, builds.get());
	}

	@Test
	public void expiredValueIsNeverReturnedWhenFetchGateClosed() throws InterruptedException {
		final AtomicInteger builds = new AtomicInteger();
		final CachedResource<String> cache = new CachedResource<>(() -> "v" + builds.incrementAndGet(), 20);
		final CachedResource<String> gateConsumer = new CachedResource<>(() -> "other", 60000);

		CachedResource.tick();
		Assertions.assertEquals("v1", cache.getData(false));
		Assertions.assertEquals(1, builds.get());

		// Wait until cache expires WITHOUT calling CachedResource.tick() (simulates JCM 2.3+ untracking it).
		Thread.sleep(40);

		// Close global canFetchCache gate via another resource so cache.getData(false) cannot rebuild yet.
		CachedResource.tick();
		// Re-populate with an expired timestamp via a second short-lived resource after closing the gate.
		final AtomicInteger shortBuilds = new AtomicInteger();
		final CachedResource<String> shortCache = new CachedResource<>(() -> "s" + shortBuilds.incrementAndGet(), 20);
		Assertions.assertEquals("s1", shortCache.getData(false)); // consumes canFetchCache -> false
		Assertions.assertEquals(1, shortBuilds.get());

		// Now let shortCache expire while canFetchCache remains false (no tick() called).
		Thread.sleep(40);
		Assertions.assertNull(shortCache.getData(false), "Expired value must never be returned when fetch gate is closed");
		Assertions.assertEquals(1, shortBuilds.get());

		// Next tick opens the gate and rebuilds cleanly.
		CachedResource.tick();
		Assertions.assertEquals("s2", shortCache.getData(false));
		Assertions.assertEquals(2, shortBuilds.get());

		// Also verify gateConsumer works and does not interfere.
		Assertions.assertEquals("other", gateConsumer.getData(true));
	}

	@Test
	public void nullBuildResultDoesNotExtendExpiry() {
		final AtomicInteger attempts = new AtomicInteger();
		final CachedResource<String> cache = new CachedResource<>(() -> attempts.incrementAndGet() == 1 ? null : "ready", 60000);

		CachedResource.tick();
		Assertions.assertNull(cache.getData(false));
		Assertions.assertEquals(1, attempts.get());

		// Still null while gate is closed
		Assertions.assertNull(cache.getData(false));
		Assertions.assertEquals(1, attempts.get());

		// Next tick immediately retries and succeeds
		CachedResource.tick();
		Assertions.assertEquals("ready", cache.getData(false));
		Assertions.assertEquals(2, attempts.get());
	}
}
