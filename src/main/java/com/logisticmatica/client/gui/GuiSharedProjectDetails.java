package com.logisticmatica.client.gui;

import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;

import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.GuiConfirmAction;
import fi.dy.masa.malilib.gui.button.ButtonBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.gui.button.IButtonActionListener;
import fi.dy.masa.malilib.interfaces.IConfirmationListener;
import fi.dy.masa.malilib.util.StringUtils;

import fi.dy.masa.litematica.gui.GuiPlacementConfiguration;

import com.logisticmatica.client.ContainerTracker;
import com.logisticmatica.client.MaterialAmounts;
import com.logisticmatica.client.ProjectProgress;
import com.logisticmatica.client.ProjectStatusPresentation;
import com.logisticmatica.client.share.ActivityFormatter;
import com.logisticmatica.client.share.ClientShareManager;
import com.logisticmatica.share.ContainerSyncStatus;
import com.logisticmatica.share.ProjectStatus;
import com.logisticmatica.share.ShareAccess;
import com.logisticmatica.share.SharePermission;
import com.logisticmatica.share.SharedActivityEntry;
import com.logisticmatica.share.SharedActivityLog;
import com.logisticmatica.share.SharedAssignmentView;
import com.logisticmatica.share.SharedContributionView;
import com.logisticmatica.share.SharedMemberView;
import com.logisticmatica.share.SharedProjectView;

/**
 * One shared project, split into tabs (U3): overview, members, containers, history and assignments.
 * Every tab scrolls, so long member lists or histories are never cut off. Status and server access
 * are picked from a list (U4), and removing a member or leaving asks first (U5).
 */
public class GuiSharedProjectDetails extends GuiScrolling implements SharingRefreshable {
	private static final int[] ROLES = {
			SharePermission.VIEWER, SharePermission.BUILDER,
			SharePermission.EDITOR, SharePermission.MANAGER
	};

	public enum Tab {
		OVERVIEW("overview"), MEMBERS("members"), CONTAINERS("containers"), HISTORY("history"),
		ASSIGNMENTS("assignments");

		private final String key;

		Tab(String key) {
			this.key = key;
		}

		String label() {
			return StringUtils.translate("logisticmatica.gui.share.tab." + this.key);
		}
	}

	private final ClientShareManager sharing = ClientShareManager.getInstance();
	private final UUID projectId;
	private Tab tab = Tab.OVERVIEW;
	private int invitePermissions = SharePermission.BUILDER;
	private int requestPermissions = SharePermission.BUILDER;
	private boolean activityRequested;

	public GuiSharedProjectDetails(UUID projectId) {
		this.projectId = projectId;
		this.useTitleHierarchy = false;
	}

	public GuiSharedProjectDetails(UUID projectId, Tab tab) {
		this(projectId);
		this.tab = tab;
	}

	@Override
	public void initGui() {
		super.initGui();
		SharedProjectView project = this.sharing.project(this.projectId);
		if (project == null) {
			GuiBase.openGui(this.getParent());
			return;
		}
		this.title = StringUtils.translate("logisticmatica.gui.title.shared_project", project.name());

		boolean pending = project.pendingInvite();
		int x = 12;
		for (Tab candidate : Tab.values()) {
			if (pending && candidate != Tab.OVERVIEW) continue;
			if (!project.can(SharePermission.VIEW) && candidate != Tab.OVERVIEW && candidate != Tab.MEMBERS) continue;
			String label = candidate == this.tab ? "▶ " + candidate.label() : candidate.label();
			ButtonGeneric tabButton = new ButtonGeneric(x, 26, -1, 20, label);
			tabButton.setEnabled(candidate != this.tab);
			this.addButton(tabButton, new TabListener(this, candidate));
			x += tabButton.getWidth() + 2;
		}
		if (pending) this.tab = Tab.OVERVIEW;

		this.beginContent(52, this.getScreenHeight() - 40);
		int y = 52;
		switch (this.tab) {
			case OVERVIEW -> y = this.overview(project, y);
			case MEMBERS -> y = this.members(project, y);
			case CONTAINERS -> y = this.containers(project, y);
			case HISTORY -> y = this.history(project, y);
			case ASSIGNMENTS -> y = this.assignments(project, y);
		}
		this.footer(project);
		this.endContent();
	}

