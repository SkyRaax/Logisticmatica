package com.logisticmatica.share;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Immutable project state sent by the authoritative server to one client. */
public record SharedProjectView(
		UUID id,
		long revision,
		String name,
		ProjectStatus status,
		UUID ownerId,
		String ownerName,
		String dimension,
		int x,
		int y,
		int z,
		int rotation,
		int mirror,
		String schematicHash,
		int schematicSize,
		int myPermissions,
		ShareAccess publicAccess,
		boolean member,
		boolean pendingInvite,
		boolean accessRequested,
		List<SharedMemberView> members,
		Map<String, String> substitutions,
		long containerRevision,
		int containerCount,
		boolean locationVisible,
		List<SharedAssignmentView> assignments,
		int builtPermille,
		int collectedPermille,
		long progressUpdatedEpochMillis) {
	/** Progress value meaning "no member with the schematic loaded has reported progress yet". */
	public static final int UNKNOWN_PROGRESS = -1;

	public SharedProjectView {
		myPermissions = SharePermission.sanitize(myPermissions);
		status = status != null ? status : ProjectStatus.PLANNING;
		publicAccess = publicAccess != null ? publicAccess : ShareAccess.REQUEST_ONLY;
		members = List.copyOf(members);
		substitutions = Map.copyOf(substitutions);
		containerRevision = Math.max(0L, containerRevision);
		containerCount = Math.max(0, containerCount);
		assignments = List.copyOf(assignments);
		builtPermille = clampProgress(builtPermille);
		collectedPermille = clampProgress(collectedPermille);
		progressUpdatedEpochMillis = Math.max(0L, progressUpdatedEpochMillis);
	}

	private static int clampProgress(int value) {
		return value < 0 ? UNKNOWN_PROGRESS : Math.min(ShareProtocol.PERMILLE, value);
	}

	public boolean hasProgress() {
		return this.builtPermille >= 0 || this.collectedPermille >= 0;
	}

	public boolean can(SharePermission permission) {
		return permission.isIn(this.myPermissions);
	}
}
