package org.mtr.mod.screen;

import net.minecraft.client.network.ServerInfo;
import net.minecraft.client.option.ServerList;
import org.mtr.mapping.holder.ClickableWidget;
import org.mtr.mapping.holder.MinecraftClient;
import org.mtr.mapping.holder.Text;
import org.mtr.mapping.mapper.ButtonWidgetExtension;
import org.mtr.mapping.mapper.CheckboxWidgetExtension;
import org.mtr.mapping.mapper.GraphicsHolder;
import org.mtr.mapping.mapper.GuiDrawing;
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
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Per-server settings screen backed directly by Minecraft's in-game Multiplayer Server List,
 * allowing one-click Enable toggling plus per-server processed resource URL and HTTP/IE proxy typing.
 */
public final class RouteTextureServersScreen extends MTRScreenBase implements IGui {

	private static final int ROW_HEIGHT = 26;
	private static final int PILL_X_OFFSET = 4;
	private static final int PILL_WIDTH = 26;
	private static final int PILL_HEIGHT = 14;
	private static final int FIELD_HEIGHT = 18;

	private final Client client = Config.getClient();
	private final List<ServerRow> rows = new ArrayList<>();
	private final String currentServerAddress;
	private final ClientRouteAssetProxyResolver proxyResolver = new ClientRouteAssetProxyResolver();

	private final ButtonWidgetExtension buttonAddCustom;
	private final ButtonWidgetExtension buttonRemoveOrReset;
	private final CheckboxWidgetExtension checkboxEnable;
	private final TextFieldWidgetExtension textFieldServerAddress;
	private final TextFieldWidgetExtension textFieldResourceAddress;
	private final ButtonWidgetExtension buttonProxyMode;
	private final TextFieldWidgetExtension textFieldProxyAddress;
	private final ButtonWidgetExtension buttonSave;
	private final ButtonWidgetExtension buttonCancel;

	private int selectedIndex = -1;
	private int scrollOffset = 0;
	private String detectedSystemProxy = "";
	private String validationHint = "";
	private boolean loadingFields;
	private boolean dirty;

	// Layout coordinates updated in init2() / render()
	private int listX;
	private int listY;
	private int listW;
	private int listH;
	private int rightX;
	private int rightW;
	private int headerBottom;

	public RouteTextureServersScreen(@Nullable ScreenExtension previousScreen) {
		super(previousScreen);
		currentServerAddress = resolveCurrentServerAddress();
		buildServerRows();
		selectInitialRow();
		detectedSystemProxy = proxyResolver.describeSystemProxy();

		buttonAddCustom = new ButtonWidgetExtension(0, 0, 0, SQUARE_SIZE, TextHelper.literal("+ Custom"), button -> addCustomRow());
		buttonRemoveOrReset = new ButtonWidgetExtension(0, 0, 0, SQUARE_SIZE, TextHelper.literal("Reset"), button -> removeOrResetSelectedRow());
		checkboxEnable = new CheckboxWidgetExtension(0, 0, 0, SQUARE_SIZE, true, checked -> {
			if (loadingFields) return;
			final ServerRow row = getSelectedRow();
			if (row == null) return;
			row.setting.setEnabled(checked);
			dirty = true;
			updateControlsState();
		});
		checkboxEnable.setMessage2(new Text(TextHelper.literal("Enable override for this server").data));

		textFieldServerAddress = new TextFieldWidgetExtension(0, 0, 0, FIELD_HEIGHT, 256, TextCase.DEFAULT, null, "play.example.com:25565");
		textFieldResourceAddress = new TextFieldWidgetExtension(0, 0, 0, FIELD_HEIGHT, 512, TextCase.DEFAULT, null, "https://cdn.example.com/route-textures/");
		buttonProxyMode = new ButtonWidgetExtension(0, 0, 0, FIELD_HEIGHT, TextHelper.literal(""), button -> cycleProxyMode());
		textFieldProxyAddress = new TextFieldWidgetExtension(0, 0, 0, FIELD_HEIGHT, 256, TextCase.DEFAULT, null, "127.0.0.1:7890 (blank = JVM/env)");
		buttonSave = new ButtonWidgetExtension(0, 0, 0, SQUARE_SIZE, TextHelper.literal("Save & Back"), button -> saveAndClose());
		buttonCancel = new ButtonWidgetExtension(0, 0, 0, SQUARE_SIZE, TextHelper.literal("Cancel"), button -> super.onClose2());
	}

