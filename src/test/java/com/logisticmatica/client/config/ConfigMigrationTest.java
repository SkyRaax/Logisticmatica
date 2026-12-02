package com.logisticmatica.client.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.jupiter.api.Test;

class ConfigMigrationTest {
	@Test
	void renamedHudOptionsKeepTheirOldValues() {
		JsonObject root = JsonParser.parseString(
				"{\"HUD\": {\"hudOnlyMissing\": true, \"hudHideComplete\": false}}").getAsJsonObject();

		ConfigMigration.migrateRenamedOptions(root);

		JsonObject hud = root.getAsJsonObject("HUD");
		assertEquals(true, hud.get("hudHideBuilt").getAsBoolean());
		assertEquals(false, hud.get("hudHideSupplied").getAsBoolean());
	}

	@Test
	void newNamesWinOverOldOnes() {
		JsonObject root = JsonParser.parseString(
				"{\"HUD\": {\"hudOnlyMissing\": true, \"hudHideBuilt\": false}}").getAsJsonObject();

		ConfigMigration.migrateRenamedOptions(root);

		assertFalse(root.getAsJsonObject("HUD").get("hudHideBuilt").getAsBoolean());
	}

	@Test
	void missingOrBrokenHudSectionIsIgnored() {
		JsonObject empty = new JsonObject();
		ConfigMigration.migrateRenamedOptions(empty);
		assertEquals(new JsonObject(), empty);

		JsonObject wrongType = JsonParser.parseString("{\"HUD\": 5}").getAsJsonObject();
		ConfigMigration.migrateRenamedOptions(wrongType);
		assertEquals(5, wrongType.get("HUD").getAsInt());
	}

	@Test
	void messageOptionsMoveToTheirOwnGroup() {
		JsonObject root = JsonParser.parseString(
				"{\"Generic\": {\"showOwnActivity\": true, \"notificationCooldownSeconds\": 3, \"bulkMarkRadius\": 5}}")
				.getAsJsonObject();

		ConfigMigration.migrateRenamedOptions(root);

		JsonObject notifications = root.getAsJsonObject("Notifications");
		assertEquals(true, notifications.get("showOwnActivity").getAsBoolean());
		assertEquals(3, notifications.get("notificationCooldownSeconds").getAsInt());
		assertFalse(notifications.has("bulkMarkRadius"));
	}

	@Test
	void valuesAlreadyInTheNewGroupWin() {
		JsonObject root = JsonParser.parseString(
				"{\"Generic\": {\"showOwnActivity\": true}, \"Notifications\": {\"showOwnActivity\": false}}")
				.getAsJsonObject();

		ConfigMigration.migrateRenamedOptions(root);

		assertFalse(root.getAsJsonObject("Notifications").get("showOwnActivity").getAsBoolean());
	}
}