	// ------------------------------------------------------------------ tabs

	private int overview(SharedProjectView project, int y) {
		int width = this.textWidth();
		this.label(12, y, 0xFFFFFFFF, StringUtils.translate("logisticmatica.gui.share.owner", project.ownerName()));
		y += 14;
		this.label(12, y, 0xFFAAAAAA, project.locationVisible()
				? StringUtils.translate("logisticmatica.gui.share.location", DimensionNames.pretty(project.dimension()), project.x(), project.y(), project.z())
				: StringUtils.translate("logisticmatica.gui.share.location_hidden"));
		y += 18;

		String phaseLabel = StringUtils.translate("logisticmatica.gui.share.project_status",
				ProjectStatusPresentation.label(project.status()));
		this.label(12, y + 5, ProjectStatusPresentation.color(project.status()), phaseLabel);
		if (project.can(SharePermission.UPDATE_STATUS)) {
			ButtonGeneric status = new ButtonGeneric(Math.max(180, this.getStringWidth(phaseLabel) + 28), y, -1, 20,
					StringUtils.translate("logisticmatica.gui.share.change_status"));
			status.setHoverStrings("logisticmatica.gui.share.change_status.description");
			this.button(status, new Listener(Action.PROJECT_STATUS, this, null));
		}
		y += 24;
		y = this.wrapped(16, y, width, 0xFFAAAAAA, StringUtils.translate(project.status().descriptionKey()));

		if (project.hasProgress()) {
			String progress = StringUtils.translate("logisticmatica.gui.share.progress",
					project.builtPermille() >= 0 ? ProjectProgress.percent(project.builtPermille()) : "?",
					project.collectedPermille() >= 0 ? ProjectProgress.percent(project.collectedPermille()) : "?",
					ActivityFormatter.time(project.progressUpdatedEpochMillis()));
			this.label(12, y, 0xFF55FFFF, progress);
			y += 16;
		}

		if (project.pendingInvite()) {
			int x = 12;
			x += this.button(new ButtonGeneric(x, y, -1, 20, StringUtils.translate("logisticmatica.gui.share.accept")),
					new Listener(Action.ACCEPT, this, null)).getWidth() + 4;
			this.button(new ButtonGeneric(x, y, -1, 20, StringUtils.translate("logisticmatica.gui.share.decline")),
					new Listener(Action.DECLINE, this, null));
			return y + 28;
		}

		if (project.can(SharePermission.VIEW)) {
			boolean loaded = this.sharing.isLoaded(project.id());
			boolean focused = this.sharing.isFocused(project.id());
			this.label(12, y, focused ? 0xFF55FF55 : loaded ? 0xFF55FFFF : 0xFFFFAA00, StringUtils.translate(focused
					? "logisticmatica.gui.share.here.focused" : loaded ? "logisticmatica.gui.share.here.loaded"
					: "logisticmatica.gui.share.here.not_loaded"));
			y += 16;

			// The one thing most players come here for: start working on the project.
			int x = 12;
			if (!loaded) x = this.action(x, y, "download_focus", Action.DOWNLOAD_FOCUS, true);
			else if (!focused) x = this.action(x, y, "focus", Action.FOCUS, true);
			this.action(x, y, "notifications", Action.NOTIFICATIONS, true);
			y += 30;

			this.label(12, y, 0xFFAAAAAA, StringUtils.translate("logisticmatica.gui.share.files"));
			y += 12;
			x = 12;
			if (loaded) x = this.action(x, y, "open_placement", Action.OPEN_PLACEMENT, true);
			x = this.action(x, y, "download", Action.DOWNLOAD, true);
			x = this.action(x, y, "local_copy", Action.LOCAL_COPY, true);
			if (project.can(SharePermission.UPDATE_SCHEMATIC)) this.action(x, y, "replace", Action.REPLACE, true);
			y += 28;
		} else {
			this.label(12, y, 0xFFFFAA00, StringUtils.translate("logisticmatica.gui.share.no_project_access"));
			y += 20;
		}

		if (project.can(SharePermission.MANAGE_PERMISSIONS)) {
			y += 4;
			this.label(12, y + 5, 0xFFFFAA00, StringUtils.translate("logisticmatica.gui.share.server_access_current",
					accessName(project.publicAccess())));
			ButtonGeneric access = new ButtonGeneric(Math.max(220, this.getStringWidth(StringUtils.translate(
					"logisticmatica.gui.share.server_access_current", accessName(project.publicAccess()))) + 28), y, -1, 20,
					StringUtils.translate("logisticmatica.gui.share.change_access"));
			access.setHoverStrings("logisticmatica.gui.share.access.description");
			this.button(access, new Listener(Action.PUBLIC_ACCESS, this, null));
			y += 24;
			y = this.wrapped(16, y, width, 0xFFAAAAAA, StringUtils.translate(accessDescriptionKey(project.publicAccess())));
		}

		UUID self = self();
		boolean owner = self != null && project.ownerId().equals(self);
		if (!owner && !project.member()) {
			y += 4;
			this.label(12, y, 0xFFFFAA00, StringUtils.translate(project.accessRequested()
					? "logisticmatica.gui.share.request_pending" : "logisticmatica.gui.share.request_access_label"));
			y += 14;
			if (project.accessRequested()) {
				this.action(12, y, "cancel_request", Action.CANCEL_REQUEST, true);
				y += 28;
			} else {
				y = this.requestRoleSelector(y);
				String role = ShareRoles.role(this.requestPermissions);
				y = this.wrapped(16, y, width, 0xFFAAAAAA, StringUtils.translate(requestRoleSummaryKey(this.requestPermissions)));
				this.action(12, y, "request_access", Action.REQUEST_ACCESS, true,
						StringUtils.translate("logisticmatica.gui.share.request_access_as", role));
				y += 28;
			}
		}
		return y;
	}

