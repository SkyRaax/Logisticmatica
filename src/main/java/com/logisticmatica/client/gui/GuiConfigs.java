package com.logisticmatica.client.gui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import fi.dy.masa.malilib.config.IConfigBase;
import fi.dy.masa.malilib.gui.GuiConfigsBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.util.StringUtils;

import com.logisticmatica.Logisticmatica;
import com.logisticmatica.client.config.Configs;

/**
 * The in-game config screen for Logisticmatica: the shared tab row on top, then one sub-tab per
 * option group so the list stays short (General, HUD, Containers, Notifications, Colors, Hotkeys).
 */
public class GuiConfigs extends GuiConfigsBase {
	/** Remembered while the game runs, like Litematica's own config tabs. */
	private static ConfigTab tab = ConfigTab.GENERAL;

	/** Option name prefixes that belong to the container visuals rather than the material HUD. */
	private static final String[] CONTAINER_PREFIXES = { "hudContainer", "hudLabel", "hudHighlight", "hudOutline", "hudPeek" };

	public GuiConfigs() {
		super(10, NavBar.Y + NavBar.HEIGHT + 30, Logisticmatica.MOD_ID, null, "logisticmatica.gui.title.configs",
				Logisticmatica.MOD_VERSION);
		this.useTitleHierarchy = false;
	}

	/** A config screen that starts on the given tab, e.g. from a project's notification screen. */
	public static GuiConfigs openAt(ConfigTab start) {
		tab = start;
		return new GuiConfigs();
	}

	@Override
	public void initGui() {
		super.initGui();
		this.clearOptions();
		NavBar.add(this, NavBar.Tab.SETTINGS);

		int x = 12;
		int y = NavBar.Y + NavBar.HEIGHT + 4;
		for (ConfigTab option : ConfigTab.values()) {
			String label = StringUtils.translate("logisticmatica.gui.config_tab." + option.name().toLowerCase(Locale.ROOT));
			int width = this.getStringWidth(label) + 10;
			ButtonGeneric button = new ButtonGeneric(x, y, width, 20, label);
			button.setEnabled(option != tab);
			this.addButton(button, (pressed, mouseButton) -> {
				tab = option;
				this.reCreateListWidget();
				this.getListWidget().resetScrollbarPosition();
				this.initGui();
			});
			x += width + 2;
		}
	}

	@Override
	public List<ConfigOptionWrapper> getConfigs() {
		List<IConfigBase> options = new ArrayList<>();
		switch (tab) {
			case GENERAL -> options.addAll(Configs.Generic.OPTIONS);
			case HUD -> Configs.Hud.OPTIONS.stream().filter(option -> !isContainerOption(option)).forEach(options::add);
			case CONTAINERS -> Configs.Hud.OPTIONS.stream().filter(GuiConfigs::isContainerOption).forEach(options::add);
			case NOTIFICATIONS -> {
				options.addAll(Configs.Notifications.OPTIONS);
				// The pop-up colour lives with the other colours but is easiest to find here.
				options.add(Configs.Colors.POPUP_BACKGROUND);
			}
			case COLORS -> options.addAll(Configs.Colors.OPTIONS);
			case HOTKEYS -> options.addAll(Configs.Hotkeys.HOTKEY_LIST);
		}
		return ConfigOptionWrapper.createFor(options);
	}

	private static boolean isContainerOption(IConfigBase option) {
		for (String prefix : CONTAINER_PREFIXES) {
			if (option.getName().startsWith(prefix)) return true;
		}
		return false;
	}

	public enum ConfigTab {
		GENERAL, HUD, CONTAINERS, NOTIFICATIONS, COLORS, HOTKEYS
	}
}
