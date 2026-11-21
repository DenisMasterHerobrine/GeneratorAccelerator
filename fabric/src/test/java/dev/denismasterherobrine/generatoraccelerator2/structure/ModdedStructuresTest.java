package dev.denismasterherobrine.generatoraccelerator2.structure;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.features.modded.FeatureSafetyScan;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** {@link ModdedStructures}: flagged structures wait only for those that share state with them, and never for each other in a cycle. */
class ModdedStructuresTest {
    private ExecutorService pool;

    @BeforeEach
    void start() {
        pool = Executors.newFixedThreadPool(4);
    }

    @AfterEach
    void stop() {
        pool.shutdownNow();
    }

    private static ModdedStructures.Guard guard(boolean complete, String... owners) {
        return ModdedStructures.Guard.of(new FeatureSafetyScan.Findings(complete, List.of("test"), new LinkedHashSet<>(List.of(owners))));
    }

    /** Runs {@code guard}'s body on the pool: signals {@code entered}, then waits for {@code release}. */
    private Future<?> hold(ModdedStructures.Guard guard, CountDownLatch entered, CountDownLatch release) {
        return pool.submit(() -> ModdedStructures.runLocked(guard, () -> {
            entered.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return null;
        }));
    }

    @Test
    void groupsComeFromTheDeclaringClassesPackages() {
        assertEquals("com.yungnickyoung.minecraft", ModdedStructures.group("com/yungnickyoung/minecraft/yungsapi/api/world/Jigsaw"));
        assertEquals("com.yungnickyoung.minecraft", ModdedStructures.group("com/yungnickyoung/minecraft/betterdungeons/world/Piece"));
        assertEquals("twilightforest.world", ModdedStructures.group("twilightforest/world/Stronghold"));
        assertEquals("Lonely", ModdedStructures.group("Lonely"));
        // two mods' structures touching one library's static state end up in the library's group
        assertArrayEquals(new String[] { "com.yungnickyoung.minecraft", "dev.mod.a" },
            guard(true, "dev/mod/a/world/Layout", "com/yungnickyoung/minecraft/yungsapi/Shared").groups);
        assertArrayEquals(new String[] { "com.yungnickyoung.minecraft", "org.mod.b" },
            guard(true, "com/yungnickyoung/minecraft/yungsapi/Shared", "org/mod/b/Layout").groups);
    }

    @Test
    void aCleanStructureTakesNoLock() throws Exception {
        assertSame(ModdedStructures.Guard.NONE, guard(true));
        // while a structure of unknown reach runs alone among the flagged ones, a clean one still runs
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<?> global = hold(guard(false), entered, release);
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        long unlocked = ModdedStructures.STARTS_UNLOCKED.sum();
        Future<Boolean> clean = pool.submit(() -> ModdedStructures.runLocked(ModdedStructures.Guard.NONE, () -> true));
        assertTrue(clean.get(5, TimeUnit.SECONDS));
        assertEquals(unlocked + 1, ModdedStructures.STARTS_UNLOCKED.sum());
        release.countDown();
        global.get(5, TimeUnit.SECONDS);
    }

    @Test
    void differentGroupsRunAtTheSameTime() throws Exception {
        CountDownLatch both = new CountDownLatch(2);
        List<Future<Boolean>> runs = new ArrayList<>();
        for (ModdedStructures.Guard g : List.of(guard(true, "com/mod/a/Layout"), guard(true, "org/mod/b/Layout"))) {
            runs.add(pool.submit(() -> ModdedStructures.runLocked(g, () -> {
                both.countDown();
                try {
                    // returns only if the other start is inside its locks at the same time
                    return both.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    return false;
                }
            })));
        }
        for (Future<Boolean> run : runs) {
            assertTrue(run.get(10, TimeUnit.SECONDS), "both starts were inside their locks at once");
        }
    }

    @Test
    void structuresSharingALibraryWaitForEachOther() throws Exception {
        ModdedStructures.Guard first = guard(true, "dev/mod/a/Layout", "com/yungnickyoung/minecraft/yungsapi/Shared");
        ModdedStructures.Guard second = guard(true, "org/mod/b/Layout", "com/yungnickyoung/minecraft/yungsapi/Shared");
        CountDownLatch firstIn = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        Future<?> a = hold(first, firstIn, releaseFirst);
        assertTrue(firstIn.await(5, TimeUnit.SECONDS));
        CountDownLatch secondIn = new CountDownLatch(1);
        Future<?> b = hold(second, secondIn, new CountDownLatch(0));
        assertFalse(secondIn.await(300, TimeUnit.MILLISECONDS), "the library's group is held by the first start");
        releaseFirst.countDown();
        assertTrue(secondIn.await(5, TimeUnit.SECONDS), "it runs once the first releases the group");
        a.get(5, TimeUnit.SECONDS);
        b.get(5, TimeUnit.SECONDS);
    }

