package org.mtr.mod.client.asset;

import org.mtr.mod.config.RouteTextureProxyMode;

import javax.annotation.Nullable;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Resolves per-server HTTP proxy settings for route-asset downloads, including directly scraping
 * Windows IE / Internet Settings (WinINET registry), macOS {@code scutil --proxy}, or standard
 * {@code http_proxy}/{@code https_proxy} environment variables without requiring JVM startup flags.
 */
public final class ClientRouteAssetProxyResolver {

	private static final long SYSTEM_CACHE_TTL_MILLIS = 5_000;

	private final String osName;
	private final LongSupplier clock;
	private final Supplier<SystemProxySnapshot> systemProxyLoader;
	private final Function<String, String> envGetter;
	private final Supplier<ProxySelector> jvmProxySelectorSupplier;

	private volatile SystemProxySnapshot cachedSystemSnapshot;
	private volatile long cachedSystemSnapshotAtMillis = Long.MIN_VALUE;

	public ClientRouteAssetProxyResolver() {
		this(System.getProperty("os.name", ""), System::currentTimeMillis, null, System::getenv, ProxySelector::getDefault);
	}

	ClientRouteAssetProxyResolver(
			String osName,
			LongSupplier clock,
			@Nullable Supplier<SystemProxySnapshot> systemProxyLoader,
			Function<String, String> envGetter,
			Supplier<ProxySelector> jvmProxySelectorSupplier
	) {
		this.osName = osName == null ? "" : osName;
		this.clock = Objects.requireNonNull(clock, "clock");
		this.systemProxyLoader = systemProxyLoader;
		this.envGetter = Objects.requireNonNull(envGetter, "envGetter");
		this.jvmProxySelectorSupplier = Objects.requireNonNull(jvmProxySelectorSupplier, "jvmProxySelectorSupplier");
	}

	public Proxy resolve(URI uri, ProxyConfig config) {
		Objects.requireNonNull(uri, "uri");
		final ProxyConfig effective = config == null ? ProxyConfig.DIRECT : config;
		switch (effective.getMode()) {
			case DIRECT:
				return Proxy.NO_PROXY;
			case ALLOW_HTTP_PROXY:
				if (!effective.getProxyAddress().isEmpty()) {
					final Proxy explicit = parseProxyAddress(effective.getProxyAddress());
					return explicit == null ? Proxy.NO_PROXY : explicit;
				}
				final Proxy jvmProxy = selectFromJvm(uri);
				if (jvmProxy.type() != Proxy.Type.DIRECT) return jvmProxy;
				return selectFromEnvironment(uri);
			case SYSTEM_IE:
			default:
				return selectFromSystem(uri);
		}
	}

	/**
	 * Returns a short human-readable summary of the currently detected system/IE proxy for settings UI feedback.
	 */
	public String describeSystemProxy() {
		final SystemProxySnapshot snapshot = getSystemProxySnapshot();
		if (!snapshot.enabled) return "Disabled (Direct)";
		final String primary = !snapshot.httpsProxy.isEmpty() ? snapshot.httpsProxy : snapshot.httpProxy;
		if (primary.isEmpty()) return "Enabled (no HTTP/HTTPS host)";
		if (!snapshot.httpProxy.isEmpty() && !snapshot.httpsProxy.isEmpty() && !snapshot.httpProxy.equals(snapshot.httpsProxy)) {
			return "HTTP " + snapshot.httpProxy + " / HTTPS " + snapshot.httpsProxy;
		}
		return primary;
	}

	private Proxy selectFromJvm(URI uri) {
		try {
			final ProxySelector selector = jvmProxySelectorSupplier.get();
			if (selector == null) return Proxy.NO_PROXY;
			final List<Proxy> proxies = selector.select(uri);
			if (proxies != null) {
				for (final Proxy proxy : proxies) {
					if (proxy != null && proxy.type() == Proxy.Type.HTTP) return proxy;
				}
			}
		} catch (RuntimeException ignored) {
		}
		return Proxy.NO_PROXY;
	}

