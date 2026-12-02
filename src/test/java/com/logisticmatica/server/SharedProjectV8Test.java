package com.logisticmatica.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import org.junit.jupiter.api.Test;

import com.logisticmatica.share.ActivityType;
import com.logisticmatica.share.ProjectStatus;
import com.logisticmatica.share.ShareProtocol;
import com.logisticmatica.share.SharedActivityLog;
import com.logisticmatica.share.SharedAssignmentView;
import com.logisticmatica.share.SharedContributionView;
import com.logisticmatica.share.SharedProjectView;

/** Assignments, contributions, the activity log and store compatibility added in 0.2.0. */
class SharedProjectV8Test {
	private static final String STONE = "minecraft:stone";

	@Test
	void olderStoreEntriesLoadWithSafeDefaults() {
		SharedProject project = project(UUID.randomUUID());
		JsonObject json = project.toJson();
		for (String key : List.of("schema", "builtPermille", "collectedPermille", "progressUpdated",
				"assignments", "contributions", "activity")) {
			json.remove(key);
		}
		json.addProperty("status", "SOMETHING_FROM_THE_FUTURE");
		json.addProperty("unknownFutureField", 42);

		SharedProject restored = SharedProject.fromJson(json);

		assertNotNull(restored);
		assertEquals(ProjectStatus.PLANNING, restored.status());
		SharedProjectView view = restored.viewFor(project.ownerId(), false);
		assertFalse(view.hasProgress());
		assertTrue(view.assignments().isEmpty());
		assertTrue(restored.activityLog().entries().isEmpty());
	}

	@Test
	void damagedOptionalEntriesAreSkippedOneByOne() {
		UUID owner = UUID.randomUUID();
		SharedProject project = project(owner);
		assertTrue(project.putAssignment(UUID.randomUUID(), STONE, 64, owner, "Owner", "Owner", 1L));
		assertTrue(project.putAssignment(UUID.randomUUID(), "minecraft:glass", 32, owner, "Owner", "Owner", 2L));
		project.addActivity(owner, "Owner", ActivityType.STATUS, "BUILDING");
		project.addActivity(owner, "Owner", ActivityType.SUBSTITUTIONS, "3");

		JsonObject json = project.toJson();
		JsonArray assignments = json.getAsJsonArray("assignments");
		assignments.get(0).getAsJsonObject().remove("amount");
		JsonArray activity = json.getAsJsonArray("activity");
		activity.get(0).getAsJsonObject().addProperty("actorId", "not-a-uuid");

		SharedProject restored = SharedProject.fromJson(json);

		assertNotNull(restored);
		assertEquals(1, restored.viewFor(owner, false).assignments().size());
		assertEquals(1, restored.activityLog().entries().size());
	}

	@Test
	void depositsCompleteAssignmentsAndCountContributions() {
		UUID owner = UUID.randomUUID();
		UUID supplier = UUID.randomUUID();
		SharedProject project = project(owner);
		project.invite(supplier, "Supplier", com.logisticmatica.share.SharePermission.BUILDER);
		project.respondToInvite(supplier, true);
		UUID assignmentId = UUID.randomUUID();
		assertTrue(project.putAssignment(assignmentId, STONE, 64, supplier, "Supplier", "Owner", 1L));

		List<SharedAssignmentView> first = project.recordInventoryChange(supplier, "Supplier",
				Map.of(STONE, 40, "minecraft:dirt", -5), 1_000L);
		assertTrue(first.isEmpty());
		assertEquals(40, project.assignment(assignmentId).delivered());

		List<SharedAssignmentView> second = project.recordInventoryChange(supplier, "Supplier",
				Map.of(STONE, 30), 2_000L);
		assertEquals(1, second.size());
		assertEquals(64, project.assignment(assignmentId).delivered());

		SharedActivityLog log = project.activityLog();
		SharedContributionView contribution = log.contributions().getFirst();
		assertEquals("Supplier", contribution.playerName());
		assertEquals(70L, contribution.deposited());
		assertEquals(5L, contribution.withdrawn());

		assertEquals(1, project.removeCompletedAssignments());
		assertTrue(project.viewFor(owner, false).assignments().isEmpty());
	}

