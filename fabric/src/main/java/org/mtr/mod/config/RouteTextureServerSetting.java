package org.mtr.mod.config;

import org.mtr.core.serializer.ReaderBase;
import org.mtr.mod.generated.config.RouteTextureServerSettingSchema;

import java.util.Locale;

public final class RouteTextureServerSetting extends RouteTextureServerSettingSchema {

	public RouteTextureServerSetting() {
		super();
	}

	public RouteTextureServerSetting(String serverAddress, String publicBaseUrlOverride, RouteTextureProxyMode httpProxyMode, String httpProxyAddress) {
		this(serverAddress, true, publicBaseUrlOverride, httpProxyMode, httpProxyAddress);
	}

	public RouteTextureServerSetting(String serverAddress, boolean enabled, String publicBaseUrlOverride, RouteTextureProxyMode httpProxyMode, String httpProxyAddress) {
		super();
		this.serverAddress = normalizeServerAddress(serverAddress);
		this.enabled = enabled;
		this.publicBaseUrlOverride = publicBaseUrlOverride == null ? "" : publicBaseUrlOverride.trim();
		this.httpProxyMode = httpProxyMode == null ? RouteTextureProxyMode.DIRECT : httpProxyMode;
		this.httpProxyAddress = httpProxyAddress == null ? "" : httpProxyAddress.trim();
	}

	public RouteTextureServerSetting(ReaderBase readerBase) {
		super(readerBase);
		updateData(readerBase);
		serverAddress = normalizeServerAddress(serverAddress);
		publicBaseUrlOverride = publicBaseUrlOverride == null ? "" : publicBaseUrlOverride.trim();
		httpProxyMode = httpProxyMode == null ? RouteTextureProxyMode.DIRECT : httpProxyMode;
		httpProxyAddress = httpProxyAddress == null ? "" : httpProxyAddress.trim();
	}

	public String getServerAddress() {
		return normalizeServerAddress(serverAddress);
	}

	public boolean getEnabled() {
		return enabled;
	}

	public String getPublicBaseUrlOverride() {
		return publicBaseUrlOverride == null ? "" : publicBaseUrlOverride.trim();
	}

	public RouteTextureProxyMode getHttpProxyMode() {
		return httpProxyMode == null ? RouteTextureProxyMode.DIRECT : httpProxyMode;
	}

	public String getHttpProxyAddress() {
		return httpProxyAddress == null ? "" : httpProxyAddress.trim();
	}

	public void setServerAddress(String serverAddress) {
		this.serverAddress = normalizeServerAddress(serverAddress);
	}

	public void setEnabled(boolean enabled) {
		this.enabled = enabled;
	}

	public void setPublicBaseUrlOverride(String publicBaseUrlOverride) {
		this.publicBaseUrlOverride = publicBaseUrlOverride == null ? "" : publicBaseUrlOverride.trim();
	}

	public void setHttpProxyMode(RouteTextureProxyMode httpProxyMode) {
		this.httpProxyMode = httpProxyMode == null ? RouteTextureProxyMode.DIRECT : httpProxyMode;
	}

	public void setHttpProxyAddress(String httpProxyAddress) {
		this.httpProxyAddress = httpProxyAddress == null ? "" : httpProxyAddress.trim();
	}

	public static String normalizeServerAddress(String rawAddress) {
		return rawAddress == null ? "" : rawAddress.trim().toLowerCase(Locale.ROOT);
	}

	public static String stripDefaultPort(String normalizedAddress) {
		if (normalizedAddress.endsWith(":25565")) {
			return normalizedAddress.substring(0, normalizedAddress.length() - 6);
		}
		return normalizedAddress;
	}

	public static String extractHost(String normalizedAddress) {
		if (normalizedAddress.isEmpty()) return "";
		if (normalizedAddress.startsWith("[")) {
			final int closing = normalizedAddress.indexOf(']');
			return closing > 1 ? normalizedAddress.substring(1, closing) : normalizedAddress;
		}
		final int colon = normalizedAddress.lastIndexOf(':');
		if (colon > 0 && normalizedAddress.indexOf(':') == colon) {
			return normalizedAddress.substring(0, colon);
		}
		return normalizedAddress;
	}
}
