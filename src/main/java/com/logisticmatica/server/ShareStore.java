package com.logisticmatica.server;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import com.logisticmatica.Logisticmatica;
import com.logisticmatica.share.ShareProtocol;

/**
 * Persistent world-local project metadata plus content-addressed litematic blobs.
 *
 * <p>Safety rules: {@code projects.json} is only ever replaced atomically; a file that cannot be read is
 * moved aside instead of being overwritten, and the newest readable backup is loaded instead. Entries
 * that cannot be loaded are written to a {@code projects.rejected-*.json} file before the store is saved
 * again, so nothing is silently lost. Unreferenced schematic blobs are removed only while no upload can
 * be in flight (server start and stop) or when they are old enough to never belong to an upload.
 */
public final class ShareStore {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	private static final long MAX_DECOMPRESSED_NBT_BYTES = 256L * 1024L * 1024L;
	private static final long SAVE_INTERVAL_TICKS = 100L;
	private static final long STOP_FLUSH_TIMEOUT_MILLIS = 10_000L;
	private static final int MAX_QUEUED_SCHEMATIC_JOBS = 8;
	private static final String PROJECTS_FILE = "projects.json";
	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

	private final Map<UUID, SharedProject> projects = new LinkedHashMap<>();
	private final Object writeLock = new Object();
	private final ExecutorService writer = Executors.newSingleThreadExecutor(task -> {
		Thread thread = new Thread(task, "Logisticmatica store writer");
		thread.setDaemon(true);
		return thread;
	});
	private final ExecutorService schematicWorker = Executors.newSingleThreadExecutor(task -> {
		Thread thread = new Thread(task, "Logisticmatica schematic worker");
		thread.setDaemon(true);
		return thread;
	});
	private final AtomicInteger queuedSchematicJobs = new AtomicInteger();
	private ServerConfig config = new ServerConfig();
	private UUID serverId = UUID.randomUUID();
	@Nullable private volatile Path root;
	@Nullable private volatile Path blobs;
	@Nullable private WriteRequest pendingWrite;
	private boolean writerRunning;
	private volatile boolean dirty;
	private long nextSaveTick;
	private volatile long lastBackupMillis;
	/** False after a load that lost or rejected data: then no blob may be deleted until an admin checks. */
	private volatile boolean garbageCollectionAllowed = true;

	private record WriteRequest(Path target, byte[] bytes) {}
	record Diagnostics(boolean dirty, boolean writerRunning, boolean writePending, long nextSaveTick,
			int queuedSchematicJobs) {}
	record LoadedProjects(UUID serverId, List<SharedProject> projects, List<JsonElement> rejected) {}
	public record GarbageResult(int files, long bytes) {}

	public Collection<SharedProject> projects() {
		return this.projects.values();
	}

	public UUID serverId() {
		return this.serverId;
	}

	public ServerConfig config() {
		return this.config;
	}

	@Nullable
	public SharedProject get(UUID id) {
		return this.projects.get(id);
	}

	public void put(SharedProject project) {
		this.projects.put(project.id(), project);
	}

	@Nullable
	public SharedProject remove(UUID id) {
		return this.projects.remove(id);
	}

	Diagnostics diagnostics() {
		synchronized (this.writeLock) {
			return new Diagnostics(this.dirty, this.writerRunning,
					this.pendingWrite != null, this.nextSaveTick, this.queuedSchematicJobs.get());
		}
	}

	public void start(MinecraftServer server) {
		this.config = ServerConfig.load();
		this.open(server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(Logisticmatica.MOD_ID));
	}

	/** Loads the store from {@code rootPath} (with backup recovery) and removes unreferenced blobs. */
	void open(Path rootPath) {
		this.root = rootPath;
		this.blobs = rootPath.resolve("schematics");
		this.projects.clear();
		this.dirty = false;
		this.nextSaveTick = 0L;
		this.serverId = UUID.randomUUID();
		this.garbageCollectionAllowed = true;
		try {
			Files.createDirectories(this.blobs);
			this.loadWithRecovery(rootPath);
			GarbageResult garbage = this.collectGarbage(0L);
			if (garbage.files() > 0) {
				Logisticmatica.LOGGER.info("[{}] Removed {} unused schematic file(s) ({} KiB).",
						Logisticmatica.MOD_NAME, garbage.files(), garbage.bytes() / 1024L);
			}
		} catch (IOException e) {
			Logisticmatica.LOGGER.error("[{}] Could not load sharing store: {}", Logisticmatica.MOD_NAME, e.getMessage(), e);
		}
	}

