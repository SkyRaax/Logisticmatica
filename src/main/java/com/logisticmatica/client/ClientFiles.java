package com.logisticmatica.client;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import com.logisticmatica.Logisticmatica;

/**
 * Small, defensive JSON file helpers for client-side state. A file that cannot be parsed is kept as a
 * {@code .corrupt-<time>} copy instead of being silently overwritten by the next save, and writes go
 * through a temporary file so a crash never leaves a half-written file behind.
 */
public final class ClientFiles {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
	private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(runnable -> {
		Thread thread = new Thread(runnable, "Logisticmatica client save");
		thread.setDaemon(true);
		return thread;
	});

	private ClientFiles() {}

	/** Result of a tolerant read. {@code corruptCopy} is set when the file existed but was unreadable. */
	public record ReadResult(@Nullable JsonElement element, @Nullable Path corruptCopy) {}

	public static ReadResult read(Path file) {
		if (!Files.isRegularFile(file)) return new ReadResult(null, null);
		try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
			return new ReadResult(JsonParser.parseReader(reader), null);
		} catch (IOException | RuntimeException e) {
			Path copy = file.resolveSibling(file.getFileName() + ".corrupt-" + LocalDateTime.now().format(STAMP));
			try {
				Files.copy(file, copy, StandardCopyOption.REPLACE_EXISTING);
			} catch (IOException copyError) {
				copy = null;
			}
			Logisticmatica.LOGGER.warn("[{}] Could not read {} ({}). A copy was kept as {}.", Logisticmatica.MOD_NAME,
					file, e.getMessage(), copy);
			return new ReadResult(null, copy);
		}
	}

	/** Writes now, on the calling thread. */
	public static void write(JsonElement root, Path file) {
		try {
			Files.createDirectories(file.getParent());
			Path temp = file.resolveSibling(file.getFileName() + "." + UUID.randomUUID() + ".tmp");
			try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
				GSON.toJson(root, writer);
			}
			try {
				Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
			}
		} catch (IOException | RuntimeException e) {
			Logisticmatica.LOGGER.error("[{}] Could not write {}: {}", Logisticmatica.MOD_NAME, file, e.getMessage());
		}
	}

	/** Queues a write on the background writer; writes keep their order. */
	public static Future<?> writeLater(JsonElement root, Path file) {
		return WRITER.submit(() -> write(root, file));
	}

	/** Waits a short time for a queued write, e.g. before the world is left. */
	public static void await(@Nullable Future<?> future) {
		if (future == null) return;
		try {
			future.get(5, TimeUnit.SECONDS);
		} catch (Exception e) {
			Logisticmatica.LOGGER.warn("[{}] Waiting for a background save failed: {}", Logisticmatica.MOD_NAME,
					e.getMessage());
		}
	}
}
