package org.mtr.mod.announcement;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mtr.core.data.ClientData;
import org.mtr.core.data.Platform;
import org.mtr.core.data.Position;
import org.mtr.core.data.Route;
import org.mtr.core.data.RoutePlatformData;
import org.mtr.core.data.RouteType;
import org.mtr.core.data.Station;
import org.mtr.core.data.TransportMode;
import org.mtr.libraries.com.google.gson.JsonObject;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public final class AnnouncementTest {

	@TempDir
	Path root;

	@Test
	public void namesArePickedByLanguageNotByOrder() {
		Assertions.assertEquals("树园北", AnnouncementNames.chinese("树园北|North Treetrunk"));
		Assertions.assertEquals("North Treetrunk", AnnouncementNames.english("North Treetrunk|树园北||remark"));
		Assertions.assertEquals("Airport Town", AnnouncementNames.english("Kei Cheung Zan|機場鎮|Airport Town"));
		Assertions.assertEquals("Line 5", AnnouncementNames.chinese("Line 5"));
		Assertions.assertEquals("", AnnouncementNames.english("鲤城线"));
	}

	@Test
	public void bracketsDisappearWithTheirValuesAndSentencesAreNeverIncomplete() {
		final Map<String, String> values = Map.of("站名", "心湖", "换乘", "", "终点", "海宫");
		Assertions.assertEquals("下一站，心湖。", AnnouncementTemplate.render("下一站，{站名}。[可转{换乘}。]", values));
		Assertions.assertEquals("心湖，往海宫", AnnouncementTemplate.render("{ 站名 }[，往{终点}[可转{换乘}]]", values));
		Assertions.assertEquals("", AnnouncementTemplate.render("可转{换乘}。", values));
		Assertions.assertEquals("", AnnouncementTemplate.render("{没有}", values));
		Assertions.assertEquals(Collections.singleton("车站"), AnnouncementTemplate.findUnknownNames("{车站}{站名}", values.keySet()));
		Assertions.assertFalse(AnnouncementTemplate.hasBalancedBrackets("[a]]"));
	}

	@Test
	public void defaultTemplatesListInterchangesAndMarkTheTerminus() {
		final List<AnnouncementFacts.Line> lines = Arrays.asList(
				new AnnouncementFacts.Line("5号线|Line 5", "5号线|Line 5", 0xFF0000),
				new AnnouncementFacts.Line("5号线|Line 5", "5号线|Line 5", 0xFF0001),
				new AnnouncementFacts.Line("铁路|Railway", "铁路|Railway", 1),
				new AnnouncementFacts.Line("7号线|Line 7", "7号线|Line 7", 2),
				new AnnouncementFacts.Line("8号线|Line 8", "8号线|Line 8", 3)
		);
		final AnnouncementFacts facts = new AnnouncementFacts("树园北|North Treetrunk", "1号线|Line 1", "海宫|Ocean Palace", false, lines, Collections.emptyList(), "", "", 0);
		final AnnouncementSettings settings = AnnouncementSettings.createDefault();
		Assertions.assertEquals(Collections.emptyList(), settings.findProblems());

		final Map<String, String> values = facts.getSpokenValues(3);
		Assertions.assertEquals("下一站，树园北。可转5号线、铁路、7号线。", AnnouncementTemplate.render(settings.voice.segments.get(0).template, values));
		Assertions.assertEquals("Next station, North Treetrunk, terminus. Change for Line 5, Railway and Line 7.", AnnouncementTemplate.render(settings.voice.segments.get(1).terminusTemplate, values));

		final List<String> messages = facts.getMessages(settings.chat).stream().map(message -> message.text).collect(Collectors.toList());
		Assertions.assertEquals("下一站：树园北。 Next station: North Treetrunk.", messages.get(0));
		Assertions.assertEquals("5号线 Line 5", messages.get(1));
		Assertions.assertEquals("铁路 Railway", messages.get(3));
		Assertions.assertEquals(6, messages.size());
	}

	@Test
	public void readsRailwayAirportAndDeduplicatedBusInterchangeWordingFromRouteData() {
		final ClientData data = new ClientData();
		final Station hub = new Station(data);
		hub.setName("国际枢纽|International Hub");
		hub.setCorners(new Position(0, 0, 0), new Position(20, 10, 20));
		data.stations.add(hub);

		final Platform metroPlatform = new Platform(new Position(1, 1, 1), new Position(2, 1, 1), TransportMode.TRAIN, data);
		final Platform hsrPlatform = new Platform(new Position(3, 1, 1), new Position(4, 1, 1), TransportMode.TRAIN, data);
		final Platform airPlatform = new Platform(new Position(5, 1, 1), new Position(6, 1, 1), TransportMode.AIRPLANE, data);
		final Platform busPlatform = new Platform(new Position(7, 1, 1), new Position(8, 1, 1), TransportMode.BUS, data);
		data.platforms.add(metroPlatform);
		data.platforms.add(hsrPlatform);
		data.platforms.add(airPlatform);
		data.platforms.add(busPlatform);

		final Route currentRoute = new Route(TransportMode.TRAIN, data);
		currentRoute.setName("1号线|Line 1");
		currentRoute.setColor(0x00A878);
		currentRoute.getRoutePlatforms().add(new RoutePlatformData(metroPlatform.getId()));
		data.routes.add(currentRoute);

		final Route hsr1 = new Route(TransportMode.TRAIN, data);
		hsr1.setRouteType(RouteType.HIGH_SPEED);
		hsr1.setName("高铁北线|HSR North");
		hsr1.setColor(0x112233);
		hsr1.getRoutePlatforms().add(new RoutePlatformData(hsrPlatform.getId()));
		data.routes.add(hsr1);

		final Route hsr2 = new Route(TransportMode.TRAIN, data);
		hsr2.setRouteType(RouteType.HIGH_SPEED);
		hsr2.setName("高铁南线|HSR South");
		hsr2.setColor(0x223344);
		hsr2.getRoutePlatforms().add(new RoutePlatformData(hsrPlatform.getId()));
		data.routes.add(hsr2);

		final Route air1 = new Route(TransportMode.AIRPLANE, data);
		air1.setName("CA101");
		air1.setColor(0x334455);
		air1.getRoutePlatforms().add(new RoutePlatformData(airPlatform.getId()));
		data.routes.add(air1);

		final Route air2 = new Route(TransportMode.AIRPLANE, data);
		air2.setName("MU202");
		air2.setColor(0x445566);
		air2.getRoutePlatforms().add(new RoutePlatformData(airPlatform.getId()));
		data.routes.add(air2);

		final Route bus1 = new Route(TransportMode.BUS, data);
		bus1.setName("B101 科技园环线|Bus B101 Tech Park");
		bus1.setColor(0x556677);
		bus1.getRoutePlatforms().add(new RoutePlatformData(busPlatform.getId()));
		data.routes.add(bus1);

		final Route bus2 = new Route(TransportMode.BUS, data);
		bus2.setRouteType(RouteType.HIGH_SPEED);
		bus2.setName("B202 滨海快线|Bus B202 Coastal Express");
		bus2.setColor(0x667788);
		bus2.getRoutePlatforms().add(new RoutePlatformData(busPlatform.getId()));
		data.routes.add(bus2);

		final Route bus3 = new Route(TransportMode.BUS, data);
		bus3.setName("B303 机场专线|Bus B303 Airport Shuttle");
		bus3.setColor(0x778899);
		bus3.getRoutePlatforms().add(new RoutePlatformData(busPlatform.getId()));
		data.routes.add(bus3);

		data.sync();

		final AnnouncementFacts facts = AnnouncementFacts.read(data, currentRoute.getId(), 0, hub.getId(), metroPlatform.getId());
		Assertions.assertNotNull(facts);
		Assertions.assertEquals(Arrays.asList("铁路|Railway", "航班|Flights", "公交|Bus"), facts.interchanges.stream().map(line -> line.name).collect(Collectors.toList()));
		Assertions.assertEquals(Arrays.asList("铁路|Railway", "航班|Flights", "公交|Bus"), facts.interchanges.stream().map(line -> line.spokenName).collect(Collectors.toList()));

		final AnnouncementSettings settings = AnnouncementSettings.createDefault();
		final Map<String, String> values = facts.getSpokenValues(5);
		final String chineseVoice = AnnouncementTemplate.render(settings.voice.segments.get(0).template, values);
		final String englishVoice = AnnouncementTemplate.render(settings.voice.segments.get(1).template, values);
		Assertions.assertEquals("下一站，国际枢纽。可转铁路、航班、公交。", chineseVoice);
		Assertions.assertEquals("Next station, International Hub. Change for Railway, Flights and Bus.", englishVoice);
		Assertions.assertFalse(chineseVoice.contains("B101") || chineseVoice.contains("B202") || chineseVoice.contains("B303"));
		Assertions.assertFalse(englishVoice.contains("B101") || englishVoice.contains("B202") || englishVoice.contains("B303"));

		final List<String> messages = facts.getMessages(settings.chat).stream().map(message -> message.text).collect(Collectors.toList());
		Assertions.assertEquals(Arrays.asList("下一站：国际枢纽。 Next station: International Hub.", "铁路 Railway", "航班 Flights", "公交 Bus"), messages);
	}

	@Test
	public void audioSurvivesEncodingAndSpeedKeepsThePitch() throws Exception {
		final SpeechAudio tone = tone(24000, 2, 220);
		final SpeechAudio decoded = SpeechAudio.decode(tone.encode());
		Assertions.assertEquals(tone.samples.length, decoded.samples.length);
		Assertions.assertTrue(tone.encode().length < tone.toWav().length / 3);
		double error = 0;
		for (int i = 0; i < tone.samples.length; i++) {
			error += Math.pow(tone.samples[i] - decoded.samples[i], 2);
		}
		Assertions.assertTrue(Math.sqrt(error / tone.samples.length) < 150);
		Assertions.assertEquals(2000, SpeechAudio.getEncodedMillis(tone.encode()));
		Assertions.assertArrayEquals(tone.samples, SpeechAudio.fromWav(tone.toWav()).samples);

		for (final double speed : new double[]{0.5, 0.8, 1.3, 2}) {
			final SpeechAudio changed = tone.normalize(speed);
			Assertions.assertEquals(2000 / speed, changed.getMillis(), 80);
			Assertions.assertEquals(220, frequency(changed), 8);
		}
		final SpeechAudio resampled = tone(44100, 2, 220).normalize(1);
		Assertions.assertEquals(SpeechAudio.SAMPLE_RATE, resampled.sampleRate);
		Assertions.assertEquals(2000, resampled.getMillis(), 20);
		Assertions.assertEquals(220, frequency(resampled), 4);
	}

	@Test
	public void silenceAroundTheVoiceIsRemoved() {
		final short[] samples = new short[24000 * 3];
		System.arraycopy(tone(24000, 1, 300).samples, 0, samples, 24000, 24000);
		Assertions.assertEquals(1100, new SpeechAudio(24000, samples).normalize(1).getMillis(), 20);
	}

	@Test
	public void secretsStayOnTheServer() throws Exception {
		final AnnouncementSettings saved = AnnouncementSettings.createDefault();
		saved.services.get(0).key = "secret-key";
		final Path path = root.resolve("config/mtr-announcements.json");
		saved.save(path);
		final AnnouncementSettings loaded = AnnouncementSettings.load(path);
		Assertions.assertTrue(loaded.isPassword(saved.adminPassword));

		final JsonObject publicJson = loaded.toPublicJson();
		Assertions.assertFalse(publicJson.toString().contains("secret-key"));
		Assertions.assertFalse(publicJson.toString().contains(saved.adminPassword));

		final AnnouncementSettings edited = AnnouncementSettings.fromJson(publicJson.toString());
		edited.keepSecretsOf(loaded);
		Assertions.assertEquals("secret-key", edited.services.get(0).key);
		final AnnouncementSettings redirected = AnnouncementSettings.fromJson(publicJson.toString());
		redirected.services.get(0).url = "https://example.com";
		redirected.keepSecretsOf(loaded);
		Assertions.assertEquals("", redirected.services.get(0).key, "a key must not be sent to a new address");

		loaded.setPassword("another password");
		Assertions.assertTrue(loaded.isPassword("another password"));
		Assertions.assertFalse(loaded.isPassword(saved.adminPassword));
		Assertions.assertEquals("", loaded.adminPassword);
	}

	@Test
	public void invalidSettingsAreExplained() {
		final AnnouncementSettings settings = AnnouncementSettings.createDefault();
		for (final String adminPath : new String[]{"admin", "/", "/mtr/api", "/a b", "/../x"}) {
			settings.adminPath = adminPath;
			Assertions.assertEquals(1, settings.findProblems().size(), adminPath);
		}
		settings.adminPath = "/ops/voice-2";
		settings.chat.next = "{站}[";
		Assertions.assertEquals(2, settings.findProblems().size());
		Assertions.assertEquals("/admingo", AnnouncementSettings.fromJson("{\"voice\":null,\"services\":[null]}").adminPath);
	}

	@Test
	public void leastUsedClipsAreDeletedFirst() throws Exception {
		final AnnouncementClipStore store = new AnnouncementClipStore(root.resolve("clips"), 250);
		final String[] hashes = new String[3];
		for (int i = 0; i < 3; i++) {
			hashes[i] = org.mtr.mod.route.RouteAssetHash.sha256(new byte[]{(byte) i});
			store.put(hashes[i], new byte[100]);
			Files.setLastModifiedTime(root.resolve("clips").resolve(hashes[i].substring(0, 2)).resolve(hashes[i] + ".bin"), java.nio.file.attribute.FileTime.fromMillis(1000L * (i + 1)));
		}
		Assertions.assertNotNull(store.get(hashes[0]));
		store.prune();
		Assertions.assertNotNull(store.get(hashes[0]));
		Assertions.assertNull(store.get(hashes[1]));
		Assertions.assertNotNull(store.get(hashes[2]));
		Assertions.assertNull(store.get("../../secret"));
	}

	static SpeechAudio tone(int sampleRate, double seconds, double frequency) {
		final short[] samples = new short[(int) (sampleRate * seconds)];
		for (int i = 0; i < samples.length; i++) {
			samples[i] = (short) (8000 * Math.sin(2 * Math.PI * frequency * i / sampleRate));
		}
		return new SpeechAudio(sampleRate, samples);
	}

	private static double frequency(SpeechAudio audio) {
		int crossings = 0;
		for (int i = 1; i < audio.samples.length; i++) {
			if (audio.samples[i - 1] < 0 && audio.samples[i] >= 0) {
				crossings++;
			}
		}
		return crossings * 1000D / audio.getMillis();
	}
}
