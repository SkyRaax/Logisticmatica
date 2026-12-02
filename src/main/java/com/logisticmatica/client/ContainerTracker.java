package com.logisticmatica.client;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Future;
import javax.annotation.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import fi.dy.masa.malilib.gui.Message.MessageType;
import fi.dy.masa.malilib.util.FileUtils;
import fi.dy.masa.malilib.util.StringUtils;
import fi.dy.masa.malilib.util.data.ItemType;
import fi.dy.masa.malilib.util.data.json.JsonUtils;

import fi.dy.masa.litematica.schematic.LitematicaSchematic;

import com.logisticmatica.Logisticmatica;
import com.logisticmatica.share.ContainerSyncStatus;
import com.logisticmatica.client.notify.Notify;

/**
 * Tracks which containers are marked, <em>bound to a specific schematic</em>, and caches their
 * contents.
 *
 * <p>Marking is per-schematic: a container belongs to one schematic (keyed by {@link SchematicKey}),
 * so the world can colour-code containers per schematic and only show those of the focused
 * schematic. Both bindings <em>and</em> contents are persisted per world (grouped by schematic),
 * so after a rejoin a container's contents are known without re-opening it — which matters on servers,
 * where a container can only be read while its screen is open.
 *
 * <p>The content map doubles as an "everything I ever looked into" cache so marking takes effect
 * immediately; it is an access-ordered LRU capped at {@link #MAX_CACHED_CONTAINERS}, from which
 * marked containers are never evicted. Saving is debounced and written in the background, so marking
 * many containers or closing chests in quick succession costs one write instead of many. Positions are always the canonical block (see
 * {@link ContainerBlocks#canonical}).
 */
public class ContainerTracker {
	private static final ContainerTracker INSTANCE = new ContainerTracker();
	private static final int MAX_CACHED_CONTAINERS = 2000;
	private static final String HIDDEN_VISUALS_KEY = "$hiddenVisuals";
	private static final long SAVE_DELAY_MILLIS = 2_000L;

	/** schematic key -> the canonical positions bound to it. */
	private final Map<String, LinkedHashSet<BlockPos>> markedBySchematic = new LinkedHashMap<>();
	/** reverse lookup: position -> its schematic key. */
	private final Map<BlockPos, String> keyByPos = new HashMap<>();
	/** Access-ordered (least recently used first) content cache; marked positions are never evicted. */
	private final Map<BlockPos, Object2IntOpenHashMap<ItemType>> contents = new LinkedHashMap<>(256, 0.75f, true);
	/** Latest availability information, authoritative for server bindings. */
	private final Map<BlockPos, ContainerSyncStatus> syncStatuses = new HashMap<>();
	/** Wall-clock time of the latest content or availability transition. */
	private final Map<BlockPos, Long> lastUpdatedEpochMillis = new HashMap<>();
	/** Authoritative bindings injected from the sharing server; never persisted in the client file. */
	private final Map<UUID, LinkedHashSet<BlockPos>> serverBindings = new LinkedHashMap<>();
	/** Reverse lookup for removing one project's live snapshot without disturbing another. */
	private final Map<BlockPos, UUID> serverProjectByPos = new HashMap<>();
	/** Local bindings temporarily hidden by an active server project. */
	private final Map<UUID, Map<BlockPos, DisplacedLocalBinding>> displacedLocalBindings = new HashMap<>();
	/** Per-project/container local presentation preferences; hidden containers still count materials. */
	private final Set<VisualKey> hiddenVisuals = new LinkedHashSet<>();
	private record DisplacedLocalBinding(String schematicKey,
			@Nullable Object2IntOpenHashMap<ItemType> contents) {}
	private record VisualKey(String schematicKey, BlockPos pos) {}
	/** File of the world whose state still has to be written; captured when the change happened. */
	@Nullable private Path pendingSaveFile;
	private long saveDueAtMillis;
	@Nullable private Future<?> lastWrite;


	private ContainerTracker() {
	}

	public static ContainerTracker getInstance() {
		return INSTANCE;
	}

	public boolean isMarked(BlockPos pos) {
		return this.keyByPos.containsKey(pos.immutable());
	}

	public boolean isEmpty() {
		return this.keyByPos.isEmpty();
	}

