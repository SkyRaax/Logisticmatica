package com.logisticmatica.share;

/** Stable identifiers for attributed project activity. Persisted by name; never rename a constant. */
public enum ActivityType {
	CREATED,
	TRANSFORM,
	SCHEMATIC,
	SUBSTITUTIONS,
	STATUS,
	PUBLIC_ACCESS,
	MEMBER_INVITED,
	MEMBER_JOINED,
	MEMBER_DECLINED,
	MEMBER_LEFT,
	MEMBER_REMOVED,
	PERMISSIONS,
	ACCESS_REQUESTED,
	ACCESS_APPROVED,
	ACCESS_DECLINED,
	CONTAINER_MARKED,
	CONTAINER_UNMARKED,
	CONTAINERS_MARKED,
	CONTAINERS_REMOVED,
	INVENTORY,
	ASSIGNMENT_CREATED,
	ASSIGNMENT_UPDATED,
	ASSIGNMENT_REMOVED,
	ASSIGNMENT_COMPLETED;

	public String translationKey() {
		return "logisticmatica.activity." + this.name().toLowerCase(java.util.Locale.ROOT);
	}

	public static ActivityType byNameOrNull(String name) {
		try {
			return ActivityType.valueOf(name);
		} catch (IllegalArgumentException e) {
			return null;
		}
	}
}
