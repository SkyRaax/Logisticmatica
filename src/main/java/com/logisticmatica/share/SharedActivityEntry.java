package com.logisticmatica.share;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One attributed project event. {@code type} is a stable identifier (see {@link ActivityType}); the
 * client turns it into a localized line from {@code arguments} and, for inventory events, {@code items}
 * (item id to signed count).
 */
public record SharedActivityEntry(long timeEpochMillis, UUID actorId, String actorName, String type,
		List<String> arguments, Map<String, Integer> items) {
	public SharedActivityEntry {
		timeEpochMillis = Math.max(0L, timeEpochMillis);
		arguments = List.copyOf(arguments);
		items = Map.copyOf(items);
	}
}