    @Test
    void groupsInEitherOrderNeverDeadlock() throws Exception {
        ModdedStructures.Guard ab = guard(true, "com/mod/a/X", "org/mod/b/Y");
        ModdedStructures.Guard ba = guard(true, "org/mod/b/Y", "com/mod/a/X");
        assertArrayEquals(ab.groups, ba.groups, "taken in one order whatever the scan's order");
        List<Future<?>> runs = new ArrayList<>();
        for (ModdedStructures.Guard g : List.of(ab, ba, ab, ba)) {
            runs.add(pool.submit(() -> {
                for (int i = 0; i < 2000; i++) {
                    ModdedStructures.runLocked(g, () -> {
                        Thread.onSpinWait();
                        return null;
                    });
                }
            }));
        }
        for (Future<?> run : runs) {
            run.get(30, TimeUnit.SECONDS);
        }
    }

    @Test
    void aStructureOfUnknownReachRunsAloneAmongFlaggedOnes() throws Exception {
        ModdedStructures.Guard unknown = guard(false);
        assertSame(ModdedStructures.Guard.GLOBAL_ONLY, unknown);
        ModdedStructures.Guard grouped = guard(true, "com/mod/a/Layout");
        // the unknown one first: the grouped one waits
        CountDownLatch unknownIn = new CountDownLatch(1);
        CountDownLatch releaseUnknown = new CountDownLatch(1);
        Future<?> u = hold(unknown, unknownIn, releaseUnknown);
        assertTrue(unknownIn.await(5, TimeUnit.SECONDS));
        CountDownLatch groupedIn = new CountDownLatch(1);
        Future<?> g = hold(grouped, groupedIn, new CountDownLatch(0));
        assertFalse(groupedIn.await(300, TimeUnit.MILLISECONDS), "the global write lock keeps every flagged start out");
        releaseUnknown.countDown();
        assertTrue(groupedIn.await(5, TimeUnit.SECONDS));
        u.get(5, TimeUnit.SECONDS);
        g.get(5, TimeUnit.SECONDS);
        // the grouped one first: the unknown one waits
        CountDownLatch groupedIn2 = new CountDownLatch(1);
        CountDownLatch releaseGrouped = new CountDownLatch(1);
        Future<?> g2 = hold(grouped, groupedIn2, releaseGrouped);
        assertTrue(groupedIn2.await(5, TimeUnit.SECONDS));
        CountDownLatch unknownIn2 = new CountDownLatch(1);
        Future<?> u2 = hold(unknown, unknownIn2, new CountDownLatch(0));
        assertFalse(unknownIn2.await(300, TimeUnit.MILLISECONDS), "a grouped start holds the read side");
        releaseGrouped.countDown();
        assertTrue(unknownIn2.await(5, TimeUnit.SECONDS));
        g2.get(5, TimeUnit.SECONDS);
        u2.get(5, TimeUnit.SECONDS);
    }

    @Test
    void onlyFlaggedStructuresNeedTheLockingPath() {
        long unlocked = ModdedStructures.STARTS_UNLOCKED.sum();
        assertFalse(ModdedStructures.needsLock(new StructurePlacementSafetyTest.PlainStructure()), "a clean modded structure");
        assertEquals(unlocked + 1, ModdedStructures.STARTS_UNLOCKED.sum(), "still counted as a start without a lock");
        assertTrue(ModdedStructures.needsLock(new WritesStatic()), "a structure whose layout writes a static field");
        assertEquals(unlocked + 1, ModdedStructures.STARTS_UNLOCKED.sum());
    }

    /** A modded structure whose layout keeps its last start in a static field. */
    static class WritesStatic extends StructurePlacementSafetyTest.PlainStructure {
        static java.util.Optional<net.minecraft.world.level.levelgen.structure.Structure.GenerationStub> last;

        @Override
        protected java.util.Optional<net.minecraft.world.level.levelgen.structure.Structure.GenerationStub> findGenerationPoint(
            net.minecraft.world.level.levelgen.structure.Structure.GenerationContext context) {
            last = java.util.Optional.empty();
            return last;
        }
    }

    @Test
    void aStartInsideAStartKeepsTheOuterLocks() throws Exception {
        // a grouped start that generates a start of unknown reach on the same thread must not wait for itself
        ModdedStructures.Guard grouped = guard(true, "com/mod/a/Layout");
        Future<Boolean> run = pool.submit(() -> ModdedStructures.runLocked(grouped, () -> ModdedStructures.runLocked(guard(false), () -> true)));
        assertTrue(run.get(5, TimeUnit.SECONDS));
    }

    @Test
    void scannedOwnersBecomeGroups() {
        // a full scan of a class that writes two classes' statics names both
        FeatureSafetyScan.Findings findings = FeatureSafetyScan.sharedStateFull(TwoStatics.class, true, 4000, Set.of());
        assertTrue(findings.complete(), findings.reasons().toString());
        assertTrue(findings.touchedOwners().contains(TwoStatics.class.getName().replace('.', '/')), findings.toString());
        assertTrue(findings.touchedOwners().contains(OtherStatic.class.getName().replace('.', '/')), findings.toString());
        assertEquals(2, findings.reasons().size(), "the scan goes on after the first finding: " + findings.reasons());
        assertTrue(FeatureSafetyScan.sharedStateFull(NoStatics.class, true, 4000, Set.of()).clean());
    }

    static class OtherStatic {
        static int count;
    }

    static class TwoStatics {
        static int last;

        void layout(int x) {
            last = x;
            OtherStatic.count++;
        }
    }

    static class NoStatics {
        int layout(int x) {
            return x * 2;
        }
    }
}
