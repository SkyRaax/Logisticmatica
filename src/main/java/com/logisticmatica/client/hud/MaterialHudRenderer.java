package com.logisticmatica.client.hud;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.item.ItemStack;

import fi.dy.masa.malilib.config.HudAlignment;
import fi.dy.masa.malilib.interfaces.IRenderer;
import fi.dy.masa.malilib.render.GuiContext;
import fi.dy.masa.malilib.util.GuiUtils;
import fi.dy.masa.malilib.util.StringUtils;

import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.materials.MaterialListBase;
import fi.dy.masa.litematica.materials.MaterialListEntry;
import fi.dy.masa.litematica.materials.MaterialListUtils;

import com.logisticmatica.client.FocusState;
import com.logisticmatica.client.MaterialAmounts;
import com.logisticmatica.client.MaterialView;
import com.logisticmatica.client.ProjectProgress;
import com.logisticmatica.client.ProjectStatusPresentation;
import com.logisticmatica.client.Waypoint;
import com.logisticmatica.client.config.Configs;
import com.logisticmatica.client.share.ActivityFormatter;
import com.logisticmatica.client.share.ClientShareManager;
import com.logisticmatica.share.SharedAssignmentView;
import com.logisticmatica.share.SharedProjectView;

/**
 * Independent, fully configurable material HUD.
 *
 * <p>Reads Litematica's active material list and draws it with our own alignment, scale, colours and
 * amount format. The rows (filtered, sorted, with their texts and widths) are rebuilt at most once a
 * second or when a setting changes, never per frame. The box width is fixed across pages, so paging
 * does not make the HUD jump. Optional extras: progress line (F4), the player's own delivery
 * assignments (F9) and a waypoint arrow to the nearest chest with a wanted material (F11).
 */
public class MaterialHudRenderer implements IRenderer {
	private static final long REFRESH_MILLIS = 1_000L;
	private static final int PAD = 3;
	private static final int COLUMN_GAP = 10;

	/** Which page of the auto-fitted HUD to show; advanced by {@link #cycleHudPage()}. */
	private static int hudPage;

	private record Row(ItemStack stack, String name, String count, int countColor) {}

	@Nullable private MaterialListBase cachedList;
	private final List<Row> rows = new ArrayList<>();
	private final List<String> extraLines = new ArrayList<>();
	private final List<Integer> extraColors = new ArrayList<>();
	@Nullable private String header;
	@Nullable private String progressLine;
	private int nameWidth;
	private int countWidth;
	private int extraWidth;
	private long nextRefreshMillis;
	private int settingsHash;

	/** Screen area (left, top, right, bottom, in GUI pixels) the HUD covered last frame, or null. */
	@Nullable private static volatile float[] lastBox;

	/** Lets world labels keep clear of the HUD instead of being drawn over it. */
	@Nullable
	public static float[] lastBox() {
		return lastBox;
	}

	/** Steps the material HUD to the next page (wraps around). Bound to a hotkey. */
	public static void cycleHudPage() {
		hudPage++;
	}

	@Override
	public void onExtractGuiOverlayPost(GuiContext ctx, float partialTicks, ProfilerFiller profiler) {
		lastBox = null;
		if (!Configs.Hud.ENABLED.getBooleanValue()) {
			return;
		}

		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return;
		}

		// A material HUD is a gameplay overlay: keep it off menus unless allowed, but leave it visible
		// while chatting (the chat does not cover it).
		Screen screen = GuiUtils.getCurrentScreen();
		if (screen != null && !Configs.Hud.RENDER_IN_GUIS.getBooleanValue()
				&& !(screen instanceof ChatScreen && Configs.Hud.RENDER_IN_CHAT.getBooleanValue())) {
			return;
		}

		MaterialListBase materialList = DataManager.getMaterialList();
		boolean waypoint = Configs.Hud.SHOW_WAYPOINT.getBooleanValue() && Waypoint.active();
		if (materialList == null && !waypoint) {
			return;
		}

