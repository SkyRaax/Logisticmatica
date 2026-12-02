package com.logisticmatica.client.share;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

import fi.dy.masa.malilib.gui.Message.MessageType;
import fi.dy.masa.malilib.gui.interfaces.IMessageConsumer;
import fi.dy.masa.malilib.interfaces.IStringConsumer;
import fi.dy.masa.malilib.util.FileUtils;
import fi.dy.masa.malilib.util.GuiUtils;
import fi.dy.masa.malilib.util.StringUtils;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.data.SchematicHolder;
import fi.dy.masa.litematica.interfaces.ISchematicPlacementEventListener;
import fi.dy.masa.litematica.materials.MaterialListBase;
import fi.dy.masa.litematica.materials.MaterialListUtils;
import fi.dy.masa.litematica.schematic.LitematicaSchematic;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacementEventFlag;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacementEventHandler;

import com.logisticmatica.Logisticmatica;
import com.logisticmatica.client.ContainerTracker;
import com.logisticmatica.client.FocusController;
import com.logisticmatica.client.FocusState;
import com.logisticmatica.client.SchematicKey;
import com.logisticmatica.client.ISharedPlacement;
import com.logisticmatica.client.SubstitutionManager;
import com.logisticmatica.client.Substitutions;
import com.logisticmatica.client.config.Configs;
import com.logisticmatica.client.gui.SharingRefreshable;
import com.logisticmatica.share.ActivityType;
import com.logisticmatica.share.ClientboundSharePayload;
import com.logisticmatica.share.ServerboundSharePayload;
import com.logisticmatica.share.ProjectStatus;
import com.logisticmatica.share.ShareAccess;
import com.logisticmatica.share.SharePermission;
import com.logisticmatica.share.ShareProtocol;
import com.logisticmatica.share.ShareWire;
import com.logisticmatica.share.SharedActivityEntry;
import com.logisticmatica.share.SharedActivityLog;
import com.logisticmatica.share.SharedContainerDelta;
import com.logisticmatica.share.SharedContainerKey;
import com.logisticmatica.share.SharedContainerSnapshot;
import com.logisticmatica.share.SharedContainerView;
import com.logisticmatica.share.SharedPlayerView;
import com.logisticmatica.share.SharedProjectView;
import com.logisticmatica.client.notify.Notify;

/** Client bridge between the authoritative server model and real Litematica placements. */
public final class ClientShareManager implements ISchematicPlacementEventListener {
	private static final ClientShareManager INSTANCE = new ClientShareManager();
	private static final int TRANSFORM_DEBOUNCE_TICKS = 4;
	private static final IStringConsumer SILENT_STRING = ignored -> {};
	private static final IMessageConsumer SILENT_MESSAGE = new IMessageConsumer() {
		@Override
		public void addMessage(MessageType type, String translationKey, Object... arguments) {
		}

		@Override
		public void addMessage(MessageType type, int displayTime, String translationKey, Object... arguments) {
		}
	};
	private final Map<UUID, SharedProjectView> projects = new LinkedHashMap<>();
	private final Map<UUID, SharedPlayerView> players = new LinkedHashMap<>();
	private final Map<UUID, SchematicPlacement> placements = new HashMap<>();
	private final Map<UUID, Long> containerRevisions = new HashMap<>();
	private final Map<UUID, PendingContainerPromotion> pendingContainerPromotions = new HashMap<>();
	private final Map<UUID, Map<String, Boolean>> legacyOwnerSourceChecks = new HashMap<>();
	private final Set<UUID> subscriptions = new HashSet<>();
	private final Map<UUID, PendingCreate> pendingCreates = new HashMap<>();
	private final Set<UUID> snapshotPromotions = new HashSet<>();
	private final Map<UUID, SchematicPlacement> replacements = new HashMap<>();
	private final Set<UUID> focusAfterDownload = new HashSet<>();
	private final Set<UUID> exportAfterDownload = new HashSet<>();
	private final Set<UUID> pendingEndSharing = new HashSet<>();
	private final Map<UUID, SharedActivityLog> activityLogs = new HashMap<>();
	private final Map<String, Long> notificationCooldowns = new HashMap<>();
	private final Map<UUID, PendingTransform> pendingTransforms = new LinkedHashMap<>();
	private final Map<UUID, long[]> reportedProgress = new HashMap<>();
	private boolean serverAvailable;
	private boolean versionMismatchShown;
	private boolean cacheCleaned;
	@Nullable private UUID serverId;
	private boolean applyingRemote;
	private boolean projectsRequestedWhenReady;
	private String serverVersion = "";
	private int serverFeatures;
	private int serverMaxBytes = ShareProtocol.MAX_SCHEMATIC_BYTES;
	private long clientTicks;

	private ClientShareManager() {}

	private record PendingTransform(UUID projectId, String dimension, int x, int y, int z,
			int rotation, int mirror, long sendAtTick) {}
	private record PendingCreate(SchematicPlacement placement, byte[] schematicBytes,
			Set<BlockPos> localContainers) {}
	private record OwnerDetachment(String previousKey, String localKey) {}
	private record PendingContainerPromotion(Set<BlockPos> remaining, int total) {
		PendingContainerPromotion(Set<BlockPos> positions) {
			this(new HashSet<>(positions), positions.size());
		}

		boolean accept(BlockPos pos) { return this.remaining.remove(pos.immutable()); }
		int accepted() { return this.total - this.remaining.size(); }
	}

	public static ClientShareManager getInstance() { return INSTANCE; }