	/** The schematic key a container is bound to, or null if it is not marked. */
	@Nullable
	public String schematicKeyOf(BlockPos pos) {
		return this.keyByPos.get(pos.immutable());
	}

	/** Every marked (canonical) position, across all schematics. */
	public Set<BlockPos> allMarked() {
		return this.keyByPos.keySet();
	}

	/** The bindings grouped by schematic key (for per-schematic rendering). */
	public Map<String, LinkedHashSet<BlockPos>> markedBySchematic() {
		return this.markedBySchematic;
	}

	/** Defensive snapshot of the containers currently owned by one local schematic. */
	public Set<BlockPos> markedFor(String schematicKey) {
		Set<BlockPos> positions = this.markedBySchematic.get(schematicKey);
		return positions != null ? Set.copyOf(positions) : Set.of();
	}

	/** Whether one marked container participates in world visuals; material counting is unaffected. */
	public boolean isVisualsVisible(@Nullable String schematicKey, BlockPos pos) {
		return schematicKey != null && !this.hiddenVisuals.contains(
				new VisualKey(schematicKey, pos.immutable()));
	}

	/** Toggles one container's local visual presentation and persists the preference. */
	public boolean toggleVisuals(String schematicKey, BlockPos pos) {
		VisualKey key = new VisualKey(schematicKey, pos.immutable());
		boolean visible;
		if (this.hiddenVisuals.remove(key)) {
			visible = true;
		} else {
			this.hiddenVisuals.add(key);
			visible = false;
		}
		this.save();
		return visible;
	}

	private void moveVisualPreference(String fromKey, String toKey, BlockPos pos) {
		VisualKey from = new VisualKey(fromKey, pos.immutable());
		if (this.hiddenVisuals.remove(from)) this.hiddenVisuals.add(new VisualKey(toKey, pos.immutable()));
	}

	/** Drops only local visual preferences after a remote project was actually removed. */
	public void forgetProjectVisuals(UUID projectId) {
		String key = projectKey(projectId);
		if (this.hiddenVisuals.removeIf(hidden -> hidden.schematicKey().equals(key))) this.save();
	}

	/** Migrates bindings written with an older relative/unnormalized path to the current key. */
	public void reconcileSchematic(LitematicaSchematic schematic) {
		if (this.reconcileSchematicKey(schematic)) this.save();
	}

	private boolean reconcileSchematicKey(LitematicaSchematic schematic) {
		String current = SchematicKey.of(schematic);
		LinkedHashSet<BlockPos> migrated = new LinkedHashSet<>();
		boolean changed = false;

		for (String stored : Set.copyOf(this.markedBySchematic.keySet())) {
			if (stored.equals(current) || !SchematicKey.refersTo(stored, schematic)) continue;
			LinkedHashSet<BlockPos> positions = this.markedBySchematic.remove(stored);
			if (positions == null) continue;
			migrated.addAll(positions);
			for (BlockPos pos : positions) {
				this.keyByPos.replace(pos, stored, current);
				this.moveVisualPreference(stored, current, pos);
			}
			changed = true;
		}

		if (!migrated.isEmpty()) {
			this.markedBySchematic.computeIfAbsent(current, ignored -> new LinkedHashSet<>()).addAll(migrated);
		}
		return changed;
	}

	/**
	 * Toggles the marked state of a container. If already marked (under any schematic) it is unmarked;
	 * otherwise it is bound to {@code schematicKey}. @return true if now marked.
	 */
	public boolean toggle(String schematicKey, BlockPos pos) {
		BlockPos immutable = pos.immutable();
		String existing = this.keyByPos.remove(immutable);

		if (existing != null) {
			this.hiddenVisuals.remove(new VisualKey(existing, immutable));
			LinkedHashSet<BlockPos> set = this.markedBySchematic.get(existing);
			if (set != null) {
				set.remove(immutable);
				if (set.isEmpty()) {
					this.markedBySchematic.remove(existing);
				}
			}
			return false;
		}

		this.markedBySchematic.computeIfAbsent(schematicKey, k -> new LinkedHashSet<>()).add(immutable);
		this.keyByPos.put(immutable, schematicKey);
		return true;
	}

