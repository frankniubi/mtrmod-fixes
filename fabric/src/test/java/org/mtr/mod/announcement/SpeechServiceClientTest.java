package org.mtr.mod.announcement;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mtr.libraries.com.google.gson.JsonObject;
import org.mtr.libraries.com.google.gson.JsonParser;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Talks to a local imitation of each kind of service.
 */
public final class SpeechServiceClientTest {

	private HttpServer httpServer;
	private String url;
	private String requestPath;
	private String requestBody;
	private String authorization;
	private String responseType;
	private byte[] responseBytes;
	private int responseStatus = 200;

	private static final byte[] WAV = AnnouncementTest.tone(24000, 2, 220).toWav();

	@BeforeEach
	public void start() throws IOException {
		httpServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		url = "http://127.0.0.1:" + httpServer.getAddress().getPort();
		httpServer.createContext("/", exchange -> {
			final boolean isDownload = exchange.getRequestURI().getPath().equals("/download.wav");
			if (!isDownload) {
				requestPath = exchange.getRequestURI().toString();
				requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				authorization = exchange.getRequestHeaders().getFirst("Authorization");
			}
			final byte[] bytes = isDownload ? WAV : responseBytes;
			exchange.getResponseHeaders().set("Content-Type", isDownload ? "audio/wav" : responseType);
			exchange.sendResponseHeaders(isDownload ? 200 : responseStatus, bytes.length);
			exchange.getResponseBody().write(bytes);
			exchange.close();
		});
		httpServer.start();
	}

	@AfterEach
	public void stop() {
		httpServer.stop(0);
	}

	@Test
	public void dashScopeAnswersWithALinkAndChangesTheSpeedItself() throws Exception {
		respond("application/json", "{\"output\":{\"audio\":{\"url\":\"" + url + "/download.wav\"}}}");
		final AnnouncementSettings.Segment segment = segment(1.3);
		segment.instruction = "请用粤语表达。";
		Assertions.assertEquals(2000, new SpeechServiceClient().synthesize(service("dashscope", "qwen-audio-3.1-tts-flash"), segment, "下一站").getMillis(), 30);
		Assertions.assertEquals("/services/audio/tts/SpeechSynthesizer", requestPath);
		Assertions.assertEquals("Bearer key", authorization);
		final JsonObject input = JsonParser.parseString(requestBody).getAsJsonObject().getAsJsonObject("input");
		Assertions.assertEquals("下一站", input.get("text").getAsString());
		Assertions.assertEquals(1.3, input.get("rate").getAsDouble());
		Assertions.assertEquals("请用粤语表达。", input.get("instruction").getAsString());

		// This model has no speed, so the clip is changed afterwards
		Assertions.assertEquals(2000 / 1.3, new SpeechServiceClient().synthesize(service("dashscope", "qwen3-tts-flash"), segment, "下一站").getMillis(), 80);
		Assertions.assertEquals("/services/aigc/multimodal-generation/generation", requestPath);
	}

	@Test
	public void openAiAndAzureAnswerWithSound() throws Exception {
		responseType = "audio/wav";
		responseBytes = WAV;
		new SpeechServiceClient().synthesize(service("openai", "tts-1"), segment(1.5), "Hello");
		Assertions.assertEquals("/audio/speech", requestPath);
		Assertions.assertTrue(requestBody.contains("\"speed\":1.5"));

		new SpeechServiceClient().synthesize(service("azure", ""), segment(1.5), "A & B");
		Assertions.assertEquals("/cognitiveservices/v1", requestPath);
		Assertions.assertTrue(requestBody.contains("xml:lang='zh-HK'"));
		Assertions.assertTrue(requestBody.contains("rate='+50%'>A &amp; B<"));
	}

	@Test
	public void customServicesFillInTheirOwnRequest() throws Exception {
		final AnnouncementSettings.Service service = service("custom", "m");
		service.url = url + "/say?q={{text}}";
		service.headers = "Authorization: Token {{key}}\nX-Other: 1";
		service.body = "{\"text\":\"{{text}}\",\"speed\":{{speed}}}";
		service.resultPath = "data[0].audio";
		respond("application/json", "{\"data\":[{\"audio\":\"" + Base64.getEncoder().encodeToString(WAV) + "\"}]}");
		Assertions.assertEquals(2000, new SpeechServiceClient().synthesize(service, segment(1.5), "a \"b\"").getMillis(), 30);
		Assertions.assertEquals("/say?q=a%20%22b%22", requestPath);
		Assertions.assertEquals("{\"text\":\"a \\\"b\\\"\",\"speed\":1.5}", requestBody);
		Assertions.assertEquals("Token key", authorization);

		service.body = "{\"text\":\"{{text}}\"}";
		Assertions.assertEquals(1333, new SpeechServiceClient().synthesize(service, segment(1.5), "x").getMillis(), 80);
	}

	@Test
	public void failuresSayWhatTheServiceSaid() {
		responseStatus = 401;
		respond("application/json", "{\"message\":\"Invalid API-key\"}");
		final IOException exception = Assertions.assertThrows(IOException.class, () -> new SpeechServiceClient().synthesize(service("openai", "tts-1"), segment(1), "x"));
		Assertions.assertTrue(exception.getMessage().contains("401"));
		Assertions.assertTrue(exception.getMessage().contains("Invalid API-key"));

		responseStatus = 200;
		responseType = "audio/ogg";
		responseBytes = new byte[]{'O', 'g', 'g', 'S', 0};
		Assertions.assertThrows(IOException.class, () -> new SpeechServiceClient().synthesize(service("openai", "tts-1"), segment(1), "x"));
	}

	private void respond(String contentType, String body) {
		responseType = contentType;
		responseBytes = body.getBytes(StandardCharsets.UTF_8);
	}

	private AnnouncementSettings.Service service(String type, String model) {
		final AnnouncementSettings.Service service = new AnnouncementSettings.Service();
		service.type = type;
		service.model = model;
		service.url = url;
		service.key = "key";
		return service;
	}

	private static AnnouncementSettings.Segment segment(double speed) {
		final AnnouncementSettings.Segment segment = new AnnouncementSettings.Segment();
		segment.voice = "zh-HK-HiuMaanNeural";
		segment.speed = speed;
		return segment;
	}
}