	private int members(SharedProjectView project, int y) {
		if (project.can(SharePermission.INVITE)) {
			this.action(12, y, "choose_player", Action.CHOOSE_PLAYER, true);
			y += 28;
		}
		boolean canManage = project.can(SharePermission.MANAGE_PERMISSIONS);
		UUID self = self();
		boolean owner = self != null && project.ownerId().equals(self);
		for (SharedMemberView member : project.members()) {
			boolean isOwner = member.playerId().equals(project.ownerId());
			String suffix = member.accessRequested() ? StringUtils.translate("logisticmatica.gui.share.member.requested")
					: member.accepted() ? "" : StringUtils.translate("logisticmatica.gui.share.member.invited");
			this.label(16, y + 5, 0xFFFFFFFF, member.playerName() + suffix);
			String role = isOwner ? StringUtils.translate("logisticmatica.gui.share.role.owner")
					: ShareRoles.role(member.permissions());
			// Managers are protected from other managers (W9): only the owner or an admin may change them.
			boolean protectedMember = (member.permissions() & SharePermission.OWNER_ONLY_GRANTS) != 0
					&& !elevated(project);
			boolean editable = canManage && !isOwner && !protectedMember;
			int roleX = Math.max(180, this.getStringWidth(member.playerName() + suffix) + 28);
			ButtonGeneric roleButton = new ButtonGeneric(roleX, y, 100, 20, role);
			roleButton.setEnabled(editable);
			roleButton.setHoverStrings(isOwner ? "logisticmatica.gui.share.role.owner.description"
					: protectedMember ? "logisticmatica.gui.share.role.protected.description"
					: GuiPlayerPicker.roleDescriptionKey(member.permissions()));
			this.button(roleButton, new Listener(Action.MEMBER_ROLE, this, member.playerId()));
			int x = roleX + 104;
			if (editable) {
				if (member.accessRequested()) {
					x += this.button(new ButtonGeneric(x, y, -1, 20, StringUtils.translate("logisticmatica.gui.share.approve")),
							new Listener(Action.APPROVE_ACCESS, this, member.playerId())).getWidth() + 4;
					this.button(new ButtonGeneric(x, y, -1, 20, StringUtils.translate("logisticmatica.gui.share.decline")),
							new Listener(Action.DECLINE_ACCESS, this, member.playerId()));
				} else {
					this.button(new ButtonGeneric(x, y, -1, 20, StringUtils.translate("logisticmatica.gui.share.remove")),
							new Listener(Action.REMOVE_MEMBER, this, member.playerId()));
				}
			}
			y += 22;
		}
		if (project.members().isEmpty()) {
			this.label(16, y, 0xFFAAAAAA, StringUtils.translate("logisticmatica.gui.share.members.none"));
			y += 14;
		}
		return y;
	}

