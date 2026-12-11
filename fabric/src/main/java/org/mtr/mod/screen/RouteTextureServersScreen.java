package org.mtr.mod.screen;

import org.mtr.mapping.holder.ClickableWidget;
import org.mtr.mapping.holder.Text;
import org.mtr.mapping.mapper.ButtonWidgetExtension;
import org.mtr.mapping.mapper.GraphicsHolder;
import org.mtr.mapping.mapper.ScreenExtension;
import org.mtr.mapping.mapper.TextFieldWidgetExtension;
import org.mtr.mapping.mapper.TextHelper;
import org.mtr.mapping.tool.TextCase;
import org.mtr.mod.client.IDrawing;
import org.mtr.mod.client.asset.ClientRouteAssetManager;
import org.mtr.mod.client.asset.ClientRouteAssetProxyResolver;
import org.mtr.mod.config.Client;
import org.mtr.mod.config.Config;
import org.mtr.mod.config.RouteTextureProxyMode;
import org.mtr.mod.config.RouteTextureServerSetting;
import org.mtr.mod.data.IGui;

import javax.annotation.Nullable;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * Per-server settings screen for route texture processed resource addresses and HTTP proxy / system IE proxy modes.
 */
public final class RouteTextureServersScreen extends MTRScreenBase implements IGui {

	private final Client client = Config.getClient();
	private final List<RouteTextureServerSetting> entries = new ArrayList<>();
	private final String currentServerAddress;
	private final ClientRouteAssetProxyResolver proxyResolver = new ClientRouteAssetProxyResolver();

	private final ButtonWidgetExtension buttonPrevServer;
	private final ButtonWidgetExtension buttonNextServer;
	private final ButtonWidgetExtension buttonAddServer;
	private final ButtonWidgetExtension buttonAddCurrentServer;
	private final ButtonWidgetExtension buttonDeleteServer;
	private final TextFieldWidgetExtension textFieldServerAddress;
	private final TextFieldWidgetExtension textFieldResourceAddress;
	private final ButtonWidgetExtension buttonProxyMode;
	private final TextFieldWidgetExtension textFieldProxyAddress;
	private final ButtonWidgetExtension buttonDone;

	private int selectedIndex = -1;
	private String detectedSystemProxy = "";
	private String validationHint = "";
	private boolean dirty;

	public RouteTextureServersScreen(@Nullable ScreenExtension previousScreen) {
		super(previousScreen);
		currentServerAddress = RouteTextureServerSetting.normalizeServerAddress(ClientRouteAssetManager.getInstance().getMultiplayerAddress());
		entries.addAll(client.getRouteTextureServerSettings());
		if (!currentServerAddress.isEmpty()) {
			selectedIndex = findIndex(currentServerAddress);
			if (selectedIndex < 0 && entries.isEmpty()) {
				entries.add(new RouteTextureServerSetting(currentServerAddress, "", RouteTextureProxyMode.DIRECT, ""));
				selectedIndex = 0;
			}
		}
		if (selectedIndex < 0 && !entries.isEmpty()) {
			selectedIndex = 0;
		}
		detectedSystemProxy = proxyResolver.describeSystemProxy();

		buttonPrevServer = new ButtonWidgetExtension(0, 0, 0, SQUARE_SIZE, TextHelper.literal("<"), button -> selectEntry(selectedIndex - 1));
		buttonNextServer = new ButtonWidgetExtension(0, 0, 0, SQUARE_SIZE, TextHelper.literal(">"), button -> selectEntry(selectedIndex + 1));
		buttonAddServer = new ButtonWidgetExtension(0, 0, 0, SQUARE_SIZE, TextHelper.literal("+ Add"), button -> addEntry(""));
		buttonAddCurrentServer = new ButtonWidgetExtension(0, 0, 0, SQUARE_SIZE, TextHelper.literal("+ Current"), button -> {
			if (!currentServerAddress.isEmpty()) {
				final int existing = findIndex(currentServerAddress);
				if (existing >= 0) selectEntry(existing);
				else addEntry(currentServerAddress);
			}
		});
		buttonDeleteServer = new ButtonWidgetExtension(0, 0, 0, SQUARE_SIZE, TextHelper.literal("- Remove"), button -> removeSelectedEntry());

		textFieldServerAddress = new TextFieldWidgetExtension(0, 0, 0, SQUARE_SIZE, 256, TextCase.DEFAULT, null, "play.example.com:25565");
		textFieldResourceAddress = new TextFieldWidgetExtension(0, 0, 0, SQUARE_SIZE, 512, TextCase.DEFAULT, null, "https://cdn.example.com/route-textures/");
		buttonProxyMode = new ButtonWidgetExtension(0, 0, 0, SQUARE_SIZE, TextHelper.literal(""), button -> cycleProxyMode());
		textFieldProxyAddress = new TextFieldWidgetExtension(0, 0, 0, SQUARE_SIZE, 256, TextCase.DEFAULT, null, "127.0.0.1:7890 (blank = JVM/env)");
		buttonDone = new ButtonWidgetExtension(0, 0, 0, SQUARE_SIZE, TextHelper.literal("Save & Back"), button -> onClose2());
	}

