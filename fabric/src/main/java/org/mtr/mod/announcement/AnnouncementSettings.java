package org.mtr.mod.announcement;

import org.mtr.libraries.com.google.gson.Gson;
import org.mtr.libraries.com.google.gson.GsonBuilder;
import org.mtr.libraries.com.google.gson.JsonObject;
import org.mtr.mod.data.JavaCompat;

import javax.annotation.Nullable;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What is announced and how, edited on the announcement page and stored in {@code config/mtr-announcements.json}. The fields are the JSON format.
 */
public final class AnnouncementSettings {

	/**
	 * Where the announcement page is, for example {@code http://<server>:8888/admingo}.
	 */
	public String adminPath = DEFAULT_ADMIN_PATH;
	/**
	 * Written when the file is created. To reset a forgotten password, write a new one here and restart the server.
	 */
	public String adminPassword = "";
	public String adminPasswordHash = "";
	public Chat chat = new Chat();
	public Voice voice = new Voice();
	public List<Service> services = new ArrayList<>();

	public static final String DEFAULT_ADMIN_PATH = "/admingo";
	public static final int MIN_PASSWORD_LENGTH = 8;

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	private static final Pattern ADMIN_PATH_PATTERN = Pattern.compile("(/[A-Za-z0-9_-]+){1,4}");
	/**
	 * The first part of the paths of the system map, the resource pack creator and the APIs.
	 */
	private static final Set<String> RESERVED_PATHS = new HashSet<>(Arrays.asList("mtr", "creator", "assets", "media"));
	private static final String PASSWORD_CHARACTERS = "abcdefghjkmnpqrstuvwxyz23456789";
	private static final int PASSWORD_ITERATIONS = 120000;
	private static final int MAX_TEMPLATE_LENGTH = 500;
	private static final int MAX_ITEMS = 12;

	public static AnnouncementSettings createDefault() {
		final AnnouncementSettings settings = new AnnouncementSettings();
		final SecureRandom secureRandom = new SecureRandom();
		final StringBuilder password = new StringBuilder();
		for (int i = 0; i < 12; i++) {
			password.append(PASSWORD_CHARACTERS.charAt(secureRandom.nextInt(PASSWORD_CHARACTERS.length())));
		}
		settings.adminPassword = password.toString();

		final Service service = new Service();
		service.id = "dashscope";
		service.name = "阿里云百炼";
		service.type = Service.TYPE_DASHSCOPE;
		service.model = "qwen-audio-3.1-tts-flash";
		settings.services.add(service);

		final Segment cantonese = new Segment();
		cantonese.name = "粤语";
		cantonese.service = service.id;
		cantonese.voice = "longanlingxin_v3.1";
		cantonese.instruction = "请用粤语表达。";
		cantonese.template = "下一站，{站名}。[可转{换乘}。]";
		cantonese.terminusTemplate = "下一站，终点站，{站名}。[可转{换乘}。]";
		settings.voice.segments.add(cantonese);

		final Segment english = new Segment();
		english.name = "英语";
		english.service = service.id;
		english.voice = "Emily_v3.1";
		english.speed = 1.3;
		english.template = "Next station, {站名英文}. [Change for {换乘英文}.]";
		english.terminusTemplate = "Next station, {站名英文}, terminus. [Change for {换乘英文}.]";
		settings.voice.segments.add(english);
		return settings;
	}

	public static AnnouncementSettings load(Path path) throws IOException {
		return fromJson(JavaCompat.readString(path));
	}

	public static AnnouncementSettings fromJson(String json) {
		final AnnouncementSettings settings = GSON.fromJson(json, AnnouncementSettings.class);
		return (settings == null ? new AnnouncementSettings() : settings).fillMissing();
	}

	public static AnnouncementSettings copyOf(AnnouncementSettings settings) {
		return fromJson(GSON.toJson(settings));
	}

	public void save(Path path) throws IOException {
		Files.createDirectories(path.toAbsolutePath().getParent());
		final Path temporaryPath = path.resolveSibling(path.getFileName() + ".new");
		Files.write(temporaryPath, GSON.toJson(this).getBytes(StandardCharsets.UTF_8));
		Files.move(temporaryPath, path, StandardCopyOption.REPLACE_EXISTING);
	}

	/**
	 * @return the settings for the announcement page. Passwords and keys never leave the server; the page only learns whether they are set.
	 */
	public JsonObject toPublicJson() {
		final JsonObject jsonObject = GSON.toJsonTree(this).getAsJsonObject();
		jsonObject.remove("adminPassword");
		jsonObject.remove("adminPasswordHash");
		jsonObject.getAsJsonArray("services").forEach(serviceElement -> {
			final JsonObject serviceObject = serviceElement.getAsJsonObject();
			serviceObject.addProperty("hasKey", !serviceObject.get("key").getAsString().isEmpty());
			serviceObject.addProperty("key", "");
		});
		return jsonObject;
	}

