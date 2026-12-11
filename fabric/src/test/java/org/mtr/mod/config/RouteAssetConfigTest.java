package org.mtr.mod.config;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mtr.core.serializer.JsonReader;
import org.mtr.libraries.com.google.gson.JsonObject;
import org.mtr.mod.route.RouteAssetServerManager;

public final class RouteAssetConfigTest {

	@Test
	public void defaultsEnableBoundedRouteAssets() {
		final Server server = new Server(new JsonReader(new JsonObject()));
		final Client client = new Client(new JsonReader(new JsonObject()));
		Assertions.assertTrue(server.getRouteTextureAssetsEnabled());
		Assertions.assertEquals("", server.getRouteTexturePublicBaseUrl());
		Assertions.assertEquals("route-textures", server.getRouteTextureOutputDirectory());
		Assertions.assertEquals(RouteAssetServerManager.recommendedGenerationThreads(), server.getRouteTextureGenerationThreads());
		Assertions.assertEquals(55, server.getRouteTextureGenerationMaxTickMillis());
		Assertions.assertEquals(8, server.getRouteTextureRetainedRevisions());
		Assertions.assertEquals(3, server.getRouteTextureStaleAssetDays());
		Assertions.assertTrue(client.getServerRouteTexturesEnabled());
		Assertions.assertEquals(512, client.getRouteTextureCacheMiB());
		Assertions.assertEquals(3, client.getRouteTextureCacheExpiryDays());
		Assertions.assertEquals(30, client.getRouteTextureStartupTimeoutSeconds());
		Assertions.assertEquals(4, client.getRouteTextureDownloadConcurrency());
	}

	@Test
	public void perServerRouteTextureSettingsResolveAndRoundTrip() {
		final Client client = new Client(new JsonReader(new JsonObject()));
		client.upsertRouteTextureServerSetting("Play.FrankRail.CN:25565", "https://cdn.frankrail.cn/assets", RouteTextureProxyMode.SYSTEM_IE, "");
		client.upsertRouteTextureServerSetting("other.example.com", "http://10.0.0.5:8888/mtr/", RouteTextureProxyMode.ALLOW_HTTP_PROXY, "127.0.0.1:7890");

		Assertions.assertEquals("https://cdn.frankrail.cn/assets", client.getEffectiveRouteTexturePublicBaseUrlOverride("play.frankrail.cn"));
		Assertions.assertEquals(RouteTextureProxyMode.SYSTEM_IE, client.getEffectiveRouteTextureProxyMode("play.frankrail.cn:25565"));
		Assertions.assertEquals("http://10.0.0.5:8888/mtr/", client.getEffectiveRouteTexturePublicBaseUrlOverride("other.example.com:25565"));
		Assertions.assertEquals(RouteTextureProxyMode.ALLOW_HTTP_PROXY, client.getEffectiveRouteTextureProxyMode("other.example.com:25565"));
		Assertions.assertEquals("127.0.0.1:7890", client.getEffectiveRouteTextureProxyAddress("other.example.com"));
		Assertions.assertEquals(RouteTextureProxyMode.DIRECT, client.getEffectiveRouteTextureProxyMode("unconfigured.example.com"));

		final JsonObject serialized = org.mtr.core.tool.Utilities.getJsonObjectFromData(client);
		final Client reloaded = new Client(new JsonReader(serialized));
		Assertions.assertEquals(2, reloaded.getRouteTextureServerSettings().size());
		Assertions.assertEquals(RouteTextureProxyMode.SYSTEM_IE, reloaded.getEffectiveRouteTextureProxyMode("play.frankrail.cn"));
		Assertions.assertEquals("127.0.0.1:7890", reloaded.getEffectiveRouteTextureProxyAddress("other.example.com:25565"));
	}

