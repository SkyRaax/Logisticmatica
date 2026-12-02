package com.logisticmatica.client.gui;

import fi.dy.masa.malilib.util.StringUtils;

import com.logisticmatica.share.SharePermission;

/** Display names of the role presets. */
public final class ShareRoles {
	private ShareRoles() {}

	public static String role(int permissions) {
		if ((permissions & SharePermission.MANAGER) == SharePermission.MANAGER)
			return StringUtils.translate("logisticmatica.gui.share.role.manager");
		if ((permissions & SharePermission.EDITOR) == SharePermission.EDITOR)
			return StringUtils.translate("logisticmatica.gui.share.role.editor");
		if ((permissions & SharePermission.BUILDER) == SharePermission.BUILDER)
			return StringUtils.translate("logisticmatica.gui.share.role.builder");
		return StringUtils.translate("logisticmatica.gui.share.role.viewer");
	}
}
