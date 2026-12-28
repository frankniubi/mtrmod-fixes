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
}
