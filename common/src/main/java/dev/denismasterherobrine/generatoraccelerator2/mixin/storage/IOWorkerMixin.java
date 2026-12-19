package dev.denismasterherobrine.generatoraccelerator2.mixin.storage;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.generatoraccelerator2.memory.WriteBacklog;
import dev.denismasterherobrine.generatoraccelerator2.storage.Ga2RegionStorage;
import dev.denismasterherobrine.generatoraccelerator2.storage.ParallelRead;
import dev.denismasterherobrine.generatoraccelerator2.storage.Precompress;
import dev.denismasterherobrine.generatoraccelerator2.storage.RegionScan;
import dev.denismasterherobrine.generatoraccelerator2.storage.WriteBatches;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SequencedMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;
import net.minecraft.util.thread.PriorityConsecutiveExecutor;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Runs the old-chunk scan of a region ({@code createOldDataForRegion}) on the IO thread in 16 tasks of 64 chunks
 * ({@link RegionScan}), so loads queued meanwhile still get their turn and no pool worker waits on 1024 scans.
 * Blending requests this scan before generating near a region for the first time. Saved chunks are compressed on the
 * worker pool ({@link Precompress}), and loaded chunks are parsed on the worker pool ({@link ParallelRead}). While many saves
 * wait, one is written after each request ({@link WriteBacklog}).
 */
@Mixin(value = IOWorker.class, priority = 5000)
public abstract class IOWorkerMixin implements WriteBacklog.Storage {
    @Unique
    private static final Logger GA2$LOGGER = LogUtils.getLogger();
    /** IOWorker's own logger name, so read failures read as vanilla's. */
    @Unique
    private static final Logger GA2$IO_LOGGER = LoggerFactory.getLogger(IOWorker.class);

    @Shadow @Final private SequencedMap<ChunkPos, IOWorker.PendingStore> pendingWrites;
    @Shadow @Final private RegionFileStorage storage;
    @Shadow private PriorityConsecutiveExecutor consecutiveExecutor;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void ga2$register(RegionStorageInfo info, Path folder, boolean sync, CallbackInfo ci) {
        if ("chunk".equals(info.type())) {
            WriteBacklog.opened(this);
        }
    }

    @Override
    public int ga2$pendingWrites() {
        return this.pendingWrites.size();
    }

    @Shadow
    private void runStore(ChunkPos pos, IOWorker.PendingStore store) {
        throw new AssertionError();
    }

    /**
     * Writes the oldest waiting save after each request while many wait. Vanilla writes only when no request waits, so a steady
     * stream of loads holds the writes back and their tags fill the heap ({@link WriteBacklog}). The IO thread then writes at
     * the pace it answers requests, and generation that waits for its loads waits for the disk too. The request's own answer
     * is already given. After a write this runs again, so that write is followed by one more.
     */
    @Inject(method = "tellStorePending", at = @At("HEAD"))
    private void ga2$writeAlong(CallbackInfo ci) {
        if (!WriteBacklog.writeAlong(this.pendingWrites.size())) {
            return;
        }
        Map.Entry<ChunkPos, IOWorker.PendingStore> oldest = this.pendingWrites.pollFirstEntry();
        this.runStore(oldest.getKey(), oldest.getValue());
        WriteBacklog.WRITTEN_ALONG.increment();
    }

    @Shadow
    private void tellStorePending() {
        throw new AssertionError();
    }

