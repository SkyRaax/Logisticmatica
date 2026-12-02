package com.logisticmatica.share;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

/**
 * What a substitution edit changed, carried in the project history so it can say "Alex replaced
 * Spruce with Dark Oak" instead of "changed the substitutions". Encoded as
 * {@code original=replacement;original2=} where an empty replacement means "back to the original".
 * The {@code minecraft:} namespace is left out to fit more pairs into one history argument.
 */
public final class SubstitutionChanges {
	/** More pairs than this are counted but not listed. */
	public static final int MAX_LISTED = 16;
	/** History arguments are cut at 256 characters; pairs that would not fit are left out whole. */
	public static final int MAX_ENCODED_LENGTH = 250;
	private static final String DEFAULT_NAMESPACE = "minecraft:";

	private SubstitutionChanges() {}

	/** Every original block whose replacement differs between the two rule sets, sorted by id. */
	public static Map<String, String> diff(Map<String, String> before, Map<String, String> after) {
		Map<String, String> changes = new LinkedHashMap<>();
		TreeSet<String> keys = new TreeSet<>(before.keySet());
		keys.addAll(after.keySet());
		for (String key : keys) {
			String now = after.get(key);
			if (!Objects.equals(before.get(key), now)) changes.put(key, now == null ? "" : now);
		}
		return changes;
	}

	public static String encode(Map<String, String> changes) {
		StringBuilder out = new StringBuilder();
		int listed = 0;
		for (Map.Entry<String, String> change : changes.entrySet()) {
			if (listed >= MAX_LISTED) break;
			String pair = shorten(change.getKey()) + '=' + shorten(change.getValue());
			if (out.length() + (out.isEmpty() ? 0 : 1) + pair.length() > MAX_ENCODED_LENGTH) break;
			if (!out.isEmpty()) out.append(';');
			out.append(pair);
			listed++;
		}
		return out.toString();
	}

	public static Map<String, String> decode(String encoded) {
		Map<String, String> changes = new LinkedHashMap<>();
		if (encoded == null || encoded.isEmpty()) return changes;
		for (String part : encoded.split(";")) {
			int eq = part.indexOf('=');
			if (eq <= 0) continue;
			String to = part.substring(eq + 1);
			changes.put(expand(part.substring(0, eq)), to.isEmpty() ? "" : expand(to));
		}
		return changes;
	}

	private static String shorten(String id) {
		return id.startsWith(DEFAULT_NAMESPACE) ? id.substring(DEFAULT_NAMESPACE.length()) : id;
	}

	private static String expand(String id) {
		return id.indexOf(':') >= 0 ? id : DEFAULT_NAMESPACE + id;
	}
}
