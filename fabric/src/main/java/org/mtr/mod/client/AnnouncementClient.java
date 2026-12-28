package org.mtr.mod.client;

import com.mojang.text2speech.Narrator;
import org.mtr.libraries.it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.mtr.mapping.holder.ClientPlayerEntity;
import org.mtr.mapping.holder.MinecraftClient;
import org.mtr.mapping.holder.Style;
import org.mtr.mapping.holder.Text;
import org.mtr.mapping.holder.TextColor;
import org.mtr.mapping.holder.TextFormatting;
import org.mtr.mapping.mapper.TextHelper;
import org.mtr.mod.Init;
import org.mtr.mod.InitClient;
import org.mtr.mod.announcement.AnnouncementClipStore;
import org.mtr.mod.announcement.AnnouncementFacts;
import org.mtr.mod.announcement.AnnouncementManager;
import org.mtr.mod.announcement.SpeechAudio;
import org.mtr.mod.config.Config;
import org.mtr.mod.data.VehicleExtension;
import org.mtr.mod.packet.PacketAnnouncementClip;
import org.mtr.mod.packet.PacketRequestAnnouncement;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Shows and plays the announcements of the server while the player is riding. All methods run on the client thread.
 */
public final class AnnouncementClient {

	private boolean isServerSupported;
	private long requestId;
	private long vehicleId;
	private long lastRidingMillis;
	private long voiceMillis;
	private long nextClipMillis;
	private int gapMillis;
	private AnnouncementClipStore clipStore;
	private VoicePlayer voicePlayer = VoicePlayer.NONE;
	private final ObjectArrayList<AnnouncementManager.Clip> clips = new ObjectArrayList<>();
	private final Set<String> missingHashes = new HashSet<>();
	private final Random random = new Random();

	public static final AnnouncementClient INSTANCE = new AnnouncementClient();

	private static final int STOP_MARGIN_MILLIS = 1500;
	private static final int DOWNLOAD_TIMEOUT_MILLIS = 20000;
	private static final int LEFT_VEHICLE_MILLIS = 1000;
	private static final long MAX_STORED_BYTES = 256L << 20;

	private AnnouncementClient() {
	}

	public void setVoicePlayer(VoicePlayer voicePlayer) {
		this.voicePlayer = voicePlayer;
	}

	/**
	 * @return whether the server makes the announcement; if not, the game has to
	 */
	public boolean announce(long vehicleId, long routeId, long throughRouteId, long stationId, long platformId) {
		if (!isServerSupported) {
			return false;
		}
		stopVoice();
		this.vehicleId = vehicleId;
		requestId = random.nextLong() | 1;
		final boolean includeVoice = Config.getClient().getTextToSpeechAnnouncements();
		if (stationId != 0 && (includeVoice || Config.getClient().getChatAnnouncements())) {
			InitClient.REGISTRY_CLIENT.sendPacketToServer(new PacketRequestAnnouncement(requestId, routeId, throughRouteId, stationId, platformId, includeVoice));
		}
		return true;
	}

	public void handleAnnouncement(long requestId, List<AnnouncementFacts.Message> messages, String narration, int gapMillis, List<AnnouncementManager.Clip> clips) {
		isServerSupported = true;
		if (requestId == 0 || requestId != this.requestId) {
			return;
		}

		final ClientPlayerEntity clientPlayerEntity = MinecraftClient.getInstance().getPlayerMapped();
		if (clientPlayerEntity != null && Config.getClient().getChatAnnouncements()) {
			messages.forEach(message -> clientPlayerEntity.sendMessage(new Text((message.color == null ? TextHelper.literal(message.text) : TextHelper.append(
					TextHelper.setStyle(TextHelper.literal("-"), Style.getEmptyMapped().withColor(TextColor.fromRgb(message.color))),
					TextHelper.setStyle(TextHelper.literal(" " + message.text), Style.getEmptyMapped().withColor(TextFormatting.getWhiteMapped()))
			)).data), false));
		}

		if (Config.getClient().getTextToSpeechAnnouncements()) {
			if (!narration.isEmpty()) {
				Narrator.getNarrator().say(narration, true);
			}
			if (!clips.isEmpty()) {
				stopVoice();
				voiceMillis = System.currentTimeMillis();
				this.gapMillis = gapMillis;
				this.clips.addAll(clips);
				clips.forEach(clip -> {
					if (getClipStore().get(clip.hash) == null && missingHashes.add(clip.hash)) {
						InitClient.REGISTRY_CLIENT.sendPacketToServer(new PacketAnnouncementClip(clip.hash));
					}
				});
			}
		}
	}

