package org.mtr.mod.config;

import org.mtr.mod.generated.lang.TranslationProvider;

public enum RouteTextureProxyMode {

	DIRECT(TranslationProvider.OPTIONS_MTR_ROUTE_TEXTURE_PROXY_DIRECT),
	ALLOW_HTTP_PROXY(TranslationProvider.OPTIONS_MTR_ROUTE_TEXTURE_PROXY_ALLOW),
	SYSTEM_IE(TranslationProvider.OPTIONS_MTR_ROUTE_TEXTURE_PROXY_SYSTEM_IE);

	public final TranslationProvider.TranslationHolder translationKey;

	RouteTextureProxyMode(TranslationProvider.TranslationHolder translationKey) {
		this.translationKey = translationKey;
	}

	public RouteTextureProxyMode next() {
		final RouteTextureProxyMode[] values = values();
		return values[(ordinal() + 1) % values.length];
	}
}
