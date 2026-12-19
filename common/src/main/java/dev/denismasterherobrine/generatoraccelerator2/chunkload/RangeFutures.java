package dev.denismasterherobrine.generatoraccelerator2.chunkload;

import com.mojang.datafixers.util.Either;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.memory.ProtoDrops;
import dev.denismasterherobrine.generatoraccelerator2.mixin.chunkload.ChunkMapUpdatingInvoker;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiConsumer;
import java.util.function.IntFunction;
import javax.annotation.Nullable;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;

/**
 * {@code ChunkMap.getChunkRangeFuture}: a future for the chunks around a chunk, each at the status the next generation step needs.
 * Most steps ask for 289 chunks, so a generated chunk asks about 1,700 times. Nearly all of them are ready by then. Vanilla still
 * made a tree of futures over all 289, and two more futures per neighbour for the neighbour's save to wait on. That was 40% of the
 * server thread while pregenerating.
 *
 * <ul>
 * <li>The neighbours are asked in vanilla's order, with vanilla's calls. A neighbour that is ready hands its chunk over at once. The
 * result waits for the others one at a time, the chunk itself first, because its own previous step ends last. It completes when the
 * last one is done, as vanilla's does, with the same list, the same failure text and the same exception.</li>
 * <li>Almost every neighbour is asked for its structure starts, by up to 289 chunks around it and six steps of each. Once they are
 * there, the chunk is kept by position ({@link #nearChunks}) until its holder leaves the map or the chunk is replaced by the full one.</li>
 * <li>{@code ChunkMap.schedule} runs a chunk's steps from the first missing one up, in one call. What one step found out about the
 * other neighbours holds for the next step of the same call ({@link Frame}).</li>
 * <li>A neighbour's save waits for the last step of the call that uses it. That step starts after the earlier ones are done. The
 * neighbour keeps a plain list of such waits ({@link SaveWaits}) and links them to its save future when somebody reads that
 * future.</li>
 * </ul>
 * {@code -Dgeneratoraccelerator2.rangeFutures=false} turns it off. It also stays off when another mod changes these methods or reads
 * the save future itself.
 */
public final class RangeFutures {
    private static final boolean SWITCH = !"false".equals(System.getProperty("generatoraccelerator2.rangeFutures"));
    private static final HookTargets.Hook HOOK = HookTargets.hook(HookTargets.CHUNK_RANGE_FUTURES);
    /** For the exactness test: off runs vanilla's method. */
    private static volatile boolean on = SWITCH;

    /** Ranges asked, those whose chunks were all ready, neighbours taken from the table of ready ones, futures waited for. */
    public static final LongAdder ASKED = new LongAdder();
    public static final LongAdder READY = new LongAdder();
    public static final LongAdder KNOWN = new LongAdder();
    public static final LongAdder WAITED = new LongAdder();

    /** The chunk map's side ({@code mixin.chunkload.ChunkMapRangeMixin}). */
    public interface Owner {
        RangeFutures ga2$ranges();
    }

    /** The holder's side ({@code mixin.chunkload.ChunkHolderRangeMixin}). */
    public interface Holder {
        /** The holder's chunk is saved after {@code wait} is done. Called on {@code thread}, the chunk map's. */
        void ga2$addSaveWait(CompletableFuture<Object> wait, Thread thread);

        /** A wait that is still open, or null. Its value is always null. */
        @Nullable
        CompletableFuture<Object> ga2$openSaveWait();

        /** Forgets the waits, with the holder's other futures. */
        void ga2$forgetSaveWaits();
    }

    public static boolean enabled() {
        return on && HOOK.allowed();
    }

    public static void setEnabled(boolean enabled) {
        on = enabled;
    }

    private final ChunkMap map;
    private final ChunkMapUpdatingInvoker holders;
    /** The {@code schedule} call running now, innermost first. */
    @Nullable
    private Frame top;
    /** The thread those calls run on. */
    @Nullable
    private Thread thread;
    /** Frames to use again. */
    @Nullable
    private Frame free;

    /**
     * Chunks whose structure starts are there, by position. One entry per slot: a square of {@link #NEAR} chunks a side has a slot
     * each. Only the chunk map's thread uses the table.
     */
    private long[] nearKeys;
    private ChunkAccess[] nearChunks;
    private ChunkHolder[] nearHolders;
    private static final int NEAR = 64;

