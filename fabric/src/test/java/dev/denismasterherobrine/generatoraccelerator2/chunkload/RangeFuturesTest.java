package dev.denismasterherobrine.generatoraccelerator2.chunkload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.datafixers.util.Either;
import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.IntFunction;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ProtoChunk;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/**
 * {@link RangeFutures} against vanilla's {@code getChunkRangeFuture}. Two chunk maps hold the same chunks, with a future per chunk and
 * status that the test completes itself. Both maps run the same random script: chunks schedule their generation steps in one call, as
 * {@code ChunkMap.schedule} does, neighbours become ready in between, some of them without a chunk or with an exception, and save
 * futures are read now and then. After every event each range and each save future must be in the same state in both maps.
 */
public class RangeFuturesTest {
    private static final int SIDE = 23;
    private static final ChunkStatus[] STEPS = { ChunkStatus.STRUCTURE_REFERENCES, ChunkStatus.BIOMES, ChunkStatus.NOISE, ChunkStatus.SURFACE,
        ChunkStatus.CARVERS, ChunkStatus.FEATURES };

    private static Unsafe unsafe;
    private static Method rangeFuture;
    private static Field futures;

    @BeforeAll
    static void open() throws Exception {
        // a world starts the game's registries
        TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 1L);
        Field f = Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        unsafe = (Unsafe) f.get(null);
        rangeFuture = ChunkMap.class.getDeclaredMethod("getChunkRangeFuture", ChunkHolder.class, int.class, IntFunction.class);
        rangeFuture.setAccessible(true);
        futures = ChunkHolder.class.getDeclaredField("futures");
        futures.setAccessible(true);
        assertTrue(RangeFutures.Owner.class.isAssignableFrom(ChunkMap.class), "the chunk map's side is in place");
        assertTrue(RangeFutures.Holder.class.isAssignableFrom(ChunkHolder.class), "the holder's side is in place");
        assertTrue(RangeFutures.enabled(), "range futures are on");
    }

    @AfterAll
    static void close() {
        RangeFutures.setEnabled(true);
    }

    /** One of the two chunk maps. */
    private static final class Side {
        final boolean fast;
        final ChunkMap map;
        final ChunkHolder[] holders = new ChunkHolder[SIDE * SIDE];
        /** Every range asked, in order. */
        final List<CompletableFuture<Either<List<ChunkAccess>, ChunkHolder.ChunkLoadingFailure>>> ranges = new ArrayList<>();
        /** Save futures read so far. */
        final List<CompletableFuture<ChunkAccess>> saves = new ArrayList<>();

        Side(boolean fast) throws Exception {
            this.fast = fast;
            this.map = (ChunkMap) unsafe.allocateInstance(ChunkMap.class);
            Long2ObjectLinkedOpenHashMap<ChunkHolder> updating = new Long2ObjectLinkedOpenHashMap<>();
            Field f = ChunkMap.class.getDeclaredField("updatingChunkMap");
            unsafe.putObject(this.map, unsafe.objectFieldOffset(f), updating);
            f = ChunkMap.class.getDeclaredField("visibleChunkMap");
            unsafe.putObject(this.map, unsafe.objectFieldOffset(f), updating);
            for (int z = 0; z < SIDE; z++) {
                for (int x = 0; x < SIDE; x++) {
                    ChunkHolder holder = new ChunkHolder(new ChunkPos(x, z), ChunkLevel.MAX_LEVEL + 1, TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 1L).heights,
                        null, (pos, level, queueLevel, setQueueLevel) -> { }, (pos, edge) -> List.of());
                    this.holders[z * SIDE + x] = holder;
                    updating.put(ChunkPos.asLong(x, z), holder);
                }
            }
        }

        @SuppressWarnings("unchecked")
        AtomicReferenceArray<CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>> futures(int x, int z) {
            try {
                return (AtomicReferenceArray<CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>>) futures.get(this.holders[z * SIDE + x]);
            } catch (IllegalAccessException e) {
                throw new AssertionError(e);
            }
        }

        @SuppressWarnings("unchecked")
        CompletableFuture<Either<List<ChunkAccess>, ChunkHolder.ChunkLoadingFailure>> range(int x, int z, int range, IntFunction<ChunkStatus> statusAt) {
            RangeFutures.setEnabled(this.fast);
            try {
                CompletableFuture<Either<List<ChunkAccess>, ChunkHolder.ChunkLoadingFailure>> out =
                    (CompletableFuture<Either<List<ChunkAccess>, ChunkHolder.ChunkLoadingFailure>>) rangeFuture.invoke(this.map, this.holders[z * SIDE + x], range, statusAt);
                assertNotNull(out);
                this.ranges.add(out);
                return out;
            } catch (InvocationTargetException e) {
                // a chunk whose future failed before: asking for it throws at once, and both must
                CompletableFuture<Either<List<ChunkAccess>, ChunkHolder.ChunkLoadingFailure>> thrown =
                    CompletableFuture.failedFuture(new IllegalStateException("thrown " + e.getCause()));
                this.ranges.add(thrown);
                return thrown;
            } catch (IllegalAccessException e) {
                throw new AssertionError(e);
            } finally {
                RangeFutures.setEnabled(true);
            }
        }

        RangeFutures.Frame enter(int x, int z) {
            return this.fast ? ((RangeFutures.Owner) this.map).ga2$ranges().enter(this.holders[z * SIDE + x]) : null;
        }

        void leave(RangeFutures.Frame frame) {
            if (frame != null) {
                ((RangeFutures.Owner) this.map).ga2$ranges().leave(frame);
            }
        }
    }

    /** The same chunks on both maps, a future per chunk and status, and what is left to complete. */
    private static final class Script {
        final Side vanilla = new Side(false);
        final Side fast = new Side(true);
        final Random random;
        final ChunkAccess[] chunks = new ChunkAccess[SIDE * SIDE];
        /** Completes one future on both maps. */
        final List<Runnable> open = new ArrayList<>();

        Script(long seed) throws Exception {
            this.random = new Random(seed);
            for (int i = 0; i < this.chunks.length; i++) {
                this.chunks[i] = (ChunkAccess) unsafe.allocateInstance(ProtoChunk.class);
            }
        }

        /** A future of the chunk at that status on both maps, completed later, at random without a chunk, with null or with an exception. */
        void promise(int x, int z, ChunkStatus status, double failures, boolean exceptions) {
            CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> a = new CompletableFuture<>();
            CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> b = new CompletableFuture<>();
            this.vanilla.futures(x, z).set(status.getIndex(), a);
            this.fast.futures(x, z).set(status.getIndex(), b);
            double kind = this.random.nextDouble();
            ChunkAccess chunk = this.chunks[z * SIDE + x];
            this.open.add(() -> {
                for (CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> f : List.of(a, b)) {
                    if (exceptions && kind < failures * 0.2) {
                        f.completeExceptionally(new IllegalArgumentException("broken " + x + " " + z));
                    } else if (kind < failures) {
                        f.complete(Either.right(new ChunkHolder.ChunkLoadingFailure() {
                            @Override
                            public String toString() {
                                return "no chunk " + x + " " + z;
                            }
                        }));
                    } else {
                        f.complete(Either.left(chunk));
                    }
                }
            });
        }

        /** The steps of one chunk in one call: each asks its range with the chunk itself at the step before. Its future follows from that range. */
        void schedule(int x, int z, int from, boolean light) {
            RangeFutures.Frame frame = this.fast.enter(x, z);
            for (int s = from; s < STEPS.length; s++) {
                ChunkStatus before = s == 0 ? ChunkStatus.STRUCTURE_STARTS : STEPS[s - 1];
                step(x, z, STEPS[s], 8, ring -> ring == 0 ? before : ChunkStatus.STRUCTURE_STARTS);
            }
            if (light) {
                step(x, z, ChunkStatus.LIGHT, 1, ring -> ring == 0 ? ChunkStatus.FEATURES : ChunkStatus.STRUCTURE_STARTS);
            }
            this.fast.leave(frame);
        }

        private void step(int x, int z, ChunkStatus status, int range, IntFunction<ChunkStatus> statusAt) {
            // a nested call of the chunk itself, as schedule makes for the step before
            RangeFutures.Frame inner = this.fast.enter(x, z);
            CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> a = new CompletableFuture<>();
            CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> b = new CompletableFuture<>();
            CompletableFuture<Object> start = new CompletableFuture<>();
            List<CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>> done = List.of(a, b);
            List<Side> sides = List.of(this.vanilla, this.fast);
            for (int i = 0; i < 2; i++) {
                CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> out = done.get(i);
                // the step itself takes its time after its range is there
                sides.get(i).range(x, z, range, statusAt).whenComplete((either, error) -> start.whenComplete((o, e) -> {
                    if (error != null) {
                        out.completeExceptionally(error);
                    } else {
                        out.complete(either.mapLeft(list -> list.get(list.size() / 2)));
                    }
                }));
                sides.get(i).futures(x, z).set(status.getIndex(), out);
            }
            this.open.add(() -> start.complete(null));
            this.fast.leave(inner);
        }

        void readSave(int x, int z) {
            this.vanilla.saves.add(this.vanilla.holders[z * SIDE + x].getChunkToSave());
            this.fast.saves.add(this.fast.holders[z * SIDE + x].getChunkToSave());
        }

        void completeOne() {
            this.open.remove(this.random.nextInt(this.open.size())).run();
        }

        void compare(String when) {
            assertEquals(this.vanilla.ranges.size(), this.fast.ranges.size(), when);
            for (int i = 0; i < this.vanilla.ranges.size(); i++) {
                assertEquals(state(this.vanilla.ranges.get(i)), state(this.fast.ranges.get(i)), when + ": range " + i);
            }
            for (int i = 0; i < this.vanilla.saves.size(); i++) {
                assertEquals(state(this.vanilla.saves.get(i)), state(this.fast.saves.get(i)), when + ": save future " + i);
            }
        }
    }

    /** What a future holds, by the identity of its chunks. */
    private static String state(CompletableFuture<?> future) {
        if (!future.isDone()) {
            return "open";
        }
        Object value;
        try {
            value = future.join();
        } catch (CompletionException e) {
            return "error " + e.getCause();
        }
        if (value instanceof Either<?, ?> either) {
            return either.map(left -> {
                assertSame(ArrayList.class, left.getClass());
                StringBuilder sb = new StringBuilder("chunks");
                for (Object chunk : (List<?>) left) {
                    sb.append(' ').append(Integer.toHexString(System.identityHashCode(chunk)));
                }
                return sb.toString();
            }, right -> "failed " + right);
        }
        return "value " + value;
    }

    private static void run(long seed, double failures, boolean hole) throws Exception {
        Script s = new Script(seed);
        for (int z = 0; z < SIDE; z++) {
            for (int x = 0; x < SIDE; x++) {
                s.promise(x, z, ChunkStatus.STRUCTURE_STARTS, failures, true);
            }
        }
        if (hole) {
            for (Side side : List.of(s.vanilla, s.fast)) {
                Field f = ChunkMap.class.getDeclaredField("updatingChunkMap");
                f.setAccessible(true);
                ((Long2ObjectLinkedOpenHashMap<?>) f.get(side.map)).remove(ChunkPos.asLong(14, 13));
            }
        }
        int ready = s.random.nextInt(SIDE * SIDE);
        for (int i = 0; i < ready; i++) {
            s.completeOne();
        }
        int[][] centres = { { 9, 9 }, { 10, 9 }, { 13, 12 }, { 11, 14 }, { 14, 14 }, { 8, 8 } };
        int next = 0;
        int event = 0;
        while (next < centres.length || !s.open.isEmpty()) {
            int what = s.random.nextInt(60);
            if (next < centres.length && (what == 0 || s.open.isEmpty())) {
                int[] c = centres[next++];
                s.schedule(c[0], c[1], 0, s.random.nextBoolean());
                if (s.random.nextInt(3) == 0) {
                    // a range asked outside of a schedule call, as prepareTickingChunk does
                    s.vanilla.range(c[0], c[1], 2, ring -> ChunkStatus.STRUCTURE_STARTS);
                    s.fast.range(c[0], c[1], 2, ring -> ChunkStatus.STRUCTURE_STARTS);
                }
            } else if (what < 6) {
                s.readSave(s.random.nextInt(SIDE), s.random.nextInt(SIDE));
            } else if (!s.open.isEmpty()) {
                s.completeOne();
            }
            if (event++ % 7 == 0) {
                s.compare("seed " + seed + " event " + event);
            }
        }
        for (int z = 0; z < SIDE; z++) {
            for (int x = 0; x < SIDE; x++) {
                s.readSave(x, z);
            }
        }
        s.compare("seed " + seed + " at the end");
    }

    @Test
    void sameAsVanilla() throws Exception {
        long known = RangeFutures.KNOWN.sum();
        for (int seed = 0; seed < 12; seed++) {
            run(seed, 0.0, false);
        }
        assertTrue(RangeFutures.KNOWN.sum() > known, "later steps of a call reuse the neighbours of the earlier ones");
    }

    @Test
    void sameFailures() throws Exception {
        for (int seed = 100; seed < 116; seed++) {
            run(seed, seed % 2 == 0 ? 0.002 : 0.05, false);
        }
        for (int seed = 200; seed < 204; seed++) {
            run(seed, 0.0, true);
        }
    }

    /** The neighbours become ready on four threads while the main thread schedules. The results must be the same once everything is done. */
    @Test
    void sameWhenThreadsComplete() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            for (int seed = 300; seed < 330; seed++) {
                Script s = new Script(seed);
                for (int z = 0; z < SIDE; z++) {
                    for (int x = 0; x < SIDE; x++) {
                        // no exceptions: a chunk that failed with one throws at once when it is asked afterwards, which depends on the threads
                        s.promise(x, z, ChunkStatus.STRUCTURE_STARTS, seed % 3 == 0 ? 0.005 : 0.0, false);
                    }
                }
                List<Runnable> neighbours = new ArrayList<>(s.open);
                s.open.clear();
                CountDownLatch started = new CountDownLatch(1);
                CountDownLatch finished = new CountDownLatch(4);
                for (int t = 0; t < 4; t++) {
                    int part = t;
                    pool.execute(() -> {
                        try {
                            started.await();
                            for (int i = part; i < neighbours.size(); i += 4) {
                                neighbours.get(i).run();
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        } finally {
                            finished.countDown();
                        }
                    });
                }
                started.countDown();
                s.schedule(9, 9, 0, true);
                s.schedule(12, 11, 0, false);
                s.readSave(10, 10);
                s.schedule(14, 14, 0, true);
                assertTrue(finished.await(30, TimeUnit.SECONDS), "neighbours completed");
                while (!s.open.isEmpty()) {
                    s.completeOne();
                }
                for (int z = 0; z < SIDE; z++) {
                    for (int x = 0; x < SIDE; x++) {
                        s.readSave(x, z);
                    }
                }
                s.compare("seed " + seed);
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
