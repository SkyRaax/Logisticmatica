package com.logisticmatica.client;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;

import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.level.Level;

import fi.dy.masa.malilib.interfaces.IClientTickHandler;
import fi.dy.masa.malilib.util.InventoryUtils;
import fi.dy.masa.malilib.util.data.ItemType;

import fi.dy.masa.litematica.materials.MaterialListUtils;

/**
 * In single-player, refreshes tracked containers' content snapshots from the integrated server's
 * world, so items turn green without having to open each container. Client-side block entities
 * carry no inventory contents, so the read runs on the server thread and the result is handed back
 * to the client thread. On a dedicated server the client cannot read closed containers, so this
 * does nothing there: the snapshot is filled when the player opens the container (see the
 * container-screen mixin).
 */
public class ContainerContentTickHandler implements IClientTickHandler {
	private final AtomicBoolean scanInFlight = new AtomicBoolean();
	private int counter;
	private int saveCounter;

	@Override
	public void onClientTick(Minecraft mc) {
		ContainerTracker.getInstance().tickSave();
		IntegratedServer server = mc.getSingleplayerServer();
		if (mc.level == null || mc.player == null || server == null) {
			return;
		}

		ContainerTracker tracker = ContainerTracker.getInstance();
		if (tracker.isEmpty()) {
			return;
		}

		// Refresh roughly once per second, and never queue a second scan behind a slow one.
		if (++this.counter < 20 || this.scanInFlight.get()) {
			return;
		}
		this.counter = 0;

		ResourceKey<Level> dimension = mc.level.dimension();
		List<BlockPos> positions = List.copyOf(tracker.allMarked());
		this.scanInFlight.set(true);
		server.execute(() -> {
			Map<BlockPos, Object2IntOpenHashMap<ItemType>> results = new HashMap<>();
			try {
				ServerLevel level = server.getLevel(dimension);
				if (level != null) {
					for (BlockPos pos : positions) {
						if (!level.isLoaded(pos)) continue;
						Container inventory = InventoryUtils.getInventory(level, pos);
						if (inventory != null) {
							results.put(pos, MaterialListUtils.getInventoryItemCounts(inventory));
						}
					}
				}
			} finally {
				mc.execute(() -> {
					this.scanInFlight.set(false);
					ContainerTracker current = ContainerTracker.getInstance();
					results.forEach((pos, counts) -> {
						if (current.isMarked(pos)) current.setContents(pos, counts);
					});
				});
			}
		});

		// Persist the refreshed contents roughly every 10 seconds so they survive a rejoin.
		if (++this.saveCounter >= 10) {
			this.saveCounter = 0;
			tracker.save();
		}
	}
}