	public void stop() {
		this.flushNow();
		if (this.root != null) {
			try {
				this.collectGarbage(0L);
			} catch (IOException e) {
				Logisticmatica.LOGGER.warn("[{}] Could not remove unused schematic files: {}",
						Logisticmatica.MOD_NAME, e.getMessage());
			}
		}
		this.projects.clear();
		this.root = null;
		this.blobs = null;
	}

	// ------------------------------------------------------------------ schematic blobs (worker thread)

	/** True while another upload or download may be queued without risking unbounded memory use. */
	public boolean canQueueSchematicJob() {
		return this.queuedSchematicJobs.get() < MAX_QUEUED_SCHEMATIC_JOBS;
	}

	/** Validates, hashes and stores a compressed NBT schematic off the server thread. Yields the SHA-256. */
	public CompletableFuture<String> storeSchematicAsync(byte[] bytes) {
		Path blobDirectory = this.blobs;
		return this.submit(() -> storeSchematic(blobDirectory, bytes));
	}

	/** Reads a stored schematic off the server thread. */
	public CompletableFuture<byte[]> readSchematicAsync(String hash) {
		Path blobDirectory = this.blobs;
		return this.submit(() -> readSchematic(blobDirectory, hash));
	}

	public boolean hasSchematic(String hash) {
		try {
			return Files.isRegularFile(blobPath(this.blobs, hash));
		} catch (IOException e) {
			return false;
		}
	}

	private interface IoTask<T> {
		T run() throws IOException;
	}

	private <T> CompletableFuture<T> submit(IoTask<T> task) {
		CompletableFuture<T> future = new CompletableFuture<>();
		this.queuedSchematicJobs.incrementAndGet();
		try {
			this.schematicWorker.execute(() -> {
				try {
					future.complete(task.run());
				} catch (IOException | RuntimeException e) {
					future.completeExceptionally(e);
				} finally {
					this.queuedSchematicJobs.decrementAndGet();
				}
			});
		} catch (RuntimeException e) {
			this.queuedSchematicJobs.decrementAndGet();
			future.completeExceptionally(e);
		}
		return future;
	}

