package com.logisticmatica.server;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.annotation.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import com.logisticmatica.share.ActivityType;
import com.logisticmatica.share.ContainerSyncStatus;
import com.logisticmatica.share.ProjectStatus;
import com.logisticmatica.share.ShareAccess;
import com.logisticmatica.share.SharePermission;
import com.logisticmatica.share.ShareProtocol;
import com.logisticmatica.share.SharedActivityEntry;
import com.logisticmatica.share.SharedActivityLog;
import com.logisticmatica.share.SharedAssignmentView;
import com.logisticmatica.share.SharedContainerView;
import com.logisticmatica.share.SharedContributionView;
import com.logisticmatica.share.SharedMemberView;
import com.logisticmatica.share.SharedProjectView;

/** Mutable server-owned state for one shared placement. Accessed only on the logical server thread. */
public final class SharedProject {
	public static final int SCHEMA_VERSION = 6;
	/** Consecutive inventory changes by the same player are merged into one log line within this window. */
	static final long INVENTORY_MERGE_WINDOW_MILLIS = 60_000L;

	public record ContainerKey(String dimension, int x, int y, int z) {
	}

	public record ContainerState(Map<String, Integer> items, ContainerSyncStatus status,
			long lastUpdatedEpochMillis) {
		public ContainerState {
			items = Map.copyOf(items);
			status = status == null ? ContainerSyncStatus.PENDING : status;
			lastUpdatedEpochMillis = Math.max(0L, lastUpdatedEpochMillis);
		}
	}

	public static final class Member {
		private final UUID playerId;
		private String playerName;
		private int permissions;
		private boolean accepted;
		private boolean accessRequested;

		public Member(UUID playerId, String playerName, int permissions, boolean accepted, boolean accessRequested) {
			this.playerId = playerId;
			this.playerName = playerName;
			this.permissions = SharePermission.sanitize(permissions) | SharePermission.VIEW.mask();
			this.accepted = accepted;
			this.accessRequested = accessRequested && !accepted;
		}

		public Member(UUID playerId, String playerName, int permissions, boolean accepted) {
			this(playerId, playerName, permissions, accepted, false);
		}

		public UUID playerId() { return this.playerId; }
		public String playerName() { return this.playerName; }
		public int permissions() { return this.permissions; }
		public boolean accepted() { return this.accepted; }
		public boolean accessRequested() { return this.accessRequested; }
		public void setPlayerName(String playerName) { this.playerName = playerName; }
		public void setPermissions(int permissions) {
			this.permissions = SharePermission.sanitize(permissions) | SharePermission.VIEW.mask();
		}
		public void setAccepted(boolean accepted) {
			this.accepted = accepted;
			if (accepted) this.accessRequested = false;
		}
		public void setAccessRequested(boolean requested) { this.accessRequested = requested && !this.accepted; }
	}

	/** Mutable delivery assignment; see {@link SharedAssignmentView}. */
	static final class Assignment {
		private final UUID id;
		private final String itemId;
		private int amount;
		private int delivered;
		private UUID assigneeId;
		private String assigneeName;
		private final String createdByName;
		private final long createdAt;

		Assignment(UUID id, String itemId, int amount, int delivered, UUID assigneeId, String assigneeName,
				String createdByName, long createdAt) {
			this.id = id;
			this.itemId = itemId;
			this.amount = Math.max(1, amount);
			this.delivered = Math.max(0, Math.min(delivered, this.amount));
			this.assigneeId = assigneeId;
			this.assigneeName = assigneeName;
			this.createdByName = createdByName;
			this.createdAt = createdAt;
		}

		boolean complete() { return this.delivered >= this.amount; }

		SharedAssignmentView view() {
			return new SharedAssignmentView(this.id, this.itemId, this.amount, this.delivered, this.assigneeId,
					this.assigneeName, this.createdByName, this.createdAt);
		}
	}

	/** Running totals of one player's inventory changes in this project's containers. */
	static final class Contribution {
		private final UUID playerId;
		private String playerName;
		private long deposited;
		private long withdrawn;
		private long lastActivity;

		Contribution(UUID playerId, String playerName, long deposited, long withdrawn, long lastActivity) {
			this.playerId = playerId;
			this.playerName = playerName;
			this.deposited = Math.max(0L, deposited);
			this.withdrawn = Math.max(0L, withdrawn);
			this.lastActivity = Math.max(0L, lastActivity);
		}

		SharedContributionView view() {
			return new SharedContributionView(this.playerId, this.playerName, this.deposited, this.withdrawn,
					this.lastActivity);
		}
	}

