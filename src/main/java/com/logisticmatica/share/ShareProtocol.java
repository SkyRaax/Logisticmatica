package com.logisticmatica.share;

import javax.annotation.Nullable;

/** Wire-level constants and stable message identifiers for the sharing protocol. */
public final class ShareProtocol {
	public static final int VERSION = 8;
	public static final int MAX_SCHEMATIC_BYTES = 32 * 1024 * 1024;
	public static final int MAX_ENVELOPE_BYTES = MAX_SCHEMATIC_BYTES + 4 * 1024 * 1024;
	/** Hard safety cap for all shared projects on one server; also bounds every project list on the wire. */
	public static final int MAX_PROJECTS_GLOBAL = 4_096;
	/** Default per-player project limit when neither the server config nor a permission option sets one. */
	public static final int DEFAULT_MAX_PROJECTS_PER_PLAYER = 64;
	public static final int MAX_MEMBERS_PER_PROJECT = 256;
	public static final int MAX_CONTAINERS_PER_PROJECT = 65_536;
	public static final int MAX_CONTAINERS_GLOBAL = 262_144;
	public static final int MAX_CONTAINER_CHANGES_PER_PACKET = 64;
	public static final int MAX_ITEM_TYPES_PER_CONTAINER = 256;
	public static final int MAX_SUBSTITUTIONS_PER_PROJECT = 16_384;
	public static final int MAX_ONLINE_PLAYERS = 1_024;
	public static final int MAX_ASSIGNMENTS_PER_PROJECT = 64;
	public static final int MAX_ACTIVITY_ENTRIES = 100;
	public static final int MAX_CONTRIBUTORS_PER_PROJECT = 256;
	public static final int MAX_ACTIVITY_ITEMS = 64;
	public static final int MAX_ACTIVITY_ARGUMENTS = 8;
	public static final int MAX_BULK_MARK_POSITIONS = 512;
	public static final int PERMILLE = 1_000;

	public static final int FEATURE_SCHEMATIC_TRANSFER = 1 << 0;
	public static final int FEATURE_LIVE_PLACEMENT = 1 << 1;
	public static final int FEATURE_PERMISSIONS = 1 << 2;
	public static final int FEATURE_SUBSTITUTIONS = 1 << 3;
	public static final int FEATURE_SERVER_CONTAINERS = 1 << 4;
	public static final int FEATURE_PROJECT_DIRECTORY = 1 << 5;
	public static final int FEATURE_PUBLIC_ACCESS = 1 << 6;
	public static final int FEATURE_CONTAINER_DELTAS = 1 << 7;
	public static final int FEATURE_PROJECT_STATUS = 1 << 8;
	public static final int FEATURE_CONTAINER_STATUS = 1 << 9;
	public static final int FEATURE_ACTIVITY = 1 << 10;
	public static final int FEATURE_ASSIGNMENTS = 1 << 11;
	public static final int FEATURE_PROGRESS = 1 << 12;
	public static final int FEATURE_HIDDEN_PROJECTS = 1 << 13;
	public static final int FEATURE_BULK_MARK = 1 << 14;
	public static final int FEATURES = FEATURE_SCHEMATIC_TRANSFER | FEATURE_LIVE_PLACEMENT
			| FEATURE_PERMISSIONS | FEATURE_SUBSTITUTIONS | FEATURE_SERVER_CONTAINERS
			| FEATURE_PROJECT_DIRECTORY | FEATURE_PUBLIC_ACCESS | FEATURE_CONTAINER_DELTAS
			| FEATURE_PROJECT_STATUS | FEATURE_CONTAINER_STATUS | FEATURE_ACTIVITY
			| FEATURE_ASSIGNMENTS | FEATURE_PROGRESS | FEATURE_HIDDEN_PROJECTS | FEATURE_BULK_MARK;

	private ShareProtocol() {
	}

	public enum ServerboundAction {
		HELLO,
		LIST_PROJECTS,
		CREATE_PROJECT,
		DOWNLOAD_PROJECT,
		UPDATE_TRANSFORM,
		UPDATE_SCHEMATIC,
		UPDATE_SUBSTITUTIONS,
		INVITE,
		RESPOND_INVITE,
		SET_PERMISSIONS,
		REMOVE_MEMBER,
		DELETE_PROJECT,
		LEAVE_PROJECT,
		TOGGLE_CONTAINER,
		REFRESH_CONTAINER,
		LIST_PLAYERS,
		SET_PUBLIC_ACCESS,
		REQUEST_ACCESS,
		RESPOND_ACCESS,
		SUBSCRIBE_PROJECT,
		UNSUBSCRIBE_PROJECT,
		SET_PROJECT_STATUS,
		REMOVE_CONTAINER,
		GET_ACTIVITY,
		SET_ASSIGNMENT,
		REMOVE_ASSIGNMENT,
		REPORT_PROGRESS,
		MARK_AREA;

		/** Returns null for ids from a newer or older protocol instead of failing packet decoding. */
		@Nullable
		public static ServerboundAction byIdOrNull(int id) {
			ServerboundAction[] values = values();
			return id >= 0 && id < values.length ? values[id] : null;
		}
	}

	public enum ClientboundEvent {
		HELLO,
		PROJECTS,
		PROJECT_DATA,
		PROJECT_CHANGED,
		PROJECT_REMOVED,
		NOTICE,
		ERROR,
		PLAYERS,
		CONTAINER_SNAPSHOT,
		CONTAINERS_CHANGED,
		ACTIVITY,
		ACTIVITY_EVENT;

		/** Returns null for ids from a newer or older protocol instead of failing packet decoding. */
		@Nullable
		public static ClientboundEvent byIdOrNull(int id) {
			ClientboundEvent[] values = values();
			return id >= 0 && id < values.length ? values[id] : null;
		}
	}
}
