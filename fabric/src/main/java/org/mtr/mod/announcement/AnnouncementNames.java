package org.mtr.mod.announcement;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Picks what to say from a multi-language MTR name such as {@code 树园北|North Treetrunk}. Parts can be in any order, and text after {@code ||} is a remark.
 */
public final class AnnouncementNames {

	/**
	 * A name can have several Latin parts (for example a romanisation and a translation); the one with the most of these words is the English one.
	 */
	private static final Set<String> ENGLISH_WORDS = new HashSet<>(Arrays.asList(
			"street", "st", "road", "rd", "avenue", "ave", "park", "airport", "station", "town", "beach", "plaza", "garden", "gardens",
			"north", "south", "east", "west", "bay", "city", "river", "bank", "lake", "hill", "village", "centre", "center", "court",
			"bridge", "island", "castle", "palace", "market", "square", "harbour", "port", "valley", "point", "new", "old", "great",
			"international", "terminal", "line", "loop", "heritage", "industries", "stadium", "railway", "boulevard", "highway", "ocean",
			"bus", "flights", "flight"
	));

	private AnnouncementNames() {
	}

	/**
	 * @return the first part with Chinese characters, or the first part if there are none
	 */
	public static String chinese(String name) {
		final List<String> parts = parts(name);
		for (final String part : parts) {
			if (hasCjk(part)) {
				return part;
			}
		}
		return parts.isEmpty() ? "" : parts.get(0);
	}

	/**
	 * @return the most English-looking part without Chinese characters, or an empty string if there are none
	 */
	public static String english(String name) {
		String best = "";
		int bestScore = -1;
		for (final String part : parts(name)) {
			if (!hasCjk(part)) {
				int score = 0;
				for (final String word : part.toLowerCase(Locale.ENGLISH).split("[^a-z]+")) {
					if (ENGLISH_WORDS.contains(word)) {
						score++;
					}
				}
				if (score > bestScore) {
					best = part;
					bestScore = score;
				}
			}
		}
		return best;
	}

	public static boolean hasCjk(String text) {
		return text.codePoints().anyMatch(codePoint -> Character.isIdeographic(codePoint) || codePoint >= 0x3040 && codePoint <= 0x30FF || codePoint >= 0xAC00 && codePoint <= 0xD7AF);
	}

	private static List<String> parts(String name) {
		final List<String> parts = new ArrayList<>();
		for (final String part : name.split("\\|\\|", 2)[0].split("\\|")) {
			final String trimmedPart = part.trim();
			if (!trimmedPart.isEmpty()) {
				parts.add(trimmedPart);
			}
		}
		return parts;
	}
}