	/** What {@link #mark} did. */
	public enum MarkResult { MARKED, MOVED, UNCHANGED }

	/**
	 * Binds a container to {@code schematicKey} without ever unmarking it: a container of another local
	 * schematic is moved over (U6), one already bound to this schematic stays as it is. Server bindings
	 * are left alone, the server decides about those.
	 */
	public MarkResult mark(String schematicKey, BlockPos pos) {
		BlockPos immutable = pos.immutable();
		if (this.serverProjectByPos.containsKey(immutable)) return MarkResult.UNCHANGED;
		String existing = this.keyByPos.get(immutable);
		if (schematicKey.equals(existing)) return MarkResult.UNCHANGED;
		if (existing != null) {
			LinkedHashSet<BlockPos> set = this.markedBySchematic.get(existing);
			if (set != null) {
				set.remove(immutable);
				if (set.isEmpty()) this.markedBySchematic.remove(existing);
			}
			this.moveVisualPreference(existing, schematicKey, immutable);
		}
		this.markedBySchematic.computeIfAbsent(schematicKey, k -> new LinkedHashSet<>()).add(immutable);
		this.keyByPos.put(immutable, schematicKey);
		return existing != null ? MarkResult.MOVED : MarkResult.MARKED;
	}

	public void clear() {
		this.markedBySchematic.clear();
		this.keyByPos.clear();
		this.contents.clear();
		this.serverBindings.clear();
		this.serverProjectByPos.clear();
		this.syncStatuses.clear();
		this.lastUpdatedEpochMillis.clear();
		this.displacedLocalBindings.clear();
		this.hiddenVisuals.clear();
	}

	/** Removes the previous server snapshot before applying a fresh one. */
	public void clearServerBindings() {
		Set<UUID> projectIds = new HashSet<>(this.serverBindings.keySet());
		projectIds.addAll(this.displacedLocalBindings.keySet());
		for (UUID projectId : projectIds) {
			this.clearServerBindings(projectId);
		}
	}

	public void clearServerBindings(UUID projectId) {
		this.clearServerBindings(projectId, true);
	}

	/** Clears a live snapshot while retaining displaced local collisions until the replacement completes. */
	public void beginServerSnapshot(UUID projectId) {
		this.clearServerBindings(projectId, false);
	}

	/** Restores only displaced local positions that are absent from the completed authoritative snapshot. */
	public void finishServerSnapshot(UUID projectId) {
		Map<BlockPos, DisplacedLocalBinding> displaced = this.displacedLocalBindings.get(projectId);
		if (displaced == null) return;
		for (BlockPos pos : Set.copyOf(displaced.keySet())) {
			if (!projectId.equals(this.serverProjectByPos.get(pos))) this.restoreDisplaced(projectId, pos);
		}
	}

	private void clearServerBindings(UUID projectId, boolean restoreLocal) {
		Set<BlockPos> positions = this.serverBindings.remove(projectId);
		String projectKey = projectKey(projectId);
		if (positions != null) {
			for (BlockPos pos : positions) {
				if (!projectId.equals(this.serverProjectByPos.remove(pos))) continue;
				this.keyByPos.remove(pos, projectKey);
				LinkedHashSet<BlockPos> marked = this.markedBySchematic.get(projectKey);
				if (marked != null) {
					marked.remove(pos);
					if (marked.isEmpty()) this.markedBySchematic.remove(projectKey);
				}
				this.contents.remove(pos);
				this.syncStatuses.remove(pos);
				this.lastUpdatedEpochMillis.remove(pos);
				if (restoreLocal) this.restoreDisplaced(projectId, pos);
			}
		}
		if (restoreLocal) {
			Map<BlockPos, DisplacedLocalBinding> remaining = this.displacedLocalBindings.get(projectId);
			if (remaining != null) {
				for (BlockPos pos : Set.copyOf(remaining.keySet())) this.restoreDisplaced(projectId, pos);
			}
		}
	}

