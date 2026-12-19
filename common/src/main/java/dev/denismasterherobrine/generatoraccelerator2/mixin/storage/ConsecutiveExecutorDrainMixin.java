package dev.denismasterherobrine.generatoraccelerator2.mixin.storage;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.generatoraccelerator2.storage.IoDrain;
import java.util.concurrent.Executor;
import net.minecraft.util.thread.AbstractConsecutiveExecutor;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/**
 * A consecutive executor on the IO pool takes its queued tasks back to back in one turn ({@link IoDrain}). Vanilla's {@code run}
 * polls one task and asks the pool for another turn. Applied late so the mixin plugin sees other mods' changes (hook
 * {@code storage.ioDrain}).
 */
@Mixin(value = AbstractConsecutiveExecutor.class, priority = 5000)
public abstract class ConsecutiveExecutorDrainMixin {
    @Shadow @Final private Executor executor;

    @WrapOperation(method = "run", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/util/thread/AbstractConsecutiveExecutor;pollTask()Z"), require = 0)
    private boolean ga2$drain(AbstractConsecutiveExecutor<?> self, Operation<Boolean> original) {
        if (!IoDrain.appliesTo(this.executor)) {
            return original.call(self);
        }
        int ran = 0;
        while (ran < IoDrain.MAX_TASKS && original.call(self)) {
            ran++;
        }
        IoDrain.ran(ran);
        return ran > 0;
    }
}