    private static int slot(int x, int z) {
        return (z & NEAR - 1) * NEAR + (x & NEAR - 1);
    }

    /** The holder at {@code pos} leaves the map, or its chunk is replaced. */
    public void forget(long pos) {
        long[] keys = this.nearKeys;
        if (keys == null) {
            return;
        }
        int slot = slot(ChunkPos.getX(pos), ChunkPos.getZ(pos));
        if (keys[slot] == pos) {
            keys[slot] = ChunkPos.INVALID_CHUNK_POS;
            this.nearChunks[slot] = null;
            this.nearHolders[slot] = null;
        }
    }

    private void remember(long pos, ChunkHolder holder, ChunkAccess chunk) {
        if (holder.getClass() != ChunkHolder.class) {
            // another mod's holder may leave the map its own way
            return;
        }
        int slot = slot(ChunkPos.getX(pos), ChunkPos.getZ(pos));
        this.nearKeys[slot] = pos;
        this.nearChunks[slot] = chunk;
        this.nearHolders[slot] = holder;
    }

    public RangeFutures(ChunkMap map) {
        this.map = map;
        this.holders = (ChunkMapUpdatingInvoker) map;
    }

    /**
     * One chunk's {@code schedule} calls, from the outermost to its return. Holds the chunk's neighbours as the last range found them. The
     * map's holders change only between such calls, or while one of them waits for other chunks ({@link #mapChanged}).
     */
    public static final class Frame {
        @Nullable
        private Frame below;
        private ChunkHolder centre;
        private int depth;

        /** The largest range asked, or 0. The arrays hold its square row by row. */
        private int range;
        private ChunkHolder[] holders = new ChunkHolder[0];
        private ChunkStatus[] statuses = new ChunkStatus[0];
        private CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>[] futures = futures(0);

        /** Per range: the wait of the last such range asked, the last step that uses it, and whether one was asked at all. */
        private CompletableFuture<Object>[] waits = waits(9);
        private CompletableFuture<?>[] steps = new CompletableFuture<?>[9];
        private boolean[] asked = new boolean[9];
        private boolean owes;

        private void cover(int wanted) {
            if (wanted <= this.range) {
                return;
            }
            forget();
            this.range = wanted;
            int cells = cells(wanted);
            if (this.holders.length < cells) {
                this.holders = new ChunkHolder[cells];
                this.statuses = new ChunkStatus[cells];
                this.futures = futures(cells);
            }
        }

        private void forget() {
            if (this.range > 0) {
                int cells = cells(this.range);
                Arrays.fill(this.holders, 0, cells, null);
                Arrays.fill(this.statuses, 0, cells, null);
                Arrays.fill(this.futures, 0, cells, null);
                this.range = 0;
            }
        }

        private int at(int dx, int dz) {
            return (dz + this.range) * (2 * this.range + 1) + dx + this.range;
        }

        private void owe(int range) {
            if (range >= this.waits.length) {
                this.waits = Arrays.copyOf(this.waits, range + 1);
                this.steps = Arrays.copyOf(this.steps, range + 1);
                this.asked = Arrays.copyOf(this.asked, range + 1);
            }
            this.owes = true;
        }
    }

    private static int cells(int range) {
        return (2 * range + 1) * (2 * range + 1);
    }

    @SuppressWarnings("unchecked")
    private static CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>[] futures(int size) {
        return new CompletableFuture[size];
    }

    @SuppressWarnings("unchecked")
    private static CompletableFuture<Object>[] waits(int size) {
        return new CompletableFuture[size];
    }

    /** Before {@code schedule(centre, status)} runs. Null when another thread is in the middle of such calls. */
    @Nullable
    public Frame enter(ChunkHolder centre) {
        Thread current = Thread.currentThread();
        Frame top = this.top;
        if (top == null) {
            this.thread = current;
        } else if (this.thread != current) {
            return null;
        } else if (top.centre == centre) {
            top.depth++;
            return top;
        }
        Frame frame = this.free;
        if (frame == null) {
            frame = new Frame();
        } else {
            this.free = frame.below;
        }
        frame.below = top;
        frame.centre = centre;
        frame.depth = 1;
        this.top = frame;
        return frame;
    }

    /** After that call returned or threw. */
    public void leave(Frame frame) {
        if (--frame.depth > 0) {
            return;
        }
        try {
            settle(frame);
        } finally {
            frame.forget();
            frame.centre = null;
            this.top = frame.below;
            frame.below = this.free;
            this.free = frame;
            if (this.top == null) {
                this.thread = null;
            }
        }
    }

