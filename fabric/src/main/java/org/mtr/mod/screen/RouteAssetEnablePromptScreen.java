package org.mtr.mod.screen;

import org.mtr.mapping.holder.ClickableWidget;
import org.mtr.mapping.holder.Identifier;
import org.mtr.mapping.holder.MinecraftClient;
import org.mtr.mapping.holder.Screen;
import org.mtr.mapping.mapper.ButtonWidgetExtension;
import org.mtr.mapping.mapper.GraphicsHolder;
import org.mtr.mapping.mapper.GuiDrawing;
import org.mtr.mapping.mapper.ScreenExtension;
import org.mtr.mapping.mapper.TextHelper;
import org.mtr.mod.Init;
import org.mtr.mod.client.DynamicTextureCache;
import org.mtr.mod.client.IDrawing;
import org.mtr.mod.client.asset.ClientRouteAssetManager;
import org.mtr.mod.config.Client;
import org.mtr.mod.config.Config;
import org.mtr.mod.data.IGui;

import java.util.Objects;

/**
 * Full-screen prompt shown when joining a multiplayer server running MTR while client-side
 * server-rendered route textures ("server side graph") are disabled or bypassed by resolution > 3.
 */
public final class RouteAssetEnablePromptScreen extends ScreenExtension implements IGui {

	private static final Identifier LOGO = new Identifier(Init.MOD_ID, "textures/gui/gfr_logo.png");
	private static final int LOGO_SIZE = 64;
	private static final float LOGO_ASPECT = 204F / 193F;
	private static final int BACKGROUND_COLOR = 0xFF111418;
	private static final int CARD_BG_COLOR = 0xFF1B2027;
	private static final int CARD_BORDER_COLOR = 0xFF3A4452;
	private static final int TITLE_COLOR = 0xFFFFFFFF;
	private static final int BODY_COLOR = 0xFFD0D6DC;
	private static final int HIGHLIGHT_COLOR = 0xFF77DDFF;
	private static final int HINT_COLOR = 0xFF8A949E;

	private final ClientRouteAssetManager.EnablePromptContext context;
	private final ButtonWidgetExtension buttonEnableNow;
	private final ButtonWidgetExtension buttonNotNow;
	private final ButtonWidgetExtension buttonServerSettings;

	public RouteAssetEnablePromptScreen(ClientRouteAssetManager.EnablePromptContext context) {
		super();
		this.context = Objects.requireNonNull(context, "context");
		buttonEnableNow = new ButtonWidgetExtension(0, 0, 0, SQUARE_SIZE, TextHelper.literal("开启并立即生效 / Enable Now"), button -> enableAndApplyNow());
		buttonNotNow = new ButtonWidgetExtension(0, 0, 0, SQUARE_SIZE, TextHelper.literal("暂不开启 / Not Now"), button -> onClose2());
		buttonServerSettings = new ButtonWidgetExtension(0, 0, 0, SQUARE_SIZE, TextHelper.literal("服务器资源与代理设置... / Server Settings"), button ->
				MinecraftClient.getInstance().openScreen(new Screen(new RouteTextureServersScreen(this)))
		);
	}

	@Override
	protected void init2() {
		super.init2();
		final int cardWidth = Math.min(380, Math.max(240, width - 32));
		final int cardHeight = Math.min(210, Math.max(176, height - 24));
		final int cardTop = (height - cardHeight) / 2;

		final int primaryRowY = cardTop + cardHeight - 54;
		final int halfW = (cardWidth - 36) / 2;
		final int leftBtnX = (width - (halfW * 2 + 8)) / 2;
		IDrawing.setPositionAndWidth(buttonEnableNow, leftBtnX, primaryRowY, halfW);
		IDrawing.setPositionAndWidth(buttonNotNow, leftBtnX + halfW + 8, primaryRowY, halfW);

		final int settingsW = Math.min(240, cardWidth - 32);
		IDrawing.setPositionAndWidth(buttonServerSettings, (width - settingsW) / 2, primaryRowY + 26, settingsW);

		addChild(new ClickableWidget(buttonEnableNow));
		addChild(new ClickableWidget(buttonNotNow));
		addChild(new ClickableWidget(buttonServerSettings));
	}

