package com.logisticmatica.client.gui;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.GuiTextFieldGeneric;
import fi.dy.masa.malilib.gui.Message.MessageType;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.gui.wrappers.TextFieldType;
import fi.dy.masa.malilib.util.StringUtils;

import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.materials.MaterialListBase;
import fi.dy.masa.litematica.materials.MaterialListEntry;

import com.logisticmatica.client.MaterialAmounts;
import com.logisticmatica.client.MaterialView;
import com.logisticmatica.client.share.ActivityFormatter;
import com.logisticmatica.client.share.ClientShareManager;
import com.logisticmatica.share.ShareProtocol;
import com.logisticmatica.share.SharedAssignmentView;
import com.logisticmatica.share.SharedMemberView;
import com.logisticmatica.share.SharedProjectView;

/**
 * Creates or edits one delivery assignment (F9): which material, how many, and which member brings it.
 * When this project is focused, the still missing materials are offered as one-click suggestions.
 */
public class GuiAssignmentEditor extends GuiScrolling {
	private final ClientShareManager sharing = ClientShareManager.getInstance();
	private final UUID projectId;
	@Nullable private final UUID assignmentId;
	private String itemText;
	private String amountText;
	@Nullable private UUID assigneeId;

	public GuiAssignmentEditor(UUID projectId, @Nullable SharedAssignmentView existing) {
		this.projectId = projectId;
		this.useTitleHierarchy = false;
		this.assignmentId = existing != null ? existing.id() : null;
		this.itemText = existing != null ? existing.itemId() : "";
		this.amountText = existing != null ? Integer.toString(existing.amount()) : "";
		this.assigneeId = existing != null ? existing.assigneeId()
				: Minecraft.getInstance().player != null ? Minecraft.getInstance().player.getUUID() : null;
		this.title = StringUtils.translate(existing != null ? "logisticmatica.gui.title.edit_assignment"
				: "logisticmatica.gui.title.new_assignment");
	}

	@Override
	public void initGui() {
		super.initGui();
		SharedProjectView project = this.sharing.project(this.projectId);
		if (project == null) {
			GuiBase.openGui(this.getParent());
			return;
		}
		List<SharedMemberView> assignees = assignees(project);
		if (this.assigneeId == null || assignees.stream().noneMatch(m -> m.playerId().equals(this.assigneeId))) {
			this.assigneeId = assignees.isEmpty() ? null : assignees.getFirst().playerId();
		}

		int y = 28;
		String itemLabel = StringUtils.translate("logisticmatica.gui.assignment.item");
		this.addLabel(12, y + 4, this.getStringWidth(itemLabel), 12, 0xFFFFFFFF, itemLabel);
		GuiTextFieldGeneric item = new GuiTextFieldGeneric(110, y, 200, 16, this.font);
		item.setValueWrapper(this.itemText);
		this.addTextField(item, field -> {
			this.itemText = field.getValueWrapper();
			return true;
		}, TextFieldType.STRING);
		String resolved = this.resolvedItemName();
		this.addLabel(316, y + 4, this.getStringWidth(resolved), 12, 0xFFAAAAAA, resolved);
		y += 22;

		String amountLabel = StringUtils.translate("logisticmatica.gui.assignment.amount");
		this.addLabel(12, y + 4, this.getStringWidth(amountLabel), 12, 0xFFFFFFFF, amountLabel);
		GuiTextFieldGeneric amount = new GuiTextFieldGeneric(110, y, 80, 16, this.font);
		amount.setValueWrapper(this.amountText);
		this.addTextField(amount, field -> {
			this.amountText = field.getValueWrapper();
			return true;
		}, TextFieldType.INTEGER);
		y += 22;

		String assigneeLabel = StringUtils.translate("logisticmatica.gui.assignment.assignee");
		this.addLabel(12, y + 5, this.getStringWidth(assigneeLabel), 12, 0xFFFFFFFF, assigneeLabel);
		String assigneeName = assignees.stream().filter(m -> m.playerId().equals(this.assigneeId))
				.map(SharedMemberView::playerName).findFirst().orElse("-");
		ButtonGeneric assignee = new ButtonGeneric(110, y, 160, 20, assigneeName);
		assignee.setEnabled(assignees.size() > 1);
		assignee.setHoverStrings("logisticmatica.gui.assignment.assignee.description");
		this.addButton(assignee, (button, mouseButton) -> {
			int index = 0;
			for (int i = 0; i < assignees.size(); i++) if (assignees.get(i).playerId().equals(this.assigneeId)) index = i;
			int step = mouseButton == 1 ? -1 : 1;
			this.assigneeId = assignees.get(Math.floorMod(index + step, assignees.size())).playerId();
			this.initGui();
		});
		y += 28;

		this.beginContent(y + 14, this.getScreenHeight() - 40);
		List<MaterialListEntry> suggestions = this.suggestions();
		if (!suggestions.isEmpty()) {
			String hint = StringUtils.translate("logisticmatica.gui.assignment.suggestions");
			this.addLabel(12, y, this.getStringWidth(hint), 12, 0xFFFFAA00, hint);
			y += 14;
			int width = Math.min(360, this.getScreenWidth() - 40);
			for (MaterialListEntry entry : suggestions) {
				ItemStack stack = entry.getStack();
				int shortage = MaterialView.shortage(entry);
				String label = StringUtils.translate("logisticmatica.gui.assignment.suggestion",
						stack.getHoverName().getString(), MaterialAmounts.format(shortage, stack.getMaxStackSize()));
				String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
				this.button(new ButtonGeneric(12, y, width, 20, label), (button, mouseButton) -> {
					this.itemText = id;
					this.amountText = Integer.toString(shortage);
					this.initGui();
				});
				y += 22;
			}
		} else {
			y = this.wrapped(12, y, Math.max(160, this.getScreenWidth() - 40), 0xFFAAAAAA,
					StringUtils.translate("logisticmatica.gui.assignment.no_suggestions"));
		}

		String save = StringUtils.translate("logisticmatica.gui.assignment.save");
		ButtonGeneric saveButton = new ButtonGeneric(12, this.getScreenHeight() - 34, -1, 20, save);
		this.addButton(saveButton, (button, mouseButton) -> this.save());
		String back = StringUtils.translate("logisticmatica.gui.button.back");
		this.addButton(new ButtonGeneric(this.getScreenWidth() - this.getStringWidth(back) - 30,
				this.getScreenHeight() - 34, this.getStringWidth(back) + 20, 20, back),
				(button, mouseButton) -> GuiBase.openGui(this.getParent()));
		this.endContent();
	}

