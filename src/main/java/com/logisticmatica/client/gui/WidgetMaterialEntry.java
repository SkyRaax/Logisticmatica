package com.logisticmatica.client.gui;

import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;

import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.world.item.ItemStack;

import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.Message.MessageType;
import fi.dy.masa.malilib.gui.widgets.WidgetListEntryBase;
import fi.dy.masa.malilib.render.GuiContext;
import fi.dy.masa.malilib.render.RenderUtils;
import fi.dy.masa.malilib.util.StringUtils;

import fi.dy.masa.litematica.materials.MaterialListEntry;

import com.logisticmatica.client.ContainerLocator;
import com.logisticmatica.client.FocusState;
import com.logisticmatica.client.MaterialAmounts;
import com.logisticmatica.client.MaterialLocations;
import com.logisticmatica.client.MaterialView;
import com.logisticmatica.client.Waypoint;
import com.logisticmatica.client.config.Configs;
import com.logisticmatica.client.notify.Notify;

/**
 * A single row in {@link WidgetListMaterialView}: the item icon, the item display name, and a
 * right-aligned "have / need" count. The count is coloured with the mod's configured HAVE colour
 * when the player already has enough, otherwise the MISSING colour. Row backgrounds alternate
 * (and lighten on hover/selection) to match Litematica's material-list rows.
 *
 * <p>Hovering shows where the material is (inventory and marked containers, F1). Left click lights up
 * every container that holds it; right click starts the HUD waypoint to the nearest one (F11).
 */
public class WidgetMaterialEntry extends WidgetListEntryBase<MaterialListEntry>
{
	private static final int TOOLTIP_CONTAINERS = 8;

	@Nullable private final MaterialListEntry entry;
	private final boolean isOdd;
	@Nullable private MaterialLocations.Result hoverCache;
	private long hoverCacheExpiresAt;

	public WidgetMaterialEntry(int x, int y, int width, int height, boolean isOdd,
			@Nullable MaterialListEntry entry, int listIndex)
	{
		super(x, y, width, height, entry, listIndex);

		this.entry = entry;
		this.isOdd = isOdd;
	}

	@Override
	public void render(GuiContext ctx, int mouseX, int mouseY, boolean selected)
	{
		// Row background: lighter when hovered/selected, otherwise alternating dark shades.
		if (selected || this.isMouseOver(mouseX, mouseY))
		{
			RenderUtils.drawRect(ctx, this.x, this.y, this.width, this.height, 0xA0707070);
		}
		else if (this.isOdd)
		{
			RenderUtils.drawRect(ctx, this.x, this.y, this.width, this.height, 0xA0101010);
		}
		else
		{
			RenderUtils.drawRect(ctx, this.x, this.y, this.width, this.height, 0xA0303030);
		}

		if (this.entry != null)
		{
			ItemStack stack = this.entry.getStack();
			int textColor = Configs.Colors.TEXT.getIntegerValue();
			int iconX = this.x + 4;
			int iconY = this.y + 3;
			int textY = this.y + 7;

			int textX = iconX;
			if (Configs.Hud.SHOW_ITEM_ICONS.getBooleanValue()) {
				// Item icon, with a faint backing square like Litematica's rows.
				RenderUtils.drawRect(ctx, iconX, iconY, 16, 16, 0x20FFFFFF);
				ctx.renderItem(stack, iconX, iconY);
				textX += 20;
			}

			this.drawString(ctx, textX, textY, textColor, stack.getHoverName().getString());

			// Right-aligned "have / need" count, coloured by availability.
			int available = this.entry.getCountAvailable();
			int total = MaterialView.target(this.entry);
			int maxStack = stack.getMaxStackSize();
			String counts = MaterialAmounts.format(available, maxStack) + " / " + MaterialAmounts.format(total, maxStack);
			int countColor = available >= total
					? Configs.Colors.HAVE.getIntegerValue()
					: Configs.Colors.MISSING.getIntegerValue();
			int countX = this.x + this.width - this.getStringWidth(counts) - 6;
			this.drawString(ctx, countX, textY, countColor, counts);
		}

		super.render(ctx, mouseX, mouseY, selected);
	}

	@Override
	protected boolean onMouseClickedImpl(MouseButtonEvent click, boolean doubleClick) {
		if (this.entry == null) return false;
		ItemStack stack = this.entry.getStack();
		MaterialLocations.Result result = MaterialLocations.find(stack);
		String key = FocusState.getSchematicKey();
		if (result.containers().isEmpty() || key == null) {
			Waypoint.notifyNotFound(stack);
			return true;
		}
		if (click.button() == 1) {
			Waypoint.set(stack);
			Notify.show(MessageType.INFO, "logisticmatica.message.waypoint.set",
					stack.getHoverName().getString());
		} else {
			ContainerLocator.highlightAll(key, result.positions());
			Notify.show(MessageType.INFO, "logisticmatica.message.material.highlighted",
					result.containers().size(), stack.getHoverName().getString());
		}
		GuiBase.openGui(null);
		return true;
	}

	@Override
	public void postRenderHovered(GuiContext ctx, int mouseX, int mouseY, boolean selected) {
		super.postRenderHovered(ctx, mouseX, mouseY, selected);
		if (this.entry == null || !this.isMouseOver(mouseX, mouseY)) return;
		long now = System.currentTimeMillis();
		if (this.hoverCache == null || now >= this.hoverCacheExpiresAt) {
			this.hoverCache = MaterialLocations.find(this.entry.getStack());
			this.hoverCacheExpiresAt = now + 1_000L;
		}
		MaterialLocations.Result result = this.hoverCache;
		int maxStack = this.entry.getStack().getMaxStackSize();
		List<String> lines = new ArrayList<>();
		lines.add(this.entry.getStack().getHoverName().getString());
		lines.add(StringUtils.translate("logisticmatica.gui.material.inventory",
				MaterialAmounts.format(result.inventory(), maxStack)));
		if (result.containers().isEmpty()) {
			lines.add(StringUtils.translate("logisticmatica.gui.material.no_containers"));
		} else {
			lines.add(StringUtils.translate("logisticmatica.gui.material.containers",
					MaterialAmounts.format(result.inContainers(), maxStack), result.containers().size()));
			int shown = Math.min(TOOLTIP_CONTAINERS, result.containers().size());
			for (int i = 0; i < shown; i++) {
				MaterialLocations.Location location = result.containers().get(i);
				lines.add(StringUtils.translate("logisticmatica.gui.material.container_line",
						location.pos().getX(), location.pos().getY(), location.pos().getZ(),
						Math.round(Math.sqrt(location.distanceSq())), MaterialAmounts.format(location.count(), maxStack)));
			}
			if (result.containers().size() > shown) {
				lines.add(StringUtils.translate("logisticmatica.gui.label.container.more", result.containers().size() - shown));
			}
			lines.add(StringUtils.translate("logisticmatica.gui.material.click_hint"));
		}
		RenderUtils.drawHoverText(ctx, mouseX, mouseY, lines);
	}
}
