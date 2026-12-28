package org.mtr.mod.servlet;

import org.apache.commons.io.IOUtils;
import org.mtr.core.servlet.Webserver;
import org.mtr.libraries.com.google.gson.JsonArray;
import org.mtr.libraries.com.google.gson.JsonObject;
import org.mtr.libraries.com.google.gson.JsonParser;
import org.mtr.libraries.javax.servlet.http.Cookie;
import org.mtr.libraries.javax.servlet.http.HttpServlet;
import org.mtr.libraries.javax.servlet.http.HttpServletRequest;
import org.mtr.libraries.javax.servlet.http.HttpServletResponse;
import org.mtr.libraries.org.eclipse.jetty.servlet.ServletHolder;
import org.mtr.mod.Init;
import org.mtr.mod.announcement.AnnouncementClipStore;
import org.mtr.mod.announcement.AnnouncementFacts;
import org.mtr.mod.announcement.AnnouncementManager;
import org.mtr.mod.announcement.AnnouncementSettings;
import org.mtr.mod.data.JavaCompat;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The page where the server owner edits announcements, at the path chosen in the settings. The port is public, so everything but the login needs a password.
 */
public final class AnnouncementAdminServlet extends HttpServlet {

	private int failedLogins;
	private long nextLoginMillis;

	private final AnnouncementManager announcementManager;
	private final Webserver webserver;
	private final Set<String> registeredPaths = new HashSet<>();
	private final Map<String, Long> sessions = new ConcurrentHashMap<>();
	private final SecureRandom secureRandom = new SecureRandom();

	private static final String PAGE_RESOURCE = "/mtr_announcements/admin.html";
	private static final String SESSION_COOKIE = "mtr_announcements";
	private static final long SESSION_MILLIS = 12L * 60 * 60 * 1000;
	private static final int MAX_FAILED_LOGINS = 5;
	private static final int LOGIN_PAUSE_MILLIS = 10000;
	private static final int MAX_REQUEST_BYTES = 512 * 1024;
	private static final int DATA_TIMEOUT_SECONDS = 10;
	private static final int SPEECH_TIMEOUT_SECONDS = 100;

	public AnnouncementAdminServlet(AnnouncementManager announcementManager, Webserver webserver) {
		this.announcementManager = announcementManager;
		this.webserver = webserver;
		register(announcementManager.getSettings().adminPath);
	}