	private final UUID id;
	private final UUID ownerId;
	private String ownerName;
	private String name;
	private ProjectStatus status = ProjectStatus.PLANNING;
	private long revision;
	private long containerRevision;
	private String dimension;
	private int x;
	private int y;
	private int z;
	private int rotation;
	private int mirror;
	private String schematicHash;
	private int schematicSize;
	private ShareAccess publicAccess = ShareAccess.REQUEST_ONLY;
	private final Map<UUID, Member> members = new LinkedHashMap<>();
	private final Map<String, String> substitutions = new LinkedHashMap<>();
	private final Map<ContainerKey, ContainerState> containers = new LinkedHashMap<>();
	private final Map<UUID, Assignment> assignments = new LinkedHashMap<>();
	private final Map<UUID, Contribution> contributions = new LinkedHashMap<>();
	/** Oldest first; bounded by {@link ShareProtocol#MAX_ACTIVITY_ENTRIES}. */
	private final Deque<SharedActivityEntry> activity = new ArrayDeque<>();
	private int builtPermille = SharedProjectView.UNKNOWN_PROGRESS;
	private int collectedPermille = SharedProjectView.UNKNOWN_PROGRESS;
	private long progressUpdated;

	public SharedProject(UUID id, UUID ownerId, String ownerName, String name, String dimension,
			int x, int y, int z, int rotation, int mirror, String schematicHash, int schematicSize) {
		this.id = id;
		this.ownerId = ownerId;
		this.ownerName = ownerName;
		this.name = name;
		this.dimension = dimension;
		this.x = x;
		this.y = y;
		this.z = z;
		this.rotation = rotation;
		this.mirror = mirror;
		this.schematicHash = schematicHash;
		this.schematicSize = schematicSize;
		this.revision = 1L;
		this.containerRevision = 1L;
	}

	public UUID id() { return this.id; }
	public UUID ownerId() { return this.ownerId; }
	public String ownerName() { return this.ownerName; }
	public String name() { return this.name; }
	public ProjectStatus status() { return this.status; }
	public long revision() { return this.revision; }
	public long containerRevision() { return this.containerRevision; }
	public String dimension() { return this.dimension; }
	public int x() { return this.x; }
	public int y() { return this.y; }
	public int z() { return this.z; }
	public int rotation() { return this.rotation; }
	public int mirror() { return this.mirror; }
	public String schematicHash() { return this.schematicHash; }
	public int schematicSize() { return this.schematicSize; }
	public ShareAccess publicAccess() { return this.publicAccess; }
	public Map<UUID, Member> members() { return this.members; }
	public Map<String, String> substitutions() { return this.substitutions; }
	public Map<ContainerKey, ContainerState> containers() { return this.containers; }

	/** Whether this project appears in the player's project list at all. */
	public boolean listedFor(UUID playerId) {
		return this.publicAccess.listedForEveryone() || this.ownerId.equals(playerId)
				|| this.members.containsKey(playerId);
	}

	public int assignmentCount() { return this.assignments.size(); }
	public int builtPermille() { return this.builtPermille; }
	public int collectedPermille() { return this.collectedPermille; }

	public boolean acceptedBy(UUID playerId) {
		if (this.ownerId.equals(playerId)) {
			return true;
		}
		Member member = this.members.get(playerId);
		return member != null && member.accepted();
	}

	public boolean accessRequestedBy(UUID playerId) {
		Member member = this.members.get(playerId);
		return member != null && member.accessRequested();
	}

	public boolean isMember(UUID playerId) {
		return this.ownerId.equals(playerId) || this.acceptedBy(playerId);
	}

	public int permissionsFor(UUID playerId) {
		if (this.ownerId.equals(playerId)) {
			return SharePermission.ALL;
		}
		Member member = this.members.get(playerId);
		return member != null && member.accepted() ? member.permissions() : this.publicAccess.permissions();
	}

	public boolean can(UUID playerId, SharePermission permission) {
		return permission.isIn(this.permissionsFor(playerId));
	}

	public void setPublicAccess(ShareAccess access) {
		if (this.publicAccess == access) return;
		this.publicAccess = access;
		this.bumpRevision();
	}

	public void setStatus(ProjectStatus status) {
		if (this.status == status) return;
		this.status = status;
		this.bumpRevision();
	}

	public void updateTransform(String dimension, int x, int y, int z, int rotation, int mirror) {
		this.dimension = dimension;
		this.x = x;
		this.y = y;
		this.z = z;
		this.rotation = rotation;
		this.mirror = mirror;
		this.bumpRevision();
	}

