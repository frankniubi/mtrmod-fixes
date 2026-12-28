package org.mtr.mod.announcement;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Fills in announcement templates: <code>{name}</code> is replaced by a value, and text in <code>[brackets]</code> is left out when one of its values is empty.
 */
public final class AnnouncementTemplate {

	private AnnouncementTemplate() {
	}

	/**
	 * @return the text, or an empty string when a value outside brackets is empty: half a sentence must never be announced
	 */
	public static String render(String template, Map<String, String> values) {
		final String text = new Renderer(template, values).render(false);
		return text == null ? "" : text.replaceAll("\\s+", " ").trim();
	}

	/**
	 * @return the names used in the template that do not exist
	 */
	public static Set<String> findUnknownNames(String template, Collection<String> knownNames) {
		final Set<String> unknownNames = new LinkedHashSet<>();
		int start = template.indexOf('{');
		while (start >= 0) {
			final int end = template.indexOf('}', start);
			if (end < 0) {
				unknownNames.add(template.substring(start + 1));
				break;
			}
			final String name = template.substring(start + 1, end).trim();
			if (!knownNames.contains(name)) {
				unknownNames.add(name);
			}
			start = template.indexOf('{', end);
		}
		return unknownNames;
	}

	public static boolean hasBalancedBrackets(String template) {
		int depth = 0;
		for (int i = 0; i < template.length(); i++) {
			if (template.charAt(i) == '[') {
				depth++;
			} else if (template.charAt(i) == ']' && --depth < 0) {
				return false;
			}
		}
		return depth == 0;
	}

	private static final class Renderer {

		private final String template;
		private final Map<String, String> values;
		private int index;

		private Renderer(String template, Map<String, String> values) {
			this.template = template;
			this.values = values;
		}

		/**
		 * @return {@code null} if a value directly in this group is empty
		 */
		private String render(boolean inBrackets) {
			final StringBuilder text = new StringBuilder();
			boolean complete = true;
			while (index < template.length()) {
				final char character = template.charAt(index++);
				final int end = character == '{' ? template.indexOf('}', index) : -1;
				if (end >= 0) {
					final String value = values.getOrDefault(template.substring(index, end).trim(), "");
					complete &= !value.isEmpty();
					text.append(value);
					index = end + 1;
				} else if (character == '[') {
					final String group = render(true);
					if (group != null) {
						text.append(group);
					}
				} else if (character == ']' && inBrackets) {
					break;
				} else {
					text.append(character);
				}
			}
			return complete ? text.toString() : null;
		}
	}
}
