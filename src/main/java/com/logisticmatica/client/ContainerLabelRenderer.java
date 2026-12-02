package com.logisticmatica.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import org.joml.Matrix4f;
import org.joml.Vector4f;

import fi.dy.masa.malilib.interfaces.IRenderer;
import fi.dy.masa.malilib.render.GuiContext;
import fi.dy.masa.malilib.util.GuiUtils;
import fi.dy.masa.malilib.util.StringUtils;

import com.logisticmatica.client.config.Configs;
import com.logisticmatica.client.config.ContainerLabelLayout;
import com.logisticmatica.client.gui.ContainerData;
import com.logisticmatica.client.gui.ContainerData.ItemCount;
import com.logisticmatica.client.gui.ContainerData.Snapshot;
import com.logisticmatica.mixin.AccessorLevelRenderer;

/**
 * Draws a compact panel above the nearest marked containers of the focused schematic (range and count
 * are configurable). Only containers in range are sorted, and their display snapshots are cached for
 * half a second, so the per-frame cost does not grow with the number of marked containers. The panel is a
 * crisp 2D overlay positioned by projecting the container's world position to the screen — much more
 * readable than in-world text, and it lets us lay out icons next to text and wrap long lists into
 * columns. The current-frame camera matrices are read in the GUI overlay
 * pass to do the projection.
 */
public class ContainerLabelRenderer implements IRenderer {
	private static final int COLUMN_ROWS = 10;
	private static final long SNAPSHOT_REFRESH_MILLIS = 500L;

	private static final int ROW_HEIGHT = 18;
	private static final int ICON_GAP = 20;
	private static final int COL_GAP = 12;
	private static final int PAD = 3;
	private static final double ANCHOR_HEIGHT = 1.15;

	/** Scale per screen-pixel of one world block; keeps the panel a fixed world size, like a name tag. */
	private static final float PANEL_WORLD_SCALE = 0.022f;

	private final Matrix4f viewMatrix = new Matrix4f();
	private final Matrix4f projMatrix = new Matrix4f();
	private final Vector4f scratch = new Vector4f();
	@Nullable private Vec3 cameraPos;
	private record Projection(float x, float y, float clipW) {}
	private record Candidate(BlockPos pos, double distanceSq) {}
	/** Unscaled panel size and the text it shows. */
	private record Layout(int totalW, int totalH, int shown, int rowsPerColumn, int colWidth, String header) {}

	/** Reused per frame: the focused containers within range. */
	private final List<Candidate> candidates = new ArrayList<>();
	/** Screen rectangles (left, top, right, bottom) of the panels drawn this frame. */
	private final List<float[]> placed = new ArrayList<>();
	private final Map<BlockPos, Snapshot> snapshots = new HashMap<>();
	private long snapshotsExpireAtMillis;

	// --- GUI pass: read the current camera state, project each container and draw its panel. ---
	@Override
	public void onExtractGuiOverlayPost(GuiContext ctx, float partialTicks, ProfilerFiller profiler) {
		if (!Configs.Hud.CONTAINER_VISUALS_ENABLED.getBooleanValue()
				|| !Configs.Hud.SHOW_CONTAINER_LABELS.getBooleanValue()) {
			return;
		}

		if (ContainerTracker.getInstance().isEmpty() || FocusState.getSchematic() == null
				|| GuiUtils.getCurrentScreen() != null) {
			return;
		}

		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null || mc.player == null) {
			return;
		}

		CameraRenderState cameraState = ((AccessorLevelRenderer) (Object) mc.levelRenderer)
				.logisticmatica$getLevelRenderState().cameraRenderState;
		this.viewMatrix.set(cameraState.viewRotationMatrix);
		this.projMatrix.set(cameraState.projectionMatrix);
		this.cameraPos = cameraState.pos;

		Font font = mc.font;
		boolean seeThrough = Configs.Hud.LABEL_SEE_THROUGH.getBooleanValue();
		int scaledW = GuiUtils.getScaledWindowWidth();
		int scaledH = GuiUtils.getScaledWindowHeight();
		Vec3 eye = this.cameraPos;

		String focusedKey = FocusState.getSchematicKey();
		ContainerTracker tracker = ContainerTracker.getInstance();
		LinkedHashSet<BlockPos> positions = focusedKey != null ? tracker.markedBySchematic().get(focusedKey) : null;
		if (positions == null || positions.isEmpty()) return;

