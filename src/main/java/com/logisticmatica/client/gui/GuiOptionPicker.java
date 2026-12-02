package com.logisticmatica.client.gui;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.button.ButtonBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.gui.button.IButtonActionListener;
import fi.dy.masa.malilib.util.StringUtils;

/**
 * Shows every choice at once (U4), e.g. all seven project phases, with its description, instead of
 * clicking through them one server round trip at a time. Picking one runs the callback and returns.
 */
public class GuiOptionPicker<T> extends GuiScrolling {
	private final List<T> options;
	private final T current;
	private final Function<T, String> label;
	private final Function<T, String> description;
	private final Consumer<T> onPick;

	public GuiOptionPicker(String title, List<T> options, T current, Function<T, String> label,
			Function<T, String> description, Consumer<T> onPick) {
		this.title = title;
		this.useTitleHierarchy = false;
		this.options = List.copyOf(options);
		this.current = current;
		this.label = label;
		this.description = description;
		this.onPick = onPick;
	}

	@Override
	public void initGui() {
		super.initGui();
		this.beginContent(30, this.getScreenHeight() - 40);
		int width = Math.min(420, this.getScreenWidth() - 40);
		int y = 30;
		for (T option : this.options) {
			boolean selected = option.equals(this.current);
			String text = (selected ? "▶ " : "") + this.label.apply(option);
			ButtonGeneric button = new ButtonGeneric(20, y, width, 20, text);
			button.setEnabled(!selected);
			this.button(button, new Pick<>(this, option));
			y += 22;
			y = this.wrapped(26, y, width - 12, 0xFFAAAAAA, this.description.apply(option));
			y += 2;
		}
		String back = StringUtils.translate("logisticmatica.gui.button.back");
		this.addButton(new ButtonGeneric(this.getScreenWidth() - this.getStringWidth(back) - 30,
				this.getScreenHeight() - 34, this.getStringWidth(back) + 20, 20, back),
				(button, mouseButton) -> GuiBase.openGui(this.getParent()));
		this.endContent();
	}

	private record Pick<T>(GuiOptionPicker<T> gui, T option) implements IButtonActionListener {
		@Override public void actionPerformedWithButton(ButtonBase button, int mouseButton) {
			this.gui.onPick.accept(this.option);
			// A callback may open a follow-up screen (e.g. a second choice); only return when it did not.
			if (fi.dy.masa.malilib.util.GuiUtils.getCurrentScreen() == this.gui) GuiBase.openGui(this.gui.getParent());
		}
	}
}