	private Proxy selectFromSystem(URI uri) {
		final SystemProxySnapshot snapshot = getSystemProxySnapshot();
		if (!snapshot.enabled) return Proxy.NO_PROXY;
		final String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
		if (matchesBypassList(host, snapshot.bypassPatterns)) return Proxy.NO_PROXY;
		final boolean https = "https".equalsIgnoreCase(uri.getScheme());
		final String raw = https
				? (!snapshot.httpsProxy.isEmpty() ? snapshot.httpsProxy : snapshot.httpProxy)
				: (!snapshot.httpProxy.isEmpty() ? snapshot.httpProxy : snapshot.httpsProxy);
		final Proxy proxy = parseProxyAddress(raw);
		return proxy == null ? Proxy.NO_PROXY : proxy;
	}

	private Proxy selectFromEnvironment(URI uri) {
		final SystemProxySnapshot snapshot = readEnvironmentProxy(envGetter);
		if (!snapshot.enabled) return Proxy.NO_PROXY;
		final String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
		if (matchesBypassList(host, snapshot.bypassPatterns)) return Proxy.NO_PROXY;
		final boolean https = "https".equalsIgnoreCase(uri.getScheme());
		final String raw = https
				? (!snapshot.httpsProxy.isEmpty() ? snapshot.httpsProxy : snapshot.httpProxy)
				: (!snapshot.httpProxy.isEmpty() ? snapshot.httpProxy : snapshot.httpsProxy);
		final Proxy proxy = parseProxyAddress(raw);
		return proxy == null ? Proxy.NO_PROXY : proxy;
	}

	private SystemProxySnapshot getSystemProxySnapshot() {
		final long now = clock.getAsLong();
		final SystemProxySnapshot existing = cachedSystemSnapshot;
		if (existing != null && now - cachedSystemSnapshotAtMillis >= 0 && now - cachedSystemSnapshotAtMillis < SYSTEM_CACHE_TTL_MILLIS) {
			return existing;
		}
		final SystemProxySnapshot loaded = systemProxyLoader != null ? systemProxyLoader.get() : loadSystemProxyForCurrentOs();
		cachedSystemSnapshot = loaded == null ? SystemProxySnapshot.DISABLED : loaded;
		cachedSystemSnapshotAtMillis = now;
		return cachedSystemSnapshot;
	}

	private SystemProxySnapshot loadSystemProxyForCurrentOs() {
		final String lowerOs = osName.toLowerCase(Locale.ROOT);
		if (lowerOs.contains("win")) {
			final String output = runCommand("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings");
			if (output != null) return parseWindowsInternetSettings(output);
		} else if (lowerOs.contains("mac")) {
			final String output = runCommand("scutil", "--proxy");
			if (output != null) return parseMacScutilProxy(output);
		}
		return readEnvironmentProxy(envGetter);
	}

	@Nullable
	private static String runCommand(String... command) {
		Process process = null;
		try {
			final ProcessBuilder builder = new ProcessBuilder(command);
			builder.redirectErrorStream(true);
			process = builder.start();
			final StringBuilder output = new StringBuilder();
			try (final BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
				String line;
				while ((line = reader.readLine()) != null) {
					output.append(line).append('\n');
				}
			}
			if (!process.waitFor(2, TimeUnit.SECONDS)) {
				process.destroyForcibly();
				return null;
			}
			return process.exitValue() == 0 ? output.toString() : null;
		} catch (IOException | InterruptedException | RuntimeException exception) {
			if (exception instanceof InterruptedException) Thread.currentThread().interrupt();
			return null;
		} finally {
			if (process != null) process.destroy();
		}
	}

	static SystemProxySnapshot parseWindowsInternetSettings(String regQueryOutput) {
		if (regQueryOutput == null || regQueryOutput.isEmpty()) return SystemProxySnapshot.DISABLED;
		boolean proxyEnable = false;
		String proxyServer = "";
		String proxyOverride = "";
		final String[] lines = regQueryOutput.split("\\r?\\n");
		for (final String rawLine : lines) {
			final String line = rawLine.trim();
			if (line.isEmpty()) continue;
			final String[] parts = line.split("\\s+", 3);
			if (parts.length < 3) continue;
			final String key = parts[0];
			final String value = parts[2].trim();
			if ("ProxyEnable".equalsIgnoreCase(key)) {
				proxyEnable = parseRegDword(value) != 0;
			} else if ("ProxyServer".equalsIgnoreCase(key)) {
				proxyServer = value;
			} else if ("ProxyOverride".equalsIgnoreCase(key)) {
				proxyOverride = value;
			}
		}
		if (!proxyEnable || proxyServer.isEmpty()) return SystemProxySnapshot.DISABLED;
		final String[] httpAndHttps = parseWindowsProxyServer(proxyServer);
		if (httpAndHttps[0].isEmpty() && httpAndHttps[1].isEmpty()) return SystemProxySnapshot.DISABLED;
		return new SystemProxySnapshot(true, httpAndHttps[0], httpAndHttps[1], splitBypassList(proxyOverride, "[;,]"));
	}

