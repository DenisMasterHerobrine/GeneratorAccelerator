package dev.denismasterherobrine.generatoraccelerator2.structure;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.features.modded.FeatureSafetyScan;
import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.slf4j.Logger;

/**
 * Lays out, one at a time, modded structures whose layout keeps state between starts in static fields. Vanilla runs
 * every structure start on its single worldgen thread. GA2 runs the STRUCTURE_STARTS step on several threads. Two
 * starts of such a structure in different chunks would then share that state half-done. Twilight Forest's knight
 * stronghold copies vanilla's stronghold layout, including the total piece weight and the last piece in static fields.
 * With two layouts at once, one layout resets the weight while the other draws from it ({@code Bound must be positive}).
 * Alternatively, one layout continues from the other layout's last piece. The class's code is scanned once
 * ({@code FeatureSafetyScan}), following the calls into modded classes. The scan looks for a static field written
 * outside class initialization, or a static collection or array changed in place. Vanilla's own structures (strongholds,
 * fortresses, end cities) have their own locks ({@link StructureLocks}).
 *
 * <p>A flagged structure's starts used to run under one lock shared by all flagged structures. Now the scan names the
 * classes declaring the state, and the state is grouped by mod: the first three package segments of the declaring class
 * (a mod, or a library such as YUNG's API that several mods share). A start holds the lock of every group its structure
 * touches, so two structures that share state wait for each other and the others run side by side. A structure whose code
 * could not be looked through entirely may touch any group: it holds the write side of a global lock that every other
 * flagged start holds the read side of, so it runs alone among them, as all did before. Locks are always taken in the same
 * order (global, then groups sorted by name) and released in reverse, so two starts never wait for each other in a cycle.
 * {@code -Dgeneratoraccelerator2.structures.perModLocks=false} puts every flagged structure under the global lock, as before.
 */
public final class ModdedStructures {
    private ModdedStructures() {}

    private static final Logger LOGGER = Ga2Log.get("Structures");
    static final boolean PER_MOD_LOCKS = !"false".equals(System.getProperty("generatoraccelerator2.structures.perModLocks"));
    /**
     * Static fields reviewed as no part of a layout, which the scan does not count. Alex's Caves 2.0.10: its rare biome map's
     * {@code init} writes the same values from the config each time (the biome step calls it on every worker thread too), and a
     * flag stops a repeated log in {@code replaceBiomes}. Mowzie's Mobs: the boss's constructor stores a config value.
     * Supplementaries 3.1.43: the way sign's biome set is filled from a tag when tags load, on the server thread, and cleared with
     * them. A start only reads it. Lithostitched 1.8.1: the alternate jigsaw's {@code config} is replaced only by its pool alias
     * modifiers, which run when the registries load. A start only reads it.
     */
    private static final Set<String> REVIEWED = Set.of(
        "com/github/alexmodguy/alexscaves/server/level/biome/ACBiomeRarity.biomeSize",
        "com/github/alexmodguy/alexscaves/server/level/biome/ACBiomeRarity.seperationDistance",
        "com/github/alexmodguy/alexscaves/server/level/biome/ACBiomeRarity.initialized",
        "com/github/alexmodguy/alexscaves/server/level/structure/piece/AbstractCaveGenerationStructurePiece.replaceBiomesError",
        "com/bobmowzie/mowziesmobs/server/entity/umvuthana/EntityUmvuthi.HEALTH_LOST_BETWEEN_SUNBLOCKERS",
        "net/mehvahdjukaar/supplementaries/common/worldgen/WaySignStructure.VALID_BIOMES",
        "dev/worldgen/lithostitched/worldgen/structure/AlternateJigsawStructure.config");

    private static final ReentrantReadWriteLock GLOBAL = new ReentrantReadWriteLock();
    private static final ConcurrentHashMap<String, ReentrantLock> GROUP_LOCKS = new ConcurrentHashMap<>();

    /** Starts of modded structures: with no lock, under their group locks, under the global lock. */
    public static final LongAdder STARTS_UNLOCKED = new LongAdder();
    public static final LongAdder STARTS_GROUP_LOCKED = new LongAdder();
    public static final LongAdder STARTS_GLOBAL_LOCKED = new LongAdder();

    /** How a structure's starts are generated: no lock, the locks of some groups (sorted), or alone among flagged structures. */
    static final class Guard {
        static final Guard VANILLA = new Guard(false, new String[0], true);
        static final Guard NONE = new Guard(false, new String[0], false);
        static final Guard GLOBAL_ONLY = new Guard(true, new String[0], false);

        final boolean global;
        final String[] groups;
        final boolean vanilla;

        private Guard(boolean global, String[] groups, boolean vanilla) {
            this.global = global;
            this.groups = groups;
            this.vanilla = vanilla;
        }