	@Override
	protected void init2() {
		super.init2();

		final int panelWidth = Math.min(380, Math.max(220, width - SQUARE_SIZE * 2));
		final int left = (width - panelWidth) / 2;
		int y = SQUARE_SIZE * 2;

		final int navBtnW = 24;
		final int actionBtnW = 58;
		final int currentBtnW = 64;
		IDrawing.setPositionAndWidth(buttonPrevServer, left, y, navBtnW);
		IDrawing.setPositionAndWidth(buttonNextServer, left + navBtnW + 4, y, navBtnW);
		IDrawing.setPositionAndWidth(buttonDeleteServer, left + panelWidth - actionBtnW, y, actionBtnW);
		IDrawing.setPositionAndWidth(buttonAddServer, left + panelWidth - actionBtnW * 2 - 4, y, actionBtnW);
		IDrawing.setPositionAndWidth(buttonAddCurrentServer, left + panelWidth - actionBtnW * 2 - currentBtnW - 8, y, currentBtnW);

		y += SQUARE_SIZE + TEXT_PADDING + TEXT_HEIGHT + 4;
		IDrawing.setPositionAndWidth(textFieldServerAddress, left, y, panelWidth);

		y += SQUARE_SIZE + TEXT_PADDING + TEXT_HEIGHT + 4;
		IDrawing.setPositionAndWidth(textFieldResourceAddress, left, y, panelWidth);

		y += SQUARE_SIZE + TEXT_PADDING + TEXT_HEIGHT + 4;
		final int modeBtnWidth = Math.min(180, panelWidth);
		IDrawing.setPositionAndWidth(buttonProxyMode, left + panelWidth - modeBtnWidth, y, modeBtnWidth);

		y += SQUARE_SIZE + TEXT_PADDING + TEXT_HEIGHT + 4;
		IDrawing.setPositionAndWidth(textFieldProxyAddress, left, y, panelWidth);

		final int doneW = Math.min(140, panelWidth);
		IDrawing.setPositionAndWidth(buttonDone, (width - doneW) / 2, Math.min(height - SQUARE_SIZE - TEXT_PADDING, y + SQUARE_SIZE + SQUARE_SIZE), doneW);

		addChild(new ClickableWidget(buttonPrevServer));
		addChild(new ClickableWidget(buttonNextServer));
		addChild(new ClickableWidget(buttonAddCurrentServer));
		addChild(new ClickableWidget(buttonAddServer));
		addChild(new ClickableWidget(buttonDeleteServer));
		addChild(new ClickableWidget(textFieldServerAddress));
		addChild(new ClickableWidget(textFieldResourceAddress));
		addChild(new ClickableWidget(buttonProxyMode));
		addChild(new ClickableWidget(textFieldProxyAddress));
		addChild(new ClickableWidget(buttonDone));

		loadSelectedFields();
	}

	@Override
	public void tick2() {
		textFieldServerAddress.tick2();
		textFieldResourceAddress.tick2();
		textFieldProxyAddress.tick2();
		captureSelectedFields();
	}

