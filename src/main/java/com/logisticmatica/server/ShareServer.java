package com.logisticmatica.server;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;


import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

import me.lucko.fabric.api.permissions.v0.Options;
import me.lucko.fabric.api.permissions.v0.Permissions;

import com.logisticmatica.Logisticmatica;
import com.logisticmatica.share.ActivityType;
import com.logisticmatica.share.ClientboundSharePayload;
import com.logisticmatica.share.ContainerSyncStatus;
import com.logisticmatica.share.ServerboundSharePayload;
import com.logisticmatica.share.ProjectStatus;
import com.logisticmatica.share.ShareAccess;
import com.logisticmatica.share.SharePermission;
import com.logisticmatica.share.ShareProtocol;
import com.logisticmatica.share.ShareWire;
import com.logisticmatica.share.SharedActivityEntry;
import com.logisticmatica.share.SubstitutionChanges;
import com.logisticmatica.share.SharedAssignmentView;
import com.logisticmatica.share.SharedContainerDelta;
import com.logisticmatica.share.SharedContainerKey;
import com.logisticmatica.share.SharedContainerSnapshot;
import com.logisticmatica.share.SharedContainerView;
import com.logisticmatica.share.SharedPlayerView;
import com.logisticmatica.share.SharedProjectView;

/** Server-authoritative sharing service: validates every mutation, persists it and broadcasts views. */
public final class ShareServer {
	private static final ShareServer INSTANCE = new ShareServer();
	private static final String ADMIN_PERMISSION = Logisticmatica.MOD_ID + ".admin";
	/** Feature nodes default to allowed, so a server without a permission plugin behaves as before. */
	private static final String CREATE_PERMISSION = Logisticmatica.MOD_ID + ".share.create";
	private static final String INVITE_PERMISSION = Logisticmatica.MOD_ID + ".share.invite";
	private static final String PUBLIC_PERMISSION = Logisticmatica.MOD_ID + ".share.public";
	private static final String REQUEST_PERMISSION = Logisticmatica.MOD_ID + ".share.request";
	private static final String MAX_PROJECTS_OPTION = Logisticmatica.MOD_ID + ".max_projects";
	private static final String COMMAND_PERMISSION = Logisticmatica.MOD_ID + ".command.";
	private static final long CLEANUP_MIN_BLOB_AGE_MILLIS = 10L * 60L * 1_000L;
	private static final long PROGRESS_REPORT_INTERVAL_MILLIS = 10_000L;
	private static final long ACTIVITY_MERGE_WINDOW_MILLIS = 60_000L;
	private static final int BULK_MARK_RANGE = 64;
	private static final int MAX_ASSIGNMENT_AMOUNT = 1_000_000;
	private static final int CONTAINER_SCANS_PER_PASS = 4;
	private static final int DIRTY_CONTAINER_SCANS_PER_TICK = 8;
	private static final int DIRTY_CONTAINER_QUEUE_CAPACITY = 4_096;
	private static final long MISSING_CONTAINER_GRACE_MILLIS = 5_000L;
	private static final int CONTAINER_SCAN_INTERVAL_TICKS = 4;
	private static final long CONTAINER_SCAN_BUDGET_NANOS = 750_000L;
	private static final int SNAPSHOT_CONTAINERS_PER_PACKET = 16;
	private static final int SYNC_PACKETS_PER_TICK = 2;
	private static final long SYNC_WORK_BUDGET_NANOS = 2_000_000L;
	private static final int PROJECT_PACKETS_PER_TICK = 4;
	private static final int MAX_PENDING_CLIENT_ACTIONS = 32;
	private static final int MAX_CLIENT_ACTIONS_PER_TICK = 8;
	private static final double CONTAINER_BIND_DISTANCE_SQ = 64.0;

	private final ShareStore store = new ShareStore();
	private record ContainerScanTarget(SharedProject project, SharedProject.ContainerKey key) {}
	private static final class ContainerScanBatch {
		private final Map<SharedProject, List<SharedProject.ContainerKey>> changed = new LinkedHashMap<>();
		private final Map<SharedProject, List<SharedProject.ContainerKey>> removed = new LinkedHashMap<>();
		private int dirtyScans;
		private int fallbackScans;
	}

	private static final class PendingSnapshot {
		private final UUID projectId;
		private final UUID requestId;
		private final long revision;
		private final List<SharedProject.ContainerKey> keys;
		private final long queuedAtNanos = System.nanoTime();
		private int cursor;

		private PendingSnapshot(SharedProject project, UUID requestId) {
			this.projectId = project.id();
			this.requestId = requestId;
			this.revision = project.containerRevision();
			this.keys = List.copyOf(project.containers().keySet());
		}
	}
	static final class PendingDelta {
		private final UUID projectId;
		private long revision;
		private final Map<SharedContainerKey, SharedContainerView> upserts = new LinkedHashMap<>();
		private final Set<SharedContainerKey> removals = new LinkedHashSet<>();

		PendingDelta(UUID projectId) {
			this.projectId = projectId;
		}

		boolean merge(long revision, List<SharedContainerView> changed,
				List<SharedContainerKey> removed) {
			this.revision = Math.max(this.revision, revision);
			for (SharedContainerKey key : removed) {
				this.upserts.remove(key);
				this.removals.add(key);
			}
			for (SharedContainerView container : changed) {
				SharedContainerKey key = wireKey(container);
				this.removals.remove(key);
				this.upserts.put(key, container);
			}
			return this.upserts.size() + this.removals.size()
					<= ShareProtocol.MAX_CONTAINER_CHANGES_PER_PACKET;
		}

		long revision() { return this.revision; }
		List<SharedContainerView> upserts() { return List.copyOf(this.upserts.values()); }
		List<SharedContainerKey> removals() { return List.copyOf(this.removals); }
	}

	static final class ActionWindow {
		private long tick = Long.MIN_VALUE;
		private int actions;

		boolean allow(long currentTick) {
			if (this.tick != currentTick) {
				this.tick = currentTick;
				this.actions = 0;
			}
			return ++this.actions <= MAX_CLIENT_ACTIONS_PER_TICK;
		}
	}

	private List<ContainerScanTarget> containerScanOrder = List.of();
	private boolean containerScanDirty = true;
	private int containerScanCursor;
	private final Map<ServerLevel, Long2ObjectOpenHashMap<ContainerScanTarget>> activeContainerTargets =
			new HashMap<>();
	private final BoundedDirtyQueue<ContainerScanTarget> dirtyContainers =
			new BoundedDirtyQueue<>(DIRTY_CONTAINER_QUEUE_CAPACITY);
	private final ShareDiagnostics diagnostics = new ShareDiagnostics();
	private long nextContainerScanTick;
	private final Map<UUID, UUID> subscriptions = new HashMap<>();
	private final Map<UUID, PendingSnapshot> pendingSnapshots = new HashMap<>();
	private final Map<UUID, PendingDelta> pendingDeltas = new HashMap<>();
	private final Deque<UUID> outboundPlayers = new ArrayDeque<>();
	private final Set<UUID> outboundQueued = new HashSet<>();
	private final Map<UUID, Set<UUID>> pendingProjectRecipients = new LinkedHashMap<>();
	private final Map<UUID, AtomicInteger> pendingInbound = new ConcurrentHashMap<>();
	private final Map<UUID, Long> staleResyncTicks = new HashMap<>();
	private final Map<UUID, ActionWindow> actionWindows = new HashMap<>();
	private final Map<UUID, ArrayDeque<ServerboundSharePayload>> deferredActions = new HashMap<>();
	private final Map<UUID, AtomicInteger> droppedInbound = new ConcurrentHashMap<>();
	private final Map<UUID, Integer> clientProtocols = new HashMap<>();
	private final Set<UUID> schematicJobPlayers = new HashSet<>();
	/** Last accepted progress report per player. */
	private final Map<UUID, Long> lastProgressReports = new HashMap<>();
	@Nullable private MinecraftServer server;

	private ShareServer() {
	}

	/**
	 * Enqueues only marked containers from projects that currently have an authorized subscriber.
	 * Adjacent positions cover either half of a double chest without performing a world scan here.
	 */
	public static void markContainerDirty(ServerLevel level, BlockPos pos) {
		MinecraftServer server = INSTANCE.server;
		if (server == null || server != level.getServer() || !server.isSameThread()) return;
		if (INSTANCE.activeContainerTargets.isEmpty()) return;
		Long2ObjectOpenHashMap<ContainerScanTarget> targets = INSTANCE.activeContainerTargets.get(level);
		if (targets == null) return;
		int x = pos.getX();
		int y = pos.getY();
		int z = pos.getZ();
		INSTANCE.enqueueDirty(targets.get(BlockPos.asLong(x, y, z)));
		INSTANCE.enqueueDirty(targets.get(BlockPos.asLong(x + 1, y, z)));
		INSTANCE.enqueueDirty(targets.get(BlockPos.asLong(x - 1, y, z)));
		INSTANCE.enqueueDirty(targets.get(BlockPos.asLong(x, y, z + 1)));
		INSTANCE.enqueueDirty(targets.get(BlockPos.asLong(x, y, z - 1)));
	}

	private void enqueueDirty(@Nullable ContainerScanTarget target) {
		if (target != null) this.dirtyContainers.offer(target);
	}

