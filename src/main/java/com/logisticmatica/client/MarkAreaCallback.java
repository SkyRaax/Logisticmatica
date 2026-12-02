package com.logisticmatica.client;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;

import fi.dy.masa.malilib.gui.Message.MessageType;
import fi.dy.masa.malilib.hotkeys.IHotkeyCallback;
import fi.dy.masa.malilib.hotkeys.IKeybind;
import fi.dy.masa.malilib.hotkeys.KeyAction;
import fi.dy.masa.malilib.util.StringUtils;

import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.schematic.LitematicaSchematic;
import fi.dy.masa.litematica.selection.AreaSelection;
import fi.dy.masa.litematica.selection.Box;

import com.logisticmatica.client.config.Configs;
import com.logisticmatica.client.share.ClientShareManager;
import com.logisticmatica.share.SharedProjectView;
import com.logisticmatica.client.notify.Notify;

/**
 * Hotkey: marks every container in an area for the focused schematic at once (F14). The area is the
 * current Litematica area selection when the player stands in or near it, otherwise a cube with the
 * configured radius around the player. Only loaded chunks are searched, via their block entities, so
 * even a large selection costs no block-by-block scan. Containers that are already marked stay marked.
 */
public class MarkAreaCallback implements IHotkeyCallback {
	/** The server accepts bulk marks within this distance; the client uses the same limit. */
	private static final int MAX_DISTANCE = 64;
	/** A Litematica selection is used only while the player stands in it or this close to it. */
	private static final int SELECTION_REACH = 16;

	@Override
	public boolean onKeyAction(KeyAction action, IKeybind key) {
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		if (level == null || mc.player == null) return false;

		LitematicaSchematic focused = FocusState.getSchematic();
		if (focused == null) {
			Notify.show(MessageType.WARNING, "logisticmatica.message.mark.no_focus");
			return true;
		}

		BlockPos center = mc.player.blockPosition();
		List<BlockPos[]> areas = selectionAreas(center);
		boolean fromSelection = !areas.isEmpty();
		if (!fromSelection) {
			int radius = com.logisticmatica.client.config.Configs.Generic.BULK_MARK_RADIUS.getIntegerValue();
			areas.add(new BlockPos[] {center.offset(-radius, -radius, -radius), center.offset(radius, radius, radius)});
		}

		Set<BlockPos> found = new LinkedHashSet<>();
		for (BlockPos[] area : areas) collect(level, area[0], area[1], center, found);
		String areaText = StringUtils.translate(fromSelection ? "logisticmatica.message.mark_area.selection"
				: "logisticmatica.message.mark_area.radius", Configs.Generic.BULK_MARK_RADIUS.getIntegerValue());
		if (found.isEmpty()) {
			Notify.show(MessageType.WARNING, "logisticmatica.message.mark_area.none", areaText);
			return true;
		}

		SharedProjectView project = FocusState.getPlacement() != null
				? ClientShareManager.getInstance().projectFor(FocusState.getPlacement())
				: ClientShareManager.getInstance().projectFor(focused);
		if (project != null) {
			UUID projectId = project.id();
			List<BlockPos> fresh = new ArrayList<>();
			for (BlockPos pos : found) {
				if (!projectId.equals(SchematicKey.projectId(ContainerTracker.getInstance().schematicKeyOf(pos)))) {
					fresh.add(pos);
				}
			}
			if (fresh.isEmpty()) {
				Notify.show(MessageType.INFO, "logisticmatica.message.mark_area.already");
				return true;
			}
			ClientShareManager.getInstance().markArea(projectId, fresh);
			Notify.show(MessageType.INFO, "logisticmatica.message.mark_area.sent", fresh.size());
			return true;
		}

		ContainerTracker tracker = ContainerTracker.getInstance();
		String schematicKey = SchematicKey.of(focused);
		int marked = 0;
		int moved = 0;
		for (BlockPos pos : found) {
			switch (tracker.mark(schematicKey, pos)) {
				case MARKED -> marked++;
				case MOVED -> moved++;
				case UNCHANGED -> { }
			}
		}
		if (marked + moved > 0) tracker.save();
		Notify.show(marked + moved > 0 ? MessageType.SUCCESS : MessageType.INFO,
				"logisticmatica.message.mark_area.done", marked, moved, areaText);
		return true;
	}

	/**
	 * Boxes of the current Litematica selection that the player stands in or close to; empty when
	 * there is none. Litematica's simple mode always has a selection, and an untouched one is a
	 * single block at 0,0,0, so single-block boxes are ignored.
	 */
	private static List<BlockPos[]> selectionAreas(BlockPos center) {
		List<BlockPos[]> areas = new ArrayList<>();
		AreaSelection selection = DataManager.getSelectionManager().getCurrentSelection();
		if (selection == null) return areas;
		for (Box box : selection.getAllSubRegionBoxes()) {
			BlockPos a = box.getPos1();
			BlockPos b = box.getPos2();
			if (a == null || b == null || a.equals(b)) continue;
			BlockPos min = new BlockPos(Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()), Math.min(a.getZ(), b.getZ()));
			BlockPos max = new BlockPos(Math.max(a.getX(), b.getX()), Math.max(a.getY(), b.getY()), Math.max(a.getZ(), b.getZ()));
			int dx = Math.max(0, Math.max(min.getX() - center.getX(), center.getX() - max.getX()));
			int dy = Math.max(0, Math.max(min.getY() - center.getY(), center.getY() - max.getY()));
			int dz = Math.max(0, Math.max(min.getZ() - center.getZ(), center.getZ() - max.getZ()));
			if (dx * dx + dy * dy + dz * dz <= SELECTION_REACH * SELECTION_REACH) areas.add(new BlockPos[] {min, max});
		}
		return areas;
	}

	private static void collect(ClientLevel level, BlockPos min, BlockPos max, BlockPos center, Set<BlockPos> out) {
		int minChunkX = min.getX() >> 4;
		int maxChunkX = max.getX() >> 4;
		int minChunkZ = min.getZ() >> 4;
		int maxChunkZ = max.getZ() >> 4;
		long maxDistanceSq = (long) MAX_DISTANCE * MAX_DISTANCE;
		for (int cx = minChunkX; cx <= maxChunkX; cx++) {
			for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
				LevelChunk chunk = level.getChunkSource().getChunk(cx, cz, false);
				if (chunk == null) continue;
				for (BlockEntity blockEntity : chunk.getBlockEntities().values()) {
					BlockPos pos = blockEntity.getBlockPos();
					if (!(blockEntity instanceof Container) || pos.getX() < min.getX() || pos.getX() > max.getX()
							|| pos.getY() < min.getY() || pos.getY() > max.getY()
							|| pos.getZ() < min.getZ() || pos.getZ() > max.getZ()
							|| pos.distSqr(center) > maxDistanceSq) continue;
					out.add(ContainerBlocks.canonical(level, pos));
				}
			}
		}
	}
}
