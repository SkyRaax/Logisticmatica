package com.logisticmatica.client.config;

import fi.dy.masa.malilib.config.IConfigOptionListEntry;
import fi.dy.masa.malilib.util.StringUtils;

/** How item amounts are written in the HUD and the material list. */
public enum AmountFormat implements IConfigOptionListEntry {
	/** Plain number, e.g. 2304. */
	PLAIN("plain"),
	/** Stacks plus rest, e.g. "36 St + 0". */
	STACKS("stacks"),
	/** Shulker boxes, stacks and rest, e.g. "1 SK + 9 St". */
	SHULKERS("shulkers");

	private final String value;

	AmountFormat(String value) {
		this.value = value;
	}

	@Override public String getStringValue() { return this.value; }
	@Override public String getDisplayName() {
		return StringUtils.translate("logisticmatica.config.amount_format." + this.value);
	}
	@Override public IConfigOptionListEntry cycle(boolean forward) {
		AmountFormat[] values = values();
		int index = this.ordinal() + (forward ? 1 : -1);
		return values[Math.floorMod(index, values.length)];
	}
	@Override public IConfigOptionListEntry fromString(String value) {
		for (AmountFormat format : values()) if (format.value.equalsIgnoreCase(value)) return format;
		return STACKS;
	}
}
