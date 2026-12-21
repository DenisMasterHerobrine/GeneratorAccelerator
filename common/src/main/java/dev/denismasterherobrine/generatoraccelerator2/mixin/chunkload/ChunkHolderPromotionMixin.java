package dev.denismasterherobrine.generatoraccelerator2.mixin.chunkload;

import dev.denismasterherobrine.generatoraccelerator2.chunkload.ChunkLoadStats;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.FullChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Entities that outlive their chunk. Vanilla reports a chunk's promotion, which makes its entities part of the level, in a task on the
 * server thread. A demotion is reported at once and cancels the promotion, but a task that is already queued runs all the same and
 * makes the entities visible after the chunk is gone. They then stay in the level until the world closes, and everything that walks
 * the level's entities gets slower. Pregeneration mods that drop a chunk as soon as it is done leave tens of thousands that way. Here a
 * queued promotion runs only while no demotion came after it. A later promotion queues a task of its own.
 */
@Mixin(ChunkHolder.class)
public abstract class ChunkHolderPromotionMixin {
    /** Demotions so far. Server thread, as every caller here. */
    @Unique
    private int ga2$demotions;

    @Inject(method = "demoteFullChunk", at = @At("HEAD"), require = 0)
    private void ga2$demoted(ChunkMap chunkMap, FullChunkStatus status, CallbackInfo ci) {
        this.ga2$demotions++;
    }

    @ModifyArg(method = "scheduleFullChunkPromotion", at = @At(value = "INVOKE",
        target = "Ljava/util/concurrent/CompletableFuture;thenRunAsync(Ljava/lang/Runnable;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"),
        index = 0, require = 0)
    private Runnable ga2$unlessDemoted(Runnable report) {
        int demotions = this.ga2$demotions;
        return () -> {
            if (this.ga2$demotions == demotions) {
                report.run();
            } else {
                ChunkLoadStats.LATE_PROMOTIONS.increment();
            }
        };
    }
}
