package dev.denismasterherobrine.generatoraccelerator2.mixin.storage;

import dev.denismasterherobrine.generatoraccelerator2.storage.FastCount;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A container with its own palette counts its entries through a table ({@link FastCount}). Applied late so the mixin plugin sees
 * other mods' changes (hook {@code storage.fastCount}).
 */
@Mixin(value = PalettedContainer.class, priority = 5000)
public abstract class PalettedContainerCountMixin<T> {
    @Shadow private volatile PalettedContainer.Data<T> data;

    @Inject(method = "count", at = @At("HEAD"), cancellable = true)
    private void ga2$fastCount(PalettedContainer.CountConsumer<T> consumer, CallbackInfo ci) {
        if (FastCount.on() && FastCount.count(this.data, consumer)) {
            ci.cancel();
        }
    }
}
