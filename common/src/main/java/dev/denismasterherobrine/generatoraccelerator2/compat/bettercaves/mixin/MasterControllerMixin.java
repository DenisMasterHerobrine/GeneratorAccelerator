package dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.Set;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Better Caves' cave carver with several chunks carved at once. One controller per level carves every chunk and remembers the carved
 * chunks in a {@code HashSet}. GA2 reads and writes that set under its lock. The rest of the controller is only read while carving.
 */
@Mixin(targets = "com.yungnickyoung.minecraft.bettercaves.worldgen.controller.MasterController", remap = false)
public abstract class MasterControllerMixin {
    @WrapOperation(method = "carve", at = @At(value = "INVOKE", target = "Ljava/util/Set;contains(Ljava/lang/Object;)Z"), require = 0)
    private boolean ga2$carvedBefore(Set<Object> carved, Object pos, Operation<Boolean> original) {
        synchronized (carved) {
            return original.call(carved, pos);
        }
    }

    @WrapOperation(method = "carve", at = @At(value = "INVOKE", target = "Ljava/util/Set;add(Ljava/lang/Object;)Z"), require = 0)
    private boolean ga2$carvedNow(Set<Object> carved, Object pos, Operation<Boolean> original) {
        synchronized (carved) {
            return original.call(carved, pos);
        }
    }
}
