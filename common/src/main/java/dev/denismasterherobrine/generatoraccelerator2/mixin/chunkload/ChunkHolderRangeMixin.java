package dev.denismasterherobrine.generatoraccelerator2.mixin.chunkload;

import dev.denismasterherobrine.generatoraccelerator2.chunkload.RangeFutures;
import dev.denismasterherobrine.generatoraccelerator2.chunkload.SaveWaits;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A holder's side of {@link RangeFutures}: the steps its save waits for are linked to the save future when that future is read. */
@Mixin(value = ChunkHolder.class, priority = 5000)
public abstract class ChunkHolderRangeMixin implements RangeFutures.Holder {
    @Shadow
    private CompletableFuture<ChunkAccess> chunkToSave;
    @Shadow @Final
    private ChunkHolder.PlayerProvider playerProvider;
    @Shadow @Final
    ChunkPos pos;

    @Unique
    private SaveWaits ga2$saveWaits;

    @Override
    public void ga2$addSaveWait(CompletableFuture<Object> wait, Thread thread) {
        SaveWaits waits = this.ga2$saveWaits;
        if (waits == null) {
            waits = new SaveWaits(thread);
            this.ga2$saveWaits = waits;
        } else if (waits.full()) {
            this.chunkToSave = waits.clean(this.chunkToSave);
        }
        waits.add(wait);
    }

    @Override
    public CompletableFuture<Object> ga2$openSaveWait() {
        SaveWaits waits = this.ga2$saveWaits;
        return waits == null ? null : waits.open();
    }

    @Override
    public void ga2$forgetSaveWaits() {
        this.ga2$saveWaits = null;
    }

    /** The chunk became a full one. Every status gives its wrapper from now on. */
    @Inject(method = "replaceProtoChunk", at = @At("RETURN"))
    private void ga2$chunkReplaced(ImposterProtoChunk chunk, CallbackInfo ci) {
        if (this.playerProvider instanceof RangeFutures.Owner map) {
            map.ga2$ranges().forget(this.pos.toLong());
        }
    }

    @Inject(method = "getChunkToSave", at = @At("HEAD"), cancellable = true)
    private void ga2$linkSaveWaits(CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        SaveWaits waits = this.ga2$saveWaits;
        if (waits == null) {
            return;
        }
        CompletableFuture<ChunkAccess> linked = waits.link(this.chunkToSave);
        if (waits.mine()) {
            this.chunkToSave = linked;
            this.ga2$saveWaits = null;
        } else {
            // another thread only looks
            cir.setReturnValue(linked);
        }
    }
}
