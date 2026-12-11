package org.mtr.mod.config;

import org.mtr.core.serializer.ReaderBase;
import org.mtr.core.tool.Utilities;
import org.mtr.mod.Keys;
import org.mtr.mod.generated.config.ClientSchema;
import org.mtr.mod.route.RouteAssetProtocol;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

public final class Client extends ClientSchema {

	public static final int DYNAMIC_RESOLUTION_COUNT = 8;
	public static final int TRAIN_OSCILLATION_COUNT = 15;

	public Client(ReaderBase readerBase) {
		super(readerBase);
		updateData(readerBase);
	}

	public boolean getChatAnnouncements() {
		return chatAnnouncements;
	}

	public boolean getTextToSpeechAnnouncements() {
		return textToSpeechAnnouncements;
	}

	public boolean getHideTranslucentParts() {
		return hideTranslucentParts;
	}

	public LanguageDisplay getLanguageDisplay() {
		return languageDisplay;
	}

	public int getDynamicTextureResolution() {
		return (int) dynamicTextureResolution;
	}

	public boolean getServerRouteTexturesEnabled() {
		return serverRouteTexturesEnabled;
	}

	public void setServerRouteTexturesEnabled(boolean enabled) {
		serverRouteTexturesEnabled = enabled;
	}

	public void toggleServerRouteTexturesEnabled() {
		serverRouteTexturesEnabled = !serverRouteTexturesEnabled;
	}

	public int getRouteTextureCacheMiB() {
		return Utilities.clamp((int) routeTextureCacheMiB, 256, 8192);
	}

	public int getRouteTextureCacheExpiryDays() {
		return Utilities.clamp((int) routeTextureCacheExpiryDays, 1, 30);
	}

	public int getRouteTextureStartupTimeoutSeconds() {
		return Utilities.clamp((int) routeTextureStartupTimeoutSeconds, 1, 30);
	}

	public int getRouteTextureDownloadConcurrency() {
		return Utilities.clamp((int) routeTextureDownloadConcurrency, 1, 8);
	}

	/**
	 * Optional HTTPS mirror for route textures; empty means use the URL advertised by the server.
	 */
	public String getRouteTexturePublicBaseUrlOverride() {
		return routeTexturePublicBaseUrlOverride.trim();
	}

	public List<RouteTextureServerSetting> getRouteTextureServerSettings() {
		final List<RouteTextureServerSetting> result = new ArrayList<>(routeTextureServerSettings.size());
		for (final RouteTextureServerSetting setting : routeTextureServerSettings) {
			if (setting != null && !setting.getServerAddress().isEmpty()) {
				result.add(new RouteTextureServerSetting(
						setting.getServerAddress(),
						setting.getEnabled(),
						setting.getPublicBaseUrlOverride(),
						setting.getHttpProxyMode(),
						setting.getHttpProxyAddress()
				));
			}
		}
		return result;
	}

	public void setRouteTextureServerSettings(List<RouteTextureServerSetting> settings) {
		routeTextureServerSettings.clear();
		if (settings == null) return;
		for (final RouteTextureServerSetting setting : settings) {
			if (setting == null) continue;
			final String normalized = setting.getServerAddress();
			if (normalized.isEmpty()) continue;
			upsertRouteTextureServerSetting(normalized, setting.getEnabled(), setting.getPublicBaseUrlOverride(), setting.getHttpProxyMode(), setting.getHttpProxyAddress());
		}
	}

	public void upsertRouteTextureServerSetting(String serverAddress, String publicBaseUrlOverride, RouteTextureProxyMode httpProxyMode, String httpProxyAddress) {
		upsertRouteTextureServerSetting(serverAddress, true, publicBaseUrlOverride, httpProxyMode, httpProxyAddress);
	}

	public void upsertRouteTextureServerSetting(String serverAddress, boolean enabled, String publicBaseUrlOverride, RouteTextureProxyMode httpProxyMode, String httpProxyAddress) {
		final String normalized = RouteTextureServerSetting.normalizeServerAddress(serverAddress);
		if (normalized.isEmpty()) return;
		for (final RouteTextureServerSetting existing : routeTextureServerSettings) {
			if (existing != null && normalized.equals(existing.getServerAddress())) {
				existing.setEnabled(enabled);
				existing.setPublicBaseUrlOverride(publicBaseUrlOverride);
				existing.setHttpProxyMode(httpProxyMode);
				existing.setHttpProxyAddress(httpProxyAddress);
				return;
			}
		}
		routeTextureServerSettings.add(new RouteTextureServerSetting(normalized, enabled, publicBaseUrlOverride, httpProxyMode, httpProxyAddress));
	}