	public void updateSchematic(String hash, int size) {
		this.schematicHash = hash;
		this.schematicSize = size;
		this.bumpRevision();
	}

	public void replaceSubstitutions(Map<String, String> values) {
		this.substitutions.clear();
		this.substitutions.putAll(values);
		this.bumpRevision();
	}

	public void invite(UUID playerId, String playerName, int permissions) {
		Member member = this.members.get(playerId);
		if (member == null) {
			this.members.put(playerId, new Member(playerId, playerName, permissions, false, false));
		} else {
			member.setPlayerName(playerName);
			member.setPermissions(permissions);
			member.setAccessRequested(false);
		}
		this.bumpRevision();
	}

	public void respondToInvite(UUID playerId, boolean accepted) {
		Member member = this.members.get(playerId);
		if (member == null || member.accessRequested()) {
			return;
		}
		if (accepted) {
			member.setAccepted(true);
		} else {
			this.members.remove(playerId);
		}
		this.bumpRevision();
	}

	public void requestAccess(UUID playerId, String playerName, int permissions) {
		Member member = this.members.get(playerId);
		if (member == null) {
			this.members.put(playerId, new Member(playerId, playerName, permissions, false, true));
		} else if (!member.accepted()) {
			member.setPlayerName(playerName);
			member.setPermissions(permissions);
			member.setAccessRequested(true);
		}
		this.bumpRevision();
	}

	public boolean respondToAccessRequest(UUID playerId, boolean accepted, int permissions) {
		Member member = this.members.get(playerId);
		if (member == null || !member.accessRequested()) return false;
		if (accepted) {
			member.setPermissions(permissions);
			member.setAccepted(true);
		} else {
			this.members.remove(playerId);
		}
		this.bumpRevision();
		return true;
	}

	public void setPermissions(UUID playerId, int permissions) {
		Member member = this.members.get(playerId);
		if (member != null) {
			member.setPermissions(permissions);
			this.bumpRevision();
		}
	}

	public boolean removeMember(UUID playerId) {
		if (this.members.remove(playerId) != null) {
			this.bumpRevision();
			return true;
		}
		return false;
	}

	/** Updates a cache snapshot and returns true when its contents or sync status changed. */
	public boolean putContainer(ContainerKey key, Map<String, Integer> items) {
		return this.putContainer(key, items, ContainerSyncStatus.SYNCED, System.currentTimeMillis());
	}

	public boolean putContainer(ContainerKey key, Map<String, Integer> items,
			ContainerSyncStatus status, long lastUpdatedEpochMillis) {
		ContainerState current = new ContainerState(items, status, lastUpdatedEpochMillis);
		ContainerState previous = this.containers.put(key, current);
		if (!current.equals(previous)) {
			// Container marks have their own revision so they never make placement edits "stale".
			this.bumpContainerRevision();
			return true;
		}
		return false;
	}

	/** Updates volatile inventory state without invalidating placement-edit revisions. */
	public boolean refreshContainer(ContainerKey key, Map<String, Integer> items) {
		return this.refreshContainer(key, items, ContainerSyncStatus.SYNCED, System.currentTimeMillis());
	}

	public boolean refreshContainer(ContainerKey key, Map<String, Integer> items,
			ContainerSyncStatus status, long changedAtEpochMillis) {
		ContainerState previous = this.containers.get(key);
		if (previous == null) return false;
		Map<String, Integer> immutable = Map.copyOf(items);
		if (previous.items().equals(immutable) && previous.status() == status) return false;
		this.containers.put(key, new ContainerState(immutable, status, changedAtEpochMillis));
		return true;
	}

	/** Commits one logical batch of volatile inventory refreshes. */
	public void commitContainerRefresh() {
		this.bumpContainerRevision();
	}

	public List<SharedContainerView> containerSnapshot() {
		return this.containers.entrySet().stream().map(entry -> this.containerView(entry.getKey())).toList();
	}

	public boolean removeContainer(ContainerKey key) {
		if (this.containers.remove(key) != null) {
			this.bumpContainerRevision();
			return true;
		}
		return false;
	}

	/** Drops marks that are not in the given dimension, e.g. after the placement moved dimensions. */
	public List<ContainerKey> removeContainersOutside(String dimension) {
		List<ContainerKey> removed = new ArrayList<>();
		Iterator<ContainerKey> keys = this.containers.keySet().iterator();
		while (keys.hasNext()) {
			ContainerKey key = keys.next();
			if (!key.dimension().equals(dimension)) {
				keys.remove();
				removed.add(key);
			}
		}
		if (!removed.isEmpty()) this.bumpContainerRevision();
		return removed;
	}