    /** The map's holders may have changed. This only matters while a {@code schedule} call waits for a chunk and lets other work run. */
    public void mapChanged() {
        if (this.top == null || this.thread != Thread.currentThread()) {
            return;
        }
        for (Frame f = this.top; f != null; f = f.below) {
            settle(f);
            f.forget();
        }
    }

    @Nullable
    private Frame frameOf(ChunkHolder centre) {
        Frame top = this.top;
        return top != null && top.centre == centre && this.thread == Thread.currentThread() ? top : null;
    }

    /** {@code getChunkRangeFuture} for a range above 0. */
    public CompletableFuture<Either<List<ChunkAccess>, ChunkHolder.ChunkLoadingFailure>> gather(ChunkHolder centre, int range, IntFunction<ChunkStatus> statusAt) {
        Frame frame = frameOf(centre);
        if (frame != null) {
            return gather(frame, range, statusAt);
        }
        frame = enter(centre);
        if (frame == null) {
            // another thread is in the middle of its own calls. Nothing is shared with them
            return new RangeFutures(this.map).gather(centre, range, statusAt);
        }
        try {
            return gather(frame, range, statusAt);
        } finally {
            leave(frame);
        }
    }

    private CompletableFuture<Either<List<ChunkAccess>, ChunkHolder.ChunkLoadingFailure>> gather(Frame frame, int range, IntFunction<ChunkStatus> statusAt) {
        ASKED.increment();
        if (this.nearKeys == null) {
            this.nearChunks = new ChunkAccess[NEAR * NEAR];
            this.nearHolders = new ChunkHolder[NEAR * NEAR];
            this.nearKeys = new long[NEAR * NEAR];
            Arrays.fill(this.nearKeys, ChunkPos.INVALID_CHUNK_POS);
        }
        int cells = cells(range);
        ChunkPos pos = frame.centre.getPos();
        ChunkStatus[] byRing = new ChunkStatus[range + 1];
        ChunkAccess[] chunks = new ChunkAccess[cells];
        Gather gather = null;
        int known = 0;
        int i = 0;
        for (int dz = -range; dz <= range; dz++) {
            for (int dx = -range; dx <= range; dx++, i++) {
                int ring = Math.max(Math.abs(dx), Math.abs(dz));
                ChunkStatus status = byRing[ring];
                long key = ChunkPos.asLong(pos.x + dx, pos.z + dz);
                if (status == ChunkStatus.STRUCTURE_STARTS) {
                    int slot = slot(pos.x + dx, pos.z + dz);
                    if (this.nearKeys[slot] == key) {
                        chunks[i] = this.nearChunks[slot];
                        known++;
                        continue;
                    }
                }
                // a neighbour's step scheduled below may have let the map change, or asked a range of this chunk itself
                frame.cover(range);
                int at = frame.at(dx, dz);
                ChunkHolder holder = frame.holders[at];
                if (holder == null) {
                    holder = this.holders.ga2$updatingChunk(key);
                    if (holder == null) {
                        return CompletableFuture.completedFuture(Either.right(unloaded(new ChunkPos(pos.x + dx, pos.z + dz), null)));
                    }
                }
                if (status == null) {
                    status = statusAt.apply(ring);
                    byRing[ring] = status;
                }
                CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> future = frame.statuses[at] == status ? frame.futures[at] : null;
                if (future == null || future.isDone()) {
                    future = holder.getOrScheduleFuture(status, this.map);
                    frame.cover(range);
                    at = frame.at(dx, dz);
                    frame.holders[at] = holder;
                    frame.statuses[at] = status;
                    frame.futures[at] = future;
                }
                ChunkAccess chunk = ready(future);
                if (chunk != null) {
                    chunks[i] = chunk;
                    if (status == ChunkStatus.STRUCTURE_STARTS) {
                        remember(key, holder, chunk);
                    }
                    continue;
                }
                if (gather == null) {
                    gather = new Gather(this.map, pos, range, chunks);
                }
                gather.futures[i] = future;
            }
        }
        KNOWN.add(known);
        frame.owe(range);
        if (gather == null) {
            READY.increment();
            frame.asked[range] = true;
            return CompletableFuture.completedFuture(Either.left(list(chunks)));
        }
        CompletableFuture<Object> earlier = frame.waits[range];
        if (earlier != null && !earlier.isDone() && gather.futures[cells / 2] == null) {
            // the chunk itself is ready, so this range does not wait for the earlier one. Both count
            settle(frame);
            frame.owe(range);
        }
        frame.asked[range] = true;
        frame.waits[range] = gather.saved;
        gather.advance();
        return gather.result;
    }