	public static void register() {
		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
				dispatcher.register(Commands.literal("logisticmatica")
						.then(Commands.literal("diagnostics")
								.requires(command("diagnostics"))
								.executes(command -> INSTANCE.sendDiagnostics(command.getSource())))
						.then(Commands.literal("projects")
								.requires(command("projects"))
								.executes(command -> INSTANCE.listProjects(command.getSource(), null))
								.then(Commands.argument("player", StringArgumentType.word())
										.executes(command -> INSTANCE.listProjects(command.getSource(),
												StringArgumentType.getString(command, "player")))))
						.then(Commands.literal("cleanup")
								.requires(command("cleanup"))
								.executes(command -> INSTANCE.cleanup(command.getSource())))
						.then(Commands.literal("backup")
								.requires(command("backup"))
								.then(Commands.literal("list")
										.executes(command -> INSTANCE.listBackups(command.getSource())))
								.then(Commands.literal("restore")
										.then(Commands.argument("number", IntegerArgumentType.integer(1, 20))
												.executes(command -> INSTANCE.restoreBackup(command.getSource(),
														IntegerArgumentType.getInteger(command, "number"))))))));
		ServerPlayNetworking.registerGlobalReceiver(ServerboundSharePayload.TYPE, (payload, context) -> {
			UUID playerId = context.player().getUUID();
			AtomicInteger pending = INSTANCE.pendingInbound.computeIfAbsent(playerId,
					ignored -> new AtomicInteger());
			if (pending.incrementAndGet() > MAX_PENDING_CLIENT_ACTIONS) {
				pending.decrementAndGet();
				// Reported on the next tick from the server thread instead of being dropped silently.
				INSTANCE.droppedInbound.computeIfAbsent(playerId, ignored -> new AtomicInteger()).incrementAndGet();
				return;
			}
			context.server().execute(() -> {
				try {
					INSTANCE.handle(payload, context.player());
				} finally {
					if (pending.decrementAndGet() == 0) {
						INSTANCE.pendingInbound.remove(playerId, pending);
					}
				}
			});
		});
		ServerLifecycleEvents.SERVER_STARTED.register(INSTANCE::onServerStarted);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
				INSTANCE.disconnect(handler.getPlayer().getUUID()));
		ServerLifecycleEvents.SERVER_STOPPING.register(INSTANCE::onServerStopping);
		ServerTickEvents.END_SERVER_TICK.register(INSTANCE::onServerTick);
	}

	/** Every command has its own node; the admin node grants all of them, operators keep access without a plugin. */
	private static java.util.function.Predicate<CommandSourceStack> command(String name) {
		return source -> Permissions.check(source, COMMAND_PERMISSION + name, PermissionLevel.ADMINS)
				|| Permissions.check(source, ADMIN_PERMISSION, PermissionLevel.ADMINS);
	}

	private void onServerStarted(MinecraftServer server) {
		this.server = server;
		this.store.start(server);
		this.containerScanCursor = 0;
		this.nextContainerScanTick = 0L;
		this.activeContainerTargets.clear();
		this.dirtyContainers.reset();
		this.diagnostics.reset();
		this.subscriptions.clear();
		this.pendingSnapshots.clear();
		this.pendingDeltas.clear();
		this.outboundPlayers.clear();
		this.outboundQueued.clear();
		this.pendingProjectRecipients.clear();
		this.pendingInbound.clear();
		this.staleResyncTicks.clear();
		this.actionWindows.clear();
		this.deferredActions.clear();
		this.droppedInbound.clear();
		this.clientProtocols.clear();
		this.schematicJobPlayers.clear();
		this.lastProgressReports.clear();
		this.containerScanDirty = true;
	}

	private void onServerStopping(MinecraftServer server) {
		this.store.stop();
		this.server = null;
		this.containerScanOrder = List.of();
		this.activeContainerTargets.clear();
		this.dirtyContainers.clear();
		this.containerScanDirty = true;
		this.subscriptions.clear();
		this.pendingSnapshots.clear();
		this.pendingDeltas.clear();
		this.outboundPlayers.clear();
		this.outboundQueued.clear();
		this.pendingProjectRecipients.clear();
		this.pendingInbound.clear();
		this.staleResyncTicks.clear();
		this.actionWindows.clear();
		this.deferredActions.clear();
		this.droppedInbound.clear();
		this.clientProtocols.clear();
		this.schematicJobPlayers.clear();
		this.lastProgressReports.clear();
	}

	private void handle(ServerboundSharePayload payload, ServerPlayer player) {
		ShareProtocol.ServerboundAction action = payload.action();
		// HELLO keeps its wire format in every version, so a mismatched client still learns which
		// version the server runs and can show a precise "update your mod" message.
		if (action == ShareProtocol.ServerboundAction.HELLO) {
			this.clientProtocols.put(player.getUUID(), payload.protocolVersion());
		}
		if (action == null || (payload.protocolVersion() != ShareProtocol.VERSION
				&& action != ShareProtocol.ServerboundAction.HELLO)) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.protocol");
			return;
		}
		MinecraftServer server = this.server;
		if (server == null) return;
		if (!this.actionWindows.computeIfAbsent(player.getUUID(), ignored -> new ActionWindow())
				.allow(server.getTickCount())) {
			ArrayDeque<ServerboundSharePayload> deferred = this.deferredActions.computeIfAbsent(
					player.getUUID(), ignored -> new ArrayDeque<>());
			if (deferred.size() < MAX_PENDING_CLIENT_ACTIONS) {
				deferred.addLast(payload);
			} else {
				this.sendError(player, payload.requestId(), "logisticmatica.share.error.rate_limited");
			}
			return;
		}
		this.dispatch(action, payload, player);
	}

	private void dispatch(ShareProtocol.ServerboundAction action, ServerboundSharePayload payload,
			ServerPlayer player) {
		try {
			switch (action) {
				case HELLO -> this.handleHello(player, payload);
				case LIST_PROJECTS -> this.sendProjects(player, payload.requestId());
				case CREATE_PROJECT -> this.handleCreate(player, payload);
				case DOWNLOAD_PROJECT -> this.handleDownload(player, payload);
				case UPDATE_TRANSFORM -> this.handleTransform(player, payload);
				case UPDATE_SCHEMATIC -> this.handleSchematicUpdate(player, payload);
				case UPDATE_SUBSTITUTIONS -> this.handleSubstitutions(player, payload);
				case INVITE -> this.handleInvite(player, payload);
				case RESPOND_INVITE -> this.handleInviteResponse(player, payload);
				case SET_PERMISSIONS -> this.handlePermissions(player, payload);
				case REMOVE_MEMBER -> this.handleRemoveMember(player, payload);
				case DELETE_PROJECT -> this.handleDelete(player, payload);
				case LEAVE_PROJECT -> this.handleLeave(player, payload);
				case TOGGLE_CONTAINER -> this.handleContainerToggle(player, payload);
				case REFRESH_CONTAINER -> this.handleContainerRefresh(player, payload);
				case REMOVE_CONTAINER -> this.handleContainerRemove(player, payload);
				case LIST_PLAYERS -> this.sendPlayers(player, payload.requestId());
				case SET_PUBLIC_ACCESS -> this.handlePublicAccess(player, payload);
				case REQUEST_ACCESS -> this.handleAccessRequest(player, payload);
				case RESPOND_ACCESS -> this.handleAccessResponse(player, payload);
				case SUBSCRIBE_PROJECT -> this.handleSubscribe(player, payload);
				case UNSUBSCRIBE_PROJECT -> this.handleUnsubscribe(player, payload);
				case SET_PROJECT_STATUS -> this.handleProjectStatus(player, payload);
				case GET_ACTIVITY -> this.handleActivityRequest(player, payload);
				case SET_ASSIGNMENT -> this.handleAssignment(player, payload);
				case REMOVE_ASSIGNMENT -> this.handleAssignmentRemoval(player, payload);
				case REPORT_PROGRESS -> this.handleProgress(player, payload);
				case MARK_AREA -> this.handleMarkArea(player, payload);
			}
		} catch (IOException | IllegalArgumentException e) {
			Logisticmatica.LOGGER.warn("[{}] Rejected sharing action {} from {}: {}",
					Logisticmatica.MOD_NAME, action, player.getName().getString(), e.getMessage());
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.invalid_request");
		}
	}

	/** Runs actions that exceeded one tick's allowance on later ticks, in their original order. */
	private void processDeferredActions(MinecraftServer server) {
		if (!this.deferredActions.isEmpty()) {
			Iterator<Map.Entry<UUID, ArrayDeque<ServerboundSharePayload>>> entries =
					this.deferredActions.entrySet().iterator();
			while (entries.hasNext()) {
				Map.Entry<UUID, ArrayDeque<ServerboundSharePayload>> entry = entries.next();
				ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
				if (player == null) {
					entries.remove();
					continue;
				}
				ActionWindow window = this.actionWindows.computeIfAbsent(entry.getKey(), ignored -> new ActionWindow());
				ArrayDeque<ServerboundSharePayload> queue = entry.getValue();
				while (!queue.isEmpty() && window.allow(server.getTickCount())) {
					ServerboundSharePayload payload = queue.pollFirst();
					ShareProtocol.ServerboundAction action = payload.action();
					if (action != null) this.dispatch(action, payload, player);
				}
				if (queue.isEmpty()) entries.remove();
			}
		}
		if (!this.droppedInbound.isEmpty()) {
			for (UUID playerId : List.copyOf(this.droppedInbound.keySet())) {
				AtomicInteger dropped = this.droppedInbound.remove(playerId);
				ServerPlayer player = server.getPlayerList().getPlayer(playerId);
				if (player != null && dropped != null && dropped.get() > 0) {
					this.sendError(player, UUID.randomUUID(), "logisticmatica.share.error.rate_limited");
				}
			}
		}
	}

	private void handleHello(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		String clientVersion = reader.readString();
		reader.requireFinished();

		byte[] body = ShareWire.encode(writer -> {
			writer.writeInt(ShareProtocol.VERSION);
			writer.writeInt(ShareProtocol.FEATURES);
			writer.writeInt(ShareProtocol.MAX_SCHEMATIC_BYTES);
			writer.writeString(Logisticmatica.MOD_VERSION);
			writer.writeUuid(this.store.serverId());
		});
		this.send(player, ClientboundSharePayload.of(ShareProtocol.ClientboundEvent.HELLO, payload.requestId(), body));
		if (payload.protocolVersion() != ShareProtocol.VERSION) {
			Logisticmatica.LOGGER.info("[{}] {} uses {} {} (protocol v{}), the server runs {} (protocol v{}); "
					+ "sharing stays disabled for that client until both versions match.", Logisticmatica.MOD_NAME,
					player.getName().getString(), Logisticmatica.MOD_NAME, clientVersion, payload.protocolVersion(),
					Logisticmatica.MOD_VERSION, ShareProtocol.VERSION);
		} else {
			Logisticmatica.LOGGER.debug("[{}] Sharing handshake with {} (client {}).",
					Logisticmatica.MOD_NAME, player.getName().getString(), clientVersion);
		}
	}

	/** Returns an error key when the player may not create another project right now. */
	@Nullable
	private String createLimitError(ServerPlayer player) {
		if (!Permissions.check(player, CREATE_PERMISSION, true) && !this.isAdministrator(player)) {
			return "logisticmatica.share.error.no_create_permission";
		}
		int serverLimit = Math.min(ShareProtocol.MAX_PROJECTS_GLOBAL, this.store.config().maxProjectsTotal());
		if (this.store.projects().size() >= serverLimit) {
			return "logisticmatica.share.error.server_project_limit";
		}
		if (this.isAdministrator(player)) return null;
		int playerLimit = Options.get(player, MAX_PROJECTS_OPTION, this.store.config().maxProjectsPerPlayer(),
				value -> {
					try {
						return Integer.parseInt(value.strip());
					} catch (NumberFormatException e) {
						return this.store.config().maxProjectsPerPlayer();
					}
				});
		long owned = this.store.projects().stream().filter(project -> project.ownerId().equals(player.getUUID())).count();
		return owned >= Math.max(0, playerLimit) ? "logisticmatica.share.error.project_limit" : null;
	}

	/** Reserves the player's single schematic job slot, or answers with a "busy" error. */
	private boolean beginSchematicJob(ServerPlayer player, UUID requestId) {
		if (this.schematicJobPlayers.contains(player.getUUID()) || !this.store.canQueueSchematicJob()) {
			this.sendError(player, requestId, "logisticmatica.share.error.busy");
			return false;
		}
		this.schematicJobPlayers.add(player.getUUID());
		return true;
	}

	/** Continues an off-thread schematic job on the server thread, if the server is still running. */
	private <T> void onServerThread(CompletableFuture<T> future, UUID playerId, Consumer<T> success,
			Consumer<Throwable> failure) {
		MinecraftServer started = this.server;
		future.whenComplete((value, error) -> {
			MinecraftServer current = this.server;
			if (current == null || current != started) return;
			current.execute(() -> {
				this.schematicJobPlayers.remove(playerId);
				if (this.server != started) return;
				if (error != null) {
					failure.accept(error instanceof CompletionException && error.getCause() != null
							? error.getCause() : error);
				} else {
					success.accept(value);
				}
			});
		});
	}

	private void handleCreate(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		String limitError = this.createLimitError(player);
		if (limitError != null) {
			this.sendError(player, payload.requestId(), limitError);
			return;
		}

		ShareWire.Reader reader = ShareWire.decode(payload.body());
		String name = cleanName(reader.readString());
		String dimension = reader.readString();
		int x = reader.readInt();
		int y = reader.readInt();
		int z = reader.readInt();
		int rotation = checkedOrdinal(reader.readInt(), Rotation.values().length, "rotation");
		int mirror = checkedOrdinal(reader.readInt(), Mirror.values().length, "mirror");
		byte[] schematic = reader.readBytes(ShareProtocol.MAX_SCHEMATIC_BYTES);
		List<SharedContainerView> localContainers = reader.readContainers();
		reader.requireFinished();
		ServerLevel level = this.requireDimension(player.level().getServer(), dimension);

		if (localContainers.size() > ShareProtocol.MAX_CONTAINERS_PER_PROJECT
				|| this.totalContainerCount() + localContainers.size() > ShareProtocol.MAX_CONTAINERS_GLOBAL) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.container_limit");
			return;
		}

		if (!this.beginSchematicJob(player, payload.requestId())) return;
		UUID playerId = player.getUUID();
		UUID requestId = payload.requestId();
		int schematicSize = schematic.length;
		this.onServerThread(this.store.storeSchematicAsync(schematic), playerId, hash -> {
			MinecraftServer server = this.server;
			ServerPlayer online = server != null ? server.getPlayerList().getPlayer(playerId) : null;
			if (online == null) return;
			String error = this.createLimitError(online);
			if (error != null) {
				this.sendError(online, requestId, error);
				return;
			}
			ServerLevel targetLevel = ServerContainerAccess.level(server, dimension);
			if (targetLevel == null) {
				this.sendError(online, requestId, "logisticmatica.share.error.invalid_request");
				return;
			}
			SharedProject project = new SharedProject(UUID.randomUUID(), playerId, online.getName().getString(),
					name, dimension, x, y, z, rotation, mirror, hash, schematicSize);
			this.importContainers(project, targetLevel, online, localContainers);
			project.addActivity(playerId, online.getName().getString(), ActivityType.CREATED, name);
			this.store.put(project);
			this.containerScanDirty = true;
			this.store.save();
			this.sendProject(online, project, requestId);
			this.sendNotice(online, requestId, "logisticmatica.share.notice.created");
		}, error -> this.rejectSchematic(playerId, requestId, error));
	}

	private void rejectSchematic(UUID playerId, UUID requestId, Throwable error) {
		Logisticmatica.LOGGER.warn("[{}] Rejected a shared schematic: {}", Logisticmatica.MOD_NAME, error.getMessage());
		MinecraftServer server = this.server;
		ServerPlayer online = server != null ? server.getPlayerList().getPlayer(playerId) : null;
		if (online != null) this.sendError(online, requestId, "logisticmatica.share.error.invalid_schematic");
	}

	/**
	 * Promotes every eligible local mark during project creation. Loaded positions are validated and
	 * snapshotted immediately; unloaded positions remain empty until the server can read their chunk.
	 */
	private void importContainers(SharedProject project, ServerLevel level, ServerPlayer player,
			List<SharedContainerView> containers) {
		int existingContainers = this.totalContainerCount();
		for (SharedContainerView imported : containers) {
			if (!project.dimension().equals(imported.dimension())
					|| player.level() != level
					|| project.containers().size() >= ShareProtocol.MAX_CONTAINERS_PER_PROJECT
					|| existingContainers + project.containers().size()
							>= ShareProtocol.MAX_CONTAINERS_GLOBAL) {
				continue;
			}

			BlockPos requested = new BlockPos(imported.x(), imported.y(), imported.z());
			boolean loaded = level.hasChunkAt(requested);
			BlockPos pos = loaded ? ServerContainerAccess.canonical(level, requested) : requested.immutable();
			SharedProject.ContainerKey key = new SharedProject.ContainerKey(project.dimension(),
					pos.getX(), pos.getY(), pos.getZ());
			if (project.containers().containsKey(key)) continue;

			boolean claimed = this.store.projects().stream()
					.anyMatch(existing -> existing.containers().containsKey(key));
			if (claimed) continue;

			Map<String, Integer> snapshot = loaded ? ServerContainerAccess.snapshot(level, pos) : Map.of();
			if (snapshot == null || snapshot.size() > ShareProtocol.MAX_ITEM_TYPES_PER_CONTAINER) {
				continue;
			}
			project.putContainer(key, snapshot, loaded ? ContainerSyncStatus.SYNCED : ContainerSyncStatus.PENDING,
					loaded ? System.currentTimeMillis() : 0L);
		}
	}


	private void handleDownload(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		reader.requireFinished();
		SharedProject project = this.requireProject(player, projectId, SharePermission.VIEW, payload.requestId());
		if (project == null) {
			return;
		}

		if (!this.beginSchematicJob(player, payload.requestId())) return;
		UUID playerId = player.getUUID();
		UUID requestId = payload.requestId();
		String hash = project.schematicHash();
		this.onServerThread(this.store.readSchematicAsync(hash), playerId, schematic -> {
			MinecraftServer server = this.server;
			ServerPlayer online = server != null ? server.getPlayerList().getPlayer(playerId) : null;
			SharedProject current = this.store.get(projectId);
			if (online == null) return;
			if (current == null || (!this.isAdministrator(online) && !current.can(playerId, SharePermission.VIEW))) {
				this.sendError(online, requestId, "logisticmatica.share.error.permissions");
				return;
			}
			if (!current.schematicHash().equals(hash)) {
				// Replaced while reading; the client follows the newer hash from its project update.
				this.sendProject(online, current, UUID.randomUUID());
				return;
			}
			byte[] body = ShareWire.encode(writer -> {
				writer.writeUuid(current.id());
				writer.writeLong(current.revision());
				writer.writeString(current.schematicHash());
				writer.writeString(current.name());
				writer.writeBytes(schematic, ShareProtocol.MAX_SCHEMATIC_BYTES);
			});
			this.send(online, ClientboundSharePayload.of(ShareProtocol.ClientboundEvent.PROJECT_DATA,
					requestId, body));
		}, error -> {
			Logisticmatica.LOGGER.error("[{}] Could not read schematic {}: {}", Logisticmatica.MOD_NAME,
					hash, error.getMessage());
			MinecraftServer server = this.server;
			ServerPlayer online = server != null ? server.getPlayerList().getPlayer(playerId) : null;
			if (online != null) this.sendError(online, requestId, "logisticmatica.share.error.download_failed");
		});
	}

	private void handleSubscribe(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		UUID projectId = readProjectId(payload.body());
		SharedProject project = this.requireProject(player, projectId, SharePermission.VIEW, payload.requestId());
		if (project == null) {
			return;
		}
		this.subscriptions.put(player.getUUID(), projectId);
		this.queueSnapshot(player, project, payload.requestId());
		this.containerScanDirty = true;
	}

	private void handleUnsubscribe(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		UUID projectId = readProjectId(payload.body());
		if (projectId.equals(this.subscriptions.get(player.getUUID()))) {
			this.subscriptions.remove(player.getUUID());
			this.cancelPlayerSync(player.getUUID());
			this.containerScanDirty = true;
		}
	}

	private void handleTransform(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		String dimension = reader.readString();
		int x = reader.readInt();
		int y = reader.readInt();
		int z = reader.readInt();
		int rotation = checkedOrdinal(reader.readInt(), Rotation.values().length, "rotation");
		int mirror = checkedOrdinal(reader.readInt(), Mirror.values().length, "mirror");
		reader.requireFinished();
		this.requireDimension(player.level().getServer(), dimension);

		// Placement moves are "latest wins": they never fail as stale, so a drag is never undone.
		SharedProject project = this.requireProject(player, projectId, SharePermission.MOVE, payload.requestId());
		if (project == null) return;
		boolean dimensionChanged = !project.dimension().equals(dimension);
		project.updateTransform(dimension, x, y, z, rotation, mirror);
		if (dimensionChanged) {
			List<SharedProject.ContainerKey> removed = project.removeContainersOutside(dimension);
			if (!removed.isEmpty()) {
				this.containerScanDirty = true;
				this.sendContainerDelta(project, List.of(), removed.stream().map(ShareServer::wireKey).toList());
				this.sendNotice(player, payload.requestId(), "logisticmatica.share.notice.containers_dropped_dimension",
						String.valueOf(removed.size()));
				this.recordActivity(project, player, ActivityType.CONTAINERS_REMOVED, String.valueOf(removed.size()));
			}
		}
		this.recordActivity(project, player, ActivityType.TRANSFORM, dimension,
				String.valueOf(x), String.valueOf(y), String.valueOf(z));
		this.changed(project, player);
	}

	private void handleSchematicUpdate(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		String expectedHash = reader.readString();
		byte[] schematic = reader.readBytes(ShareProtocol.MAX_SCHEMATIC_BYTES);
		reader.requireFinished();

		SharedProject project = this.requireProject(player, projectId, SharePermission.UPDATE_SCHEMATIC, payload.requestId());
		if (project == null || !this.checkSchematicHash(player, project, expectedHash, payload.requestId())) return;
		if (!this.beginSchematicJob(player, payload.requestId())) return;
		UUID playerId = player.getUUID();
		UUID requestId = payload.requestId();
		int size = schematic.length;
		this.onServerThread(this.store.storeSchematicAsync(schematic), playerId, hash -> {
			MinecraftServer server = this.server;
			ServerPlayer online = server != null ? server.getPlayerList().getPlayer(playerId) : null;
			if (online == null) return;
			SharedProject current = this.requireProject(online, projectId, SharePermission.UPDATE_SCHEMATIC, requestId);
			if (current == null || !this.checkSchematicHash(online, current, expectedHash, requestId)) return;
			current.updateSchematic(hash, size);
			this.recordActivity(current, online, ActivityType.SCHEMATIC, String.valueOf(size));
			this.changed(current, online);
			this.sendNotice(online, requestId, "logisticmatica.share.notice.schematic_updated");
		}, error -> this.rejectSchematic(playerId, requestId, error));
	}

	private void handleSubstitutions(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		Map<String, String> set = reader.readStringMap(ShareProtocol.MAX_SUBSTITUTIONS_PER_PROJECT);
		int removeCount = reader.readCount(ShareProtocol.MAX_SUBSTITUTIONS_PER_PROJECT);
		List<String> remove = new ArrayList<>(removeCount);
		for (int i = 0; i < removeCount; i++) remove.add(reader.readString());
		reader.requireFinished();

		SharedProject project = this.requireProject(player, projectId, SharePermission.SUBSTITUTE, payload.requestId());
		if (project == null) return;
		for (Map.Entry<String, String> entry : set.entrySet()) {
			if (entry.getKey().length() > 256 || entry.getValue().length() > 256) {
				throw new IOException("Block id is too long");
			}
		}
		// Changes arrive as a diff, so two players editing different rules never overwrite each other.
		Map<String, String> before = new HashMap<>(project.substitutions());
		if (!project.applySubstitutionChanges(set, remove)) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.substitution_limit");
			this.sendProject(player, project, UUID.randomUUID());
			return;
		}
		Map<String, String> changes = SubstitutionChanges.diff(before, project.substitutions());
		if (!changes.isEmpty()) {
			// Re-editing the same blocks right away (oak -> spruce, then oak -> birch) replaces the
			// previous entry; a different change gets its own entry, so the live message names it.
			SharedActivityEntry last = project.latestActivity();
			if (last != null && last.actorId().equals(player.getUUID())
					&& ActivityType.SUBSTITUTIONS.name().equals(last.type()) && last.arguments().size() >= 2
					&& System.currentTimeMillis() - last.timeEpochMillis() <= ACTIVITY_MERGE_WINDOW_MILLIS
					&& changes.keySet().containsAll(SubstitutionChanges.decode(last.arguments().get(1)).keySet())) {
				project.replaceLatestActivity();
			}
			// Arguments: active rules (read by older clients), the listed pairs, how many changed in total.
			this.recordActivity(project, player, ActivityType.SUBSTITUTIONS, String.valueOf(project.substitutions().size()),
					SubstitutionChanges.encode(changes), String.valueOf(changes.size()));
		}
		this.changed(project, player);
	}

	private void handleInvite(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		UUID targetId = reader.readUuid();
		reader.readString(); // client-side display name; server identity remains authoritative
		int requestedPermissions = SharePermission.sanitize(reader.readInt()) | SharePermission.VIEW.mask();
		reader.requireFinished();

		SharedProject project = this.requireProject(player, projectId, SharePermission.INVITE, payload.requestId());
		if (project == null) {
			return;
		}
		if (!Permissions.check(player, INVITE_PERMISSION, true) && !this.isAdministrator(player)) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.no_invite_permission");
			return;
		}
		ServerPlayer target = player.level().getServer().getPlayerList().getPlayer(targetId);
		if (target == null) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.player_offline");
			return;
		}
		if (target.getUUID().equals(project.ownerId())) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.owner_member");
			return;
		}

		if (!project.members().containsKey(target.getUUID())
				&& project.members().size() >= ShareProtocol.MAX_MEMBERS_PER_PROJECT) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.member_limit");
			return;
		}
		SharedProject.Member existingMember = project.members().get(target.getUUID());
		if (existingMember != null && this.isProtectedFrom(player, project, existingMember.permissions())) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.manager_protected");
			return;
		}
		project.invite(target.getUUID(), target.getName().getString(),
				requestedPermissions & this.grantable(player, project));
		this.recordActivity(project, player, ActivityType.MEMBER_INVITED, target.getName().getString());
		this.changed(project, player);
		this.sendNotice(target, UUID.randomUUID(), "logisticmatica.share.notice.invited",
				player.getName().getString(), project.name());
	}

	/** Capabilities the actor may hand out: everything for owners and admins, otherwise their own minus owner-only. */
	private int grantable(ServerPlayer actor, SharedProject project) {
		if (this.isAdministrator(actor) || project.ownerId().equals(actor.getUUID())) return SharePermission.ALL;
		return project.permissionsFor(actor.getUUID()) & ~SharePermission.OWNER_ONLY_GRANTS;
	}

	/** Managers (and members with other owner-only rights) can only be changed by the owner or an admin. */
	private boolean isProtectedFrom(ServerPlayer actor, SharedProject project, int targetPermissions) {
		if (this.isAdministrator(actor) || project.ownerId().equals(actor.getUUID())) return false;
		return (targetPermissions & SharePermission.OWNER_ONLY_GRANTS) != 0;
	}

	private void handleInviteResponse(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		boolean accepted = reader.readBoolean();
		reader.requireFinished();
		SharedProject project = this.store.get(projectId);
		SharedProject.Member invitation = project != null ? project.members().get(player.getUUID()) : null;
		if (project == null || invitation == null || invitation.accepted() || invitation.accessRequested()) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.no_invite");
			return;
		}
		project.respondToInvite(player.getUUID(), accepted);
		this.recordActivity(project, player, accepted ? ActivityType.MEMBER_JOINED : ActivityType.MEMBER_DECLINED);
		this.changed(project, player);
	}

	private void handlePublicAccess(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		ShareAccess access = ShareAccess.byId(reader.readInt());
		reader.requireFinished();

		SharedProject project = this.requireProject(player, projectId,
				SharePermission.MANAGE_PERMISSIONS, payload.requestId());
		if (project == null) return;
		if (access.grantsPublicPermissions() && !Permissions.check(player, PUBLIC_PERMISSION, true)
				&& !this.isAdministrator(player)) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.no_public_permission");
			return;
		}
		if (project.publicAccess() == access) return;
		project.setPublicAccess(access);
		this.recordActivity(project, player, ActivityType.PUBLIC_ACCESS, access.name());
		this.changed(project, player);
		this.containerScanDirty = true;
		if (access == ShareAccess.HIDDEN) this.hideFromUnlistedPlayers(project);
		this.sendNotice(player, payload.requestId(), "logisticmatica.share.notice.public_access_updated");
	}

	/** Removes a newly hidden project from the lists of everyone who is not involved in it. */
	private void hideFromUnlistedPlayers(SharedProject project) {
		MinecraftServer server = this.server;
		if (server == null) return;
		for (ServerPlayer online : server.getPlayerList().getPlayers()) {
			if (!project.listedFor(online.getUUID()) && !this.isAdministrator(online)) {
				if (project.id().equals(this.subscriptions.get(online.getUUID()))) {
					this.subscriptions.remove(online.getUUID());
					this.cancelPlayerSync(online.getUUID());
				}
				this.sendRemoved(online, project.id());
			}
		}
	}

	private void handleProjectStatus(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		ProjectStatus status = ProjectStatus.byId(reader.readInt());
		reader.requireFinished();

		SharedProject project = this.requireProject(player, projectId,
				SharePermission.UPDATE_STATUS, payload.requestId());
		if (project == null || project.status() == status) return;
		project.setStatus(status);
		this.recordActivity(project, player, ActivityType.STATUS, status.name());
		this.changed(project, player);
		this.sendNotice(player, payload.requestId(), "logisticmatica.share.notice.status_updated");
	}

	private void handleAccessRequest(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		int requestedPermissions = (SharePermission.sanitize(reader.readInt()) & SharePermission.MANAGER)
				| SharePermission.VIEW.mask();
		reader.requireFinished();
		SharedProject project = this.store.get(projectId);
		if (project == null || (!project.listedFor(player.getUUID()) && !this.isAdministrator(player))) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.permissions");
			return;
		}
		if (!Permissions.check(player, REQUEST_PERMISSION, true) && !this.isAdministrator(player)) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.no_request_permission");
			return;
		}
		if (project.ownerId().equals(player.getUUID()) || project.acceptedBy(player.getUUID())) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.already_has_access");
			return;
		}
		SharedProject.Member existing = project.members().get(player.getUUID());
		if (existing != null && !existing.accessRequested()) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.pending_invite");
			return;
		}
		if (existing == null && project.members().size() >= ShareProtocol.MAX_MEMBERS_PER_PROJECT) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.member_limit");
			return;
		}
		project.requestAccess(player.getUUID(), player.getName().getString(), requestedPermissions);
		this.recordActivity(project, player, ActivityType.ACCESS_REQUESTED);
		this.changed(project, player);
		this.sendNotice(player, payload.requestId(), "logisticmatica.share.notice.access_requested");
		MinecraftServer server = this.server;
		if (server == null) return;
		// Everyone who can answer the request hears about it, not only the owner.
		for (ServerPlayer online : server.getPlayerList().getPlayers()) {
			if (online == player) continue;
			if (project.ownerId().equals(online.getUUID())
					|| (project.acceptedBy(online.getUUID())
							&& project.can(online.getUUID(), SharePermission.MANAGE_PERMISSIONS))) {
				this.sendNotice(online, UUID.randomUUID(), "logisticmatica.share.notice.access_request_received",
						player.getName().getString(), project.name());
			}
		}
	}

	private void handleAccessResponse(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		UUID targetId = reader.readUuid();
		boolean accepted = reader.readBoolean();
		int requestedPermissions = SharePermission.sanitize(reader.readInt()) | SharePermission.VIEW.mask();
		reader.requireFinished();

		SharedProject project = this.requireProject(player, projectId,
				SharePermission.MANAGE_PERMISSIONS, payload.requestId());
		if (project == null) return;
		SharedProject.Member requester = project.members().get(targetId);
		String requesterName = requester != null ? requester.playerName() : "?";
		if (!project.respondToAccessRequest(targetId, accepted, requestedPermissions & this.grantable(player, project))) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.no_access_request");
			return;
		}
		this.recordActivity(project, player, accepted ? ActivityType.ACCESS_APPROVED : ActivityType.ACCESS_DECLINED,
				requesterName);
		this.changed(project, player);
		this.pendingProjectRecipients.computeIfAbsent(project.id(), ignored -> new LinkedHashSet<>()).add(targetId);
		MinecraftServer server = this.server;
		ServerPlayer target = server != null ? server.getPlayerList().getPlayer(targetId) : null;
		if (target != null) this.sendNotice(target, UUID.randomUUID(), accepted
				? "logisticmatica.share.notice.access_approved"
				: "logisticmatica.share.notice.access_declined", project.name());
	}

	private void handlePermissions(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		UUID targetId = reader.readUuid();
		int requestedPermissions = SharePermission.sanitize(reader.readInt()) | SharePermission.VIEW.mask();
		reader.requireFinished();

		SharedProject project = this.requireProject(player, projectId, SharePermission.MANAGE_PERMISSIONS, payload.requestId());
		if (project == null || targetId.equals(project.ownerId()) || !project.members().containsKey(targetId)) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.permissions");
			return;
		}
		SharedProject.Member target = project.members().get(targetId);
		if (this.isProtectedFrom(player, project, target.permissions())) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.manager_protected");
			return;
		}
		project.setPermissions(targetId, requestedPermissions & this.grantable(player, project));
		this.recordActivity(project, player, ActivityType.PERMISSIONS, target.playerName());
		this.changed(project, player);
		this.pendingProjectRecipients.computeIfAbsent(project.id(), ignored -> new LinkedHashSet<>()).add(targetId);
		this.containerScanDirty = true;
	}

	private void handleRemoveMember(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		UUID targetId = reader.readUuid();
		reader.requireFinished();
		SharedProject project = this.requireProject(player, projectId,
				SharePermission.MANAGE_PERMISSIONS, payload.requestId());
		SharedProject.Member target = project != null ? project.members().get(targetId) : null;
		if (project == null || target == null || targetId.equals(project.ownerId())) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.permissions");
			return;
		}
		if (this.isProtectedFrom(player, project, target.permissions())) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.manager_protected");
			return;
		}
		project.removeMember(targetId);
		this.recordActivity(project, player, ActivityType.MEMBER_REMOVED, target.playerName());
		this.changed(project, player);
		this.pendingProjectRecipients.computeIfAbsent(project.id(), ignored -> new LinkedHashSet<>()).add(targetId);
		if (!project.listedFor(targetId)) {
			MinecraftServer server = this.server;
			ServerPlayer removed = server != null ? server.getPlayerList().getPlayer(targetId) : null;
			if (removed != null) this.sendRemoved(removed, project.id());
		}
		this.containerScanDirty = true;
	}


	private void handleDelete(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		UUID projectId = readProjectId(payload.body());
		SharedProject project = this.requireProject(player, projectId, SharePermission.DELETE, payload.requestId());
		if (project == null) {
			return;
		}
		Set<UUID> recipients = new LinkedHashSet<>();
		recipients.add(player.getUUID());
		this.subscriptions.forEach((playerId, subscribedProject) -> {
			if (projectId.equals(subscribedProject)) recipients.add(playerId);
		});
		this.store.remove(projectId);
		this.containerScanDirty = true;
		this.subscriptions.entrySet().removeIf(entry -> projectId.equals(entry.getValue()));
		this.pendingSnapshots.entrySet().removeIf(entry -> projectId.equals(entry.getValue().projectId));
		this.pendingDeltas.entrySet().removeIf(entry -> projectId.equals(entry.getValue().projectId));
		this.pendingProjectRecipients.remove(projectId);
		this.store.save();
		MinecraftServer server = this.server;
		if (server != null) {
			for (UUID recipient : recipients) {
				ServerPlayer online = server.getPlayerList().getPlayer(recipient);
				if (online != null) this.sendRemoved(online, projectId);
			}
		}
	}

	private void handleLeave(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		UUID projectId = readProjectId(payload.body());
		SharedProject project = this.store.get(projectId);
		if (project == null || project.ownerId().equals(player.getUUID()) || !project.removeMember(player.getUUID())) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.cannot_leave");
			return;
		}
		this.recordActivity(project, player, ActivityType.MEMBER_LEFT);
		this.changed(project, player);
		if (!project.listedFor(player.getUUID())) this.sendRemoved(player, project.id());
		this.containerScanDirty = true;
	}

	private void handleContainerToggle(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		String dimension = reader.readString();
		BlockPos requestedPos = new BlockPos(reader.readInt(), reader.readInt(), reader.readInt());
		reader.requireFinished();

		SharedProject project = this.requireProject(player, projectId, SharePermission.MANAGE_CONTAINERS, payload.requestId());
		if (project == null) {
			return;
		}
		ServerLevel level = this.requireDimension(player.level().getServer(), dimension);
		if (!project.dimension().equals(dimension)) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.container_dimension");
			return;
		}
		if (player.level() != level || player.distanceToSqr(requestedPos.getX() + 0.5,
				requestedPos.getY() + 0.5, requestedPos.getZ() + 0.5) > CONTAINER_BIND_DISTANCE_SQ) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.container_range");
			return;
		}

		BlockPos pos = ServerContainerAccess.canonical(level, requestedPos);
		SharedProject.ContainerKey key = new SharedProject.ContainerKey(dimension, pos.getX(), pos.getY(), pos.getZ());
		boolean nowMarked;
		if (project.containers().containsKey(key)) {
			project.removeContainer(key);
			nowMarked = false;
		} else {
			if (project.containers().size() >= ShareProtocol.MAX_CONTAINERS_PER_PROJECT
					|| this.totalContainerCount() >= ShareProtocol.MAX_CONTAINERS_GLOBAL) {
				this.sendError(player, payload.requestId(), "logisticmatica.share.error.container_limit");
				return;
			}
			// A container bound to another project moves over (U6) when the player may manage that
			// project's containers too; otherwise the binding is protected.
			SharedProject previous = null;
			for (SharedProject other : this.store.projects()) {
				if (other != project && other.containers().containsKey(key)) {
					previous = other;
					break;
				}
			}
			if (previous != null && !previous.can(player.getUUID(), SharePermission.MANAGE_CONTAINERS)
					&& !this.isAdministrator(player)) {
				this.sendError(player, payload.requestId(), "logisticmatica.share.error.container_bound");
				return;
			}
			Map<String, Integer> snapshot = ServerContainerAccess.snapshot(level, pos);
			if (snapshot == null) {
				this.sendError(player, payload.requestId(), "logisticmatica.share.error.not_container");
				return;
			}
			if (snapshot.size() > ShareProtocol.MAX_ITEM_TYPES_PER_CONTAINER) {
				this.sendError(player, payload.requestId(), "logisticmatica.share.error.container_item_types");
				return;
			}
			if (previous != null) {
				previous.removeContainer(key);
				this.recordActivity(previous, player, ActivityType.CONTAINER_UNMARKED,
						String.valueOf(pos.getX()), String.valueOf(pos.getY()), String.valueOf(pos.getZ()));
				this.changed(previous, player);
				this.sendContainerDelta(previous, List.of(), List.of(wireKey(key)));
				this.sendNotice(player, payload.requestId(), "logisticmatica.share.notice.container_moved",
						previous.name());
			}
			project.putContainer(key, snapshot);
			nowMarked = true;
		}
		this.recordActivity(project, player, nowMarked ? ActivityType.CONTAINER_MARKED : ActivityType.CONTAINER_UNMARKED,
				String.valueOf(pos.getX()), String.valueOf(pos.getY()), String.valueOf(pos.getZ()));
		this.changed(project, player);
		this.containerScanDirty = true;
		if (nowMarked) {
			this.sendContainerDelta(project, List.of(project.containerView(key)), List.of());
		} else {
			this.sendContainerDelta(project, List.of(), List.of(wireKey(key)));
		}
		this.sendNotice(player, payload.requestId(),
				nowMarked ? "logisticmatica.message.mark.marked" : "logisticmatica.message.mark.unmarked");
	}

	/**
	 * Deterministically removes an existing mark by its authoritative key. Unlike the look-at
	 * toggle, this recovery action deliberately has no distance or loaded-chunk requirement.
	 */
	private void handleContainerRemove(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		String dimension = reader.readString();
		SharedProject.ContainerKey key = new SharedProject.ContainerKey(dimension,
				reader.readInt(), reader.readInt(), reader.readInt());
		reader.requireFinished();

		SharedProject project = this.requireProject(
				player, projectId, SharePermission.MANAGE_CONTAINERS, payload.requestId());
		if (project == null) return;
		// Deliberately not restricted to the project dimension: this is how stray marks get cleaned up.
		if (!project.removeContainer(key)) {
			this.sendNotice(player, payload.requestId(),
					"logisticmatica.share.notice.container_already_removed");
			return;
		}
		this.recordActivity(project, player, ActivityType.CONTAINER_UNMARKED,
				String.valueOf(key.x()), String.valueOf(key.y()), String.valueOf(key.z()));
		this.changed(project, player);
		this.containerScanDirty = true;
		this.sendContainerDelta(project, List.of(), List.of(wireKey(key)));
		this.sendNotice(player, payload.requestId(), "logisticmatica.message.mark.unmarked");
	}
	private void handleContainerRefresh(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		String dimension = reader.readString();
		SharedProject.ContainerKey key = new SharedProject.ContainerKey(dimension,
				reader.readInt(), reader.readInt(), reader.readInt());
		reader.requireFinished();
		SharedProject project = this.requireProject(player, projectId, SharePermission.MANAGE_CONTAINERS, payload.requestId());
		if (project == null || !project.containers().containsKey(key)) {
			return;
		}
		long started = System.nanoTime();
		ContainerScanBatch batch = new ContainerScanBatch();
		this.scanContainer(player.level().getServer(), new ContainerScanTarget(project, key), batch);
		this.finishContainerScans(batch);
		int changed = batch.changed.values().stream().mapToInt(List::size).sum();
		int removed = batch.removed.values().stream().mapToInt(List::size).sum();
		this.diagnostics.recordScanWork(1, 0, changed, removed, System.nanoTime() - started);
		this.pendingProjectRecipients.computeIfAbsent(project.id(), ignored -> new LinkedHashSet<>())
				.add(player.getUUID());
	}

	private void handleActivityRequest(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		UUID projectId = readProjectId(payload.body());
		SharedProject project = this.requireProject(player, projectId, SharePermission.VIEW, payload.requestId());
		if (project == null) return;
		this.send(player, ClientboundSharePayload.of(ShareProtocol.ClientboundEvent.ACTIVITY, payload.requestId(),
				ShareWire.encodeActivityLog(project.activityLog())));
	}

	private void handleAssignment(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		UUID assignmentId = reader.readUuid();
		String itemId = reader.readString();
		int amount = reader.readInt();
		UUID assigneeId = reader.readUuid();
		reader.requireFinished();

		SharedProject project = this.requireProject(player, projectId, SharePermission.MANAGE_ASSIGNMENTS,
				payload.requestId());
		if (project == null) return;
		Identifier item = Identifier.tryParse(itemId);
		if (item == null || !BuiltInRegistries.ITEM.containsKey(item) || amount < 1 || amount > MAX_ASSIGNMENT_AMOUNT) {
			throw new IOException("Invalid assignment item or amount");
		}
		String assigneeName;
		if (project.ownerId().equals(assigneeId)) {
			assigneeName = project.ownerName();
		} else {
			SharedProject.Member member = project.members().get(assigneeId);
			if (member == null || !member.accepted()) {
				this.sendError(player, payload.requestId(), "logisticmatica.share.error.assignee_not_member");
				return;
			}
			assigneeName = member.playerName();
		}
		boolean existing = project.assignment(assignmentId) != null;
		UUID id = existing ? assignmentId : UUID.randomUUID();
		if (!project.putAssignment(id, item.toString(), amount, assigneeId, assigneeName,
				player.getName().getString(), System.currentTimeMillis())) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.assignment_limit");
			return;
		}
		this.recordActivity(project, player, existing ? ActivityType.ASSIGNMENT_UPDATED : ActivityType.ASSIGNMENT_CREATED,
				assigneeName, item.toString(), String.valueOf(amount));
		this.changed(project, player);
	}

	private void handleAssignmentRemoval(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		UUID assignmentId = reader.readUuid();
		reader.requireFinished();
		SharedProject project = this.requireProject(player, projectId, SharePermission.MANAGE_ASSIGNMENTS,
				payload.requestId());
		if (project == null) return;
		if (assignmentId.getMostSignificantBits() == 0L && assignmentId.getLeastSignificantBits() == 0L) {
			// The nil id means "clear every finished assignment".
			if (project.removeCompletedAssignments() > 0) this.changed(project, player);
			return;
		}
		SharedAssignmentView removed = project.assignment(assignmentId);
		if (removed == null || !project.removeAssignment(assignmentId)) return;
		this.recordActivity(project, player, ActivityType.ASSIGNMENT_REMOVED, removed.assigneeName(), removed.itemId(),
				String.valueOf(removed.amount()));
		this.changed(project, player);
	}

	private void handleProgress(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		int built = reader.readInt();
		int collected = reader.readInt();
		reader.requireFinished();
		SharedProject project = this.store.get(projectId);
		if (project == null || (!this.isAdministrator(player) && !project.can(player.getUUID(), SharePermission.VIEW))) {
			return;
		}
		// Throttled per player, not per project: two members report on the same 10-second rhythm, and a
		// per-project limit silently dropped the second report, which that client never sends again.
		long now = System.currentTimeMillis();
		long last = this.lastProgressReports.getOrDefault(player.getUUID(), 0L);
		if (now - last < PROGRESS_REPORT_INTERVAL_MILLIS / 2) return;
		this.lastProgressReports.put(player.getUUID(), now);
		long revision = project.revision();
		project.setProgress(built, collected, now);
		this.store.save();
		if (project.revision() != revision) {
			this.pendingProjectRecipients.computeIfAbsent(project.id(), ignored -> new LinkedHashSet<>());
		}
	}

	/** Marks many containers at once (for example everything inside a Litematica area selection). */
	private void handleMarkArea(ServerPlayer player, ServerboundSharePayload payload) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(payload.body());
		UUID projectId = reader.readUuid();
		String dimension = reader.readString();
		int count = reader.readCount(ShareProtocol.MAX_BULK_MARK_POSITIONS);
		List<BlockPos> positions = new ArrayList<>(count);
		for (int i = 0; i < count; i++) positions.add(new BlockPos(reader.readInt(), reader.readInt(), reader.readInt()));
		reader.requireFinished();

		SharedProject project = this.requireProject(player, projectId, SharePermission.MANAGE_CONTAINERS,
				payload.requestId());
		if (project == null) return;
		ServerLevel level = this.requireDimension(player.level().getServer(), dimension);
		if (!project.dimension().equals(dimension) || player.level() != level) {
			this.sendError(player, payload.requestId(), "logisticmatica.share.error.container_dimension");
			return;
		}
		double maxDistanceSq = (double) BULK_MARK_RANGE * BULK_MARK_RANGE;
		Set<SharedProject.ContainerKey> claimedElsewhere = new HashSet<>();
		for (SharedProject other : this.store.projects()) {
			if (other != project) claimedElsewhere.addAll(other.containers().keySet());
		}
		int total = this.totalContainerCount();
		List<SharedContainerView> added = new ArrayList<>();
		int skipped = 0;
		for (BlockPos requested : positions) {
			if (player.distanceToSqr(requested.getX() + 0.5, requested.getY() + 0.5, requested.getZ() + 0.5) > maxDistanceSq
					|| !level.hasChunkAt(requested)) {
				skipped++;
				continue;
			}
			BlockPos pos = ServerContainerAccess.canonical(level, requested);
			SharedProject.ContainerKey key = new SharedProject.ContainerKey(dimension, pos.getX(), pos.getY(), pos.getZ());
			if (project.containers().containsKey(key)) continue;
			if (claimedElsewhere.contains(key)
					|| project.containers().size() >= ShareProtocol.MAX_CONTAINERS_PER_PROJECT
					|| total >= ShareProtocol.MAX_CONTAINERS_GLOBAL) {
				skipped++;
				continue;
			}
			Map<String, Integer> snapshot = ServerContainerAccess.snapshot(level, pos);
			if (snapshot == null || snapshot.size() > ShareProtocol.MAX_ITEM_TYPES_PER_CONTAINER) {
				skipped++;
				continue;
			}
			project.putContainer(key, snapshot);
			total++;
			SharedContainerView view = project.containerView(key);
			if (view != null) added.add(view);
		}
		if (!added.isEmpty()) {
			this.recordActivity(project, player, ActivityType.CONTAINERS_MARKED, String.valueOf(added.size()));
			this.changed(project, player);
			this.containerScanDirty = true;
			for (int from = 0; from < added.size(); from += ShareProtocol.MAX_CONTAINER_CHANGES_PER_PACKET) {
				this.sendContainerDelta(project, added.subList(from,
						Math.min(added.size(), from + ShareProtocol.MAX_CONTAINER_CHANGES_PER_PACKET)), List.of());
			}
		}
		this.sendNotice(player, payload.requestId(), "logisticmatica.share.notice.containers_marked",
				String.valueOf(added.size()), String.valueOf(skipped));
	}

	// ------------------------------------------------------------------ activity

	/**
	 * Appends one attributed activity line and tells everyone involved (except the actor) about it.
	 * Repeated edits of the same kind by the same player within a minute replace the previous line, so
	 * dragging a placement or clicking through rules does not flood the log.
	 */
	private void recordActivity(SharedProject project, ServerPlayer actor, ActivityType type, String... arguments) {
		// Block swaps decide themselves (see handleSubstitutions): only edits of the same blocks merge.
		boolean mergeable = type == ActivityType.TRANSFORM
				|| type == ActivityType.STATUS || type == ActivityType.PUBLIC_ACCESS;
		SharedActivityEntry last = project.latestActivity();
		if (mergeable && last != null && last.actorId().equals(actor.getUUID()) && type.name().equals(last.type())
				&& System.currentTimeMillis() - last.timeEpochMillis() <= ACTIVITY_MERGE_WINDOW_MILLIS) {
			project.replaceLatestActivity();
		}
		SharedActivityEntry entry = project.addActivity(actor.getUUID(), actor.getName().getString(), type, arguments);
		this.broadcastActivity(project, entry, actor.getUUID());
	}

	private void broadcastActivity(SharedProject project, SharedActivityEntry entry, @Nullable UUID except) {
		MinecraftServer server = this.server;
		if (server == null) return;
		byte[] body = ShareWire.encodeActivityEvent(project.id(), project.name(), entry);
		for (ServerPlayer online : server.getPlayerList().getPlayers()) {
			UUID playerId = online.getUUID();
			if (playerId.equals(except)) continue;
			boolean involved = project.ownerId().equals(playerId) || project.acceptedBy(playerId)
					|| project.id().equals(this.subscriptions.get(playerId));
			if (!involved || (!project.can(playerId, SharePermission.VIEW) && !this.isAdministrator(online))) continue;
			this.send(online, ClientboundSharePayload.of(ShareProtocol.ClientboundEvent.ACTIVITY_EVENT,
					UUID.randomUUID(), body));
		}
	}

	/** Credits a detected inventory change to the player who has that container open, if any. */
	private void attributeInventoryChange(ServerLevel level, SharedProject project, SharedProject.ContainerKey key,
			Map<String, Integer> previous, Map<String, Integer> current) {
		Map<String, Integer> delta = ServerContainerAccess.difference(previous, current);
		if (delta.isEmpty()) return;
		ServerPlayer actor = ServerContainerAccess.findInteractingPlayer(level, new BlockPos(key.x(), key.y(), key.z()));
		if (actor == null) return;
		long now = System.currentTimeMillis();
		String actorName = actor.getName().getString();
		long revision = project.revision();
		List<SharedAssignmentView> completed = project.recordInventoryChange(actor.getUUID(), actorName, delta, now);
		this.broadcastActivity(project, new SharedActivityEntry(now, actor.getUUID(), actorName,
				ActivityType.INVENTORY.name(), List.of(), SharedProject.boundedItems(delta)), actor.getUUID());
		for (SharedAssignmentView assignment : completed) {
			SharedActivityEntry entry = project.addActivity(actor.getUUID(), actorName, ActivityType.ASSIGNMENT_COMPLETED,
					actorName, assignment.itemId(), String.valueOf(assignment.amount()));
			this.broadcastActivity(project, entry, null);
		}
		if (project.revision() != revision) {
			this.pendingProjectRecipients.computeIfAbsent(project.id(), ignored -> new LinkedHashSet<>())
					.add(actor.getUUID());
		}
	}

	private void onServerTick(MinecraftServer server) {
		long tick = server.getTickCount();
		this.processDeferredActions(server);
		this.store.tick(tick);
		this.flushProjectUpdates(server);
		this.flushOutboundSync(server);
		if (this.containerScanDirty) this.rebuildContainerScanOrder(server);

		long started = System.nanoTime();
		long deadline = started + CONTAINER_SCAN_BUDGET_NANOS;
		ContainerScanBatch batch = new ContainerScanBatch();

		for (int index = 0; index < DIRTY_CONTAINER_SCANS_PER_TICK; index++) {
			if (index > 0 && System.nanoTime() >= deadline) break;
			ContainerScanTarget target = this.dirtyContainers.poll();
			if (target == null) break;
			ServerLevel level = ServerContainerAccess.level(server, target.key().dimension());
			Long2ObjectOpenHashMap<ContainerScanTarget> targets = level != null
					? this.activeContainerTargets.get(level) : null;
			if (targets == null || !target.equals(targets.get(BlockPos.asLong(
					target.key().x(), target.key().y(), target.key().z())))) continue;
			this.scanContainer(server, target, batch);
			batch.dirtyScans++;
		}

		if (tick >= this.nextContainerScanTick && System.nanoTime() < deadline) {
			this.nextContainerScanTick = tick + CONTAINER_SCAN_INTERVAL_TICKS;
			int total = this.containerScanOrder.size();
			if (total == 0) {
				this.containerScanCursor = 0;
			} else {
				int start = Math.floorMod(this.containerScanCursor, total);
				int budget = Math.min(CONTAINER_SCANS_PER_PASS, total);
				int scanned = 0;
				for (int offset = 0; offset < budget; offset++) {
					if (offset > 0 && System.nanoTime() >= deadline) break;
					ContainerScanTarget target = this.containerScanOrder.get((start + offset) % total);
					this.scanContainer(server, target, batch);
					scanned++;
					batch.fallbackScans++;
				}
				if (scanned > 0) this.containerScanCursor = (start + scanned) % total;
			}
		}

		this.finishContainerScans(batch);
		int changed = batch.changed.values().stream().mapToInt(List::size).sum();
		int removed = batch.removed.values().stream().mapToInt(List::size).sum();
		this.diagnostics.recordScanWork(batch.dirtyScans, batch.fallbackScans, changed, removed,
				System.nanoTime() - started);
	}

	private void scanContainer(MinecraftServer server, ContainerScanTarget target, ContainerScanBatch batch) {
		SharedProject project = target.project();
		SharedProject.ContainerKey key = target.key();
		SharedProject.ContainerState previous = project.containers().get(key);
		if (previous == null) return;

		ServerLevel level = ServerContainerAccess.level(server, key.dimension());
		ServerContainerAccess.ReadResult result = level != null
				? ServerContainerAccess.read(level, new BlockPos(key.x(), key.y(), key.z()))
				: new ServerContainerAccess.ReadResult(ServerContainerAccess.ReadStatus.UNLOADED, Map.of());
		long now = System.currentTimeMillis();

		if (result.status() == ServerContainerAccess.ReadStatus.NOT_CONTAINER
				&& previous.status() == ContainerSyncStatus.MISSING
				&& now - previous.lastUpdatedEpochMillis() >= MISSING_CONTAINER_GRACE_MILLIS) {
			if (project.removeContainer(key)) {
				batch.removed.computeIfAbsent(project, ignored -> new ArrayList<>()).add(key);
				this.pendingProjectRecipients.computeIfAbsent(project.id(), ignored -> new LinkedHashSet<>());
				this.containerScanDirty = true;
			}
			return;
		}

		ContainerSyncStatus status;
		Map<String, Integer> items;
		switch (result.status()) {
			case AVAILABLE -> {
				if (result.items().size() > ShareProtocol.MAX_ITEM_TYPES_PER_CONTAINER) {
					status = ContainerSyncStatus.TOO_COMPLEX;
					items = previous.items();
				} else {
					status = ContainerSyncStatus.SYNCED;
					items = result.items();
					boolean knownBaseline = previous.status() == ContainerSyncStatus.SYNCED
							|| previous.status() == ContainerSyncStatus.UNLOADED;
					if (knownBaseline && level != null && !previous.items().equals(items)) {
						this.attributeInventoryChange(level, project, key, previous.items(), items);
					}
				}
			}
			case UNLOADED -> {
				status = ContainerSyncStatus.UNLOADED;
				items = previous.items();
			}
			case TOO_COMPLEX -> {
				status = ContainerSyncStatus.TOO_COMPLEX;
				items = previous.items();
			}
			case NOT_CONTAINER -> {
				status = ContainerSyncStatus.MISSING;
				items = Map.of();
			}
			default -> throw new IllegalStateException("Unhandled container read status");
		}
		if (project.refreshContainer(key, items, status, now)) {
			batch.changed.computeIfAbsent(project, ignored -> new ArrayList<>()).add(key);
		}
	}

	private void finishContainerScans(ContainerScanBatch batch) {
		if (batch.changed.isEmpty() && batch.removed.isEmpty()) return;
		Set<SharedProject> affected = new LinkedHashSet<>();
		affected.addAll(batch.changed.keySet());
		affected.addAll(batch.removed.keySet());
		for (SharedProject project : affected) {
			if (!batch.removed.containsKey(project)) project.commitContainerRefresh();
		}
		this.store.save();
		for (SharedProject project : affected) {
			List<SharedProject.ContainerKey> changedKeys = batch.changed.getOrDefault(project, List.of());
			List<SharedProject.ContainerKey> removedKeys = batch.removed.getOrDefault(project, List.of());
			this.sendContainerDelta(project,
					changedKeys.stream().map(project::containerView).filter(java.util.Objects::nonNull).toList(),
					removedKeys.stream().map(ShareServer::wireKey).toList());
		}
	}

	private void rebuildContainerScanOrder(MinecraftServer server) {
		Set<UUID> activeProjects = new HashSet<>();
		Iterator<Map.Entry<UUID, UUID>> subscriptions = this.subscriptions.entrySet().iterator();
		while (subscriptions.hasNext()) {
			Map.Entry<UUID, UUID> entry = subscriptions.next();
			ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
			SharedProject project = this.store.get(entry.getValue());
			if (player == null || project == null
					|| (!this.isAdministrator(player) && !project.can(player.getUUID(), SharePermission.VIEW))) {
				subscriptions.remove();
				this.cancelPlayerSync(entry.getKey());
				continue;
			}
			activeProjects.add(entry.getValue());
		}
		for (PendingSnapshot snapshot : this.pendingSnapshots.values()) {
			activeProjects.remove(snapshot.projectId);
		}

		List<ContainerScanTarget> order = new ArrayList<>();
		this.activeContainerTargets.clear();
		for (SharedProject project : this.store.projects()) {
			if (!activeProjects.contains(project.id())) continue;
			for (SharedProject.ContainerKey key : project.containers().keySet()) {
				ContainerScanTarget target = new ContainerScanTarget(project, key);
				order.add(target);
				ServerLevel level = ServerContainerAccess.level(server, key.dimension());
				if (level != null) this.activeContainerTargets.computeIfAbsent(level,
						ignored -> new Long2ObjectOpenHashMap<>())
						.put(BlockPos.asLong(key.x(), key.y(), key.z()), target);
			}
		}
		this.containerScanOrder = List.copyOf(order);
		this.containerScanDirty = false;
		if (this.containerScanCursor >= this.containerScanOrder.size()) this.containerScanCursor = 0;
	}

	private int totalContainerCount() {
		return this.store.projects().stream().mapToInt(project -> project.containers().size()).sum();
	}

	// ------------------------------------------------------------------ admin commands

	private int listProjects(CommandSourceStack source, @Nullable String ownerName) {
		List<SharedProject> projects = this.store.projects().stream()
				.filter(project -> ownerName == null || project.ownerName().equalsIgnoreCase(ownerName))
				.sorted(Comparator.comparing(SharedProject::ownerName, String.CASE_INSENSITIVE_ORDER)
						.thenComparing(SharedProject::name, String.CASE_INSENSITIVE_ORDER))
				.toList();
		this.diagnosticLine(source, projects.size() + " shared project(s)"
				+ (ownerName != null ? " owned by " + ownerName : "") + ":");
		for (SharedProject project : projects) {
			this.diagnosticLine(source, "- " + project.name() + " [" + project.id().toString().substring(0, 8) + "] owner="
					+ project.ownerName() + " status=" + project.status().name().toLowerCase(java.util.Locale.ROOT)
					+ " access=" + project.publicAccess().name().toLowerCase(java.util.Locale.ROOT)
					+ " at " + project.dimension() + " " + project.x() + " " + project.y() + " " + project.z()
					+ " members=" + project.members().size() + " containers=" + project.containers().size()
					+ " assignments=" + project.assignmentCount()
					+ " schematic=" + (project.schematicSize() / 1024) + "KiB");
		}
		return projects.size();
	}

	/**
	 * Removes unused schematic files (older than ten minutes, so no running upload is affected) and marks
	 * that point to a different dimension than their project. Also re-enables automatic file cleanup after
	 * a damaged store was loaded and an admin has checked the rejected entries.
	 */
	private int cleanup(CommandSourceStack source) {
		int strayMarks = 0;
		for (SharedProject project : this.store.projects()) {
			List<SharedProject.ContainerKey> removed = project.removeContainersOutside(project.dimension());
			if (!removed.isEmpty()) {
				strayMarks += removed.size();
				this.sendContainerDelta(project, List.of(), removed.stream().map(ShareServer::wireKey).toList());
				this.pendingProjectRecipients.computeIfAbsent(project.id(), ignored -> new LinkedHashSet<>());
			}
		}
		if (strayMarks > 0) {
			this.containerScanDirty = true;
			this.store.save();
		}
		boolean wasBlocked = !this.store.garbageCollectionAllowed();
		this.store.allowGarbageCollection();
		try {
			ShareStore.GarbageResult result = this.store.collectGarbage(CLEANUP_MIN_BLOB_AGE_MILLIS);
			this.diagnosticLine(source, "Removed " + result.files() + " unused schematic file(s) ("
					+ result.bytes() / 1024L + " KiB) and " + strayMarks + " container mark(s) outside their project dimension."
					+ (wasBlocked ? " Automatic file cleanup is enabled again." : ""));
			return result.files() + strayMarks;
		} catch (IOException e) {
			source.sendFailure(Component.literal("Cleanup failed: " + e.getMessage()));
			return 0;
		}
	}

	private int listBackups(CommandSourceStack source) {
		List<java.nio.file.Path> backups = this.store.backups();
		if (backups.isEmpty()) {
			this.diagnosticLine(source, "No store backups yet. They are written at server start and every few hours.");
			return 0;
		}
		for (int index = 0; index < backups.size(); index++) {
			java.nio.file.Path backup = backups.get(index);
			String modified;
			try {
				modified = java.nio.file.Files.getLastModifiedTime(backup).toString();
			} catch (IOException e) {
				modified = "?";
			}
			this.diagnosticLine(source, (index + 1) + ": " + backup.getFileName() + " (" + modified + ")");
		}
		return backups.size();
	}

	private int restoreBackup(CommandSourceStack source, int number) {
		try {
			int restored = this.store.restoreBackup(number);
			// Every client re-reads the project list; sync state is rebuilt from scratch.
			this.subscriptions.clear();
			this.pendingSnapshots.clear();
			this.pendingDeltas.clear();
			this.pendingProjectRecipients.clear();
			this.outboundPlayers.clear();
			this.outboundQueued.clear();
			this.containerScanDirty = true;
			MinecraftServer server = source.getServer();
			for (ServerPlayer online : server.getPlayerList().getPlayers()) {
				this.sendProjects(online, UUID.randomUUID());
			}
			this.diagnosticLine(source, "Restored " + restored + " shared project(s) from backup " + number
					+ ". The previous state was saved as projects.json.before-restore-*.");
			return restored;
		} catch (IOException e) {
			source.sendFailure(Component.literal("Restore failed: " + e.getMessage()));
			return 0;
		}
	}

	private int sendDiagnostics(CommandSourceStack source) {
		MinecraftServer server = source.getServer();
		long containers = 0L;
		long synced = 0L;
		long pending = 0L;
		long unloaded = 0L;
		long missing = 0L;
		long complex = 0L;
		long oldestUpdate = 0L;
		for (SharedProject project : this.store.projects()) {
			for (SharedProject.ContainerState state : project.containers().values()) {
				containers++;
				switch (state.status()) {
					case SYNCED -> synced++;
					case PENDING -> pending++;
					case UNLOADED -> unloaded++;
					case MISSING -> missing++;
					case TOO_COMPLEX -> complex++;
				}
				long updated = state.lastUpdatedEpochMillis();
				if (updated > 0L && (oldestUpdate == 0L || updated < oldestUpdate)) oldestUpdate = updated;
			}
		}
		long oldestAgeSeconds = oldestUpdate > 0L
				? Math.max(0L, (System.currentTimeMillis() - oldestUpdate) / 1_000L) : -1L;
		long activeProjects = this.subscriptions.values().stream().distinct().count();
		int inbound = this.pendingInbound.values().stream().mapToInt(AtomicInteger::get).sum();
		long nowNanos = System.nanoTime();
		long oldestSnapshotMillis = this.pendingSnapshots.values().stream()
				.mapToLong(snapshot -> Math.max(0L, nowNanos - snapshot.queuedAtNanos) / 1_000_000L)
				.max().orElse(-1L);
		BoundedDirtyQueue.Stats queue = this.dirtyContainers.stats();
		ShareDiagnostics.Snapshot scans = this.diagnostics.snapshot();
		ShareStore.Diagnostics persistence = this.store.diagnostics();

		this.diagnosticLine(source, Logisticmatica.MOD_NAME + " " + Logisticmatica.MOD_VERSION
				+ " | protocol v" + ShareProtocol.VERSION + " | tick " + server.getTickCount());
		this.diagnosticLine(source, "projects=" + this.store.projects().size()
				+ " containers=" + containers + " activeProjects=" + activeProjects
				+ " subscribers=" + this.subscriptions.size());
		this.diagnosticLine(source, "status synced=" + synced + " pending=" + pending
				+ " unloaded=" + unloaded + " missing=" + missing + " tooComplex=" + complex
				+ " oldestUpdateSeconds=" + oldestAgeSeconds);
		this.diagnosticLine(source, "dirtyQueue=" + queue.size() + "/" + queue.capacity()
				+ " offered=" + queue.offered() + " coalesced=" + queue.coalesced()
				+ " dropped=" + queue.dropped() + " processed=" + queue.processed());
		this.diagnosticLine(source, "scans dirty=" + scans.dirtyScans()
				+ " fallback=" + scans.fallbackScans() + " changes=" + scans.changedContainers()
				+ " removals=" + scans.removedContainers() + " lastMicros="
				+ scans.lastScanNanos() / 1_000L + " maxMicros=" + scans.maxScanNanos() / 1_000L);
		this.diagnosticLine(source, "sync outboundPlayers=" + this.outboundPlayers.size()
				+ " snapshots=" + this.pendingSnapshots.size() + " deltas=" + this.pendingDeltas.size()
				+ " projectUpdates=" + this.pendingProjectRecipients.size()
				+ " inboundActions=" + inbound + " packets=" + scans.syncPackets()
				+ " oldestSnapshotMillis=" + oldestSnapshotMillis);
		this.diagnosticLine(source, "store dirty=" + persistence.dirty()
				+ " writerRunning=" + persistence.writerRunning()
				+ " writePending=" + persistence.writePending()
				+ " nextSaveTick=" + persistence.nextSaveTick()
				+ " schematicJobs=" + persistence.queuedSchematicJobs()
				+ " fileCleanup=" + (this.store.garbageCollectionAllowed() ? "on" : "blocked (run cleanup)")
				+ " deferredActions=" + this.deferredActions.values().stream().mapToInt(ArrayDeque::size).sum());
		return 1;
	}

	private void diagnosticLine(CommandSourceStack source, String text) {
		source.sendSuccess(() -> Component.literal(text), false);
	}

	private void changed(SharedProject project, ServerPlayer actor) {
		this.store.save();
		this.pendingProjectRecipients.computeIfAbsent(project.id(), ignored -> new LinkedHashSet<>())
				.add(actor.getUUID());
	}

	private void sendProjects(ServerPlayer player, UUID requestId) {
		boolean administrator = this.isAdministrator(player);
		List<SharedProjectView> projects = this.store.projects().stream()
				.filter(project -> administrator || project.listedFor(player.getUUID()))
				.sorted(Comparator.comparing(SharedProject::name, String.CASE_INSENSITIVE_ORDER))
				.limit(ShareProtocol.MAX_PROJECTS_GLOBAL)
				.map(project -> project.viewFor(player.getUUID(), administrator))
				.toList();
		this.send(player, ClientboundSharePayload.of(ShareProtocol.ClientboundEvent.PROJECTS,
				requestId, ShareWire.encodeProjects(projects)));
	}

	private void sendPlayers(ServerPlayer player, UUID requestId) {
		MinecraftServer server = this.server;
		if (server == null) return;
		List<SharedPlayerView> players = server.getPlayerList().getPlayers().stream()
				.sorted(Comparator.comparing(online -> online.getName().getString(), String.CASE_INSENSITIVE_ORDER))
				.limit(ShareProtocol.MAX_ONLINE_PLAYERS)
				.map(online -> new SharedPlayerView(online.getUUID(), online.getName().getString()))
				.toList();
		this.send(player, ClientboundSharePayload.of(ShareProtocol.ClientboundEvent.PLAYERS,
				requestId, ShareWire.encodePlayers(players)));
	}

	private void flushProjectUpdates(MinecraftServer server) {
		int budget = PROJECT_PACKETS_PER_TICK;
		Iterator<Map.Entry<UUID, Set<UUID>>> updates = this.pendingProjectRecipients.entrySet().iterator();
		while (updates.hasNext() && budget > 0) {
			Map.Entry<UUID, Set<UUID>> update = updates.next();
			SharedProject project = this.store.get(update.getKey());
			if (project == null) {
				updates.remove();
				continue;
			}
			this.subscriptions.forEach((playerId, projectId) -> {
				if (project.id().equals(projectId)) update.getValue().add(playerId);
			});
			Iterator<UUID> recipients = update.getValue().iterator();
			while (recipients.hasNext() && budget > 0) {
				ServerPlayer player = server.getPlayerList().getPlayer(recipients.next());
				recipients.remove();
				if (player == null) continue;
				this.sendProject(player, project, UUID.randomUUID());
				budget--;
			}
			if (update.getValue().isEmpty()) updates.remove();
		}
	}

	private void sendProject(ServerPlayer player, SharedProject project, UUID requestId) {
		boolean administrator = this.isAdministrator(player);
		byte[] body = ShareWire.encodeProjects(List.of(project.viewFor(player.getUUID(), administrator)));
		this.send(player, ClientboundSharePayload.of(ShareProtocol.ClientboundEvent.PROJECT_CHANGED,
				requestId, body));
	}


	private void queueSnapshot(ServerPlayer player, SharedProject project, UUID requestId) {
		UUID playerId = player.getUUID();
		this.pendingSnapshots.put(playerId, new PendingSnapshot(project, requestId));
		this.pendingDeltas.remove(playerId);
		this.enqueueOutbound(playerId);
		this.containerScanDirty = true;
	}

	private void sendContainerDelta(SharedProject project, List<SharedContainerView> upserts,
			List<SharedContainerKey> removals) {
		if (upserts.isEmpty() && removals.isEmpty()) return;
		MinecraftServer server = this.server;
		if (server == null) return;

		for (Map.Entry<UUID, UUID> subscription : List.copyOf(this.subscriptions.entrySet())) {
			if (!project.id().equals(subscription.getValue())) continue;
			ServerPlayer player = server.getPlayerList().getPlayer(subscription.getKey());
			if (player == null || (!this.isAdministrator(player)
					&& !project.can(player.getUUID(), SharePermission.VIEW))) {
				this.disconnect(subscription.getKey());
				continue;
			}
			if (this.pendingSnapshots.containsKey(player.getUUID())) {
				this.queueSnapshot(player, project, UUID.randomUUID());
				continue;
			}
			PendingDelta delta = this.pendingDeltas.computeIfAbsent(player.getUUID(),
					ignored -> new PendingDelta(project.id()));
			if (!delta.merge(project.containerRevision(), upserts, removals)) {
				this.queueSnapshot(player, project, UUID.randomUUID());
				continue;
			}
			this.enqueueOutbound(player.getUUID());
		}
	}

	private void flushOutboundSync(MinecraftServer server) {
		long deadline = System.nanoTime() + SYNC_WORK_BUDGET_NANOS;
		int candidates = this.outboundPlayers.size();
		int sent = 0;
		for (int attempt = 0; attempt < candidates && sent < SYNC_PACKETS_PER_TICK; attempt++) {
			if (sent > 0 && System.nanoTime() >= deadline) break;
			UUID playerId = this.outboundPlayers.pollFirst();
			if (playerId == null) break;
			this.outboundQueued.remove(playerId);
			ServerPlayer player = server.getPlayerList().getPlayer(playerId);
			UUID projectId = this.subscriptions.get(playerId);
			SharedProject project = projectId != null ? this.store.get(projectId) : null;
			if (player == null || project == null || (!this.isAdministrator(player)
					&& !project.can(playerId, SharePermission.VIEW))) {
				this.disconnect(playerId);
				continue;
			}

			PendingSnapshot snapshot = this.pendingSnapshots.get(playerId);
			if (snapshot != null) {
				if (!project.id().equals(snapshot.projectId)
						|| project.containerRevision() != snapshot.revision) {
					this.pendingSnapshots.put(playerId, new PendingSnapshot(project, snapshot.requestId));
					this.enqueueOutbound(playerId);
					this.containerScanDirty = true;
					continue;
				}
				int from = snapshot.cursor;
				int to = Math.min(snapshot.keys.size(), from + SNAPSHOT_CONTAINERS_PER_PACKET);
				List<SharedContainerView> values = new ArrayList<>(Math.max(0, to - from));
				for (int index = from; index < to; index++) {
					SharedContainerView view = project.containerView(snapshot.keys.get(index));
					if (view != null) values.add(view);
				}
				boolean complete = to >= snapshot.keys.size();
				SharedContainerSnapshot packet = new SharedContainerSnapshot(project.id(), snapshot.revision,
						from == 0, complete, values);
				this.send(player, ClientboundSharePayload.of(ShareProtocol.ClientboundEvent.CONTAINER_SNAPSHOT,
						snapshot.requestId, ShareWire.encodeContainerSnapshot(packet)));
				snapshot.cursor = to;
				sent++;
				this.diagnostics.recordSyncPacket();
				if (complete) {
					this.pendingSnapshots.remove(playerId);
					this.containerScanDirty = true;
				} else {
					this.enqueueOutbound(playerId);
				}
				continue;
			}

			PendingDelta delta = this.pendingDeltas.remove(playerId);
			if (delta == null || !project.id().equals(delta.projectId)) continue;
			SharedContainerDelta packet = new SharedContainerDelta(project.id(), delta.revision(),
					delta.upserts(), delta.removals());
			this.send(player, ClientboundSharePayload.of(ShareProtocol.ClientboundEvent.CONTAINERS_CHANGED,
					UUID.randomUUID(), ShareWire.encodeContainerDelta(packet)));
			sent++;
			this.diagnostics.recordSyncPacket();
		}
	}

	private void enqueueOutbound(UUID playerId) {
		if (this.outboundQueued.add(playerId)) this.outboundPlayers.addLast(playerId);
	}

	private void cancelPlayerSync(UUID playerId) {
		this.pendingSnapshots.remove(playerId);
		this.pendingDeltas.remove(playerId);
		this.outboundQueued.remove(playerId);
	}

	private void disconnect(UUID playerId) {
		this.subscriptions.remove(playerId);
		this.cancelPlayerSync(playerId);
		this.pendingInbound.remove(playerId);
		this.staleResyncTicks.remove(playerId);
		this.actionWindows.remove(playerId);
		this.deferredActions.remove(playerId);
		this.droppedInbound.remove(playerId);
		this.clientProtocols.remove(playerId);
		this.lastProgressReports.remove(playerId);
		this.containerScanDirty = true;
	}

	private static SharedContainerKey wireKey(SharedProject.ContainerKey key) {
		return new SharedContainerKey(key.dimension(), key.x(), key.y(), key.z());
	}

	private static SharedContainerKey wireKey(SharedContainerView container) {
		return new SharedContainerKey(container.dimension(), container.x(), container.y(), container.z());
	}

	@Nullable
	private SharedProject requireProject(ServerPlayer player, UUID id, SharePermission permission, UUID requestId) {
		SharedProject project = this.store.get(id);
		if (project == null || (!this.isAdministrator(player) && !project.can(player.getUUID(), permission))) {
			this.sendError(player, requestId, "logisticmatica.share.error.permissions");
			return null;
		}
		return project;
	}

	/** A schematic replacement only applies on top of the version the uploader actually saw. */
	private boolean checkSchematicHash(ServerPlayer player, SharedProject project, String expectedHash, UUID requestId) {
		if (!project.schematicHash().equals(expectedHash)) {
			this.sendError(player, requestId, "logisticmatica.share.error.stale_schematic");
			MinecraftServer server = this.server;
			long tick = server != null ? server.getTickCount() : 0L;
			long previous = this.staleResyncTicks.getOrDefault(player.getUUID(), Long.MIN_VALUE / 2L);
			if (tick - previous >= 20L) {
				this.staleResyncTicks.put(player.getUUID(), tick);
				this.sendProject(player, project, UUID.randomUUID());
			}
			return false;
		}
		return true;
	}

	private boolean isAdministrator(ServerPlayer player) {
		return Permissions.check(player, ADMIN_PERMISSION, PermissionLevel.ADMINS);
	}

	private ServerLevel requireDimension(MinecraftServer server, String dimension) throws IOException {
		ServerLevel level = ServerContainerAccess.level(server, dimension);
		if (level == null) {
			throw new IOException("Unknown dimension " + dimension);
		}
		return level;
	}

	private void send(ServerPlayer player, ClientboundSharePayload payload) {
		ShareProtocol.ClientboundEvent event = payload.event();
		if (event != ShareProtocol.ClientboundEvent.HELLO && event != ShareProtocol.ClientboundEvent.ERROR
				&& !Integer.valueOf(ShareProtocol.VERSION).equals(this.clientProtocols.get(player.getUUID()))) {
			// Clients with another protocol version (or none announced yet) only ever get HELLO and ERROR.
			return;
		}
		try {
			if (ServerPlayNetworking.canSend(player, ClientboundSharePayload.TYPE)) {
				ServerPlayNetworking.send(player, payload);
			}
		} catch (RuntimeException e) {
			Logisticmatica.LOGGER.debug("[{}] Dropped sharing packet for disconnected player {}: {}",
					Logisticmatica.MOD_NAME, player.getName().getString(), e.getMessage());
			this.disconnect(player.getUUID());
		}
	}

	private void sendNotice(ServerPlayer player, UUID requestId, String translationKey, String... arguments) {
		byte[] body = ShareWire.encode(writer -> {
			writer.writeString(translationKey);
			writer.writeInt(arguments.length);
			for (String argument : arguments) writer.writeString(argument);
		});
		this.send(player, ClientboundSharePayload.of(ShareProtocol.ClientboundEvent.NOTICE, requestId, body));
	}

	private void sendError(ServerPlayer player, UUID requestId, String translationKey, String... arguments) {
		byte[] body = ShareWire.encode(writer -> {
			writer.writeString(translationKey);
			writer.writeInt(arguments.length);
			for (String argument : arguments) writer.writeString(argument);
		});
		this.send(player, ClientboundSharePayload.of(ShareProtocol.ClientboundEvent.ERROR, requestId, body));
	}

	private void sendRemoved(ServerPlayer player, UUID projectId) {
		byte[] body = ShareWire.encode(writer -> writer.writeUuid(projectId));
		this.send(player, ClientboundSharePayload.of(ShareProtocol.ClientboundEvent.PROJECT_REMOVED,
				UUID.randomUUID(), body));
	}

	private static UUID readProjectId(byte[] body) throws IOException {
		ShareWire.Reader reader = ShareWire.decode(body);
		UUID id = reader.readUuid();
		reader.requireFinished();
		return id;
	}

	private static int checkedOrdinal(int ordinal, int count, String label) throws IOException {
		if (ordinal < 0 || ordinal >= count) {
			throw new IOException("Invalid " + label + " ordinal " + ordinal);
		}
		return ordinal;
	}

	private static String cleanName(String name) throws IOException {
		String clean = name.strip();
		if (clean.isEmpty() || clean.length() > 128) {
			throw new IOException("Project name must contain 1-128 characters");
		}
		return clean;
	}
}