	static String storeSchematic(@Nullable Path blobDirectory, byte[] bytes) throws IOException {
		if (bytes.length == 0 || bytes.length > ShareProtocol.MAX_SCHEMATIC_BYTES) {
			throw new IOException("Schematic size must be between 1 and " + ShareProtocol.MAX_SCHEMATIC_BYTES + " bytes");
		}

		// A .litematic is compressed NBT. Parsing with an explicit heap budget rejects corrupt files
		// and compressed bombs without introducing a server-side Litematica dependency.
		CompoundTag root = NbtIo.readCompressed(new ByteArrayInputStream(bytes),
				NbtAccounter.create(MAX_DECOMPRESSED_NBT_BYTES));
		if (!root.contains("Version") || !root.contains("Metadata") || !root.contains("Regions")) {
			throw new IOException("NBT does not contain the required Litematica structure");
		}

		String hash = sha256(bytes);
		Path blobPath = blobPath(blobDirectory, hash);
		if (!Files.exists(blobPath)) {
			writeAtomically(blobPath, bytes);
		} else {
			// Refresh the timestamp so a concurrent age-based cleanup never removes a blob being re-used.
			Files.setLastModifiedTime(blobPath, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
		}
		return hash;
	}

	static byte[] readSchematic(@Nullable Path blobDirectory, String hash) throws IOException {
		Path file = blobPath(blobDirectory, hash);
		long size = Files.size(file);
		if (size <= 0 || size > ShareProtocol.MAX_SCHEMATIC_BYTES) {
			throw new IOException("Stored schematic has invalid size " + size);
		}
		return Files.readAllBytes(file);
	}

	/**
	 * Deletes blobs that no project references and leftover temporary files. With {@code minAgeMillis}
	 * above zero, younger files are kept so an upload that finished a moment ago is never removed.
	 */
	public GarbageResult collectGarbage(long minAgeMillis) throws IOException {
		Path blobDirectory = this.blobs;
		if (blobDirectory == null || !Files.isDirectory(blobDirectory) || !this.garbageCollectionAllowed) {
			return new GarbageResult(0, 0L);
		}
		Set<String> referenced = new HashSet<>();
		for (SharedProject project : this.projects.values()) referenced.add(project.schematicHash() + ".litematic");
		long cutoff = System.currentTimeMillis() - minAgeMillis;
		int files = 0;
		long bytes = 0L;
		try (DirectoryStream<Path> stream = Files.newDirectoryStream(blobDirectory)) {
			for (Path file : stream) {
				String name = file.getFileName().toString();
				boolean blob = name.matches("[0-9a-f]{64}\\.litematic");
				boolean temp = name.endsWith(".tmp");
				if ((!blob && !temp) || referenced.contains(name)) continue;
				if (minAgeMillis > 0L && Files.getLastModifiedTime(file).toMillis() > cutoff) continue;
				long size = Files.size(file);
				if (Files.deleteIfExists(file)) {
					files++;
					bytes += size;
				}
			}
		}
		return new GarbageResult(files, bytes);
	}

	// ------------------------------------------------------------------ metadata persistence

	/** Marks the store dirty. Runtime disk I/O is coalesced and performed off the server thread. */
	public void save() {
		if (this.root != null) {
			this.dirty = true;
		}
	}

	/** Captures at most one immutable persistence image per interval and queues its disk write. */
	public void tick(long serverTick) {
		if (!this.dirty || this.root == null || serverTick < this.nextSaveTick) {
			return;
		}
		this.enqueueCurrentState();
		this.nextSaveTick = serverTick + SAVE_INTERVAL_TICKS;
	}

	/** Writes the current state now and waits for the writer (used by admin commands). */
	public void saveNowAndWait() {
		this.dirty = true;
		this.flushNow();
	}

	private void flushNow() {
		if (this.root == null) {
			return;
		}
		if (this.dirty) {
			this.enqueueCurrentState();
		}
		long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(STOP_FLUSH_TIMEOUT_MILLIS);
		synchronized (this.writeLock) {
			while ((this.writerRunning || this.pendingWrite != null) && System.nanoTime() < deadline) {
				try {
					long remaining = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
					this.writeLock.wait(remaining);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					break;
				}
			}
			if (this.writerRunning || this.pendingWrite != null) {
				Logisticmatica.LOGGER.warn("[{}] Timed out waiting for the sharing store writer during shutdown.",
						Logisticmatica.MOD_NAME);
			}
		}
	}

	private void enqueueCurrentState() {
		Path rootPath = this.root;
		if (rootPath == null) {
			return;
		}

		JsonObject rootJson = new JsonObject();
		rootJson.addProperty("schema", SharedProject.SCHEMA_VERSION);
		JsonArray projectsJson = new JsonArray();
		rootJson.addProperty("serverId", this.serverId.toString());
		for (SharedProject project : this.projects.values()) {
			projectsJson.add(project.toJson());
		}
		rootJson.add("projects", projectsJson);

		byte[] bytes = GSON.toJson(rootJson).getBytes(StandardCharsets.UTF_8);
		this.dirty = false;
		this.enqueueWrite(new WriteRequest(rootPath.resolve(PROJECTS_FILE), bytes));
	}

	private void enqueueWrite(WriteRequest request) {
		synchronized (this.writeLock) {
			// Latest state wins while an older image is still being written. This bounds the queue to one image.
			this.pendingWrite = request;
			if (this.writerRunning) {
				return;
			}
			this.writerRunning = true;
			this.writer.execute(this::drainWrites);
		}
	}

	private void drainWrites() {
		while (true) {
			WriteRequest request;
			synchronized (this.writeLock) {
				request = this.pendingWrite;
				this.pendingWrite = null;
				if (request == null) {
					this.writerRunning = false;
					this.writeLock.notifyAll();
					return;
				}
			}
			try {
				Files.createDirectories(request.target().getParent());
				if (System.currentTimeMillis() - this.lastBackupMillis >= this.config.backupIntervalMillis()) {
					this.rotateBackups(request.target());
				}
				writeAtomically(request.target(), request.bytes());
			} catch (IOException e) {
				this.dirty = true;
				Logisticmatica.LOGGER.error("[{}] Could not save sharing store: {}",
						Logisticmatica.MOD_NAME, e.getMessage(), e);
			}
		}
	}

	/** Shifts projects.json.bak1..N by one and copies the current file to bak1. */
	private void rotateBackups(Path current) {
		this.lastBackupMillis = System.currentTimeMillis();
		int keep = this.config.storeBackups();
		if (keep <= 0 || !Files.isRegularFile(current)) return;
		try {
			Files.deleteIfExists(backupPath(current, keep));
			for (int index = keep - 1; index >= 1; index--) {
				Path from = backupPath(current, index);
				if (Files.isRegularFile(from)) {
					Files.move(from, backupPath(current, index + 1), StandardCopyOption.REPLACE_EXISTING);
				}
			}
			Files.copy(current, backupPath(current, 1), StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException e) {
			Logisticmatica.LOGGER.warn("[{}] Could not rotate store backups: {}", Logisticmatica.MOD_NAME, e.getMessage());
		}
	}

	private static Path backupPath(Path current, int index) {
		return current.resolveSibling(current.getFileName() + ".bak" + index);
	}

	/** Re-enables blob cleanup after an admin has checked a damaged store (see the cleanup command). */
	public void allowGarbageCollection() {
		this.garbageCollectionAllowed = true;
	}

	public boolean garbageCollectionAllowed() {
		return this.garbageCollectionAllowed;
	}

	public List<Path> backups() {
		Path rootPath = this.root;
		List<Path> result = new ArrayList<>();
		if (rootPath == null) return result;
		Path current = rootPath.resolve(PROJECTS_FILE);
		for (int index = 1; index <= Math.max(1, this.config.storeBackups()); index++) {
			Path backup = backupPath(current, index);
			if (Files.isRegularFile(backup)) result.add(backup);
		}
		return result;
	}

	/**
	 * Replaces the live projects with the content of one backup. The current state is first copied to
	 * {@code projects.json.before-restore-*} so a restore itself can always be undone.
	 */
	public int restoreBackup(int index) throws IOException {
		Path rootPath = this.root;
		if (rootPath == null) throw new IOException("Store is not running");
		Path current = rootPath.resolve(PROJECTS_FILE);
		Path backup = backupPath(current, index);
		if (!Files.isRegularFile(backup)) throw new IOException("Backup " + index + " does not exist");
		LoadedProjects loaded = this.parse(backup);
		this.saveNowAndWait();
		if (Files.isRegularFile(current)) {
			Files.copy(current, current.resolveSibling(PROJECTS_FILE + ".before-restore-" + stamp()),
					StandardCopyOption.REPLACE_EXISTING);
		}
		this.projects.clear();
		this.accept(loaded);
		this.saveNowAndWait();
		return this.projects.size();
	}

	private void loadWithRecovery(Path rootPath) throws IOException {
		Path current = rootPath.resolve(PROJECTS_FILE);
		if (!Files.isRegularFile(current)) {
			return;
		}
		LoadedProjects loaded;
		try {
			loaded = this.parse(current);
			// Take a startup backup of the file that just loaded fine.
			this.rotateBackups(current);
		} catch (IOException | RuntimeException e) {
			Path corrupt = current.resolveSibling(PROJECTS_FILE + ".corrupt-" + stamp());
			Files.move(current, corrupt, StandardCopyOption.REPLACE_EXISTING);
			Logisticmatica.LOGGER.error("[{}] {} could not be read ({}). It was kept as {}; trying backups.",
					Logisticmatica.MOD_NAME, PROJECTS_FILE, e.getMessage(), corrupt.getFileName());
			loaded = null;
			for (Path backup : this.backups()) {
				try {
					loaded = this.parse(backup);
					Logisticmatica.LOGGER.warn("[{}] Restored shared projects from {}.",
							Logisticmatica.MOD_NAME, backup.getFileName());
					break;
				} catch (IOException | RuntimeException backupError) {
					Logisticmatica.LOGGER.error("[{}] Backup {} is unreadable too: {}",
							Logisticmatica.MOD_NAME, backup.getFileName(), backupError.getMessage());
				}
			}
			if (loaded == null) {
				this.garbageCollectionAllowed = false;
				Logisticmatica.LOGGER.error("[{}] No readable backup was found. Starting with an empty store; "
						+ "the unreadable file and all schematic files were kept.", Logisticmatica.MOD_NAME);
				return;
			}
			this.dirty = true;
		}
		this.accept(loaded);
		Logisticmatica.LOGGER.info("[{}] Loaded {} shared project(s).", Logisticmatica.MOD_NAME, this.projects.size());
	}

	private void accept(LoadedProjects loaded) throws IOException {
		this.serverId = loaded.serverId();
		for (SharedProject project : loaded.projects()) this.projects.put(project.id(), project);
		if (!loaded.rejected().isEmpty()) this.garbageCollectionAllowed = false;
		if (!loaded.rejected().isEmpty() && this.root != null) {
			JsonArray rejected = new JsonArray();
			loaded.rejected().forEach(rejected::add);
			Path file = this.root.resolve("projects.rejected-" + stamp() + ".json");
			writeAtomically(file, GSON.toJson(rejected).getBytes(StandardCharsets.UTF_8));
			Logisticmatica.LOGGER.error("[{}] {} shared project entr(y/ies) could not be loaded and were saved "
					+ "unchanged to {} for manual recovery.", Logisticmatica.MOD_NAME, rejected.size(), file.getFileName());
		}
	}

	/** Parses one store file. Throws only when the file as a whole is unreadable. */
	LoadedProjects parse(Path file) throws IOException {
		try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
			JsonElement parsed = JsonParser.parseReader(reader);
			if (parsed == null || !parsed.isJsonObject()) {
				throw new IOException(file.getFileName() + " is not a JSON object");
			}

			JsonObject json = parsed.getAsJsonObject();
			UUID id = this.serverId;
			if (json.has("serverId")) {
				try {
					id = UUID.fromString(json.get("serverId").getAsString());
				} catch (IllegalArgumentException | UnsupportedOperationException | IllegalStateException e) {
					throw new IOException("Invalid sharing server id", e);
				}
			}
			List<SharedProject> projects = new ArrayList<>();
			List<JsonElement> rejected = new ArrayList<>();
			if (json.has("projects") && json.get("projects").isJsonArray()) {
				Map<UUID, SharedProject> accepted = new LinkedHashMap<>();
				int totalContainers = 0;
				for (JsonElement raw : json.getAsJsonArray("projects")) {
					SharedProject project = raw.isJsonObject() ? SharedProject.fromJson(raw.getAsJsonObject()) : null;
					String reason = project == null ? "unreadable entry"
							: this.rejectReason(project, accepted.size(), totalContainers);
					if (reason == null && accepted.containsKey(project.id())) reason = "duplicate id";
					if (reason != null) {
						rejected.add(raw);
						Logisticmatica.LOGGER.warn("[{}] Could not load a shared project entry: {}.",
								Logisticmatica.MOD_NAME, reason);
						continue;
					}
					accepted.put(project.id(), project);
					totalContainers += project.containers().size();
				}
				projects.addAll(accepted.values());
			}
			return new LoadedProjects(id, projects, rejected);
		} catch (RuntimeException e) {
			throw new IOException("Malformed JSON: " + e.getMessage(), e);
		}
	}

	@Nullable
	private String rejectReason(SharedProject project, int acceptedProjects, int totalContainers) {
		if (acceptedProjects >= ShareProtocol.MAX_PROJECTS_GLOBAL) return "server project safety limit reached";
		if (project.members().size() > ShareProtocol.MAX_MEMBERS_PER_PROJECT) return "too many members";
		if (project.substitutions().size() > ShareProtocol.MAX_SUBSTITUTIONS_PER_PROJECT) return "too many substitutions";
		if (project.containers().size() > ShareProtocol.MAX_CONTAINERS_PER_PROJECT) return "too many containers";
		if (totalContainers + project.containers().size() > ShareProtocol.MAX_CONTAINERS_GLOBAL) {
			return "server container safety limit reached";
		}
		if (!project.containers().values().stream()
				.allMatch(state -> state.items().size() <= ShareProtocol.MAX_ITEM_TYPES_PER_CONTAINER)) {
			return "a container lists too many item types";
		}
		if (!this.hasSchematic(project.schematicHash())) return "schematic file " + project.schematicHash() + " is missing";
		return null;
	}

	private static String stamp() {
		return LocalDateTime.now().format(STAMP);
	}

	private static Path blobPath(@Nullable Path blobDirectory, String hash) throws IOException {
		if (blobDirectory == null || !hash.matches("[0-9a-f]{64}")) {
			throw new IOException("Invalid or unavailable schematic hash");
		}
		return blobDirectory.resolve(hash + ".litematic");
	}

	static String sha256(byte[] bytes) throws IOException {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		} catch (NoSuchAlgorithmException e) {
			throw new IOException("SHA-256 is unavailable", e);
		}
	}

	private static void writeAtomically(Path target, byte[] bytes) throws IOException {
		Path temp = target.resolveSibling(target.getFileName() + "." + UUID.randomUUID() + ".tmp");
		try {
			Files.write(temp, bytes);
			try {
				Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(temp);
		}
	}
}