    /**
     * A generation step was scheduled on {@code centre} ({@link ProtoDrops} counts it on the chunks in its range). It is counted when
     * the {@code schedule} call returns, and only the last step of each range is. The earlier ones are done before it.
     *
     * @return whether the step is counted that way
     */
    public boolean stepScheduled(ChunkHolder centre, int range, CompletableFuture<?> step) {
        Frame frame = frameOf(centre);
        if (frame == null) {
            return false;
        }
        frame.owe(range);
        frame.steps[range] = step;
        return true;
    }

    /** The waits and steps of the frame's ranges go to the chunks in those ranges. */
    private void settle(Frame frame) {
        if (!frame.owes) {
            return;
        }
        frame.owes = false;
        boolean drops = ProtoDrops.active();
        for (int range = 0; range < frame.waits.length; range++) {
            CompletableFuture<Object> wait = frame.waits[range];
            CompletableFuture<?> step = frame.steps[range];
            boolean used = drops && frame.asked[range];
            frame.waits[range] = null;
            frame.steps[range] = null;
            frame.asked[range] = false;
            if (wait != null && wait.isDone() && !wait.isCompletedExceptionally()) {
                wait = null;
            }
            boolean counts = drops && step != null && !step.isDone();
            if (wait != null || used || counts) {
                settle(frame, range, wait, used, counts ? step : null);
            }
        }
    }

    private void settle(Frame frame, int range, @Nullable CompletableFuture<Object> wait, boolean used, @Nullable CompletableFuture<?> step) {
        int tick = used ? ProtoDrops.tick : 0;
        ChunkPos pos = frame.centre.getPos();
        ProtoDrops.Holder[] counted = step == null ? null : new ProtoDrops.Holder[cells(range)];
        int i = 0;
        for (int dz = -range; dz <= range; dz++) {
            for (int dx = -range; dx <= range; dx++, i++) {
                ChunkHolder holder = range == 0 ? frame.centre : range <= frame.range ? frame.holders[frame.at(dx, dz)] : null;
                if (holder == null) {
                    long key = ChunkPos.asLong(pos.x + dx, pos.z + dz);
                    int slot = slot(pos.x + dx, pos.z + dz);
                    holder = this.nearKeys != null && this.nearKeys[slot] == key ? this.nearHolders[slot] : this.holders.ga2$updatingChunk(key);
                    if (holder == null) {
                        continue;
                    }
                }
                if (wait != null) {
                    ((Holder) holder).ga2$addSaveWait(wait, this.thread);
                }
                if (used) {
                    ((ProtoDrops.Holder) holder).ga2$used(tick);
                }
                if (counted != null) {
                    counted[i] = (ProtoDrops.Holder) holder;
                    counted[i].ga2$generationStarted();
                }
            }
        }
        if (counted != null) {
            step.whenComplete((result, error) -> {
                for (ProtoDrops.Holder h : counted) {
                    if (h != null) {
                        h.ga2$generationDone();
                    }
                }
            });
        }
    }

    /** The chunk of a future that is done with one, else null. */
    @Nullable
    private static ChunkAccess ready(CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> future) {
        if (!future.isDone() || future.isCompletedExceptionally()) {
            return null;
        }
        Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure> either = future.getNow(null);
        return either == null ? null : either.left().orElse(null);
    }

    /** Vanilla's list: an {@code ArrayList}, in the order asked. */
    private static List<ChunkAccess> list(ChunkAccess[] chunks) {
        return new ArrayList<>(Arrays.asList(chunks));
    }

    private static ChunkHolder.ChunkLoadingFailure unloaded(ChunkPos pos, @Nullable ChunkHolder.ChunkLoadingFailure cause) {
        return new ChunkHolder.ChunkLoadingFailure() {
            @Override
            public String toString() {
                return cause == null ? "Unloaded " + pos : "Unloaded " + pos + " " + cause;
            }
        };
    }

