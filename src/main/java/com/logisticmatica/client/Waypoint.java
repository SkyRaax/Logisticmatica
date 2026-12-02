package com.logisticmatica.client;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;

import fi.dy.masa.malilib.gui.Message.MessageType;
import fi.dy.masa.malilib.util.InfoUtils;

import com.logisticmatica.client.notify.Notify;

/**
 * HUD guide to the nearest marked container that holds one material (F11). The target is looked up
 * again once a second, so it follows the player and moves on when a chest runs empty.
 */
public final class Waypoint {
	private static final String[] ARROWS = {"↑", "↗", "→", "↘", "↓", "↙", "←", "↖"};
	private static final long REFRESH_MILLIS = 1_000L;

	@Nullable private static ItemStack item;
	@Nullable private static BlockPos target;
	private static long nextRefreshMillis;

	private Waypoint() {}

	/** Starts guiding to {@code stack}; returns false when no marked container holds it. */
	public static boolean set(ItemStack stack) {
		MaterialLocations.Location nearest = MaterialLocations.find(stack).nearest();
		if (nearest == null) {
			clear();
			return false;
		}
		item = stack.copyWithCount(1);
		target = nearest.pos();
		nextRefreshMillis = System.currentTimeMillis() + REFRESH_MILLIS;
		return true;
	}

	public static void clear() {
		item = null;
		target = null;
	}

	public static boolean active() {
		return item != null && target != null;
	}

	@Nullable
	public static ItemStack item() {
		return item;
	}

	@Nullable
	public static BlockPos target() {
		refresh();
		return target;
	}

	private static void refresh() {
		ItemStack current = item;
		if (current == null || System.currentTimeMillis() < nextRefreshMillis) return;
		nextRefreshMillis = System.currentTimeMillis() + REFRESH_MILLIS;
		MaterialLocations.Location nearest = MaterialLocations.find(current).nearest();
		if (nearest == null) {
			InfoUtils.printActionbarMessage("logisticmatica.message.waypoint.gone", current.getHoverName().getString());
			clear();
		} else {
			target = nearest.pos();
		}
	}

	/** Arrow relative to where the player looks, e.g. "↗". */
	public static String arrow(BlockPos pos) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) return "";
		double dx = pos.getX() + 0.5 - mc.player.getX();
		double dz = pos.getZ() + 0.5 - mc.player.getZ();
		float targetYaw = (float) (Math.toDegrees(Math.atan2(-dx, dz)));
		float relative = Mth.wrapDegrees(targetYaw - mc.player.getYRot());
		int index = Math.floorMod(Math.round(relative / 45.0f), 8);
		return ARROWS[index];
	}

	public static void notifyNotFound(ItemStack stack) {
		Notify.show(MessageType.WARNING, "logisticmatica.message.waypoint.none",
				stack.getHoverName().getString());
	}
}