	@Override
	public void render(GraphicsHolder graphicsHolder, int mouseX, int mouseY, float delta) {
		renderBackground(graphicsHolder);

		final int panelWidth = Math.min(380, Math.max(220, width - SQUARE_SIZE * 2));
		final int left = (width - panelWidth) / 2;

		graphicsHolder.drawCenteredText("Server Processed Resource & Proxy Settings", width / 2, TEXT_PADDING + 4, ARGB_WHITE);
		final String subtitle = currentServerAddress.isEmpty()
				? "Configure per-server resource URL and HTTP proxy"
				: "Current server: " + currentServerAddress;
		graphicsHolder.drawCenteredText(subtitle, width / 2, TEXT_PADDING + TEXT_HEIGHT + 8, ARGB_LIGHT_GRAY);

		int y = SQUARE_SIZE * 2;
		final String indexText = entries.isEmpty() ? "No servers configured" : String.format("%d / %d", selectedIndex + 1, entries.size());
		graphicsHolder.drawText(TextHelper.literal(indexText), left + 56, y + TEXT_PADDING, ARGB_LIGHT_GRAY, false, GraphicsHolder.getDefaultLight());

		y += SQUARE_SIZE + TEXT_PADDING;
		graphicsHolder.drawText(TextHelper.literal("Server Address (host or host:port)"), left, y, ARGB_WHITE, false, GraphicsHolder.getDefaultLight());

		y += TEXT_HEIGHT + 4 + SQUARE_SIZE + TEXT_PADDING;
		graphicsHolder.drawText(TextHelper.literal("Server Processed Resource Address (blank = server default)"), left, y, ARGB_WHITE, false, GraphicsHolder.getDefaultLight());

		y += TEXT_HEIGHT + 4 + SQUARE_SIZE + TEXT_PADDING;
		graphicsHolder.drawText(TextHelper.literal("HTTP Proxy Mode"), left, y + TEXT_PADDING + 2, ARGB_WHITE, false, GraphicsHolder.getDefaultLight());

		y += TEXT_HEIGHT + 4 + SQUARE_SIZE + TEXT_PADDING;
		final RouteTextureServerSetting selected = getSelectedEntry();
		if (selected != null && selected.getHttpProxyMode() == RouteTextureProxyMode.SYSTEM_IE) {
			graphicsHolder.drawText(TextHelper.literal("Detected System / IE Proxy: " + detectedSystemProxy), left, y, 0xFF88FFAA, false, GraphicsHolder.getDefaultLight());
		} else {
			graphicsHolder.drawText(TextHelper.literal("HTTP Proxy Address (only used in Allow HTTP Proxy mode)"), left, y, ARGB_WHITE, false, GraphicsHolder.getDefaultLight());
		}

		if (!validationHint.isEmpty()) {
			graphicsHolder.drawCenteredText(validationHint, width / 2, y + TEXT_HEIGHT + SQUARE_SIZE + 8, 0xFFFF8866);
		}

		super.render(graphicsHolder, mouseX, mouseY, delta);
	}

	@Override
	public void onClose2() {
		captureSelectedFields();
		client.setRouteTextureServerSettings(entries);
		Config.save();
		if (dirty) {
			ClientRouteAssetManager.getInstance().onServerSettingsChanged();
		}
		super.onClose2();
	}

	private void addEntry(String initialAddress) {
		captureSelectedFields();
		entries.add(new RouteTextureServerSetting(initialAddress, "", RouteTextureProxyMode.DIRECT, ""));
		selectedIndex = entries.size() - 1;
		dirty = true;
		loadSelectedFields();
	}

	private void removeSelectedEntry() {
		if (selectedIndex < 0 || selectedIndex >= entries.size()) return;
		entries.remove(selectedIndex);
		if (entries.isEmpty()) {
			selectedIndex = -1;
		} else if (selectedIndex >= entries.size()) {
			selectedIndex = entries.size() - 1;
		}
		dirty = true;
		loadSelectedFields();
	}

	private void selectEntry(int nextIndex) {
		if (entries.isEmpty()) return;
		captureSelectedFields();
		selectedIndex = Math.max(0, Math.min(entries.size() - 1, nextIndex));
		loadSelectedFields();
	}

	private void cycleProxyMode() {
		final RouteTextureServerSetting selected = getSelectedEntry();
		if (selected == null) return;
		captureSelectedFields();
		selected.setHttpProxyMode(selected.getHttpProxyMode().next());
		if (selected.getHttpProxyMode() == RouteTextureProxyMode.SYSTEM_IE) {
			detectedSystemProxy = proxyResolver.describeSystemProxy();
		}
		dirty = true;
		updateControlsState();
	}

