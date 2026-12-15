package dev.denismasterherobrine.generatoraccelerator2.mixin.carver;

import dev.denismasterherobrine.generatoraccelerator2.carver.CarvingMaskRelease;
import java.util.Map;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.GenerationStep;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A chunk's carving masks dropped once carved ({@link CarvingMaskRelease}). The chunk remembers which steps it dropped, and a later
 * request for such a mask turns the drop off. Applied late so the mixin plugin sees other mods' changes (hook
 * {@code carvers.maskRelease}).
 */
@Mixin(value = ProtoChunk.class, priority = 5000)
public abstract class ProtoChunkCarvingMasksMixin implements CarvingMaskRelease.Masks {
    @Shadow @Final private Map<GenerationStep.Carving, CarvingMask> carvingMasks;

    /** Bit per dropped step. */
    @Unique
    private volatile int ga2$droppedMasks;

    @Override
    public CarvingMask ga2$dropCarvingMask(GenerationStep.Carving step) {
        this.ga2$droppedMasks |= 1 << step.ordinal();
        return this.carvingMasks.remove(step);
    }

    @Inject(method = "getOrCreateCarvingMask", at = @At("HEAD"))
    private void ga2$readAfterDrop(GenerationStep.Carving step, CallbackInfoReturnable<CarvingMask> cir) {
        if ((this.ga2$droppedMasks & 1 << step.ordinal()) != 0) {
            CarvingMaskRelease.readAfterDrop(((ProtoChunk) (Object) this).getPos(), step);
        }
    }
}