	/**
	 * Takes over what the page does not know: the password, and the keys of services whose key was not typed in again.
	 */
	public void keepSecretsOf(AnnouncementSettings previousSettings) {
		adminPassword = previousSettings.adminPassword;
		adminPasswordHash = previousSettings.adminPasswordHash;
		services.forEach(service -> {
			final Service previousService = previousSettings.findService(service.id);
			// A key must not be sent to another address than the one it was entered for
			if (service.key.isEmpty() && previousService != null && previousService.type.equals(service.type) && previousService.url.equals(service.url)) {
				service.key = previousService.key;
			}
		});
	}

	public boolean isPassword(String password) {
		if (!adminPassword.isEmpty()) {
			return MessageDigest.isEqual(adminPassword.getBytes(StandardCharsets.UTF_8), password.getBytes(StandardCharsets.UTF_8));
		}
		final String[] hashParts = adminPasswordHash.split(":");
		if (hashParts.length != 2) {
			return false;
		}
		try {
			return MessageDigest.isEqual(Base64.getDecoder().decode(hashParts[1]), hash(password, Base64.getDecoder().decode(hashParts[0])));
		} catch (IllegalArgumentException e) {
			return false;
		}
	}

	public void setPassword(String password) {
		final byte[] salt = new byte[16];
		new SecureRandom().nextBytes(salt);
		adminPasswordHash = Base64.getEncoder().encodeToString(salt) + ":" + Base64.getEncoder().encodeToString(hash(password, salt));
		adminPassword = "";
	}

	@Nullable
	public Service findService(String id) {
		for (final Service service : services) {
			if (service.id.equals(id)) {
				return service;
			}
		}
		return null;
	}

	/**
	 * @return the segments that have something to say and a service to say it with
	 */
	public List<Segment> getUsableSegments() {
		final List<Segment> usableSegments = new ArrayList<>();
		if (voice.enabled) {
			voice.segments.forEach(segment -> {
				final Service service = findService(segment.service);
				if (segment.enabled && !segment.template.isEmpty() && service != null && service.isReady()) {
					usableSegments.add(segment);
				}
			});
		}
		return usableSegments;
	}

	/**
	 * @return what is wrong, in words for the announcement page
	 */
	public List<String> findProblems() {
		final List<String> problems = new ArrayList<>();
		if (!ADMIN_PATH_PATTERN.matcher(adminPath).matches() || adminPath.length() > 64) {
			problems.add("管理入口要以 / 开头，只能包含字母、数字、- 和 _");
		} else if (RESERVED_PATHS.contains(adminPath.split("/")[1])) {
			problems.add("管理入口 " + adminPath + " 已被其他页面使用，请换一个");
		}
		if (services.size() > MAX_ITEMS || voice.segments.size() > MAX_ITEMS) {
			problems.add("语音服务和播报语言最多各 " + MAX_ITEMS + " 个");
		}

		checkTemplate(problems, "下一站提示", chat.next);
		checkTemplate(problems, "终点站提示", chat.terminus);
		checkTemplate(problems, "换乘线路提示", chat.interchange);
		checkTemplate(problems, "附近车站提示", chat.nearby);
		checkTemplate(problems, "直通运行提示", chat.through);
		for (final Segment segment : voice.segments) {
			final String name = segment.name.isEmpty() ? "未命名语言" : segment.name;
			checkTemplate(problems, name + "的播报内容", segment.template);
			checkTemplate(problems, name + "的终点站播报内容", segment.terminusTemplate);
			if (segment.enabled && findService(segment.service) == null) {
				problems.add(name + "还没有选择语音服务");
			}
		}

		final Set<String> serviceIds = new HashSet<>();
		for (final Service service : services) {
			final String name = service.name.isEmpty() ? "未命名服务" : service.name;
			if (!serviceIds.add(service.id) || service.id.isEmpty()) {
				problems.add(name + "与另一个语音服务重复，请删除后重新添加");
			}
			if (!Service.TYPES.contains(service.type)) {
				problems.add(name + "的类型无效");
			}
			if (!service.url.isEmpty() && !service.url.matches("(?i)https?://.+")) {
				problems.add(name + "的接口地址要以 http:// 或 https:// 开头");
			}
		}
		return problems;
	}

	private static void checkTemplate(List<String> problems, String name, String template) {
		if (template.length() > MAX_TEMPLATE_LENGTH) {
			problems.add(name + "超过 " + MAX_TEMPLATE_LENGTH + " 字");
		}
		if (!AnnouncementTemplate.hasBalancedBrackets(template)) {
			problems.add(name + "里的方括号没有成对");
		}
		AnnouncementTemplate.findUnknownNames(template, AnnouncementFacts.NAMES).forEach(unknownName -> problems.add(name + "里没有 {" + unknownName + "} 这一项"));
	}