	private String resolvedItemName() {
		if (this.itemText.trim().isEmpty()) return StringUtils.translate("logisticmatica.gui.assignment.item_hint");
		String id = this.itemId();
		return id == null ? StringUtils.translate("logisticmatica.gui.assignment.unknown_item")
				: ActivityFormatter.itemName(id);
	}

	@Nullable
	private String itemId() {
		String raw = this.itemText.trim();
		if (raw.isEmpty()) return null;
		Identifier id = Identifier.tryParse(raw.contains(":") ? raw : "minecraft:" + raw);
		if (id == null) return null;
		var item = BuiltInRegistries.ITEM.getValue(id);
		return item == Items.AIR ? null : id.toString();
	}

	private void save() {
		String id = this.itemId();
		int amount;
		try {
			amount = Integer.parseInt(this.amountText.trim());
		} catch (NumberFormatException e) {
			amount = 0;
		}
		if (id == null) {
			com.logisticmatica.client.notify.Notify.show(MessageType.ERROR, "logisticmatica.gui.assignment.error.item");
			return;
		}
		if (amount <= 0) {
			com.logisticmatica.client.notify.Notify.show(MessageType.ERROR, "logisticmatica.gui.assignment.error.amount");
			return;
		}
		if (this.assigneeId == null) {
			com.logisticmatica.client.notify.Notify.show(MessageType.ERROR, "logisticmatica.gui.assignment.error.assignee");
			return;
		}
		this.sharing.setAssignment(this.projectId, this.assignmentId, id, amount, this.assigneeId);
		GuiBase.openGui(this.getParent());
	}

	/** Accepted members (the owner included) who can be given an assignment. */
	private static List<SharedMemberView> assignees(SharedProjectView project) {
		List<SharedMemberView> out = new ArrayList<>();
		for (SharedMemberView member : project.members()) {
			if (member.accepted() || member.playerId().equals(project.ownerId())) out.add(member);
		}
		return out;
	}

	/** Missing materials of this project's material list, largest shortage first. */
	private List<MaterialListEntry> suggestions() {
		if (!this.sharing.isFocused(this.projectId)) return List.of();
		MaterialListBase list = DataManager.getMaterialList();
		if (list == null) return List.of();
		List<MaterialListEntry> out = new ArrayList<>();
		for (MaterialListEntry entry : list.getMaterialsAll()) {
			if (MaterialView.shortage(entry) > 0) out.add(entry);
		}
		out.sort((a, b) -> Integer.compare(MaterialView.shortage(b), MaterialView.shortage(a)));
		return out.size() > ShareProtocol.MAX_ASSIGNMENTS_PER_PROJECT
				? out.subList(0, ShareProtocol.MAX_ASSIGNMENTS_PER_PROJECT) : out;
	}
}
