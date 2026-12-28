package org.mtr.mod.announcement;

import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.JavaLayerException;
import javazoom.jl.decoder.SampleBuffer;
import org.mtr.libraries.com.google.gson.JsonElement;
import org.mtr.libraries.com.google.gson.JsonObject;
import org.mtr.libraries.com.google.gson.JsonParser;
import org.mtr.libraries.com.google.gson.JsonPrimitive;
import org.mtr.libraries.okhttp3.MediaType;
import org.mtr.libraries.okhttp3.OkHttpClient;
import org.mtr.libraries.okhttp3.Request;
import org.mtr.libraries.okhttp3.RequestBody;
import org.mtr.libraries.okhttp3.Response;
import org.mtr.libraries.okhttp3.ResponseBody;
import org.mtr.mod.data.JavaCompat;

import javax.annotation.Nullable;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Asks text-to-speech APIs to say something.
 */
public final class SpeechServiceClient {

	private final OkHttpClient okHttpClient = new OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).callTimeout(90, TimeUnit.SECONDS).build();

	private static final int MAX_RESPONSE_BYTES = 32 * 1024 * 1024;
	private static final int MAX_ERROR_LENGTH = 300;
	private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
	private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\{\\{\\s*(text|voice|speed|model|instruction|key)\\s*}}");
	private static final Pattern SAMPLE_RATE_PATTERN = Pattern.compile("rate=(\\d+)");

	/**
	 * @return the voice at the speed of the segment
	 */
	public SpeechAudio synthesize(AnnouncementSettings.Service service, AnnouncementSettings.Segment segment, String text) throws IOException {
		final Request request;
		final boolean serviceChangesSpeed;
		String resultPath = "";

		switch (service.type) {
			case AnnouncementSettings.Service.TYPE_DASHSCOPE: {
				final boolean isGeneration = service.model.startsWith("qwen3-tts") || service.model.startsWith("qwen-tts");
				final JsonObject input = new JsonObject();
				input.addProperty("text", text);
				input.addProperty("voice", segment.voice);
				if (isGeneration) {
					input.addProperty("language_type", "Auto");
					if (!segment.instruction.isEmpty() && service.model.contains("instruct")) {
						input.addProperty("instructions", segment.instruction);
					}
				} else {
					input.addProperty("format", "wav");
					input.addProperty("sample_rate", SpeechAudio.SAMPLE_RATE);
					if (!segment.instruction.isEmpty()) {
						input.addProperty("instruction", segment.instruction);
					}
					if (segment.speed != 1) {
						input.addProperty("rate", segment.speed);
					}
				}
				final JsonObject body = new JsonObject();
				body.addProperty("model", service.model);
				body.add("input", input);
				final String url = baseUrl(service, "https://dashscope.aliyuncs.com/api/v1") + (isGeneration ? "/services/aigc/multimodal-generation/generation" : "/services/audio/tts/SpeechSynthesizer");
				request = bearer(new Request.Builder().url(url), service).post(RequestBody.create(body.toString(), JSON)).build();
				serviceChangesSpeed = !isGeneration;
				resultPath = "output.audio.url";
				break;
			}
			case AnnouncementSettings.Service.TYPE_OPENAI: {
				// These models accept a speed but ignore it
				serviceChangesSpeed = !service.model.contains("gpt-4o");
				final JsonObject body = new JsonObject();
				body.addProperty("model", service.model);
				body.addProperty("input", text);
				body.addProperty("voice", segment.voice);
				body.addProperty("response_format", "wav");
				if (!segment.instruction.isEmpty()) {
					body.addProperty("instructions", segment.instruction);
				}
				if (segment.speed != 1 && serviceChangesSpeed) {
					body.addProperty("speed", segment.speed);
				}
				final String baseUrl = baseUrl(service, "https://api.openai.com/v1");
				request = bearer(new Request.Builder().url(baseUrl.endsWith("/audio/speech") ? baseUrl : baseUrl + "/audio/speech"), service).post(RequestBody.create(body.toString(), JSON)).build();
				break;
			}
			case AnnouncementSettings.Service.TYPE_AZURE: {
				final String[] voiceParts = segment.voice.split("-");
				final String language = voiceParts.length > 1 ? voiceParts[0] + "-" + voiceParts[1] : "zh-CN";
				final String ssml = String.format(
						Locale.ENGLISH,
						"<speak version='1.0' xml:lang='%s'><voice name='%s'><prosody rate='%+d%%'>%s</prosody></voice></speak>",
						escapeXml(language), escapeXml(segment.voice), Math.round((segment.speed - 1) * 100), escapeXml(text)
				);
				final String baseUrl = baseUrl(service, "");
				request = new Request.Builder()
						.url(baseUrl.contains("/cognitiveservices/") ? baseUrl : baseUrl + "/cognitiveservices/v1")
						.header("Ocp-Apim-Subscription-Key", service.key)
						.header("X-Microsoft-OutputFormat", "riff-24khz-16bit-mono-pcm")
						.header("User-Agent", "MTR")
						.post(RequestBody.create(ssml, MediaType.parse("application/ssml+xml; charset=utf-8")))
						.build();
				serviceChangesSpeed = true;
				break;
			}
			default:
				request = customRequest(service, segment, text);
				serviceChangesSpeed = Pattern.compile("\\{\\{\\s*speed\\s*}}").matcher(service.url + service.headers + service.body).find();
				resultPath = service.resultPath;
				break;
		}

		return readAudio(fetch(request), resultPath, true).normalize(serviceChangesSpeed ? 1 : segment.speed);
	}

	private static Request customRequest(AnnouncementSettings.Service service, AnnouncementSettings.Segment segment, String text) throws IOException {
		final Request.Builder builder = new Request.Builder().url(fill(service.url, service, segment, text, SpeechServiceClient::escapeUrl));
		MediaType mediaType = JSON;
		for (final String line : service.headers.split("\n")) {
			final int separator = line.indexOf(':');
			if (separator > 0) {
				final String name = line.substring(0, separator).trim();
				final String value = fill(line.substring(separator + 1).trim(), service, segment, text, UnaryOperator.identity());
				if (name.equalsIgnoreCase("content-type")) {
					mediaType = MediaType.parse(value);
				} else {
					builder.header(name, value);
				}
			}
		}
		final String method = service.method.toUpperCase(Locale.ENGLISH);
		if (method.equals("GET")) {
			return builder.get().build();
		}
		final String type = mediaType == null ? "" : mediaType.toString();
		final UnaryOperator<String> escape = type.contains("json") ? SpeechServiceClient::escapeJson : type.contains("xml") ? SpeechServiceClient::escapeXml : type.contains("form") ? SpeechServiceClient::escapeUrl : UnaryOperator.identity();
		return builder.method(method, RequestBody.create(fill(service.body, service, segment, text, escape), mediaType)).build();
	}

	private static String fill(String template, AnnouncementSettings.Service service, AnnouncementSettings.Segment segment, String text, UnaryOperator<String> escape) {
		final Matcher matcher = PLACEHOLDER_PATTERN.matcher(template);
		final StringBuffer result = new StringBuffer();
		while (matcher.find()) {
			final String value;
			switch (matcher.group(1)) {
				case "text":
					value = text;
					break;
				case "voice":
					value = segment.voice;
					break;
				case "speed":
					value = segment.speed == Math.rint(segment.speed) ? String.valueOf((int) segment.speed) : String.valueOf(segment.speed);
					break;
				case "model":
					value = service.model;
					break;
				case "instruction":
					value = segment.instruction;
					break;
				default:
					value = service.key;
					break;
			}
			matcher.appendReplacement(result, Matcher.quoteReplacement(escape.apply(value)));
		}
		matcher.appendTail(result);
		return result.toString();
	}

	private Download fetch(Request request) throws IOException {
		try (final Response response = okHttpClient.newCall(request).execute(); final ResponseBody responseBody = response.body()) {
			final byte[] bytes = responseBody == null ? new byte[0] : JavaCompat.readNBytes(responseBody.byteStream(), MAX_RESPONSE_BYTES + 1);
			if (bytes.length > MAX_RESPONSE_BYTES) {
				throw new IOException("返回的内容过大");
			}
			if (!response.isSuccessful()) {
				throw new IOException(String.format("服务返回错误 %s：%s", response.code(), summarize(bytes)));
			}
			return new Download(bytes, response.header("Content-Type", ""));
		}
	}

	private SpeechAudio readAudio(Download download, String resultPath, boolean canFollow) throws IOException {
		if (canFollow && isJson(download)) {
			final JsonElement jsonElement = JsonParser.parseString(new String(download.bytes, StandardCharsets.UTF_8));
			String result = findText(jsonElement, resultPath);
			if (result == null && resultPath.equals("output.audio.url")) {
				result = findText(jsonElement, "output.audio.data");
			}
			if (result == null || result.isEmpty()) {
				throw new IOException((resultPath.isEmpty() ? "服务没有返回声音：" : "返回内容里找不到声音（" + resultPath + "）：") + summarize(download.bytes));
			}
			if (result.regionMatches(true, 0, "http://", 0, 7) || result.regionMatches(true, 0, "https://", 0, 8)) {
				return readAudio(fetch(new Request.Builder().url(result).build()), "", false);
			}
			final int dataStart = result.startsWith("data:") ? result.indexOf(',') + 1 : 0;
			try {
				return readAudio(new Download(Base64.getMimeDecoder().decode(result.substring(dataStart)), ""), "", false);
			} catch (IllegalArgumentException e) {
				throw new IOException("返回的声音无法识别", e);
			}
		}

		final byte[] bytes = download.bytes;
		if (SpeechAudio.isWav(bytes)) {
			return SpeechAudio.fromWav(bytes);
		} else if (bytes.length > 3 && (bytes[0] == 'I' && bytes[1] == 'D' && bytes[2] == '3' || (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xE0) == 0xE0)) {
			return readMp3(bytes);
		}
		final Matcher sampleRateMatcher = SAMPLE_RATE_PATTERN.matcher(download.contentType);
		if (bytes.length > 1 && sampleRateMatcher.find()) {
			return SpeechAudio.fromPcm(bytes, Integer.parseInt(sampleRateMatcher.group(1)));
		}
		throw new IOException("只支持 WAV 和 MP3 格式的声音，请在服务里改用其中一种");
	}

	private static SpeechAudio readMp3(byte[] bytes) throws IOException {
		final Bitstream bitstream = new Bitstream(new ByteArrayInputStream(bytes));
		final Decoder decoder = new Decoder();
		final java.io.ByteArrayOutputStream samples = new java.io.ByteArrayOutputStream(bytes.length * 8);
		int sampleRate = 0;
		try {
			Header header = bitstream.readFrame();
			while (header != null && samples.size() < MAX_RESPONSE_BYTES) {
				final SampleBuffer sampleBuffer = (SampleBuffer) decoder.decodeFrame(header, bitstream);
				final int channels = sampleBuffer.getChannelCount();
				sampleRate = sampleBuffer.getSampleFrequency();
				for (int i = 0; i + channels <= sampleBuffer.getBufferLength(); i += channels) {
					int sum = 0;
					for (int channel = 0; channel < channels; channel++) {
						sum += sampleBuffer.getBuffer()[i + channel];
					}
					final int sample = sum / channels;
					samples.write(sample);
					samples.write(sample >> 8);
				}
				bitstream.closeFrame();
				header = bitstream.readFrame();
			}
		} catch (JavaLayerException | RuntimeException e) {
			throw new IOException("MP3 无法播放", e);
		}
		if (sampleRate == 0) {
			throw new IOException("MP3 里没有声音");
		}
		return SpeechAudio.fromPcm(samples.toByteArray(), sampleRate);
	}

	@Nullable
	private static String findText(JsonElement jsonElement, String path) {
		JsonElement result = jsonElement;
		for (final String name : path.split("[.\\[\\]]+")) {
			if (name.isEmpty()) {
				continue;
			}
			if (result.isJsonObject()) {
				result = result.getAsJsonObject().get(name);
			} else if (result.isJsonArray() && name.matches("\\d{1,4}") && Integer.parseInt(name) < result.getAsJsonArray().size()) {
				result = result.getAsJsonArray().get(Integer.parseInt(name));
			} else {
				return null;
			}
			if (result == null) {
				return null;
			}
		}
		return result.isJsonPrimitive() ? result.getAsString() : null;
	}

	private static boolean isJson(Download download) {
		return download.contentType.toLowerCase(Locale.ENGLISH).contains("json") || download.bytes.length > 0 && download.bytes[0] == '{';
	}

	private static Request.Builder bearer(Request.Builder builder, AnnouncementSettings.Service service) {
		return service.key.isEmpty() ? builder : builder.header("Authorization", "Bearer " + service.key);
	}

	private static String baseUrl(AnnouncementSettings.Service service, String defaultUrl) {
		final String url = service.url.isEmpty() ? defaultUrl : service.url;
		return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
	}

	private static String summarize(byte[] bytes) {
		final String text = new String(bytes, StandardCharsets.UTF_8).replaceAll("\\s+", " ").trim();
		return text.length() > MAX_ERROR_LENGTH ? text.substring(0, MAX_ERROR_LENGTH) + "…" : text;
	}

	private static String escapeJson(String text) {
		final String quotedText = new JsonPrimitive(text).toString();
		return quotedText.substring(1, quotedText.length() - 1);
	}

	private static String escapeXml(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&apos;").replace("\"", "&quot;");
	}

	private static String escapeUrl(String text) {
		try {
			return URLEncoder.encode(text, "UTF-8").replace("+", "%20");
		} catch (java.io.UnsupportedEncodingException e) {
			throw new IllegalStateException(e);
		}
	}

	private static final class Download {

		private final byte[] bytes;
		private final String contentType;

		private Download(byte[] bytes, @Nullable String contentType) {
			this.bytes = bytes;
			this.contentType = contentType == null ? "" : contentType;
		}
	}
}