	static String[] parseWindowsProxyServer(String proxyServer) {
		final String trimmed = proxyServer == null ? "" : proxyServer.trim();
		if (trimmed.isEmpty()) return new String[]{"", ""};
		if (!trimmed.contains("=")) {
			return new String[]{trimmed, trimmed};
		}
		String http = "";
		String https = "";
		for (final String segment : trimmed.split(";")) {
			final int eq = segment.indexOf('=');
			if (eq <= 0 || eq >= segment.length() - 1) continue;
			final String scheme = segment.substring(0, eq).trim().toLowerCase(Locale.ROOT);
			final String address = segment.substring(eq + 1).trim();
			if ("http".equals(scheme)) http = address;
			else if ("https".equals(scheme)) https = address;
		}
		return new String[]{http, https};
	}

	static SystemProxySnapshot parseMacScutilProxy(String output) {
		if (output == null || output.isEmpty()) return SystemProxySnapshot.DISABLED;
		boolean httpEnable = false;
		boolean httpsEnable = false;
		String httpHost = "";
		String httpPort = "";
		String httpsHost = "";
		String httpsPort = "";
		boolean inExceptions = false;
		final List<String> bypass = new ArrayList<>();
		for (final String rawLine : output.split("\\r?\\n")) {
			final String line = rawLine.trim();
			if (line.startsWith("ExceptionsList")) {
				inExceptions = true;
				continue;
			}
			if (inExceptions) {
				if (line.equals("}")) {
					inExceptions = false;
					continue;
				}
				final int colon = line.indexOf(':');
				if (colon > 0) {
					final String item = line.substring(colon + 1).trim();
					if (!item.isEmpty()) bypass.add(item);
				}
				continue;
			}
			final int colon = line.indexOf(':');
			if (colon <= 0) continue;
			final String key = line.substring(0, colon).trim();
			final String val = line.substring(colon + 1).trim();
			if ("HTTPEnable".equals(key)) httpEnable = "1".equals(val);
			else if ("HTTPSEnable".equals(key)) httpsEnable = "1".equals(val);
			else if ("HTTPProxy".equals(key)) httpHost = val;
			else if ("HTTPPort".equals(key)) httpPort = val;
			else if ("HTTPSProxy".equals(key)) httpsHost = val;
			else if ("HTTPSPort".equals(key)) httpsPort = val;
		}
		final String http = httpEnable && !httpHost.isEmpty() && !httpPort.isEmpty() ? httpHost + ":" + httpPort : "";
		final String https = httpsEnable && !httpsHost.isEmpty() && !httpsPort.isEmpty() ? httpsHost + ":" + httpsPort : "";
		if (http.isEmpty() && https.isEmpty()) return SystemProxySnapshot.DISABLED;
		return new SystemProxySnapshot(true, http, https, bypass);
	}

	static SystemProxySnapshot readEnvironmentProxy(Function<String, String> env) {
		final String https = firstNonEmpty(env.apply("https_proxy"), env.apply("HTTPS_PROXY"));
		final String http = firstNonEmpty(env.apply("http_proxy"), env.apply("HTTP_PROXY"));
		if (http.isEmpty() && https.isEmpty()) return SystemProxySnapshot.DISABLED;
		final String noProxy = firstNonEmpty(env.apply("no_proxy"), env.apply("NO_PROXY"));
		return new SystemProxySnapshot(true, http, https, splitBypassList(noProxy, "[,;]"));
	}

