package dev.denismasterherobrine.generatoraccelerator2.mixin.scheduling;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * A chunk status keeps its name. {@code getName} asks the registry for the status' key and joins namespace and path into a new
 * string on every call, and {@code ChunkStep.apply} calls it for every step of every chunk (the argument of a profiler event that
 * is made only while a recording runs). That was a tenth of the chunk scheduling thread's time in a profiled pregeneration
 * (Dec 2026). The key of a registered status does not change, so the first answer is kept.
 */
@Mixin(ChunkStatus.class)
public abstract class ChunkStatusNameMixin {
    @Unique
    private String ga2$name;

    @WrapMethod(method = "getName")
    private String ga2$keptName(Operation<String> original) {
        String name = this.ga2$name;
        if (name == null) {
            name = original.call();
            this.ga2$name = name;
        }
        return name;
    }
}