	private static byte[] hash(String password, byte[] salt) {
		try {
			return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(password.toCharArray(), salt, PASSWORD_ITERATIONS, 256)).getEncoded();
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	/**
	 * JSON can leave fields out or set them to {@code null}.
	 */
	private AnnouncementSettings fillMissing() {
		adminPath = text(adminPath).isEmpty() ? DEFAULT_ADMIN_PATH : adminPath.trim();
		adminPassword = adminPassword == null ? "" : adminPassword;
		adminPasswordHash = text(adminPasswordHash);
		chat = chat == null ? new Chat() : chat;
		chat.next = text(chat.next);
		chat.terminus = text(chat.terminus);
		chat.interchange = text(chat.interchange);
		chat.nearby = text(chat.nearby);
		chat.through = text(chat.through);
		voice = voice == null ? new Voice() : voice;
		voice.maxLines = Math.max(1, Math.min(20, voice.maxLines));
		voice.gapMillis = Math.max(0, Math.min(5000, voice.gapMillis));
		voice.dailyCharacters = Math.max(0, voice.dailyCharacters);
		voice.replacements = text(voice.replacements);
		voice.segments = voice.segments == null ? new ArrayList<>() : voice.segments;
		voice.segments.removeAll(Collections.singleton(null));
		voice.segments.forEach(segment -> {
			segment.name = text(segment.name);
			segment.service = text(segment.service);
			segment.voice = text(segment.voice);
			segment.instruction = text(segment.instruction);
			segment.speed = Double.isFinite(segment.speed) ? Math.max(0.5, Math.min(2, segment.speed)) : 1;
			segment.template = text(segment.template);
			segment.terminusTemplate = text(segment.terminusTemplate);
		});
		services = services == null ? new ArrayList<>() : services;
		services.removeAll(Collections.singleton(null));
		services.forEach(service -> {
			service.id = text(service.id);
			service.name = text(service.name);
			service.type = text(service.type);
			service.url = text(service.url);
			service.model = text(service.model);
			service.key = text(service.key);
			service.method = text(service.method).isEmpty() ? "POST" : service.method.trim();
			service.headers = text(service.headers);
			service.body = text(service.body);
			service.resultPath = text(service.resultPath);
		});
		return this;
	}

	private static String text(@Nullable String text) {
		return text == null ? "" : text.trim();
	}

	/**
	 * The templates of the messages in the chat. Empty ones are not shown.
	 */
	public static final class Chat {

		public boolean enabled = true;
		public String next = "[下一站：{站名}。] [Next station: {站名英文}.]";
		/**
		 * If empty, the last stop is announced like any other.
		 */
		public String terminus = "";
		public String interchange = "[{换乘}] [{换乘英文}]";
		public String nearby = "[往{附近车站}站可转乘：] [Interchange at {附近车站英文} station for:]";
		public String through = "[本班车会改为{直通线路}前往{直通终点}。] [This train will be changed to the {直通线路英文} to {直通终点英文}.]";
	}

	public static final class Voice {

		public boolean enabled = true;
		public int maxLines = 3;
		/**
		 * The pause between two languages.
		 */
		public int gapMillis = 400;
		/**
		 * How many characters can be sent to paid services in a day, 0 for no limit. Clips are kept, so this only matters after many changes.
		 */
		public int dailyCharacters = 100000;
		/**
		 * One {@code written=spoken} per line, for names that services read wrongly.
		 */
		public String replacements = "";
		public List<Segment> segments = new ArrayList<>();
	}

	/**
	 * One language of an announcement. The segments are spoken in order.
	 */
	public static final class Segment {

		public String name = "";
		public boolean enabled = true;
		public String service = "";
		public String voice = "";
		public String instruction = "";
		public double speed = 1;
		public String template = "";
		/**
		 * If empty, the last stop is announced like any other.
		 */
		public String terminusTemplate = "";
	}

	/**
	 * A text-to-speech API.
	 */
	public static final class Service {

		public static final String TYPE_DASHSCOPE = "dashscope";
		public static final String TYPE_OPENAI = "openai";
		public static final String TYPE_AZURE = "azure";
		public static final String TYPE_CUSTOM = "custom";
		public static final List<String> TYPES = Collections.unmodifiableList(Arrays.asList(TYPE_DASHSCOPE, TYPE_OPENAI, TYPE_AZURE, TYPE_CUSTOM));

		public String id = "";
		public String name = "";
		public String type = TYPE_CUSTOM;
		/**
		 * If empty, the official address of the service.
		 */
		public String url = "";
		public String model = "";
		public String key = "";

		// Only for custom services
		public String method = "POST";
		/**
		 * One {@code Name: value} per line.
		 */
		public String headers = "";
		public String body = "";
		/**
		 * Where the audio is in a JSON response, for example {@code output.audio.url}. If empty, the response itself is the audio.
		 */
		public String resultPath = "";

		public boolean isReady() {
			switch (type) {
				case TYPE_CUSTOM:
					return !url.isEmpty();
				case TYPE_AZURE:
					return !url.isEmpty() && !key.isEmpty();
				default:
					// Compatible services on the own network often need no key
					return !key.isEmpty() || !url.isEmpty();
			}
		}
	}
}
