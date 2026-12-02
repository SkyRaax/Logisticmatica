package com.logisticmatica.client.gui;

import net.minecraft.world.level.block.Block;

import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.GuiListBase;
import fi.dy.masa.malilib.gui.GuiTextFieldGeneric;
import fi.dy.masa.malilib.gui.button.ButtonBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.gui.button.IButtonActionListener;
import fi.dy.masa.malilib.gui.interfaces.ITextFieldListener;
import fi.dy.masa.malilib.gui.wrappers.TextFieldType;
import fi.dy.masa.malilib.util.StringUtils;

import fi.dy.masa.litematica.schematic.LitematicaSchematic;

import com.logisticmatica.client.SubstitutionManager;
import com.logisticmatica.client.notify.Notify;

/**
 * Edits the material substitutions for one schematic. The list shows the schematic's original blocks;
 * click a row to pick (or change) its replacement from a searchable block list, or click a row's
 * reset button to clear just that material. "Reset all" clears every substitution. The swap is a
 * non-destructive overlay — the ghost render, verifier and material list follow it, the file does not
 * change.
 */
public class GuiSubstitutions extends GuiListBase<Block, WidgetSubstitutionEntry, WidgetListSubstitutions> {
	private final LitematicaSchematic schematic;
	private String filterText = "";
	private final java.util.Map<Block, Long> counts;

	public GuiSubstitutions(LitematicaSchematic schematic) {
		super(10, 66); // leave room for the navigation tab row + control row

		this.schematic = schematic;
		this.useTitleHierarchy = false;
		this.title = StringUtils.translate("logisticmatica.gui.title.substitutions",
				schematic.getMetadata().getName());
		this.counts = com.logisticmatica.client.Substitutions.blockCounts(schematic);
	}

	/** How often an original block occurs in the schematic (F6). */
	public long count(Block block) {
		return this.counts.getOrDefault(block, 0L);
	}

	/**
	 * A shared project's substitutions are server state: without the substitution right the editor is
	 * read-only and says why (U13), instead of letting changes be reverted afterwards.
	 */
	public boolean isLocked() {
		var project = com.logisticmatica.client.share.ClientShareManager.getInstance().projectFor(this.schematic);
		return project != null && !project.can(com.logisticmatica.share.SharePermission.SUBSTITUTE);
	}

	public void showLockedMessage() {
		com.logisticmatica.client.notify.Notify.show(fi.dy.masa.malilib.gui.Message.MessageType.WARNING, "logisticmatica.gui.substitutions.locked");
	}

	public LitematicaSchematic getSchematic() {
		return this.schematic;
	}

	/** Opens the block picker to choose a replacement for {@code original}. */
	public void openPicker(Block original) {
		if (this.isLocked()) {
			this.showLockedMessage();
			return;
		}
		GuiBlockPicker picker = new GuiBlockPicker(
				StringUtils.translate("logisticmatica.gui.title.block_picker", original.getName().getString()), original,
				picked -> SubstitutionManager.getInstance().setSubstitute(this.schematic, original, picked));
		picker.setParent(this);
		GuiBase.openGui(picker);
	}

	@Override
	protected int getBrowserWidth() {
		return this.getScreenWidth() - 20;
	}

	@Override
	protected int getBrowserHeight() {
		return this.getScreenHeight() - 102;
	}

	@Override
	protected WidgetListSubstitutions createListWidget(int listX, int listY) {
		return new WidgetListSubstitutions(listX, listY, this.getBrowserWidth(), this.getBrowserHeight(), this);
	}

	@Override
	public void initGui() {
		super.initGui();

		NavBar.add(this, NavBar.Tab.SUBSTITUTIONS);

		final int y = 44;
		int x = 12;

		WidgetListSubstitutions listWidget = this.getListWidget();
		GuiTextFieldGeneric searchField = new GuiTextFieldGeneric(x, y, 160, 16, this.font);
		searchField.setValueWrapper(this.filterText);

		if (listWidget != null) {
			listWidget.setFilterText(this.filterText);
		}

		this.addTextField(searchField, new SearchFieldListener(this), TextFieldType.STRING);
		x += 160 + 6;

		boolean locked = this.isLocked();
		ButtonGeneric resetAll = new ButtonGeneric(x, y, -1, 20,
				StringUtils.translate("logisticmatica.gui.button.substitution.reset_all"));
		resetAll.setEnabled(!locked);
		this.addButton(resetAll, new ResetAllListener(this));
		x += resetAll.getWidth() + 4;

		ButtonGeneric family = new ButtonGeneric(x, y, -1, 20,
				StringUtils.translate("logisticmatica.gui.button.substitution.swap_family"));
		family.setHoverStrings("logisticmatica.gui.button.substitution.swap_family.description");
		java.util.List<String> families = com.logisticmatica.client.Substitutions.familiesIn(
				com.logisticmatica.client.Substitutions.originalBlocks(this.schematic));
		family.setEnabled(!locked && !families.isEmpty());
		this.addButton(family, (button, mouseButton) -> this.openFamilySwap(families));
		x += family.getWidth() + 8;

		String hint = StringUtils.translate(locked ? "logisticmatica.gui.substitutions.locked"
				: "logisticmatica.gui.label.substitution.hint");
		int hintWidth = this.getStringWidth(hint);
		// Next to the buttons when it fits, otherwise on the bottom line beside "Back".
		if (x + hintWidth <= this.getScreenWidth() - 10) {
			this.addLabel(x, y + 4, hintWidth, 12, locked ? 0xFFFFAA00 : 0xFFAAAAAA, hint);
		} else {
			this.addLabel(12, this.getScreenHeight() - 32, hintWidth, 12, locked ? 0xFFFFAA00 : 0xFFAAAAAA, hint);
		}

		String backLabel = StringUtils.translate("logisticmatica.gui.button.back");
		int backWidth = this.getStringWidth(backLabel) + 20;
		ButtonGeneric backButton = new ButtonGeneric(this.getScreenWidth() - backWidth - 10,
				this.getScreenHeight() - 36, backWidth, 20, backLabel);
		this.addButton(backButton, new BackListener(this));
	}

