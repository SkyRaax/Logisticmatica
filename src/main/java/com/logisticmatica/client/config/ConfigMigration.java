package com.logisticmatica.client.config;

import com.google.gson.JsonObject;

/** Carries values of renamed or moved options over to their new place before the config is read. */
final class ConfigMigration {
	private ConfigMigration() {}

	/** Options that moved from "Generic" to the "Notifications" group in 0.2.2. */
	private static final String[] MOVED_TO_NOTIFICATIONS = {
			"showConnectionMessages", "notificationCooldownSeconds", "showOwnActivity"
	};

	static void migrateRenamedOptions(JsonObject root) {
		// 0.2.0 renamed two HUD options whose old names described the opposite of what they did.
		if (root.has("HUD") && root.get("HUD").isJsonObject()) {
			JsonObject hud = root.getAsJsonObject("HUD");
			if (hud.has("hudOnlyMissing") && !hud.has("hudHideBuilt")) hud.add("hudHideBuilt", hud.get("hudOnlyMissing"));
			if (hud.has("hudHideComplete") && !hud.has("hudHideSupplied")) hud.add("hudHideSupplied", hud.get("hudHideComplete"));
		}
		// 0.2.2 moved the message options into their own group. Existing values (including modpack
		// defaults) are carried over once.
		if (root.has("Generic") && root.get("Generic").isJsonObject()) {
			JsonObject generic = root.getAsJsonObject("Generic");
			JsonObject notifications = root.has("Notifications") && root.get("Notifications").isJsonObject()
					? root.getAsJsonObject("Notifications") : new JsonObject();
			for (String name : MOVED_TO_NOTIFICATIONS) {
				if (generic.has(name) && !notifications.has(name)) notifications.add(name, generic.get(name));
			}
			if (!notifications.isEmpty()) root.add("Notifications", notifications);
		}
	}
}