		double range = Configs.Hud.LABEL_RANGE.getIntegerValue();
		double rangeSq = range * range;
		this.candidates.clear();
		for (BlockPos pos : positions) {
			double distanceSq = distanceSq(pos, eye);
			if (distanceSq <= rangeSq && tracker.isVisualsVisible(focusedKey, pos)) {
				this.candidates.add(new Candidate(pos, distanceSq));
			}
		}
		if (this.candidates.isEmpty()) return;
		// The container under the crosshair comes first, then the nearest ones.
		List<BlockPos> targeted = mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
				? ContainerBlocks.blocks(mc.level, hit.getBlockPos()) : List.of();
		this.candidates.sort((a, b) -> {
			boolean aTargeted = targeted.contains(a.pos());
			if (aTargeted != targeted.contains(b.pos())) return aTargeted ? -1 : 1;
			return Double.compare(a.distanceSq(), b.distanceSq());
		});
		this.placed.clear();
		float[] hudBox = com.logisticmatica.client.hud.MaterialHudRenderer.lastBox();
		if (hudBox != null) this.placed.add(hudBox);

		long now = System.currentTimeMillis();
		if (now >= this.snapshotsExpireAtMillis) {
			this.snapshots.clear();
			this.snapshotsExpireAtMillis = now + SNAPSHOT_REFRESH_MILLIS;
		}

