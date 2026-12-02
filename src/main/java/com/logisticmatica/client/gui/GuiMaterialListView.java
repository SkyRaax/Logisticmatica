package com.logisticmatica.client.gui;

import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.GuiListBase;
import fi.dy.masa.malilib.gui.GuiTextFieldGeneric;
import fi.dy.masa.malilib.gui.Message.MessageType;
import fi.dy.masa.malilib.gui.button.ButtonBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.gui.button.IButtonActionListener;
import fi.dy.masa.malilib.gui.interfaces.ITextFieldListener;
import fi.dy.masa.malilib.gui.wrappers.TextFieldType;
import fi.dy.masa.malilib.interfaces.ICompletionListener;
import fi.dy.masa.malilib.util.GuiUtils;
import fi.dy.masa.malilib.util.StringUtils;

import fi.dy.masa.litematica.materials.MaterialListBase;
import fi.dy.masa.litematica.materials.MaterialListEntry;
import fi.dy.masa.litematica.materials.MaterialListUtils;
import fi.dy.masa.litematica.schematic.LitematicaSchematic;

import com.logisticmatica.client.FocusState;
import com.logisticmatica.client.FocusController;
import com.logisticmatica.client.MaterialExport;
import com.logisticmatica.client.config.Configs;
import com.logisticmatica.client.config.MaterialAmountMode;
import com.logisticmatica.client.notify.Notify;

/**
 * A lean material-list screen for Logisticmatica, built on MaLiLib's list-widget framework.
 * <p>
 * Mirrors the essential setup of Litematica's {@code GuiMaterialList} (same list geometry and
 * completion-listener wiring) while sharing every persistent presentation setting with the HUD.
 * The item rows are drawn by {@link WidgetMaterialEntry}.
 */