	/** Moves a removed owner's authoritative container bindings back into the local project. */
	public void transferServerBindingsToLocal(UUID projectId, String schematicKey) {
		Set<BlockPos> positions = this.serverBindings.remove(projectId);
		if (positions == null) return;
		String projectKey = projectKey(projectId);
		LinkedHashSet<BlockPos> projectPositions = this.markedBySchematic.get(projectKey);
		Map<BlockPos, DisplacedLocalBinding> displaced = this.displacedLocalBindings.remove(projectId);
		LinkedHashSet<BlockPos> local = this.markedBySchematic.computeIfAbsent(
				schematicKey, ignored -> new LinkedHashSet<>());
		for (BlockPos pos : positions) {
			if (!projectId.equals(this.serverProjectByPos.remove(pos))) continue;
			this.moveVisualPreference(projectKey, schematicKey, pos);
			this.keyByPos.remove(pos, projectKey);
			if (projectPositions != null) projectPositions.remove(pos);
			if (displaced != null) displaced.remove(pos);
			local.add(pos);
			this.keyByPos.put(pos, schematicKey);
			this.syncStatuses.put(pos, ContainerSyncStatus.SYNCED);
			this.lastUpdatedEpochMillis.put(pos, System.currentTimeMillis());
		}
		if (projectPositions != null && projectPositions.isEmpty()) this.markedBySchematic.remove(projectKey);
		this.save();
	}

	/**
	 * Adds one server-owned binding and its vanilla item-id snapshot.
	 *
	 * @return true when a matching local binding was promoted to server ownership
	 */
	public boolean setServerBinding(UUID projectId, BlockPos pos, Map<String, Integer> items) {
		return this.setServerBinding(projectId, pos, items, ContainerSyncStatus.SYNCED,
				System.currentTimeMillis(), false);
	}

	public boolean setServerBinding(UUID projectId, BlockPos pos, Map<String, Integer> items, boolean promoteLocal) {
		return this.setServerBinding(projectId, pos, items, ContainerSyncStatus.SYNCED,
				System.currentTimeMillis(), promoteLocal);
	}

	public boolean setServerBinding(UUID projectId, BlockPos pos, Map<String, Integer> items,
			ContainerSyncStatus status, long lastUpdatedEpochMillis) {
		return this.setServerBinding(projectId, pos, items, status, lastUpdatedEpochMillis, false);
	}

	public boolean setServerBinding(UUID projectId, BlockPos pos, Map<String, Integer> items,
			ContainerSyncStatus status, long lastUpdatedEpochMillis, boolean promoteLocal) {
		BlockPos immutable = pos.immutable();
		String key = projectKey(projectId);
		String existing = this.keyByPos.get(immutable);
		boolean promoted = false;
		UUID existingProject = this.serverProjectByPos.get(immutable);
		if (existingProject != null && !existingProject.equals(projectId)) {
			this.removeServerBinding(existingProject, immutable);
			existing = this.keyByPos.get(immutable);
			existingProject = this.serverProjectByPos.get(immutable);
		}
		if (existing != null && existingProject == null) {
			boolean visualsVisible = this.isVisualsVisible(existing, immutable);
			LinkedHashSet<BlockPos> local = this.markedBySchematic.get(existing);
			if (promoteLocal) {
				this.removeDisplaced(projectId, immutable);
				this.moveVisualPreference(existing, key, immutable);
			} else {
				if (!visualsVisible) this.hiddenVisuals.add(new VisualKey(key, immutable));
				Object2IntOpenHashMap<ItemType> current = this.contents.get(immutable);
				Object2IntOpenHashMap<ItemType> saved = null;
				if (current != null) {
					saved = new Object2IntOpenHashMap<>();
					saved.putAll(current);
				}
				this.displacedLocalBindings.computeIfAbsent(projectId, ignored -> new HashMap<>())
						.putIfAbsent(immutable, new DisplacedLocalBinding(existing, saved));
			}
			if (local != null) {
				local.remove(immutable);
				if (local.isEmpty()) this.markedBySchematic.remove(existing);
			}
			promoted = promoteLocal;
		}
		this.markedBySchematic.computeIfAbsent(key, ignored -> new LinkedHashSet<>()).add(immutable);
		this.keyByPos.put(immutable, key);
		this.serverBindings.computeIfAbsent(projectId, ignored -> new LinkedHashSet<>()).add(immutable);
		this.serverProjectByPos.put(immutable, projectId);

		Object2IntOpenHashMap<ItemType> snapshot = new Object2IntOpenHashMap<>();
		for (Map.Entry<String, Integer> item : items.entrySet()) {
			ItemType type = itemTypeOf(item.getKey());
			if (type != null && item.getValue() > 0) snapshot.addTo(type, item.getValue());
		}
		this.contents.put(immutable, snapshot);
		this.syncStatuses.put(immutable, status);
		this.lastUpdatedEpochMillis.put(immutable, Math.max(0L, lastUpdatedEpochMillis));
		return promoted;
	}

