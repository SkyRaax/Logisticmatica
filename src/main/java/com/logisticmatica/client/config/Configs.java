package com.logisticmatica.client.config;

import java.nio.file.Files;
import java.nio.file.Path;

import com.google.common.collect.ImmutableList;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import fi.dy.masa.malilib.config.ConfigUtils;
import fi.dy.masa.malilib.config.HudAlignment;
import fi.dy.masa.malilib.config.IConfigBase;
import fi.dy.masa.malilib.config.IConfigHandler;
import fi.dy.masa.malilib.config.options.ConfigBoolean;
import fi.dy.masa.malilib.config.options.ConfigColor;
import fi.dy.masa.malilib.config.options.ConfigDouble;
import fi.dy.masa.malilib.config.options.ConfigHotkey;
import fi.dy.masa.malilib.config.options.ConfigInteger;
import fi.dy.masa.malilib.config.options.ConfigOptionList;
import fi.dy.masa.malilib.hotkeys.IHotkey;
import fi.dy.masa.malilib.hotkeys.KeybindSettings;
import fi.dy.masa.malilib.util.FileUtils;
import fi.dy.masa.malilib.util.data.json.JsonUtils;

import com.logisticmatica.Logisticmatica;

/**
 * Logisticmatica's configuration, built on MaLiLib's config framework so it shows up in an
 * in-game config screen and persists to {@code config/logisticmatica.json}. Structured into
 * the same nested-category pattern Litematica uses.
 */
public class Configs implements IConfigHandler {
	private static final String CONFIG_FILE_NAME = Logisticmatica.MOD_ID + ".json";

	private static final String GENERIC_KEY = Logisticmatica.MOD_ID + ".config.generic";

	public static class Generic {
		public static final ConfigInteger    BULK_MARK_RADIUS         = new ConfigInteger("bulkMarkRadius", 8, 1, 32).apply(GENERIC_KEY);
		public static final ConfigBoolean    REPORT_PROGRESS          = new ConfigBoolean("reportProjectProgress", true).apply(GENERIC_KEY);
		/** Esc in a dialog (block picker, assignment editor, ...) returns to the screen it came from. */
		public static final ConfigBoolean    ESC_CLOSES_ALL           = new ConfigBoolean("escClosesAllMenus", false).apply(GENERIC_KEY);

		public static final ImmutableList<IConfigBase> OPTIONS = ImmutableList.of(
				BULK_MARK_RADIUS, REPORT_PROGRESS, ESC_CLOSES_ALL
		);
	}

	private static final String NOTIFY_KEY = Logisticmatica.MOD_ID + ".config.notifications";

