package com.logisticmatica.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;

import fi.dy.masa.malilib.util.FileUtils;
import fi.dy.masa.malilib.util.StringUtils;

import fi.dy.masa.litematica.materials.MaterialListBase;
import fi.dy.masa.litematica.materials.MaterialListEntry;

import com.logisticmatica.Logisticmatica;
import com.logisticmatica.client.share.ClientShareManager;

/** Copies the shopping list to the clipboard or writes the material list as CSV (F3). */
public final class MaterialExport {
	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

	private MaterialExport() {}

	/** "Name: 3 St + 12 (204)" per still missing material, as shown in the list. Returns the line count. */
	public static int copyMissing(MaterialListBase materialList) {
		StringBuilder out = new StringBuilder();
		String name = materialList.getName();
		out.append(name != null && !name.isEmpty() ? name : StringUtils.translate("logisticmatica.gui.hud.materials"))
				.append('\n');
		int lines = 0;
		for (MaterialListEntry entry : MaterialView.entries(materialList)) {
			int shortage = MaterialView.shortage(entry);
			if (shortage <= 0) continue;
			ItemStack stack = entry.getStack();
			out.append("- ").append(stack.getHoverName().getString()).append(": ")
					.append(MaterialAmounts.format(shortage, stack.getMaxStackSize()));
			if (!Long.toString(shortage).equals(MaterialAmounts.format(shortage, stack.getMaxStackSize()))) {
				out.append(" (").append(shortage).append(')');
			}
			out.append('\n');
			lines++;
		}
		Minecraft.getInstance().keyboardHandler.setClipboard(out.toString());
		return lines;
	}

	/** Writes every material of the current view as a semicolon-separated CSV file. */
	public static Path writeCsv(MaterialListBase materialList) throws IOException {
		List<MaterialListEntry> entries = MaterialView.entries(materialList);
		StringBuilder csv = new StringBuilder("﻿");
		csv.append(String.join(";", StringUtils.translate("logisticmatica.export.column.item"),
				StringUtils.translate("logisticmatica.export.column.id"),
				StringUtils.translate("logisticmatica.export.column.required"),
				StringUtils.translate("logisticmatica.export.column.available"),
				StringUtils.translate("logisticmatica.export.column.missing"))).append("\r\n");
		for (MaterialListEntry entry : entries) {
			ItemStack stack = entry.getStack();
			csv.append(quote(stack.getHoverName().getString())).append(';')
					.append(BuiltInRegistries.ITEM.getKey(stack.getItem())).append(';')
					.append(MaterialView.target(entry)).append(';')
					.append(entry.getCountAvailable()).append(';')
					.append(MaterialView.shortage(entry)).append("\r\n");
		}
		String name = materialList.getName();
		String base = ClientShareManager.sanitizeFileComponent(name != null && !name.isEmpty() ? name : "materials");
		Path file = FileUtils.getConfigDirectory().resolve(Logisticmatica.MOD_ID).resolve("exports")
				.resolve(base + "-" + LocalDateTime.now().format(STAMP) + ".csv");
		Files.createDirectories(file.getParent());
		Files.writeString(file, csv, StandardCharsets.UTF_8);
		return file;
	}

	private static String quote(String value) {
		return '"' + value.replace("\"", "\"\"") + '"';
	}
}
