package com.logisticmatica.client;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;

import fi.dy.masa.malilib.interfaces.IWorldLoadListener;

import com.logisticmatica.client.share.ClientShareManager;

/**
 * Loads the tracked-container set when a world/dimension is joined and clears the in-memory set on
 * leave. Saves are requested on every change and written shortly after; a pending save is written
 * to the file of the world it belongs to before the set is cleared or replaced.
 *
 * <p>Also re-applies stored material substitutions to any schematics already loaded on join, so a
 * saved swap is restored even for schematics that were not (re)loaded through the GUI.
 */
public class ContainerTrackerWorldLoad implements IWorldLoadListener {
	@Override
	public void onWorldLoadPost(@Nullable ClientLevel worldBefore, @Nullable ClientLevel worldAfter, Minecraft mc) {
		if (worldAfter != null) {
			ContainerTracker.getInstance().load();
			SubstitutionManager.getInstance().reapplyAll();
			ClientShareManager.getInstance().onWorldChanged();
		} else {
			ContainerTracker.getInstance().flushSave(true);
			ContainerTracker.getInstance().clear();
		}
	}
}