	@Test
	public void unsafeNumericValuesAreClamped() {
		final JsonObject serverJson = new JsonObject();
		serverJson.addProperty("routeTextureGenerationThreads", 99);
		serverJson.addProperty("routeTextureGenerationMaxTickMillis", 30);
		serverJson.addProperty("routeTextureRetainedRevisions", 0);
		serverJson.addProperty("routeTextureStaleAssetDays", -1);
		final Server server = new Server(new JsonReader(serverJson));
		Assertions.assertEquals(RouteAssetServerManager.MAX_GENERATION_THREADS, server.getRouteTextureGenerationThreads());
		Assertions.assertEquals(51, server.getRouteTextureGenerationMaxTickMillis());
		Assertions.assertTrue(server.isRouteTextureGenerationMaxTickMillisBelowStageOne());
		Assertions.assertEquals(30, server.getRouteTextureGenerationMaxTickMillisConfigured());
		Assertions.assertEquals(1, server.getRouteTextureRetainedRevisions());
		Assertions.assertEquals(0, server.getRouteTextureStaleAssetDays());

		final JsonObject disabledGateJson = new JsonObject();
		disabledGateJson.addProperty("routeTextureGenerationMaxTickMillis", -1);
		Assertions.assertEquals(0, new Server(new JsonReader(disabledGateJson)).getRouteTextureGenerationMaxTickMillis());
		final JsonObject cappedGateJson = new JsonObject();
		cappedGateJson.addProperty("routeTextureGenerationMaxTickMillis", 5_000);
		Assertions.assertEquals(1_000, new Server(new JsonReader(cappedGateJson)).getRouteTextureGenerationMaxTickMillis());
		final JsonObject oversizedJson = new JsonObject();
		oversizedJson.addProperty("routeTextureGenerationThreads", 3_000_000_000L);
		oversizedJson.addProperty("routeTextureGenerationMaxTickMillis", 3_000_000_000L);
		final Server oversized = new Server(new JsonReader(oversizedJson));
		Assertions.assertEquals(RouteAssetServerManager.MAX_GENERATION_THREADS, oversized.getRouteTextureGenerationThreads());
		Assertions.assertEquals(1_000, oversized.getRouteTextureGenerationMaxTickMillis());

		final JsonObject clientJson = new JsonObject();
		clientJson.addProperty("routeTextureCacheMiB", 1);
		clientJson.addProperty("routeTextureCacheExpiryDays", 0);
		clientJson.addProperty("routeTextureStartupTimeoutSeconds", 99);
		clientJson.addProperty("routeTextureDownloadConcurrency", 0);
		final Client client = new Client(new JsonReader(clientJson));
		Assertions.assertEquals(256, client.getRouteTextureCacheMiB());
		Assertions.assertEquals(1, client.getRouteTextureCacheExpiryDays());
		Assertions.assertEquals(30, client.getRouteTextureStartupTimeoutSeconds());
		Assertions.assertEquals(1, client.getRouteTextureDownloadConcurrency());
	}

	@Test
	public void blankOutputDirectoryUsesDefaultAndPublicUrlIsTrimmed() {
		final JsonObject serverJson = new JsonObject();
		serverJson.addProperty("routeTextureOutputDirectory", "   ");
		serverJson.addProperty("routeTexturePublicBaseUrl", "  https://cdn.example.test/assets  ");
		final Server server = new Server(new JsonReader(serverJson));
		Assertions.assertEquals("route-textures", server.getRouteTextureOutputDirectory());
		Assertions.assertEquals("https://cdn.example.test/assets", server.getRouteTexturePublicBaseUrl());
	}

	@Test
	public void disabledServerSettingPreservesValuesWithoutActivatingOverride() {
		final Client client = new Client(new JsonReader(new JsonObject()));
		client.upsertRouteTextureServerSetting("play.example.com:25566", false, "https://mirror.example.com/rt", RouteTextureProxyMode.SYSTEM_IE, "127.0.0.1:2080");

		Assertions.assertEquals(1, client.getRouteTextureServerSettings().size());
		Assertions.assertFalse(client.getRouteTextureServerSettings().get(0).getEnabled());
		Assertions.assertEquals("https://mirror.example.com/rt", client.getRouteTextureServerSettings().get(0).getPublicBaseUrlOverride());
		Assertions.assertNull(client.findRouteTextureServerSetting("play.example.com:25566"));
		Assertions.assertEquals("", client.getEffectiveRouteTexturePublicBaseUrlOverride("play.example.com:25566"));
		Assertions.assertEquals(RouteTextureProxyMode.DIRECT, client.getEffectiveRouteTextureProxyMode("play.example.com:25566"));

		client.upsertRouteTextureServerSetting("play.example.com:25566", true, "https://mirror.example.com/rt", RouteTextureProxyMode.SYSTEM_IE, "127.0.0.1:2080");
		Assertions.assertNotNull(client.findRouteTextureServerSetting("play.example.com:25566"));
		Assertions.assertEquals("https://mirror.example.com/rt", client.getEffectiveRouteTexturePublicBaseUrlOverride("play.example.com:25566"));
		Assertions.assertEquals(RouteTextureProxyMode.SYSTEM_IE, client.getEffectiveRouteTextureProxyMode("play.example.com:25566"));
	}
}
