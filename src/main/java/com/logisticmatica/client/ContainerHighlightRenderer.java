package com.logisticmatica.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector4f;

import fi.dy.masa.malilib.interfaces.IRenderer;
import fi.dy.masa.malilib.render.MaLiLibPipelines;
import fi.dy.masa.malilib.render.RenderContext;
import fi.dy.masa.malilib.render.RenderUtils;
import fi.dy.masa.malilib.util.data.Color4f;

import com.logisticmatica.Logisticmatica;
import com.logisticmatica.client.config.Configs;

/**
 * Draws outlines around the focused schematic's marked containers, plus a pulsing beacon for
 * containers that are being located (overview, material list, waypoint).
 *
 * <p>All boxes go into a single buffer per pass with one draw call. Colours are cached per schematic
 * and the per-frame lists are reused, so a frame allocates nothing per container. Containers beyond
 * the configured highlight range are skipped.
 */
public class ContainerHighlightRenderer implements IRenderer {
	private static final float EXPAND = 0.01f;
	private static final float LINE_WIDTH = 4.0f;

	/** Alpha multiplier for the translucent box fill, relative to the outline colour's own alpha. */
	private static final float FILL_ALPHA = 0.22f;

	/** Reused every frame so a render pass does not allocate per container. Render thread only. */
	private final List<BlockPos> blocks = new ArrayList<>();
	private final List<Color4f> lineColors = new ArrayList<>();
	private final List<Color4f> fillColors = new ArrayList<>();
	/** schematic key (or "" for the fixed colour) -> {line, fill}. */
	private final Map<String, Color4f[]> colorCache = new HashMap<>();
	private int fixedColorArgb;

	@Override
	public void onRenderWorldLast(RenderTarget fb, CameraRenderState cameraState,
			Frustum culling, RenderBuffers buffers, GpuBufferSlice terrainFog, Vector4f fogColor,
			ProfilerFiller profiler) {
		ContainerTracker tracker = ContainerTracker.getInstance();
		ContainerLocator.Target located = ContainerLocator.target();
		BlockPos waypoint = Configs.Hud.SHOW_WAYPOINT.getBooleanValue() ? Waypoint.target() : null;
		boolean showFocused = Configs.Hud.CONTAINER_VISUALS_ENABLED.getBooleanValue()
				&& !tracker.isEmpty() && FocusState.getSchematic() != null;

		if (!showFocused && located == null && waypoint == null) {
			return;
		}

		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		if (level == null || mc.player == null) {
			return;
		}

		Vec3 eye = mc.player.position();
		double range = Configs.Hud.HIGHLIGHT_RANGE.getIntegerValue();
		double rangeSq = range * range;
		boolean schematicColors = Configs.Hud.HIGHLIGHT_SCHEMATIC_COLORS.getBooleanValue();
		int fixed = Configs.Colors.CONTAINER_HIGHLIGHT.getIntegerValue();
		if (fixed != this.fixedColorArgb) {
			this.fixedColorArgb = fixed;
			this.colorCache.remove("");
		}
		this.blocks.clear();
		this.lineColors.clear();
		this.fillColors.clear();

		// World overlays follow the explicit Logisticmatica focus, not every loaded schematic.
		String focusedKey = FocusState.getSchematicKey();
		if (showFocused && focusedKey != null) {
			LinkedHashSet<BlockPos> positions = tracker.markedBySchematic().get(focusedKey);
			if (positions != null && !positions.isEmpty()) {
				Color4f[] colors = this.colors(schematicColors ? focusedKey : "");
				for (BlockPos canonical : positions) {
					if (MaterialLocations.distanceSq(canonical, eye) > rangeSq
							|| !tracker.isVisualsVisible(focusedKey, canonical)) continue;
					this.add(level, canonical, colors[0], colors[1]);
				}
			}
		}

		if (located != null || waypoint != null) {
			Color4f beacon = ContainerLocator.color();
			Color4f beaconFill = new Color4f(beacon.r, beacon.g, beacon.b, beacon.a * FILL_ALPHA);
			if (located != null) {
				for (BlockPos pos : located.positions()) this.add(level, pos, beacon, beaconFill);
			}
			if (waypoint != null) this.add(level, waypoint, beacon, beaconFill);
		}

		if (this.blocks.isEmpty()) {
			return;
		}

		boolean beaconActive = located != null || waypoint != null;
		boolean seeThrough = beaconActive || Configs.Hud.OUTLINE_SEE_THROUGH.getBooleanValue();

		// Translucent filled sides first, then the crisp edges drawn on top. Both honour the
		// see-through toggle (no-depth vs depth-tested pipeline).
		if (beaconActive || Configs.Hud.OUTLINE_FILL.getBooleanValue()) {
			Vec3 camPos = RenderUtils.camPos();
			RenderPipeline fillPipeline = seeThrough
					? MaLiLibPipelines.POSITION_COLOR_TRANSLUCENT_NO_DEPTH_NO_CULL
					: MaLiLibPipelines.POSITION_COLOR_TRANSLUCENT_LEQUAL_DEPTH;
			RenderContext fillCtx = new RenderContext(() -> "logisticmatica:container_fill", fillPipeline, 0);
			BufferBuilder fillBuffer = fillCtx.getBuilder();

			for (int i = 0; i < this.blocks.size(); i++) {
				RenderUtils.drawBlockBoundingBoxSidesBatchedQuads(this.blocks.get(i), camPos, this.fillColors.get(i),
						EXPAND, fillBuffer);
			}

			this.flush(fillCtx, fillBuffer);
		}

		RenderPipeline linePipeline = seeThrough
				? MaLiLibPipelines.DEBUG_LINES_MASA_SIMPLE_NO_DEPTH_NO_CULL
				: MaLiLibPipelines.DEBUG_LINES_MASA_SIMPLE_LEQUAL_DEPTH;
		RenderContext ctx = new RenderContext(() -> "logisticmatica:container_highlight", linePipeline, 0);
		BufferBuilder buffer = ctx.getBuilder();

		for (int i = 0; i < this.blocks.size(); i++) {
			RenderUtils.drawBlockBoundingBoxOutlinesBatchedLinesSimple(this.blocks.get(i), this.lineColors.get(i),
					EXPAND, LINE_WIDTH, buffer);
		}

		this.flush(ctx, buffer);
	}

	private void add(ClientLevel level, BlockPos canonical, Color4f line, Color4f fill) {
		this.blocks.add(canonical);
		this.lineColors.add(line);
		this.fillColors.add(fill);
		BlockPos partner = ContainerBlocks.partner(level, canonical);
		if (partner != null) {
			this.blocks.add(partner);
			this.lineColors.add(line);
			this.fillColors.add(fill);
		}
	}

	private Color4f[] colors(String key) {
		return this.colorCache.computeIfAbsent(key, ignored -> {
			Color4f line = key.isEmpty() ? Color4f.fromColor(this.fixedColorArgb) : SchematicColors.forKey(key);
			return new Color4f[] {line, new Color4f(line.r, line.g, line.b, line.a * FILL_ALPHA)};
		});
	}

	/** Builds, draws and closes one batched render context, logging (not throwing) on failure. */
	private void flush(RenderContext ctx, BufferBuilder buffer) {
		try {
			MeshData meshData = buffer.build();

			if (meshData != null) {
				ctx.draw(meshData, false, true);
				meshData.close();
			}

			ctx.close();
		} catch (Exception e) {
			Logisticmatica.LOGGER.error("[{}] Failed to draw container highlights: {}",
					Logisticmatica.MOD_NAME, e.getMessage());
		}
	}
}
