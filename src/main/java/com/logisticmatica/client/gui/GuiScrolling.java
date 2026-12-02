package com.logisticmatica.client.gui;

import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.button.ButtonBase;
import fi.dy.masa.malilib.gui.button.IButtonActionListener;
import fi.dy.masa.malilib.render.GuiContext;
import fi.dy.masa.malilib.render.RenderUtils;

/**
 * A screen whose middle area scrolls with the mouse wheel. Subclasses lay their content out in
 * unscrolled coordinates through {@link #label} and {@link #button}; anything outside the visible band
 * is simply not added, and the band between {@link #contentTop} and {@link #contentBottom} never
 * overlaps the fixed header and footer rows.
 */
public abstract class GuiScrolling extends GuiBase {
	private static final int SCROLL_STEP = 24;

	protected int scroll;
	protected int contentTop;
	protected int contentBottom;
	private int contentEnd;

	protected void beginContent(int top, int bottom) {
		this.contentTop = top;
		this.contentBottom = Math.max(top + 20, bottom);
		this.contentEnd = top;
	}

	/** Call after the content is laid out; fixes the offset when the content got shorter. */
	protected void endContent() {
		int max = this.maxScroll();
		if (this.scroll > max) {
			this.scroll = max;
			this.initGui();
		}
	}

	protected int maxScroll() {
		return Math.max(0, this.contentEnd - this.contentBottom);
	}

	protected boolean visible(int y, int height) {
		this.contentEnd = Math.max(this.contentEnd, y + height);
		int screenY = y - this.scroll;
		return screenY >= this.contentTop && screenY + height <= this.contentBottom;
	}

	/**
	 * Adds an already translated line. MaLiLib labels run their text through the translator again,
	 * which formats it, so a literal "%" (for example "28.2%") is escaped first.
	 */
	protected void label(int x, int y, int color, String text) {
		if (this.visible(y, 12)) {
			this.addLabel(x, y - this.scroll, this.getStringWidth(text), 12, color, text.replace("%", "%%"));
		}
	}

	/** Adds the button when it is in view; returns it either way so callers can measure it. */
	protected <T extends ButtonBase> T button(T button, IButtonActionListener listener) {
		int y = button.getY();
		if (this.visible(y, button.getHeight())) {
			button.setPosition(button.getX(), y - this.scroll);
			this.addButton(button, listener);
		}
		return button;
	}

	/** Word-wrapped grey text; returns the next free y. */
	protected int wrapped(int x, int y, int width, int color, String text) {
		StringBuilder line = new StringBuilder();
		for (String word : text.split("\\s+")) {
			String candidate = line.isEmpty() ? word : line + " " + word;
			if (!line.isEmpty() && this.getStringWidth(candidate) > width) {
				this.label(x, y, color, line.toString());
				y += 11;
				line.setLength(0);
				line.append(word);
			} else {
				if (!line.isEmpty()) line.append(' ');
				line.append(word);
			}
		}
		if (!line.isEmpty()) {
			this.label(x, y, color, line.toString());
			y += 11;
		}
		return y + 3;
	}

	@Override
	public boolean onMouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
		if (super.onMouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)) return true;
		int max = this.maxScroll();
		if (max <= 0 || verticalAmount == 0) return false;
		int next = Math.max(0, Math.min(max, this.scroll - (int) Math.signum(verticalAmount) * SCROLL_STEP));
		if (next != this.scroll) {
			this.scroll = next;
			this.initGui();
		}
		return true;
	}

	@Override
	protected void drawContents(GuiContext ctx, int mouseX, int mouseY, float partialTicks) {
		super.drawContents(ctx, mouseX, mouseY, partialTicks);
		int max = this.maxScroll();
		if (max <= 0) return;
		int track = this.contentBottom - this.contentTop;
		int total = track + max;
		int thumb = Math.max(12, track * track / total);
		int thumbY = this.contentTop + (track - thumb) * this.scroll / max;
		int x = this.getScreenWidth() - 6;
		RenderUtils.drawRect(ctx, x, this.contentTop, 3, track, 0x40FFFFFF);
		RenderUtils.drawRect(ctx, x, thumbY, 3, thumb, 0xC0FFFFFF);
	}
}
