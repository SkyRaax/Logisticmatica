package com.logisticmatica.server;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.fabricmc.loader.api.FabricLoader;

import com.logisticmatica.Logisticmatica;
import com.logisticmatica.share.ShareProtocol;

/**
 * Server-side limits in {@code config/logisticmatica-server.json}. Missing or invalid values fall back to
 * safe defaults, and the file is rewritten with every known key so admins can see what can be tuned.
 * Per-player limits can also be set per rank with the permission option
 * {@code logisticmatica.max_projects} (for example a LuckPerms meta value).
 */
public final class ServerConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	private int maxProjectsPerPlayer = ShareProtocol.DEFAULT_MAX_PROJECTS_PER_PLAYER;
	private int maxProjectsTotal = 1_024;
	private int storeBackups = 3;
	private int backupIntervalHours = 6;

	public int maxProjectsPerPlayer() { return this.maxProjectsPerPlayer; }
	public int maxProjectsTotal() { return this.maxProjectsTotal; }
	public int storeBackups() { return this.storeBackups; }
	public long backupIntervalMillis() { return this.backupIntervalHours * 3_600_000L; }

	public static ServerConfig load() {
		ServerConfig config = new ServerConfig();
		Path file = FabricLoader.getInstance().getConfigDir().resolve(Logisticmatica.MOD_ID + "-server.json");
		if (Files.isRegularFile(file)) {
			try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
				JsonElement parsed = JsonParser.parseReader(reader);
				if (parsed.isJsonObject()) config.read(parsed.getAsJsonObject());
			} catch (IOException | RuntimeException e) {
				Logisticmatica.LOGGER.warn("[{}] Ignoring invalid {}: {}", Logisticmatica.MOD_NAME,
						file.getFileName(), e.getMessage());
				return config;
			}
		}
		config.write(file);
		return config;
	}

	private void read(JsonObject json) {
		this.maxProjectsPerPlayer = readInt(json, "maxProjectsPerPlayer", this.maxProjectsPerPlayer,
				0, ShareProtocol.MAX_PROJECTS_GLOBAL);
		this.maxProjectsTotal = readInt(json, "maxProjectsTotal", this.maxProjectsTotal,
				0, ShareProtocol.MAX_PROJECTS_GLOBAL);
		this.storeBackups = readInt(json, "storeBackups", this.storeBackups, 0, 20);
		this.backupIntervalHours = readInt(json, "backupIntervalHours", this.backupIntervalHours, 1, 24 * 7);
	}

	private void write(Path file) {
		JsonObject json = new JsonObject();
		json.addProperty("maxProjectsPerPlayer", this.maxProjectsPerPlayer);
		json.addProperty("maxProjectsTotal", this.maxProjectsTotal);
		json.addProperty("storeBackups", this.storeBackups);
		json.addProperty("backupIntervalHours", this.backupIntervalHours);
		try {
			Files.createDirectories(file.getParent());
			Files.writeString(file, GSON.toJson(json), StandardCharsets.UTF_8);
		} catch (IOException e) {
			Logisticmatica.LOGGER.warn("[{}] Could not write {}: {}", Logisticmatica.MOD_NAME,
					file.getFileName(), e.getMessage());
		}
	}

	private static int readInt(JsonObject json, String key, int fallback, int min, int max) {
		try {
			return json.has(key) ? Math.max(min, Math.min(max, json.get(key).getAsInt())) : fallback;
		} catch (RuntimeException e) {
			return fallback;
		}
	}
}
