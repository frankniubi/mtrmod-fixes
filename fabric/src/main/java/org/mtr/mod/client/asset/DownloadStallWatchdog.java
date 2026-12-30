package org.mtr.mod.client.asset;

/**
 * Decides when a sync stops waiting and renders locally. A download that keeps
 * moving is never abandoned, however slow: route PNGs are a few KB each, so
 * byte throughput mostly measures request latency, not connection health.
 * After the grace period it gives up only when nothing has arrived at all, or
 * when in-flight transfers have produced neither a byte nor a finished object
 * for {@link #STALL_MILLIS}.
 *
 * <p>Stall time accrues only while an HTTP or packet transfer is in flight, so
 * local work between phases such as decoding the manifest or pruning the cache
 * never reads as a hung connection.</p>
 */
final class DownloadStallWatchdog {

	static final long STALL_MILLIS = 15_000;

	enum Verdict { WAIT, NO_PROGRESS, STALLED }

	private boolean started;
	private long startedMillis;
	private long startBytes;
	private long lastSampleMillis;
	private long lastBytes;
	private int lastCompletedObjects;
	private long stalledMillis;

	void start(long nowMillis, long receivedBytes) {
		started = true;
		startedMillis = nowMillis;
		startBytes = receivedBytes;
		lastSampleMillis = nowMillis;
		lastBytes = receivedBytes;
		lastCompletedObjects = 0;
		stalledMillis = 0;
	}

	void stop() {
		started = false;
	}

	void sample(long nowMillis, long receivedBytes, int completedObjects, boolean transferring) {
		if (!started) return;
		final long elapsedMillis = Math.max(0, nowMillis - lastSampleMillis);
		lastSampleMillis = Math.max(lastSampleMillis, nowMillis);
		if (receivedBytes != lastBytes || completedObjects != lastCompletedObjects) {
			lastBytes = receivedBytes;
			lastCompletedObjects = completedObjects;
			stalledMillis = 0;
		} else if (transferring) {
			stalledMillis += elapsedMillis;
		}
	}

	Verdict verdict(long nowMillis, long graceMillis) {
		if (!started || nowMillis - startedMillis < graceMillis) return Verdict.WAIT;
		if (lastBytes <= startBytes && lastCompletedObjects == 0) return Verdict.NO_PROGRESS;
		return stalledMillis >= STALL_MILLIS ? Verdict.STALLED : Verdict.WAIT;
	}
}