	/** Applies a substitution diff so concurrent editors of different rules never overwrite each other. */
	public boolean applySubstitutionChanges(Map<String, String> set, Collection<String> remove) {
		Map<String, String> next = new LinkedHashMap<>(this.substitutions);
		for (String key : remove) next.remove(key);
		next.putAll(set);
		next.entrySet().removeIf(entry -> entry.getKey().equals(entry.getValue()));
		if (next.size() > ShareProtocol.MAX_SUBSTITUTIONS_PER_PROJECT) return false;
		if (next.equals(this.substitutions)) return true;
		this.substitutions.clear();
		this.substitutions.putAll(next);
		this.bumpRevision();
		return true;
	}

	public void setProgress(int builtPermille, int collectedPermille, long now) {
		int built = clampProgress(builtPermille);
		int collected = clampProgress(collectedPermille);
		if (built == this.builtPermille && collected == this.collectedPermille) {
			this.progressUpdated = now;
			return;
		}
		this.builtPermille = built;
		this.collectedPermille = collected;
		this.progressUpdated = now;
		this.bumpRevision();
	}

	private static int clampProgress(int value) {
		return value < 0 ? SharedProjectView.UNKNOWN_PROGRESS : Math.min(ShareProtocol.PERMILLE, value);
	}

	// ---------------------------------------------------------------- assignments

	@Nullable
	SharedAssignmentView assignment(UUID assignmentId) {
		Assignment assignment = this.assignments.get(assignmentId);
		return assignment != null ? assignment.view() : null;
	}

	/** Creates or edits an assignment. Returns false when the project already holds the maximum. */
	boolean putAssignment(UUID assignmentId, String itemId, int amount, UUID assigneeId, String assigneeName,
			String createdByName, long now) {
		Assignment existing = this.assignments.get(assignmentId);
		if (existing == null) {
			if (this.assignments.size() >= ShareProtocol.MAX_ASSIGNMENTS_PER_PROJECT) return false;
			this.assignments.put(assignmentId, new Assignment(assignmentId, itemId, amount, 0, assigneeId,
					assigneeName, createdByName, now));
		} else {
			// The item of an existing assignment is fixed; only amount and assignee may change.
			existing.amount = Math.max(1, amount);
			existing.delivered = Math.min(existing.delivered, existing.amount);
			existing.assigneeId = assigneeId;
			existing.assigneeName = assigneeName;
		}
		this.bumpRevision();
		return true;
	}

	boolean removeAssignment(UUID assignmentId) {
		if (this.assignments.remove(assignmentId) == null) return false;
		this.bumpRevision();
		return true;
	}

	/** Drops finished assignments so the list keeps room for new work. */
	int removeCompletedAssignments() {
		int before = this.assignments.size();
		this.assignments.values().removeIf(Assignment::complete);
		int removed = before - this.assignments.size();
		if (removed > 0) this.bumpRevision();
		return removed;
	}

	// ---------------------------------------------------------------- activity and contributions

	/** Records an inventory change by one player and returns assignments it completed. */
	List<SharedAssignmentView> recordInventoryChange(UUID actorId, String actorName, Map<String, Integer> delta,
			long now) {
		if (delta.isEmpty()) return List.of();
		long deposited = 0L;
		long withdrawn = 0L;
		for (int change : delta.values()) {
			if (change > 0) deposited += change;
			else withdrawn -= change;
		}
		Contribution contribution = this.contributions.get(actorId);
		if (contribution == null) {
			if (this.contributions.size() >= ShareProtocol.MAX_CONTRIBUTORS_PER_PROJECT) {
				this.evictOldestContribution();
			}
			contribution = new Contribution(actorId, actorName, 0L, 0L, now);
			this.contributions.put(actorId, contribution);
		}
		contribution.playerName = actorName;
		contribution.deposited += deposited;
		contribution.withdrawn += withdrawn;
		contribution.lastActivity = now;

		List<SharedAssignmentView> completed = new ArrayList<>();
		boolean assignmentsChanged = false;
		for (Assignment assignment : this.assignments.values()) {
			if (!assignment.assigneeId.equals(actorId) || assignment.complete()) continue;
			int change = delta.getOrDefault(assignment.itemId, 0);
			if (change <= 0) continue;
			assignment.delivered = Math.min(assignment.amount, assignment.delivered + change);
			assignmentsChanged = true;
			if (assignment.complete()) completed.add(assignment.view());
		}
		if (assignmentsChanged) this.bumpRevision();
		this.addInventoryActivity(actorId, actorName, delta, now);
		return completed;
	}