	@Override
	public void render(GraphicsHolder graphicsHolder, int mouseX, int mouseY, float delta) {
		final GuiDrawing guiDrawing = new GuiDrawing(graphicsHolder);
		guiDrawing.beginDrawingRectangle();
		guiDrawing.drawRectangle(0, 0, width, height, BACKGROUND_COLOR);

		final int cardWidth = Math.min(380, Math.max(240, width - 32));
		final int cardHeight = Math.min(210, Math.max(176, height - 24));
		final int cardLeft = (width - cardWidth) / 2;
		final int cardTop = (height - cardHeight) / 2;

		guiDrawing.drawRectangle(cardLeft - 1, cardTop - 1, cardLeft + cardWidth + 1, cardTop + cardHeight + 1, CARD_BORDER_COLOR);
		guiDrawing.drawRectangle(cardLeft, cardTop, cardLeft + cardWidth, cardTop + cardHeight, CARD_BG_COLOR);
		guiDrawing.finishDrawingRectangle();

		final int logoSize = Math.min(LOGO_SIZE, Math.max(28, cardHeight / 4));
		final float logoWidth = logoSize * LOGO_ASPECT;
		final float logoX = (width - logoWidth) / 2F;
		final float logoY = cardTop + 12;
		guiDrawing.beginDrawingTexture(LOGO);
		guiDrawing.drawTexture(logoX, logoY, logoX + logoWidth, logoY + logoSize, 0, 0, 1, 1);
		guiDrawing.finishDrawingTexture();

		int textY = (int) (logoY + logoSize + 10);
		graphicsHolder.drawCenteredText("检测到 MTR 服务器 · 未开启服务端路线图", width / 2, textY, TITLE_COLOR);
		textY += 14;
		graphicsHolder.drawCenteredText("Server: " + context.getServerAddress(), width / 2, textY, HIGHLIGHT_COLOR);
		textY += 14;

		final String reasonLine;
		if (context.isFeatureDisabled() && context.isResolutionTooHigh()) {
			reasonLine = String.format("服务端路线贴图已关闭，且动态分辨率(%d) > 3（仅本地渲染）", context.getCurrentResolution());
		} else if (context.isFeatureDisabled()) {
			reasonLine = "你的「服务端路线贴图 (Server-Side Graph)」当前为关闭状态";
		} else {
			reasonLine = String.format("当前动态贴图分辨率为 %d（高于 3 会强制本地渲染，开启将自动调为 3）", context.getCurrentResolution());
		}
		graphicsHolder.drawCenteredText(reasonLine, width / 2, textY, BODY_COLOR);
		textY += 14;
		graphicsHolder.drawCenteredText("是否立即开启？开启后无需重进服务器，即时同步服务端预渲染路线图", width / 2, textY, HINT_COLOR);

		super.render(graphicsHolder, mouseX, mouseY, delta);
	}

	private void enableAndApplyNow() {
		final Client client = Config.getClient();
		client.setServerRouteTexturesEnabled(true);
		boolean variantChanged = false;
		if (client.getDynamicTextureResolution() > 3) {
			client.setDynamicTextureResolution(3);
			variantChanged = true;
		}
		Config.save();
		if (variantChanged) {
			DynamicTextureCache.instance.onRouteVariantChanged();
		}
		MinecraftClient.getInstance().openScreen(null);
		ClientRouteAssetManager.getInstance().onServerSettingsChanged();
	}

	@Override
	public void onClose2() {
		MinecraftClient.getInstance().openScreen(null);
	}

	@Override
	public boolean isPauseScreen2() {
		return false;
	}

	@Override
	public boolean shouldCloseOnEsc2() {
		return true;
	}
}
