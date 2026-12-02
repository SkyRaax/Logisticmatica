package com.logisticmatica.share;

import java.util.UUID;

/** Totals of items one player put into or took out of a project's marked containers. */
public record SharedContributionView(UUID playerId, String playerName, long deposited, long withdrawn,
		long lastActivityEpochMillis) {
	public SharedContributionView {
		deposited = Math.max(0L, deposited);
		withdrawn = Math.max(0L, withdrawn);
		lastActivityEpochMillis = Math.max(0L, lastActivityEpochMillis);
	}
}