	@Test
	void anotherPlayersDepositDoesNotCountForTheAssignee() {
		UUID owner = UUID.randomUUID();
		SharedProject project = project(owner);
		UUID assignmentId = UUID.randomUUID();
		project.putAssignment(assignmentId, STONE, 64, owner, "Owner", "Owner", 1L);

		project.recordInventoryChange(UUID.randomUUID(), "Someone", Map.of(STONE, 64), 1_000L);

		assertEquals(0, project.assignment(assignmentId).delivered());
	}

	@Test
	void inventoryChangesOfOnePlayerMergeWithinTheWindow() {
		UUID player = UUID.randomUUID();
		SharedProject project = project(UUID.randomUUID());

		project.recordInventoryChange(player, "Player", Map.of(STONE, 10), 1_000L);
		project.recordInventoryChange(player, "Player", Map.of(STONE, 6, "minecraft:glass", 2), 2_000L);
		assertEquals(1, project.activityLog().entries().size());
		assertEquals(Map.of(STONE, 16, "minecraft:glass", 2), project.activityLog().entries().getFirst().items());

		// Taking everything back out cancels the entry instead of leaving "0x Stone".
		project.recordInventoryChange(player, "Player", Map.of(STONE, -16, "minecraft:glass", -2), 3_000L);
		assertTrue(project.activityLog().entries().isEmpty());

		// After the window a new line starts.
		project.recordInventoryChange(player, "Player", Map.of(STONE, 1), 4_000L);
		project.recordInventoryChange(player, "Player", Map.of(STONE, 1),
				4_000L + SharedProject.INVENTORY_MERGE_WINDOW_MILLIS + 1L);
		assertEquals(2, project.activityLog().entries().size());
	}

	@Test
	void activityLogIsBoundedAndNewestFirst() {
		UUID owner = UUID.randomUUID();
		SharedProject project = project(owner);
		for (int i = 0; i < ShareProtocol.MAX_ACTIVITY_ENTRIES + 25; i++) {
			project.addActivity(owner, "Owner", ActivityType.SUBSTITUTIONS, Integer.toString(i));
		}

		SharedActivityLog log = project.activityLog();
		assertEquals(ShareProtocol.MAX_ACTIVITY_ENTRIES, log.entries().size());
		assertEquals(Integer.toString(ShareProtocol.MAX_ACTIVITY_ENTRIES + 24), log.entries().getFirst().arguments().getFirst());
	}

	@Test
	void assignmentLimitIsEnforced() {
		UUID owner = UUID.randomUUID();
		SharedProject project = project(owner);
		for (int i = 0; i < ShareProtocol.MAX_ASSIGNMENTS_PER_PROJECT; i++) {
			assertTrue(project.putAssignment(UUID.randomUUID(), STONE, 1, owner, "Owner", "Owner", i));
		}
		assertFalse(project.putAssignment(UUID.randomUUID(), STONE, 1, owner, "Owner", "Owner", 0L));
	}

	@Test
	void progressAndAssignmentsSurvivePersistence() {
		UUID owner = UUID.randomUUID();
		SharedProject project = project(owner);
		project.setProgress(425, 900, 5_000L);
		UUID assignmentId = UUID.randomUUID();
		project.putAssignment(assignmentId, STONE, 64, owner, "Owner", "Owner", 1L);
		project.recordInventoryChange(owner, "Owner", Map.of(STONE, 10), 2_000L);

		SharedProject restored = SharedProject.fromJson(project.toJson());

		assertNotNull(restored);
		SharedProjectView view = restored.viewFor(owner, false);
		assertEquals(425, view.builtPermille());
		assertEquals(900, view.collectedPermille());
		assertEquals(10, restored.assignment(assignmentId).delivered());
		assertEquals(10L, restored.activityLog().contributions().getFirst().deposited());
	}

	private static SharedProject project(UUID owner) {
		return new SharedProject(UUID.randomUUID(), owner, "Owner", "Project", "minecraft:overworld",
				0, 64, 0, 0, 0, "a".repeat(64), 100);
	}
}