		long now = System.currentTimeMillis();
		int hash = settingsHash();
		if (materialList != this.cachedList || hash != this.settingsHash || now >= this.nextRefreshMillis) {
			if (materialList != null) {
				MaterialListUtils.updateAvailableCounts(materialList.getMaterialsAll(), mc.player);
			}
			this.rebuild(mc, materialList);
			this.cachedList = materialList;
			this.settingsHash = hash;
			this.nextRefreshMillis = now + REFRESH_MILLIS;
		}

		String waypointLine = waypoint ? waypointLine(mc) : null;
		if (this.rows.isEmpty() && this.extraLines.isEmpty() && waypointLine == null) {
			return;
		}

		this.render(ctx, mc, waypointLine);
	}

	private static int settingsHash() {
		return Objects.hash(Configs.Hud.MATERIAL_AMOUNT.getOptionListValue(), Configs.Hud.MATERIAL_SORT.getOptionListValue(),
				Configs.Hud.MATERIAL_SORT_DESCENDING.getBooleanValue(), Configs.Hud.HIDE_BUILT.getBooleanValue(),
				Configs.Hud.HIDE_SUPPLIED.getBooleanValue(), Configs.Hud.AMOUNT_FORMAT.getOptionListValue(),
				Configs.Hud.SHOW_PROGRESS.getBooleanValue(), Configs.Hud.SHOW_ASSIGNMENTS.getBooleanValue(),
				Configs.Hud.SHOW_HEADER.getBooleanValue(), Configs.Colors.HAVE.getIntegerValue(),
				Configs.Colors.MISSING.getIntegerValue(), FocusState.getProjectId());
	}

	private void rebuild(Minecraft mc, @Nullable MaterialListBase materialList) {
		Font font = mc.font;
		this.rows.clear();
		this.extraLines.clear();
		this.extraColors.clear();
		this.header = null;
		this.progressLine = null;
		this.nameWidth = 0;
		this.countWidth = 0;
		this.extraWidth = 0;

		int colHave = Configs.Colors.HAVE.getIntegerValue();
		int colMissing = Configs.Colors.MISSING.getIntegerValue();
		if (materialList != null) {
			for (MaterialListEntry entry : MaterialView.entries(materialList)) {
				ItemStack stack = entry.getStack();
				int maxStack = stack.getMaxStackSize();
				int available = entry.getCountAvailable();
				int target = MaterialView.target(entry);
				String name = stack.getHoverName().getString();
				String count = MaterialAmounts.format(available, maxStack) + " / " + MaterialAmounts.format(target, maxStack);
				this.rows.add(new Row(stack, name, count, available >= target ? colHave : colMissing));
				this.nameWidth = Math.max(this.nameWidth, font.width(name));
				this.countWidth = Math.max(this.countWidth, font.width(count));
			}
		}

		UUID projectId = FocusState.getProjectId();
		SharedProjectView project = projectId != null ? ClientShareManager.getInstance().project(projectId) : null;
		if (Configs.Hud.SHOW_HEADER.getBooleanValue() && materialList != null) {
			String name = materialList.getName();
			StringBuilder header = new StringBuilder(name != null && !name.isEmpty() ? name
					: StringUtils.translate("logisticmatica.gui.hud.materials"));
			if (project != null) header.append("  [").append(ProjectStatusPresentation.label(project.status())).append(']');
			this.header = header.toString();
		}

		if (Configs.Hud.SHOW_PROGRESS.getBooleanValue()) {
			ProjectProgress progress = ProjectProgress.of(materialList);
			if (progress != null) {
				this.progressLine = StringUtils.translate("logisticmatica.gui.hud.progress",
						ProjectProgress.percent(progress.builtPermille()),
						ProjectProgress.percent(progress.collectedPermille()));
			}
		}

		if (Configs.Hud.SHOW_ASSIGNMENTS.getBooleanValue() && project != null && mc.player != null) {
			UUID me = mc.player.getUUID();
			for (SharedAssignmentView assignment : project.assignments()) {
				if (!me.equals(assignment.assigneeId()) || assignment.complete()) continue;
				if (this.extraLines.isEmpty()) {
					this.extraLines.add(StringUtils.translate("logisticmatica.gui.hud.assignments"));
					this.extraColors.add(Configs.Colors.HEADER.getIntegerValue());
				}
				this.extraLines.add("  " + ActivityFormatter.itemName(assignment.itemId()) + ": "
						+ MaterialAmounts.format(assignment.delivered()) + " / " + MaterialAmounts.format(assignment.amount()));
				this.extraColors.add(Configs.Colors.TEXT.getIntegerValue());
			}
		}
		for (String line : this.extraLines) this.extraWidth = Math.max(this.extraWidth, font.width(line));
	}

	@Nullable
	private static String waypointLine(Minecraft mc) {
		BlockPos target = Waypoint.target();
		ItemStack item = Waypoint.item();
		if (target == null || item == null || mc.player == null) return null;
		double dx = target.getX() + 0.5 - mc.player.getX();
		double dy = target.getY() - mc.player.getBlockY();
		double dz = target.getZ() + 0.5 - mc.player.getZ();
		long distance = Math.round(Math.sqrt(dx * dx + dz * dz));
		String vertical = dy > 1 ? "  ▲" + (long) dy : dy < -1 ? "  ▼" + (long) -dy : "";
		return StringUtils.translate("logisticmatica.gui.hud.waypoint", Waypoint.arrow(target),
				item.getHoverName().getString(), distance) + vertical;
	}

	private void render(GuiContext ctx, Minecraft mc, @Nullable String waypointLine) {
		Font font = mc.font;
		final double scale = Math.max(0.1, Configs.Hud.SCALE.getDoubleValue());
		final HudAlignment alignment = (HudAlignment) Configs.Hud.ALIGNMENT.getOptionListValue();
		final boolean showBg = Configs.Hud.SHOW_BACKGROUND.getBooleanValue();
		final boolean showIcons = Configs.Hud.SHOW_ITEM_ICONS.getBooleanValue();

		final int colText = Configs.Colors.TEXT.getIntegerValue();
		final int colHeader = Configs.Colors.HEADER.getIntegerValue();
		final int colBg = Configs.Colors.BACKGROUND.getIntegerValue();

		final int textLine = font.lineHeight + 2;
		final int lineHeight = showIcons ? 18 : textLine;
		final int iconGap = showIcons ? 20 : 0;

		final int offX = Configs.Hud.OFFSET_X.getIntegerValue();
		final int offY = Configs.Hud.OFFSET_Y.getIntegerValue();
		final int screenW = (int) (GuiUtils.getScaledWindowWidth() / scale);
		final int screenH = (int) (GuiUtils.getScaledWindowHeight() / scale);

		int topLines = (this.header != null ? 1 : 0) + (this.progressLine != null ? 1 : 0) + (waypointLine != null ? 1 : 0);
		int topHeight = topLines * textLine + (topLines > 0 ? 2 : 0);
		int extraHeight = this.extraLines.size() * textLine + (this.extraLines.isEmpty() ? 0 : 2);

		// Auto-fit: cap the rows to what fits in the available height, and page through the rest.
		final int availableH = Math.max(lineHeight, screenH - offY - 8);
		final int rowsThatFit = Math.max(1, (availableH - topHeight - extraHeight - textLine - PAD * 2) / lineHeight);
		final int configMax = Configs.Hud.MAX_LINES.getIntegerValue();
		int perPage = configMax > 0 ? Math.min(configMax, rowsThatFit) : rowsThatFit;
		perPage = Math.max(1, Math.min(perPage, Math.max(1, this.rows.size())));

		final int pageCount = Math.max(1, (this.rows.size() + perPage - 1) / perPage);
		final int page = Math.floorMod(hudPage, pageCount);
		final int startIdx = page * perPage;
		final int shownRows = Math.max(0, Math.min(perPage, this.rows.size() - startIdx));

		String footer = pageCount > 1 ? StringUtils.translate("logisticmatica.gui.hud.page", page + 1, pageCount) : null;
		int footerHeight = footer != null ? textLine : 0;

		// Fixed width over all pages: measured over every row, not just the visible ones.
		int contentW = this.rows.isEmpty() ? 0 : iconGap + this.nameWidth + COLUMN_GAP + this.countWidth;
		if (this.header != null) contentW = Math.max(contentW, font.width(this.header));
		if (this.progressLine != null) contentW = Math.max(contentW, font.width(this.progressLine));
		if (waypointLine != null) contentW = Math.max(contentW, font.width(waypointLine));
		// A small "have / left" caption above the amount column explains the two numbers.
		String captionLine = this.progressLine != null ? this.progressLine : this.header;
		String caption = this.rows.isEmpty() || captionLine == null ? null : StringUtils.translate(
				Configs.Hud.MATERIAL_AMOUNT.getOptionListValue() == com.logisticmatica.client.config.MaterialAmountMode.REMAINING
						? "logisticmatica.gui.hud.columns.remaining" : "logisticmatica.gui.hud.columns.total");
		if (caption != null) contentW = Math.max(contentW, font.width(captionLine) + COLUMN_GAP + font.width(caption));
		if (footer != null) contentW = Math.max(contentW, font.width(footer));
		contentW = Math.max(contentW, this.extraWidth);

		final int boxW = contentW + PAD * 2;
		final int boxH = topHeight + shownRows * lineHeight + extraHeight + footerHeight + PAD * 2;

		int x;
		int y;
		switch (alignment) {
			case TOP_RIGHT -> {
				x = screenW - boxW - offX;
				y = offY;
			}
			case BOTTOM_LEFT -> {
				x = offX;
				y = screenH - boxH - offY;
			}
			case BOTTOM_RIGHT -> {
				x = screenW - boxW - offX;
				y = screenH - boxH - offY;
			}
			case CENTER -> {
				x = (screenW - boxW) / 2;
				y = (screenH - boxH) / 2;
			}
			default -> {
				x = offX;
				y = offY;
			}
		}

		lastBox = new float[] { (float) (x * scale), (float) (y * scale), (float) ((x + boxW) * scale),
				(float) ((y + boxH) * scale) };

		if (scale != 1.0) {
			ctx.pose().pushMatrix();
			ctx.pose().scale((float) scale, (float) scale);
		}

		if (showBg) {
			ctx.fill(x, y, x + boxW, y + boxH, colBg);
		}

		final int textX = x + PAD;
		int rowY = y + PAD;

		if (waypointLine != null) {
			ctx.drawString(font, waypointLine, textX, rowY, 0xFFFFD24A, true);
			rowY += textLine;
		}
		if (this.header != null) {
			ctx.drawString(font, this.header, textX, rowY, colHeader, true);
			if (caption != null && this.progressLine == null) {
				ctx.drawString(font, caption, x + boxW - PAD - font.width(caption), rowY, 0xFF909090, true);
			}
			rowY += textLine;
		}
		if (this.progressLine != null) {
			ctx.drawString(font, this.progressLine, textX, rowY, colText, true);
			if (caption != null) {
				ctx.drawString(font, caption, x + boxW - PAD - font.width(caption), rowY, 0xFF909090, true);
			}
			rowY += textLine;
		}
		if (topLines > 0) rowY += 2;

		for (int i = 0; i < shownRows; ++i) {
			Row row = this.rows.get(startIdx + i);
			if (showIcons) {
				ctx.renderItem(row.stack(), textX, rowY + (lineHeight - 16) / 2);
			}
			int textY = rowY + (lineHeight - font.lineHeight) / 2;
			ctx.drawString(font, row.name(), textX + iconGap, textY, colText, true);
			ctx.drawString(font, row.count(), x + boxW - PAD - font.width(row.count()), textY, row.countColor(), true);
			rowY += lineHeight;
		}

		if (!this.extraLines.isEmpty()) {
			rowY += 2;
			for (int i = 0; i < this.extraLines.size(); i++) {
				ctx.drawString(font, this.extraLines.get(i), textX, rowY, this.extraColors.get(i), true);
				rowY += textLine;
			}
		}

		if (footer != null) {
			ctx.drawString(font, footer, textX, rowY, colHeader, true);
		}

		if (scale != 1.0) {
			ctx.pose().popMatrix();
		}
	}
}