	private void evictOldestContribution() {
		UUID oldest = null;
		long oldestTime = Long.MAX_VALUE;
		for (Contribution contribution : this.contributions.values()) {
			if (contribution.lastActivity < oldestTime) {
				oldestTime = contribution.lastActivity;
				oldest = contribution.playerId;
			}
		}
		if (oldest != null) this.contributions.remove(oldest);
	}

	private void addInventoryActivity(UUID actorId, String actorName, Map<String, Integer> delta, long now) {
		SharedActivityEntry last = this.activity.peekLast();
		if (last != null && last.actorId().equals(actorId)
				&& ActivityType.INVENTORY.name().equals(last.type())
				&& now - last.timeEpochMillis() <= INVENTORY_MERGE_WINDOW_MILLIS) {
			Map<String, Integer> merged = new LinkedHashMap<>(last.items());
			delta.forEach((item, change) -> merged.merge(item, change, Integer::sum));
			merged.values().removeIf(value -> value == 0);
			this.activity.pollLast();
			if (!merged.isEmpty()) {
				this.addActivity(new SharedActivityEntry(now, actorId, actorName, ActivityType.INVENTORY.name(),
						List.of(), boundedItems(merged)));
			}
			return;
		}
		this.addActivity(new SharedActivityEntry(now, actorId, actorName, ActivityType.INVENTORY.name(),
				List.of(), boundedItems(delta)));
	}

	static Map<String, Integer> boundedItems(Map<String, Integer> items) {
		if (items.size() <= ShareProtocol.MAX_ACTIVITY_ITEMS) return items;
		Map<String, Integer> bounded = new LinkedHashMap<>();
		items.entrySet().stream()
				.sorted(Comparator.comparingInt((Map.Entry<String, Integer> entry) -> -Math.abs(entry.getValue())))
				.limit(ShareProtocol.MAX_ACTIVITY_ITEMS)
				.forEach(entry -> bounded.put(entry.getKey(), entry.getValue()));
		return bounded;
	}

	public SharedActivityEntry addActivity(UUID actorId, String actorName, ActivityType type, String... arguments) {
		List<String> args = new ArrayList<>(Math.min(arguments.length, ShareProtocol.MAX_ACTIVITY_ARGUMENTS));
		for (int i = 0; i < arguments.length && i < ShareProtocol.MAX_ACTIVITY_ARGUMENTS; i++) {
			String argument = arguments[i] != null ? arguments[i] : "";
			args.add(argument.length() > 256 ? argument.substring(0, 256) : argument);
		}
		SharedActivityEntry entry = new SharedActivityEntry(System.currentTimeMillis(), actorId, actorName,
				type.name(), args, Map.of());
		this.addActivity(entry);
		return entry;
	}

	void addActivity(SharedActivityEntry entry) {
		this.activity.addLast(entry);
		while (this.activity.size() > ShareProtocol.MAX_ACTIVITY_ENTRIES) this.activity.pollFirst();
	}

	/** Removes the newest log line so a merged, more recent version can take its place. */
	void replaceLatestActivity() {
		this.activity.pollLast();
	}

	@Nullable
	SharedActivityEntry latestActivity() {
		return this.activity.peekLast();
	}

	public SharedActivityLog activityLog() {
		List<SharedActivityEntry> entries = new ArrayList<>(this.activity);
		java.util.Collections.reverse(entries);
		List<SharedContributionView> contributionViews = this.contributions.values().stream()
				.map(Contribution::view)
				.sorted(Comparator.comparingLong(SharedContributionView::deposited).reversed()
						.thenComparing(SharedContributionView::playerName, String.CASE_INSENSITIVE_ORDER))
				.toList();
		return new SharedActivityLog(this.id, entries, contributionViews);
	}

	private void bumpRevision() {
		this.revision = Math.max(1L, this.revision + 1L);
	}

	private void bumpContainerRevision() {
		this.containerRevision = Math.max(1L, this.containerRevision + 1L);
	}

	@Nullable
	public SharedContainerView containerView(ContainerKey key) {
		ContainerState state = this.containers.get(key);
		if (state == null) {
			return null;
		}
		return new SharedContainerView(key.dimension(), key.x(), key.y(), key.z(), state.items(),
				state.status(), state.lastUpdatedEpochMillis());
	}

