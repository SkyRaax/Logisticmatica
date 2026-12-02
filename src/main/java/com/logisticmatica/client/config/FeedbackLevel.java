package com.logisticmatica.client.config;

import fi.dy.masa.malilib.config.IConfigOptionListEntry;
import fi.dy.masa.malilib.util.StringUtils;

/** Which confirmations of your own actions ("Marked 6 containers") are shown. */
public enum FeedbackLevel implements IConfigOptionListEntry {
	ALL("all"),
	PROBLEMS("problems");

	private final String value;

	FeedbackLevel(String value) {
		this.value = value;
	}

	@Override public String getStringValue() { return this.value; }
	@Override public String getDisplayName() {
		return StringUtils.translate("logisticmatica.config.feedback_level." + this.value);
	}
	@Override public IConfigOptionListEntry cycle(boolean forward) {
		return this == ALL ? PROBLEMS : ALL;
	}
	@Override public IConfigOptionListEntry fromString(String value) {
		return PROBLEMS.value.equalsIgnoreCase(value) ? PROBLEMS : ALL;
	}
}
