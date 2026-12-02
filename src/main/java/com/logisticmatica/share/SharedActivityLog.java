package com.logisticmatica.share;

import java.util.List;
import java.util.UUID;

/** Activity history and member contributions of one project, newest entries first. */
public record SharedActivityLog(UUID projectId, List<SharedActivityEntry> entries,
		List<SharedContributionView> contributions) {
	public SharedActivityLog {
		entries = List.copyOf(entries);
		contributions = List.copyOf(contributions);
	}
}
