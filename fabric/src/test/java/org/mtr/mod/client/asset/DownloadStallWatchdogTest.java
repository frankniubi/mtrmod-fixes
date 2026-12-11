package org.mtr.mod.client.asset;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public final class DownloadStallWatchdogTest {

	private static final long GRACE = 30_000;

	@Test
	public void givesUpAfterTheGracePeriodWhenNothingArrived() {
		final DownloadStallWatchdog watchdog = new DownloadStallWatchdog();
		watchdog.start(1_000, 500);
		watchdog.sample(30_999, 500, 0, true);
		Assertions.assertEquals(DownloadStallWatchdog.Verdict.WAIT, watchdog.verdict(30_999, GRACE));
		watchdog.sample(31_000, 500, 0, true);
		Assertions.assertEquals(DownloadStallWatchdog.Verdict.NO_PROGRESS, watchdog.verdict(31_000, GRACE));
	}

	@Test
	public void aSlowTrickleOfSmallObjectsIsNeverAbandoned() {
		final DownloadStallWatchdog watchdog = new DownloadStallWatchdog();
		watchdog.start(0, 0);
		long bytes = 0;
		int objects = 0;
		// One 3 KB PNG every two seconds for ten minutes: ~1.5 KB/s, far below any byte-rate floor
		for (long now = 2_000; now <= 600_000; now += 2_000) {
			watchdog.sample(now - 1_000, bytes, objects, true);
			bytes += 3_000;
			objects++;
			watchdog.sample(now, bytes, objects, true);
			Assertions.assertEquals(DownloadStallWatchdog.Verdict.WAIT, watchdog.verdict(now, GRACE), "at " + now);
		}
	}

	@Test
	public void aHungTransferIsAbandonedAfterTheStallWindow() {
		final DownloadStallWatchdog watchdog = new DownloadStallWatchdog();
		watchdog.start(0, 0);
		watchdog.sample(5_000, 40_000, 0, true);
		for (long now = 5_050; now < 5_000 + DownloadStallWatchdog.STALL_MILLIS; now += 50) {
			watchdog.sample(now, 40_000, 0, true);
			Assertions.assertEquals(DownloadStallWatchdog.Verdict.WAIT, watchdog.verdict(Math.max(now, GRACE), GRACE));
		}
		watchdog.sample(5_000 + DownloadStallWatchdog.STALL_MILLIS, 40_000, 0, true);
		Assertions.assertEquals(DownloadStallWatchdog.Verdict.WAIT, watchdog.verdict(5_000 + DownloadStallWatchdog.STALL_MILLIS, GRACE), "still inside the grace period");
		watchdog.sample(GRACE, 40_000, 0, true);
		Assertions.assertEquals(DownloadStallWatchdog.Verdict.STALLED, watchdog.verdict(GRACE, GRACE));
	}

	@Test
	public void localWorkBetweenPhasesIsNotAStall() {
		final DownloadStallWatchdog watchdog = new DownloadStallWatchdog();
		watchdog.start(0, 0);
		watchdog.sample(10_000, 35_000_000, 0, true);
		// Decoding the manifest and pruning the cache with no transfer in flight
		for (long now = 10_050; now <= 70_000; now += 50) watchdog.sample(now, 35_000_000, 0, false);
		Assertions.assertEquals(DownloadStallWatchdog.Verdict.WAIT, watchdog.verdict(70_000, GRACE));
	}

	@Test
	public void aCompletedObjectCountsAsProgressEvenWithoutNewBytes() {
		final DownloadStallWatchdog watchdog = new DownloadStallWatchdog();
		watchdog.start(0, 0);
		watchdog.sample(1_000, 10, 0, true);
		watchdog.sample(1_000 + DownloadStallWatchdog.STALL_MILLIS - 1, 10, 0, true);
		watchdog.sample(1_000 + DownloadStallWatchdog.STALL_MILLIS, 10, 1, true);
		watchdog.sample(GRACE, 10, 1, true);
		Assertions.assertEquals(DownloadStallWatchdog.Verdict.WAIT, watchdog.verdict(GRACE, GRACE));
	}

	@Test
	public void stoppedWatchdogNeverGivesUp() {
		final DownloadStallWatchdog watchdog = new DownloadStallWatchdog();
		watchdog.start(0, 0);
		watchdog.stop();
		watchdog.sample(100_000, 0, 0, true);
		Assertions.assertEquals(DownloadStallWatchdog.Verdict.WAIT, watchdog.verdict(100_000, GRACE));
	}
}
