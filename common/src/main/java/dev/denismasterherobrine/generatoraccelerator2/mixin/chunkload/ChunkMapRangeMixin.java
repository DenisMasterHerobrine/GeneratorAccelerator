package dev.denismasterherobrine.generatoraccelerator2.mixin.chunkload;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.datafixers.util.Either;
import dev.denismasterherobrine.generatoraccelerator2.chunkload.RangeFutures;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.IntFunction;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The chunk map's side of {@link RangeFutures}. Applied late, so the mixin plugin sees other mods' changes to these methods first. */
@Mixin(value = ChunkMap.class, priority = 5000)
public abstract class ChunkMapRangeMixin implements RangeFutures.Owner {
    @Unique
    private RangeFutures ga2$ranges;

    @Override
    public RangeFutures ga2$ranges() {
        RangeFutures ranges = this.ga2$ranges;
        if (ranges == null) {
            ranges = new RangeFutures((ChunkMap) (Object) this);
            this.ga2$ranges = ranges;
        }
        return ranges;
    }

    @Inject(method = "getChunkRangeFuture", at = @At("HEAD"), cancellable = true)
    private void ga2$gather(ChunkHolder centre, int range, IntFunction<ChunkStatus> statusAt,
                            CallbackInfoReturnable<CompletableFuture<Either<List<ChunkAccess>, ChunkHolder.ChunkLoadingFailure>>> cir) {
        if (range > 0 && RangeFutures.enabled()) {
            cir.setReturnValue(this.ga2$ranges().gather(centre, range, statusAt));
        }
    }

    /** The steps of one chunk scheduled in one call share what they find. */
    @WrapMethod(method = "schedule")
    private CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> ga2$oneCall(ChunkHolder holder, ChunkStatus status,
            Operation<CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>> original) {
        if (!RangeFutures.enabled()) {
            return original.call(holder, status);
        }
        RangeFutures ranges = this.ga2$ranges();
        RangeFutures.Frame frame = ranges.enter(holder);
        try {
            return original.call(holder, status);
        } finally {
            if (frame != null) {
                ranges.leave(frame);
            }
        }
    }

    /** Right after the ticket levels changed the map's holders. */
    @Inject(method = "promoteChunkMap", at = @At("HEAD"))
    private void ga2$holdersChanged(CallbackInfoReturnable<Boolean> cir) {
        this.ga2$ranges().mapChanged();
    }

    @Inject(method = "processUnloads", at = @At("HEAD"))
    private void ga2$holdersLeave(BooleanSupplier hasMoreTime, CallbackInfo ci) {
        this.ga2$ranges().mapChanged();
    }

    /** A holder was taken out of the map. */
    @WrapOperation(method = "processUnloads", require = 0, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/level/ChunkMap;scheduleUnload(JLnet/minecraft/server/level/ChunkHolder;)V"))
    private void ga2$holderLeft(ChunkMap self, long pos, ChunkHolder holder, Operation<Void> original) {
        this.ga2$ranges().forget(pos);
        original.call(self, pos, holder);
    }

    /** The same for whoever else unloads a holder. */
    @Inject(method = "scheduleUnload", at = @At("HEAD"))
    private void ga2$unloadScheduled(long pos, ChunkHolder holder, CallbackInfo ci) {
        this.ga2$ranges().forget(pos);
    }

    /** The early save only asks whether the chunk can be saved now. An open wait answers that without linking every wait. */
    @WrapOperation(method = "saveChunkIfNeeded", require = 0, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/level/ChunkHolder;getChunkToSave()Ljava/util/concurrent/CompletableFuture;"))
    @SuppressWarnings("unchecked")
    private CompletableFuture<ChunkAccess> ga2$askWaits(ChunkHolder holder, Operation<CompletableFuture<ChunkAccess>> original) {
        CompletableFuture<?> open = ((RangeFutures.Holder) holder).ga2$openSaveWait();
        return open != null ? (CompletableFuture<ChunkAccess>) open : original.call(holder);
    }
}
