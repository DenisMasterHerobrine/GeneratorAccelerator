package dev.denismasterherobrine.generatoraccelerator2.scheduling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Constructor;

/** {@link AreaLocks}: no holder writes a chunk another holder reads, and everything else runs side by side. */
class AreaLocksTest {
    private static AreaLocks fresh() throws Exception {
        Constructor<AreaLocks> c = AreaLocks.class.getDeclaredConstructor();
        c.setAccessible(true);
        return c.newInstance();
    }

    @Test
    void decorationsFourApartRunTogether() throws Exception {
        AreaLocks locks = fresh();
        AreaLocks.Request a = AreaLocks.features(new ChunkPos(0, 0), 2, 0);
        assertTrue(locks.acquireOrPark(a, () -> {}));
        // b writes x 3..5, a reads x -2..2. a writes x -1..1, b reads x 2..6
        assertTrue(locks.acquireOrPark(AreaLocks.features(new ChunkPos(4, 0), 2, 0), () -> {}), "4 apart: neither writes what the other reads");
        assertTrue(locks.acquireOrPark(AreaLocks.features(new ChunkPos(-4, -4), 2, 0), () -> {}), "diagonally 4 apart");
        boolean[] granted = new boolean[1];
        AreaLocks.Request c = AreaLocks.features(new ChunkPos(0, 3), 2, 0);
        assertFalse(locks.acquireOrPark(c, () -> granted[0] = true), "3 apart: c writes z 2..4, which a reads");
        locks.release(a);
        assertTrue(granted[0], "the release of the conflicting holder grants it");
    }

    @Test
    void guardRadiusOneKeepsOnlyTheWrites() throws Exception {
        AreaLocks locks = fresh();
        assertTrue(locks.acquireOrPark(AreaLocks.features(new ChunkPos(0, 0), 1, 0), () -> {}));
        assertFalse(locks.acquireOrPark(AreaLocks.features(new ChunkPos(2, 0), 1, 0), () -> {}), "their 3x3s share a column");
        assertTrue(locks.acquireOrPark(AreaLocks.features(new ChunkPos(0, 3), 1, 0), () -> {}), "3 apart with radius 1");
    }

    @Test
    void lightWaitsOnlyForWritersOfItsChunk() throws Exception {
        AreaLocks locks = fresh();
        AreaLocks.Request decoration = AreaLocks.features(new ChunkPos(0, 0), 2, 0);
        assertTrue(locks.acquireOrPark(decoration, () -> {}));
        assertTrue(locks.acquireOrPark(AreaLocks.single(new ChunkPos(2, 2), 0), () -> {}), "a chunk the decoration only reads");
        boolean[] granted = new boolean[1];
        assertFalse(locks.acquireOrPark(AreaLocks.single(new ChunkPos(1, 0), 0), () -> granted[0] = true), "a chunk the decoration writes");
        AreaLocks.Request lit = AreaLocks.single(new ChunkPos(5, 0), 0);
        assertTrue(locks.acquireOrPark(lit, () -> {}));
        assertFalse(locks.acquireOrPark(AreaLocks.features(new ChunkPos(4, 0), 2, 0), () -> {}), "a decoration that would write a chunk being scanned");
        locks.release(decoration);
        assertTrue(granted[0]);
    }

    /** Waits until {@code n} far reads wait for a writer, counted from {@code before}. */
    private static void awaitWaits(long before, int n) throws InterruptedException {
        for (long end = System.nanoTime() + 10_000_000_000L; AreaLocks.FAR_WAITS.sum() - before < n; ) {
            assertTrue(System.nanoTime() < end, "the far read waits");
            Thread.sleep(1);
        }
    }

    @Test
    void farChunkIsTakenWhenRead() throws Exception {
        AreaLocks locks = fresh();
        AreaLocks.Request a = AreaLocks.features(new ChunkPos(0, 0), 1, 0);
        assertTrue(locks.acquireOrPark(a, () -> {}));
        long keys = AreaLocks.FAR_KEYS.sum();
        assertTrue(locks.readFar(a, ChunkPos.asLong(2, 0), true), "nobody writes the chunk: the key is taken at once");
        assertTrue(locks.readFar(a, ChunkPos.asLong(2, 0), true), "asked again");
        assertTrue(locks.readFar(a, ChunkPos.asLong(1, 1), true), "a chunk of its own 3x3");
        assertEquals(keys + 1, AreaLocks.FAR_KEYS.sum(), "one key for the one far chunk");
        boolean[] granted = new boolean[1];
        assertFalse(locks.acquireOrPark(AreaLocks.features(new ChunkPos(3, 0), 1, 0), () -> granted[0] = true), "a decoration that writes the far chunk");
        assertTrue(locks.acquireOrPark(AreaLocks.features(new ChunkPos(4, 4), 1, 0), () -> {}), "one that does not");
        locks.release(a);
        assertTrue(granted[0], "runs once the reader is done");
    }

