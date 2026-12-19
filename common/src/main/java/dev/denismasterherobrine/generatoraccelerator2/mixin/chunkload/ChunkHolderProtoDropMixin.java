package dev.denismasterherobrine.generatoraccelerator2.mixin.chunkload;

import com.mojang.datafixers.util.Either;
import dev.denismasterherobrine.generatoraccelerator2.chunkload.RangeFutures;
import dev.denismasterherobrine.generatoraccelerator2.memory.ProtoDrops;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A holder's side of letting idle chunks go ({@link ProtoDrops}): the mark on a level change, the last use, the generations that
 * read or write the chunk, the reset.
 */
@Mixin(ChunkHolder.class)
public abstract class ChunkHolderProtoDropMixin implements ProtoDrops.Holder {
    @Unique
    private static final AtomicIntegerFieldUpdater<ChunkHolder> GA2_GENERATIONS = AtomicIntegerFieldUpdater.newUpdater(ChunkHolder.class, "ga2$generations");

    @Shadow @Final
    private AtomicReferenceArray<CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>> futures;
    @Shadow
    private CompletableFuture<ChunkAccess> chunkToSave;

    @Unique
    private volatile int ga2$lastUse;
    /**
     * Generation steps scheduled on this chunk or a chunk whose step reads or writes it, not finished yet ({@code ChunkMapProtoDropMixin}).
     * The save dependency of a neighbour only waits for the chunks to be there, not for the step that writes into them.
     */
    @Unique
    private volatile int ga2$generations;

    /** Server thread, as ModernFix's mark (it queued one task per call instead). */
    @Inject(method = "updateFutures", at = @At("TAIL"))
    private void ga2$markIdle(ChunkMap chunkMap, Executor executor, CallbackInfo ci) {
        if (!ProtoDrops.active()) {
            return;
        }
        ChunkHolder self = (ChunkHolder) (Object) this;
        int level = self.getTicketLevel();
        if (level >= ChunkLevel.byStatus(FullChunkStatus.FULL) + 2 && ChunkLevel.isLoaded(level)) {
            ((ProtoDrops.Owner) chunkMap).ga2$markIdle(self.getPos().toLong());
        }
    }

    /** Work the save waits for: a neighbour's generation step. Any thread. */
    @Inject(method = "addSaveDependency", at = @At("RETURN"))
    private void ga2$usedNow(String source, CompletableFuture<?> future, CallbackInfo ci) {
        this.ga2$lastUse = ProtoDrops.tick;
    }

    @Override
    public void ga2$used(int tick) {
        this.ga2$lastUse = tick;
    }

    @Override
    public int ga2$lastUse() {
        return this.ga2$lastUse;
    }

    @Override
    public boolean ga2$busy() {
        return this.ga2$generations > 0 || !this.chunkToSave.isDone() || ((RangeFutures.Holder) this).ga2$openSaveWait() != null;
    }

    @Override
    public void ga2$generationStarted() {
        GA2_GENERATIONS.incrementAndGet((ChunkHolder) (Object) this);
    }

    @Override
    public void ga2$generationDone() {
        GA2_GENERATIONS.decrementAndGet((ChunkHolder) (Object) this);
    }

    /** ModernFix's reset: every status future and the save dependencies. */
    @Override
    public void ga2$resetFutures() {
        for (int i = 0; i < this.futures.length(); i++) {
            this.futures.set(i, null);
        }
        this.chunkToSave = CompletableFuture.completedFuture(null);
        ((RangeFutures.Holder) this).ga2$forgetSaveWaits();
    }
}
