package org.mtr.mod.servlet;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mtr.core.data.Data;
import org.mtr.core.servlet.Webserver;
import org.mtr.libraries.com.google.gson.JsonObject;
import org.mtr.libraries.com.google.gson.JsonParser;
import org.mtr.mod.announcement.AnnouncementManager;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

public final class AnnouncementAdminServletTest {

	@TempDir
	Path root;

	private int port;
	private String cookie = "";
	private final HttpClient httpClient = HttpClient.newHttpClient();

	@Test
	public void needsThePasswordAndCanMoveToAnotherPath() throws Exception {
		try (final ServerSocket serverSocket = new ServerSocket(0)) {
			port = serverSocket.getLocalPort();
		}
		final AnnouncementManager announcementManager = new AnnouncementManager(root.resolve("config/mtr-announcements.json"), root.resolve("clips"), new AnnouncementManager.DataReader() {
			@Override
			public <T> CompletableFuture<List<T>> read(Function<Data, T> function) {
				return CompletableFuture.completedFuture(Collections.emptyList());
			}
		});
		final String password = announcementManager.getSettings().adminPassword;
		final Webserver webserver = new Webserver(port);
		new AnnouncementAdminServlet(announcementManager, webserver);
		webserver.start();
		try {
			final HttpResponse<String> page = httpClient.send(HttpRequest.newBuilder(uri("/admingo")).build(), HttpResponse.BodyHandlers.ofString());
			Assertions.assertEquals(200, page.statusCode());
			Assertions.assertTrue(page.body().contains("报站管理"));
			Assertions.assertFalse(page.body().contains(password));

			Assertions.assertEquals(401, post("/admingo/api/state", "{}").statusCode());
			Assertions.assertEquals(401, post("/admingo/api/save", "{\"settings\":{}}").statusCode());
			Assertions.assertEquals(400, post("/admingo/api/login", "{\"password\":\"wrong\"}").statusCode());
			Assertions.assertEquals(404, httpClient.send(HttpRequest.newBuilder(uri("/admingo/api/state")).header("Content-Type", "text/plain").POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString()).statusCode());

			final HttpResponse<String> login = post("/admingo/api/login", "{\"password\":\"" + password + "\"}");
			Assertions.assertEquals(200, login.statusCode());
			final String setCookie = login.headers().firstValue("Set-Cookie").orElse("");
			Assertions.assertTrue(setCookie.contains("HttpOnly") && setCookie.contains("SameSite=Strict"));
			cookie = setCookie.split(";")[0];

			final JsonObject settings = JsonParser.parseString(post("/admingo/api/state", "{}").body()).getAsJsonObject().getAsJsonObject("settings");
			settings.addProperty("adminPath", "/mtr");
			Assertions.assertEquals(400, post("/admingo/api/save", "{\"settings\":" + settings + "}").statusCode());
			settings.addProperty("adminPath", "/voice");
			Assertions.assertEquals(200, post("/admingo/api/save", "{\"settings\":" + settings + "}").statusCode());
			Assertions.assertEquals(404, post("/admingo/api/state", "{}").statusCode());
			Assertions.assertEquals(200, post("/voice/api/state", "{}").statusCode());

			Assertions.assertEquals(400, post("/voice/api/password", "{\"current\":\"x\",\"next\":\"long enough\"}").statusCode());
			final HttpResponse<String> changed = post("/voice/api/password", "{\"current\":\"" + password + "\",\"next\":\"long enough\"}");
			Assertions.assertEquals(200, changed.statusCode());
			Assertions.assertEquals(401, post("/voice/api/state", "{}").statusCode(), "other sessions end when the password changes");
			Assertions.assertTrue(announcementManager.getSettings().isPassword("long enough"));

			cookie = "";
			for (int i = 0; i < 5; i++) {
				post("/voice/api/login", "{\"password\":\"wrong\"}");
			}
			Assertions.assertEquals(400, post("/voice/api/login", "{\"password\":\"long enough\"}").statusCode(), "guessing is slowed down");
		} finally {
			webserver.stop();
			announcementManager.close();
		}
	}

	private HttpResponse<String> post(String path, String body) throws Exception {
		return httpClient.send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json").header("Cookie", cookie).POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
	}

	private URI uri(String path) {
		return URI.create("http://127.0.0.1:" + port + path);
	}
}
