package org.mtr.mod.announcement;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Mono 16-bit speech. Services answer with different sample rates, loudness and silence around the voice, so {@link #normalize(double)} brings every clip to
 * the same form, which is then stored and sent to players as IMA ADPCM (4 bits per sample, a quarter of the size).
 */
public final class SpeechAudio {

	public static final int SAMPLE_RATE = 24000;

	private static final int ENCODED_MAGIC = 0x4D545241; // MTRA
	private static final int ENCODED_HEADER_BYTES = 4 + 4 + 4;
	private static final int MAX_SAMPLES = SAMPLE_RATE * 120;
	private static final int SILENCE_LEVEL = 200;
	private static final double SILENCE_SECONDS = 0.05;
	private static final double TARGET_RMS = 3300;
	private static final int TARGET_PEAK = 30000;
	private static final int[] ADPCM_INDEX_CHANGES = {-1, -1, -1, -1, 2, 4, 6, 8};
	private static final int[] ADPCM_STEPS = {
			7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449,
			494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493,
			10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
	};

	public final int sampleRate;
	public final short[] samples;

	public SpeechAudio(int sampleRate, short[] samples) {
		if (sampleRate < 4000 || sampleRate > 192000) {
			throw new IllegalArgumentException("Unsupported sample rate " + sampleRate);
		}
		this.sampleRate = sampleRate;
		this.samples = samples;
	}

	public long getMillis() {
		return samples.length * 1000L / sampleRate;
	}

	/**
	 * @param speed how much faster to make the voice without changing its pitch
	 */
	public SpeechAudio normalize(double speed) {
		short[] result = trimSilence(resample(samples, sampleRate));
		if (Math.abs(speed - 1) > 0.01) {
			result = changeSpeed(result, speed);
		}
		if (result.length > MAX_SAMPLES) {
			result = Arrays.copyOf(result, MAX_SAMPLES);
		}
		return new SpeechAudio(SAMPLE_RATE, changeLoudness(result));
	}

	/**
	 * @return the length of an encoded clip, without decoding it
	 */
	public static long getEncodedMillis(byte[] bytes) {
		return bytes.length < ENCODED_HEADER_BYTES ? 0 : ByteBuffer.wrap(bytes).getInt(8) * 1000L / SAMPLE_RATE;
	}

	public byte[] encode() {
		final ByteBuffer byteBuffer = ByteBuffer.allocate(ENCODED_HEADER_BYTES + (samples.length + 1) / 2);
		byteBuffer.putInt(ENCODED_MAGIC).putInt(sampleRate).putInt(samples.length);
		final AdpcmState state = new AdpcmState();
		for (int i = 0; i < samples.length; i += 2) {
			final int first = state.encode(samples[i]);
			final int second = i + 1 < samples.length ? state.encode(samples[i + 1]) : 0;
			byteBuffer.put((byte) (first | second << 4));
		}
		return byteBuffer.array();
	}

	public static SpeechAudio decode(byte[] bytes) throws IOException {
		final ByteBuffer byteBuffer = ByteBuffer.wrap(bytes);
		if (bytes.length < ENCODED_HEADER_BYTES || byteBuffer.getInt() != ENCODED_MAGIC) {
			throw new IOException("Not an announcement clip");
		}
		final int sampleRate = byteBuffer.getInt();
		final int sampleCount = byteBuffer.getInt();
		if (sampleRate != SAMPLE_RATE || sampleCount < 0 || sampleCount > MAX_SAMPLES || byteBuffer.remaining() != (sampleCount + 1) / 2) {
			throw new IOException("Damaged announcement clip");
		}
		final short[] samples = new short[sampleCount];
		final AdpcmState state = new AdpcmState();
		for (int i = 0; i < sampleCount; i += 2) {
			final int data = byteBuffer.get();
			samples[i] = state.decode(data & 0xF);
			if (i + 1 < sampleCount) {
				samples[i + 1] = state.decode(data >> 4 & 0xF);
			}
		}
		return new SpeechAudio(sampleRate, samples);
	}

	/**
	 * @return a WAV file, which browsers can play
	 */
	public byte[] toWav() {
		final int dataBytes = samples.length * 2;
		final ByteBuffer byteBuffer = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
		byteBuffer.put(new byte[]{'R', 'I', 'F', 'F'}).putInt(36 + dataBytes).put(new byte[]{'W', 'A', 'V', 'E', 'f', 'm', 't', ' '});
		byteBuffer.putInt(16).putShort((short) 1).putShort((short) 1).putInt(sampleRate).putInt(sampleRate * 2).putShort((short) 2).putShort((short) 16);
		byteBuffer.put(new byte[]{'d', 'a', 't', 'a'}).putInt(dataBytes);
		byteBuffer.asShortBuffer().put(samples);
		return byteBuffer.array();
	}

	public static SpeechAudio fromWav(byte[] bytes) throws IOException {
		final ByteBuffer byteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
		if (!isWav(bytes)) {
			throw new IOException("Not a WAV file");
		}
		int format = 0;
		int channels = 0;
		int sampleRate = 0;
		int bits = 0;
		int position = 12;
		while (position + 8 <= bytes.length) {
			final String chunkId = new String(bytes, position, 4, java.nio.charset.StandardCharsets.US_ASCII);
			// Streamed WAV files do not know their length and write 0 or the maximum
			final long declaredLength = byteBuffer.getInt(position + 4) & 0xFFFFFFFFL;
			position += 8;
			final boolean isData = chunkId.equals("data");
			final int length = (int) Math.min(isData && declaredLength == 0 ? Long.MAX_VALUE : declaredLength, bytes.length - position);
			if (chunkId.equals("fmt ") && length >= 16) {
				format = byteBuffer.getShort(position) & 0xFFFF;
				channels = byteBuffer.getShort(position + 2);
				sampleRate = byteBuffer.getInt(position + 4);
				bits = byteBuffer.getShort(position + 14);
				if (format == 0xFFFE && length >= 26) {
					format = byteBuffer.getShort(position + 24) & 0xFFFF;
				}
			} else if (isData) {
				if (channels < 1 || format != 1 && format != 3 || bits != 8 && bits != 16 && bits != 24 && bits != 32 || format == 3 && bits != 32) {
					throw new IOException(String.format("Unsupported WAV file (format %s, %s bit, %s channels)", format, bits, channels));
				}
				return new SpeechAudio(sampleRate, readSamples(byteBuffer, position, length, format == 3, bits / 8, channels));
			}
			position += length + (length & 1);
		}
		throw new IOException("WAV file without audio");
	}

	public static boolean isWav(byte[] bytes) {
		return bytes.length > 12 && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F' && bytes[8] == 'W' && bytes[9] == 'A' && bytes[10] == 'V' && bytes[11] == 'E';
	}

	/**
	 * @param bytes 16-bit little-endian mono samples without a header
	 */
	public static SpeechAudio fromPcm(byte[] bytes, int sampleRate) {
		return new SpeechAudio(sampleRate, readSamples(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN), 0, bytes.length, false, 2, 1));
	}

	private static short[] readSamples(ByteBuffer byteBuffer, int position, int length, boolean isFloat, int sampleBytes, int channels) {
		final short[] samples = new short[length / (sampleBytes * channels)];
		for (int i = 0; i < samples.length; i++) {
			float sum = 0;
			for (int channel = 0; channel < channels; channel++) {
				final int offset = position + (i * channels + channel) * sampleBytes;
				if (isFloat) {
					sum += byteBuffer.getFloat(offset) * 32767;
				} else if (sampleBytes == 1) {
					sum += ((byteBuffer.get(offset) & 0xFF) - 128) * 256;
				} else {
					// The two highest bytes
					sum += byteBuffer.getShort(offset + sampleBytes - 2);
				}
			}
			samples[i] = clamp(sum / channels);
		}
		return samples;
	}

	private static short[] resample(short[] samples, int sampleRate) {
		if (sampleRate == SAMPLE_RATE || samples.length == 0) {
			return samples;
		}
		final double step = (double) sampleRate / SAMPLE_RATE;
		final short[] result = new short[(int) Math.min(MAX_SAMPLES, Math.max(1, samples.length / step))];
		// When reducing the sample rate, average the samples in between so high frequencies do not turn into noise
		final double radius = Math.max(1, step);
		for (int i = 0; i < result.length; i++) {
			final double centre = i * step;
			double sum = 0;
			double weights = 0;
			for (int j = Math.max(0, (int) Math.ceil(centre - radius)); j <= Math.min(samples.length - 1, (int) Math.floor(centre + radius)); j++) {
				final double weight = 1 - Math.abs(j - centre) / radius;
				sum += samples[j] * weight;
				weights += weight;
			}
			result[i] = weights == 0 ? samples[Math.min(samples.length - 1, (int) centre)] : clamp(sum / weights);
		}
		return result;
	}

	private static short[] trimSilence(short[] samples) {
		int start = 0;
		int end = samples.length;
		while (start < end && Math.abs(samples[start]) < SILENCE_LEVEL) {
			start++;
		}
		while (end > start && Math.abs(samples[end - 1]) < SILENCE_LEVEL) {
			end--;
		}
		final int padding = (int) (SILENCE_SECONDS * SAMPLE_RATE);
		return Arrays.copyOfRange(samples, Math.max(0, start - padding), Math.min(samples.length, end + padding));
	}

	private static short[] changeLoudness(short[] samples) {
		int peak = 1;
		double sum = 0;
		int count = 0;
		for (final short sample : samples) {
			final int level = Math.abs(sample);
			peak = Math.max(peak, level);
			// Pauses between words must not make the words louder
			if (level >= SILENCE_LEVEL) {
				sum += (double) sample * sample;
				count++;
			}
		}
		if (count == 0) {
			return samples;
		}
		final double gain = Math.min(TARGET_RMS / Math.sqrt(sum / count), (double) TARGET_PEAK / peak);
		final short[] result = new short[samples.length];
		for (int i = 0; i < samples.length; i++) {
			result[i] = clamp(samples[i] * gain);
		}
		return result;
	}

	/**
	 * Repeats or skips short pieces of the voice, each joined where the waveform matches best (WSOLA).
	 */
	private static short[] changeSpeed(short[] samples, double speed) {
		final int overlap = SAMPLE_RATE / 100;
		final int hop = SAMPLE_RATE / 50;
		final int search = SAMPLE_RATE / 100;
		if (samples.length < (hop + overlap + search) * 2) {
			return samples;
		}
		final short[] result = new short[(int) (samples.length / speed) + hop + overlap];
		System.arraycopy(samples, 0, result, 0, hop + overlap);
		int previousStart = 0;
		int written = hop;
		while (true) {
			final int expectedStart = (int) (written * speed);
			final int lastStart = samples.length - hop - overlap;
			if (expectedStart + search > lastStart || written + hop + overlap > result.length) {
				break;
			}
			// What would have followed the previous piece
			final int target = previousStart + hop;
			int bestStart = expectedStart;
			double bestScore = Double.NEGATIVE_INFINITY;
			for (int start = Math.max(0, expectedStart - search); start <= expectedStart + search; start += 2) {
				double correlation = 0;
				double energy = 1;
				for (int i = 0; i < overlap; i += 2) {
					correlation += (double) samples[start + i] * samples[target + i];
					energy += (double) samples[start + i] * samples[start + i];
				}
				final double score = correlation / Math.sqrt(energy);
				if (score > bestScore) {
					bestScore = score;
					bestStart = start;
				}
			}
			for (int i = 0; i < overlap; i++) {
				result[written + i] = clamp((result[written + i] * (double) (overlap - i) + samples[bestStart + i] * (double) i) / overlap);
			}
			System.arraycopy(samples, bestStart + overlap, result, written + overlap, hop);
			previousStart = bestStart;
			written += hop;
		}
		return Arrays.copyOf(result, written + overlap);
	}

	private static short clamp(double sample) {
		return (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(sample)));
	}

	private static final class AdpcmState {

		private int predictor;
		private int index;

		private int encode(short sample) {
			final int step = ADPCM_STEPS[index];
			int difference = sample - predictor;
			int code = 0;
			if (difference < 0) {
				code = 8;
				difference = -difference;
			}
			if (difference >= step) {
				code |= 4;
				difference -= step;
			}
			if (difference >= step >> 1) {
				code |= 2;
				difference -= step >> 1;
			}
			if (difference >= step >> 2) {
				code |= 1;
			}
			decode(code);
			return code;
		}

		private short decode(int code) {
			final int step = ADPCM_STEPS[index];
			int difference = step >> 3;
			if ((code & 4) != 0) {
				difference += step;
			}
			if ((code & 2) != 0) {
				difference += step >> 1;
			}
			if ((code & 1) != 0) {
				difference += step >> 2;
			}
			predictor = clamp((code & 8) == 0 ? predictor + difference : predictor - difference);
			index = Math.max(0, Math.min(ADPCM_STEPS.length - 1, index + ADPCM_INDEX_CHANGES[code & 7]));
			return (short) predictor;
		}
	}
}