        /** From a scan's answer: complete with no shared state, complete with the classes declaring it, or incomplete. */
        static Guard of(FeatureSafetyScan.Findings findings) {
            if (findings.clean()) {
                return NONE;
            }
            if (!findings.complete()) {
                return GLOBAL_ONLY;
            }
            Set<String> groups = new TreeSet<>();
            for (String owner : findings.touchedOwners()) {
                groups.add(group(owner));
            }
            return new Guard(false, groups.toArray(new String[0]), false);
        }

        @Override
        public String toString() {
            return vanilla ? "vanilla" : global ? "global lock" : groups.length == 0 ? "no lock" : "group locks " + Arrays.toString(groups);
        }
    }

    /**
     * The group of the state a class declares: the first three segments of its package (a mod's or a library's), fewer for
     * shorter packages. Coarser than one mod at worst (two mods of one author share a group), never finer.
     */
    static String group(String internalName) {
        String[] parts = internalName.split("/");
        int n = Math.min(3, Math.max(1, parts.length - 1));
        return String.join(".", Arrays.copyOf(parts, n));
    }

    private static final ClassValue<Guard> GUARDS = new ClassValue<>() {
        @Override
        protected Guard computeValue(Class<?> type) {
            if (type.getName().startsWith("net.minecraft.")) {
                return Guard.VANILLA;
            }
            FeatureSafetyScan.Findings findings;
            if (PER_MOD_LOCKS) {
                findings = FeatureSafetyScan.sharedStateFull(type, true, 4000, REVIEWED);
            } else {
                String shared;
                try {
                    shared = FeatureSafetyScan.sharedState(type, true, 4000, true, REVIEWED);
                } catch (Throwable t) {
                    shared = "its code could not be checked (" + t + ")";
                }
                // one lock for every flagged structure, as before the groups
                findings = new FeatureSafetyScan.Findings(shared == null, shared == null ? java.util.List.of() : java.util.List.of(shared), Set.of());
            }
            Guard guard = Guard.of(findings);
            if (guard != Guard.NONE) {
                LOGGER.info("structure {}: {} -> starts under {}", type.getName(), findings.reasons().isEmpty() ? "?" : findings.reasons().get(0), guard);
            }
            return guard;
        }
    };

    public static boolean perModLocks() {
        return PER_MOD_LOCKS;
    }

    static Guard guard(Class<?> structure) {
        return GUARDS.get(structure);
    }

    /** Generates a start of {@code structure} under the locks its code calls for ({@code ModdedStructureStartsMixin}). */
    public static <T> T generate(Structure structure, Supplier<T> generate) {
        return runLocked(GUARDS.get(structure.getClass()), generate);
    }

    /**
     * Whether a start of {@code structure} needs {@link #generate}: false for vanilla's structures and for modded ones the scan
     * found nothing shared in (counted as starts without a lock), so the caller makes no lambda for them.
     */
    public static boolean needsLock(Structure structure) {
        Guard guard = GUARDS.get(structure.getClass());
        if (guard.vanilla) {
            return false;
        }
        if (guard == Guard.NONE || guard.groups.length == 0 && !guard.global) {
            STARTS_UNLOCKED.increment();
            return false;
        }
        return true;
    }

    /** Starts this thread is generating under these locks (a start inside a start keeps the outer one's locks). */
    private static final ThreadLocal<int[]> DEPTH = ThreadLocal.withInitial(() -> new int[1]);

    static <T> T runLocked(Guard guard, Supplier<T> body) {
        if (guard.vanilla) {
            return body.get();
        }
        if (guard == Guard.NONE || guard.groups.length == 0 && !guard.global) {
            STARTS_UNLOCKED.increment();
            return body.get();
        }
        int[] depth = DEPTH.get();
        if (depth[0] > 0) {
            // generated from inside another flagged start on this thread. The read side of the global lock cannot become the
            // write side, and a group taken out of order could wait in a cycle, so it runs under the outer start's locks
            return body.get();
        }
        depth[0]++;
        try {
            if (guard.global) {
                STARTS_GLOBAL_LOCKED.increment();
                GLOBAL.writeLock().lock();
                try {
                    return body.get();
                } finally {
                    GLOBAL.writeLock().unlock();
                }
            }
            STARTS_GROUP_LOCKED.increment();
            GLOBAL.readLock().lock();
            ReentrantLock[] held = new ReentrantLock[guard.groups.length];
            int taken = 0;
            try {
                for (String group : guard.groups) {
                    ReentrantLock lock = GROUP_LOCKS.computeIfAbsent(group, g -> new ReentrantLock());
                    lock.lock();
                    held[taken++] = lock;
                }
                return body.get();
            } finally {
                while (taken > 0) {
                    held[--taken].unlock();
                }
                GLOBAL.readLock().unlock();
            }
        } finally {
            depth[0]--;
        }
    }
}
