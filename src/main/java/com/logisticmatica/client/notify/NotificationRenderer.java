package com.logisticmatica.client.notify;

import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.profiling.ProfilerFiller;

import fi.dy.masa.malilib.gui.GuiConfigsBase;
import fi.dy.masa.malilib.gui.Message.MessageType;
import fi.dy.masa.malilib.interfaces.IRenderer;
import fi.dy.masa.malilib.render.GuiContext;
import fi.dy.masa.malilib.util.GuiUtils;

import com.logisticmatica.client.ContainerPeekRenderer;
import com.logisticmatica.client.config.Configs;
import com.logisticmatica.client.config.PopupPosition;
import com.logisticmatica.client.hud.MaterialHudRenderer;

/**
 * Draws {@link Notify} pop-ups: while playing through MaLiLib's overlay hook (only with no screen or
 * the chat open), inside MaLiLib screens from a mixin on {@code GuiBase#drawGuiMessages}.
 */
public final class NotificationRenderer implements IRenderer {
	private static final int PAD = 4;
	private static final int ACCENT = 2;
	private static final int GAP = 3;
	private static final int LINE = 10;
	private static final long FADE_IN = 150L;
	private static final long FADE_OUT = 400L;

	private record Layout(Notify.Entry entry, List<FormattedCharSequence> lines, @Nullable String title, int width, int height) {}

	@Override
	public void onExtractGuiOverlayPost(GuiContext ctx, float partialTicks, ProfilerFiller profiler) {
		Minecraft mc = Minecraft.getInstance();
		Screen screen = GuiUtils.getCurrentScreen();
		if (screen != null && !(screen instanceof ChatScreen)) return;

		long now = System.currentTimeMillis();
		List<Notify.Entry> entries = Notify.visible(now);
		if (entries.isEmpty()) return;

		double scale = Math.max(0.25, Configs.Notifications.POPUP_SCALE.getDoubleValue());
		int screenW = (int) (GuiUtils.getScaledWindowWidth() / scale);
		int screenH = (int) (GuiUtils.getScaledWindowHeight() / scale);
		List<Layout> layouts = layout(mc.font, entries, Configs.Notifications.POPUP_WIDTH.getIntegerValue());
		int stackW = 0;
		int stackH = -GAP;
		for (Layout layout : layouts) {
			stackW = Math.max(stackW, layout.width);
			stackH += layout.height + GAP;
		}

		PopupPosition position = (PopupPosition) Configs.Notifications.POPUP_POSITION.getOptionListValue();
		int offX = Configs.Notifications.POPUP_OFFSET_X.getIntegerValue();
		int offY = Configs.Notifications.POPUP_OFFSET_Y.getIntegerValue();
		int top = switch (position) {
			case TOP_RIGHT, TOP_CENTER, TOP_LEFT -> 4 + offY;
			case MIDDLE_RIGHT, MIDDLE_LEFT -> (int) (screenH * 0.36) + offY;
			case ABOVE_HOTBAR -> screenH - 64 - offY - stackH;
			case BOTTOM_RIGHT -> screenH - 4 - offY - stackH;
		};
		int align = switch (position) {
			case TOP_LEFT, MIDDLE_LEFT -> -1;
			case TOP_CENTER, ABOVE_HOTBAR -> 0;
			default -> 1;
		};
		int anchorX = align < 0 ? offX : align > 0 ? screenW - offX : screenW / 2 + offX;
		int left = align < 0 ? anchorX : align > 0 ? anchorX - stackW : anchorX - stackW / 2;

		// Keep clear of our own HUD and container peek panel wherever they are.
		top = avoid(top, stackH, left, stackW, MaterialHudRenderer.lastBox(), scale, position.growsUpward(), screenH);
		top = avoid(top, stackH, left, stackW, ContainerPeekRenderer.lastBox(), scale, position.growsUpward(), screenH);

		draw(ctx, mc.font, layouts, anchorX, top, align, scale, now);
	}

