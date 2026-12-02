package com.logisticmatica.mixin.litematica;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import fi.dy.masa.litematica.data.SchematicHolder;
import fi.dy.masa.litematica.schematic.LitematicaSchematic;

import com.logisticmatica.client.ContainerTracker;
import com.logisticmatica.client.SubstitutionManager;

/**
 * Re-applies stored material substitutions whenever a schematic enters the holder, so a swap defined
 * in an earlier session is restored as soon as the schematic is loaded — without the {@code .litematic}
 * on disk ever having been altered.
 *
 * <p>Two paths add schematics: {@code addSchematic} (the "Load schematic" GUI) and {@code getOrLoad},
 * which Litematica uses when it restores saved placements on join. The second one does not go through
 * {@code addSchematic}, so it is hooked separately; each loaded instance is handled once.
 *
 * <p>{@code remap = false}: the target is Litematica's own class/method.
 */
@Mixin(value = SchematicHolder.class, remap = false)
public class MixinSchematicHolder {
	@Unique
	private final Set<LitematicaSchematic> logisticmatica$restored = Collections.newSetFromMap(new WeakHashMap<>());

	@Inject(method = "addSchematic", at = @At("TAIL"), remap = false)
	private void logisticmatica$reapplySubstitutions(LitematicaSchematic schematic, boolean allowDuplicates, CallbackInfo ci) {
		this.logisticmatica$restored.add(schematic);
		ContainerTracker.getInstance().reconcileSchematic(schematic);
		SubstitutionManager.getInstance().reapply(schematic);
	}

	@Inject(method = "getOrLoad", at = @At("RETURN"), remap = false)
	private void logisticmatica$reapplyOnLoad(java.nio.file.Path file, CallbackInfoReturnable<LitematicaSchematic> cir) {
		LitematicaSchematic schematic = cir.getReturnValue();
		if (schematic != null && this.logisticmatica$restored.add(schematic)) {
			ContainerTracker.getInstance().reconcileSchematic(schematic);
			SubstitutionManager.getInstance().reapply(schematic);
		}
	}
}
