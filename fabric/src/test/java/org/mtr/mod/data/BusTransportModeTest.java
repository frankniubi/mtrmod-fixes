package org.mtr.mod.data;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mtr.core.data.*;
import org.mtr.core.serializer.JsonReader;
import org.mtr.core.serializer.JsonWriter;
import org.mtr.core.tool.Angle;
import org.mtr.core.tool.EnumHelper;
import org.mtr.core.tool.Utilities;
import org.mtr.libraries.com.google.gson.JsonArray;
import org.mtr.libraries.com.google.gson.JsonObject;
import org.mtr.libraries.com.google.gson.JsonParser;
import org.mtr.libraries.it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.mtr.libraries.it.unimi.dsi.fastutil.objects.ObjectArraySet;
import org.mtr.mod.client.MinecraftClientData;
import org.mtr.mod.client.Oscillation;
import org.mtr.mod.packet.PacketUpdateLastRailStyles;
import org.mtr.mod.resource.VehicleResource;
import org.mtr.mod.screen.DashboardListItem;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;

public final class BusTransportModeTest {

	private static final Set<String> REQUIRED_TRANSLATIONS = Set.of(
			"block.mtr.bus_node",
			"item.mtr.bus_dashboard",
			"gui.mtr.route_type_bus_normal",
			"gui.mtr.route_type_bus_light_rail",
			"gui.mtr.route_type_bus_high_speed",
			"gui.mtr.last_bus_station",
			"gui.mtr.last_bus_station_cjk",
			"gui.mtr.next_route_bus_announcement",
			"gui.mtr.next_route_bus_announcement_cjk"
	);

	@Test
	public void busEnumPropertiesOrdinalsAndRouteTypeKeysMatchOfficialTsc() {
		Assertions.assertEquals(0, TransportMode.TRAIN.ordinal());
		Assertions.assertEquals(1, TransportMode.BOAT.ordinal());
		Assertions.assertEquals(2, TransportMode.CABLE_CAR.ordinal());
		Assertions.assertEquals(3, TransportMode.AIRPLANE.ordinal());
		Assertions.assertEquals(4, TransportMode.BUS.ordinal());
		Assertions.assertEquals(5, TransportMode.values().length);

		Assertions.assertEquals(1, TransportMode.BUS.maxLength);
		Assertions.assertFalse(TransportMode.BUS.continuousMovement);
		Assertions.assertTrue(TransportMode.BUS.hasPitchAscending);
		Assertions.assertTrue(TransportMode.BUS.hasPitchDescending);
		Assertions.assertTrue(TransportMode.BUS.hasRouteTypeVariation);
		Assertions.assertEquals(8, TransportMode.BUS.stoppingSpace);
		Assertions.assertEquals(20L, TransportMode.BUS.defaultSpeedKilometersPerHour);
		Assertions.assertEquals(TransportMode.BUS, EnumHelper.valueOf(TransportMode.TRAIN, "BUS"));
		Assertions.assertEquals(TransportMode.BUS, TrainType.getTransportMode("bus_11_2"));

		final ClientData data = new ClientData();
		final Route route = new Route(TransportMode.BUS, data);
		route.setName("Bus 101");

		route.setRouteType(RouteType.NORMAL);
		Assertions.assertEquals("bus_normal", route.getRouteTypeKey());
		Assertions.assertEquals(3L, Utilities.getJsonObjectFromData(route.getOBARouteElement()).get("type").getAsLong());

		route.setRouteType(RouteType.LIGHT_RAIL);
		Assertions.assertEquals("bus_light_rail", route.getRouteTypeKey());
		Assertions.assertEquals(3L, Utilities.getJsonObjectFromData(route.getOBARouteElement()).get("type").getAsLong());

		route.setRouteType(RouteType.HIGH_SPEED);
		Assertions.assertEquals("bus_high_speed", route.getRouteTypeKey());
		Assertions.assertEquals(3L, Utilities.getJsonObjectFromData(route.getOBARouteElement()).get("type").getAsLong());
	}

