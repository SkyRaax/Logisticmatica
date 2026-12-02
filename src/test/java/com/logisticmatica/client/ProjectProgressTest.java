package com.logisticmatica.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ProjectProgressTest {
	@Test
	void permilleIsClampedAndSafeForEmptyLists() {
		assertEquals(0, ProjectProgress.permille(5, 0));
		assertEquals(500, ProjectProgress.permille(1, 2));
		assertEquals(1000, ProjectProgress.permille(9, 3));
		assertEquals(0, ProjectProgress.permille(-4, 3));
		assertEquals(333, ProjectProgress.permille(1, 3));
	}

	@Test
	void percentUsesOneDecimal() {
		assertEquals("42.5%", ProjectProgress.percent(425));
		assertEquals("100.0%", ProjectProgress.percent(1000));
		assertEquals("0.0%", ProjectProgress.percent(0));
		assertEquals("0.7%", ProjectProgress.percent(7));
	}
}
