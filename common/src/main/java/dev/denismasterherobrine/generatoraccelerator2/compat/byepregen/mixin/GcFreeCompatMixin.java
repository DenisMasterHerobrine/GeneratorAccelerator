package dev.denismasterherobrine.generatoraccelerator2.compat.byepregen.mixin;

import dev.denismasterherobrine.generatoraccelerator2.compat.Takeover;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * With C2ME installed, ByePregen registers a chunk serializer with it that hands over finished bytes. C2ME's own chunk storage takes
 * them, but GA2 replaces that storage ({@link Takeover}), and every such save then threw on the IO thread. ByePregen registers from its
 * mod constructor, so cancelling its mixins does not stop it. Without C2ME or its Forge port FastChunkGen the method does nothing.
 */
@Mixin(targets = "com.moepus.byepregen.integration.c2me.GcFreeCompat", remap = false)
public abstract class GcFreeCompatMixin {
    @Inject(method = "register()V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void ga2$keepC2MeSerializer(CallbackInfo ci) {
        if (Takeover.enabled()) {
            ci.cancel();
        }
    }
}