	private String resolveCurrentServerAddress() {
		final String fromManager = RouteTextureServerSetting.normalizeServerAddress(ClientRouteAssetManager.getInstance().getMultiplayerAddress());
		if (!fromManager.isEmpty()) return fromManager;
		try {
			final net.minecraft.client.MinecraftClient mc = MinecraftClient.getInstance().data;
			if (mc != null && mc.getCurrentServerEntry() != null) {
				return RouteTextureServerSetting.normalizeServerAddress(mc.getCurrentServerEntry().address);
			}
		} catch (Throwable ignored) {
		}
		return "";
	}

	private void buildServerRows() {
		final List<RouteTextureServerSetting> saved = client.getRouteTextureServerSettings();
		final Set<Integer> consumedSaved = new HashSet<>();
		final Set<String> seenKeys = new HashSet<>();

		String currentDisplayName = "Current Server";
		try {
			final net.minecraft.client.MinecraftClient mc = MinecraftClient.getInstance().data;
			if (mc != null) {
				final ServerInfo currentEntry = mc.getCurrentServerEntry();
				if (currentEntry != null && currentEntry.name != null && !currentEntry.name.trim().isEmpty()) {
					currentDisplayName = currentEntry.name.trim();
				}
				final ServerList serverList = new ServerList(mc);
				serverList.loadFile();
				for (int i = 0; i < serverList.size(); i++) {
					final ServerInfo info = serverList.get(i);
					if (info == null || info.address == null) continue;
					final String normalized = RouteTextureServerSetting.normalizeServerAddress(info.address);
					if (normalized.isEmpty()) continue;
					final String dedupKey = RouteTextureServerSetting.stripDefaultPort(normalized);
					if (!seenKeys.add(dedupKey)) continue;

					final String name = (info.name != null && !info.name.trim().isEmpty()) ? info.name.trim() : normalized;
					final RouteTextureServerSetting matched = consumeSavedSetting(saved, consumedSaved, normalized);
					final RouteTextureServerSetting setting = matched != null
							? copySettingWithAddress(matched, normalized)
							: new RouteTextureServerSetting(normalized, false, "", RouteTextureProxyMode.DIRECT, "");
					final boolean isCurrent = matchesAddress(currentServerAddress, normalized);
					rows.add(new ServerRow(name, true, isCurrent, setting));
				}
			}
		} catch (Throwable ignored) {
		}

		// If currently connected to a server not present in servers.dat (e.g. Direct Connect), prepend it
		if (!currentServerAddress.isEmpty()) {
			final String currentKey = RouteTextureServerSetting.stripDefaultPort(currentServerAddress);
			if (seenKeys.add(currentKey)) {
				final RouteTextureServerSetting matched = consumeSavedSetting(saved, consumedSaved, currentServerAddress);
				final RouteTextureServerSetting setting = matched != null
						? copySettingWithAddress(matched, currentServerAddress)
						: new RouteTextureServerSetting(currentServerAddress, false, "", RouteTextureProxyMode.DIRECT, "");
				rows.add(0, new ServerRow(currentDisplayName, true, true, setting));
			}
		}

		// Append any extra custom settings saved in mtr.json that are not in the in-game server list
		for (int i = 0; i < saved.size(); i++) {
			if (consumedSaved.contains(i)) continue;
			final RouteTextureServerSetting s = saved.get(i);
			if (s == null || s.getServerAddress().isEmpty()) continue;
			rows.add(new ServerRow("Custom", false, matchesAddress(currentServerAddress, s.getServerAddress()), copySettingWithAddress(s, s.getServerAddress())));
		}
	}