	/** Moves every local binding from an old schematic identity to its replacement. */
	public void migrateLocalBindings(String fromKey, String toKey) {
		if (fromKey.equals(toKey)) return;
		LinkedHashSet<BlockPos> positions = this.markedBySchematic.remove(fromKey);
		if (positions == null) return;
		LinkedHashSet<BlockPos> target = this.markedBySchematic.computeIfAbsent(
				toKey, ignored -> new LinkedHashSet<>());
		for (BlockPos pos : positions) {
			if (fromKey.equals(this.keyByPos.get(pos))) {
				this.moveVisualPreference(fromKey, toKey, pos);
				this.keyByPos.put(pos, toKey);
				target.add(pos);
			}
		}
		this.save();
	}

	/** Caches a container's contents, whether or not it is currently marked. */
	public void setContents(BlockPos canonical, Object2IntOpenHashMap<ItemType> counts) {
		BlockPos immutable = canonical.immutable();
		this.contents.put(immutable, counts);
		this.syncStatuses.put(immutable, ContainerSyncStatus.SYNCED);
		this.lastUpdatedEpochMillis.put(immutable, System.currentTimeMillis());
		this.evictUntilWithinCap();
	}
	public void removeServerBinding(UUID projectId, BlockPos pos) {
		BlockPos immutable = pos.immutable();
		if (!projectId.equals(this.serverProjectByPos.get(immutable))) return;
		this.serverProjectByPos.remove(immutable);
		Set<BlockPos> projectPositions = this.serverBindings.get(projectId);
		if (projectPositions != null) {
			projectPositions.remove(immutable);
			if (projectPositions.isEmpty()) this.serverBindings.remove(projectId);
		}
		String key = projectKey(projectId);
		this.hiddenVisuals.remove(new VisualKey(key, immutable));
		this.keyByPos.remove(immutable, key);
		LinkedHashSet<BlockPos> marked = this.markedBySchematic.get(key);
		if (marked != null) {
			marked.remove(immutable);
			if (marked.isEmpty()) this.markedBySchematic.remove(key);
		}
		this.contents.remove(immutable);
		this.syncStatuses.remove(immutable);
		this.lastUpdatedEpochMillis.remove(immutable);
		this.restoreDisplaced(projectId, immutable);
	}

	/** Permanently drops a displaced local collision so an explicit removal cannot resurrect it. */
	public void discardDisplaced(UUID projectId, BlockPos pos) {
		this.removeDisplaced(projectId, pos.immutable());
	}

	private void removeDisplaced(UUID projectId, BlockPos pos) {
		Map<BlockPos, DisplacedLocalBinding> byPosition = this.displacedLocalBindings.get(projectId);
		if (byPosition == null) return;
		byPosition.remove(pos);
		if (byPosition.isEmpty()) this.displacedLocalBindings.remove(projectId);
	}

