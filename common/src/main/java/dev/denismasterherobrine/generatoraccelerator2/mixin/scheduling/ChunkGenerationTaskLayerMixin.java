package dev.denismasterherobrine.generatoraccelerator2.mixin.scheduling;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.generatoraccelerator2.scheduling.LayerSkips;
import net.minecraft.server.level.ChunkGenerationTask;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * A layer of a generation task answers a chunk that already has the layer's status without vanilla's call ({@link LayerSkips}).
 * Applied late so the mixin plugin sees other mods' changes (hook {@code scheduling.layerSkips}).
 */
@Mixin(value = ChunkGenerationTask.class, priority = 5000)
public abstract class ChunkGenerationTaskLayerMixin {
    @WrapOperation(method = "scheduleLayer", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ChunkGenerationTask;"
        + "scheduleChunkInLayer(Lnet/minecraft/world/level/chunk/status/ChunkStatus;ZLnet/minecraft/server/level/GenerationChunkHolder;)Z"), require = 0)
    private boolean ga2$alreadyThere(ChunkGenerationTask task, ChunkStatus status, boolean needsGeneration, GenerationChunkHolder chunk,
                                     Operation<Boolean> original) {
        if (LayerSkips.on() && chunk.getChunkIfPresent(status) != null) {
            LayerSkips.skipped();
            return true;
        }
        LayerSkips.asked();
        return original.call(task, status, needsGeneration, chunk);
    }
}