	private void selectInitialRow() {
		if (rows.isEmpty()) {
			selectedIndex = -1;
			return;
		}
		for (int i = 0; i < rows.size(); i++) {
			if (rows.get(i).isCurrent) {
				selectedIndex = i;
				return;
			}
		}
		for (int i = 0; i < rows.size(); i++) {
			if (rows.get(i).setting.getEnabled()) {
				selectedIndex = i;
				return;
			}
		}
		selectedIndex = 0;
	}

	@Override
	protected void init2() {
		super.init2();
		computeLayout();

		final int leftBtnY = listY + listH + 4;
		final int leftHalf = (listW - 4) / 2;
		IDrawing.setPositionAndWidth(buttonAddCustom, listX, leftBtnY, leftHalf);
		IDrawing.setPositionAndWidth(buttonRemoveOrReset, listX + leftHalf + 4, leftBtnY, listW - leftHalf - 4);

		int y = headerBottom + 13;
		IDrawing.setPositionAndWidth(checkboxEnable, rightX, y, rightW);

		y += 33;
		IDrawing.setPositionAndWidth(textFieldServerAddress, rightX, y, rightW);

		y += 32;
		IDrawing.setPositionAndWidth(textFieldResourceAddress, rightX, y, rightW);

		y += 32;
		IDrawing.setPositionAndWidth(buttonProxyMode, rightX, y, rightW);

		y += 32;
		IDrawing.setPositionAndWidth(textFieldProxyAddress, rightX, y, rightW);

		final int footerY = height - 24;
		final int saveW = 110;
		final int cancelW = 76;
		final int footerStart = (width - (saveW + cancelW + 8)) / 2;
		IDrawing.setPositionAndWidth(buttonSave, footerStart, footerY, saveW);
		IDrawing.setPositionAndWidth(buttonCancel, footerStart + saveW + 8, footerY, cancelW);

		addChild(new ClickableWidget(buttonAddCustom));
		addChild(new ClickableWidget(buttonRemoveOrReset));
		addChild(new ClickableWidget(checkboxEnable));
		addChild(new ClickableWidget(textFieldServerAddress));
		addChild(new ClickableWidget(textFieldResourceAddress));
		addChild(new ClickableWidget(buttonProxyMode));
		addChild(new ClickableWidget(textFieldProxyAddress));
		addChild(new ClickableWidget(buttonSave));
		addChild(new ClickableWidget(buttonCancel));

		ensureSelectedVisible();
		loadSelectedFields();
	}

	private void computeLayout() {
		final int contentW = Math.min(480, Math.max(290, width - 20));
		final int contentLeft = (width - contentW) / 2;
		headerBottom = 32;
		final int footerTop = height - 28;
		listW = Math.min(188, Math.max(122, contentW * 40 / 100));
		listX = contentLeft;
		listY = headerBottom;
		listH = Math.max(ROW_HEIGHT * 2, footerTop - headerBottom - 26);
		rightX = listX + listW + 10;
		rightW = contentW - listW - 10;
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
		computeLayout();

		graphicsHolder.drawCenteredText("Server Processed Resource & Proxy Settings", width / 2, 6, ARGB_WHITE);
		final String subtitle = currentServerAddress.isEmpty()
				? "In-game server list: toggle ON/OFF and type per-server URL / proxy"
				: "Connected: " + currentServerAddress + "  |  Click ON/OFF or edit fields";
		graphicsHolder.drawCenteredText(subtitle, width / 2, 18, ARGB_LIGHT_GRAY);

		renderServerListPane(graphicsHolder, mouseX, mouseY);
		renderEditorLabels(graphicsHolder);

		super.render(graphicsHolder, mouseX, mouseY, delta);
	}