	private int containers(SharedProjectView project, int y) {
		int width = this.textWidth();
		this.label(12, y, 0xFFFFFFFF, StringUtils.translate("logisticmatica.gui.share.containers.count",
				project.containerCount()));
		y += 16;
		int[] counts = new int[ContainerSyncStatus.values().length];
		for (var pos : ContainerTracker.getInstance().markedFor(ContainerTracker.projectKey(project.id()))) {
			counts[ContainerTracker.getInstance().getSyncStatus(pos).ordinal()]++;
		}
		if (Arrays.stream(counts).sum() > 0) {
			for (ContainerSyncStatus status : ContainerSyncStatus.values()) {
				if (counts[status.ordinal()] == 0) continue;
				this.label(16, y, 0xFFAAAAAA, StringUtils.translate("logisticmatica.gui.container.status."
						+ status.name().toLowerCase(Locale.ROOT)) + ": " + counts[status.ordinal()]);
				y += 12;
			}
			y += 4;
		} else if (project.containerCount() > 0) {
			y = this.wrapped(16, y, width, 0xFFAAAAAA, StringUtils.translate("logisticmatica.gui.share.containers.not_here"));
		}
		this.action(12, y, "open_containers", Action.OPEN_CONTAINERS, true);
		y += 26;
		y = this.wrapped(16, y, width, 0xFFAAAAAA, StringUtils.translate("logisticmatica.gui.share.containers.help",
				com.logisticmatica.client.config.Configs.Hotkeys.MARK_CONTAINER.getKeybind().getKeysDisplayString(),
				com.logisticmatica.client.config.Configs.Hotkeys.MARK_AREA.getKeybind().getKeysDisplayString()));
		return y;
	}

	private int history(SharedProjectView project, int y) {
		if (!this.activityRequested) {
			this.activityRequested = true;
			this.sharing.requestActivity(project.id());
		}
		this.action(12, y, "refresh_history", Action.REFRESH_HISTORY, true);
		y += 26;
		SharedActivityLog log = this.sharing.activityLog(project.id());
		if (log == null) {
			this.label(12, y, 0xFFAAAAAA, StringUtils.translate("logisticmatica.gui.share.history.loading"));
			return y + 14;
		}
		int width = this.textWidth();
		if (!log.contributions().isEmpty()) {
			this.label(12, y, 0xFFFFAA00, StringUtils.translate("logisticmatica.gui.share.contributions"));
			y += 14;
			for (SharedContributionView contribution : log.contributions()) {
				this.label(16, y, 0xFFFFFFFF, StringUtils.translate("logisticmatica.gui.share.contribution_line",
						contribution.playerName(), MaterialAmounts.format(contribution.deposited()),
						MaterialAmounts.format(contribution.withdrawn())));
				y += 12;
			}
			y += 8;
		}
		this.label(12, y, 0xFFFFAA00, StringUtils.translate("logisticmatica.gui.share.history"));
		y += 14;
		if (log.entries().isEmpty()) {
			this.label(16, y, 0xFFAAAAAA, StringUtils.translate("logisticmatica.gui.share.history.empty"));
			return y + 14;
		}
		for (SharedActivityEntry entry : log.entries()) {
			String time = ActivityFormatter.time(entry.timeEpochMillis());
			this.label(16, y, 0xFF888888, time);
			y = this.wrapped(16 + this.getStringWidth(time) + 6, y, width - this.getStringWidth(time) - 10, 0xFFFFFFFF,
					ActivityFormatter.describe(entry)) - 2;
		}
		return y;
	}

