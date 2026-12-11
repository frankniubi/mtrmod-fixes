package org.mtr.mod.client.asset;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mtr.mod.route.RouteAssetHash;
import org.mtr.mod.route.RouteAssetHello;
import org.mtr.mod.route.RouteAssetProtocol;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public final class ClientRouteAssetEnablePromptTest {

	private static final String FINGERPRINT = RouteAssetHash.sha256("test-fingerprint".getBytes(StandardCharsets.UTF_8));

	@Test
	public void promptsOnceOnMtrMultiplayerServerWhenDisabledAndAppliesImmediately(@TempDir Path tempDir) {
		final AtomicLong clock = new AtomicLong(1_000L);
		final AtomicBoolean enabled = new AtomicBoolean(false);
		final AtomicInteger resolution = new AtomicInteger(2);
		final List<RouteAssetHello> hellos = new ArrayList<>();
		final List<ClientRouteAssetManager.EnablePromptContext> prompts = new ArrayList<>();
		final AtomicBoolean canOpenScreen = new AtomicBoolean(true);

		final ClientRouteAssetManager manager = newManager(tempDir, clock, enabled, resolution, hellos, prompts, canOpenScreen);
		manager.onJoin("sha-mc.mcbar.cc:25566");

		// No MTR server packet yet (could be a vanilla server): must not prompt
		manager.tick(1_100L);
		Assertions.assertTrue(prompts.isEmpty());
		Assertions.assertTrue(hellos.isEmpty());
		Assertions.assertEquals(ClientRouteAssetSession.State.DISABLED, manager.getState());

		// MTR server packet arrives -> prompt opens once
		manager.onMtrServerPacketReceived();
		manager.tick(1_200L);
		Assertions.assertEquals(1, prompts.size());
		Assertions.assertEquals("sha-mc.mcbar.cc:25566", prompts.get(0).getServerAddress());
		Assertions.assertTrue(prompts.get(0).isFeatureDisabled());
		Assertions.assertFalse(prompts.get(0).isResolutionTooHigh());

		// Subsequent ticks on the same connection do not re-prompt
		manager.tick(1_300L);
		Assertions.assertEquals(1, prompts.size());

		// User accepts prompt: enable + apply immediately without rejoining
		enabled.set(true);
		manager.onServerSettingsChanged();
		Assertions.assertEquals(ClientRouteAssetSession.State.NEGOTIATING, manager.getState());
		Assertions.assertEquals(1, hellos.size());

		// Disconnect and rejoin with feature disabled again -> prompts again on the new connection
		manager.onDisconnect();
		enabled.set(false);
		manager.onJoin("sha-mc.mcbar.cc:25566");
		manager.onMtrServerPacketReceived();
		manager.tick(2_000L);
		Assertions.assertEquals(2, prompts.size());
	}

	@Test
	public void promptsWhenResolutionExceedsThreeAndAdjustsOnAccept(@TempDir Path tempDir) {
		final AtomicLong clock = new AtomicLong(1_000L);
		final AtomicBoolean enabled = new AtomicBoolean(true);
		final AtomicInteger resolution = new AtomicInteger(5);
		final List<RouteAssetHello> hellos = new ArrayList<>();
		final List<ClientRouteAssetManager.EnablePromptContext> prompts = new ArrayList<>();
		final AtomicBoolean canOpenScreen = new AtomicBoolean(false);

		final ClientRouteAssetManager manager = newManager(tempDir, clock, enabled, resolution, hellos, prompts, canOpenScreen);
		manager.onJoin("sha-mc.mcbar.cc:25566");
		manager.onMtrServerPacketReceived();

		// Another screen is open -> wait until clear
		manager.tick(1_100L);
		Assertions.assertTrue(prompts.isEmpty());

		canOpenScreen.set(true);
		manager.tick(1_200L);
		Assertions.assertEquals(1, prompts.size());
		Assertions.assertFalse(prompts.get(0).isFeatureDisabled());
		Assertions.assertTrue(prompts.get(0).isResolutionTooHigh());
		Assertions.assertEquals(5, prompts.get(0).getCurrentResolution());

		resolution.set(3);
		manager.onServerSettingsChanged();
		Assertions.assertEquals(ClientRouteAssetSession.State.NEGOTIATING, manager.getState());
		Assertions.assertEquals(1, hellos.size());
	}

	@Test
	public void neverPromptsInSingleplayerOrWhenAlreadyActive(@TempDir Path tempDir) {
		final AtomicLong clock = new AtomicLong(1_000L);
		final AtomicBoolean enabled = new AtomicBoolean(false);
		final AtomicInteger resolution = new AtomicInteger(2);
		final List<RouteAssetHello> hellos = new ArrayList<>();
		final List<ClientRouteAssetManager.EnablePromptContext> prompts = new ArrayList<>();
		final AtomicBoolean canOpenScreen = new AtomicBoolean(true);

		final ClientRouteAssetManager manager = newManager(tempDir, clock, enabled, resolution, hellos, prompts, canOpenScreen);

		// Singleplayer (empty address)
		manager.onJoin("");
		manager.onMtrServerPacketReceived();
		manager.tick(1_100L);
		Assertions.assertTrue(prompts.isEmpty());

		// Multiplayer with server-side route textures already enabled and resolution <= 3
		manager.onDisconnect();
		enabled.set(true);
		resolution.set(2);
		manager.onJoin("sha-mc.mcbar.cc:25566");
		manager.onMtrServerPacketReceived();
		manager.tick(1_500L);
		Assertions.assertTrue(prompts.isEmpty());
		Assertions.assertEquals(1, hellos.size());
	}

	private static ClientRouteAssetManager newManager(
			Path tempDir,
			AtomicLong clock,
			AtomicBoolean enabled,
			AtomicInteger resolution,
			List<RouteAssetHello> hellos,
			List<ClientRouteAssetManager.EnablePromptContext> prompts,
			AtomicBoolean canOpenScreen
	) {
		final ClientRouteAssetManager manager = ClientRouteAssetManager.createResilient(
				() -> new ClientRouteAssetDiskCache(tempDir.resolve("cache"), RouteAssetProtocol.RENDERER_VERSION),
				() -> FINGERPRINT,
				clock::get,
				(fingerprint, server) -> new ClientRouteAssetManager.Settings(
						enabled.get(),
						resolution.get(),
						"NORMAL",
						fingerprint,
						RouteAssetProtocol.MAX_REVISION_DOWNLOAD_BYTES
				),
				hellos::add,
				request -> { },
				() -> { },
				Runnable::run,
				Runnable::run,
				Runnable::run
		);
		manager.installEnablePromptController(new ClientRouteAssetManager.EnablePromptController() {
			@Override
			public boolean canOpen() {
				return canOpenScreen.get();
			}

			@Override
			public void open(ClientRouteAssetManager.EnablePromptContext context) {
				prompts.add(context);
			}
		});
		return manager;
	}
}