	private void renderServerListPane(GraphicsHolder graphicsHolder, int mouseX, int mouseY) {
		final GuiDrawing drawing = new GuiDrawing(graphicsHolder);
		drawing.beginDrawingRectangle();
		// Outer border & background
		drawing.drawRectangle(listX - 1, listY - 1, listX + listW + 1, listY + listH + 1, 0xFF5A5A5A);
		drawing.drawRectangle(listX, listY, listX + listW, listY + listH, 0xAA0D0D0D);

		final int visibleCount = getVisibleRowCount();
		clampScroll(visibleCount);

		final boolean hasScrollbar = rows.size() > visibleCount;
		final int innerW = hasScrollbar ? listW - 7 : listW - 2;

		for (int slot = 0; slot < visibleCount; slot++) {
			final int index = scrollOffset + slot;
			if (index >= rows.size()) break;
			final ServerRow row = rows.get(index);
			final int ry = listY + 1 + slot * ROW_HEIGHT;
			final boolean isSelected = index == selectedIndex;
			final boolean isHovered = mouseX >= listX + 1 && mouseX < listX + 1 + innerW && mouseY >= ry && mouseY < ry + ROW_HEIGHT - 1;

			final int rowBg = isSelected ? 0xCC244675 : (isHovered ? 0x88323232 : 0x441A1A1A);
			drawing.drawRectangle(listX + 1, ry, listX + 1 + innerW, ry + ROW_HEIGHT - 1, rowBg);
			if (isSelected) {
				drawing.drawRectangle(listX + 1, ry, listX + 3, ry + ROW_HEIGHT - 1, 0xFF6BA8FF);
			}

			// ON / OFF pill
			final int px = listX + PILL_X_OFFSET;
			final int py = ry + (ROW_HEIGHT - PILL_HEIGHT) / 2;
			final boolean enabled = row.setting.getEnabled();
			drawing.drawRectangle(px - 1, py - 1, px + PILL_WIDTH + 1, py + PILL_HEIGHT + 1, enabled ? 0xFF55FF88 : 0xFF666666);
			drawing.drawRectangle(px, py, px + PILL_WIDTH, py + PILL_HEIGHT, enabled ? 0xFF1F6E3D : 0xFF2B2B2B);
		}

		// Vertical scrollbar
		if (hasScrollbar) {
			final int trackX = listX + listW - 5;
			final int trackTop = listY + 2;
			final int trackH = listH - 4;
			drawing.drawRectangle(trackX, trackTop, trackX + 3, trackTop + trackH, 0x66444444);
			final int thumbH = Math.max(14, trackH * visibleCount / rows.size());
			final int maxScroll = Math.max(1, rows.size() - visibleCount);
			final int thumbY = trackTop + (trackH - thumbH) * scrollOffset / maxScroll;
			drawing.drawRectangle(trackX, thumbY, trackX + 3, thumbY + thumbH, 0xFFBBBBBB);
		}
		drawing.finishDrawingRectangle();

		// Draw text over rectangles
		if (rows.isEmpty()) {
			graphicsHolder.drawCenteredText("No servers in list", listX + listW / 2, listY + listH / 2 - 10, ARGB_LIGHT_GRAY);
			graphicsHolder.drawCenteredText("Click + Custom", listX + listW / 2, listY + listH / 2 + 2, 0xFF888888);
			return;
		}

		final int textX = listX + PILL_X_OFFSET + PILL_WIDTH + 5;
		final int maxTextW = Math.max(20, (hasScrollbar ? listW - 8 : listW - 3) - (PILL_X_OFFSET + PILL_WIDTH + 7));
		for (int slot = 0; slot < visibleCount; slot++) {
			final int index = scrollOffset + slot;
			if (index >= rows.size()) break;
			final ServerRow row = rows.get(index);
			final int ry = listY + 1 + slot * ROW_HEIGHT;
			final boolean enabled = row.setting.getEnabled();

			final String pillText = enabled ? "ON" : "OFF";
			final int pillTextW = GraphicsHolder.getTextWidth(pillText);
			final int px = listX + PILL_X_OFFSET + (PILL_WIDTH - pillTextW) / 2;
			final int py = ry + (ROW_HEIGHT - TEXT_HEIGHT) / 2 + 1;
			graphicsHolder.drawText(TextHelper.literal(pillText), px, py, enabled ? 0xFFCCFFDD : 0xFFAAAAAA, false, GraphicsHolder.getDefaultLight());

			final String namePrefix = row.isCurrent ? "* " : "";
			final String title = truncateToWidth(namePrefix + row.displayName, maxTextW);
			final String addr = row.setting.getServerAddress().isEmpty() ? "(type server address)" : truncateToWidth(row.setting.getServerAddress(), maxTextW);
			graphicsHolder.drawText(TextHelper.literal(title), textX, ry + 3, enabled ? ARGB_WHITE : 0xFFCCCCCC, false, GraphicsHolder.getDefaultLight());
			graphicsHolder.drawText(TextHelper.literal(addr), textX, ry + 14, row.isCurrent ? 0xFF88DDFF : 0xFF999999, false, GraphicsHolder.getDefaultLight());
		}
	}