		String header = SchematicKey.displayName(focusedKey);
		int headerColor = SchematicColors.argb(focusedKey);
		int maxLabels = Configs.Hud.LABEL_MAX_CONTAINERS.getIntegerValue();
		int shown = 0;
		for (Candidate candidate : this.candidates) {
			BlockPos pos = candidate.pos();
			double wy = pos.getY() + ANCHOR_HEIGHT;
			Projection screen = this.project(pos.getX() + 0.5, wy, pos.getZ() + 0.5, scaledW, scaledH);
			if (screen == null) {
				continue;
			}

			if (!seeThrough && this.isOccluded(mc, pos)) {
				continue;
			}

			Snapshot snapshot = this.snapshots.computeIfAbsent(pos, ContainerData::markedSnapshotOf);

			// Perspective size depends on camera-space depth (clip W), not Euclidean distance.
			// This keeps a billboard's apparent geometry stable near the viewport edges and under zoom.
			float unitPixels = Math.abs(this.projMatrix.m11()) * scaledH * 0.5f
					/ Math.max(0.25f, screen.clipW());
			float scale = Math.min(1.0f, Math.max(0.02f, unitPixels * PANEL_WORLD_SCALE));

			// Labels of neighbouring containers would cover each other: the earlier (nearer) one wins.
			Layout layout = layout(font, snapshot, header);
			float left = screen.x() - layout.totalW() * scale / 2.0f;
			float top = screen.y() - layout.totalH() * scale;
			float[] rect = { left, top, left + layout.totalW() * scale, screen.y() };
			if (this.overlapsPlaced(rect)) {
				continue;
			}
			this.placed.add(rect);

			drawPanel(ctx, font, left, top, snapshot, scale, layout, headerColor);

			if (++shown >= maxLabels) {
				break;
			}
		}
	}

	private boolean overlapsPlaced(float[] rect) {
		for (float[] other : this.placed) {
			if (rect[0] < other[2] && other[0] < rect[2] && rect[1] < other[3] && other[1] < rect[3]) return true;
		}
		return false;
	}

	/** Projects a world position and retains clip W, the perspective-correct camera depth. */
	@Nullable
	private Projection project(double wx, double wy, double wz, int scaledW, int scaledH) {
		this.scratch.set((float) (wx - this.cameraPos.x), (float) (wy - this.cameraPos.y),
				(float) (wz - this.cameraPos.z), 1.0f);
		this.viewMatrix.transform(this.scratch);
		this.projMatrix.transform(this.scratch);

		if (this.scratch.w <= 0.0001f) {
			return null; // behind the camera
		}

		float ndcX = this.scratch.x / this.scratch.w;
		float ndcY = this.scratch.y / this.scratch.w;
		return new Projection(
				(ndcX * 0.5f + 0.5f) * scaledW,
				(1.0f - (ndcY * 0.5f + 0.5f)) * scaledH,
				this.scratch.w);
	}

	private boolean isOccluded(Minecraft mc, BlockPos pos) {
		BlockHitResult hit = mc.level.clip(new ClipContext(this.cameraPos, Vec3.atCenterOf(pos),
				ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, mc.player));

		return hit.getType() == HitResult.Type.BLOCK
				&& !ContainerBlocks.blocks(mc.level, pos).contains(hit.getBlockPos());
	}

	private static Layout layout(Font font, Snapshot snapshot, String header) {
		List<ItemCount> items = snapshot.items();
		int shown = Math.min(Configs.Hud.LABEL_MAX_ITEMS.getIntegerValue(), items.size());
		boolean vertical = Configs.Hud.LABEL_LAYOUT.getOptionListValue() == ContainerLabelLayout.VERTICAL;
		int rowsPerColumn = vertical ? Math.max(1, shown) : COLUMN_ROWS;
		int columns = Math.max(1, (shown + rowsPerColumn - 1) / rowsPerColumn);
		int rowsTall = Math.min(shown, rowsPerColumn);
		String emptyText = snapshot.lastUpdatedEpochMillis() <= 0L
				? StringUtils.translate("logisticmatica.gui.container.not_scanned")
				: StringUtils.translate("logisticmatica.gui.container.empty");
		String displayHeader = items.isEmpty() ? header + " \u00B7 " + emptyText
				: items.size() > shown ? header + " (+" + (items.size() - shown) + ")" : header;

		int maxNameW = 0;
		for (int i = 0; i < shown; i++) {
			maxNameW = Math.max(maxNameW, font.width(lineText(items.get(i))));
		}

		int headerHeight = font.lineHeight + 3;
		int colWidth = ICON_GAP + maxNameW + COL_GAP;
		int totalW = Math.max(columns * colWidth - COL_GAP, font.width(displayHeader)) + PAD * 2;
		int totalH = headerHeight + rowsTall * ROW_HEIGHT + PAD * 2;
		return new Layout(totalW, totalH, shown, rowsPerColumn, colWidth, displayHeader);
	}

	/** Draws a panel whose top-left screen corner is (panelLeft, panelTop); it may extend off-screen. */
	private static void drawPanel(GuiContext ctx, Font font, float panelLeft, float panelTop, Snapshot snapshot,
			float scale, Layout layout, int headerColor) {
		List<ItemCount> items = snapshot.items();
		int shown = layout.shown();
		int rowsPerColumn = layout.rowsPerColumn();
		int colWidth = layout.colWidth();
		int totalW = layout.totalW();
		int totalH = layout.totalH();
		String displayHeader = layout.header();
		int headerHeight = font.lineHeight + 3;

		int textColor = Configs.Colors.TEXT.getIntegerValue();

		ctx.pose().pushMatrix();
		ctx.pose().translate(panelLeft, panelTop);
		ctx.pose().scale(scale, scale);

		ctx.fill(0, 0, totalW, totalH, Configs.Colors.BACKGROUND.getIntegerValue());

		// Header: the schematic name in the schematic's own colour, so it is obvious what the container is for.
		ctx.drawString(font, displayHeader, PAD, PAD, headerColor, true);

		for (int i = 0; i < shown; i++) {
			int col = i / rowsPerColumn;
			int row = i % rowsPerColumn;
			int x = PAD + col * colWidth;
			int y = PAD + headerHeight + row * ROW_HEIGHT;

			ItemStack stack = items.get(i).stack();
			ctx.renderItem(stack, x, y);
			ctx.drawString(font, lineText(items.get(i)), x + ICON_GAP, y + (ROW_HEIGHT - font.lineHeight) / 2, textColor, true);
		}

		ctx.pose().popMatrix();
	}

	private static String lineText(ItemCount item) {
		return MaterialAmounts.format(item.count(), item.stack().getMaxStackSize()) + "× "
				+ item.stack().getHoverName().getString();
	}

	private static double distanceSq(BlockPos pos, Vec3 eye) {
		double dx = pos.getX() + 0.5 - eye.x;
		double dy = pos.getY() + 0.5 - eye.y;
		double dz = pos.getZ() + 0.5 - eye.z;

		return dx * dx + dy * dy + dz * dz;
	}


}