	@Override
	protected void service(HttpServletRequest request, HttpServletResponse response) throws IOException {
		response.setHeader("Cache-Control", "no-store");
		response.setHeader("X-Content-Type-Options", "nosniff");
		response.setHeader("X-Frame-Options", "DENY");
		response.setHeader("Referrer-Policy", "no-referrer");
		response.setHeader("Content-Security-Policy", "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; media-src blob:; img-src data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'");

		// A path that was changed stays registered until the server restarts
		if (!request.getServletPath().equals(announcementManager.getSettings().adminPath)) {
			response.setStatus(HttpServletResponse.SC_NOT_FOUND);
			return;
		}

		final String path = request.getPathInfo() == null ? "/" : request.getPathInfo();
		try {
			if (path.equals("/")) {
				if (request.getMethod().equals("GET")) {
					send(response, "text/html; charset=utf-8", readPage());
				} else {
					response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
				}
			} else if (!request.getMethod().equals("POST") || request.getContentType() == null || !request.getContentType().startsWith("application/json")) {
				// Other websites can only send JSON if this server allows it, which it does not
				response.setStatus(HttpServletResponse.SC_NOT_FOUND);
			} else if (path.equals("/api/login")) {
				login(request, response);
			} else if (!isLoggedIn(request)) {
				sendProblem(response, HttpServletResponse.SC_UNAUTHORIZED, "请先登录");
			} else {
				handle(path, readJson(request), request, response);
			}
		} catch (ProblemException e) {
			sendProblem(response, HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
		} catch (IOException | RuntimeException e) {
			Init.LOGGER.error("Announcement page request failed", e);
			if (!response.isCommitted()) {
				sendProblem(response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "操作没有成功，请稍后再试");
			}
		}
	}

	private void handle(String path, JsonObject body, HttpServletRequest request, HttpServletResponse response) throws IOException, ProblemException {
		switch (path) {
			case "/api/state":
				sendJson(response, getState());
				break;
			case "/api/save": {
				final AnnouncementSettings settings = readSettings(body);
				final List<String> problems = settings.findProblems();
				if (!problems.isEmpty()) {
					throw new ProblemException(String.join("\n", problems));
				}
				register(settings.adminPath);
				announcementManager.updateSettings(settings);
				sendJson(response, getState());
				break;
			}
			case "/api/stations": {
				final JsonArray stations = new JsonArray();
				await(announcementManager.findStations(getString(body, "query")), DATA_TIMEOUT_SECONDS).forEach(stationOption -> {
					final JsonObject station = new JsonObject();
					// JavaScript numbers are not exact enough for ids
					station.addProperty("id", String.valueOf(stationOption.id));
					station.addProperty("name", stationOption.name);
					stations.add(station);
				});
				final JsonObject result = new JsonObject();
				result.add("stations", stations);
				sendJson(response, result);
				break;
			}
			case "/api/texts": {
				final AnnouncementManager.PreviewTexts previewTexts = await(announcementManager.previewTexts(readSettings(body), getId(body), getBoolean(body, "terminus")), DATA_TIMEOUT_SECONDS);
				final JsonArray spokenTexts = new JsonArray();
				previewTexts.spokenTexts.forEach(spokenTexts::add);
				final JsonArray messages = new JsonArray();
				for (final AnnouncementFacts.Message message : previewTexts.messages) {
					final JsonObject messageObject = new JsonObject();
					messageObject.addProperty("text", message.text);
					if (message.color != null) {
						messageObject.addProperty("color", String.format("#%06x", message.color & 0xFFFFFF));
					}
					messages.add(messageObject);
				}
				final JsonObject result = new JsonObject();
				result.add("spoken", spokenTexts);
				result.add("messages", messages);
				sendJson(response, result);
				break;
			}
			case "/api/listen": {
				final AnnouncementSettings settings = readSettings(body);
				final int index = body.has("segment") ? body.get("segment").getAsInt() : -1;
				if (index < 0 || index >= settings.voice.segments.size()) {
					throw new ProblemException("请先添加一种播报语言");
				}
				send(response, "audio/wav", await(announcementManager.preview(settings, settings.voice.segments.get(index), getId(body), getBoolean(body, "terminus")), SPEECH_TIMEOUT_SECONDS).toWav());
				break;
			}
			case "/api/password": {
				final AnnouncementSettings settings = AnnouncementSettings.copyOf(announcementManager.getSettings());
				if (!settings.isPassword(getString(body, "current"))) {
					throw new ProblemException("当前密码不正确");
				}
				if (getString(body, "next").length() < AnnouncementSettings.MIN_PASSWORD_LENGTH) {
					throw new ProblemException("新密码至少要 " + AnnouncementSettings.MIN_PASSWORD_LENGTH + " 位");
				}
				settings.setPassword(getString(body, "next"));
				announcementManager.updateSettings(settings);
				sessions.clear();
				startSession(request, response);
				sendJson(response, new JsonObject());
				break;
			}
			case "/api/clear":
				announcementManager.clearClips();
				sendJson(response, getState());
				break;
			case "/api/logout":
				sessions.remove(getSession(request));
				sendJson(response, new JsonObject());
				break;
			default:
				response.setStatus(HttpServletResponse.SC_NOT_FOUND);
				break;
		}
	}

	private void login(HttpServletRequest request, HttpServletResponse response) throws IOException, ProblemException {
		final String password = getString(readJson(request), "password");
		synchronized (this) {
			final long currentMillis = System.currentTimeMillis();
			if (currentMillis < nextLoginMillis) {
				throw new ProblemException("密码输错次数过多，请 10 秒后再试");
			}
			if (!announcementManager.getSettings().isPassword(password)) {
				failedLogins++;
				if (failedLogins >= MAX_FAILED_LOGINS) {
					nextLoginMillis = currentMillis + LOGIN_PAUSE_MILLIS;
				}
				throw new ProblemException("密码不正确");
			}
			failedLogins = 0;
		}
		startSession(request, response);
		sendJson(response, new JsonObject());
	}

	private void startSession(HttpServletRequest request, HttpServletResponse response) {
		final long currentMillis = System.currentTimeMillis();
		sessions.values().removeIf(expiryMillis -> expiryMillis < currentMillis);
		final String session = new BigInteger(256, secureRandom).toString(36);
		sessions.put(session, currentMillis + SESSION_MILLIS);
		final boolean isSecure = request.isSecure() || "https".equalsIgnoreCase(request.getHeader("X-Forwarded-Proto"));
		response.addHeader("Set-Cookie", String.format("%s=%s; Path=/; Max-Age=%s; HttpOnly; SameSite=Strict%s", SESSION_COOKIE, session, SESSION_MILLIS / 1000, isSecure ? "; Secure" : ""));
	}

	private boolean isLoggedIn(HttpServletRequest request) {
		return sessions.getOrDefault(getSession(request), 0L) > System.currentTimeMillis();
	}

	private static String getSession(HttpServletRequest request) {
		final Cookie[] cookies = request.getCookies();
		if (cookies != null) {
			for (final Cookie cookie : cookies) {
				if (cookie.getName().equals(SESSION_COOKIE)) {
					return cookie.getValue();
				}
			}
		}
		return "";
	}

	private JsonObject getState() throws IOException {
		final List<AnnouncementClipStore.Clip> clips = announcementManager.getClips();
		final JsonArray names = new JsonArray();
		AnnouncementFacts.NAMES.forEach(names::add);
		final JsonArray problems = new JsonArray();
		announcementManager.getProblems().forEach(problems::add);
		final JsonObject state = new JsonObject();
		state.add("settings", announcementManager.getSettings().toPublicJson());
		state.add("names", names);
		state.add("problems", problems);
		state.addProperty("characters", announcementManager.getCharactersToday());
		state.addProperty("clips", clips.size());
		state.addProperty("clipBytes", clips.stream().mapToLong(clip -> clip.bytes).sum());
		return state;
	}

	private AnnouncementSettings readSettings(JsonObject body) throws ProblemException {
		if (!body.has("settings") || !body.get("settings").isJsonObject()) {
			throw new ProblemException("设置无法读取，请刷新页面");
		}
		final AnnouncementSettings settings = AnnouncementSettings.fromJson(body.get("settings").toString());
		settings.keepSecretsOf(announcementManager.getSettings());
		return settings;
	}

	private void register(String path) {
		if (registeredPaths.add(path)) {
			final ServletHolder servletHolder = new ServletHolder(this);
			webserver.addServlet(servletHolder, path);
			webserver.addServlet(servletHolder, path + "/*");
		}
	}

	private static byte[] readPage() throws IOException {
		try (final InputStream inputStream = AnnouncementAdminServlet.class.getResourceAsStream(PAGE_RESOURCE)) {
			if (inputStream == null) {
				throw new IOException("Missing " + PAGE_RESOURCE);
			}
			return IOUtils.toByteArray(inputStream);
		}
	}

	private static JsonObject readJson(HttpServletRequest request) throws IOException, ProblemException {
		final byte[] bytes = JavaCompat.readNBytes(request.getInputStream(), MAX_REQUEST_BYTES + 1);
		if (bytes.length > MAX_REQUEST_BYTES) {
			throw new ProblemException("内容过长");
		}
		try {
			return JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
		} catch (RuntimeException e) {
			throw new ProblemException("内容无法读取，请刷新页面");
		}
	}

	private static String getString(JsonObject body, String name) {
		return body.has(name) && body.get(name).isJsonPrimitive() ? body.get(name).getAsString() : "";
	}

	private static boolean getBoolean(JsonObject body, String name) {
		return Boolean.parseBoolean(getString(body, name));
	}

	private static long getId(JsonObject body) throws ProblemException {
		try {
			return Long.parseLong(getString(body, "station"));
		} catch (NumberFormatException e) {
			throw new ProblemException("请先选择一个车站");
		}
	}

	private static <T> T await(CompletableFuture<T> future, int timeoutSeconds) throws ProblemException {
		try {
			return future.get(timeoutSeconds, TimeUnit.SECONDS);
		} catch (ExecutionException e) {
			Throwable cause = e;
			while (cause.getCause() != null && !(cause instanceof IllegalStateException)) {
				cause = cause.getCause();
			}
			throw new ProblemException(cause.getMessage() == null ? "操作没有成功，请稍后再试" : cause.getMessage());
		} catch (TimeoutException e) {
			throw new ProblemException("等待时间过长，请稍后再试");
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new ProblemException("服务器正在关闭");
		}
	}

	private static void sendProblem(HttpServletResponse response, int status, String problem) throws IOException {
		final JsonObject jsonObject = new JsonObject();
		jsonObject.addProperty("problem", problem);
		response.setStatus(status);
		sendJson(response, jsonObject);
	}

	private static void sendJson(HttpServletResponse response, JsonObject jsonObject) throws IOException {
		send(response, "application/json; charset=utf-8", jsonObject.toString().getBytes(StandardCharsets.UTF_8));
	}

	private static void send(HttpServletResponse response, String contentType, byte[] bytes) throws IOException {
		response.setContentType(contentType);
		response.setContentLength(bytes.length);
		response.getOutputStream().write(bytes);
	}

	/**
	 * The message is shown on the page.
	 */
	private static final class ProblemException extends Exception {

		private ProblemException(String message) {
			super(message);
		}
	}
}
