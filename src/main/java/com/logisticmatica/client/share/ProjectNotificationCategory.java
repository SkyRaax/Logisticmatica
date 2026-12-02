package com.logisticmatica.client.share;

import fi.dy.masa.malilib.config.options.ConfigBoolean;

import com.logisticmatica.client.config.Configs;
import com.logisticmatica.share.ActivityType;

/**
 * User-configurable categories for concrete shared-project activity messages. Each has a global
 * switch in Settings > Notifications; a project can override it (see {@link ProjectNotificationSettings}).
 */
public enum ProjectNotificationCategory {
	PLACEMENT("placement", true),
	SCHEMATIC("schematic", true),
	SUBSTITUTIONS("substitutions", true),
	CONTAINER_MARKS("container_marks", true),
	CONTAINER_CONTENTS("container_contents", false),
	STATUS("status", true),
	ACCESS("access", true),
	ASSIGNMENTS("assignments", true);

	private final String key;
	private final boolean defaultEnabled;

	ProjectNotificationCategory(String key, boolean defaultEnabled) {
		this.key = key;
		this.defaultEnabled = defaultEnabled;
	}

	/** Maps a server activity type onto the user-facing notification category. */
	public static ProjectNotificationCategory of(ActivityType type) {
		return switch (type) {
			case TRANSFORM -> PLACEMENT;
			case SCHEMATIC, CREATED -> SCHEMATIC;
			case SUBSTITUTIONS -> SUBSTITUTIONS;
			case STATUS -> STATUS;
			case CONTAINER_MARKED, CONTAINER_UNMARKED, CONTAINERS_MARKED, CONTAINERS_REMOVED -> CONTAINER_MARKS;
			case INVENTORY -> CONTAINER_CONTENTS;
			case ASSIGNMENT_CREATED, ASSIGNMENT_UPDATED, ASSIGNMENT_REMOVED, ASSIGNMENT_COMPLETED -> ASSIGNMENTS;
			case PUBLIC_ACCESS, MEMBER_INVITED, MEMBER_JOINED, MEMBER_DECLINED, MEMBER_LEFT, MEMBER_REMOVED,
					PERMISSIONS, ACCESS_REQUESTED, ACCESS_APPROVED, ACCESS_DECLINED -> ACCESS;
		};
	}

	public String translationKey() {
		return "logisticmatica.gui.notifications." + this.key;
	}

	/** The default this category shipped with before it became a global setting (for old files). */
	boolean builtInDefault() {
		return this.defaultEnabled;
	}

	/** The global choice from Settings > Notifications, used by every project without an override. */
	public boolean globalEnabled() {
		return this.globalOption().getBooleanValue();
	}

	public ConfigBoolean globalOption() {
		return switch (this) {
			case PLACEMENT -> Configs.Notifications.PLACEMENT;
			case SCHEMATIC -> Configs.Notifications.SCHEMATIC;
			case SUBSTITUTIONS -> Configs.Notifications.SUBSTITUTIONS;
			case CONTAINER_MARKS -> Configs.Notifications.CONTAINER_MARKS;
			case CONTAINER_CONTENTS -> Configs.Notifications.CONTAINER_CONTENTS;
			case STATUS -> Configs.Notifications.STATUS;
			case ACCESS -> Configs.Notifications.ACCESS;
			case ASSIGNMENTS -> Configs.Notifications.ASSIGNMENTS;
		};
	}
}