    @Test
    void farReadWaitsForTheDecorationWritingTheChunk() throws Exception {
        AreaLocks locks = fresh();
        AreaLocks.Request a = AreaLocks.features(new ChunkPos(0, 0), 1, 0);
        AreaLocks.Request b = AreaLocks.features(new ChunkPos(3, 0), 1, 0);
        assertTrue(locks.acquireOrPark(a, () -> {}));
        assertTrue(locks.acquireOrPark(b, () -> {}), "3 apart with the 3x3 alone");
        long waits = AreaLocks.FAR_WAITS.sum();
        // b writes x 2..4
        CompletableFuture<Boolean> read = CompletableFuture.supplyAsync(() -> locks.readFar(a, ChunkPos.asLong(2, 0), true));
        awaitWaits(waits, 1);
        assertFalse(read.isDone(), "a waits while b writes the chunk");
        // c writes the chunk too. It conflicts with b now, and is held back for the waiting reader when b is done
        boolean[] granted = new boolean[1];
        assertFalse(locks.acquireOrPark(AreaLocks.features(new ChunkPos(3, 1), 1, 0), () -> granted[0] = true));
        locks.release(b);
        assertTrue(read.get(10, TimeUnit.SECONDS), "a has its key once b released");
        assertFalse(granted[0], "no writer of the chunk started in between");
        locks.release(a);
        assertTrue(granted[0], "the held-back writer runs after the reader");
    }

    @Test
    void circleOfFarReadsGoesAheadWithoutAKey() throws Exception {
        AreaLocks locks = fresh();
        AreaLocks.Request a = AreaLocks.features(new ChunkPos(0, 0), 1, 0);
        AreaLocks.Request b = AreaLocks.features(new ChunkPos(3, 0), 1, 0);
        assertTrue(locks.acquireOrPark(a, () -> {}));
        assertTrue(locks.acquireOrPark(b, () -> {}));
        long waits = AreaLocks.FAR_WAITS.sum();
        long unguarded = AreaLocks.FAR_UNGUARDED.sum();
        CompletableFuture<Boolean> read = CompletableFuture.supplyAsync(() -> locks.readFar(a, ChunkPos.asLong(2, 0), true));
        awaitWaits(waits, 1);
        // a writes x -1..1, and waits for b
        assertFalse(locks.readFar(b, ChunkPos.asLong(1, 0), true), "b cannot wait for a, which waits for b");
        assertEquals(unguarded + 1, AreaLocks.FAR_UNGUARDED.sum());
        assertFalse(read.isDone(), "a still waits");
        locks.release(b);
        assertTrue(read.get(10, TimeUnit.SECONDS));
        locks.release(a);
        assertTrue(locks.idle());
    }

    @Test
    void noWaitUnderAPlacementLockAndNoneForLong() throws Exception {
        AreaLocks locks = fresh();
        AreaLocks.Request a = AreaLocks.features(new ChunkPos(0, 0), 1, 0);
        AreaLocks.Request b = AreaLocks.features(new ChunkPos(3, 0), 1, 0);
        assertTrue(locks.acquireOrPark(a, () -> {}));
        assertTrue(locks.acquireOrPark(b, () -> {}));
        long unguarded = AreaLocks.FAR_UNGUARDED.sum();
        assertFalse(locks.readFar(a, ChunkPos.asLong(2, 0), false), "written right now, and a may not wait");
        assertTrue(locks.readFar(a, ChunkPos.asLong(0, 2), false), "a free chunk is taken either way");
        assertEquals(unguarded + 1, AreaLocks.FAR_UNGUARDED.sum());
        // a writer that does not release: the wait ends by itself, and nothing stays held back for the reader that gave up
        long start = System.nanoTime();
        assertFalse(locks.readFar(a, ChunkPos.asLong(2, 1), true), "b holds the chunk for longer than a far read waits");
        long waited = System.nanoTime() - start;
        assertTrue(waited >= AreaLocks.FAR_WAIT_NANOS_MAX * 9 / 10 && waited < 20 * AreaLocks.FAR_WAIT_NANOS_MAX, "waited " + waited / 1_000_000 + " ms");
        assertEquals(unguarded + 2, AreaLocks.FAR_UNGUARDED.sum());
        locks.release(b);
        assertTrue(locks.acquireOrPark(AreaLocks.features(new ChunkPos(3, 1), 1, 0), () -> {}), "a writer of that chunk runs at once");
        locks.release(a);
    }

