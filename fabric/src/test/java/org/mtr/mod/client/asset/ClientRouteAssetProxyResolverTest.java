package org.mtr.mod.client.asset;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mtr.mod.config.RouteTextureProxyMode;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

public final class ClientRouteAssetProxyResolverTest {

	@Test
	public void directModeAlwaysReturnsNoProxy() {
		final Map<String, String> env = new HashMap<>();
		env.put("https_proxy", "http://127.0.0.1:7890");
		final ClientRouteAssetProxyResolver resolver = new ClientRouteAssetProxyResolver(
				"Windows 11",
				new AtomicLong()::get,
				() -> new ClientRouteAssetProxyResolver.SystemProxySnapshot(true, "127.0.0.1:7890", "127.0.0.1:7890", Collections.emptyList()),
				env::get,
				() -> constantSelector(new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", 8080)))
		);
		Assertions.assertEquals(Proxy.NO_PROXY, resolver.resolve(URI.create("https://cdn.example.com/a.png"), ClientRouteAssetProxyResolver.ProxyConfig.DIRECT));
		Assertions.assertEquals(Proxy.NO_PROXY, resolver.resolve(URI.create("https://cdn.example.com/a.png"), new ClientRouteAssetProxyResolver.ProxyConfig(RouteTextureProxyMode.DIRECT, "127.0.0.1:7890")));
	}

	@Test
	public void allowHttpProxyPrefersExplicitAddressThenJvmThenEnv() {
		final Map<String, String> env = new HashMap<>();
		env.put("https_proxy", "http://127.0.0.1:9000");
		final ClientRouteAssetProxyResolver resolverWithJvm = new ClientRouteAssetProxyResolver(
				"Linux",
				new AtomicLong()::get,
				() -> ClientRouteAssetProxyResolver.SystemProxySnapshot.DISABLED,
				env::get,
				() -> constantSelector(new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", 8080)))
		);

		final Proxy explicit = resolverWithJvm.resolve(URI.create("https://cdn.example.com/a.png"),
				new ClientRouteAssetProxyResolver.ProxyConfig(RouteTextureProxyMode.ALLOW_HTTP_PROXY, "127.0.0.1:7890"));
		Assertions.assertEquals(Proxy.Type.HTTP, explicit.type());
		Assertions.assertEquals(7890, ((InetSocketAddress) explicit.address()).getPort());

		final Proxy jvm = resolverWithJvm.resolve(URI.create("https://cdn.example.com/a.png"),
				new ClientRouteAssetProxyResolver.ProxyConfig(RouteTextureProxyMode.ALLOW_HTTP_PROXY, ""));
		Assertions.assertEquals(8080, ((InetSocketAddress) jvm.address()).getPort());

		final ClientRouteAssetProxyResolver resolverEnvOnly = new ClientRouteAssetProxyResolver(
				"Linux",
				new AtomicLong()::get,
				() -> ClientRouteAssetProxyResolver.SystemProxySnapshot.DISABLED,
				env::get,
				() -> constantSelector(Proxy.NO_PROXY)
		);
		final Proxy envProxy = resolverEnvOnly.resolve(URI.create("https://cdn.example.com/a.png"),
				new ClientRouteAssetProxyResolver.ProxyConfig(RouteTextureProxyMode.ALLOW_HTTP_PROXY, ""));
		Assertions.assertEquals(9000, ((InetSocketAddress) envProxy.address()).getPort());
	}

	@Test
	public void parsesWindowsInternetSettingsSingleAndPerSchemeAndBypass() {
		final String regSingle = ""
				+ "HKEY_CURRENT_USER\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings\n"
				+ "    ProxyEnable    REG_DWORD    0x1\n"
				+ "    ProxyServer    REG_SZ       127.0.0.1:7897\n"
				+ "    ProxyOverride  REG_SZ       localhost;127.*;*.local;<local>\n";
		final ClientRouteAssetProxyResolver.SystemProxySnapshot single = ClientRouteAssetProxyResolver.parseWindowsInternetSettings(regSingle);
		Assertions.assertTrue(single.enabled);
		Assertions.assertEquals("127.0.0.1:7897", single.httpProxy);
		Assertions.assertEquals("127.0.0.1:7897", single.httpsProxy);

		final ClientRouteAssetProxyResolver resolver = new ClientRouteAssetProxyResolver(
				"Windows 11",
				new AtomicLong()::get,
				() -> single,
				key -> null,
				() -> constantSelector(Proxy.NO_PROXY)
		);
		final ClientRouteAssetProxyResolver.ProxyConfig ieConfig = new ClientRouteAssetProxyResolver.ProxyConfig(RouteTextureProxyMode.SYSTEM_IE, "");
		final Proxy resolved = resolver.resolve(URI.create("https://cdn.example.com/a.png"), ieConfig);
		Assertions.assertEquals(Proxy.Type.HTTP, resolved.type());
		Assertions.assertEquals(7897, ((InetSocketAddress) resolved.address()).getPort());
		Assertions.assertEquals(Proxy.NO_PROXY, resolver.resolve(URI.create("http://localhost:8888/a.png"), ieConfig));
		Assertions.assertEquals(Proxy.NO_PROXY, resolver.resolve(URI.create("http://intranet/a.png"), ieConfig));
		Assertions.assertEquals(Proxy.NO_PROXY, resolver.resolve(URI.create("http://127.0.0.1:8888/a.png"), ieConfig));

		final String regPerScheme = ""
				+ "    ProxyEnable    REG_DWORD    0x1\n"
				+ "    ProxyServer    REG_SZ       http=127.0.0.1:7890;https=127.0.0.1:7891;socks=127.0.0.1:7892\n";
		final ClientRouteAssetProxyResolver.SystemProxySnapshot perScheme = ClientRouteAssetProxyResolver.parseWindowsInternetSettings(regPerScheme);
		Assertions.assertEquals("127.0.0.1:7890", perScheme.httpProxy);
		Assertions.assertEquals("127.0.0.1:7891", perScheme.httpsProxy);

		final String regDisabled = ""
				+ "    ProxyEnable    REG_DWORD    0x0\n"
				+ "    ProxyServer    REG_SZ       127.0.0.1:7897\n";
		Assertions.assertFalse(ClientRouteAssetProxyResolver.parseWindowsInternetSettings(regDisabled).enabled);
	}

	@Test
	public void parsesMacScutilProxy() {
		final String scutil = ""
				+ "<dictionary> {\n"
				+ "  ExceptionsList : <array> {\n"
				+ "    0 : *.local\n"
				+ "    1 : 169.254/16\n"
				+ "  }\n"
				+ "  HTTPEnable : 1\n"
				+ "  HTTPPort : 7890\n"
				+ "  HTTPProxy : 127.0.0.1\n"
				+ "  HTTPSEnable : 1\n"
				+ "  HTTPSPort : 7891\n"
				+ "  HTTPSProxy : 127.0.0.1\n"
				+ "}\n";
		final ClientRouteAssetProxyResolver.SystemProxySnapshot snapshot = ClientRouteAssetProxyResolver.parseMacScutilProxy(scutil);
		Assertions.assertTrue(snapshot.enabled);
		Assertions.assertEquals("127.0.0.1:7890", snapshot.httpProxy);
		Assertions.assertEquals("127.0.0.1:7891", snapshot.httpsProxy);
		Assertions.assertTrue(ClientRouteAssetProxyResolver.matchesBypassList("mybox.local", snapshot.bypassPatterns));
	}

	private static ProxySelector constantSelector(Proxy proxy) {
		return new ProxySelector() {
			@Override
			public List<Proxy> select(URI uri) {
				return Collections.singletonList(proxy);
			}

			@Override
			public void connectFailed(URI uri, SocketAddress sa, java.io.IOException ioe) {
			}
		};
	}
}