	@Nullable
	public static Proxy parseProxyAddress(String raw) {
		if (raw == null) return null;
		String trimmed = raw.trim();
		if (trimmed.isEmpty()) return null;
		final String candidate = trimmed.contains("://") ? trimmed : "http://" + trimmed;
		try {
			final URI uri = new URI(candidate);
			final String scheme = uri.getScheme() == null ? "http" : uri.getScheme().toLowerCase(Locale.ROOT);
			if (!"http".equals(scheme) && !"https".equals(scheme)) return null;
			String host = uri.getHost();
			if (host == null || host.isEmpty()) return null;
			if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
			final int port = uri.getPort() > 0 ? uri.getPort() : ("https".equals(scheme) ? 443 : 80);
			if (port < 1 || port > 65535) return null;
			return new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port));
		} catch (URISyntaxException | IllegalArgumentException exception) {
			return null;
		}
	}

	static boolean matchesBypassList(String host, List<String> patterns) {
		if (host == null || host.isEmpty() || patterns == null || patterns.isEmpty()) return false;
		final String normalizedHost = host.toLowerCase(Locale.ROOT);
		for (final String rawPattern : patterns) {
			if (rawPattern == null) continue;
			final String pattern = rawPattern.trim().toLowerCase(Locale.ROOT);
			if (pattern.isEmpty()) continue;
			if ("<local>".equals(pattern)) {
				if (!normalizedHost.contains(".")) return true;
				continue;
			}
			if ("*".equals(pattern)) return true;
			if (pattern.startsWith(".")) {
				if (normalizedHost.equals(pattern.substring(1)) || normalizedHost.endsWith(pattern)) return true;
				continue;
			}
			if (wildcardMatch(normalizedHost, pattern)) return true;
		}
		return false;
	}

	private static boolean wildcardMatch(String text, String pattern) {
		final StringBuilder regex = new StringBuilder("^");
		for (int i = 0; i < pattern.length(); i++) {
			final char c = pattern.charAt(i);
			if (c == '*') regex.append(".*");
			else if (c == '?') regex.append('.');
			else if ("\\[]{}()+-^$|.".indexOf(c) >= 0) regex.append('\\').append(c);
			else regex.append(c);
		}
		regex.append('$');
		return text.matches(regex.toString());
	}

	private static List<String> splitBypassList(String value, String delimiterRegex) {
		final List<String> result = new ArrayList<>();
		if (value == null || value.trim().isEmpty()) return result;
		for (final String part : value.split(delimiterRegex)) {
			final String trimmed = part.trim();
			if (!trimmed.isEmpty()) result.add(trimmed);
		}
		return result;
	}

	private static int parseRegDword(String value) {
		final String trimmed = value.trim().toLowerCase(Locale.ROOT);
		try {
			if (trimmed.startsWith("0x")) return Integer.parseInt(trimmed.substring(2), 16);
			return Integer.parseInt(trimmed);
		} catch (NumberFormatException exception) {
			return 0;
		}
	}

	private static String firstNonEmpty(@Nullable String first, @Nullable String second) {
		if (first != null && !first.trim().isEmpty()) return first.trim();
		if (second != null && !second.trim().isEmpty()) return second.trim();
		return "";
	}

	public static final class ProxyConfig {
		public static final ProxyConfig DIRECT = new ProxyConfig(RouteTextureProxyMode.DIRECT, "");

		private final RouteTextureProxyMode mode;
		private final String proxyAddress;

		public ProxyConfig(RouteTextureProxyMode mode, String proxyAddress) {
			this.mode = mode == null ? RouteTextureProxyMode.DIRECT : mode;
			this.proxyAddress = proxyAddress == null ? "" : proxyAddress.trim();
		}

		public RouteTextureProxyMode getMode() {
			return mode;
		}

		public String getProxyAddress() {
			return proxyAddress;
		}

		public boolean allowsProxy() {
			return mode != RouteTextureProxyMode.DIRECT;
		}

		@Override
		public boolean equals(Object object) {
			if (this == object) return true;
			if (!(object instanceof ProxyConfig)) return false;
			final ProxyConfig other = (ProxyConfig) object;
			return mode == other.mode && proxyAddress.equals(other.proxyAddress);
		}

		@Override
		public int hashCode() {
			return Objects.hash(mode, proxyAddress);
		}
	}

	static final class SystemProxySnapshot {
		static final SystemProxySnapshot DISABLED = new SystemProxySnapshot(false, "", "", new ArrayList<>());

		final boolean enabled;
		final String httpProxy;
		final String httpsProxy;
		final List<String> bypassPatterns;

		SystemProxySnapshot(boolean enabled, String httpProxy, String httpsProxy, List<String> bypassPatterns) {
			this.enabled = enabled;
			this.httpProxy = httpProxy == null ? "" : httpProxy.trim();
			this.httpsProxy = httpsProxy == null ? "" : httpsProxy.trim();
			this.bypassPatterns = bypassPatterns == null ? new ArrayList<>() : new ArrayList<>(bypassPatterns);
		}
	}
}