	public SharedProjectView viewFor(UUID playerId, boolean administrator) {
		int permissions = administrator ? SharePermission.ALL : this.permissionsFor(playerId);
		Member viewer = this.members.get(playerId);
		boolean pending = !administrator && viewer != null && !viewer.accepted() && !viewer.accessRequested();
		boolean requested = !administrator && viewer != null && viewer.accessRequested();
		boolean member = this.isMember(playerId);
		boolean mayView = administrator || SharePermission.VIEW.isIn(permissions);
		boolean maySeeRoster = administrator || this.ownerId.equals(playerId)
				|| SharePermission.INVITE.isIn(permissions)
				|| SharePermission.MANAGE_PERMISSIONS.isIn(permissions);

		List<SharedMemberView> memberViews = new ArrayList<>();
		memberViews.add(new SharedMemberView(this.ownerId, this.ownerName, SharePermission.ALL, true));
		if (maySeeRoster) {
			this.members.values().stream()
					.sorted(Comparator.comparing(Member::playerName, String.CASE_INSENSITIVE_ORDER))
					.map(entry -> new SharedMemberView(entry.playerId(), entry.playerName(),
							entry.permissions(), entry.accepted(), entry.accessRequested()))
					.forEach(memberViews::add);
		}


		// Without VIEW a player learns that a project exists, but never where it is (no base coordinates leak).
		return new SharedProjectView(this.id, this.revision, this.name, this.status, this.ownerId, this.ownerName,
				mayView ? this.dimension : "", mayView ? this.x : 0, mayView ? this.y : 0, mayView ? this.z : 0,
				mayView ? this.rotation : 0, mayView ? this.mirror : 0,
				mayView ? this.schematicHash : "", mayView ? this.schematicSize : 0, permissions,
				this.publicAccess, member, pending, requested, memberViews, mayView ? this.substitutions : Map.of(),
				mayView ? this.containerRevision : 0L, mayView ? this.containers.size() : 0, mayView,
				mayView ? this.assignments.values().stream().map(Assignment::view).toList() : List.of(),
				this.builtPermille, this.collectedPermille, this.progressUpdated);
	}

	public JsonObject toJson() {
		JsonObject json = new JsonObject();
		json.addProperty("schema", SCHEMA_VERSION);
		json.addProperty("id", this.id.toString());
		json.addProperty("ownerId", this.ownerId.toString());
		json.addProperty("ownerName", this.ownerName);
		json.addProperty("name", this.name);
		json.addProperty("status", this.status.name());
		json.addProperty("revision", this.revision);
		json.addProperty("containerRevision", this.containerRevision);
		json.addProperty("dimension", this.dimension);
		json.addProperty("x", this.x);
		json.addProperty("y", this.y);
		json.addProperty("z", this.z);
		json.addProperty("rotation", this.rotation);
		json.addProperty("mirror", this.mirror);
		json.addProperty("schematicHash", this.schematicHash);
		json.addProperty("schematicSize", this.schematicSize);
		json.addProperty("publicAccess", this.publicAccess.name());

		JsonArray membersJson = new JsonArray();
		for (Member member : this.members.values()) {
			JsonObject entry = new JsonObject();
			entry.addProperty("playerId", member.playerId().toString());
			entry.addProperty("playerName", member.playerName());
			entry.addProperty("permissions", member.permissions());
			entry.addProperty("accepted", member.accepted());
			entry.addProperty("accessRequested", member.accessRequested());
			membersJson.add(entry);
		}
		json.add("members", membersJson);

		JsonObject substitutionsJson = new JsonObject();
		this.substitutions.forEach(substitutionsJson::addProperty);
		json.add("substitutions", substitutionsJson);

		JsonArray containersJson = new JsonArray();
		for (Map.Entry<ContainerKey, ContainerState> container : this.containers.entrySet()) {
			JsonObject entry = new JsonObject();
			entry.addProperty("dimension", container.getKey().dimension());
			entry.addProperty("x", container.getKey().x());
			entry.addProperty("y", container.getKey().y());
			entry.addProperty("z", container.getKey().z());
			entry.addProperty("status", container.getValue().status().name());
			entry.addProperty("lastUpdated", container.getValue().lastUpdatedEpochMillis());
			JsonObject items = new JsonObject();
			container.getValue().items().forEach(items::addProperty);
			entry.add("items", items);
			containersJson.add(entry);
		}
		json.add("containers", containersJson);

		json.addProperty("builtPermille", this.builtPermille);
		json.addProperty("collectedPermille", this.collectedPermille);
		json.addProperty("progressUpdated", this.progressUpdated);

		JsonArray assignmentsJson = new JsonArray();
		for (Assignment assignment : this.assignments.values()) {
			JsonObject entry = new JsonObject();
			entry.addProperty("id", assignment.id.toString());
			entry.addProperty("item", assignment.itemId);
			entry.addProperty("amount", assignment.amount);
			entry.addProperty("delivered", assignment.delivered);
			entry.addProperty("assigneeId", assignment.assigneeId.toString());
			entry.addProperty("assigneeName", assignment.assigneeName);
			entry.addProperty("createdBy", assignment.createdByName);
			entry.addProperty("createdAt", assignment.createdAt);
			assignmentsJson.add(entry);
		}
		json.add("assignments", assignmentsJson);

		JsonArray contributionsJson = new JsonArray();
		for (Contribution contribution : this.contributions.values()) {
			JsonObject entry = new JsonObject();
			entry.addProperty("playerId", contribution.playerId.toString());
			entry.addProperty("playerName", contribution.playerName);
			entry.addProperty("deposited", contribution.deposited);
			entry.addProperty("withdrawn", contribution.withdrawn);
			entry.addProperty("lastActivity", contribution.lastActivity);
			contributionsJson.add(entry);
		}
		json.add("contributions", contributionsJson);

		JsonArray activityJson = new JsonArray();
		for (SharedActivityEntry activityEntry : this.activity) {
			JsonObject entry = new JsonObject();
			entry.addProperty("time", activityEntry.timeEpochMillis());
			entry.addProperty("actorId", activityEntry.actorId().toString());
			entry.addProperty("actorName", activityEntry.actorName());
			entry.addProperty("type", activityEntry.type());
			JsonArray args = new JsonArray();
			activityEntry.arguments().forEach(args::add);
			entry.add("args", args);
			if (!activityEntry.items().isEmpty()) {
				JsonObject items = new JsonObject();
				activityEntry.items().forEach(items::addProperty);
				entry.add("items", items);
			}
			activityJson.add(entry);
		}
		json.add("activity", activityJson);
		return json;
	}