	@Test
	public void busDashboardFiltersRoutesDepotsPlatformsAndSidingsIndependently() {
		final ClientData data = new ClientData();

		final Station station = new Station(data);
		station.setName("Central");
		station.setCorners(new Position(-50, 0, -50), new Position(50, 128, 50));

		final Platform busPlatform = new Platform(new Position(0, 64, 0), new Position(12, 64, 0), TransportMode.BUS, data);
		busPlatform.setName("B1");
		final Platform trainPlatform = new Platform(new Position(0, 50, 0), new Position(30, 50, 0), TransportMode.TRAIN, data);
		trainPlatform.setName("1");

		final Depot busDepot = new Depot(TransportMode.BUS, data);
		busDepot.setName("Bus Depot");
		busDepot.setCorners(new Position(100, 0, 0), new Position(150, 128, 50));
		final Depot trainDepot = new Depot(TransportMode.TRAIN, data);
		trainDepot.setName("Train Depot");
		trainDepot.setCorners(new Position(100, 0, 0), new Position(150, 128, 50));

		final Route busRoute = new Route(TransportMode.BUS, data);
		busRoute.setName("Bus 1");
		final Route trainRoute = new Route(TransportMode.TRAIN, data);
		trainRoute.setName("Line 1");

		final ObjectArraySet<Route> routes = new ObjectArraySet<>();
		routes.add(busRoute);
		routes.add(trainRoute);
		final ObjectArraySet<DashboardListItem> busRoutes = MinecraftClientData.getFilteredDataSet(TransportMode.BUS, routes);
		Assertions.assertEquals(1, busRoutes.size());
		Assertions.assertEquals(busRoute, busRoutes.iterator().next().data);

		final ObjectArraySet<Depot> depots = new ObjectArraySet<>();
		depots.add(busDepot);
		depots.add(trainDepot);
		final ObjectArraySet<DashboardListItem> busDepots = MinecraftClientData.getFilteredDataSet(TransportMode.BUS, depots);
		Assertions.assertEquals(1, busDepots.size());
		Assertions.assertEquals(busDepot, busDepots.iterator().next().data);

		final ObjectArraySet<Platform> platforms = new ObjectArraySet<>();
		platforms.add(busPlatform);
		platforms.add(trainPlatform);
		final ObjectArraySet<DashboardListItem> busPlatforms = MinecraftClientData.getFilteredDataSet(TransportMode.BUS, platforms);
		Assertions.assertEquals(1, busPlatforms.size());
		Assertions.assertEquals(busPlatform, busPlatforms.iterator().next().data);

		final var flatBusPlatforms = MinecraftClientData.getFlatPositionToSavedRails(platforms, TransportMode.BUS);
		Assertions.assertEquals(1, flatBusPlatforms.size());
		Assertions.assertEquals(busPlatform, flatBusPlatforms.values().iterator().next().get(0));
	}

	@Test
	public void busRailsDefaultToHiddenStylesAndRoundTripSerialization() {
		final UUID playerId = UUID.randomUUID();
		final Rail busRail = Rail.newRail(
				new Position(0, 64, 0), Angle.E,
				new Position(16, 64, 0), Angle.W,
				Rail.Shape.QUADRATIC, 0,
				new ObjectArrayList<>(), 60, 60,
				false, false, true, false, true,
				TransportMode.BUS
		);
		final Rail styledBusRail = PacketUpdateLastRailStyles.SERVER_CACHE.getRailWithLastStyles(playerId, busRail);
		Assertions.assertTrue(styledBusRail.getStyles().isEmpty(), "Bus rails must default to hidden (empty styles) on roads");
		Assertions.assertEquals(TransportMode.BUS, styledBusRail.getTransportMode());

		final Rail trainRail = Rail.newRail(
				new Position(0, 50, 0), Angle.E,
				new Position(16, 50, 0), Angle.W,
				Rail.Shape.QUADRATIC, 0,
				new ObjectArrayList<>(), 80, 80,
				false, false, true, false, true,
				TransportMode.TRAIN
		);
		final Rail styledTrainRail = PacketUpdateLastRailStyles.SERVER_CACHE.getRailWithLastStyles(playerId, trainRail);
		Assertions.assertEquals(1, styledTrainRail.getStyles().size(), "Train rails keep their default style");

		final JsonObject railJson = new JsonObject();
		styledBusRail.serializeData(new JsonWriter(railJson));
		final Rail deserialized = new Rail(new JsonReader(railJson));
		Assertions.assertEquals(TransportMode.BUS, deserialized.getTransportMode());
	}

