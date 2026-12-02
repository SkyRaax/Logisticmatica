package com.logisticmatica.client.gui;

import java.util.Locale;
import java.util.UUID;

import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.button.ButtonBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.gui.button.IButtonActionListener;
import fi.dy.masa.malilib.util.StringUtils;

import com.logisticmatica.client.share.ClientShareManager;
import com.logisticmatica.share.SharePermission;
import com.logisticmatica.share.SharedMemberView;
import com.logisticmatica.share.SharedProjectView;

/** Granular capability editor for one member of one shared placement. */
public class GuiMemberPermissions extends GuiScrolling implements SharingRefreshable {
	private final ClientShareManager sharing = ClientShareManager.getInstance();
	private final UUID projectId;
	private final UUID memberId;
	private int permissions;
	private int serverPermissions;

	public GuiMemberPermissions(UUID projectId, UUID memberId, int permissions) {
		this.projectId = projectId;
		this.memberId = memberId;
		this.permissions = SharePermission.sanitize(permissions) | SharePermission.VIEW.mask();
		this.serverPermissions = this.permissions;
		this.useTitleHierarchy = false;
	}

	@Override
	public void initGui() {
		super.initGui();
		SharedProjectView project = this.sharing.project(this.projectId);
		SharedMemberView member = findMember(project, this.memberId);
		if (project == null || member == null) {
			GuiBase.openGui(this.getParent());
			return;
		}
		this.title = StringUtils.translate("logisticmatica.gui.title.member_permissions", member.playerName());
		boolean elevated = GuiSharedProjectDetails.elevated(project);
		this.beginContent(30, this.getScreenHeight() - 40);
		int x = 12;
		int y = 30;
		for (int preset : new int[] { SharePermission.VIEWER, SharePermission.BUILDER,
				SharePermission.EDITOR, SharePermission.MANAGER }) {
			ButtonGeneric role = new ButtonGeneric(x, y, -1, 20, ShareRoles.role(preset));
			role.setHoverStrings(GuiPlayerPicker.roleDescriptionKey(preset));
			role.setEnabled(elevated || (preset & SharePermission.OWNER_ONLY_GRANTS) == 0);
			this.button(role, new PresetListener(preset, this));
			x += role.getWidth() + 4;
		}
		ButtonGeneric help = new ButtonGeneric(x, y, -1, 20,
				StringUtils.translate("logisticmatica.gui.share.explain_roles"));
		this.button(help, (button, mouseButton) -> {
			GuiSharingHelp screen = new GuiSharingHelp();
			screen.setParent(this);
			GuiBase.openGui(screen);
		});
		y += 28;
		y = this.wrapped(12, y, Math.max(160, this.getScreenWidth() - 40), 0xFFFFAA00,
				StringUtils.translate("logisticmatica.gui.share.roles_world_note"));
		if (!elevated) {
			y = this.wrapped(12, y, Math.max(160, this.getScreenWidth() - 40), 0xFFAAAAAA,
					StringUtils.translate("logisticmatica.gui.share.owner_only_note"));
		}
		y += 4;

		x = 12;
		for (SharePermission permission : SharePermission.values()) {
			String name = StringUtils.translate("logisticmatica.gui.share.permission."
					+ permission.name().toLowerCase(Locale.ROOT));
			String descriptionKey = "logisticmatica.gui.share.permission."
					+ permission.name().toLowerCase(Locale.ROOT) + ".description";
			String state = StringUtils.translate(permission.isIn(this.permissions)
					? "logisticmatica.gui.share.permission.on" : "logisticmatica.gui.share.permission.off");
			ButtonGeneric toggle = new ButtonGeneric(x, y, 230, 20, name + ": " + state);
			toggle.setEnabled(permission != SharePermission.VIEW
					&& (elevated || (permission.mask() & SharePermission.OWNER_ONLY_GRANTS) == 0));
			toggle.setHoverStrings(descriptionKey);
			this.button(toggle, new Listener(permission, this));
			// The description goes next to the button when there is room, otherwise below it.
			String description = StringUtils.translate(descriptionKey);
			int besideWidth = this.getScreenWidth() - 260;
			if (besideWidth >= this.getStringWidth(description)) {
				this.label(250, y + 5, 0xFFAAAAAA, description);
				y += 23;
			} else {
				y = this.wrapped(20, y + 22, Math.max(160, this.getScreenWidth() - 40), 0xFFAAAAAA, description) + 2;
			}
		}

		ButtonGeneric apply = new ButtonGeneric(12, this.getScreenHeight() - 34, -1, 20,
				StringUtils.translate("logisticmatica.gui.share.apply_permissions"));
		this.addButton(apply, new ApplyListener(this));
		String back = StringUtils.translate("logisticmatica.gui.button.back");
		ButtonGeneric backButton = new ButtonGeneric(this.getScreenWidth() - this.getStringWidth(back) - 30,
				this.getScreenHeight() - 34, this.getStringWidth(back) + 20, 20, back);
		this.addButton(backButton, (button, mouseButton) -> GuiBase.openGui(this.getParent()));
		this.endContent();
	}

	@Override public void refreshSharing() {
		SharedMemberView member = findMember(this.sharing.project(this.projectId), this.memberId);
		if (member != null && member.permissions() != this.serverPermissions) {
			this.permissions = member.permissions();
			this.serverPermissions = member.permissions();
		}
		this.initGui();
	}

	private static SharedMemberView findMember(SharedProjectView project, UUID id) {
		if (project == null) return null;
		for (SharedMemberView member : project.members()) if (member.playerId().equals(id)) return member;
		return null;
	}

	private record PresetListener(int permissions, GuiMemberPermissions gui)
			implements IButtonActionListener {
		@Override public void actionPerformedWithButton(ButtonBase button, int mouseButton) {
			this.gui.permissions = this.permissions;
			this.gui.initGui();
		}
	}

	private record Listener(SharePermission permission, GuiMemberPermissions gui)
			implements IButtonActionListener {
		@Override public void actionPerformedWithButton(ButtonBase button, int mouseButton) {
			this.gui.permissions ^= this.permission.mask();
			this.gui.permissions |= SharePermission.VIEW.mask();
			this.gui.initGui();
		}
	}

	private record ApplyListener(GuiMemberPermissions gui) implements IButtonActionListener {
		@Override public void actionPerformedWithButton(ButtonBase button, int mouseButton) {
			this.gui.sharing.setPermissions(this.gui.projectId, this.gui.memberId, this.gui.permissions);
			GuiBase.openGui(this.gui.getParent());
		}
	}
}
