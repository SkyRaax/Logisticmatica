package com.logisticmatica.client.config;

import fi.dy.masa.malilib.config.IConfigOptionListEntry;
import fi.dy.masa.malilib.util.StringUtils;

/** Where messages about other players' changes in shared projects go. */
public enum ActivityOutput implements IConfigOptionListEntry {
	POPUP("popup"),
	CHAT("chat"),
	BOTH("both"),
	OFF("off");

	private final String value;

	ActivityOutput(String value) {
		this.value = value;
	}

	public boolean popup() { return this == POPUP || this == BOTH; }
	public boolean chat() { return this == CHAT || this == BOTH; }

	@Override public String getStringValue() { return this.value; }
	@Override public String getDisplayName() {
		return StringUtils.translate("logisticmatica.config.activity_output." + this.value);
	}
	@Override public IConfigOptionListEntry cycle(boolean forward) {
		ActivityOutput[] values = values();
		return values[Math.floorMod(this.ordinal() + (forward ? 1 : -1), values.length)];
	}
	@Override public IConfigOptionListEntry fromString(String value) {
		for (ActivityOutput output : values()) {
			if (output.value.equalsIgnoreCase(value)) return output;
		}
		return POPUP;
	}
}