	/** Removes every client-side trace of one position, including corrupt/orphaned ownership data. */
	public boolean forceRemove(BlockPos pos) {
		BlockPos immutable = pos.immutable();
		String existing = this.keyByPos.remove(immutable);
		boolean changed = existing != null;
		for (String key : Set.copyOf(this.markedBySchematic.keySet())) {
			LinkedHashSet<BlockPos> marked = this.markedBySchematic.get(key);
			if (marked != null && marked.remove(immutable)) changed = true;
			if (marked != null && marked.isEmpty()) this.markedBySchematic.remove(key);
		}
		UUID projectId = this.serverProjectByPos.remove(immutable);
		if (projectId != null) {
			changed = true;
			Set<BlockPos> projectPositions = this.serverBindings.get(projectId);
			if (projectPositions != null) {
				projectPositions.remove(immutable);
				if (projectPositions.isEmpty()) this.serverBindings.remove(projectId);
			}
		}
		for (UUID displacedProject : Set.copyOf(this.displacedLocalBindings.keySet())) {
			Map<BlockPos, DisplacedLocalBinding> displaced = this.displacedLocalBindings.get(displacedProject);
			if (displaced != null && displaced.remove(immutable) != null) changed = true;
			if (displaced != null && displaced.isEmpty()) this.displacedLocalBindings.remove(displacedProject);
		}
		this.contents.remove(immutable);
		this.syncStatuses.remove(immutable);
		this.lastUpdatedEpochMillis.remove(immutable);
		this.hiddenVisuals.removeIf(visual -> visual.pos().equals(immutable));
		return changed;
	}
	private void restoreDisplaced(UUID projectId, BlockPos pos) {
		Map<BlockPos, DisplacedLocalBinding> byPosition = this.displacedLocalBindings.get(projectId);
		if (byPosition == null) return;
		DisplacedLocalBinding local = byPosition.remove(pos);
		if (byPosition.isEmpty()) this.displacedLocalBindings.remove(projectId);
		if (local == null || this.keyByPos.containsKey(pos)) return;
		this.markedBySchematic.computeIfAbsent(local.schematicKey(), ignored -> new LinkedHashSet<>()).add(pos);
		this.keyByPos.put(pos, local.schematicKey());
		if (local.contents() != null) {
			this.contents.put(pos, local.contents());
			this.syncStatuses.put(pos, ContainerSyncStatus.SYNCED);
			this.lastUpdatedEpochMillis.put(pos, System.currentTimeMillis());
		} else {
			this.contents.remove(pos);
			this.syncStatuses.put(pos, ContainerSyncStatus.PENDING);
			this.lastUpdatedEpochMillis.remove(pos);
		}
	}


	public static String projectKey(UUID projectId) {
		return "project:" + projectId;
	}

	/** Whether this position is a transient authoritative server projection. */
	public boolean isServerBinding(BlockPos pos) {
		return this.serverProjectByPos.containsKey(pos);
	}

	/** The cached contents of a container, or null if we have never looked inside it. */
	@Nullable
	public Object2IntOpenHashMap<ItemType> getContents(BlockPos canonical) {
		return this.contents.get(canonical.immutable());
	}

	public ContainerSyncStatus getSyncStatus(BlockPos pos) {
		return this.syncStatuses.getOrDefault(pos.immutable(), ContainerSyncStatus.PENDING);
	}

	public long getLastUpdatedEpochMillis(BlockPos pos) {
		return this.lastUpdatedEpochMillis.getOrDefault(pos.immutable(), 0L);
	}

	/** Immutable item-id snapshot used to describe authoritative content deltas to the player. */
	public Map<String, Integer> getContentsById(BlockPos canonical) {
		Object2IntOpenHashMap<ItemType> snapshot = this.contents.get(canonical.immutable());
		if (snapshot == null || snapshot.isEmpty()) return Map.of();
		Map<String, Integer> result = new LinkedHashMap<>();
		for (Object2IntMap.Entry<ItemType> entry : snapshot.object2IntEntrySet()) {
			if (entry.getIntValue() > 0) result.put(idOf(entry.getKey()), entry.getIntValue());
		}
		return Map.copyOf(result);
	}

	/** Sum of the contents of one schematic's marked containers whose contents we know. */
	public Object2IntOpenHashMap<ItemType> totalContentsFor(String schematicKey) {
		Object2IntOpenHashMap<ItemType> total = new Object2IntOpenHashMap<>();
		LinkedHashSet<BlockPos> positions = this.markedBySchematic.get(schematicKey);

		if (positions != null) {
			for (BlockPos pos : positions) {
				Object2IntOpenHashMap<ItemType> snapshot = this.contents.get(pos);

				if (snapshot != null) {
					for (Object2IntMap.Entry<ItemType> entry : snapshot.object2IntEntrySet()) {
						total.addTo(entry.getKey(), entry.getIntValue());
					}
				}
			}
		}

		return total;
	}