public class GuiMaterialListView extends GuiListBase<MaterialListEntry, WidgetMaterialEntry, WidgetListMaterialView>
                                 implements ICompletionListener
{
	private final MaterialListBase materialList;

	public GuiMaterialListView(MaterialListBase materialList)
	{
		super(10, 78); // leave room for the navigation tab row, control row and column header

		this.materialList = materialList;
		this.materialList.setCompletionListener(this);
		this.title = StringUtils.translate("logisticmatica.gui.title.materials", this.materialList.getName());
		this.useTitleHierarchy = false;

		// Refresh the "available" counts against the current player inventory.
		// (this.mc.player may be null on a title screen etc.; updateAvailableCounts() handles that.)
		MaterialListUtils.updateAvailableCounts(this.materialList.getMaterialsAll(), this.mc.player);
	}

	public MaterialListBase getMaterialList()
	{
		return this.materialList;
	}

	@Override
	protected int getBrowserWidth()
	{
		return this.getScreenWidth() - 20;
	}

	@Override
	protected int getBrowserHeight()
	{
		return this.getScreenHeight() - 114;
	}

	@Override
	protected WidgetListMaterialView createListWidget(int listX, int listY)
	{
		return new WidgetListMaterialView(listX, listY, this.getBrowserWidth(), this.getBrowserHeight(), this);
	}

	@Override
	public void initGui()
	{
		// GuiListBase.initGui() clears all elements and (re)creates + refreshes the list widget.
		// The screen title (this.title == materialList.getTitle()) is drawn automatically by GuiBase.
		super.initGui();

		NavBar.add(this, NavBar.Tab.MATERIALS);

		final int y = 44;
		final int gap = 2;
		int x = 12;

		// Search text field: filters the list by item display name. Its text is restored from the
		// list widget so the active filter survives a re-init (e.g. from onTaskCompleted()).
		WidgetListMaterialView listWidget = this.getListWidget();
		GuiTextFieldGeneric searchField = new GuiTextFieldGeneric(x, y, 160, 16, this.font);

		if (listWidget != null)
		{
			searchField.setValueWrapper(listWidget.getFilterTextRaw());
		}

		this.addTextField(searchField, new SearchFieldListener(this), TextFieldType.STRING);
		x += 160 + 6;

		// "Refresh" button (re-creates the material list from the schematic/placement/area)
		x += this.createButton(x, y, ButtonListener.Type.REFRESH) + gap;

		// Explicit master switch for Logisticmatica's own material HUD.
		x += this.createButton(x, y, Configs.Hud.ENABLED.getBooleanValue()
				? ButtonListener.Type.HIDE_HUD : ButtonListener.Type.SHOW_HUD) + gap;

		// Every view setting is shared live by this list and the in-game HUD.
		x += this.createButton(x, y, ButtonListener.Type.SETTINGS) + gap;

		// Export: shopping list to the clipboard, or the whole list as CSV.
		x += this.createButton(x, y, ButtonListener.Type.COPY_MISSING) + gap;
		x += this.createButton(x, y, ButtonListener.Type.EXPORT_CSV) + gap;

		// Column header, so the two numbers on the right explain themselves.
		String material = StringUtils.translate("logisticmatica.gui.material.column.material");
		String amounts = StringUtils.translate(Configs.Hud.MATERIAL_AMOUNT.getOptionListValue() == MaterialAmountMode.REMAINING
				? "logisticmatica.gui.material.column.remaining" : "logisticmatica.gui.material.column.total");
		this.addLabel(14, 66, this.getStringWidth(material), 10, 0xFF909090, material);
		this.addLabel(this.getBrowserWidth() - this.getStringWidth(amounts) - 2, 66, this.getStringWidth(amounts), 10,
				0xFF909090, amounts);

		// Back / close button, bottom-right
		String backLabel = ButtonListener.Type.BACK.getDisplayName();
		int backWidth = this.getStringWidth(backLabel) + 20;
		int backX = this.getScreenWidth() - backWidth - 10;
		int backY = this.getScreenHeight() - 36;
		ButtonGeneric backButton = new ButtonGeneric(backX, backY, backWidth, 20, backLabel);
		this.addButton(backButton, new ButtonListener(ButtonListener.Type.BACK, this));
	}

	private int createButton(int x, int y, ButtonListener.Type type)
	{
		// width == -1 -> ButtonBase auto-sizes to the label width
		ButtonGeneric button = new ButtonGeneric(x, y, -1, 20, type.getDisplayName());
		button.setHoverStrings(type.getTranslationKey() + ".hover");
		this.addButton(button, new ButtonListener(type, this));
		return button.getWidth();
	}

	private void closeScreen()
	{
		// Returns to the parent screen, or to the game (null) when there is none.
		GuiBase.openGui(this.getParent());
	}

	private void openViewSettings()
	{
		GuiMaterialViewSettings gui = new GuiMaterialViewSettings();
		gui.setParent(this);
		GuiBase.openGui(gui);
	}

	@Override
	public void onTaskCompleted()
	{
		// Re-create the widgets when a material-list task finishes, but only if we're still the open screen.
		if (GuiUtils.getCurrentScreen() == this)
		{
			this.initGui();
		}
	}

	private record SearchFieldListener(GuiMaterialListView gui) implements ITextFieldListener<GuiTextFieldGeneric>
	{
		@Override
		public boolean onTextChange(GuiTextFieldGeneric textField)
		{
			WidgetListMaterialView listWidget = this.gui.getListWidget();

			if (listWidget != null)
			{
				listWidget.setFilterText(textField.getValueWrapper());
				listWidget.refreshEntries();
				listWidget.resetScrollbarPosition();
			}

			return true;
		}
	}

	private record ButtonListener(Type type, GuiMaterialListView parent) implements IButtonActionListener
	{
		@Override
		public void actionPerformedWithButton(ButtonBase button, int mouseButton)
		{
			switch (this.type)
			{
				case REFRESH:
					FocusController.refreshFocusedMaterials(true);
					break;

				case SETTINGS:
					this.parent.openViewSettings();
					return;

				case COPY_MISSING:
					int lines = MaterialExport.copyMissing(this.parent.getMaterialList());
					Notify.show(MessageType.SUCCESS, "logisticmatica.message.export.copied", lines);
					return;

				case EXPORT_CSV:
					try {
						java.nio.file.Path file = MaterialExport.writeCsv(this.parent.getMaterialList());
						Notify.show(MessageType.SUCCESS, "logisticmatica.message.export.csv",
								file.getFileName().toString());
					} catch (java.io.IOException e) {
						Notify.show(MessageType.ERROR, "logisticmatica.message.export.failed", e.getMessage());
					}
					return;

				case HIDE_HUD, SHOW_HUD:
					Configs.Hud.ENABLED.setBooleanValue(!Configs.Hud.ENABLED.getBooleanValue());
					Configs.saveToFile();
					break;

				case BACK:
					this.parent.closeScreen();
					return; // The screen is closing; don't re-init it below.
			}

			this.parent.initGui(); // Re-create buttons/text fields to reflect the new state
		}

		private enum Type
		{
			REFRESH       ("logisticmatica.gui.button.material_list.refresh"),
			HIDE_HUD      ("logisticmatica.gui.button.material_list.hide_hud"),
			SHOW_HUD      ("logisticmatica.gui.button.material_list.show_hud"),
			SETTINGS      ("logisticmatica.gui.button.material_list.settings"),
			COPY_MISSING  ("logisticmatica.gui.button.material_list.copy_missing"),
			EXPORT_CSV    ("logisticmatica.gui.button.material_list.export_csv"),
			BACK          ("logisticmatica.gui.button.back");

			private final String translationKey;

			Type(String translationKey)
			{
				this.translationKey = translationKey;
			}

			public String getTranslationKey()
			{
				return this.translationKey;
			}

			public String getDisplayName()
			{
				return StringUtils.translate(this.translationKey);
			}
		}
	}
}
