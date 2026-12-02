package com.logisticmatica.client.share;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.logisticmatica.share.ActivityType;

class ProjectNotificationCategoryTest {
	@Test
	void liveContainerContentsAreQuietByDefault() {
		assertFalse(ProjectNotificationCategory.CONTAINER_CONTENTS.builtInDefault());
		assertTrue(ProjectNotificationCategory.CONTAINER_MARKS.builtInDefault());
		assertTrue(ProjectNotificationCategory.STATUS.builtInDefault());
	}

	@Test
	void swapsAndAssignmentsHaveTheirOwnCategories() {
		assertEquals(ProjectNotificationCategory.SUBSTITUTIONS, ProjectNotificationCategory.of(ActivityType.SUBSTITUTIONS));
		assertEquals(ProjectNotificationCategory.ASSIGNMENTS, ProjectNotificationCategory.of(ActivityType.ASSIGNMENT_COMPLETED));
		assertEquals(ProjectNotificationCategory.CONTAINER_CONTENTS, ProjectNotificationCategory.of(ActivityType.INVENTORY));
	}
}
