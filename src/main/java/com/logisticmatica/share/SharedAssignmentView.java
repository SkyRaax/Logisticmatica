package com.logisticmatica.share;

import java.util.UUID;

/**
 * One delivery assignment: a member is asked to bring {@code amount} of one item into the project's
 * marked containers. Deposits by the assignee count toward {@code delivered}.
 */
public record SharedAssignmentView(UUID id, String itemId, int amount, int delivered,
		UUID assigneeId, String assigneeName, String createdByName, long createdAtEpochMillis) {
	public SharedAssignmentView {
		amount = Math.max(1, amount);
		delivered = Math.max(0, Math.min(delivered, amount));
		createdAtEpochMillis = Math.max(0L, createdAtEpochMillis);
	}

	public boolean complete() {
		return this.delivered >= this.amount;
	}

	public int remaining() {
		return Math.max(0, this.amount - this.delivered);
	}
}