	public void handleClip(String hash, byte[] bytes) {
		if (missingHashes.contains(hash)) {
			try {
				SpeechAudio.decode(bytes);
				getClipStore().put(hash, bytes);
				missingHashes.remove(hash);
			} catch (IOException | IllegalArgumentException e) {
				Init.LOGGER.error("Unable to save an announcement clip", e);
				stopVoice();
			}
		}
	}

	/**
	 * Called every tick for the vehicle the player is riding.
	 */
	public void tickRiding(VehicleExtension vehicle) {
		if (vehicle.getId() != vehicleId) {
			return;
		}
		final long currentMillis = System.currentTimeMillis();
		lastRidingMillis = currentMillis;

		// The voice must never still be talking about the next stop when the vehicle is there
		if (vehicle.persistentVehicleData.getDoorValue() > 0 && (voicePlayer.isPlaying() || !clips.isEmpty())) {
			stopVoice();
		}

		if (!clips.isEmpty()) {
			if (!missingHashes.isEmpty()) {
				if (currentMillis - voiceMillis > DOWNLOAD_TIMEOUT_MILLIS) {
					stopVoice();
				}
			} else if (voicePlayer.isPlaying()) {
				nextClipMillis = currentMillis + gapMillis;
			} else if (currentMillis >= nextClipMillis) {
				final AnnouncementManager.Clip clip = clips.remove(0);
				if (clip.millis + STOP_MARGIN_MILLIS <= vehicle.estimateMillisToNextStop()) {
					try {
						final byte[] bytes = getClipStore().get(clip.hash);
						if (bytes != null) {
							voicePlayer.play(SpeechAudio.decode(bytes));
							nextClipMillis = currentMillis + gapMillis;
						}
					} catch (IOException e) {
						Init.LOGGER.error("Unable to play an announcement clip", e);
					}
				} else {
					clips.clear();
				}
			}
		}
	}

	public void tick() {
		if ((!clips.isEmpty() || voicePlayer.isPlaying()) && System.currentTimeMillis() - lastRidingMillis > LEFT_VEHICLE_MILLIS) {
			stopVoice();
		}
	}

	public void onDisconnect() {
		stopVoice();
		isServerSupported = false;
		requestId = 0;
	}

	private void stopVoice() {
		clips.clear();
		missingHashes.clear();
		nextClipMillis = 0;
		voicePlayer.stop();
	}

	private AnnouncementClipStore getClipStore() {
		if (clipStore == null) {
			clipStore = new AnnouncementClipStore(MinecraftClient.getInstance().getRunDirectoryMapped().toPath().resolve("mtr-announcements"), MAX_STORED_BYTES);
			try {
				clipStore.prune();
			} catch (IOException e) {
				Init.LOGGER.error("Unable to delete old announcement clips", e);
			}
		}
		return clipStore;
	}

	/**
	 * Plays one voice at a time.
	 */
	public interface VoicePlayer {

		VoicePlayer NONE = new VoicePlayer() {
			@Override
			public void play(SpeechAudio speechAudio) {
			}

			@Override
			public boolean isPlaying() {
				return false;
			}

			@Override
			public void stop() {
			}
		};

		void play(SpeechAudio speechAudio);

		boolean isPlaying();

		void stop();
	}
}