    /** One range with chunks that are not ready yet. */
    private static final class Gather implements BiConsumer<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>, Throwable> {
        private final ChunkMap map;
        private final ChunkPos pos;
        private final int range;
        private final ChunkAccess[] chunks;
        /** The futures whose chunk is not in {@link #chunks}. A future that is done without a chunk stays here. */
        private final CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>[] futures;
        private final CompletableFuture<Either<List<ChunkAccess>, ChunkHolder.ChunkLoadingFailure>> result = new CompletableFuture<>();
        /** Done right after {@link #result}, without its chunks. The neighbours' saves wait for it and must not keep the chunks. */
        private final CompletableFuture<Object> saved = new CompletableFuture<>();
        private boolean failed;
        /** Where {@link #nextOpen} goes on. */
        private int cursor;

        Gather(ChunkMap map, ChunkPos pos, int range, ChunkAccess[] chunks) {
            this.map = map;
            this.pos = pos;
            this.range = range;
            this.chunks = chunks;
            this.futures = futures(chunks.length);
        }

        /** The future waited for is done, on the thread that completed it. */
        @Override
        public void accept(Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure> either, Throwable error) {
            advance();
        }

        /** Waits for the next future that is not done, or completes the result. One thread at a time runs this, as each wait hands over to the next. */
        private void advance() {
            CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> open = nextOpen();
            if (open != null) {
                WAITED.increment();
                open.whenComplete(this);
                return;
            }
            Either<List<ChunkAccess>, ChunkHolder.ChunkLoadingFailure> value;
            try {
                value = this.failed ? failure() : Either.left(list(this.chunks));
            } catch (Throwable t) {
                CompletionException wrapped = t instanceof CompletionException c ? c : new CompletionException(t);
                this.result.completeExceptionally(wrapped);
                this.saved.completeExceptionally(wrapped);
                return;
            }
            this.result.complete(value);
            this.saved.complete(null);
        }

        /**
         * The order: the chunk itself, the ring around it, then every chunk from the last one asked to the first. The last ones were
         * queued last. Once they are done, most of the others are too.
         */
        @Nullable
        private CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> nextOpen() {
            int side = 2 * this.range + 1;
            int cells = this.futures.length;
            int middle = cells / 2;
            int first = this.range > 1 ? 9 : 1;
            for (; this.cursor < first + cells; this.cursor++) {
                int c = this.cursor;
                int index = c >= first ? first + cells - 1 - c
                    : c == 0 ? middle : c <= 3 ? middle - side + c - 2 : c == 4 ? middle - 1 : c == 5 ? middle + 1 : middle + side + c - 7;
                CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> future = this.futures[index];
                if (future == null) {
                    continue;
                }
                if (!future.isDone()) {
                    return future;
                }
                ChunkAccess chunk = ready(future);
                if (chunk != null) {
                    this.chunks[index] = chunk;
                    this.futures[index] = null;
                } else {
                    this.failed = true;
                }
            }
            return null;
        }

        /** At least one future is done without a chunk: what vanilla makes of the futures, in their order. */
        private Either<List<ChunkAccess>, ChunkHolder.ChunkLoadingFailure> failure() {
            for (CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> future : this.futures) {
                if (future != null) {
                    future.join();
                }
            }
            int side = 2 * this.range + 1;
            for (int i = 0; i < this.futures.length; i++) {
                if (this.futures[i] == null) {
                    continue;
                }
                Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure> either = this.futures[i].join();
                if (either == null) {
                    throw this.map.debugFuturesAndCreateReportedException(new IllegalStateException("At least one of the chunk futures were null"), "n/a");
                }
                if (either.right().isPresent()) {
                    // vanilla's text counts from the chunk itself, not from the corner of the square
                    return Either.right(unloaded(new ChunkPos(this.pos.x + i % side, this.pos.z + i / side), either.right().get()));
                }
            }
            throw new IllegalStateException("no failed chunk future");
        }
    }

    /** For {@code /ga2 chunks}. */
    public static String describe() {
        return String.format(Locale.ROOT, "chunk ranges gathered for generation steps%s: %,d, with every chunk ready %,d; "
                + "chunks known to be ready from an earlier range %,d; futures waited for %,d",
            enabled() ? "" : " (off)", ASKED.sum(), READY.sum(), KNOWN.sum(), WAITED.sum());
    }

    public static void resetCounts() {
        ASKED.reset();
        READY.reset();
        KNOWN.reset();
        WAITED.reset();
    }
}
