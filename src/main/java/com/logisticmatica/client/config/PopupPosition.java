package com.logisticmatica.client.config;

import fi.dy.masa.malilib.config.IConfigOptionListEntry;
import fi.dy.masa.malilib.util.StringUtils;

/**
 * Where pop-up messages appear while playing. The default keeps clear of the usual corners: minimap
 * (top right), block info (top center), the material HUD (top left), chat (bottom left) and hotbar.
 */
public enum PopupPosition implements IConfigOptionListEntry {
	MIDDLE_RIGHT("middle_right"),
	MIDDLE_LEFT("middle_left"),
	TOP_RIGHT("top_right"),
	TOP_CENTER("top_center"),
	TOP_LEFT("top_left"),
	ABOVE_HOTBAR("above_hotbar"),
	BOTTOM_RIGHT("bottom_right");

	private final String value;

	PopupPosition(String value) {
		this.value = value;
	}

	@Override public String getStringValue() { return this.value; }
	@Override public String getDisplayName() {
		return StringUtils.translate("logisticmatica.config.popup_position." + this.value);
	}
	@Override public IConfigOptionListEntry cycle(boolean forward) {
		PopupPosition[] values = values();
		return values[Math.floorMod(this.ordinal() + (forward ? 1 : -1), values.length)];
	}
	@Override public IConfigOptionListEntry fromString(String value) {
		for (PopupPosition position : values()) {
			if (position.value.equalsIgnoreCase(value)) return position;
		}
		return MIDDLE_RIGHT;
	}

	public boolean growsUpward() {
		return this == ABOVE_HOTBAR || this == BOTTOM_RIGHT;
	}
}
