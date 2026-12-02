package com.logisticmatica.share;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

class SubstitutionChangesTest {
	@Test
	void diffListsNewChangedAndRemovedRules() {
		Map<String, String> before = Map.of(
				"minecraft:oak_planks", "minecraft:spruce_planks",
				"minecraft:oak_log", "minecraft:spruce_log",
				"minecraft:stone", "minecraft:andesite");
		Map<String, String> after = Map.of(
				"minecraft:oak_planks", "minecraft:dark_oak_planks",
				"minecraft:oak_log", "minecraft:spruce_log",
				"minecraft:glass", "minecraft:tinted_glass");

		Map<String, String> diff = SubstitutionChanges.diff(before, after);

		assertEquals(Map.of(
				"minecraft:glass", "minecraft:tinted_glass",
				"minecraft:oak_planks", "minecraft:dark_oak_planks",
				"minecraft:stone", ""), diff);
	}

	@Test
	void encodeAndDecodeRoundTrip() {
		Map<String, String> changes = new LinkedHashMap<>();
		changes.put("minecraft:oak_planks", "minecraft:spruce_planks");
		changes.put("minecraft:stone", "");

		String encoded = SubstitutionChanges.encode(changes);

		assertEquals("oak_planks=spruce_planks;stone=", encoded);
		assertEquals(changes, SubstitutionChanges.decode(encoded));
	}

	@Test
	void encodingListsAtMostTheLimit() {
		Map<String, String> changes = new LinkedHashMap<>();
		for (int i = 0; i < SubstitutionChanges.MAX_LISTED + 5; i++) changes.put("minecraft:b" + i, "minecraft:c" + i);

		assertEquals(SubstitutionChanges.MAX_LISTED, SubstitutionChanges.decode(SubstitutionChanges.encode(changes)).size());
	}

	@Test
	void encodingStaysBelowTheHistoryArgumentLimit() {
		Map<String, String> changes = new LinkedHashMap<>();
		for (String block : new String[] { "planks", "log", "wood", "stairs", "slab", "fence", "fence_gate", "door",
				"trapdoor", "pressure_plate", "button", "sign", "hanging_sign", "leaves", "sapling" }) {
			changes.put("minecraft:oak_" + block, "minecraft:birch_" + block);
		}
		changes.put("othermod:fancy_oak_thing", "othermod:fancy_birch_thing");

		String encoded = SubstitutionChanges.encode(changes);
		Map<String, String> decoded = SubstitutionChanges.decode(encoded);

		assertTrue(encoded.length() <= SubstitutionChanges.MAX_ENCODED_LENGTH);
		// Pairs are cut whole, never in the middle of an id.
		decoded.forEach((from, to) -> assertEquals(changes.get(from), to));
	}

	@Test
	void otherNamespacesAreKept() {
		Map<String, String> changes = Map.of("othermod:a", "minecraft:b");
		assertEquals(changes, SubstitutionChanges.decode(SubstitutionChanges.encode(changes)));
	}

	@Test
	void brokenInputDecodesToNothing() {
		assertTrue(SubstitutionChanges.decode("").isEmpty());
		assertTrue(SubstitutionChanges.decode(null).isEmpty());
		assertTrue(SubstitutionChanges.decode("=x;;novalue").isEmpty());
	}
}
