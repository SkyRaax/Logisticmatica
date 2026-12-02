package com.logisticmatica.client.gui;

/** Readable names for dimension ids in project lists ("Overworld" instead of "minecraft:overworld"). */
public final class DimensionNames {
	private DimensionNames() {
	}

	public static String pretty(String dimensionId) {
		if (dimensionId == null || dimensionId.isEmpty()) return "?";
		switch (dimensionId) {
			case "minecraft:overworld": return "Overworld";
			case "minecraft:the_nether": return "Nether";
			case "minecraft:the_end": return "End";
			default: break;
		}
		String path = dimensionId.substring(dimensionId.indexOf(':') + 1);
		StringBuilder out = new StringBuilder();
		for (String part : path.split("[_/]")) {
			if (part.isEmpty()) continue;
			if (!out.isEmpty()) out.append(' ');
			out.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
		}
		return out.isEmpty() ? dimensionId : out.toString();
	}
}
