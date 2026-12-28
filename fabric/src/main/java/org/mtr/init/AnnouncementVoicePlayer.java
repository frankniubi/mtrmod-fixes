package org.mtr.init;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.sound.AbstractSoundInstance;
import net.minecraft.client.sound.AudioStream;
import net.minecraft.client.sound.Sound;
import net.minecraft.client.sound.SoundInstance;
import net.minecraft.client.sound.SoundLoader;
import net.minecraft.client.sound.SoundManager;
import net.minecraft.client.sound.WeightedSoundSet;
import net.minecraft.sound.SoundCategory;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.floatprovider.ConstantFloatProvider;
import org.lwjgl.BufferUtils;
import org.mtr.mod.Init;
import org.mtr.mod.announcement.SpeechAudio;
import org.mtr.mod.client.AnnouncementClient;

import javax.sound.sampled.AudioFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.CompletableFuture;

/**
 * Plays announcements with Minecraft's sound engine, so the "Voice/Speech" volume applies to them.
 */
public final class AnnouncementVoicePlayer implements AnnouncementClient.VoicePlayer {

	private Voice voice;

	@Override
	public void play(SpeechAudio speechAudio) {
		stop();
		voice = new Voice(speechAudio);
		MinecraftClient.getInstance().getSoundManager().play(voice);
	}

	@Override
	public boolean isPlaying() {
		return voice != null && MinecraftClient.getInstance().getSoundManager().isPlaying(voice);
	}

	@Override
	public void stop() {
		if (voice != null) {
			MinecraftClient.getInstance().getSoundManager().stop(voice);
			voice = null;
		}
	}

	private static final class Voice extends AbstractSoundInstance {

		private final SpeechAudio speechAudio;

		private static final Identifier ID = new Identifier(Init.MOD_ID, "announcement");

		private Voice(SpeechAudio speechAudio) {
			super(ID, SoundCategory.VOICE, SoundInstance.createRandom());
			this.speechAudio = speechAudio;
			relative = true;
			attenuationType = AttenuationType.NONE;
		}

		@Override
		public WeightedSoundSet getSoundSet(SoundManager soundManager) {
			sound = new Sound(ID.toString(), ConstantFloatProvider.create(1), ConstantFloatProvider.create(1), 1, Sound.RegistrationType.FILE, true, false, 16);
			return new WeightedSoundSet(ID, null);
		}

		@Override
		public CompletableFuture<AudioStream> getAudioStream(SoundLoader loader, Identifier id, boolean repeatInstantly) {
			return CompletableFuture.completedFuture(new SpeechAudioStream(speechAudio));
		}
	}

	private static final class SpeechAudioStream implements AudioStream {

		private int index;
		private final SpeechAudio speechAudio;

		private SpeechAudioStream(SpeechAudio speechAudio) {
			this.speechAudio = speechAudio;
		}

		@Override
		public AudioFormat getFormat() {
			return new AudioFormat(speechAudio.sampleRate, 16, 1, true, false);
		}

		@Override
		public ByteBuffer getBuffer(int size) {
			final int count = Math.min(size / 2, speechAudio.samples.length - index);
			final ByteBuffer byteBuffer = BufferUtils.createByteBuffer(count * 2).order(ByteOrder.LITTLE_ENDIAN);
			byteBuffer.asShortBuffer().put(speechAudio.samples, index, count);
			index += count;
			return count == 0 ? null : byteBuffer;
		}

		@Override
		public void close() {
		}
	}
}
