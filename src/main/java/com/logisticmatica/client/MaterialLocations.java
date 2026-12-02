package com.logisticmatica.client;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;

import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import fi.dy.masa.malilib.util.data.ItemType;

/** Where one material is: the player's inventory and the focused schematic's marked containers (F1). */
public final class MaterialLocations {
	private MaterialLocations() {}

	public record Location(BlockPos pos, int count, double distanceSq) {}

	public record Result(Item item, int inventory, List<Location> containers) {
		public int inContainers() {
			int total = 0;
			for (Location location : this.containers) total += location.count();
			return total;
		}

		public List<BlockPos> positions() {
			List<BlockPos> positions = new ArrayList<>(this.containers.size());
			for (Location location : this.containers) positions.add(location.pos());
			return positions;
		}

		@Nullable
		public Location nearest() {
			return this.containers.isEmpty() ? null : this.containers.getFirst();
		}
	}

	/** Looks the item up in the focused scope; containers are sorted nearest first. */
	public static Result find(ItemStack stack) {
		Item item = stack.getItem();
		Minecraft mc = Minecraft.getInstance();
		int inventory = 0;
		if (mc.player != null) {
			Inventory inv = mc.player.getInventory();
			for (int slot = 0; slot < inv.getContainerSize(); slot++) {
				ItemStack held = inv.getItem(slot);
				if (!held.isEmpty() && held.getItem() == item) inventory += held.getCount();
			}
		}

		List<Location> containers = new ArrayList<>();
		String key = FocusState.getSchematicKey();
		ContainerTracker tracker = ContainerTracker.getInstance();
		Set<BlockPos> positions = key != null ? tracker.markedBySchematic().get(key) : null;
		if (positions != null) {
			Vec3 eye = mc.player != null ? mc.player.position() : Vec3.ZERO;
			for (BlockPos pos : positions) {
				Object2IntOpenHashMap<ItemType> contents = tracker.getContents(pos);
				if (contents == null || contents.isEmpty()) continue;
				int count = 0;
				for (Object2IntMap.Entry<ItemType> entry : contents.object2IntEntrySet()) {
					if (entry.getKey().getStack().getItem() == item) count += entry.getIntValue();
				}
				if (count > 0) containers.add(new Location(pos, count, distanceSq(pos, eye)));
			}
			containers.sort(Comparator.comparingDouble(Location::distanceSq));
		}
		return new Result(item, inventory, List.copyOf(containers));
	}

	static double distanceSq(BlockPos pos, Vec3 eye) {
		double dx = pos.getX() + 0.5 - eye.x;
		double dy = pos.getY() + 0.5 - eye.y;
		double dz = pos.getZ() + 0.5 - eye.z;
		return dx * dx + dy * dy + dz * dz;
	}
}