	/**
	 * Assignments, contributions and the activity log are convenience data: a damaged entry there is
	 * skipped on its own and never costs the project itself.
	 */
	private static void readOptionalSections(SharedProject project, JsonObject json) {
		if (json.has("assignments") && json.get("assignments").isJsonArray()) {
			for (JsonElement raw : json.getAsJsonArray("assignments")) {
				try {
					JsonObject entry = raw.getAsJsonObject();
					UUID id = UUID.fromString(entry.get("id").getAsString());
					if (project.assignments.size() >= ShareProtocol.MAX_ASSIGNMENTS_PER_PROJECT) break;
					project.assignments.put(id, new Assignment(id, entry.get("item").getAsString(),
							entry.get("amount").getAsInt(), entry.get("delivered").getAsInt(),
							UUID.fromString(entry.get("assigneeId").getAsString()),
							entry.get("assigneeName").getAsString(), entry.get("createdBy").getAsString(),
							entry.get("createdAt").getAsLong()));
				} catch (RuntimeException ignored) {
					// Skip only this assignment.
				}
			}
		}
		if (json.has("contributions") && json.get("contributions").isJsonArray()) {
			for (JsonElement raw : json.getAsJsonArray("contributions")) {
				try {
					JsonObject entry = raw.getAsJsonObject();
					UUID playerId = UUID.fromString(entry.get("playerId").getAsString());
					if (project.contributions.size() >= ShareProtocol.MAX_CONTRIBUTORS_PER_PROJECT) break;
					project.contributions.put(playerId, new Contribution(playerId,
							entry.get("playerName").getAsString(), entry.get("deposited").getAsLong(),
							entry.get("withdrawn").getAsLong(), entry.get("lastActivity").getAsLong()));
				} catch (RuntimeException ignored) {
					// Skip only this contribution.
				}
			}
		}
		if (json.has("activity") && json.get("activity").isJsonArray()) {
			for (JsonElement raw : json.getAsJsonArray("activity")) {
				try {
					JsonObject entry = raw.getAsJsonObject();
					List<String> args = new ArrayList<>();
					if (entry.has("args") && entry.get("args").isJsonArray()) {
						for (JsonElement argument : entry.getAsJsonArray("args")) {
							if (args.size() < ShareProtocol.MAX_ACTIVITY_ARGUMENTS) args.add(argument.getAsString());
						}
					}
					Map<String, Integer> items = new LinkedHashMap<>();
					if (entry.has("items") && entry.get("items").isJsonObject()) {
						for (Map.Entry<String, JsonElement> item : entry.getAsJsonObject("items").entrySet()) {
							items.put(item.getKey(), item.getValue().getAsInt());
						}
					}
					project.addActivity(new SharedActivityEntry(entry.get("time").getAsLong(),
							UUID.fromString(entry.get("actorId").getAsString()), entry.get("actorName").getAsString(),
							entry.get("type").getAsString(), args, boundedItems(items)));
				} catch (RuntimeException ignored) {
					// Skip only this log line.
				}
			}
		}
	}