	/** Pop-ups inside a MaLiLib screen: top right, beside the title and tab row instead of over the list. */
	public static void drawInScreen(GuiContext ctx, Screen screen) {
		long now = System.currentTimeMillis();
		List<Notify.Entry> entries = Notify.visible(now);
		if (entries.isEmpty()) return;
		Minecraft mc = Minecraft.getInstance();
		double scale = Math.max(0.25, Configs.Notifications.POPUP_SCALE.getDoubleValue());
		int screenW = (int) (screen.width / scale);
		int maxW = Math.min(Configs.Notifications.POPUP_WIDTH.getIntegerValue(), Math.max(120, (int) (screenW * 0.45)));
		// Config screens have the mod switcher in the top right corner.
		int top = screen instanceof GuiConfigsBase ? 28 : 4;
		draw(ctx, mc.font, layout(mc.font, entries, maxW), screenW - 6, top, 1, scale, now);
	}

	private static List<Layout> layout(Font font, List<Notify.Entry> entries, int maxWidth) {
		int textW = Math.max(60, maxWidth - PAD * 2 - ACCENT);
		List<Layout> layouts = new ArrayList<>(entries.size());
		for (Notify.Entry entry : entries) {
			String text = entry.repeats > 1 ? entry.text + "  ×" + entry.repeats : entry.text;
			List<FormattedCharSequence> lines = font.split(Component.literal(text), textW);
			int w = 0;
			for (FormattedCharSequence line : lines) w = Math.max(w, font.width(line));
			String title = entry.title == null ? null : font.plainSubstrByWidth(entry.title, textW);
			if (title != null) w = Math.max(w, font.width(title));
			int h = (title != null ? LINE : 0) + lines.size() * LINE + PAD * 2 - 2;
			layouts.add(new Layout(entry, lines, title, w + PAD * 2 + ACCENT, h));
		}
		return layouts;
	}

	private static void draw(GuiContext ctx, Font font, List<Layout> layouts, int anchorX, int top, int align,
			double scale, long now) {
		boolean scaled = scale != 1.0;
		if (scaled) {
			ctx.pose().pushMatrix();
			ctx.pose().scale((float) scale, (float) scale);
		}
		int background = Configs.Colors.POPUP_BACKGROUND.getIntegerValue();
		int titleColor = Configs.Colors.HEADER.getIntegerValue();
		int y = top;
		for (Layout layout : layouts) {
			Notify.Entry entry = layout.entry;
			long shown = now - entry.shownAtMillis;
			float alpha = Math.max(0F, Math.min(1F, Math.min(shown / (float) FADE_IN,
					(entry.durationMillis - shown) / (float) FADE_OUT)));
			int x = align < 0 ? anchorX : align > 0 ? anchorX - layout.width : anchorX - layout.width / 2;
			ctx.fill(x, y, x + layout.width, y + layout.height, fade(background, alpha));
			ctx.fill(x, y, x + ACCENT, y + layout.height, fade(accent(entry.type), alpha));
			if (alpha > 0.08F) {
				int textX = x + ACCENT + PAD;
				int textY = y + PAD;
				if (layout.title != null) {
					ctx.drawString(font, layout.title, textX, textY, fade(titleColor, alpha), true);
					textY += LINE;
				}
				int textColor = fade(entry.type == MessageType.ERROR ? 0xFFFFC8C8 : 0xFFFFFFFF, alpha);
				for (FormattedCharSequence line : layout.lines) {
					ctx.drawString(font, line, textX, textY, textColor, true);
					textY += LINE;
				}
			}
			y += layout.height + GAP;
		}
		if (scaled) {
			ctx.pose().popMatrix();
		}
	}

	/** Moves the stack below (or, for bottom positions, above) a box it would overlap. */
	private static int avoid(int top, int height, int left, int width, @Nullable float[] box, double scale,
			boolean upward, int screenH) {
		if (box == null) return top;
		float bl = (float) (box[0] / scale);
		float bt = (float) (box[1] / scale);
		float br = (float) (box[2] / scale);
		float bb = (float) (box[3] / scale);
		boolean overlaps = left < br && left + width > bl && top < bb && top + height > bt;
		if (!overlaps) return top;
		int above = (int) bt - 4 - height;
		int below = (int) bb + 4;
		if (upward) return above >= 0 ? above : below;
		return below + height <= screenH ? below : Math.max(0, above);
	}

	private static int accent(MessageType type) {
		return switch (type) {
			case SUCCESS -> 0xFF55FF55;
			case WARNING -> 0xFFFFAA00;
			case ERROR -> 0xFFFF5555;
			default -> 0xFF5FA8FF;
		};
	}

	private static int fade(int argb, float alpha) {
		int a = Math.round(((argb >>> 24) & 0xFF) * alpha);
		return (a << 24) | (argb & 0x00FFFFFF);
	}
}