	public boolean removeRouteTextureServerSetting(String serverAddress) {
		final String normalized = RouteTextureServerSetting.normalizeServerAddress(serverAddress);
		if (normalized.isEmpty()) return false;
		return routeTextureServerSettings.removeIf(existing -> existing != null && normalized.equals(existing.getServerAddress()));
	}

	@Nullable
	public RouteTextureServerSetting findRouteTextureServerSetting(String serverAddress) {
		final String normalized = RouteTextureServerSetting.normalizeServerAddress(serverAddress);
		if (normalized.isEmpty()) return null;
		for (final RouteTextureServerSetting setting : routeTextureServerSettings) {
			if (setting != null && setting.getEnabled() && normalized.equals(setting.getServerAddress())) {
				return setting;
			}
		}
		final String withoutDefaultPort = RouteTextureServerSetting.stripDefaultPort(normalized);
		for (final RouteTextureServerSetting setting : routeTextureServerSettings) {
			if (setting != null && setting.getEnabled() && withoutDefaultPort.equals(RouteTextureServerSetting.stripDefaultPort(setting.getServerAddress()))) {
				return setting;
			}
		}
		final String hostOnly = RouteTextureServerSetting.extractHost(normalized);
		for (final RouteTextureServerSetting setting : routeTextureServerSettings) {
			if (setting != null && setting.getEnabled() && hostOnly.equals(setting.getServerAddress())) {
				return setting;
			}
		}
		return null;
	}

	public String getEffectiveRouteTexturePublicBaseUrlOverride(String serverAddress) {
		final RouteTextureServerSetting perServer = findRouteTextureServerSetting(serverAddress);
		if (perServer != null && !perServer.getPublicBaseUrlOverride().isEmpty()) {
			return perServer.getPublicBaseUrlOverride();
		}
		return getRouteTexturePublicBaseUrlOverride();
	}

	public RouteTextureProxyMode getEffectiveRouteTextureProxyMode(String serverAddress) {
		final RouteTextureServerSetting perServer = findRouteTextureServerSetting(serverAddress);
		return perServer == null ? RouteTextureProxyMode.DIRECT : perServer.getHttpProxyMode();
	}

	public String getEffectiveRouteTextureProxyAddress(String serverAddress) {
		final RouteTextureServerSetting perServer = findRouteTextureServerSetting(serverAddress);
		return perServer == null ? "" : perServer.getHttpProxyAddress();
	}

	public double getVehicleOscillationMultiplier() {
		return vehicleOscillationMultiplier;
	}

	public boolean getDefaultRail3D() {
		return defaultRail3D;
	}

	public boolean getUseMTRFont() {
		return useMTRFont;
	}

	public boolean getDisableShadowsForShaders() {
		return disableShadowsForShaders;
	}

	public boolean matchesPreloadResourcePattern(String id) {
		return id.replaceFirst(preloadResourcePattern, "").isEmpty();
	}

	public boolean showBetaWarningScreen() {
		return false && !Keys.MOD_VERSION.equals(betaWarningVersion);
	}

	public void toggleChatAnnouncements() {
		chatAnnouncements = !chatAnnouncements;
	}

	public void toggleTextToSpeechAnnouncements() {
		textToSpeechAnnouncements = !textToSpeechAnnouncements;
	}

	public void toggleHideTranslucentParts() {
		hideTranslucentParts = !hideTranslucentParts;
	}

	public void cycleLanguageDisplay() {
		languageDisplay = LanguageDisplay.values()[(languageDisplay.ordinal() + 1) % LanguageDisplay.values().length];
	}

	public void setDynamicTextureResolution(int dynamicTextureResolution) {
		this.dynamicTextureResolution = Utilities.clamp(dynamicTextureResolution, 0, DYNAMIC_RESOLUTION_COUNT);
	}

	public void setVehicleOscillationMultiplier(double trainOscillationMultiplier) {
		this.vehicleOscillationMultiplier = Utilities.clamp(trainOscillationMultiplier, 0, (TRAIN_OSCILLATION_COUNT / 10.0));
	}

	public void toggleDefaultRail3D() {
		defaultRail3D = !defaultRail3D;
	}

	public void toggleUseMTRFont() {
		useMTRFont = !useMTRFont;
	}

	public void toggleDisableShadowsForShaders() {
		disableShadowsForShaders = !disableShadowsForShaders;
	}

	public void hideBetaWarningScreen() {
		betaWarningVersion = Keys.MOD_VERSION;
	}
}
