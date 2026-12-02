package com.logisticmatica.client;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import fi.dy.masa.malilib.gui.Message.MessageType;
import fi.dy.masa.malilib.hotkeys.IHotkeyCallback;
import fi.dy.masa.malilib.hotkeys.IKeybind;
import fi.dy.masa.malilib.hotkeys.KeyAction;
import fi.dy.masa.malilib.util.InventoryUtils;

import fi.dy.masa.litematica.schematic.LitematicaSchematic;

import com.logisticmatica.client.share.ClientShareManager;
import com.logisticmatica.client.notify.Notify;

/**
 * Hotkey callback: mark/unmark the container the player is looking at. Uses the vanilla crosshair
 * ({@link Minecraft#hitResult}) to find the real-world block, checks it is a container via
 * MaLiLib's {@link InventoryUtils#getInventory}, and toggles it in the {@link ContainerTracker}.
 */
public class MarkContainerCallback implements IHotkeyCallback {
	@Override
	public boolean onKeyAction(KeyAction action, IKeybind key) {
		Minecraft mc = Minecraft.getInstance();

		if (mc.level == null || mc.player == null) {
			return false;
		}

		if (!(mc.hitResult instanceof BlockHitResult blockHit) || blockHit.getType() != HitResult.Type.BLOCK) {
			Notify.show(MessageType.WARNING, "logisticmatica.message.mark.no_target");
			return true;
		}

		BlockPos pos = blockHit.getBlockPos();
		Container container = InventoryUtils.getInventory(mc.level, pos);

		if (container == null) {
			Notify.show(MessageType.WARNING, "logisticmatica.message.mark.not_a_container");
			return true;
		}

		// Containers are bound to a schematic, so one must be focused to mark for.
		LitematicaSchematic focused = FocusState.getSchematic();
		if (focused == null) {
			Notify.show(MessageType.WARNING, "logisticmatica.message.mark.no_focus");
			return true;
		}

		// Treat a double chest as one unit: toggle its canonical (representative) block.
		BlockPos canonical = ContainerBlocks.canonical(mc.level, pos);
		if (ClientShareManager.getInstance().toggleContainerFor(FocusState.getPlacement(), focused, canonical)) {
			return true;
		}
		ContainerTracker tracker = ContainerTracker.getInstance();
		String focusedKey = SchematicKey.of(focused);
		String previousKey = tracker.schematicKeyOf(canonical);
		if (previousKey != null && !previousKey.equals(focusedKey) && !tracker.isServerBinding(canonical)) {
			// Bound to another schematic: move it over instead of unmarking it (U6).
			tracker.mark(focusedKey, canonical);
			tracker.save();
			Notify.show(MessageType.SUCCESS, "logisticmatica.message.mark.moved",
					SchematicKey.displayName(previousKey));
			return true;
		}
		boolean nowMarked = tracker.toggle(focusedKey, canonical);
		tracker.save();

		Notify.show(MessageType.SUCCESS,
				nowMarked ? "logisticmatica.message.mark.marked" : "logisticmatica.message.mark.unmarked");
		return true;
	}
}