	private void renderEditorLabels(GraphicsHolder graphicsHolder) {
		final ServerRow selected = getSelectedRow();
		if (selected == null) {
			graphicsHolder.drawText(TextHelper.literal("Select a server on the left or click + Custom"), rightX, headerBottom + 16, ARGB_LIGHT_GRAY, false, GraphicsHolder.getDefaultLight());
			return;
		}

		final String sourceTag = selected.fromServerList
				? (selected.isCurrent ? " [Current / Server List]" : " [In-game Server List]")
				: " [Custom]";
		final String heading = truncateToWidth(selected.displayName + sourceTag, rightW);
		graphicsHolder.drawText(TextHelper.literal(heading), rightX, headerBottom, 0xFFFFDD88, false, GraphicsHolder.getDefaultLight());

		final int yAddrLabel = headerBottom + 36;
		final String addrLabel = selected.fromServerList ? "Server Address (from in-game server list)" : "Server Address (host or host:port)";
		graphicsHolder.drawText(TextHelper.literal(truncateToWidth(addrLabel, rightW)), rightX, yAddrLabel, ARGB_WHITE, false, GraphicsHolder.getDefaultLight());

		final int yUrlLabel = yAddrLabel + 32;
		graphicsHolder.drawText(TextHelper.literal(truncateToWidth("Server Processed Resource Address (blank = default)", rightW)), rightX, yUrlLabel, ARGB_WHITE, false, GraphicsHolder.getDefaultLight());

		final int yProxyModeLabel = yUrlLabel + 32;
		graphicsHolder.drawText(TextHelper.literal("HTTP Proxy Mode"), rightX, yProxyModeLabel, ARGB_WHITE, false, GraphicsHolder.getDefaultLight());

		final int yProxyAddrLabel = yProxyModeLabel + 32;
		final RouteTextureProxyMode mode = selected.setting.getHttpProxyMode();
		if (mode == RouteTextureProxyMode.ALLOW_HTTP_PROXY) {
			graphicsHolder.drawText(TextHelper.literal(truncateToWidth("HTTP Proxy Address (host:port)", rightW)), rightX, yProxyAddrLabel, ARGB_WHITE, false, GraphicsHolder.getDefaultLight());
		} else if (mode == RouteTextureProxyMode.SYSTEM_IE) {
			graphicsHolder.drawText(TextHelper.literal("Detected System / IE Proxy:"), rightX, yProxyAddrLabel, ARGB_LIGHT_GRAY, false, GraphicsHolder.getDefaultLight());
			graphicsHolder.drawText(TextHelper.literal(truncateToWidth(detectedSystemProxy, rightW)), rightX, yProxyAddrLabel + 12, 0xFF88FFAA, false, GraphicsHolder.getDefaultLight());
		} else {
			graphicsHolder.drawText(TextHelper.literal("Direct connection (no HTTP proxy)"), rightX, yProxyAddrLabel + 4, 0xFF999999, false, GraphicsHolder.getDefaultLight());
		}

		if (!validationHint.isEmpty()) {
			graphicsHolder.drawText(TextHelper.literal(truncateToWidth(validationHint, rightW)), rightX, yProxyAddrLabel + 32, 0xFFFF8866, false, GraphicsHolder.getDefaultLight());
		}
	}

