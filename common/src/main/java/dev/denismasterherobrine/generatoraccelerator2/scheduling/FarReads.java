package dev.denismasterherobrine.generatoraccelerator2.scheduling;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import java.util.Arrays;
import java.util.concurrent.atomic.LongAdder;
import javax.annotation.Nullable;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkStatus;

/**
 * A parallel decoration takes the chunks beyond its 3x3 when it reads them.
 *
 * <p>Every chunk a decoration's region hands out comes from one lookup, {@code WorldGenRegion.getChunk(x, z, status, required)}.
 * GA2's own reads go through it once per chunk and keep the answer. While a decoration runs under its area locks, that lookup
 * tells this class about every chunk 2 or more away from the decorated one, before it answers
 * ({@code mixin.scheduling.WorldGenRegionFarReadsMixin}). The decoration then holds a read key for the chunk, or has waited
 * for the decoration that was writing it ({@link AreaLocks#readFar}). Lookups for a chunk's structure starts, structure
 * references or biomes need no key: no decoration changes those.
 *
 * <p>With that, a decoration's locks taken up front are its 3x3 alone, and decorations run 3 chunks apart instead of 4.
 * {@code guardOnDemand = false} in {@code scheduling.toml} or {@code -Dgeneratoraccelerator2.farReads=false} keeps the square
 * of {@code featuresGuardRadius} up front as before, and so does another mod's change to the region's lookup
 * ({@link HookTargets#FAR_READS}).
 */
public final class FarReads {
    private FarReads() {}

    private static final boolean SWITCH = !"false".equals(System.getProperty("generatoraccelerator2.farReads"));
    private static final HookTargets.Hook HOOK = HookTargets.hook(HookTargets.FAR_READS);
    private static final ThreadLocal<Guard> CURRENT = new ThreadLocal<>();
    /** Regions that found their decoration's guard when they were made, and lookups of chunks 2 or more away they reported. */
    public static final LongAdder REGIONS = new LongAdder();
    public static final LongAdder REPORTED = new LongAdder();
    /**
     * Set by the region's lookup the first time GA2's handler in it runs. Until then decorations keep their guard radius up
     * front: a handler that was not put in place would report nothing.
     */
    private static volatile boolean seen;

    /** The region lookup's handler ran. */
    public static void seen() {
        if (!seen) {
            seen = true;
        }
    }

    /** Whether decorations take far chunks as they read them, so their locks up front cover the 3x3 alone. */
    public static boolean onDemand() {
        return SWITCH && seen && SchedulingConfig.guardOnDemand() && HOOK.allowed();
    }

    /** One running decoration's far chunks. Used by the thread that runs the decoration. */
    public static final class Guard {
        private final AreaLocks locks;
        private final AreaLocks.Request request;
        private final long center;
        /** Whether the decoration takes far chunks as its region hands them out. Otherwise it only marks the thread as decorating. */
        private final boolean onDemand;
        private final Thread owner = Thread.currentThread();
        /** The chunks already asked for, guarded or not: each is asked once. */
        private long[] asked = new long[4];
        private int count;
        /** GA2's placement locks this thread holds now ({@link FarReads#lockHeld}). */
        private int locksHeld;

        Guard(AreaLocks locks, AreaLocks.Request request, ChunkPos center) {
            this.locks = locks;
            this.request = request;
            this.center = center.toLong();
            this.onDemand = request.onDemand;
        }

        /** Whether the chunk at {@code cx, cz} is 2 or more chunks from the decorated one. */
        public boolean isFar(int cx, int cz) {
            return Math.abs(cx - ChunkPos.getX(this.center)) >= 2 || Math.abs(cz - ChunkPos.getZ(this.center)) >= 2;
        }

        /** The region is about to hand out the chunk at {@code cx, cz}, 2 or more chunks from the decorated one, for {@code status}. */
        public void read(int cx, int cz, ChunkStatus status) {
            REPORTED.increment();
            if (status == ChunkStatus.STRUCTURE_STARTS || status == ChunkStatus.STRUCTURE_REFERENCES || status == ChunkStatus.BIOMES) {
                return;
            }
            if (Thread.currentThread() != this.owner) {
                // not the decoration's own thread: its keys are released by that thread, so none is taken from here
                AreaLocks.FAR_UNGUARDED.increment();
                return;
            }
            long key = ChunkPos.asLong(cx, cz);
            long[] asked = this.asked;
            for (int i = this.count - 1; i >= 0; i--) {
                if (asked[i] == key) {
                    return;
                }
            }
            // no wait under a placement lock: the decoration writing the chunk may need that lock
            this.locks.readFar(this.request, key, this.locksHeld == 0);
            if (this.count == asked.length) {
                asked = this.asked = Arrays.copyOf(asked, this.count * 2);
            }
            asked[this.count++] = key;
        }
    }

    /**
     * Whether this thread runs a decoration under GA2's area locks now. Every other decoration running at this moment is then at
     * least 3 chunks away.
     */
    public static boolean underAreaLocks() {
        return CURRENT.get() != null;
    }

    /** A decoration starts on this thread, holding {@code request}'s locks. */
    static void enter(AreaLocks locks, AreaLocks.Request request, ChunkPos center) {
        CURRENT.set(new Guard(locks, request, center));
    }

    /** The decoration on this thread ended. Its locks are released next. */
    static void exit() {
        CURRENT.remove();
    }

    /**
     * This thread took ({@code +1}) or gave back ({@code -1}) one of GA2's placement locks: a structure start's, a modded feature's.
     * A decoration that holds one reads a far chunk without waiting for the decoration that writes it.
     */
    public static void lockHeld(int change) {
        Guard guard = CURRENT.get();
        if (guard != null) {
            guard.locksHeld += change;
        }
    }

    /** The guard for a region made on this thread: the running decoration's, if the region is that decoration's own. */
    @Nullable
    public static Guard guardFor(ChunkPos center, ChunkStatus target) {
        Guard guard = CURRENT.get();
        if (guard == null || !guard.onDemand || target != ChunkStatus.FEATURES || guard.center != center.toLong()) {
            return null;
        }
        REGIONS.increment();
        return guard;
    }
}