	private void evictUntilWithinCap() {
		if (this.contents.size() <= MAX_CACHED_CONTAINERS) {
			return;
		}

		Iterator<BlockPos> iterator = this.contents.keySet().iterator();

		while (iterator.hasNext() && this.contents.size() > MAX_CACHED_CONTAINERS) {
			BlockPos pos = iterator.next();
			if (!this.keyByPos.containsKey(pos)) {
				iterator.remove();
				this.syncStatuses.remove(pos);
				this.lastUpdatedEpochMillis.remove(pos);
			}
		}
	}

	// --- Persistence (per world, grouped by schematic, contents included) ---

	private static Path getStorageFile() {
		return FileUtils.getConfigDirectory()
				.resolve(Logisticmatica.MOD_ID)
				.resolve(StringUtils.getStorageFileName(false, "containers_", ".json", "default"));
	}

	/** Requests a save. The write happens a moment later in the background (see {@link #tickSave()}). */
	public void save() {
		this.pendingSaveFile = getStorageFile();
		this.saveDueAtMillis = System.currentTimeMillis() + SAVE_DELAY_MILLIS;
	}

	/** Called every client tick; writes a requested save once the short delay has passed. */
	public void tickSave() {
		if (this.pendingSaveFile != null && System.currentTimeMillis() >= this.saveDueAtMillis) this.flushSave(false);
	}

	/** Writes a pending save now. With {@code wait}, blocks briefly until it is on disk (world change, exit). */
	public void flushSave(boolean wait) {
		Path file = this.pendingSaveFile;
		if (file != null) {
			this.pendingSaveFile = null;
			this.lastWrite = ClientFiles.writeLater(this.toJson(), file);
		}
		if (wait) ClientFiles.await(this.lastWrite);
	}

	private JsonObject toJson() {
		JsonObject root = new JsonObject();

		for (Map.Entry<String, LinkedHashSet<BlockPos>> schematic : this.markedBySchematic.entrySet()) {
			JsonArray array = new JsonArray();

			for (BlockPos pos : schematic.getValue()) {
				if (this.isServerBinding(pos)) continue;
				JsonObject entry = new JsonObject();
				entry.add("pos", JsonUtils.blockPosToJson(pos));

				// An empty but known container is written as an empty item map, so it does not come back
				// as "pending" after a restart.
				Object2IntOpenHashMap<ItemType> snapshot = this.contents.get(pos);
				if (snapshot != null) {
					JsonObject items = new JsonObject();
					for (Object2IntMap.Entry<ItemType> item : snapshot.object2IntEntrySet()) {
						items.addProperty(idOf(item.getKey()), item.getIntValue());
					}
					entry.add("items", items);
				}

				array.add(entry);
			}

			if (!array.isEmpty()) root.add(schematic.getKey(), array);
		}

		for (Map<BlockPos, DisplacedLocalBinding> displaced : this.displacedLocalBindings.values()) {
			for (Map.Entry<BlockPos, DisplacedLocalBinding> binding : displaced.entrySet()) {
				DisplacedLocalBinding local = binding.getValue();
				JsonArray array = root.has(local.schematicKey())
						? root.getAsJsonArray(local.schematicKey()) : new JsonArray();
				JsonObject entry = new JsonObject();
				entry.add("pos", JsonUtils.blockPosToJson(binding.getKey()));
				Object2IntOpenHashMap<ItemType> snapshot = local.contents();
				if (snapshot != null) {
					JsonObject items = new JsonObject();
					for (Object2IntMap.Entry<ItemType> item : snapshot.object2IntEntrySet()) {
						items.addProperty(idOf(item.getKey()), item.getIntValue());
					}
					entry.add("items", items);
				}
				array.add(entry);
				root.add(local.schematicKey(), array);
			}
		}


		if (!this.hiddenVisuals.isEmpty()) {
			JsonArray hidden = new JsonArray();
			for (VisualKey visual : this.hiddenVisuals) {
				JsonObject entry = new JsonObject();
				entry.addProperty("schematic", visual.schematicKey());
				entry.add("pos", JsonUtils.blockPosToJson(visual.pos()));
				hidden.add(entry);
			}
			root.add(HIDDEN_VISUALS_KEY, hidden);
		}

		return root;
	}