    /** Decorations on eight threads, each reading a few far chunks: every one ends, and nothing stays held. */
    @Test
    void farReadsUnderLoadEnd() throws Exception {
        AreaLocks locks = fresh();
        Random random = new Random(7);
        int total = 3000;
        AtomicInteger done = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            for (int i = 0; i < total; i++) {
                ChunkPos pos = new ChunkPos(random.nextInt(14), random.nextInt(14));
                long seed = random.nextLong();
                AreaLocks.Request r = AreaLocks.features(pos, 1, 0);
                Runnable work = () -> pool.execute(() -> {
                    Random own = new Random(seed);
                    for (int k = own.nextInt(3); k > 0; k--) {
                        int dx = (own.nextBoolean() ? 1 : -1) * (2 + own.nextInt(2));
                        int dz = own.nextInt(7) - 3;
                        locks.readFar(r, ChunkPos.asLong(pos.x + dx, pos.z + dz), own.nextInt(8) != 0);
                    }
                    locks.release(r);
                    done.incrementAndGet();
                });
                if (locks.acquireOrPark(r, work)) {
                    work.run();
                }
            }
            for (long end = System.nanoTime() + 60_000_000_000L; done.get() < total; ) {
                assertTrue(System.nanoTime() < end, "decorations ended: " + done.get() + " of " + total + ", " + AreaLocks.farStats());
                Thread.sleep(5);
            }
        } finally {
            pool.shutdownNow();
        }
        assertTrue(locks.idle(), "nothing held or parked at the end");
        System.out.println("AreaLocksTest: " + AreaLocks.farStats());
    }

    private record Held(AreaLocks.Request request, int x, int z, int readRadius, int writeRadius) {}

    @Test
    void randomRequestsNeverReadWhatAnotherWrites() throws Exception {
        AreaLocks locks = fresh();
        Random random = new Random(42);
        List<Held> holding = new ArrayList<>();
        List<Held> granted = new ArrayList<>();
        int requests = 0;
        for (int round = 0; round < 20000; round++) {
            if (!holding.isEmpty() && random.nextInt(3) == 0) {
                Held h = holding.remove(random.nextInt(holding.size()));
                locks.release(h.request());
            } else {
                int x = random.nextInt(24);
                int z = random.nextInt(24);
                boolean light = random.nextInt(4) == 0;
                AreaLocks.Request r = light ? AreaLocks.single(new ChunkPos(x, z), 0) : AreaLocks.features(new ChunkPos(x, z), 2, random.nextInt(3));
                Held h = new Held(r, x, z, light ? 0 : 2, light ? -1 : 1);
                requests++;
                if (locks.acquireOrPark(r, () -> granted.add(h))) {
                    granted.add(h);
                }
            }
            holding.addAll(granted);
            granted.clear();
            // every holder pair: neither writes what the other reads
            for (int i = 0; i < holding.size(); i++) {
                for (int j = 0; j < holding.size(); j++) {
                    if (i != j) {
                        Held a = holding.get(i);
                        Held b = holding.get(j);
                        if (b.writeRadius() >= 0) {
                            int d = Math.max(Math.abs(a.x() - b.x()), Math.abs(a.z() - b.z()));
                            assertTrue(d > a.readRadius() + b.writeRadius(), "holder at " + b.x() + "," + b.z() + " writes what " + a.x() + "," + a.z() + " reads");
                        }
                    }
                }
            }
        }
        while (!holding.isEmpty()) {
            Held h = holding.remove(0);
            locks.release(h.request());
            holding.addAll(granted);
            granted.clear();
        }
        assertTrue(requests > 1000);
        assertEquals(0, locks.counts()[1], "nothing left parked once every holder released");
        assertEquals(0, locks.counts()[0]);
    }
}