	/** What you are told about, where it goes and how the pop-ups look. */
	public static class Notifications {
		public static final ConfigOptionList ACTIVITY_OUTPUT          = new ConfigOptionList("teamActivityOutput", ActivityOutput.POPUP).apply(NOTIFY_KEY);
		public static final ConfigBoolean    PLACEMENT                = new ConfigBoolean("notifyPlacement", true).apply(NOTIFY_KEY);
		public static final ConfigBoolean    SCHEMATIC                = new ConfigBoolean("notifySchematic", true).apply(NOTIFY_KEY);
		public static final ConfigBoolean    SUBSTITUTIONS            = new ConfigBoolean("notifySubstitutions", true).apply(NOTIFY_KEY);
		public static final ConfigBoolean    CONTAINER_MARKS          = new ConfigBoolean("notifyContainerMarks", true).apply(NOTIFY_KEY);
		public static final ConfigBoolean    CONTAINER_CONTENTS       = new ConfigBoolean("notifyContainerContents", false).apply(NOTIFY_KEY);
		public static final ConfigBoolean    STATUS                   = new ConfigBoolean("notifyStatus", true).apply(NOTIFY_KEY);
		public static final ConfigBoolean    ACCESS                   = new ConfigBoolean("notifyAccess", true).apply(NOTIFY_KEY);
		public static final ConfigBoolean    ASSIGNMENTS              = new ConfigBoolean("notifyAssignments", true).apply(NOTIFY_KEY);
		public static final ConfigBoolean    ONLY_MY_ASSIGNMENTS      = new ConfigBoolean("notifyOnlyMyAssignments", false).apply(NOTIFY_KEY);
		public static final ConfigBoolean    SHOW_OWN_ACTIVITY        = new ConfigBoolean("showOwnActivity", false).apply(NOTIFY_KEY);
		public static final ConfigBoolean    SOUND_FOR_ME             = new ConfigBoolean("soundWhenForMe", true).apply(NOTIFY_KEY);
		public static final ConfigInteger    NOTIFICATION_COOLDOWN    = new ConfigInteger("notificationCooldownSeconds", 10, 0, 600).apply(NOTIFY_KEY);
		public static final ConfigOptionList FEEDBACK                 = new ConfigOptionList("actionFeedback", FeedbackLevel.ALL).apply(NOTIFY_KEY);
		public static final ConfigBoolean    SHOW_CONNECTION_MESSAGES = new ConfigBoolean("showConnectionMessages", false).apply(NOTIFY_KEY);
		public static final ConfigOptionList POPUP_POSITION           = new ConfigOptionList("popupPosition", PopupPosition.MIDDLE_RIGHT).apply(NOTIFY_KEY);
		public static final ConfigInteger    POPUP_OFFSET_X           = new ConfigInteger("popupOffsetX", 4, -4000, 4000).apply(NOTIFY_KEY);
		public static final ConfigInteger    POPUP_OFFSET_Y           = new ConfigInteger("popupOffsetY", 0, -4000, 4000).apply(NOTIFY_KEY);
		public static final ConfigDouble     POPUP_SCALE              = new ConfigDouble("popupScale", 1.0, 0.25, 3.0).apply(NOTIFY_KEY);
		public static final ConfigInteger    POPUP_WIDTH              = new ConfigInteger("popupMaxWidth", 220, 100, 600).apply(NOTIFY_KEY);
		public static final ConfigInteger    POPUP_SECONDS            = new ConfigInteger("popupSeconds", 6, 1, 60).apply(NOTIFY_KEY);
		public static final ConfigInteger    POPUP_MAX_VISIBLE        = new ConfigInteger("popupMaxVisible", 3, 1, 10).apply(NOTIFY_KEY);

		public static final ImmutableList<IConfigBase> OPTIONS = ImmutableList.of(
				ACTIVITY_OUTPUT, PLACEMENT, SCHEMATIC, SUBSTITUTIONS, CONTAINER_MARKS, CONTAINER_CONTENTS, STATUS,
				ACCESS, ASSIGNMENTS, ONLY_MY_ASSIGNMENTS, SHOW_OWN_ACTIVITY, SOUND_FOR_ME, NOTIFICATION_COOLDOWN,
				FEEDBACK, SHOW_CONNECTION_MESSAGES, POPUP_POSITION, POPUP_OFFSET_X, POPUP_OFFSET_Y, POPUP_SCALE,
				POPUP_WIDTH, POPUP_SECONDS, POPUP_MAX_VISIBLE
		);
	}

	private static final String HUD_KEY = Logisticmatica.MOD_ID + ".config.hud";

