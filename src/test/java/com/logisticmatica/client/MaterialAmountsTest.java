package com.logisticmatica.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import com.logisticmatica.client.config.AmountFormat;

class MaterialAmountsTest {
	private static String format(long count, int maxStack, AmountFormat format) {
		return MaterialAmounts.format(count, maxStack, format, "SB", "st");
	}

	@Test
	void plainFormatAlwaysWritesTheNumber() {
		assertEquals("3456", format(3456, 64, AmountFormat.PLAIN));
	}

	@Test
	void amountsBelowOneStackStayPlain() {
		assertEquals("63", format(63, 64, AmountFormat.STACKS));
		assertEquals("15", format(15, 16, AmountFormat.SHULKERS));
		assertEquals("0", format(0, 64, AmountFormat.SHULKERS));
	}

	@Test
	void stacksSplitIntoFullStacksAndRest() {
		assertEquals("5 st + 12", format(332, 64, AmountFormat.STACKS));
		assertEquals("2 st", format(128, 64, AmountFormat.STACKS));
		assertEquals("3 st + 1", format(49, 16, AmountFormat.STACKS));
	}

	@Test
	void shulkersUseTwentySevenStacksPerBox() {
		assertEquals("2 SB + 5 st + 12", format(2L * 27 * 64 + 332, 64, AmountFormat.SHULKERS));
		assertEquals("1 SB", format(27L * 64, 64, AmountFormat.SHULKERS));
		assertEquals("1 SB + 4", format(27L * 64 + 4, 64, AmountFormat.SHULKERS));
	}

	@Test
	void unstackableItemsAndNegativeAmountsAreSafe() {
		assertEquals("40", format(40, 1, AmountFormat.SHULKERS));
		assertEquals("0", format(-5, 64, AmountFormat.STACKS));
	}
}