	@Test
	public void vehicleResourceDeserializesBusTransportModeAndOscillationWorks() {
		final JsonObject vehicleJson = JsonParser.parseString(
				"{"
						+ "\"id\":\"yutong_zk6108\","
						+ "\"name\":\"Yutong ZK6108HGH (city bus)\","
						+ "\"color\":\"568D54\","
						+ "\"transportMode\":\"BUS\","
						+ "\"length\":11,"
						+ "\"width\":2.6,"
						+ "\"bogie1Position\":-2.974,"
						+ "\"bogie2Position\":2.305,"
						+ "\"couplingPadding1\":0,"
						+ "\"couplingPadding2\":0,"
						+ "\"description\":\"City bus\","
						+ "\"wikipediaArticle\":\"Yutong\","
						+ "\"tags\":[],"
						+ "\"models\":[],"
						+ "\"bogie1Models\":[],"
						+ "\"bogie2Models\":[],"
						+ "\"hasGangway1\":false,"
						+ "\"hasGangway2\":false,"
						+ "\"hasBarrier1\":false,"
						+ "\"hasBarrier2\":false,"
						+ "\"legacyRiderOffset\":0,"
						+ "\"bveSoundBaseResource\":\"\","
						+ "\"legacySpeedSoundBaseResource\":\"\","
						+ "\"legacySpeedSoundCount\":1,"
						+ "\"legacyUseAccelerationSoundsWhenCoasting\":false,"
						+ "\"legacyConstantPlaybackSpeed\":false,"
						+ "\"legacyDoorSoundBaseResource\":\"\","
						+ "\"legacyDoorCloseSoundTime\":0"
						+ "}"
		).getAsJsonObject();

		final VehicleResource vehicleResource = new VehicleResource(new JsonReader(vehicleJson), null);
		Assertions.assertEquals(TransportMode.BUS, vehicleResource.getTransportMode());
		Assertions.assertEquals("yutong_zk6108", vehicleResource.getId());

		final Oscillation oscillation = new Oscillation(TransportMode.BUS);
		oscillation.startOscillation(1.0);
		oscillation.tick(250);
		Assertions.assertNotEquals(0.0, oscillation.getAmount(), "Bus vehicles should keep road oscillation enabled");
	}

	@Test
	public void busDashboardAndBusNodeAssetsTranslationsRecipesAndTagsExist() throws Exception {
		// Dashboard item model & texture
		final JsonObject dashModel = json(resource("assets/mtr/models/item/bus_dashboard.json"));
		Assertions.assertEquals("mtr:item/dashboard", dashModel.getAsJsonObject("textures").get("layer0").getAsString());
		Assertions.assertEquals("mtr:item/bus_dashboard", dashModel.getAsJsonObject("textures").get("layer1").getAsString());
		Assertions.assertTrue(Files.exists(resource("assets/mtr/textures/item/bus_dashboard.png")));

		// Bus node blockstate + 4 angle models + item model
		final JsonObject blockstate = json(resource("assets/mtr/blockstates/bus_node.json"));
		final JsonArray multipart = blockstate.getAsJsonArray("multipart");
		Assertions.assertEquals(8, multipart.size());
		for (final String suffix : new String[]{"", "_22_5", "_45", "_67_5"}) {
			final JsonObject nodeModel = json(resource("assets/mtr/models/block/bus_node" + suffix + ".json"));
			Assertions.assertFalse(nodeModel.getAsJsonArray("elements").isEmpty());
		}
		final JsonObject nodeItem = json(resource("assets/mtr/models/item/bus_node.json"));
		Assertions.assertEquals("mtr:block/bus_node", nodeItem.get("parent").getAsString());

		// Loot table, recipes, tags
		final JsonObject loot = json(project("fabric/src/main/loot_table_templates/mtr/bus_node.json"));
		Assertions.assertEquals("mtr:bus_node", loot.getAsJsonArray("pools").get(0).getAsJsonObject().getAsJsonArray("entries").get(0).getAsJsonObject().get("name").getAsString());
		final JsonObject dashRecipe = json(resource("data/mtr/recipes/bus_dashboard.json"));
		Assertions.assertEquals("mtr:bus_dashboard", dashRecipe.getAsJsonObject("result").get("item").getAsString());
		final JsonObject nodeRecipe = json(resource("data/mtr/recipes/bus_node.json"));
		Assertions.assertEquals("mtr:bus_node", nodeRecipe.getAsJsonObject("result").get("item").getAsString());

		final JsonObject nodesTag = json(resource("data/c/tags/items/nodes.json"));
		Assertions.assertTrue(nodesTag.getAsJsonArray("values").toString().contains("\"mtr:bus_node\""));
		final JsonObject pickaxeTag = json(resource("data/minecraft/tags/blocks/mineable/pickaxe.json"));
		Assertions.assertTrue(pickaxeTag.getAsJsonArray("values").toString().contains("\"mtr:bus_node\""));

		// Translations
		final JsonObject lang = json(resource("assets/mtr/lang/en_us.json"));
		for (final String key : REQUIRED_TRANSLATIONS) {
			Assertions.assertTrue(lang.has(key), "Missing translation key: " + key);
			Assertions.assertFalse(lang.get(key).getAsString().isBlank(), "Blank translation key: " + key);
		}
	}

	private static JsonObject json(Path path) throws IOException {
		try (final java.io.Reader reader = Files.newBufferedReader(path)) {
			return JsonParser.parseReader(reader).getAsJsonObject();
		}
	}

	private static Path resource(String child) {
		return project("fabric/src/main/resources/" + child);
	}

	private static Path project(String child) {
		Path path = Path.of(child);
		if (!Files.exists(path)) {
			path = Path.of("..").resolve(path).normalize();
		}
		return path;
	}
}