	public static class Hud {
		public static final ConfigBoolean    ENABLED         = new ConfigBoolean("hudEnabled", true).apply(HUD_KEY);
		public static final ConfigBoolean    RENDER_IN_GUIS  = new ConfigBoolean("hudRenderInGuis", false).apply(HUD_KEY);
		public static final ConfigBoolean    RENDER_IN_CHAT  = new ConfigBoolean("hudRenderInChat", true).apply(HUD_KEY);
		public static final ConfigOptionList ALIGNMENT       = new ConfigOptionList("hudAlignment", HudAlignment.TOP_LEFT).apply(HUD_KEY);
		public static final ConfigInteger    OFFSET_X        = new ConfigInteger("hudOffsetX", 4, 0, 32000).apply(HUD_KEY);
		public static final ConfigInteger    OFFSET_Y        = new ConfigInteger("hudOffsetY", 4, 0, 32000).apply(HUD_KEY);
		public static final ConfigDouble     SCALE           = new ConfigDouble("hudScale", 1.0, 0.1, 4.0).apply(HUD_KEY);
		public static final ConfigInteger    MAX_LINES       = new ConfigInteger("hudMaxLines", 12, 0, 1024).apply(HUD_KEY);
		/** Hides materials whose containers already hold the full requirement ("fully supplied"). */
		public static final ConfigBoolean    HIDE_SUPPLIED   = new ConfigBoolean("hudHideSupplied", false).apply(HUD_KEY);
		/** Hides materials that are already placed in the world ("already built"). */
		public static final ConfigBoolean    HIDE_BUILT      = new ConfigBoolean("hudHideBuilt", true).apply(HUD_KEY);
		public static final ConfigOptionList MATERIAL_SORT   = new ConfigOptionList("hudMaterialSort", MaterialSortMode.SHORTAGE).apply(HUD_KEY);
		public static final ConfigBoolean    MATERIAL_SORT_DESCENDING = new ConfigBoolean("hudMaterialSortDescending", true).apply(HUD_KEY);
		public static final ConfigOptionList MATERIAL_AMOUNT = new ConfigOptionList("hudMaterialAmount", MaterialAmountMode.REMAINING).apply(HUD_KEY);
		public static final ConfigOptionList AMOUNT_FORMAT   = new ConfigOptionList("hudAmountFormat", AmountFormat.STACKS).apply(HUD_KEY);
		public static final ConfigBoolean    SHOW_PROGRESS   = new ConfigBoolean("hudShowProgress", true).apply(HUD_KEY);
		public static final ConfigBoolean    SHOW_ASSIGNMENTS = new ConfigBoolean("hudShowAssignments", true).apply(HUD_KEY);
		public static final ConfigBoolean    SHOW_WAYPOINT   = new ConfigBoolean("hudShowWaypoint", true).apply(HUD_KEY);
		public static final ConfigBoolean    SHOW_HEADER     = new ConfigBoolean("hudShowHeader", true).apply(HUD_KEY);
		public static final ConfigBoolean    SHOW_BACKGROUND = new ConfigBoolean("hudBackground", true).apply(HUD_KEY);
		public static final ConfigBoolean    SHOW_ITEM_ICONS = new ConfigBoolean("hudShowItemIcons", true).apply(HUD_KEY);
		public static final ConfigBoolean    CONTAINER_VISUALS_ENABLED = new ConfigBoolean("hudContainerVisualsEnabled", true).apply(HUD_KEY);
		public static final ConfigBoolean    SHOW_CONTAINER_LABELS = new ConfigBoolean("hudContainerLabels", true).apply(HUD_KEY);
		public static final ConfigBoolean    LABEL_SEE_THROUGH     = new ConfigBoolean("hudLabelSeeThrough", false).apply(HUD_KEY);
		public static final ConfigOptionList LABEL_LAYOUT          = new ConfigOptionList("hudContainerLabelLayout", ContainerLabelLayout.VERTICAL).apply(HUD_KEY);
		public static final ConfigInteger    LABEL_MAX_ITEMS       = new ConfigInteger("hudContainerLabelMaxItems", 12, 1, 64).apply(HUD_KEY);
		public static final ConfigInteger    LABEL_MAX_CONTAINERS  = new ConfigInteger("hudContainerLabelMaxContainers", 12, 1, 128).apply(HUD_KEY);
		public static final ConfigInteger    LABEL_RANGE           = new ConfigInteger("hudContainerLabelRange", 48, 4, 256).apply(HUD_KEY);
		public static final ConfigInteger    HIGHLIGHT_RANGE       = new ConfigInteger("hudContainerHighlightRange", 96, 4, 512).apply(HUD_KEY);
		public static final ConfigBoolean    HIGHLIGHT_SCHEMATIC_COLORS = new ConfigBoolean("hudHighlightSchematicColors", true).apply(HUD_KEY);
		public static final ConfigBoolean    OUTLINE_SEE_THROUGH   = new ConfigBoolean("hudOutlineSeeThrough", true).apply(HUD_KEY);
		public static final ConfigBoolean    OUTLINE_FILL          = new ConfigBoolean("hudOutlineFill", true).apply(HUD_KEY);
		public static final ConfigBoolean    SHOW_CONTAINER_PEEK   = new ConfigBoolean("hudContainerPeek", true).apply(HUD_KEY);
		public static final ConfigOptionList PEEK_ALIGNMENT        = new ConfigOptionList("hudPeekAlignment", HudAlignment.BOTTOM_RIGHT).apply(HUD_KEY);
		public static final ConfigInteger    PEEK_OFFSET_X         = new ConfigInteger("hudPeekOffsetX", 4, 0, 32000).apply(HUD_KEY);
		public static final ConfigInteger    PEEK_OFFSET_Y         = new ConfigInteger("hudPeekOffsetY", 4, 0, 32000).apply(HUD_KEY);
		public static final ConfigDouble     PEEK_SCALE            = new ConfigDouble("hudPeekScale", 1.0, 0.1, 4.0).apply(HUD_KEY);