	private void loadSelectedFields() {
		final RouteTextureServerSetting selected = getSelectedEntry();
		if (selected == null) {
			textFieldServerAddress.setText2("");
			textFieldResourceAddress.setText2("");
			textFieldProxyAddress.setText2("");
		} else {
			textFieldServerAddress.setText2(selected.getServerAddress());
			textFieldResourceAddress.setText2(selected.getPublicBaseUrlOverride());
			textFieldProxyAddress.setText2(selected.getHttpProxyAddress());
		}
		updateControlsState();
		updateValidationHint();
	}

	private void captureSelectedFields() {
		final RouteTextureServerSetting selected = getSelectedEntry();
		if (selected == null) return;
		final String newServer = RouteTextureServerSetting.normalizeServerAddress(textFieldServerAddress.getText2());
		final String newUrl = textFieldResourceAddress.getText2().trim();
		final String newProxy = textFieldProxyAddress.getText2().trim();
		if (!newServer.equals(selected.getServerAddress())
				|| !newUrl.equals(selected.getPublicBaseUrlOverride())
				|| !newProxy.equals(selected.getHttpProxyAddress())) {
			selected.setServerAddress(newServer);
			selected.setPublicBaseUrlOverride(newUrl);
			selected.setHttpProxyAddress(newProxy);
			dirty = true;
		}
		updateValidationHint();
	}

	private void updateControlsState() {
		final RouteTextureServerSetting selected = getSelectedEntry();
		final boolean hasEntry = selected != null;
		buttonPrevServer.active = hasEntry && selectedIndex > 0;
		buttonNextServer.active = hasEntry && selectedIndex + 1 < entries.size();
		buttonDeleteServer.active = hasEntry;
		buttonAddCurrentServer.active = !currentServerAddress.isEmpty();
		textFieldServerAddress.active = hasEntry;
		textFieldResourceAddress.active = hasEntry;
		buttonProxyMode.active = hasEntry;
		final boolean allowCustomProxy = hasEntry && selected.getHttpProxyMode() == RouteTextureProxyMode.ALLOW_HTTP_PROXY;
		textFieldProxyAddress.active = allowCustomProxy;
		textFieldProxyAddress.visible = allowCustomProxy;
		if (hasEntry) {
			buttonProxyMode.setMessage2(selected.getHttpProxyMode().translationKey.getText());
		} else {
			buttonProxyMode.setMessage2(new Text(TextHelper.literal("-").data));
		}
	}

	private void updateValidationHint() {
		final RouteTextureServerSetting selected = getSelectedEntry();
		if (selected == null) {
			validationHint = "";
			return;
		}
		final String resourceUrl = selected.getPublicBaseUrlOverride();
		if (!resourceUrl.isEmpty() && !isValidResourceUrl(resourceUrl)) {
			validationHint = "Invalid resource URL (must be http:// or https:// without credentials)";
			return;
		}
		if (selected.getHttpProxyMode() == RouteTextureProxyMode.ALLOW_HTTP_PROXY
				&& !selected.getHttpProxyAddress().isEmpty()
				&& ClientRouteAssetProxyResolver.parseProxyAddress(selected.getHttpProxyAddress()) == null) {
			validationHint = "Invalid HTTP proxy (use host:port, e.g. 127.0.0.1:7890)";
			return;
		}
		validationHint = "";
	}

	private static boolean isValidResourceUrl(String rawUrl) {
		try {
			final URI uri = new URI(rawUrl);
			final String scheme = uri.getScheme();
			return uri.isAbsolute()
					&& ("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
					&& uri.getHost() != null
					&& !uri.getHost().isEmpty()
					&& uri.getRawUserInfo() == null
					&& uri.getRawQuery() == null
					&& uri.getRawFragment() == null;
		} catch (Exception exception) {
			return false;
		}
	}

	@Nullable
	private RouteTextureServerSetting getSelectedEntry() {
		return selectedIndex >= 0 && selectedIndex < entries.size() ? entries.get(selectedIndex) : null;
	}

	private int findIndex(String normalizedAddress) {
		for (int i = 0; i < entries.size(); i++) {
			if (normalizedAddress.equals(entries.get(i).getServerAddress())) return i;
		}
		final String stripped = RouteTextureServerSetting.stripDefaultPort(normalizedAddress);
		for (int i = 0; i < entries.size(); i++) {
			if (stripped.equals(RouteTextureServerSetting.stripDefaultPort(entries.get(i).getServerAddress()))) return i;
		}
		return -1;
	}
}
