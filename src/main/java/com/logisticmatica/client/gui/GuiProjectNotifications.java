package com.logisticmatica.client.gui;

import java.util.UUID;

import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.util.StringUtils;

import com.logisticmatica.client.share.ProjectNotificationCategory;
import com.logisticmatica.client.share.ProjectNotificationSettings;

/**
 * Which messages this one project sends you. Every row shows whether it follows the global switch in
 * Settings > Notifications or has its own choice here; "Use Global Settings" drops all own choices.
 */
public final class GuiProjectNotifications extends GuiBase {
	private static final int BUTTON_WIDTH = 64;
	private final UUID projectId;

	public GuiProjectNotifications(UUID projectId, String projectName) {
		this.projectId = projectId;
		this.title = StringUtils.translate("logisticmatica.gui.title.project_notifications", projectName);
		this.useTitleHierarchy = false;
	}

	@Override
	public void initGui() {
		super.initGui();
		ProjectNotificationSettings settings = ProjectNotificationSettings.getInstance();
		int x = 12;
		int y = 28;
		String hint = StringUtils.translate("logisticmatica.gui.notifications.hint");
		this.addLabel(x, y, this.getStringWidth(hint), 12, 0xFFAAAAAA, hint);
		y += 18;

		int nameWidth = 0;
		for (ProjectNotificationCategory category : ProjectNotificationCategory.values()) {
			nameWidth = Math.max(nameWidth, this.getStringWidth(StringUtils.translate(category.translationKey())));
		}
		for (ProjectNotificationCategory category : ProjectNotificationCategory.values()) {
			boolean enabled = settings.isEnabled(this.projectId, category);
			boolean own = settings.hasOverride(this.projectId, category);
			String name = StringUtils.translate(category.translationKey());
			this.addLabel(x, y + 6, nameWidth, 10, 0xFFFFFFFF, name);

			String state = StringUtils.translate(enabled ? "logisticmatica.gui.notifications.on"
					: "logisticmatica.gui.notifications.off");
			ButtonGeneric toggle = new ButtonGeneric(x + nameWidth + 10, y, BUTTON_WIDTH, 20,
					(enabled ? "§a" : "§c") + state);
			toggle.setHoverStrings(category.translationKey() + ".description");
			this.addButton(toggle, (button, mouseButton) -> {
				ProjectNotificationSettings.getInstance().toggle(this.projectId, category);
				this.initGui();
			});

			String source = StringUtils.translate(own ? "logisticmatica.gui.notifications.source.project"
					: "logisticmatica.gui.notifications.source.global");
			this.addLabel(x + nameWidth + BUTTON_WIDTH + 18, y + 6, this.getStringWidth(source), 10,
					own ? 0xFFFFAA00 : 0xFF808080, source);
			y += 22;
		}

		y += 6;
		String reset = StringUtils.translate("logisticmatica.gui.notifications.use_global");
		ButtonGeneric resetButton = new ButtonGeneric(x, y, this.getStringWidth(reset) + 20, 20, reset);
		resetButton.setEnabled(settings.hasOverrides(this.projectId));
		resetButton.setHoverStrings("logisticmatica.gui.notifications.use_global.hover");
		this.addButton(resetButton, (button, mouseButton) -> {
			ProjectNotificationSettings.getInstance().forget(this.projectId);
			this.initGui();
		});
		String global = StringUtils.translate("logisticmatica.gui.notifications.open_global");
		ButtonGeneric globalButton = new ButtonGeneric(x + resetButton.getWidth() + 4, y,
				this.getStringWidth(global) + 20, 20, global);
		globalButton.setHoverStrings("logisticmatica.gui.notifications.open_global.hover");
		this.addButton(globalButton, (button, mouseButton) -> {
			GuiConfigs configs = GuiConfigs.openAt(GuiConfigs.ConfigTab.NOTIFICATIONS);
			configs.setParent(this);
			GuiBase.openGui(configs);
		});

		String back = StringUtils.translate("logisticmatica.gui.button.back");
		ButtonGeneric backButton = new ButtonGeneric(this.getScreenWidth() - this.getStringWidth(back) - 30,
				this.getScreenHeight() - 34, this.getStringWidth(back) + 20, 20, back);
		this.addButton(backButton, (button, mouseButton) -> GuiBase.openGui(this.getParent()));
	}
}