		public static final ImmutableList<IConfigBase> OPTIONS = ImmutableList.of(
				ENABLED, RENDER_IN_GUIS, RENDER_IN_CHAT, ALIGNMENT, OFFSET_X, OFFSET_Y, SCALE, MAX_LINES,
				HIDE_BUILT, HIDE_SUPPLIED, MATERIAL_SORT, MATERIAL_SORT_DESCENDING, MATERIAL_AMOUNT, AMOUNT_FORMAT,
				SHOW_HEADER, SHOW_BACKGROUND, SHOW_ITEM_ICONS, SHOW_PROGRESS, SHOW_ASSIGNMENTS, SHOW_WAYPOINT,
				CONTAINER_VISUALS_ENABLED, SHOW_CONTAINER_LABELS, LABEL_SEE_THROUGH, LABEL_LAYOUT, LABEL_MAX_ITEMS,
				LABEL_MAX_CONTAINERS, LABEL_RANGE, HIGHLIGHT_RANGE, HIGHLIGHT_SCHEMATIC_COLORS,
				OUTLINE_SEE_THROUGH, OUTLINE_FILL,
				SHOW_CONTAINER_PEEK, PEEK_ALIGNMENT, PEEK_OFFSET_X, PEEK_OFFSET_Y, PEEK_SCALE
		);
	}

	private static final String COLORS_KEY = Logisticmatica.MOD_ID + ".config.colors";

	public static class Colors {
		public static final ConfigColor TEXT                = new ConfigColor("colorText",              "#FFFFFFFF").apply(COLORS_KEY);
		public static final ConfigColor HEADER              = new ConfigColor("colorHeader",            "#FFFFAA00").apply(COLORS_KEY);
		public static final ConfigColor HAVE                = new ConfigColor("colorHave",              "#FF55FF55").apply(COLORS_KEY);
		public static final ConfigColor MISSING             = new ConfigColor("colorMissing",           "#FFFF5555").apply(COLORS_KEY);
		public static final ConfigColor BACKGROUND          = new ConfigColor("colorBackground",        "#B0000000").apply(COLORS_KEY);
		public static final ConfigColor CONTAINER_HIGHLIGHT = new ConfigColor("colorContainerHighlight", "#FF55FF55").apply(COLORS_KEY);
		/** Dark enough to stay readable over a minimap or bright terrain. */
		public static final ConfigColor POPUP_BACKGROUND    = new ConfigColor("colorPopupBackground",   "#E8101014").apply(COLORS_KEY);

		public static final ImmutableList<IConfigBase> OPTIONS = ImmutableList.of(
				TEXT, HEADER, HAVE, MISSING, BACKGROUND, CONTAINER_HIGHLIGHT, POPUP_BACKGROUND
		);
	}

	private static final String HOTKEYS_KEY = Logisticmatica.MOD_ID + ".config.hotkeys";