	private int assignments(SharedProjectView project, int y) {
		boolean canManage = project.can(SharePermission.MANAGE_ASSIGNMENTS);
		int x = 12;
		if (canManage) {
			x = this.action(x, y, "new_assignment", Action.NEW_ASSIGNMENT, true);
			boolean anyDone = project.assignments().stream().anyMatch(SharedAssignmentView::complete);
			this.action(x, y, "clear_done_assignments", Action.CLEAR_DONE, anyDone);
			y += 26;
		}
		y = this.wrapped(16, y, this.textWidth(), 0xFFAAAAAA,
				StringUtils.translate("logisticmatica.gui.share.assignments.help"));
		if (project.assignments().isEmpty()) {
			this.label(16, y, 0xFFAAAAAA, StringUtils.translate("logisticmatica.gui.share.assignments.none"));
			return y + 14;
		}
		for (SharedAssignmentView assignment : project.assignments()) {
			String item = ActivityFormatter.itemName(assignment.itemId());
			String line = StringUtils.translate("logisticmatica.gui.share.assignment_line", item,
					assignment.assigneeName(), MaterialAmounts.format(assignment.delivered()),
					MaterialAmounts.format(assignment.amount()));
			int color = assignment.complete() ? 0xFF55FF55 : 0xFFFFFFFF;
			this.label(16, y + 5, color, line);
			if (canManage) {
				int bx = Math.max(260, this.getStringWidth(line) + 28);
				bx += this.button(new ButtonGeneric(bx, y, -1, 20, StringUtils.translate("logisticmatica.gui.share.edit")),
						new Listener(Action.EDIT_ASSIGNMENT, this, assignment.id())).getWidth() + 4;
				this.button(new ButtonGeneric(bx, y, -1, 20, StringUtils.translate("logisticmatica.gui.share.remove")),
						new Listener(Action.REMOVE_ASSIGNMENT, this, assignment.id()));
			}
			y += 22;
		}
		return y;
	}

	private void footer(SharedProjectView project) {
		UUID self = self();
		boolean owner = self != null && project.ownerId().equals(self);
		boolean canDelete = project.can(SharePermission.DELETE);
		int x = 12;
		if (canDelete || (project.member() && !owner)) {
			String label = StringUtils.translate(canDelete && owner ? "logisticmatica.gui.share.delete"
					: canDelete ? "logisticmatica.gui.share.delete_admin" : "logisticmatica.gui.share.leave");
			ButtonGeneric destructive = new ButtonGeneric(x, this.getScreenHeight() - 34, -1, 20, label);
			destructive.setHoverStrings(canDelete && owner ? "logisticmatica.gui.share.end_sharing.description"
					: canDelete ? "logisticmatica.gui.share.delete_admin.description" : "logisticmatica.gui.share.leave.description");
			this.addButton(destructive, new Listener(canDelete ? Action.END_SHARING : Action.LEAVE, this, null));
			x += destructive.getWidth() + 4;
		}
		ButtonGeneric help = new ButtonGeneric(x, this.getScreenHeight() - 34, -1, 20,
				StringUtils.translate("logisticmatica.gui.share.help"));
		this.addButton(help, new Listener(Action.HELP, this, null));

		String back = StringUtils.translate("logisticmatica.gui.button.back");
		this.addButton(new ButtonGeneric(this.getScreenWidth() - this.getStringWidth(back) - 30,
				this.getScreenHeight() - 34, this.getStringWidth(back) + 20, 20, back),
				new Listener(Action.BACK, this, null));
	}