    /**
     * Writes the saves that wait as one group ({@link WriteBatches}): vanilla's order, up to {@link WriteBatches#MAX_SAVES} of them
     * or until the group ran for {@link WriteBatches#BUDGET_NANOS}. Each region file gets its chunks' bytes, then one header
     * write, and each save is answered once its file is written. A removal ends the group before it and is left to vanilla's
     * task, as is a save that waits alone.
     */
    @Inject(method = "storePendingChunk", at = @At("HEAD"), cancellable = true)
    private void ga2$storeGroup(CallbackInfo ci) {
        Ga2RegionStorage storage = (Ga2RegionStorage) (Object) this.storage;
        if (this.consecutiveExecutor != null && Precompress.enabled()) {
            // the saves a burst left without a pool task get one now, ahead of this thread
            storage.ga2$precompress().topUp(this::ga2$waitingTag);
        }
        if (this.pendingWrites.size() < 2 || this.consecutiveExecutor == null || !WriteBatches.enabled()) {
            return;
        }
        Iterator<Map.Entry<ChunkPos, IOWorker.PendingStore>> waiting = this.pendingWrites.entrySet().iterator();
        Map.Entry<ChunkPos, IOWorker.PendingStore> entry = waiting.next();
        if (entry.getValue().data == null) {
            return;
        }
        WriteBatches.Batch batch = storage.ga2$beginBatch();
        long start = System.nanoTime();
        try {
            while (true) {
                ChunkPos pos = entry.getKey();
                IOWorker.PendingStore store = entry.getValue();
                waiting.remove();
                batch.begin(pos, store.result);
                try {
                    storage.ga2$store(pos, store.data);
                    batch.written(GA2$LOGGER);
                } catch (Exception exception) {
                    batch.failed(exception);
                }
                if (batch.saves() >= WriteBatches.MAX_SAVES || !waiting.hasNext() || !WriteBatches.ENABLED
                    || System.nanoTime() - start > WriteBatches.BUDGET_NANOS) {
                    break;
                }
                entry = waiting.next();
                if (entry.getValue().data == null) {
                    break;
                }
            }
        } finally {
            storage.ga2$endBatch(GA2$IO_LOGGER);
        }
        this.tellStorePending();
        ci.cancel();
    }