	@Override
	public boolean mouseClicked2(double mouseX, double mouseY, int button) {
		if (button == 0 && mouseX >= listX && mouseX <= listX + listW && mouseY >= listY && mouseY <= listY + listH) {
			final int visibleCount = getVisibleRowCount();
			final int slot = (int) ((mouseY - (listY + 1)) / ROW_HEIGHT);
			final int index = scrollOffset + slot;
			if (slot >= 0 && slot < visibleCount && index >= 0 && index < rows.size()) {
				final int ry = listY + 1 + slot * ROW_HEIGHT;
				final int px = listX + PILL_X_OFFSET;
				final int py = ry + (ROW_HEIGHT - PILL_HEIGHT) / 2;
				final boolean clickedPill = mouseX >= px - 2 && mouseX <= px + PILL_WIDTH + 2 && mouseY >= py - 2 && mouseY <= py + PILL_HEIGHT + 2;
				selectRow(index);
				if (clickedPill) {
					final ServerRow row = rows.get(index);
					row.setting.setEnabled(!row.setting.getEnabled());
					dirty = true;
					loadSelectedFields();
				}
				return true;
			}
		}
		return super.mouseClicked2(mouseX, mouseY, button);
	}

	@Override
	public boolean mouseScrolled2(double mouseX, double mouseY, double amount) {
		if (mouseX >= listX && mouseX <= listX + listW && mouseY >= listY && mouseY <= listY + listH) {
			final int visibleCount = getVisibleRowCount();
			if (rows.size() > visibleCount) {
				scrollOffset += amount > 0 ? -1 : 1;
				clampScroll(visibleCount);
				return true;
			}
		}
		return super.mouseScrolled2(mouseX, mouseY, amount);
	}

	@Override
	public void onClose2() {
		saveAndClose();
	}

	private void saveAndClose() {
		captureSelectedFields();
		final List<RouteTextureServerSetting> toPersist = new ArrayList<>();
		for (final ServerRow row : rows) {
			final RouteTextureServerSetting s = row.setting;
			if (s.getServerAddress().isEmpty()) continue;
			final boolean hasTypedInfo = !s.getPublicBaseUrlOverride().isEmpty()
					|| s.getHttpProxyMode() != RouteTextureProxyMode.DIRECT
					|| !s.getHttpProxyAddress().isEmpty();
			if (s.getEnabled() || hasTypedInfo || !row.fromServerList) {
				toPersist.add(copySettingWithAddress(s, s.getServerAddress()));
			}
		}
		client.setRouteTextureServerSettings(toPersist);
		Config.save();
		if (dirty) {
			ClientRouteAssetManager.getInstance().onServerSettingsChanged();
		}
		super.onClose2();
	}

	private void addCustomRow() {
		captureSelectedFields();
		rows.add(new ServerRow("Custom", false, false, new RouteTextureServerSetting("", true, "", RouteTextureProxyMode.DIRECT, "")));
		selectedIndex = rows.size() - 1;
		dirty = true;
		ensureSelectedVisible();
		loadSelectedFields();
	}

	private void removeOrResetSelectedRow() {
		final ServerRow row = getSelectedRow();
		if (row == null) return;
		if (row.fromServerList) {
			row.setting.setEnabled(false);
			row.setting.setPublicBaseUrlOverride("");
			row.setting.setHttpProxyMode(RouteTextureProxyMode.DIRECT);
			row.setting.setHttpProxyAddress("");
			dirty = true;
			loadSelectedFields();
		} else {
			rows.remove(selectedIndex);
			if (rows.isEmpty()) {
				selectedIndex = -1;
			} else if (selectedIndex >= rows.size()) {
				selectedIndex = rows.size() - 1;
			}
			dirty = true;
			ensureSelectedVisible();
			loadSelectedFields();
		}
	}

	private void selectRow(int nextIndex) {
		if (rows.isEmpty()) return;
		captureSelectedFields();
		selectedIndex = Math.max(0, Math.min(rows.size() - 1, nextIndex));
		ensureSelectedVisible();
		loadSelectedFields();
	}

