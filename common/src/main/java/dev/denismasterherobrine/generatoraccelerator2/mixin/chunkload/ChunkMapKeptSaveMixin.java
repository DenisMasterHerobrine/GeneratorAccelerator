package dev.denismasterherobrine.generatoraccelerator2.mixin.chunkload;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.generatoraccelerator2.compat.chunky.ChunkyHolds;
import dev.denismasterherobrine.generatoraccelerator2.memory.UnloadBacklog;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.util.Queue;
import java.util.function.BooleanSupplier;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Leaves the chunks {@link ChunkyHolds} keeps out of the early saves in {@code saveChunksEagerly}. They are saved when they are let
 * go. Only this per-tick loop skips them. Autosaves, {@code /save-all} and shutdown go through
 * {@code saveAllChunks} and still save them. Also reports how far the unloads are behind ({@link UnloadBacklog}).
 */
@Mixin(ChunkMap.class)
public abstract class ChunkMapKeptSaveMixin {
    @Shadow @Final ServerLevel level;
    @Shadow @Final private Long2ObjectLinkedOpenHashMap<ChunkHolder> pendingUnloads;
    @Shadow @Final private Queue<Runnable> unloadQueue;

    @Inject(method = "processUnloads", at = @At("TAIL"))
    private void ga2$reportBacklog(BooleanSupplier hasMoreTime, CallbackInfo ci) {
        UnloadBacklog.report(this, this.pendingUnloads.size() + this.unloadQueue.size());
    }

    @WrapOperation(method = "saveChunksEagerly", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/level/ChunkMap;saveChunkIfNeeded(Lnet/minecraft/server/level/ChunkHolder;J)Z"))
    private boolean ga2$notWhileKept(ChunkMap self, ChunkHolder holder, long now, Operation<Boolean> original) {
        ChunkyHolds holds = ((ChunkyHolds.Owner) this.level.getChunkSource()).ga2$chunkyHolds();
        if (holds != null && holds.isKept(holder.getPos().pack())) {
            return false;
        }
        return original.call(self, holder, now);
    }
}