	public void load() {
		this.flushSave(true);
		this.clear();

		ClientFiles.ReadResult read = ClientFiles.read(getStorageFile());
		if (read.corruptCopy() != null) {
			Notify.show(MessageType.WARNING, "logisticmatica.message.file_corrupt",
					read.corruptCopy().getFileName().toString());
		}
		JsonElement element = read.element();
		if (element == null || !element.isJsonObject()) {
			return;
		}

		int skipped = 0;
		JsonObject root = element.getAsJsonObject();
		if (root.has(HIDDEN_VISUALS_KEY) && root.get(HIDDEN_VISUALS_KEY).isJsonArray()) {
			for (JsonElement raw : root.getAsJsonArray(HIDDEN_VISUALS_KEY)) {
				try {
					JsonObject entry = raw.getAsJsonObject();
					BlockPos pos = posFromJson(entry.get("pos"));
					if (pos != null && entry.has("schematic")) {
						this.hiddenVisuals.add(new VisualKey(entry.get("schematic").getAsString(), pos));
					}
				} catch (RuntimeException e) {
					skipped++;
				}
			}
		}

		for (Map.Entry<String, JsonElement> schematic : root.entrySet()) {
			if (schematic.getKey().equals(HIDDEN_VISUALS_KEY) || !schematic.getValue().isJsonArray()) {
				continue;
			}

			String key = schematic.getKey();

			for (JsonElement raw : schematic.getValue().getAsJsonArray()) {
				try {
					JsonObject entry = raw.getAsJsonObject();
					BlockPos pos = posFromJson(entry.get("pos"));
					if (pos == null || this.keyByPos.containsKey(pos)) {
						skipped++;
						continue;
					}

					Object2IntOpenHashMap<ItemType> snapshot = null;
					if (entry.has("items") && entry.get("items").isJsonObject()) {
						snapshot = new Object2IntOpenHashMap<>();
						for (Map.Entry<String, JsonElement> item : entry.getAsJsonObject("items").entrySet()) {
							ItemType type = itemTypeOf(item.getKey());
							int count = item.getValue().getAsInt();
							if (type != null && count > 0) snapshot.addTo(type, count);
						}
					}

					this.markedBySchematic.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(pos);
					this.keyByPos.put(pos, key);
					if (snapshot != null) {
						this.contents.put(pos, snapshot);
						this.syncStatuses.put(pos, ContainerSyncStatus.SYNCED);
						this.lastUpdatedEpochMillis.put(pos, 0L);
					}
				} catch (RuntimeException e) {
					skipped++;
				}
			}
		}

		if (skipped > 0) {
			Logisticmatica.LOGGER.warn("[{}] Skipped {} unreadable container entries in {}.", Logisticmatica.MOD_NAME,
					skipped, getStorageFile());
			Notify.show(MessageType.WARNING, "logisticmatica.message.containers_skipped",
					skipped);
		}

		boolean migrated = false;
		for (LitematicaSchematic schematic : SchematicKey.loadedByKey().values()) {
			migrated |= this.reconcileSchematicKey(schematic);
		}
		if (migrated) this.save();

		Logisticmatica.LOGGER.debug("[{}] Loaded tracked containers for {} schematic(s).",
				Logisticmatica.MOD_NAME, this.markedBySchematic.size());
	}

	private static String idOf(ItemType type) {
		return BuiltInRegistries.ITEM.getKey(type.getStack().getItem()).toString();
	}

	@Nullable
	private static ItemType itemTypeOf(String id) {
		Identifier location = Identifier.tryParse(id);
		if (location == null) {
			return null;
		}

		Item item = BuiltInRegistries.ITEM.getValue(location);
		if (item == Items.AIR) {
			return null;
		}

		return new ItemType(new ItemStack(item), false);
	}

	@Nullable
	private static BlockPos posFromJson(@Nullable JsonElement element) {
		if (element != null && element.isJsonArray()) {
			JsonArray coords = element.getAsJsonArray();
			if (coords.size() == 3 && coords.get(0).isJsonPrimitive() && coords.get(1).isJsonPrimitive()
					&& coords.get(2).isJsonPrimitive()) {
				return new BlockPos(coords.get(0).getAsInt(), coords.get(1).getAsInt(), coords.get(2).getAsInt());
			}
		}

		return null;
	}
}