	private void cycleProxyMode() {
		final ServerRow row = getSelectedRow();
		if (row == null) return;
		captureSelectedFields();
		final RouteTextureProxyMode nextMode = row.setting.getHttpProxyMode().next();
		row.setting.setHttpProxyMode(nextMode);
		if (nextMode != RouteTextureProxyMode.DIRECT && !row.setting.getEnabled()) {
			row.setting.setEnabled(true);
		}
		if (nextMode == RouteTextureProxyMode.SYSTEM_IE) {
			detectedSystemProxy = proxyResolver.describeSystemProxy();
		}
		dirty = true;
		loadSelectedFields();
	}

	private void loadSelectedFields() {
		loadingFields = true;
		try {
			final ServerRow row = getSelectedRow();
			if (row == null) {
				checkboxEnable.setChecked(false);
				textFieldServerAddress.setText2("");
				textFieldResourceAddress.setText2("");
				textFieldProxyAddress.setText2("");
			} else {
				checkboxEnable.setChecked(row.setting.getEnabled());
				textFieldServerAddress.setText2(row.setting.getServerAddress());
				textFieldResourceAddress.setText2(row.setting.getPublicBaseUrlOverride());
				textFieldProxyAddress.setText2(row.setting.getHttpProxyAddress());
			}
		} finally {
			loadingFields = false;
		}
		updateControlsState();
		updateValidationHint();
	}

	private void captureSelectedFields() {
		if (loadingFields) return;
		final ServerRow row = getSelectedRow();
		if (row == null) return;
		final String newServer = row.fromServerList
				? row.setting.getServerAddress()
				: RouteTextureServerSetting.normalizeServerAddress(textFieldServerAddress.getText2());
		final String newUrl = textFieldResourceAddress.getText2().trim();
		final String newProxy = textFieldProxyAddress.getText2().trim();
		final boolean urlChanged = !newUrl.equals(row.setting.getPublicBaseUrlOverride());
		final boolean proxyChanged = !newProxy.equals(row.setting.getHttpProxyAddress());
		final boolean serverChanged = !newServer.equals(row.setting.getServerAddress());
		if (serverChanged || urlChanged || proxyChanged) {
			row.setting.setServerAddress(newServer);
			row.setting.setPublicBaseUrlOverride(newUrl);
			row.setting.setHttpProxyAddress(newProxy);
			// Auto-enable when the user types info into an inactive server row
			if (!row.setting.getEnabled() && ((urlChanged && !newUrl.isEmpty()) || (proxyChanged && !newProxy.isEmpty()))) {
				row.setting.setEnabled(true);
				loadingFields = true;
				try {
					checkboxEnable.setChecked(true);
				} finally {
					loadingFields = false;
				}
			}
			dirty = true;
		}
		updateValidationHint();
	}

	private void updateControlsState() {
		final ServerRow row = getSelectedRow();
		final boolean hasRow = row != null;
		buttonRemoveOrReset.active = hasRow;
		buttonRemoveOrReset.setMessage2(new Text(TextHelper.literal(hasRow && !row.fromServerList ? "- Remove" : "Reset").data));

		checkboxEnable.visible = hasRow;
		checkboxEnable.active = hasRow;

		textFieldServerAddress.visible = hasRow;
		textFieldServerAddress.active = hasRow && !row.fromServerList;

		textFieldResourceAddress.visible = hasRow;
		textFieldResourceAddress.active = hasRow;

		buttonProxyMode.visible = hasRow;
		buttonProxyMode.active = hasRow;

		final boolean allowCustomProxy = hasRow && row.setting.getHttpProxyMode() == RouteTextureProxyMode.ALLOW_HTTP_PROXY;
		textFieldProxyAddress.visible = allowCustomProxy;
		textFieldProxyAddress.active = allowCustomProxy;

		if (hasRow) {
			buttonProxyMode.setMessage2(row.setting.getHttpProxyMode().translationKey.getText());
		} else {
			buttonProxyMode.setMessage2(new Text(TextHelper.literal("-").data));
		}
	}