	public static class Hotkeys {
		// RELEASE_EXCLUSIVE so a single-key bind (e.g. "T") fires on release AND is suppressed whenever
		// a chord that uses it already fired (e.g. "T + C") — exclusive keybinds only trigger when no
		// other keybind fired that cycle, so holding T as a prefix no longer opens the menu afterwards.
		public static final ConfigHotkey OPEN_MENU             = new ConfigHotkey("openMenu", "", KeybindSettings.RELEASE_EXCLUSIVE).apply(HOTKEYS_KEY);
		public static final ConfigHotkey OPEN_MATERIAL_LIST     = new ConfigHotkey("openMaterialList", "").apply(HOTKEYS_KEY);
		public static final ConfigHotkey OPEN_FOCUS_PICKER      = new ConfigHotkey("openFocusPicker", "").apply(HOTKEYS_KEY);
		public static final ConfigHotkey OPEN_CONTAINER_OVERVIEW = new ConfigHotkey("openContainerOverview", "").apply(HOTKEYS_KEY);
		public static final ConfigHotkey OPEN_SUBSTITUTIONS     = new ConfigHotkey("openSubstitutions", "").apply(HOTKEYS_KEY);
		public static final ConfigHotkey CYCLE_HUD_PAGE         = new ConfigHotkey("cycleHudPage", "").apply(HOTKEYS_KEY);
		public static final ConfigHotkey TOGGLE_HUD             = new ConfigHotkey("toggleHud", "").apply(HOTKEYS_KEY);
		public static final ConfigHotkey MARK_CONTAINER         = new ConfigHotkey("markContainer", "").apply(HOTKEYS_KEY);
		public static final ConfigHotkey MARK_AREA              = new ConfigHotkey("markArea", "").apply(HOTKEYS_KEY);
		public static final ConfigHotkey CLEAR_WAYPOINT         = new ConfigHotkey("clearWaypoint", "").apply(HOTKEYS_KEY);

		public static final ImmutableList<IHotkey> HOTKEY_LIST = ImmutableList.of(
				OPEN_MENU, OPEN_MATERIAL_LIST, OPEN_FOCUS_PICKER, OPEN_CONTAINER_OVERVIEW, OPEN_SUBSTITUTIONS,
				CYCLE_HUD_PAGE, TOGGLE_HUD, MARK_CONTAINER, MARK_AREA, CLEAR_WAYPOINT
		);
	}

	public static void loadFromFile() {
		Path configFile = FileUtils.getConfigDirectory().resolve(CONFIG_FILE_NAME);

		if (Files.exists(configFile) && Files.isReadable(configFile)) {
			JsonElement element = JsonUtils.parseJsonFile(configFile);

			if (element != null && element.isJsonObject()) {
				JsonObject root = element.getAsJsonObject();
				ConfigMigration.migrateRenamedOptions(root);

				ConfigUtils.readConfigBase(root, "Generic", Generic.OPTIONS);
				ConfigUtils.readConfigBase(root, "Notifications", Notifications.OPTIONS);
				ConfigUtils.readConfigBase(root, "HUD", Hud.OPTIONS);
				ConfigUtils.readConfigBase(root, "Colors", Colors.OPTIONS);
				ConfigUtils.readConfigBase(root, "Hotkeys", Hotkeys.HOTKEY_LIST);

				Logisticmatica.LOGGER.debug("[{}] Loaded config from '{}'.", Logisticmatica.MOD_NAME, configFile);
			} else {
				Logisticmatica.LOGGER.warn("[{}] Failed to read config file '{}'.", Logisticmatica.MOD_NAME, configFile);
			}
		}
	}

	public static void saveToFile() {
		Path dir = FileUtils.getConfigDirectory();

		if (!Files.exists(dir)) {
			FileUtils.createDirectoriesIfMissing(dir);
		}

		if (Files.isDirectory(dir)) {
			JsonObject root = new JsonObject();

			ConfigUtils.writeConfigBase(root, "Generic", Generic.OPTIONS);
			ConfigUtils.writeConfigBase(root, "Notifications", Notifications.OPTIONS);
			ConfigUtils.writeConfigBase(root, "HUD", Hud.OPTIONS);
			ConfigUtils.writeConfigBase(root, "Colors", Colors.OPTIONS);
			ConfigUtils.writeConfigBase(root, "Hotkeys", Hotkeys.HOTKEY_LIST);

			JsonUtils.writeJsonToFile(root, dir.resolve(CONFIG_FILE_NAME));
		}
	}

	@Override
	public void load() {
		loadFromFile();
	}

	@Override
	public void save() {
		saveToFile();
	}
}