	@Nullable
	public static SharedProject fromJson(JsonObject json) {
		try {
			UUID id = UUID.fromString(json.get("id").getAsString());
			UUID ownerId = UUID.fromString(json.get("ownerId").getAsString());
			SharedProject project = new SharedProject(id, ownerId, json.get("ownerName").getAsString(),
					json.get("name").getAsString(), json.get("dimension").getAsString(),
					json.get("x").getAsInt(), json.get("y").getAsInt(), json.get("z").getAsInt(),
					json.get("rotation").getAsInt(), json.get("mirror").getAsInt(),
					json.get("schematicHash").getAsString(), json.get("schematicSize").getAsInt());
			project.revision = Math.max(1L, json.get("revision").getAsLong());
			if (json.has("status")) {
				try { project.status = ProjectStatus.valueOf(json.get("status").getAsString()); }
				catch (IllegalArgumentException ignored) {}
			}
			project.containerRevision = json.has("containerRevision")
					? Math.max(1L, json.get("containerRevision").getAsLong()) : 1L;
			if (json.has("publicAccess")) {
				project.publicAccess = ShareAccess.valueOf(json.get("publicAccess").getAsString());
			}

			int schema = json.has("schema") ? json.get("schema").getAsInt() : 1;
			if (json.has("members") && json.get("members").isJsonArray()) {
				for (JsonElement raw : json.getAsJsonArray("members")) {
					JsonObject member = raw.getAsJsonObject();
					UUID playerId = UUID.fromString(member.get("playerId").getAsString());
					int permissions = member.get("permissions").getAsInt();
					if (schema < 6 && SharePermission.UPDATE_STATUS.isIn(permissions)) {
						// Schema 6 split delivery assignments out of the status capability.
						permissions |= SharePermission.MANAGE_ASSIGNMENTS.mask();
					}
					project.members.put(playerId, new Member(playerId, member.get("playerName").getAsString(),
							permissions, member.get("accepted").getAsBoolean(),
							member.has("accessRequested") && member.get("accessRequested").getAsBoolean()));
				}
			}

			if (json.has("substitutions") && json.get("substitutions").isJsonObject()) {
				for (Map.Entry<String, JsonElement> entry : json.getAsJsonObject("substitutions").entrySet()) {
					project.substitutions.put(entry.getKey(), entry.getValue().getAsString());
				}
			}

			if (json.has("containers") && json.get("containers").isJsonArray()) {
				for (JsonElement raw : json.getAsJsonArray("containers")) {
					JsonObject container = raw.getAsJsonObject();
					ContainerKey key = new ContainerKey(container.get("dimension").getAsString(),
							container.get("x").getAsInt(), container.get("y").getAsInt(), container.get("z").getAsInt());
					Map<String, Integer> items = new LinkedHashMap<>();
					for (Map.Entry<String, JsonElement> item : container.getAsJsonObject("items").entrySet()) {
						int count = item.getValue().getAsInt();
						if (count > 0) {
							items.put(item.getKey(), count);
						}
					}
					ContainerSyncStatus status = ContainerSyncStatus.PENDING;
					if (container.has("status")) {
						try { status = ContainerSyncStatus.valueOf(container.get("status").getAsString()); }
						catch (IllegalArgumentException ignored) {}
					}
					long lastUpdated = container.has("lastUpdated")
							? Math.max(0L, container.get("lastUpdated").getAsLong()) : 0L;
					project.containers.put(key, new ContainerState(items, status, lastUpdated));
				}
			}

			project.builtPermille = json.has("builtPermille")
					? clampProgress(json.get("builtPermille").getAsInt()) : SharedProjectView.UNKNOWN_PROGRESS;
			project.collectedPermille = json.has("collectedPermille")
					? clampProgress(json.get("collectedPermille").getAsInt()) : SharedProjectView.UNKNOWN_PROGRESS;
			project.progressUpdated = json.has("progressUpdated")
					? Math.max(0L, json.get("progressUpdated").getAsLong()) : 0L;
			readOptionalSections(project, json);
			return project;
		} catch (RuntimeException e) {
			return null;
		}
	}
}