	private void updateValidationHint() {
		final ServerRow row = getSelectedRow();
		if (row == null) {
			validationHint = "";
			return;
		}
		final String resourceUrl = row.setting.getPublicBaseUrlOverride();
		if (!resourceUrl.isEmpty() && !isValidResourceUrl(resourceUrl)) {
			validationHint = "Invalid resource URL (must be http:// or https:// without credentials)";
			return;
		}
		if (row.setting.getHttpProxyMode() == RouteTextureProxyMode.ALLOW_HTTP_PROXY
				&& !row.setting.getHttpProxyAddress().isEmpty()
				&& ClientRouteAssetProxyResolver.parseProxyAddress(row.setting.getHttpProxyAddress()) == null) {
			validationHint = "Invalid HTTP proxy (use host:port, e.g. 127.0.0.1:7890)";
			return;
		}
		validationHint = "";
	}

	private int getVisibleRowCount() {
		return Math.max(1, (listH - 2) / ROW_HEIGHT);
	}

	private void clampScroll(int visibleCount) {
		final int maxScroll = Math.max(0, rows.size() - visibleCount);
		if (scrollOffset < 0) scrollOffset = 0;
		if (scrollOffset > maxScroll) scrollOffset = maxScroll;
	}

	private void ensureSelectedVisible() {
		if (selectedIndex < 0) return;
		final int visibleCount = getVisibleRowCount();
		if (selectedIndex < scrollOffset) {
			scrollOffset = selectedIndex;
		} else if (selectedIndex >= scrollOffset + visibleCount) {
			scrollOffset = selectedIndex - visibleCount + 1;
		}
		clampScroll(visibleCount);
	}

	@Nullable
	private ServerRow getSelectedRow() {
		return selectedIndex >= 0 && selectedIndex < rows.size() ? rows.get(selectedIndex) : null;
	}

	private static String truncateToWidth(String text, int maxWidth) {
		if (text == null || text.isEmpty() || maxWidth <= 8) return "";
		if (GraphicsHolder.getTextWidth(text) <= maxWidth) return text;
		final String ellipsis = "...";
		final int ellipsisW = GraphicsHolder.getTextWidth(ellipsis);
		int end = text.length();
		while (end > 0 && GraphicsHolder.getTextWidth(text.substring(0, end)) + ellipsisW > maxWidth) {
			end--;
		}
		return text.substring(0, end) + ellipsis;
	}

	@Nullable
	private static RouteTextureServerSetting consumeSavedSetting(List<RouteTextureServerSetting> saved, Set<Integer> consumed, String normalizedAddress) {
		final String stripped = RouteTextureServerSetting.stripDefaultPort(normalizedAddress);
		for (int i = 0; i < saved.size(); i++) {
			if (consumed.contains(i)) continue;
			final RouteTextureServerSetting s = saved.get(i);
			if (s != null && normalizedAddress.equals(s.getServerAddress())) {
				consumed.add(i);
				return s;
			}
		}
		for (int i = 0; i < saved.size(); i++) {
			if (consumed.contains(i)) continue;
			final RouteTextureServerSetting s = saved.get(i);
			if (s != null && stripped.equals(RouteTextureServerSetting.stripDefaultPort(s.getServerAddress()))) {
				consumed.add(i);
				return s;
			}
		}
		return null;
	}

	private static RouteTextureServerSetting copySettingWithAddress(RouteTextureServerSetting source, String address) {
		return new RouteTextureServerSetting(
				address,
				source.getEnabled(),
				source.getPublicBaseUrlOverride(),
				source.getHttpProxyMode(),
				source.getHttpProxyAddress()
		);
	}

	private static boolean matchesAddress(String a, String b) {
		if (a == null || b == null || a.isEmpty() || b.isEmpty()) return false;
		return a.equals(b) || RouteTextureServerSetting.stripDefaultPort(a).equals(RouteTextureServerSetting.stripDefaultPort(b));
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

	private static final class ServerRow {
		final String displayName;
		final boolean fromServerList;
		final boolean isCurrent;
		final RouteTextureServerSetting setting;

		ServerRow(String displayName, boolean fromServerList, boolean isCurrent, RouteTextureServerSetting setting) {
			this.displayName = displayName;
			this.fromServerList = fromServerList;
			this.isCurrent = isCurrent;
			this.setting = setting;
		}
	}
}
