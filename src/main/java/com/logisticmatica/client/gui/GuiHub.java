package com.logisticmatica.client.gui;

import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.button.ButtonBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.gui.button.IButtonActionListener;
import fi.dy.masa.malilib.gui.Message.MessageType;
import fi.dy.masa.malilib.util.StringUtils;

import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.materials.MaterialListBase;
import fi.dy.masa.litematica.schematic.LitematicaSchematic;

import com.logisticmatica.client.FocusState;
import com.logisticmatica.client.ProjectProgress;
import com.logisticmatica.client.SchematicKey;
import com.logisticmatica.client.notify.Notify;

/**
 * The central hub screen for Logisticmatica — one place that reaches every feature (material list,
 * focus, container overview, substitutions, settings) instead of a scatter of hotkeys. Every screen
 * opened from here is given this hub as its parent, so "Back" always returns here and the navigation
 * stays consistent. The Sharing entry opens the server-authoritative project directory when the
 * server component is available and otherwise explains that local features remain usable.
 */
public class GuiHub extends GuiBase {
	private static final int BUTTON_WIDTH = 220;

	public GuiHub() {
		this.title = StringUtils.translate("logisticmatica.gui.title.menu");
	}

	@Override
	public void initGui() {
		super.initGui();

		int x = 12;
		int y = 30;

		// What the menu works on right now, so the player knows whether to pick a project first.
		String focusedKey = FocusState.getSchematicKey();
		if (focusedKey == null) {
			this.text(x, y, 0xFFFFAA00, StringUtils.translate("logisticmatica.gui.menu.no_focus"));
		} else {
			this.text(x, y, 0xFF55FF55, StringUtils.translate("logisticmatica.gui.menu.focused",
					SchematicKey.displayName(focusedKey)));
			ProjectProgress progress = ProjectProgress.of(DataManager.getMaterialList());
			if (progress != null) {
				this.text(x + 8 + this.getStringWidth(StringUtils.translate("logisticmatica.gui.menu.focused",
						SchematicKey.displayName(focusedKey))), y, 0xFF55FFFF, StringUtils.translate(
						"logisticmatica.gui.hud.progress", ProjectProgress.percent(progress.builtPermille()),
						ProjectProgress.percent(progress.collectedPermille())));
			}
		}
		y += 18;

		this.addMenuButton(x, y, "projects", true, () -> this.open(new GuiProjects()));
		y += 24;
		this.addMenuButton(x, y, "material_list", true, this::openMaterialList);
		y += 24;
		this.addMenuButton(x, y, "containers", true, () -> this.open(new GuiContainerOverview()));
		y += 24;
		this.addMenuButton(x, y, "substitutions", true, this::openSubstitutions);
		y += 24;
		this.addMenuButton(x, y, "settings", true, () -> this.open(new GuiConfigs()));

		String back = StringUtils.translate("logisticmatica.gui.button.back");
		// Bottom right, like the Back button of every other Logisticmatica screen.
		ButtonGeneric backButton = new ButtonGeneric(this.getScreenWidth() - this.getStringWidth(back) - 30,
				this.getScreenHeight() - 34, this.getStringWidth(back) + 20, 20, back);
		this.addButton(backButton, new Listener(() -> GuiBase.openGui(this.getParent())));
	}

	private void addMenuButton(int x, int y, String id, boolean enabled, Runnable action) {
		ButtonGeneric button = new ButtonGeneric(x, y, BUTTON_WIDTH, 20,
				StringUtils.translate("logisticmatica.gui.button.menu." + id));
		button.setEnabled(enabled);
		this.addButton(button, new Listener(action));
		this.text(x + BUTTON_WIDTH + 8, y + 6, 0xFFA0A0A0,
				StringUtils.translate("logisticmatica.gui.button.menu." + id + ".hover"));
	}

	private void text(int x, int y, int color, String text) {
		// addLabel formats its text again, so a literal percent sign has to be doubled.
		this.addLabel(x, y, this.getStringWidth(text), 10, color, text.replace("%", "%%"));
	}

	/** Opens a child screen with this hub as its parent, so its "Back" returns here. */
	private void open(GuiBase gui) {
		gui.setParent(this);
		GuiBase.openGui(gui);
	}

	private void openMaterialList() {
		MaterialListBase materialList = DataManager.getMaterialList();
		if (materialList != null) {
			this.open(new GuiMaterialListView(materialList));
		} else {
			openProjectsWithHint(this, "logisticmatica.message.material_list.no_focus");
		}
	}

	private void openSubstitutions() {
		LitematicaSchematic schematic = FocusState.getSchematic();

		if (schematic == null) {
			openProjectsWithHint(this, "logisticmatica.message.substitutions.no_focus");
			return;
		}

		this.open(new GuiSubstitutions(schematic));
	}

	/**
	 * Opens the project list and explains why. The message is added after the list is open: a message
	 * added to the previous screen disappears with it.
	 */
	static void openProjectsWithHint(@javax.annotation.Nullable net.minecraft.client.gui.screens.Screen parent,
			String messageKey) {
		GuiProjects projects = new GuiProjects();
		projects.setParent(parent);
		GuiBase.openGui(projects);
		Notify.show(MessageType.WARNING, messageKey);
	}

	private record Listener(Runnable action) implements IButtonActionListener {
		@Override
		public void actionPerformedWithButton(ButtonBase button, int mouseButton) {
			this.action.run();
		}
	}
}
