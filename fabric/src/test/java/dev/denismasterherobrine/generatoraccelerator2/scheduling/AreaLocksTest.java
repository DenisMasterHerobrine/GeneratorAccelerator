package dev.denismasterherobrine.generatoraccelerator2.scheduling;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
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

    private static void assertNothingLeft(AreaLocks locks) {
        assertTrue(locks.idle(), "nothing held or parked");
        assertArrayEquals(new int[] { 0, 0 }, locks.exclusiveCounts(), "no exclusive key held or waited for");
    }

    @Test
    void aChunkWaitingForAStructureHoldsNoArea() throws Exception {
        AreaLocks locks = fresh();
        Object start = new Object();
        AreaLocks.Request a = AreaLocks.features(new ChunkPos(0, 0), 2, 0, new Object[] { start });
        assertTrue(locks.acquireOrPark(a, () -> {}));
        long parkedOnStructure = AreaLocks.PARKED_ON_EXCLUSIVE.sum();
        boolean[] granted = new boolean[1];
        // 10 apart: their areas are far from each other, only the start is shared
        AreaLocks.Request b = AreaLocks.features(new ChunkPos(10, 0), 2, 0, new Object[] { start });
        assertFalse(locks.acquireOrPark(b, () -> granted[0] = true), "the start is being placed by a");
        assertEquals(parkedOnStructure + 1, AreaLocks.PARKED_ON_EXCLUSIVE.sum(), "parked only for the start");
        // 2 from b: it writes into the 5x5 b reads, so it could not run if b held its area
        AreaLocks.Request neighbour = AreaLocks.features(new ChunkPos(12, 0), 2, 0);
        assertTrue(locks.acquireOrPark(neighbour, () -> {}), "a parked request holds none of its chunks");
        locks.release(neighbour);
        assertFalse(granted[0], "the start is still held by a");
        locks.release(a);
        assertTrue(granted[0], "the release of the start grants b");
        locks.release(b);
        assertNothingLeft(locks);
    }

    @Test
    void twoStartsAreTakenTogetherOrNotAtAll() throws Exception {
        AreaLocks locks = fresh();
        Object startA = new Object();
        Object startB = new Object();
        AreaLocks.Request x = AreaLocks.features(new ChunkPos(0, 0), 2, 0, new Object[] { startA });
        AreaLocks.Request y = AreaLocks.features(new ChunkPos(20, 0), 2, 0, new Object[] { startB });
        assertTrue(locks.acquireOrPark(x, () -> {}));
        assertTrue(locks.acquireOrPark(y, () -> {}));
        boolean[] granted = new boolean[1];
        AreaLocks.Request z = AreaLocks.features(new ChunkPos(40, 0), 2, 0, new Object[] { startA, startB });
        assertFalse(locks.acquireOrPark(z, () -> granted[0] = true));
        locks.release(x);
        assertFalse(granted[0], "start B is still held by y");
        // z took nothing when its retry failed: start A is free for another holder
        AreaLocks.Request w = AreaLocks.features(new ChunkPos(60, 0), 2, 0, new Object[] { startA });
        assertTrue(locks.acquireOrPark(w, () -> {}), "a failed retry takes no key");
        locks.release(y);
        assertFalse(granted[0], "start A is now held by w");
        locks.release(w);
        assertTrue(granted[0], "both starts free");
        locks.release(z);
        assertNothingLeft(locks);
    }

    @Test
    void areaAndStructureConflictsBothHaveToClear() throws Exception {
        AreaLocks locks = fresh();
        Object start = new Object();
        // first the area clears, then the start
        AreaLocks.Request area = AreaLocks.features(new ChunkPos(0, 0), 2, 0);
        AreaLocks.Request placing = AreaLocks.features(new ChunkPos(30, 0), 2, 0, new Object[] { start });
        assertTrue(locks.acquireOrPark(area, () -> {}));
        assertTrue(locks.acquireOrPark(placing, () -> {}));
        boolean[] granted = new boolean[2];
        AreaLocks.Request q = AreaLocks.features(new ChunkPos(2, 0), 2, 0, new Object[] { start });
        assertFalse(locks.acquireOrPark(q, () -> granted[0] = true));
        locks.release(area);
        assertFalse(granted[0], "the start is still being placed");
        locks.release(placing);
        assertTrue(granted[0]);
        // then the other way round: the start clears first, then the area
        // 2 from q on both axes: q writes x 1..3, z -1..1, which r reads (x 2..6, z 0..4)
        AreaLocks.Request r = AreaLocks.features(new ChunkPos(4, 2), 2, 0, new Object[] { start });
        assertFalse(locks.acquireOrPark(r, () -> granted[1] = true), "q holds the start and writes into r's area");
        locks.release(q);
        assertTrue(granted[1], "q's release frees both");
        locks.release(r);
        assertNothingLeft(locks);
    }

    @Test
    void aRepeatedStartIsOneKey() throws Exception {
        AreaLocks locks = fresh();
        Object start = new Object();
        AreaLocks.Request holder = AreaLocks.features(new ChunkPos(0, 0), 2, 0, new Object[] { start });
        assertTrue(locks.acquireOrPark(holder, () -> {}));
        boolean[] granted = new boolean[1];
        AreaLocks.Request twice = AreaLocks.features(new ChunkPos(10, 0), 2, 0, new Object[] { start, start, null });
        assertFalse(locks.acquireOrPark(twice, () -> granted[0] = true));
        assertArrayEquals(new int[] { 1, 1 }, locks.exclusiveCounts());
        locks.release(holder);
        assertTrue(granted[0]);
        assertArrayEquals(new int[] { 1, 0 }, locks.exclusiveCounts(), "granted: indexed under the start once, taken out once");
        locks.release(twice);
        assertNothingLeft(locks);
        // no keys left after dropping nulls: a plain decoration
        AreaLocks.Request none = AreaLocks.features(new ChunkPos(0, 0), 2, 0, new Object[] { null });
        assertTrue(locks.acquireOrPark(none, () -> {}));
        assertArrayEquals(new int[] { 0, 0 }, locks.exclusiveCounts());
        locks.release(none);
        assertNothingLeft(locks);
    }

    private record KeyedHeld(AreaLocks.Request request, int x, int z, boolean light, List<Object> keys) {}

    @Test
    void randomRequestsWithStructureKeysNeverShareAKey() throws Exception {
        AreaLocks locks = fresh();
        Random random = new Random(7);
        // a few starts or pieces, shared by chunks far apart and close together
        Object[] pool = new Object[6];
        for (int i = 0; i < pool.length; i++) {
            pool[i] = new Object();
        }
        List<KeyedHeld> holding = new ArrayList<>();
        List<KeyedHeld> granted = new ArrayList<>();
        int requests = 0;
        int parkedWithKeys = 0;
        for (int round = 0; round < 20000; round++) {
            if (!holding.isEmpty() && random.nextInt(3) == 0) {
                KeyedHeld h = holding.remove(random.nextInt(holding.size()));
                locks.release(h.request());
            } else {
                int x = random.nextInt(40);
                int z = random.nextInt(40);
                boolean light = random.nextInt(5) == 0;
                AreaLocks.Request r;
                List<Object> keys = new ArrayList<>();
                if (light) {
                    r = AreaLocks.single(new ChunkPos(x, z), 0);
                } else {
                    // up to three keys, repeats and nulls included: the request keeps each key once
                    Object[] exclusive = new Object[random.nextInt(4)];
                    for (int i = 0; i < exclusive.length; i++) {
                        exclusive[i] = random.nextInt(8) == 0 ? null : pool[random.nextInt(pool.length)];
                        if (exclusive[i] != null && !keys.contains(exclusive[i])) {
                            keys.add(exclusive[i]);
                        }
                    }
                    r = AreaLocks.features(new ChunkPos(x, z), 2, random.nextInt(3), exclusive);
                }
                KeyedHeld h = new KeyedHeld(r, x, z, light, keys);
                requests++;
                if (locks.acquireOrPark(r, () -> granted.add(h))) {
                    granted.add(h);
                } else if (!keys.isEmpty()) {
                    parkedWithKeys++;
                }
            }
            holding.addAll(granted);
            granted.clear();
            for (int i = 0; i < holding.size(); i++) {
                KeyedHeld a = holding.get(i);
                for (int j = i + 1; j < holding.size(); j++) {
                    KeyedHeld b = holding.get(j);
                    for (Object key : a.keys()) {
                        assertFalse(b.keys().contains(key), "two holders share a structure key");
                    }
                    int d = Math.max(Math.abs(a.x() - b.x()), Math.abs(a.z() - b.z()));
                    if (!a.light() && !b.light()) {
                        assertTrue(d > 3, "decorations " + d + " apart");
                    } else if (a.light() != b.light()) {
                        assertTrue(d > 1, "a decoration writes a chunk being lit");
                    }
                }
            }
        }
        while (!holding.isEmpty()) {
            KeyedHeld h = holding.remove(0);
            locks.release(h.request());
            holding.addAll(granted);
            granted.clear();
        }
        assertTrue(requests > 1000);
        assertTrue(parkedWithKeys > 100, "the keys were contended");
        assertNothingLeft(locks);
    }
}
