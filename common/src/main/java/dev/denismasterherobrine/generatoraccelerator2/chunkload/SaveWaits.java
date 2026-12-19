package dev.denismasterherobrine.generatoraccelerator2.chunkload;

import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import javax.annotation.Nullable;
import net.minecraft.world.level.chunk.ChunkAccess;

/**
 * The generation steps a chunk's save waits for, kept until the save future is read ({@link RangeFutures}). Vanilla links each of them
 * to the save future at once ({@code ChunkHolder.addSaveDependency}). Most are done long before anybody reads the future, and then
 * nothing has to be linked at all.
 *
 * <p>Only the chunk map's thread changes the list, as only that thread changes the save future in vanilla.
 */
public final class SaveWaits {
    /** Vanilla's {@code addSaveDependency}: the save keeps its chunk. */
    private static final BiFunction<ChunkAccess, Object, ChunkAccess> KEEP = (chunk, wait) -> chunk;

    private final Thread thread;
    private CompletableFuture<Object>[] waits = array(8);
    private int count;

    public SaveWaits(Thread thread) {
        this.thread = thread;
    }

    @SuppressWarnings("unchecked")
    private static CompletableFuture<Object>[] array(int size) {
        return new CompletableFuture[size];
    }

    /** Whether the calling thread may change the list. */
    public boolean mine() {
        return Thread.currentThread() == this.thread;
    }

    public boolean full() {
        return this.count == this.waits.length;
    }

    public void add(CompletableFuture<Object> wait) {
        this.waits[this.count++] = wait;
    }

    /** Drops the waits that are done and makes room. Returns {@code save}, linked to those that failed. */
    public CompletableFuture<ChunkAccess> clean(CompletableFuture<ChunkAccess> save) {
        CompletableFuture<Object>[] waits = this.waits;
        int count = this.count;
        int open = 0;
        for (int i = 0; i < count; i++) {
            CompletableFuture<Object> wait = waits[i];
            if (!wait.isDone()) {
                waits[open++] = wait;
            } else if (wait.isCompletedExceptionally()) {
                save = save.thenCombine(wait, KEEP);
            }
        }
        Arrays.fill(waits, open, count, null);
        this.count = open;
        if (open * 2 > waits.length) {
            this.waits = Arrays.copyOf(waits, waits.length * 2);
        }
        return save;
    }

    /** {@code save}, done once every wait is done too. A wait that went well changes nothing. Any thread. */
    public CompletableFuture<ChunkAccess> link(CompletableFuture<ChunkAccess> save) {
        CompletableFuture<Object>[] waits = this.waits;
        for (int i = 0, n = Math.min(this.count, waits.length); i < n; i++) {
            CompletableFuture<Object> wait = waits[i];
            if (wait != null && (!wait.isDone() || wait.isCompletedExceptionally())) {
                save = save.thenCombine(wait, KEEP);
            }
        }
        return save;
    }

    /** A wait that is not done, or null. The newest is the likeliest. Any thread. */
    @Nullable
    public CompletableFuture<Object> open() {
        CompletableFuture<Object>[] waits = this.waits;
        for (int i = Math.min(this.count, waits.length) - 1; i >= 0; i--) {
            CompletableFuture<Object> wait = waits[i];
            if (wait != null && !wait.isDone()) {
                return wait;
            }
        }
        return null;
    }
}