	// ------------------------------------------------------------------ helpers

	private int textWidth() {
		return Math.max(160, this.getScreenWidth() - 40);
	}

	/** Owner or server administrator: the only ones who may hand out or change manager rights (W9). */
	static boolean elevated(SharedProjectView project) {
		UUID self = self();
		return (self != null && project.ownerId().equals(self)) || (!project.member() && project.can(SharePermission.DELETE));
	}

	@Nullable
	private static UUID self() {
		return Minecraft.getInstance().player != null ? Minecraft.getInstance().player.getUUID() : null;
	}

	private int action(int x, int y, String key, Action action, boolean enabled) {
		return this.action(x, y, key, action, enabled, StringUtils.translate("logisticmatica.gui.share." + key));
	}

	private int action(int x, int y, String key, Action action, boolean enabled, String label) {
		ButtonGeneric button = new ButtonGeneric(x, y, -1, 20, label);
		button.setEnabled(enabled);
		button.setHoverStrings("logisticmatica.gui.share." + key + ".description");
		this.button(button, new Listener(action, this, null));
		return x + button.getWidth() + 4;
	}

	private int requestRoleSelector(int y) {
		int x = 12;
		int right = this.getScreenWidth() - 12;
		for (int i = 0; i < ROLES.length; i++) {
			int permissions = ROLES[i];
			boolean selected = permissions == this.requestPermissions;
			String role = ShareRoles.role(permissions);
			String label = StringUtils.translate(selected ? "logisticmatica.gui.share.request_role.selected_option"
					: "logisticmatica.gui.share.request_role.option", i + 1, role);
			ButtonGeneric probe = new ButtonGeneric(x, y, -1, 20, label);
			if (x > 12 && x + probe.getWidth() > right) {
				x = 12;
				y += 24;
			}
			ButtonGeneric button = new ButtonGeneric(x, y, -1, 20, label);
			button.setEnabled(!selected);
			button.setHoverStrings(GuiPlayerPicker.roleDescriptionKey(permissions));
			this.button(button, new RequestRoleListener(this, permissions));
			x += button.getWidth() + 4;
		}
		return y + 24;
	}

	@Override public void refreshSharing() { this.initGui(); }

	private static String requestRoleSummaryKey(int permissions) {
		if (permissions == SharePermission.VIEWER) return "logisticmatica.gui.share.request_role.viewer.summary";
		if (permissions == SharePermission.EDITOR) return "logisticmatica.gui.share.request_role.editor.summary";
		if (permissions == SharePermission.MANAGER) return "logisticmatica.gui.share.request_role.manager.summary";
		return "logisticmatica.gui.share.request_role.builder.summary";
	}

	private static String accessName(ShareAccess access) {
		return StringUtils.translate("logisticmatica.gui.share.access." + access.name().toLowerCase(Locale.ROOT));
	}

	private static String accessDescriptionKey(ShareAccess access) {
		return "logisticmatica.gui.share.access." + access.name().toLowerCase(Locale.ROOT) + ".description";
	}

	@Nullable
	private SharedMemberView member(UUID playerId) {
		SharedProjectView project = this.sharing.project(this.projectId);
		if (project == null) return null;
		for (SharedMemberView member : project.members()) {
			if (member.playerId().equals(playerId)) return member;
		}
		return null;
	}

	private void confirm(String titleKey, String messageKey, Runnable action, Object... args) {
		GuiConfirmAction confirm = new GuiConfirmAction(320, titleKey, new IConfirmationListener() {
			@Override public boolean onActionConfirmed() {
				action.run();
				return true;
			}

			@Override public boolean onActionCancelled() {
				return true;
			}
		}, this, messageKey, args);
		GuiBase.openGui(confirm);
	}

