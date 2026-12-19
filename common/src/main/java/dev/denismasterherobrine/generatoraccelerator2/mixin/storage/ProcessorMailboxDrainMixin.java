package dev.denismasterherobrine.generatoraccelerator2.mixin.storage;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.generatoraccelerator2.storage.IoDrain;
import it.unimi.dsi.fastutil.ints.Int2BooleanFunction;
import java.util.concurrent.Executor;
import net.minecraft.util.thread.ProcessorMailbox;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/**
 * A mailbox on the IO pool takes its queued tasks back to back in one turn ({@link IoDrain}). Vanilla's {@code run} polls one task
 * and asks the pool for another turn. Applied late so the mixin plugin sees other mods' changes (hook {@code storage.ioDrain}).
 */
@Mixin(value = ProcessorMailbox.class, priority = 5000)
public abstract class ProcessorMailboxDrainMixin {
    @Shadow @Final private Executor dispatcher;

    @WrapOperation(method = "run", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/util/thread/ProcessorMailbox;pollUntil(Lit/unimi/dsi/fastutil/ints/Int2BooleanFunction;)I"), require = 0)
    private int ga2$drain(ProcessorMailbox<?> self, Int2BooleanFunction one, Operation<Integer> original) {
        if (!IoDrain.appliesTo(this.dispatcher)) {
            return original.call(self, one);
        }
        int ran = original.call(self, IoDrain.MANY);
        IoDrain.ran(ran);
        return ran;
    }
}
