package dev.denismasterherobrine.generatoraccelerator2.mixin.carver;

import dev.denismasterherobrine.generatoraccelerator2.carver.CarvingMaskRelease;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.placement.CarvingMaskPlacement;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Notes the carving step of every {@code carving_mask} placement made, from the registry, inline in a feature or a pool. That step's
 * masks are kept ({@link CarvingMaskRelease}). Applied late so the mixin plugin sees other mods' changes (hook
 * {@code carvers.maskRelease}).
 */
@Mixin(value = CarvingMaskPlacement.class, priority = 5000)
public abstract class CarvingMaskPlacementMixin {
    @Inject(method = "<init>*", at = @At("RETURN"))
    private void ga2$made(GenerationStep.Carving step, CallbackInfo ci) {
        CarvingMaskRelease.placementMade(step);
    }
}
