package com.logisticmatica.client;

import java.util.UUID;

import javax.annotation.Nullable;

import fi.dy.masa.malilib.gui.Message.MessageType;
import fi.dy.masa.malilib.interfaces.ICompletionListener;
import fi.dy.masa.litematica.config.Configs;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.materials.MaterialListBase;
import fi.dy.masa.litematica.materials.MaterialListSchematic;
import fi.dy.masa.litematica.scheduler.ITask;
import fi.dy.masa.litematica.scheduler.TaskScheduler;
import fi.dy.masa.litematica.scheduler.tasks.TaskCountBlocksPlacement;
import fi.dy.masa.litematica.schematic.LitematicaSchematic;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;

import com.logisticmatica.client.share.ClientShareManager;
import com.logisticmatica.client.notify.Notify;

/** Applies one explicit Logisticmatica focus to Litematica's active material list. */
public final class FocusController {
	@Nullable private static ITask pendingTask;

	private FocusController() {
	}

	public static void clear() {
		clearTransient();
		ClientShareManager.getInstance().onFocusChanged(null);
	}

	/** Clears runtime-only state without erasing the remembered project of a disconnected server. */
	public static void clearTransient() {
		cancelPendingTask();
		FocusState.clear();
		DataManager.setMaterialList(null);
	}

	public static boolean focusPlacement(SchematicPlacement placement) {
		if (FocusState.getPlacement() == placement && FocusState.getProjectId() == null) return false;
		FocusState.setPlacement(placement);
		ClientShareManager.getInstance().onFocusChanged(null);
		return applyPlacement(placement);
	}

	public static boolean focusSharedPlacement(SchematicPlacement placement, UUID projectId) {
		if (FocusState.getPlacement() == placement && projectId.equals(FocusState.getProjectId())) return false;
		FocusState.setSharedPlacement(placement, projectId);
		ClientShareManager.getInstance().onFocusChanged(projectId);
		return applyPlacement(placement);
	}

	public static boolean focusSchematic(LitematicaSchematic schematic) {
		if (FocusState.getPlacement() == null && FocusState.getSchematic() == schematic) return false;
		cancelPendingTask();
		FocusState.setSchematic(schematic);
		MaterialListSchematic materialList = new MaterialListSchematic(schematic, false);
		materialList.reCreateMaterialList();
		ClientShareManager.getInstance().onFocusChanged(null);
		DataManager.setMaterialList(materialList);
		return true;
	}

	public static boolean isFocused(SchematicPlacement placement) {
		return FocusState.getPlacement() == placement;
	}

	/** True while the material list of the selected project is being recounted. */
	public static boolean isRefreshing() {
		return pendingTask != null;
	}

	/** Refreshes the active list silently, e.g. after a block swap. */
	public static boolean refreshFocusedMaterials() {
		return refreshFocusedMaterials(false);
	}

	/** Refreshes the active list; {@code announce} shows a pop-up, for the explicit Refresh button only. */
	public static boolean refreshFocusedMaterials(boolean announce) {
		SchematicPlacement placement = FocusState.getPlacement();
		if (placement != null) return applyPlacement(placement, announce);
		LitematicaSchematic schematic = FocusState.getSchematic();
		if (schematic == null) return false;
		MaterialListSchematic materialList = new MaterialListSchematic(schematic, false);
		materialList.reCreateMaterialList();
		DataManager.setMaterialList(materialList);
		if (announce) {
			Notify.show(MessageType.INFO,
					"logisticmatica.focus.materials_refreshed", schematic.getMetadata().getName());
		}
		return true;
	}

	private static boolean applyPlacement(SchematicPlacement placement) {
		return applyPlacement(placement, false);
	}

	private static boolean applyPlacement(SchematicPlacement placement, boolean announce) {
		// A refresh that replaces a still running one does not announce itself a second time.
		boolean alreadyRefreshing = pendingTask != null;
		cancelPendingTask();
		MaterialListBase materialList = placement.getMaterialList();
		DataManager.setMaterialList(materialList);
		TaskCountBlocksPlacement task = new TaskCountBlocksPlacement(placement, materialList,
				Configs.Generic.MATERIAL_LIST_IGNORE_STATE.getBooleanValue());
		task.disableCompletionMessage();
		task.setCompletionListener(new ICompletionListener() {
			@Override
			public void onTaskCompleted() {
				if (pendingTask == task) pendingTask = null;
			}

			@Override
			public void onTaskAborted() {
				if (pendingTask == task) pendingTask = null;
			}
		});
		pendingTask = task;
		TaskScheduler.getInstanceClient().scheduleTask(task, 20);
		if (announce && !alreadyRefreshing) {
			Notify.show(MessageType.INFO,
					"logisticmatica.focus.materials_refreshing", placement.getName());
		}
		return true;
	}

	private static void cancelPendingTask() {
		ITask task = pendingTask;
		pendingTask = null;
		if (task != null) TaskScheduler.getInstanceClient().removeTask(task);
	}
}