	/** Family swap (F5): pick the family used in the schematic, then the family to use instead. */
	private void openFamilySwap(java.util.List<String> families) {
		GuiOptionPicker<String> source = new GuiOptionPicker<>(
				StringUtils.translate("logisticmatica.gui.title.swap_family_from"), families, "",
				GuiSubstitutions::familyName,
				family -> StringUtils.translate("logisticmatica.gui.substitutions.family_blocks",
						this.familyBlockCount(family), this.familyPlacedCount(family)),
				from -> {
					java.util.List<String> targets = new java.util.ArrayList<>(
							com.logisticmatica.client.Substitutions.isWoodFamily(from)
									? com.logisticmatica.client.Substitutions.WOOD_FAMILIES
									: com.logisticmatica.client.Substitutions.STONE_FAMILIES);
					targets.remove(from);
					targets.sort(java.util.Comparator.naturalOrder());
					GuiOptionPicker<String> target = new GuiOptionPicker<>(
							StringUtils.translate("logisticmatica.gui.title.swap_family_to", familyName(from)), targets, "",
							GuiSubstitutions::familyName,
							to -> StringUtils.translate("logisticmatica.gui.substitutions.family_matches",
									com.logisticmatica.client.Substitutions.familySwap(
											com.logisticmatica.client.Substitutions.originalBlocks(this.schematic), from, to).size(),
									this.familyBlockCount(from)),
							to -> {
								java.util.Map<Block, Block> pairs = com.logisticmatica.client.Substitutions.familySwap(
										com.logisticmatica.client.Substitutions.originalBlocks(this.schematic), from, to);
								SubstitutionManager.getInstance().setSubstitutes(this.schematic, pairs);
								// Return to this screen first: a message added to the picker vanishes with it.
								GuiBase.openGui(this);
								int unmatched = this.familyBlockCount(from) - pairs.size();
								Notify.show(fi.dy.masa.malilib.gui.Message.MessageType.SUCCESS, unmatched > 0
												? "logisticmatica.message.substitution.family_swapped_partial"
												: "logisticmatica.message.substitution.family_swapped",
										pairs.size(), familyName(from), familyName(to), unmatched);
							});
					target.setParent(this);
					GuiBase.openGui(target);
				});
		source.setParent(this);
		GuiBase.openGui(source);
	}

	/** How many blocks of a family the schematic places in total. */
	private long familyPlacedCount(String family) {
		long count = 0;
		for (java.util.Map.Entry<Block, Long> entry : this.counts.entrySet()) {
			if (family.equals(com.logisticmatica.client.Substitutions.familyOf(entry.getKey()))) count += entry.getValue();
		}
		return count;
	}

	/** How many different block types of a family the schematic uses. */
	private int familyBlockCount(String family) {
		int count = 0;
		for (Block block : com.logisticmatica.client.Substitutions.originalBlocks(this.schematic)) {
			if (family.equals(com.logisticmatica.client.Substitutions.familyOf(block))) count++;
		}
		return count;
	}

	private static String familyName(String family) {
		return com.logisticmatica.client.Substitutions.familyName(family);
	}

	private record SearchFieldListener(GuiSubstitutions gui) implements ITextFieldListener<GuiTextFieldGeneric> {
		@Override
		public boolean onTextChange(GuiTextFieldGeneric textField) {
			this.gui.filterText = textField.getValueWrapper();

			WidgetListSubstitutions listWidget = this.gui.getListWidget();
			if (listWidget != null) {
				listWidget.setFilterText(this.gui.filterText);
				listWidget.refreshEntries();
				listWidget.resetScrollbarPosition();
			}

			return true;
		}
	}

	private record ResetAllListener(GuiSubstitutions gui) implements IButtonActionListener {
		@Override
		public void actionPerformedWithButton(ButtonBase button, int mouseButton) {
			if (this.gui.isLocked()) {
				this.gui.showLockedMessage();
				return;
			}
			SubstitutionManager.getInstance().clearAll(this.gui.schematic);

			WidgetListSubstitutions listWidget = this.gui.getListWidget();
			if (listWidget != null) {
				listWidget.refreshEntries();
			}
		}
	}

	private record BackListener(GuiSubstitutions gui) implements IButtonActionListener {
		@Override
		public void actionPerformedWithButton(ButtonBase button, int mouseButton) {
			GuiBase.openGui(this.gui.getParent());
		}
	}
}
