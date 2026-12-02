package com.logisticmatica.client;

import fi.dy.masa.malilib.util.StringUtils;

import com.logisticmatica.client.config.AmountFormat;
import com.logisticmatica.client.config.Configs;

/** Writes item amounts as plain numbers, stacks or shulker boxes (F2). */
public final class MaterialAmounts {
	/** Slots in a shulker box. */
	public static final int SHULKER_SLOTS = 27;

	private MaterialAmounts() {}

	public static String format(long count) {
		return format(count, 64, (AmountFormat) Configs.Hud.AMOUNT_FORMAT.getOptionListValue());
	}

	public static String format(long count, int maxStackSize) {
		return format(count, maxStackSize, (AmountFormat) Configs.Hud.AMOUNT_FORMAT.getOptionListValue());
	}

	/**
	 * "2 SB + 5 st + 12" style amounts. Items that do not stack (tools, armor) stay plain numbers, and
	 * amounts below one stack are always plain.
	 */
	public static String format(long count, int maxStackSize, AmountFormat format) {
		return format(count, maxStackSize, format, StringUtils.translate("logisticmatica.amount.shulker"),
				StringUtils.translate("logisticmatica.amount.stack"));
	}

	static String format(long count, int maxStackSize, AmountFormat format, String shulkerUnit, String stackUnit) {
		long value = Math.max(0L, count);
		int stack = Math.max(1, maxStackSize);
		if (format == AmountFormat.PLAIN || stack == 1 || value < stack) return Long.toString(value);

		StringBuilder out = new StringBuilder();
		long rest = value;
		if (format == AmountFormat.SHULKERS) {
			long perShulker = (long) stack * SHULKER_SLOTS;
			long shulkers = rest / perShulker;
			if (shulkers > 0) {
				out.append(shulkers).append(' ').append(shulkerUnit);
				rest -= shulkers * perShulker;
			}
		}
		long stacks = rest / stack;
		if (stacks > 0) {
			if (!out.isEmpty()) out.append(" + ");
			out.append(stacks).append(' ').append(stackUnit);
			rest -= stacks * stack;
		}
		if (rest > 0 || out.isEmpty()) {
			if (!out.isEmpty()) out.append(" + ");
			out.append(rest);
		}
		return out.toString();
	}
}