	private enum Action {
		DOWNLOAD_FOCUS, FOCUS, OPEN_PLACEMENT, DOWNLOAD, LOCAL_COPY, REPLACE, HELP, NOTIFICATIONS,
		ACCEPT, DECLINE, PUBLIC_ACCESS, PROJECT_STATUS,
		REQUEST_ACCESS, CANCEL_REQUEST, CHOOSE_PLAYER,
		MEMBER_ROLE, APPROVE_ACCESS, DECLINE_ACCESS, REMOVE_MEMBER, END_SHARING, LEAVE, BACK,
		OPEN_CONTAINERS, REFRESH_HISTORY, NEW_ASSIGNMENT, EDIT_ASSIGNMENT, REMOVE_ASSIGNMENT, CLEAR_DONE
	}

	private record TabListener(GuiSharedProjectDetails gui, Tab tab) implements IButtonActionListener {
		@Override public void actionPerformedWithButton(ButtonBase button, int mouseButton) {
			this.gui.tab = this.tab;
			this.gui.scroll = 0;
			if (this.tab == Tab.HISTORY) this.gui.activityRequested = false;
			this.gui.initGui();
		}
	}

	private record Listener(Action action, GuiSharedProjectDetails gui, @Nullable UUID targetId)
			implements IButtonActionListener {
		@Override public void actionPerformedWithButton(ButtonBase button, int mouseButton) {
			GuiSharedProjectDetails gui = this.gui;
			UUID projectId = gui.projectId;
			SharedProjectView project = gui.sharing.project(projectId);
			switch (this.action) {
				case DOWNLOAD_FOCUS -> gui.sharing.downloadAndFocus(projectId);
				case FOCUS -> gui.sharing.focusProject(projectId);
				case OPEN_PLACEMENT -> {
					var placement = gui.sharing.placement(projectId);
					if (placement != null) {
						GuiPlacementConfiguration placementGui = new GuiPlacementConfiguration(placement);
						placementGui.setParent(gui);
						GuiBase.openGui(placementGui);
					}
				}
				case DOWNLOAD -> gui.sharing.download(projectId);
				case LOCAL_COPY -> gui.sharing.exportLocalCopy(projectId);
				case REPLACE -> {
					GuiPlacementPicker picker = new GuiPlacementPicker(GuiPlacementPicker.Mode.REPLACE, projectId);
					picker.setParent(gui);
					GuiBase.openGui(picker);
				}
				case HELP -> {
					GuiSharingHelp help = new GuiSharingHelp();
					help.setParent(gui);
					GuiBase.openGui(help);
				}
				case NOTIFICATIONS -> {
					if (project != null) {
						GuiProjectNotifications notifications = new GuiProjectNotifications(project.id(), project.name());
						notifications.setParent(gui);
						GuiBase.openGui(notifications);
					}
				}
				case ACCEPT -> gui.sharing.respondToInvite(projectId, true);
				case DECLINE -> gui.sharing.respondToInvite(projectId, false);
				case PUBLIC_ACCESS -> {
					if (project == null) return;
					GuiOptionPicker<ShareAccess> picker = new GuiOptionPicker<>(
							StringUtils.translate("logisticmatica.gui.title.pick_access", project.name()),
							Arrays.asList(ShareAccess.values()), project.publicAccess(),
							GuiSharedProjectDetails::accessName,
							access -> StringUtils.translate(accessDescriptionKey(access)),
							access -> gui.sharing.setPublicAccess(projectId, access));
					picker.setParent(gui);
					GuiBase.openGui(picker);
				}
				case PROJECT_STATUS -> {
					if (project == null) return;
					GuiOptionPicker<ProjectStatus> picker = new GuiOptionPicker<>(
							StringUtils.translate("logisticmatica.gui.title.pick_status", project.name()),
							Arrays.asList(ProjectStatus.values()), project.status(),
							ProjectStatusPresentation::label,
							status -> StringUtils.translate(status.descriptionKey()),
							status -> gui.sharing.setProjectStatus(projectId, status));
					picker.setParent(gui);
					GuiBase.openGui(picker);
				}
				case REQUEST_ACCESS -> gui.sharing.requestAccess(projectId, gui.requestPermissions);
				case CANCEL_REQUEST -> gui.sharing.leave(projectId);
				case CHOOSE_PLAYER -> {
					GuiPlayerPicker picker = new GuiPlayerPicker(projectId, gui.invitePermissions);
					picker.setParent(gui);
					GuiBase.openGui(picker);
				}
				case MEMBER_ROLE -> {
					SharedMemberView member = this.targetId != null ? gui.member(this.targetId) : null;
					if (member != null) {
						GuiMemberPermissions permissions = new GuiMemberPermissions(projectId, member.playerId(),
								member.permissions());
						permissions.setParent(gui);
						GuiBase.openGui(permissions);
					}
				}
				case APPROVE_ACCESS, DECLINE_ACCESS -> {
					SharedMemberView member = this.targetId != null ? gui.member(this.targetId) : null;
					if (member != null) {
						gui.sharing.respondToAccessRequest(projectId, member.playerId(),
								this.action == Action.APPROVE_ACCESS, member.permissions());
					}
				}
				case REMOVE_MEMBER -> {
					SharedMemberView member = this.targetId != null ? gui.member(this.targetId) : null;
					if (member != null) {
						gui.confirm("logisticmatica.gui.title.confirm_remove_member",
								"logisticmatica.gui.share.confirm_remove_member",
								() -> gui.sharing.removeMember(projectId, member.playerId()), member.playerName());
					}
				}
				case END_SHARING -> {
					if (project != null) {
						gui.confirm("logisticmatica.gui.title.confirm_delete", "logisticmatica.gui.share.confirm_delete_project",
								() -> gui.sharing.endSharing(projectId), project.name());
					}
				}
				case LEAVE -> {
					if (project != null) {
						gui.confirm("logisticmatica.gui.title.confirm_leave", "logisticmatica.gui.share.confirm_leave",
								() -> gui.sharing.leave(projectId), project.name());
					}
				}
				case BACK -> GuiBase.openGui(gui.getParent());
				case OPEN_CONTAINERS -> {
					GuiContainerOverview overview = new GuiContainerOverview(ContainerTracker.projectKey(projectId));
					overview.setParent(gui);
					GuiBase.openGui(overview);
				}
				case REFRESH_HISTORY -> {
					gui.sharing.requestActivity(projectId);
					com.logisticmatica.client.notify.Notify.show(fi.dy.masa.malilib.gui.Message.MessageType.INFO,
							"logisticmatica.gui.share.history.refreshing");
				}
				case NEW_ASSIGNMENT, EDIT_ASSIGNMENT -> {
					SharedAssignmentView existing = null;
					if (project != null && this.targetId != null) {
						for (SharedAssignmentView assignment : project.assignments()) {
							if (assignment.id().equals(this.targetId)) existing = assignment;
						}
					}
					GuiAssignmentEditor editor = new GuiAssignmentEditor(projectId, existing);
					editor.setParent(gui);
					GuiBase.openGui(editor);
				}
				case REMOVE_ASSIGNMENT -> {
					if (this.targetId != null) gui.sharing.removeAssignment(projectId, this.targetId);
				}
				case CLEAR_DONE -> gui.sharing.removeAssignment(projectId, null);
			}
		}
	}

	private record RequestRoleListener(GuiSharedProjectDetails gui, int permissions) implements IButtonActionListener {
		@Override public void actionPerformedWithButton(ButtonBase button, int mouseButton) {
			this.gui.requestPermissions = this.permissions;
			this.gui.initGui();
		}
	}
}