	public static void register() {
		ClientPlayNetworking.registerGlobalReceiver(ClientboundSharePayload.TYPE, (payload, context) ->
				context.client().execute(() -> INSTANCE.handle(payload)));
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> INSTANCE.onJoin());
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> INSTANCE.reset());
		ClientTickEvents.END_CLIENT_TICK.register(INSTANCE::onClientTick);
		SchematicPlacementEventHandler.getInstance().registerSchematicPlacementEventListener(
				INSTANCE, List.of(SchematicPlacementEventFlag.ALL_EVENTS));
	}

	public boolean serverAvailable() { return this.serverAvailable; }
	@Nullable public SharedActivityLog activityLog(UUID projectId) { return this.activityLogs.get(projectId); }
	public String serverVersion() { return this.serverVersion; }
	public int serverFeatures() { return this.serverFeatures; }
	public List<SharedPlayerView> players() {
		return this.players.values().stream()
				.sorted(Comparator.comparing(SharedPlayerView::playerName, String.CASE_INSENSITIVE_ORDER)).toList();
	}
	public List<SharedProjectView> projects() {
		return this.projects.values().stream()
				.sorted(Comparator.comparing(SharedProjectView::name, String.CASE_INSENSITIVE_ORDER)).toList();
	}
	@Nullable public SharedProjectView project(UUID id) { return this.projects.get(id); }
	@Nullable public SchematicPlacement placement(UUID id) { return this.placements.get(id); }
	public boolean isLoaded(UUID id) { return this.placements.containsKey(id); }
	public boolean isFocused(UUID id) {
		SchematicPlacement placement = this.placements.get(id);
		return placement != null && FocusController.isFocused(placement)
				&& id.equals(FocusState.getProjectId());
	}

	/** Focuses an already loaded shared placement without changing its server state. */
	public boolean focusProject(UUID id) {
		SchematicPlacement placement = this.placements.get(id);
		if (placement == null) return false;
		FocusController.focusSharedPlacement(placement, id);
		this.refreshScreen();
		return true;
	}

	/** Persists the active server workspace and updates its live container subscription. */
	public void onFocusChanged(@Nullable UUID projectId) {
		this.rememberActiveProject(projectId);
		this.syncContainers();
	}

	@Nullable
	public SharedProjectView projectFor(SchematicPlacement placement) {
		SharedProjectView byId = this.projects.get(placement.getHashId());
		if (byId != null) return byId;
		for (Map.Entry<UUID, SchematicPlacement> entry : this.placements.entrySet()) {
			if (entry.getValue() == placement) return this.projects.get(entry.getKey());
		}
		return null;
	}


	@Nullable
	public SharedProjectView projectFor(LitematicaSchematic schematic) {
		SchematicPlacement focused = FocusState.getPlacement();
		if (focused != null && focused.getSchematic() == schematic) return this.projectFor(focused);
		SharedProjectView match = null;
		for (Map.Entry<UUID, SchematicPlacement> entry : this.placements.entrySet()) {
			if (entry.getValue().getSchematic() != schematic) continue;
			SharedProjectView candidate = this.projects.get(entry.getKey());
			if (match != null && candidate != null && !match.id().equals(candidate.id())) return null;
			match = candidate;
		}
		return match;
	}

	private void onJoin() {
		this.reset();
		if (ClientPlayNetworking.canSend(ServerboundSharePayload.TYPE)) {
			byte[] body = ShareWire.encode(w -> w.writeString(Logisticmatica.MOD_VERSION));
			this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.HELLO, body));
		} else if (Configs.Notifications.SHOW_CONNECTION_MESSAGES.getBooleanValue()) {
			// Silent by default: a public modpack joins many servers without the mod.
			Notify.show(MessageType.INFO,
					"logisticmatica.share.notice.server_missing");
		}
	}

	private void reset() {
		this.serverAvailable = false;
		FocusController.clearTransient();
		this.serverVersion = "";
		this.serverId = null;
		this.serverFeatures = 0;
		this.projects.clear();
		this.players.clear();
		this.placements.clear();
		this.pendingCreates.clear();
		this.replacements.clear();
		this.containerRevisions.clear();
		this.pendingContainerPromotions.clear();
		this.legacyOwnerSourceChecks.clear();
		this.subscriptions.clear();
		ContainerTracker.getInstance().clearServerBindings();
		this.focusAfterDownload.clear();
		this.snapshotPromotions.clear();
		this.exportAfterDownload.clear();
		this.pendingEndSharing.clear();
		this.activityLogs.clear();
		this.notificationCooldowns.clear();
		this.pendingTransforms.clear();
		this.reportedProgress.clear();
		this.versionMismatchShown = false;
		this.cacheCleaned = false;
		this.projectsRequestedWhenReady = false;
		this.clientTicks = 0L;
		ProjectNotificationSettings.getInstance().reset();
		this.refreshScreen();
	}

	private void handle(ClientboundSharePayload payload) {
		ShareProtocol.ClientboundEvent event = payload.event();
		if (event == ShareProtocol.ClientboundEvent.HELLO) {
			// HELLO has the same layout in every protocol version, so it is always safe to read.
			try {
				this.handleHello(payload.body());
			} catch (IOException | RuntimeException e) {
				Logisticmatica.LOGGER.error("[{}] Invalid sharing handshake: {}", Logisticmatica.MOD_NAME, e.getMessage());
			}
			this.refreshScreen();
			return;
		}
		if (event == null || payload.protocolVersion() != ShareProtocol.VERSION) {
			this.serverAvailable = false;
			this.showVersionMismatch(null);
			return;
		}
		try {
			switch (event) {
				case HELLO -> this.handleHello(payload.body());
				case PROJECTS -> this.handleProjects(payload.body());
				case PROJECT_CHANGED -> this.handleProjectChanged(payload.requestId(), payload.body());
				case PROJECT_DATA -> this.handleProjectData(payload.body());
				case PROJECT_REMOVED -> this.handleProjectRemoved(payload.body());
				case NOTICE -> this.showMessage(payload.body(), MessageType.SUCCESS);
				case ERROR -> this.handleError(payload.requestId(), payload.body());
				case PLAYERS -> this.handlePlayers(payload.body());
				case CONTAINER_SNAPSHOT -> this.handleContainerSnapshot(payload.body());
				case CONTAINERS_CHANGED -> this.handleContainerDelta(payload.body());
				case ACTIVITY -> this.handleActivityLog(payload.body());
				case ACTIVITY_EVENT -> this.handleActivityEvent(payload.body());
			}
		} catch (IOException e) {
			Logisticmatica.LOGGER.error("[{}] Invalid sharing response {}: {}",
					Logisticmatica.MOD_NAME, event, e.getMessage(), e);
			Notify.show(MessageType.ERROR, "logisticmatica.share.error.invalid_response");
		} catch (RuntimeException e) {
			Logisticmatica.LOGGER.error("[{}] Could not apply sharing response {}: {}",
					Logisticmatica.MOD_NAME, event, e.getMessage(), e);
			Notify.show(MessageType.ERROR,
					"logisticmatica.share.error.apply_response");
		}
		this.refreshScreen();
	}

	private void handleHello(byte[] body) throws IOException {
		ShareWire.Reader r = ShareWire.decode(body);
		int serverProtocol = r.readInt();
		this.serverFeatures = r.readInt();
		this.serverMaxBytes = r.readInt();
		this.serverVersion = r.readString();
		this.serverId = r.readUuid();
		r.requireFinished();
		this.serverAvailable = serverProtocol == ShareProtocol.VERSION;
		if (!this.serverAvailable) {
			this.showVersionMismatch(this.serverVersion);
			return;
		}
		ProjectNotificationSettings.getInstance().activateServer(this.serverId);
		if (this.serverAvailable) {
			if (Configs.Notifications.SHOW_CONNECTION_MESSAGES.getBooleanValue()) {
				Notify.show(MessageType.SUCCESS,
						"logisticmatica.share.notice.handshake", this.serverVersion);
			}
			if (this.projectsRequestedWhenReady || this.readActiveProject() != null) {
				this.projectsRequestedWhenReady = false;
				this.refreshProjects();
			}
		}
	}

	/** Shown once per connection: client and server run Logisticmatica versions that cannot talk. */
	private void showVersionMismatch(@Nullable String serverVersion) {
		if (this.versionMismatchShown) return;
		this.versionMismatchShown = true;
		if (serverVersion != null && !serverVersion.isBlank()) {
			Notify.show(MessageType.WARNING, "logisticmatica.share.error.version_mismatch",
					serverVersion, Logisticmatica.MOD_VERSION);
		} else {
			Notify.show(MessageType.WARNING, "logisticmatica.share.error.protocol");
		}
	}

	private void handleError(UUID requestId, byte[] body) throws IOException {
		// A failed create must not keep the uploaded schematic bytes in memory until disconnect.
		this.pendingCreates.remove(requestId);
		this.showMessage(body, MessageType.ERROR);
	}

	private void handleProjects(byte[] body) throws IOException {
		this.projects.clear();
		for (SharedProjectView project : ShareWire.decodeProjects(body)) this.projects.put(project.id(), project);
		this.activityLogs.keySet().retainAll(this.projects.keySet());
		this.reconcilePlacements();
		this.restoreActiveProject();
		if (!this.cacheCleaned) {
			this.cacheCleaned = true;
			this.cleanSharedCache();
		}
	}

	/**
	 * Deletes cached schematics of this server that no visible project uses any more. Files of loaded
	 * placements are always kept. Runs once per connection after the first full project list.
	 */
	private void cleanSharedCache() {
		Path directory = this.sharedDirectory();
		if (this.serverId == null || !Files.isDirectory(directory)) return;
		Set<String> keep = new HashSet<>();
		for (SharedProjectView project : this.projects.values()) {
			if (!project.schematicHash().isEmpty()) keep.add(project.id() + "-" + project.schematicHash() + ".litematic");
		}
		for (SchematicPlacement placement : DataManager.getSchematicPlacementManager().getAllSchematicsPlacements()) {
			Path file = placement.getSchematicFile();
			if (file != null) keep.add(file.getFileName().toString());
		}
		int removed = 0;
		try (var stream = Files.newDirectoryStream(directory, "*.litematic")) {
			for (Path file : stream) {
				if (!keep.contains(file.getFileName().toString()) && Files.deleteIfExists(file)) removed++;
			}
		} catch (IOException | RuntimeException e) {
			Logisticmatica.LOGGER.debug("[{}] Could not clean the shared schematic cache: {}",
					Logisticmatica.MOD_NAME, e.getMessage());
		}
		if (removed > 0) {
			Logisticmatica.LOGGER.info("[{}] Removed {} outdated shared schematic(s) from the local cache.",
					Logisticmatica.MOD_NAME, removed);
		}
	}

	private void handleActivityLog(byte[] body) throws IOException {
		SharedActivityLog log = ShareWire.decodeActivityLog(body);
		if (this.projects.containsKey(log.projectId())) {
			this.activityLogs.put(log.projectId(), log);
			this.refreshScreen();
		}
	}

	private void handleActivityEvent(byte[] body) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(body);
		UUID projectId = reader.readUuid();
		String projectName = reader.readString();
		SharedActivityEntry entry = reader.readActivityEntry();
		reader.requireFinished();

		SharedActivityLog log = this.activityLogs.get(projectId);
		if (log != null && !ActivityType.INVENTORY.name().equals(entry.type())) {
			List<SharedActivityEntry> entries = new java.util.ArrayList<>(log.entries().size() + 1);
			entries.add(entry);
			entries.addAll(log.entries().subList(0, Math.min(log.entries().size(), ShareProtocol.MAX_ACTIVITY_ENTRIES - 1)));
			this.activityLogs.put(projectId, new SharedActivityLog(projectId, entries, log.contributions()));
			this.refreshScreen();
		}

		ActivityType type = ActivityType.byNameOrNull(entry.type());
		ProjectNotificationCategory category = type != null ? ProjectNotificationCategory.of(type) : null;
		Minecraft mc = Minecraft.getInstance();
		boolean own = mc.player != null && mc.player.getUUID().equals(entry.actorId());
		boolean forMe = !own && type != null && ActivityFormatter.concernsLocalPlayer(type, entry);
		if (category == null || (own && !Configs.Notifications.SHOW_OWN_ACTIVITY.getBooleanValue())
				|| !ProjectNotificationSettings.getInstance().isEnabled(projectId, category)) {
			return;
		}
		if (category == ProjectNotificationCategory.ASSIGNMENTS && !forMe && !own
				&& Configs.Notifications.ONLY_MY_ASSIGNMENTS.getBooleanValue()) {
			return;
		}
		// One message per kind of change, project and player within the cooldown keeps it readable.
		// Anything addressed to this player always gets through.
		String cooldownKey = projectId + "|" + entry.type() + "|" + entry.actorId();
		long now = System.currentTimeMillis();
		long cooldown = Configs.Notifications.NOTIFICATION_COOLDOWN.getIntegerValue() * 1_000L;
		Long last = this.notificationCooldowns.get(cooldownKey);
		if (last != null && now - last < cooldown && type != ActivityType.ASSIGNMENT_COMPLETED && !forMe) return;
		this.notificationCooldowns.put(cooldownKey, now);
		Notify.activity(projectName, ActivityFormatter.describe(entry), forMe);
	}

	private void handlePlayers(byte[] body) throws IOException {
		this.players.clear();
		for (SharedPlayerView player : ShareWire.decodePlayers(body)) this.players.put(player.playerId(), player);
	}


	private void handleContainerSnapshot(byte[] body) throws IOException {
		SharedContainerSnapshot snapshot = ShareWire.decodeContainerSnapshot(body);
		SharedProjectView project = this.projects.get(snapshot.projectId());
		if (project == null || !project.can(SharePermission.VIEW) || !this.placements.containsKey(snapshot.projectId())) {
			ContainerTracker.getInstance().clearServerBindings(snapshot.projectId());
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null || !project.dimension().equals(mc.level.dimension().identifier().toString())) {
			ContainerTracker.getInstance().clearServerBindings(snapshot.projectId());
			return;
		}
		ContainerTracker tracker = ContainerTracker.getInstance();
		if (snapshot.reset()) {
			tracker.beginServerSnapshot(snapshot.projectId());
			this.snapshotPromotions.remove(snapshot.projectId());
			this.legacyOwnerSourceChecks.put(snapshot.projectId(), new HashMap<>());
		}
		boolean promoted = false;
		PendingContainerPromotion migration = this.pendingContainerPromotions.get(project.id());
		Map<String, Boolean> legacyOwnerSources = this.legacyOwnerSourceChecks.computeIfAbsent(
				project.id(), ignored -> new HashMap<>());
		for (SharedContainerView container : snapshot.containers()) {
			if (!project.dimension().equals(container.dimension())) continue;
			BlockPos pos = new BlockPos(container.x(), container.y(), container.z());
			boolean pendingPromotion = migration != null && migration.accept(pos);
			boolean promoteLocal = pendingPromotion || this.isLegacyOwnerSource(
					project, tracker.schematicKeyOf(pos), legacyOwnerSources);
			promoted |= tracker.setServerBinding(project.id(), pos, container.items(),
					container.status(), container.lastUpdatedEpochMillis(), promoteLocal);
		}
		if (promoted) this.snapshotPromotions.add(project.id());
		if (!snapshot.complete()) return;
		tracker.finishServerSnapshot(project.id());
		this.containerRevisions.put(project.id(), snapshot.revision());
		this.legacyOwnerSourceChecks.remove(project.id());
		this.snapshotPromotions.remove(project.id());
		tracker.save();
		this.refreshAvailableMaterialCounts();
		PendingContainerPromotion expected = this.pendingContainerPromotions.remove(project.id());
		if (expected != null && expected.total() > 0) {
			int accepted = expected.accepted();
			Notify.show(accepted == expected.total() ? MessageType.SUCCESS : MessageType.WARNING,
					accepted == expected.total() ? "logisticmatica.share.notice.containers_migrated"
							: "logisticmatica.share.notice.containers_migrated_partial",
					accepted, expected.total());
		}
		if (this.pendingEndSharing.remove(project.id())) {
			this.sendProjectId(ShareProtocol.ServerboundAction.DELETE_PROJECT, project.id());
		}
	}

	private void handleContainerDelta(byte[] body) throws IOException {
		SharedContainerDelta delta = ShareWire.decodeContainerDelta(body);
		if (!this.subscriptions.contains(delta.projectId())) return;
		long current = this.containerRevisions.getOrDefault(delta.projectId(), 0L);
		if (delta.revision() <= current) return;
		// The server coalesces every pending key into a latest-wins delta. Ordered play transport
		// therefore permits a revision jump without losing an intermediate container state.
		SharedProjectView project = this.projects.get(delta.projectId());
		Minecraft mc = Minecraft.getInstance();
		if (project == null || mc.level == null
				|| !project.dimension().equals(mc.level.dimension().identifier().toString())) return;
		ContainerTracker tracker = ContainerTracker.getInstance();
		boolean changed = false;
		for (SharedContainerKey key : delta.removals()) {
			if (project.dimension().equals(key.dimension())) {
				tracker.removeServerBinding(project.id(), new BlockPos(key.x(), key.y(), key.z()));
				changed = true;
			}
		}
		for (SharedContainerView container : delta.upserts()) {
			if (project.dimension().equals(container.dimension())) {
				tracker.setServerBinding(project.id(), new BlockPos(container.x(), container.y(), container.z()),
						container.items(), container.status(), container.lastUpdatedEpochMillis());
				changed = true;
			}
		}
		this.containerRevisions.put(project.id(), delta.revision());
		if (changed) {
			tracker.save();
			this.refreshAvailableMaterialCounts();
		}
		// Content notifications come from the server's attributed activity events (with player names).
	}

	private void refreshAvailableMaterialCounts() {
		Minecraft mc = Minecraft.getInstance();
		MaterialListBase materialList = DataManager.getMaterialList();
		if (mc.player != null && materialList != null) {
			MaterialListUtils.updateAvailableCounts(materialList.getMaterialsAll(), mc.player);
		}
	}

	private void handleProjectChanged(UUID requestId, byte[] body) throws IOException {
		List<SharedProjectView> changed = ShareWire.decodeProjects(body);
		if (changed.size() != 1) throw new IOException("Expected one changed project");
		SharedProjectView project = changed.getFirst();
		this.projects.put(project.id(), project);
		PendingCreate pending = this.pendingCreates.remove(requestId);
		if (pending != null) {
			Path file = this.sharedDirectory().resolve(project.id() + "-" + project.schematicHash() + ".litematic");
			try {
				Files.createDirectories(file.getParent());
				Files.write(file, pending.schematicBytes());
				SchematicPlacement created = pending.placement();
				this.rememberOwnerSource(project.id(), created.getSchematic().getFile());
				if (!(created instanceof ISharedPlacement shared)) {
					throw new IllegalStateException("SchematicPlacement sharing mixin is unavailable");
				}
				shared.logisticmatica$bindToProject(project.id(), file);
				this.placements.put(project.id(), created);
				FocusController.focusSharedPlacement(created, project.id());
			} catch (IOException | RuntimeException e) {
				Logisticmatica.LOGGER.error("[{}] Could not preserve the newly shared placement",
						Logisticmatica.MOD_NAME, e);
				this.replacements.put(project.id(), pending.placement());
				this.focusAfterDownload.add(project.id());
				this.download(project.id());
			}
		}
		SchematicPlacement placement = this.placements.get(project.id());
		if (placement != null) {
			Minecraft mc = Minecraft.getInstance();
			boolean correctDimension = mc.level != null
					&& mc.level.dimension().identifier().toString().equals(project.dimension());
			if (!project.can(SharePermission.VIEW) || !correctDimension) {
				this.applyingRemote = true;
				try { DataManager.getSchematicPlacementManager().removeSchematicPlacement(placement); }
				finally { this.applyingRemote = false; }
				this.placements.remove(project.id());
			} else if (!String.valueOf(placement.getSchematicFile()).contains(project.schematicHash())) {
				this.download(project.id());
			} else {
				this.applyProject(project, placement);
			}
		}
		if (pending != null && !pending.localContainers().isEmpty()) {
			this.pendingContainerPromotions.put(project.id(),
					new PendingContainerPromotion(pending.localContainers()));
		}
		this.syncContainers();
	}

	private void handleProjectData(byte[] body) throws IOException {
		ShareWire.Reader r = ShareWire.decode(body);
		UUID id = r.readUuid();
		long revision = r.readLong();
		String hash = r.readString();
		String name = r.readString();
		byte[] schematicBytes = r.readBytes(Math.min(this.serverMaxBytes, ShareProtocol.MAX_SCHEMATIC_BYTES));
		r.requireFinished();
		if (!hash.equals(sha256(schematicBytes))) throw new IOException("Schematic hash mismatch");
		SharedProjectView project = this.projects.get(id);
		if (project == null || !project.can(SharePermission.VIEW)
				|| !project.schematicHash().equals(hash) || project.revision() < revision) {
			this.refreshProjects();
			throw new IOException("Stale schematic metadata");
		}
		Path file = this.sharedDirectory().resolve(id + "-" + hash + ".litematic");
		Files.createDirectories(file.getParent());
		Files.write(file, schematicBytes);
		if (this.exportAfterDownload.remove(id)) {
			this.exportCachedCopy(project, file);
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null || !mc.level.dimension().identifier().toString().equals(project.dimension())) {
			Notify.show(MessageType.INFO,
					"logisticmatica.share.notice.saved_other_dimension", name);
			return;
		}
		SchematicPlacement old = this.replacements.remove(id);
		if (old == null) old = this.placements.remove(id);
		if (old != null) {
			if (FocusController.isFocused(old)) this.focusAfterDownload.add(id);
			this.applyingRemote = true;
			try { DataManager.getSchematicPlacementManager().removeSchematicPlacement(old); }
			finally { this.applyingRemote = false; }
		}
		this.loadPlacement(project, file);
	}

	private void handleProjectRemoved(byte[] body) throws IOException {
		ShareWire.Reader r = ShareWire.decode(body);
		UUID id = r.readUuid();
		r.requireFinished();
		SharedProjectView removed = this.projects.remove(id);
		Minecraft mc = Minecraft.getInstance();
		boolean owner = removed != null && mc.player != null && removed.ownerId().equals(mc.player.getUUID());
		this.subscriptions.remove(id);
		this.containerRevisions.remove(id);
		this.pendingEndSharing.remove(id);
		this.focusAfterDownload.remove(id);
		SchematicPlacement placement = this.placements.remove(id);
		ContainerTracker tracker = ContainerTracker.getInstance();
		if (owner && placement != null) {
			boolean focused = FocusState.getPlacement() == placement;
			try {
				OwnerDetachment detached = this.detachOwnerPlacement(removed, placement);
				tracker.transferServerBindingsToLocal(id, detached.localKey());
				tracker.migrateLocalBindings(detached.previousKey(), detached.localKey());
				if (focused) FocusController.focusPlacement(placement);
				Notify.show(MessageType.SUCCESS,
						"logisticmatica.share.notice.sharing_ended_local");
			} catch (IOException | RuntimeException e) {
				Logisticmatica.LOGGER.error("[{}] Could not detach the ended server project locally",
						Logisticmatica.MOD_NAME, e);
				tracker.clearServerBindings(id);
				tracker.forgetProjectVisuals(id);
				if (focused) FocusController.focusPlacement(placement);
				Notify.show(MessageType.ERROR,
						"logisticmatica.share.error.end_sharing_local");
			} finally {
				this.forgetOwnerSource(id);
			}
		} else {
			tracker.clearServerBindings(id);
			tracker.forgetProjectVisuals(id);
			if (placement != null) {
				this.applyingRemote = true;
				try { DataManager.getSchematicPlacementManager().removeSchematicPlacement(placement); }
				finally { this.applyingRemote = false; }
			}
		}
		ProjectNotificationSettings.getInstance().forget(id);
		this.syncContainers();
	}

	private void showMessage(byte[] body, MessageType type) throws IOException {
		ShareWire.Reader r = ShareWire.decode(body);
		String key = r.readString();
		int count = r.readCount(16);
		Object[] arguments = new Object[count];
		for (int i = 0; i < count; i++) arguments[i] = r.readString();
		r.requireFinished();
		// Invitations and access requests/decisions are addressed to this player: they get the sound.
		if (FOR_ME_NOTICES.contains(key)) Notify.showForMe(type, key, arguments);
		else Notify.show(type, key, arguments);
	}

	private static final java.util.Set<String> FOR_ME_NOTICES = java.util.Set.of(
			"logisticmatica.share.notice.invited",
			"logisticmatica.share.notice.access_request_received",
			"logisticmatica.share.notice.access_approved",
			"logisticmatica.share.notice.access_declined");

	private void reconcilePlacements() {
		this.placements.clear();
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) return;
		String dimension = mc.level.dimension().identifier().toString();

		Path serverDirectory = this.sharedDirectory().toAbsolutePath().normalize();
		for (SchematicPlacement placement : List.copyOf(
				DataManager.getSchematicPlacementManager().getAllSchematicsPlacements())) {
			SharedProjectView project = this.projects.get(placement.getHashId());
			Path schematicFile = placement.getSchematicFile();
			boolean fromThisServer = schematicFile != null
					&& schematicFile.toAbsolutePath().normalize().startsWith(serverDirectory);
			if (fromThisServer && (project == null || !project.can(SharePermission.VIEW)
					|| !project.dimension().equals(dimension))) {
				this.applyingRemote = true;
				try { DataManager.getSchematicPlacementManager().removeSchematicPlacement(placement); }
				finally { this.applyingRemote = false; }
				continue;
			}
			if (project != null && project.can(SharePermission.VIEW) && project.dimension().equals(dimension)) {
				SchematicPlacement existing = this.placements.get(project.id());
				if (existing != null && existing != placement) {
					SchematicPlacement canonical = FocusController.isFocused(placement) ? placement : existing;
					SchematicPlacement redundant = canonical == placement ? existing : placement;
					this.placements.put(project.id(), canonical);
					this.applyingRemote = true;
					try { DataManager.getSchematicPlacementManager().removeSchematicPlacement(redundant); }
					finally { this.applyingRemote = false; }
					this.applyProject(project, canonical);
				} else {
					this.placements.put(project.id(), placement);
					this.applyProject(project, placement);
				}
			}
		}
		this.syncContainers();
	}

	private void loadPlacement(SharedProjectView project, Path file) {
		LitematicaSchematic schematic = SchematicHolder.getInstance().getOrLoad(file);
		if (schematic == null) {
			Notify.show(MessageType.ERROR, "logisticmatica.share.error.load_schematic");
			return;
		}
		SchematicPlacement placement = SchematicPlacement.createFor(schematic,
				new BlockPos(project.x(), project.y(), project.z()), project.name(), true, true, project.id());
		this.applyingRemote = true;
		try {
			this.applyTransform(project, placement);
			DataManager.getSchematicPlacementManager().addSchematicPlacement(placement, false);
			this.placements.put(project.id(), placement);
			this.applySubstitutions(project, schematic);
		} finally {
			this.applyingRemote = false;
		}
		if (this.focusAfterDownload.remove(project.id())) {
			FocusController.focusSharedPlacement(placement, project.id());
		}
		this.syncContainers();
	}

	private void applyProject(SharedProjectView project, SchematicPlacement placement) {
		this.applyingRemote = true;
		try {
			// While this client still has an unsent move, its own newer position wins over the echo.
			if (!this.pendingTransforms.containsKey(project.id())) this.applyTransform(project, placement);
			this.applySubstitutions(project, placement.getSchematic());
		} finally {
			this.applyingRemote = false;
		}
	}

	private void applyTransform(SharedProjectView project, SchematicPlacement placement) {
		boolean shouldLock = !project.can(SharePermission.MOVE);
		if (placement.isLocked()) placement.toggleLocked();
		try {
			BlockPos origin = new BlockPos(project.x(), project.y(), project.z());
			if (!placement.getOrigin().equals(origin)) placement.setOrigin(origin, SILENT_STRING);
			Rotation rotation = Rotation.values()[project.rotation()];
			if (placement.getRotation() != rotation) placement.setRotation(rotation, SILENT_MESSAGE);
			Mirror mirror = Mirror.values()[project.mirror()];
			if (placement.getMirror() != mirror) placement.setMirror(mirror, SILENT_MESSAGE);
		} finally {
			if (placement.isLocked() != shouldLock) placement.toggleLocked();
		}
	}

	private void applySubstitutions(SharedProjectView project, LitematicaSchematic schematic) {
		Map<Block, Block> blocks = new LinkedHashMap<>();
		for (Map.Entry<String, String> entry : project.substitutions().entrySet()) {
			Block from = Substitutions.blockOf(entry.getKey());
			Block to = Substitutions.blockOf(entry.getValue());
			if (from != null && to != null) blocks.put(from, to);
		}
		SubstitutionManager.getInstance().replaceAll(schematic, blocks);
	}

	public void loadProjectsOnDemand() {
		if (this.serverAvailable) {
			this.refreshProjects();
		} else {
			this.projectsRequestedWhenReady = true;
		}
	}

	public void refreshProjects() {
		if (this.requireServer()) this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.LIST_PROJECTS,
				new byte[0]));
	}

	public void download(UUID projectId) {
		if (this.requireServer()) this.sendProjectId(ShareProtocol.ServerboundAction.DOWNLOAD_PROJECT, projectId);
	}


	public void exportLocalCopy(UUID projectId) {
		SharedProjectView project = this.projects.get(projectId);
		if (project == null || !project.can(SharePermission.VIEW)) {
			Notify.show(MessageType.ERROR, "logisticmatica.share.error.permissions");
			return;
		}
		Path cached = this.sharedDirectory().resolve(project.id() + "-" + project.schematicHash() + ".litematic");
		if (Files.isRegularFile(cached)) {
			this.exportCachedCopy(project, cached);
			return;
		}
		this.exportAfterDownload.add(projectId);
		this.download(projectId);
	}

	private void exportCachedCopy(SharedProjectView project, Path cached) {
		try {
			Minecraft mc = Minecraft.getInstance();
			String serverName;
			if (mc.getCurrentServer() != null && mc.getCurrentServer().name != null
					&& !mc.getCurrentServer().name.isBlank()) {
				serverName = mc.getCurrentServer().name;
			} else {
				String id = this.serverId != null ? this.serverId.toString() : "unknown";
				serverName = "server-" + id.substring(0, Math.min(8, id.length()));
			}
			String baseName = sanitizeFileComponent(project.name()) + " ["
					+ sanitizeFileComponent(serverName) + "] - local-copy";
			Path directory = DataManager.getSchematicsBaseDirectory();
			Files.createDirectories(directory);
			Path target = directory.resolve(baseName + ".litematic");
			for (int suffix = 2; Files.exists(target); suffix++) {
				target = directory.resolve(baseName + " (" + suffix + ").litematic");
			}
			Files.copy(cached, target);
			Notify.show(MessageType.SUCCESS,
					"logisticmatica.share.notice.local_copy_exported", target.getFileName());
		} catch (IOException | RuntimeException e) {
			Logisticmatica.LOGGER.error("[{}] Could not export a local schematic copy", Logisticmatica.MOD_NAME, e);
			Notify.show(MessageType.ERROR,
					"logisticmatica.share.error.local_copy_export");
		}
	}

	public static String sanitizeFileComponent(String value) {
		StringBuilder clean = new StringBuilder();
		for (int i = 0; i < value.length() && clean.length() < 80; i++) {
			char c = value.charAt(i);
			clean.append(c < 32 || "<>:\"/\\|?*".indexOf(c) >= 0 ? '_' : c);
		}
		String result = clean.toString().strip();
		while (result.endsWith(".") || result.endsWith(" ")) result = result.substring(0, result.length() - 1);
		return result.isBlank() ? "shared-project" : result;
	}
	/** Downloads the authoritative version when necessary and focuses it as soon as it is loadable. */
	public void downloadAndFocus(UUID projectId) {
		SharedProjectView project = this.projects.get(projectId);
		if (project == null || !project.can(SharePermission.VIEW) || this.focusProject(projectId)) return;
		if (this.focusAfterDownload.add(projectId)) this.download(projectId);
	}

	public List<SchematicPlacement> availablePlacements() {
		return DataManager.getSchematicPlacementManager().getAllSchematicsPlacements().stream()
				.filter(placement -> !this.isSharedPlacement(placement)).toList();
	}

	public boolean isSharedPlacement(SchematicPlacement placement) {
		if (this.projects.containsKey(placement.getHashId()) || this.placements.containsValue(placement)) return true;
		Path file = placement.getSchematicFile();
		return this.isSharedCacheFile(file);
	}

	public boolean isSharedSchematic(LitematicaSchematic schematic) {
		if (this.isSharedCacheFile(schematic.getFile())) return true;
		for (SchematicPlacement placement : this.placements.values()) {
			if (placement.getSchematic() == schematic) return true;
		}

		return false;
	}

	private boolean isSharedCacheFile(@Nullable Path file) {
		if (file == null) return false;
		try {
			Path root = FileUtils.getConfigDirectory().resolve(Logisticmatica.MOD_ID).resolve("shared");
			return file.toAbsolutePath().normalize().startsWith(root.toAbsolutePath().normalize());
		} catch (RuntimeException ignored) {
			return false;
		}
	}

	public void shareSelectedPlacement() {
		SchematicPlacement placement = DataManager.getSchematicPlacementManager().getSelectedSchematicPlacement();
		if (placement == null) {
			Notify.show(MessageType.WARNING, "logisticmatica.share.error.no_selection");
			return;
		}
		this.sharePlacement(placement);
	}

	public void sharePlacement(SchematicPlacement placement) {
		if (!this.requireServer()) return;
		if (this.isSharedPlacement(placement)) {
			Notify.show(MessageType.WARNING,
					"logisticmatica.share.error.already_shared");
			return;
		}
		Path file = placement.getSchematicFile();
		if (file == null || !Files.isRegularFile(file)) {
			Notify.show(MessageType.ERROR, "logisticmatica.share.error.unsaved_schematic");
			return;
		}
		try {
			byte[] schematic = Files.readAllBytes(file);
			if (schematic.length > this.serverMaxBytes) {
				Notify.show(MessageType.ERROR, "logisticmatica.share.error.schematic_too_large");
				return;
			}
			Minecraft mc = Minecraft.getInstance();
			if (mc.level == null) return;
			String dimension = mc.level.dimension().identifier().toString();
			ContainerTracker tracker = ContainerTracker.getInstance();
			tracker.reconcileSchematic(placement.getSchematic());
			Set<BlockPos> localContainers = new LinkedHashSet<>(
					tracker.markedFor(SchematicKey.of(placement.getSchematic())));
			if (localContainers.size() > ShareProtocol.MAX_CONTAINERS_PER_PROJECT) {
				Notify.show(MessageType.ERROR,
						"logisticmatica.share.error.container_upload_limit",
						localContainers.size(), ShareProtocol.MAX_CONTAINERS_PER_PROJECT);
				return;
			}
			List<SharedContainerView> transfers = localContainers.stream()
					.map(pos -> new SharedContainerView(dimension, pos.getX(), pos.getY(), pos.getZ(), Map.of()))
					.toList();
			byte[] body = encodeCreate(placement, dimension, schematic, transfers);
			if (body.length > ShareProtocol.MAX_ENVELOPE_BYTES) {
				Notify.show(MessageType.ERROR,
						"logisticmatica.share.error.project_payload_too_large");
				return;
			}
			ServerboundSharePayload payload = ServerboundSharePayload.of(ShareProtocol.ServerboundAction.CREATE_PROJECT, body);
			this.pendingCreates.put(payload.requestId(),
					new PendingCreate(placement, schematic, localContainers));
			this.send(payload);
		} catch (IOException | RuntimeException e) {
			Logisticmatica.LOGGER.error("[{}] Could not read schematic for sharing", Logisticmatica.MOD_NAME, e);
			Notify.show(MessageType.ERROR, "logisticmatica.share.error.read_schematic");
		}
	}

	private static byte[] encodeCreate(SchematicPlacement placement, String dimension, byte[] schematic,
			List<SharedContainerView> containers) {
		BlockPos origin = placement.getOrigin();
		return ShareWire.encode(w -> {
			w.writeString(placement.getName());
			w.writeString(dimension);
			w.writeInt(origin.getX());
			w.writeInt(origin.getY());
			w.writeInt(origin.getZ());
			w.writeInt(placement.getRotation().ordinal());
			w.writeInt(placement.getMirror().ordinal());
			w.writeBytes(schematic, ShareProtocol.MAX_SCHEMATIC_BYTES);
			w.writeContainers(containers);
		});
	}

	public void uploadCurrentSchematic(UUID projectId) {
		SharedProjectView project = this.projects.get(projectId);
		SchematicPlacement placement = this.placements.get(projectId);
		if (project == null || placement == null) return;
		this.replaceSchematic(projectId, placement);
	}

	public void replaceSchematic(UUID projectId, SchematicPlacement source) {
		SharedProjectView project = this.projects.get(projectId);
		if (project == null || !project.can(SharePermission.UPDATE_SCHEMATIC)) return;
		Path file = source.getSchematicFile();
		if (file == null || !Files.isRegularFile(file)) {
			Notify.show(MessageType.ERROR, "logisticmatica.share.error.unsaved_schematic");
			return;
		}
		try {
			byte[] schematic = Files.readAllBytes(file);
			if (schematic.length > this.serverMaxBytes) {
				Notify.show(MessageType.ERROR, "logisticmatica.share.error.schematic_too_large");
				return;
			}
			byte[] body = ShareWire.encode(w -> {
				w.writeUuid(projectId);
				w.writeString(project.schematicHash());
				w.writeBytes(schematic, ShareProtocol.MAX_SCHEMATIC_BYTES);
			});
			this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.UPDATE_SCHEMATIC, body));
		} catch (IOException e) {
			Notify.show(MessageType.ERROR, "logisticmatica.share.error.read_schematic");
		}
	}

	public void refreshPlayers() {
		if (this.requireServer()) this.send(ServerboundSharePayload.of(
				ShareProtocol.ServerboundAction.LIST_PLAYERS, new byte[0]));
	}

	public void invite(UUID projectId, SharedPlayerView player, int permissions) {
		byte[] body = ShareWire.encode(w -> {
			w.writeUuid(projectId);
			w.writeUuid(player.playerId());
			w.writeString(player.playerName());
			w.writeInt(permissions);
		});
		this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.INVITE, body));
	}

	public void respondToInvite(UUID projectId, boolean accepted) {
		byte[] body = ShareWire.encode(w -> {
			w.writeUuid(projectId);
			w.writeBoolean(accepted);
		});
		this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.RESPOND_INVITE, body));
	}

	public void setPublicAccess(UUID projectId, ShareAccess access) {
		SharedProjectView project = this.projects.get(projectId);
		if (project == null || !project.can(SharePermission.MANAGE_PERMISSIONS)) return;
		byte[] body = ShareWire.encode(w -> {
			w.writeUuid(projectId);
			w.writeInt(access.ordinal());
		});
		this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.SET_PUBLIC_ACCESS, body));
	}

	public void setProjectStatus(UUID projectId, ProjectStatus status) {
		SharedProjectView project = this.projects.get(projectId);
		if (project == null || !project.can(SharePermission.UPDATE_STATUS)) return;
		byte[] body = ShareWire.encode(w -> {
			w.writeUuid(projectId);
			w.writeInt(status.ordinal());
		});
		this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.SET_PROJECT_STATUS, body));
	}

	public void requestAccess(UUID projectId, int permissions) {
		byte[] body = ShareWire.encode(w -> {
			w.writeUuid(projectId);
			w.writeInt(permissions);
		});
		this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.REQUEST_ACCESS, body));
	}

	public void respondToAccessRequest(UUID projectId, UUID playerId, boolean accepted, int permissions) {
		SharedProjectView project = this.projects.get(projectId);
		if (project == null) return;
		byte[] body = ShareWire.encode(w -> {
			w.writeUuid(projectId);
			w.writeUuid(playerId);
			w.writeBoolean(accepted);
			w.writeInt(permissions);
		});
		this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.RESPOND_ACCESS, body));
	}

	public void setPermissions(UUID projectId, UUID playerId, int permissions) {
		byte[] body = ShareWire.encode(w -> {
			w.writeUuid(projectId);
			w.writeUuid(playerId);
			w.writeInt(permissions);
		});
		this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.SET_PERMISSIONS, body));
	}

	public void removeMember(UUID projectId, UUID playerId) {
		byte[] body = ShareWire.encode(w -> {
			w.writeUuid(projectId);
			w.writeUuid(playerId);
		});
		this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.REMOVE_MEMBER, body));
	}

	public void endSharing(UUID projectId) {
		SharedProjectView project = this.projects.get(projectId);
		Minecraft mc = Minecraft.getInstance();
		boolean owner = project != null && mc.player != null && project.ownerId().equals(mc.player.getUUID());
		if (!owner || !this.placements.containsKey(projectId)) {
			this.sendProjectId(ShareProtocol.ServerboundAction.DELETE_PROJECT, projectId);
			return;
		}
		if (!this.pendingEndSharing.add(projectId)) return;
		this.subscriptions.add(projectId);
		this.requestContainerSnapshot(projectId);
		Notify.show(MessageType.INFO,
				"logisticmatica.share.notice.preparing_end_sharing");
	}
	public void leave(UUID projectId) { this.sendProjectId(ShareProtocol.ServerboundAction.LEAVE_PROJECT, projectId); }

	/** Returns true when the schematic is shared, even when the mutation is denied locally. */
	public boolean toggleContainerFor(@Nullable SchematicPlacement focusedPlacement,
			LitematicaSchematic schematic, BlockPos pos) {
		SharedProjectView project = focusedPlacement != null ? this.projectFor(focusedPlacement) : this.projectFor(schematic);
		if (project == null) return false;
		if (!project.can(SharePermission.MANAGE_CONTAINERS)) {
			Notify.show(MessageType.ERROR, "logisticmatica.share.error.permissions");
			return true;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) return true;
		if (!ClientPlayNetworking.canSend(ServerboundSharePayload.TYPE)) {
			Notify.show(MessageType.ERROR, "logisticmatica.share.error.no_server");
			return true;
		}
		byte[] body = ShareWire.encode(w -> {
			w.writeUuid(project.id());
			w.writeString(mc.level.dimension().identifier().toString());
			w.writeInt(pos.getX());
			w.writeInt(pos.getY());
			w.writeInt(pos.getZ());
		});
		this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.TOGGLE_CONTAINER, body));
		Notify.show(MessageType.INFO,
				"logisticmatica.share.notice.container_syncing");
		return true;
	}

	/**
	 * Removes one tracked mark even when its world block no longer exists. Shared marks are removed
	 * authoritatively and without the normal look-at/range requirement; orphaned local state is
	 * repaired immediately.
	 */
	public boolean forceRemoveContainer(@Nullable String schematicKey, BlockPos pos) {
		if (schematicKey == null) return false;
		ContainerTracker tracker = ContainerTracker.getInstance();
		UUID projectId = SchematicKey.projectId(schematicKey);
		SharedProjectView project = projectId != null ? this.projects.get(projectId) : null;
		if (projectId == null || project == null) {
			boolean removed = tracker.forceRemove(pos);
			if (removed) {
				tracker.save();
				this.refreshAvailableMaterialCounts();
				Notify.show(MessageType.SUCCESS,
						"logisticmatica.message.container.force_deleted_local");
			}
			return removed;
		}
		if (!project.can(SharePermission.MANAGE_CONTAINERS)) {
			Notify.show(MessageType.ERROR, "logisticmatica.share.error.permissions");
			return false;
		}
		if (!this.requireServer()) return false;

		tracker.discardDisplaced(projectId, pos);
		tracker.forceRemove(pos);
		tracker.save();
		this.refreshAvailableMaterialCounts();
		byte[] body = ShareWire.encode(w -> {
			w.writeUuid(projectId);
			w.writeString(project.dimension());
			w.writeInt(pos.getX());
			w.writeInt(pos.getY());
			w.writeInt(pos.getZ());
		});
		this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.REMOVE_CONTAINER, body));
		Notify.show(MessageType.INFO,
				"logisticmatica.message.container.force_delete_requested");
		return true;
	}

	/**
	 * Repairs clients affected by the old promotion bug: an owner's original local marks may still
	 * be persisted after sharing. Exact remembered sources, or same-content schematic files, are
	 * safely consumed into the authoritative project instead of being restored on Unfocus.
	 */
	private boolean isLegacyOwnerSource(SharedProjectView project, @Nullable String schematicKey,
			Map<String, Boolean> cache) {
		Minecraft mc = Minecraft.getInstance();
		if (schematicKey == null || schematicKey.startsWith("name:")
				|| SchematicKey.projectId(schematicKey) != null || mc.player == null
				|| !project.ownerId().equals(mc.player.getUUID())) return false;
		Path remembered = this.readOwnerSource(project.id());
		if (remembered != null && SchematicKey.of(remembered).equals(schematicKey)) return true;
		return cache.computeIfAbsent(schematicKey, key -> {
			try {
				Path file = Path.of(key);
				return Files.isRegularFile(file)
						&& project.schematicHash().equals(sha256(Files.readAllBytes(file)));
			} catch (IOException | RuntimeException e) {
				Logisticmatica.LOGGER.debug("[{}] Could not inspect a legacy local container source.",
						Logisticmatica.MOD_NAME);
				return false;
			}
		});
	}
	public void onLocalSubstitutionsChanged(LitematicaSchematic schematic) {
		if (this.applyingRemote) return;
		SharedProjectView project = this.projectFor(schematic);
		if (project == null) return;
		if (!project.can(SharePermission.SUBSTITUTE)) {
			this.applyingRemote = true;
			try { this.applySubstitutions(project, schematic); }
			finally { this.applyingRemote = false; }
			Notify.show(MessageType.ERROR, "logisticmatica.share.error.permissions");
			return;
		}
		Map<String, String> values = new LinkedHashMap<>();
		for (Map.Entry<Block, Block> entry : SubstitutionManager.getInstance().getAll(schematic).entrySet()) {
			values.put(Substitutions.idOf(entry.getKey()), Substitutions.idOf(entry.getValue()));
		}
		// Only the difference to the last server state is sent; other players' edits stay untouched.
		Map<String, String> set = new LinkedHashMap<>();
		values.forEach((from, to) -> {
			if (!to.equals(project.substitutions().get(from))) set.put(from, to);
		});
		List<String> remove = project.substitutions().keySet().stream()
				.filter(from -> !values.containsKey(from)).toList();
		if (set.isEmpty() && remove.isEmpty()) return;
		byte[] body = ShareWire.encode(w -> {
			w.writeUuid(project.id());
			w.writeStringMap(set, ShareProtocol.MAX_SUBSTITUTIONS_PER_PROJECT);
			w.writeCount(remove.size(), ShareProtocol.MAX_SUBSTITUTIONS_PER_PROJECT);
			for (String from : remove) w.writeString(from);
		});
		this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.UPDATE_SUBSTITUTIONS, body));
	}

	public void syncContainers() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) return;
		String dimension = mc.level.dimension().identifier().toString();
		Set<UUID> desired = new HashSet<>();
		UUID focusedProject = FocusState.getProjectId();
		SharedProjectView project = focusedProject != null ? this.projects.get(focusedProject) : null;
		if (project != null && this.placements.containsKey(focusedProject)
				&& project.can(SharePermission.VIEW) && project.dimension().equals(dimension)) {
			desired.add(focusedProject);
		}
		for (UUID projectId : Set.copyOf(this.subscriptions)) {
			if (!desired.contains(projectId)) this.unsubscribeProject(projectId);
		}
		for (UUID projectId : desired) {
			if (this.subscriptions.add(projectId)) this.requestContainerSnapshot(projectId);
		}
	}

	private void requestContainerSnapshot(UUID projectId) {
		if (this.requireServer()) this.sendProjectId(ShareProtocol.ServerboundAction.SUBSCRIBE_PROJECT, projectId);
	}

	private void unsubscribeProject(UUID projectId) {
		if (!this.subscriptions.remove(projectId)) return;
		this.containerRevisions.remove(projectId);
		ContainerTracker.getInstance().clearServerBindings(projectId);
		if (this.serverAvailable) {
			this.sendProjectId(ShareProtocol.ServerboundAction.UNSUBSCRIBE_PROJECT, projectId);
		}
	}

	/** Reconciles cached shared placements after a world or dimension transition. */
	public void onWorldChanged() {
		FocusController.clearTransient();
		if (this.serverAvailable) {
			this.reconcilePlacements();
			this.restoreActiveProject();
	}
	}

	@Override
	public void onPlacementAdded(SchematicPlacement placement) {
		if (!this.applyingRemote && this.projects.containsKey(placement.getHashId())) {
			this.placements.put(placement.getHashId(), placement);
			this.applyProject(this.projects.get(placement.getHashId()), placement);
		}
		this.syncContainers();
	}

	@Override
	public void onPlacementRemoved(SchematicPlacement placement) {
		if (FocusState.getPlacement() == placement) FocusController.clear();
		this.placements.remove(placement.getHashId(), placement);
		this.syncContainers();
	}

	@Override
	public void onPlacementUpdated(SchematicPlacement placement) {
		if (this.applyingRemote) return;
		UUID projectId = this.projectIdOf(placement);
		SharedProjectView project = projectId != null ? this.projects.get(projectId) : null;
		// Every loaded shared placement syncs its moves, focused or not; nothing is reset silently later.
		if (project == null || !project.can(SharePermission.MOVE)) return;
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) return;
		BlockPos origin = placement.getOrigin();
		if (origin.getX() == project.x() && origin.getY() == project.y() && origin.getZ() == project.z()
				&& placement.getRotation().ordinal() == project.rotation()
				&& placement.getMirror().ordinal() == project.mirror()
				&& mc.level.dimension().identifier().toString().equals(project.dimension())) {
			this.pendingTransforms.remove(project.id());
			return;
		}
		this.pendingTransforms.put(project.id(), new PendingTransform(project.id(),
				mc.level.dimension().identifier().toString(), origin.getX(), origin.getY(), origin.getZ(),
				placement.getRotation().ordinal(), placement.getMirror().ordinal(),
				this.clientTicks + TRANSFORM_DEBOUNCE_TICKS));
	}

	@Nullable
	private UUID projectIdOf(SchematicPlacement placement) {
		if (this.projects.containsKey(placement.getHashId())) return placement.getHashId();
		for (Map.Entry<UUID, SchematicPlacement> entry : this.placements.entrySet()) {
			if (entry.getValue() == placement) return entry.getKey();
		}
		return null;
	}

	private void onClientTick(Minecraft mc) {
		this.clientTicks++;
		if (!this.pendingTransforms.isEmpty() && mc.level != null) this.flushTransforms(mc);
		if (this.clientTicks % 200L == 0L) this.reportFocusedProgress();
	}

	private void flushTransforms(Minecraft mc) {
		String dimension = mc.level.dimension().identifier().toString();
		var iterator = this.pendingTransforms.values().iterator();
		while (iterator.hasNext()) {
			PendingTransform pending = iterator.next();
			if (this.clientTicks < pending.sendAtTick()) continue;
			iterator.remove();
			SharedProjectView project = this.projects.get(pending.projectId());
			if (project == null || !this.placements.containsKey(pending.projectId())
					|| !project.can(SharePermission.MOVE) || !pending.dimension().equals(dimension)) continue;
			byte[] body = ShareWire.encode(w -> {
				w.writeUuid(project.id());
				w.writeString(pending.dimension());
				w.writeInt(pending.x());
				w.writeInt(pending.y());
				w.writeInt(pending.z());
				w.writeInt(pending.rotation());
				w.writeInt(pending.mirror());
			});
			this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.UPDATE_TRANSFORM, body));
		}
	}

	/**
	 * Shares the focused project's build and collection progress (per mille) so the project list can show
	 * it to everyone. Sent at most every 10 seconds and only after a change of at least half a percent.
	 */
	private void reportFocusedProgress() {
		if (!this.serverAvailable || !Configs.Generic.REPORT_PROGRESS.getBooleanValue()) return;
		UUID projectId = FocusState.getProjectId();
		SharedProjectView project = projectId != null ? this.projects.get(projectId) : null;
		MaterialListBase materialList = DataManager.getMaterialList();
		if (project == null || !project.can(SharePermission.VIEW) || !this.placements.containsKey(projectId)
				|| !(materialList instanceof fi.dy.masa.litematica.materials.MaterialListPlacement)) return;
		// While the list is being recounted (e.g. right after a block swap) its numbers are zero; and
		// without a fresh count a player in a menu would report stale "collected" values.
		if (com.logisticmatica.client.FocusController.isRefreshing() || Minecraft.getInstance().player == null) return;
		fi.dy.masa.litematica.materials.MaterialListUtils.updateAvailableCounts(materialList.getMaterialsAll(),
				Minecraft.getInstance().player);
		com.logisticmatica.client.ProjectProgress progress = com.logisticmatica.client.ProjectProgress.of(materialList);
		if (progress == null) return;
		long[] last = this.reportedProgress.get(projectId);
		if (last != null && Math.abs(last[0] - progress.builtPermille()) < 5
				&& Math.abs(last[1] - progress.collectedPermille()) < 5) return;
		this.reportedProgress.put(projectId, new long[] { progress.builtPermille(), progress.collectedPermille() });
		byte[] body = ShareWire.encode(w -> {
			w.writeUuid(projectId);
			w.writeInt(progress.builtPermille());
			w.writeInt(progress.collectedPermille());
		});
		this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.REPORT_PROGRESS, body));
	}

	// ------------------------------------------------------------------ activity, assignments, bulk marks

	public void requestActivity(UUID projectId) {
		SharedProjectView project = this.projects.get(projectId);
		if (project == null || !project.can(SharePermission.VIEW) || !this.serverAvailable) return;
		this.sendProjectId(ShareProtocol.ServerboundAction.GET_ACTIVITY, projectId);
	}

	/** Creates (assignmentId null) or edits an assignment. */
	public void setAssignment(UUID projectId, @Nullable UUID assignmentId, String itemId, int amount, UUID assigneeId) {
		SharedProjectView project = this.projects.get(projectId);
		if (project == null || !project.can(SharePermission.MANAGE_ASSIGNMENTS)) {
			Notify.show(MessageType.ERROR, "logisticmatica.share.error.permissions");
			return;
		}
		if (!this.requireServer()) return;
		UUID id = assignmentId != null ? assignmentId : new UUID(0L, 0L);
		byte[] body = ShareWire.encode(w -> {
			w.writeUuid(projectId);
			w.writeUuid(id);
			w.writeString(itemId);
			w.writeInt(amount);
			w.writeUuid(assigneeId);
		});
		this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.SET_ASSIGNMENT, body));
	}

	/** Removes one assignment, or every completed one when {@code assignmentId} is null. */
	public void removeAssignment(UUID projectId, @Nullable UUID assignmentId) {
		SharedProjectView project = this.projects.get(projectId);
		if (project == null || !project.can(SharePermission.MANAGE_ASSIGNMENTS) || !this.requireServer()) return;
		UUID id = assignmentId != null ? assignmentId : new UUID(0L, 0L);
		byte[] body = ShareWire.encode(w -> {
			w.writeUuid(projectId);
			w.writeUuid(id);
		});
		this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.REMOVE_ASSIGNMENT, body));
	}

	/** Sends many container positions for one shared project, split into protocol-sized packets. */
	public void markArea(UUID projectId, List<BlockPos> positions) {
		SharedProjectView project = this.projects.get(projectId);
		Minecraft mc = Minecraft.getInstance();
		if (project == null || mc.level == null) return;
		if (!project.can(SharePermission.MANAGE_CONTAINERS)) {
			Notify.show(MessageType.ERROR, "logisticmatica.share.error.permissions");
			return;
		}
		if (!this.requireServer()) return;
		String dimension = mc.level.dimension().identifier().toString();
		for (int from = 0; from < positions.size(); from += ShareProtocol.MAX_BULK_MARK_POSITIONS) {
			List<BlockPos> chunk = positions.subList(from, Math.min(positions.size(), from + ShareProtocol.MAX_BULK_MARK_POSITIONS));
			byte[] body = ShareWire.encode(w -> {
				w.writeUuid(projectId);
				w.writeString(dimension);
				w.writeCount(chunk.size(), ShareProtocol.MAX_BULK_MARK_POSITIONS);
				for (BlockPos pos : chunk) {
					w.writeInt(pos.getX());
					w.writeInt(pos.getY());
					w.writeInt(pos.getZ());
				}
			});
			this.send(ServerboundSharePayload.of(ShareProtocol.ServerboundAction.MARK_AREA, body));
		}
	}

	@Override
	public void onToggleLocked(SchematicPlacement placement, boolean locked) {
		if (this.applyingRemote || locked) return;
		SharedProjectView project = this.projects.get(placement.getHashId());
		if (project != null && !project.can(SharePermission.MOVE)) {
			this.applyingRemote = true;
			try { placement.toggleLocked(); }
			finally { this.applyingRemote = false; }
			Notify.show(MessageType.ERROR, "logisticmatica.share.error.permissions");
		}
	}

	private void sendProjectId(ShareProtocol.ServerboundAction action, UUID projectId) {
		this.send(ServerboundSharePayload.of(action, ShareWire.encode(w -> w.writeUuid(projectId))));
	}

	private boolean requireServer() {
		if (this.serverAvailable && ClientPlayNetworking.canSend(ServerboundSharePayload.TYPE)) return true;
		Notify.show(MessageType.ERROR, "logisticmatica.share.error.no_server");
		return false;
	}

	private void send(ServerboundSharePayload payload) {
		if (ClientPlayNetworking.canSend(ServerboundSharePayload.TYPE)) ClientPlayNetworking.send(payload);
	}

	private void restoreActiveProject() {
		UUID projectId = this.readActiveProject();
		if (projectId == null) return;
		SharedProjectView project = this.projects.get(projectId);
		Minecraft mc = Minecraft.getInstance();
		if (project == null || !project.can(SharePermission.VIEW) || mc.level == null
				|| !project.dimension().equals(mc.level.dimension().identifier().toString())) {
			this.rememberActiveProject(null);
			return;
		}
		if (!this.focusProject(projectId)) this.downloadAndFocus(projectId);
	}

	private void rememberActiveProject(@Nullable UUID projectId) {
		Path file = this.activeProjectFile();
		if (file == null) return;
		try {
			if (projectId == null) {
				Files.deleteIfExists(file);
			} else {
				Files.createDirectories(file.getParent());
				Files.writeString(file, projectId.toString());
			}
		} catch (IOException e) {
			Logisticmatica.LOGGER.warn("[{}] Could not persist the active shared project: {}",
					Logisticmatica.MOD_NAME, e.getMessage());
		}
	}

	@Nullable
	private UUID readActiveProject() {
		Path file = this.activeProjectFile();
		if (file == null || !Files.isRegularFile(file)) return null;
		try {
			return UUID.fromString(Files.readString(file).strip());
		} catch (IOException | IllegalArgumentException e) {
			Logisticmatica.LOGGER.warn("[{}] Ignoring invalid active-project state: {}",
					Logisticmatica.MOD_NAME, e.getMessage());
			return null;
		}
	}

	@Nullable
	private Path activeProjectFile() {
		Minecraft mc = Minecraft.getInstance();
		if (this.serverId == null || mc.level == null) return null;
		String dimension = sanitizeFileComponent(mc.level.dimension().identifier().toString());
		return this.sharedDirectory().resolve("active-" + dimension + ".txt");
	}

	private OwnerDetachment detachOwnerPlacement(SharedProjectView project, SchematicPlacement placement)
			throws IOException {
		if (!(placement instanceof ISharedPlacement shared)) {
			throw new IOException("SchematicPlacement sharing mixin is unavailable");
		}
		Path remembered = this.readOwnerSource(project.id());
		String previousKey = remembered != null ? SchematicKey.of(remembered)
				: SchematicKey.of(placement.getSchematic());
		Path localFile = null;
		if (remembered != null && Files.isRegularFile(remembered)
				&& project.schematicHash().equals(sha256(Files.readAllBytes(remembered)))) {
			localFile = remembered;
		}
		if (localFile == null) {
			Path authoritative = placement.getSchematicFile();
			Path source = authoritative != null && Files.isRegularFile(authoritative)
					? authoritative : remembered;
			if (source == null || !Files.isRegularFile(source)) {
				throw new IOException("No local or cached schematic is available");
			}
			localFile = this.createLocalProjectCopy(project, source);
		}

		LitematicaSchematic localSchematic = placement.getSchematic();
		Path currentFile = localSchematic.getFile();
		if (currentFile == null || !currentFile.toAbsolutePath().normalize()
				.equals(localFile.toAbsolutePath().normalize())) {
			localSchematic = SchematicHolder.getInstance().getOrLoad(localFile);
			if (localSchematic == null) throw new IOException("Could not load the detached local schematic");
		}
		this.applySubstitutions(project, localSchematic);
		shared.logisticmatica$detachToLocal(UUID.randomUUID(), localFile, localSchematic);
		return new OwnerDetachment(previousKey, SchematicKey.of(localSchematic));
	}

	private Path createLocalProjectCopy(SharedProjectView project, Path source) throws IOException {
		Path directory = DataManager.getSchematicsBaseDirectory();
		Files.createDirectories(directory);
		String baseName = sanitizeFileComponent(project.name()) + " - local";
		Path target = directory.resolve(baseName + ".litematic");
		for (int suffix = 2; Files.exists(target); suffix++) {
			target = directory.resolve(baseName + " (" + suffix + ").litematic");
		}
		Files.copy(source, target);
		return target;
	}

	private void rememberOwnerSource(UUID projectId, @Nullable Path source) {
		if (source == null || this.isSharedCacheFile(source)) return;
		try {
			Path file = this.ownerSourceFile(projectId);
			Files.createDirectories(file.getParent());
			Files.writeString(file, source.toAbsolutePath().normalize().toString());
		} catch (IOException | RuntimeException e) {
			Logisticmatica.LOGGER.warn("[{}] Could not remember the local project source",
					Logisticmatica.MOD_NAME);
		}
	}

	@Nullable
	private Path readOwnerSource(UUID projectId) {
		Path file = this.ownerSourceFile(projectId);
		if (!Files.isRegularFile(file)) return null;
		try {
			return Path.of(Files.readString(file).strip()).toAbsolutePath().normalize();
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	private void forgetOwnerSource(UUID projectId) {
		try {
			Files.deleteIfExists(this.ownerSourceFile(projectId));
		} catch (IOException e) {
			Logisticmatica.LOGGER.warn("[{}] Could not remove the local project-source marker",
					Logisticmatica.MOD_NAME);
		}
	}

	private Path ownerSourceFile(UUID projectId) {
		return this.sharedDirectory().resolve(projectId + ".owner-source");
	}

	private Path sharedDirectory() {

		String server = this.serverId != null ? this.serverId.toString() : "unknown";
		return FileUtils.getConfigDirectory().resolve(Logisticmatica.MOD_ID).resolve("shared").resolve(server);
	}

	private static String sha256(byte[] bytes) throws IOException {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		} catch (NoSuchAlgorithmException e) {
			throw new IOException("SHA-256 unavailable", e);
		}
	}

	private void refreshScreen() {
		if (GuiUtils.getCurrentScreen() instanceof SharingRefreshable refreshable) refreshable.refreshSharing();
	}
}
