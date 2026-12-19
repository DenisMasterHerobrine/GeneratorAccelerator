package dev.denismasterherobrine.generatoraccelerator2.mixin.carver;

import dev.denismasterherobrine.generatoraccelerator2.carver.CarvingMaskRelease;
import javax.annotation.Nullable;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ProtoChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A chunk's carving mask dropped once carved ({@link CarvingMaskRelease}). The chunk remembers the drop, and a later request for
 * the mask turns the drop off. Applied late so the mixin plugin sees other mods' changes (hook {@code carvers.maskRelease}).
 */
@Mixin(value = ProtoChunk.class, priority = 5000)
public abstract class ProtoChunkCarvingMasksMixin implements CarvingMaskRelease.Masks {
    @Shadow @Nullable private CarvingMask carvingMask;

    @Unique
    private volatile boolean ga2$maskDropped;

    @Override
    public CarvingMask ga2$dropCarvingMask() {
        this.ga2$maskDropped = true;
        CarvingMask mask = this.carvingMask;
        this.carvingMask = null;
        return mask;
    }

    @Inject(method = "getOrCreateCarvingMask", at = @At("HEAD"))
    private void ga2$readAfterDrop(CallbackInfoReturnable<CarvingMask> cir) {
        if (this.ga2$maskDropped) {
            CarvingMaskRelease.readAfterDrop(((ProtoChunk) (Object) this).getPos());
        }
    }
}
