package com.logisticmatica.mixin.litematica;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.gui.screens.Screen;

import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.render.GuiContext;

import com.logisticmatica.client.config.Configs;
import com.logisticmatica.client.notify.NotificationRenderer;

/**
 * Two small hooks into MaLiLib's base screen:
 * <ul>
 *   <li>draws Logisticmatica's pop-ups in the top right corner of every MaLiLib screen, after the
 *       screen's own messages, so they never sit on top of a list;</li>
 *   <li>"Esc Closes All Menus": in Logisticmatica's screens, Esc then closes everything and
 *       Shift + Esc goes back one level (MaLiLib's default is the other way round).</li>
 * </ul>
 * {@code remap = false}: MaLiLib's own class and methods.
 */
@Mixin(value = GuiBase.class, remap = false)
public abstract class MixinMalilibGuiBase {
	@Inject(method = "drawGuiMessages", at = @At("TAIL"), remap = false)
	private void logisticmatica$drawPopups(GuiContext ctx, CallbackInfo ci) {
		NotificationRenderer.drawInScreen(ctx, (Screen) (Object) this);
	}

	@ModifyVariable(method = "closeGui", at = @At("HEAD"), argsOnly = true, remap = false)
	private boolean logisticmatica$escClosesAll(boolean showParent) {
		if (Configs.Generic.ESC_CLOSES_ALL.getBooleanValue()
				&& this.getClass().getName().startsWith("com.logisticmatica.")) {
			return !showParent;
		}
		return showParent;
	}
}