    /** The tag of the chunk's waiting save, or null. On the IO thread. */
    @Unique
    @Nullable
    private CompoundTag ga2$waitingTag(ChunkPos pos) {
        IOWorker.PendingStore store = this.pendingWrites.get(pos);
        return store == null ? null : store.data;
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void ga2$closing(CallbackInfo ci) {
        WriteBacklog.closed(this);
    }

    @Shadow
    private <T> CompletableFuture<T> submitTask(Supplier<T> task) {
        throw new AssertionError();
    }

    @Shadow
    private boolean isOldChunk(CompoundTag tag) {
        throw new AssertionError();
    }

    @Inject(method = "createOldDataForRegion", at = @At("HEAD"), cancellable = true)
    private void ga2$scanRegionOnce(int regionX, int regionZ, CallbackInfoReturnable<CompletableFuture<BitSet>> cir) {
        if (!RegionScan.enabled() || this.consecutiveExecutor == null) {
            // a mod that replaced the IO worker's executor (C2ME's chunk IO) answers through its own code
            return;
        }
        // the region's chunks in vanilla's order, in 16 tasks of 64 so loads queued meanwhile still get their turn
        List<ChunkPos> chunks = ChunkPos.rangeClosed(ChunkPos.minFromRegion(regionX, regionZ), ChunkPos.maxFromRegion(regionX, regionZ)).toList();
        BitSet bitset = new BitSet();
        CompletableFuture<BitSet> result = CompletableFuture.completedFuture(bitset);
        for (int from = 0; from < chunks.size(); from += RegionScan.BATCH) {
            List<ChunkPos> batch = chunks.subList(from, Math.min(chunks.size(), from + RegionScan.BATCH));
            result = result.thenCompose(bits -> this.submitTask(() -> {
                for (ChunkPos pos : batch) {
                    this.ga2$scanOne(pos, bits);
                }
                return bits;
            }));
        }
        RegionScan.SCANS.increment();
        cir.setReturnValue(result);
    }

    /** The body of the {@code scanChunk} task plus vanilla's old-chunk test, for one chunk. */
    @Unique
    private void ga2$scanOne(ChunkPos pos, BitSet bitset) {
        CollectFields fields = new CollectFields(new FieldSelector(IntTag.TYPE, "DataVersion"), new FieldSelector(CompoundTag.TYPE, "blending_data"));
        try {
            IOWorker.PendingStore pending = this.pendingWrites.get(pos);
            if (pending != null) {
                if (pending.data != null) {
                    pending.data.acceptAsRoot(fields);
                }
            } else {
                this.storage.scanChunk(pos, fields);
            }
        } catch (Exception exception) {
            GA2$LOGGER.warn("Failed to scan chunk {}", pos, exception);
            return;
        }
        if (fields.getResult() instanceof CompoundTag tag && this.isOldChunk(tag)) {
            bitset.set(pos.getRegionLocalZ() * 32 + pos.getRegionLocalX());
        }
    }

    /**
     * {@code loadAsync} with the parse moved to the worker pool ({@link ParallelRead}). The IO thread task matches vanilla up
     * to reading the chunk bytes. A pending write is copied on the pool too, an absent chunk answers empty, and a failure is
     * logged and passed on. The returned future completes when the pool has parsed the bytes or copied the tag.
     */
    @Inject(method = "loadAsync", at = @At("HEAD"), cancellable = true)
    private void ga2$parallelRead(ChunkPos pos, CallbackInfoReturnable<CompletableFuture<Optional<CompoundTag>>> cir) {
        if (this.consecutiveExecutor == null || !ParallelRead.appliesTo(this.storage.info().type()) || !ParallelRead.enabled()) {
            return;
        }
        CompletableFuture<Object> read = this.submitTask(() -> {
            IOWorker.PendingStore pending = this.pendingWrites.get(pos);
            if (pending != null) {
                // PendingStore.copyData, with the copy made on the pool. A stored tag does not change, and a newer save of the
                // chunk replaces the pending tag instead of changing it
                CompoundTag data = pending.data;
                return data == null ? Optional.empty() : new ParallelRead.Pending(data);
            }
            try {
                return ((Ga2RegionStorage) (Object) this.storage).ga2$readRaw(pos);
            } catch (Exception exception) {
                GA2$IO_LOGGER.warn("Failed to read chunk {}", pos, exception);
                return new ParallelRead.Failed(exception);
            }
        });
        CompletableFuture<Optional<CompoundTag>> out = new CompletableFuture<>();
        read.whenComplete((result, failure) -> {
            if (failure != null) {
                out.completeExceptionally(failure);
            } else if (result instanceof ParallelRead.Failed failed) {
                out.completeExceptionally(failed.exception());
            } else if (result instanceof ParallelRead.Unparsed raw) {
                ParallelRead.parseLater(raw, pos, out);
            } else if (result instanceof ParallelRead.Pending pending) {
                ParallelRead.copyLater(pending, out);
            } else {
                @SuppressWarnings("unchecked")
                Optional<CompoundTag> tag = (Optional<CompoundTag>) result;
                out.complete(tag);
            }
        });
        cir.setReturnValue(out);
    }

    /**
     * The saved chunk's tag goes to the worker pool for compression as soon as the IO thread has it. Vanilla's chunk map hands
     * the IO worker a supplier that waits for the tag's encoding on the pool. The IO thread then writes the chunk in a later
     * background task, by which time the pool has compressed it.
     */
    @ModifyVariable(method = "store(Lnet/minecraft/world/level/ChunkPos;Ljava/util/function/Supplier;)Ljava/util/concurrent/CompletableFuture;",
        at = @At("HEAD"), argsOnly = true)
    private Supplier<CompoundTag> ga2$precompress(Supplier<CompoundTag> supplier, ChunkPos pos) {
        if (this.consecutiveExecutor == null || !Precompress.enabled() || !"chunk".equals(this.storage.info().type())) {
            return supplier;
        }
        Precompress precompress = ((Ga2RegionStorage) (Object) this.storage).ga2$precompress();
        return () -> {
            CompoundTag tag = supplier.get();
            if (tag != null && Precompress.enabled()) {
                precompress.submit(pos, tag);
            }
            return tag;
        };
    }
}
