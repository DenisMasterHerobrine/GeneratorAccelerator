package dev.denismasterherobrine.generatoraccelerator2.compat.lithium;

import dev.denismasterherobrine.generatoraccelerator2.chunkio.VerifyCounter;
import dev.denismasterherobrine.generatoraccelerator2.compat.Reflect;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import javax.annotation.Nullable;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Lithium's data per section ({@code util.block_tracking} and {@code world.chunk_ticking.random_block_ticking}, read in 0.24.7). The
 * mod counts, per section, the blocks of each kind its entity code asks about ({@code countsByFlag}), and the randomly ticking blocks
 * per 248 blocks ({@code randomTickableBlocksByY}). {@code setBlockState} keeps both up to date. GA2 writes new terrain into a
 * section's palette at once, without {@code setBlockState}, and then sets both to what Lithium would have reached.
 *
 * <p>Both must be exact. Lithium picks a random tick's block by the count, finds it by the second array, and throws when the two do
 * not agree. Older versions keep only the counters, in a field of the section. They count the blocks again when the field is null.
 */
public final class LithiumSections {
    private LithiumSections() {}

    private static final String SECTION_DATA = "net.caffeinemc.mods.lithium.common.world.section.LithiumSectionData$SectionData";
    private static final String DATA_HELPER = "net.caffeinemc.mods.lithium.common.world.section.RandomTickingSectionDataHelper";
    private static final String FLAGS = "net.caffeinemc.mods.lithium.common.block.BlockStateFlags";
    private static final int BLOCKS = 4096;

    /** Older versions: sets the section's {@code countsByFlag} field. */
    @Nullable
    private static final MethodHandle FIELD = field();
    /** Lithium's flags of a state, {@code (BlockState)int}. */
    @Nullable
    private static final MethodHandle STATE_FLAGS = virtual(BlockState.class, "lithium$getAllFlags", int.class);
    /** The counters in the section's data object, {@code (LevelChunkSection)short[]}. Null while Lithium keeps none. */
    @Nullable
    private static final MethodHandle COUNTS = ofData("getCountsByFlag", short[].class);
    /** The randomly ticking blocks per 248 blocks, {@code (LevelChunkSection)byte[]}. */
    @Nullable
    private static final MethodHandle TICKS = ofData("getRandomTickableBlocksByY", byte[].class);
    /** Lithium's own count of the randomly ticking blocks, {@code (PalettedContainer, byte[])void}. */
    @Nullable
    private static final MethodHandle COUNT_TICKS = tickCounter();
    /** Whether the counters are in the data object and GA2 can set them. */
    private static final boolean EXACT = FIELD == null && STATE_FLAGS != null && COUNTS != null;

    /** Lithium's callbacks in {@code setBlockState} that update the two after a write, as merged into the section class. */
    @Nullable
    private static final MethodHandle TRACK = tracker(LithiumMixins.TRACK_COUNTS);
    @Nullable
    private static final MethodHandle TRACK_TICKS = tracker(LithiumMixins.TRACK_TICKS);
    /** The callback info the callbacks are handed. They read none of it, and they cannot cancel. */
    private static final CallbackInfoReturnable<BlockState> INFO = new CallbackInfoReturnable<>("setBlockState", false);

    /**
     * {@code -Dgeneratoraccelerator2.verify.lithiumSections=N} compares the data of every N-th section written at once with Lithium's
     * own count of it, and {@code verify.lithiumBlocks=N} does so after every N-th single block write.
     */
    private static final VerifyCounter VERIFY = new VerifyCounter("lithiumSections"), VERIFY_BLOCKS = new VerifyCounter("lithiumBlocks");
    private static final boolean VERIFYING = VERIFY.enabled() && EXACT, VERIFYING_BLOCKS = VERIFY_BLOCKS.enabled() && EXACT;

    /** Read on the first section write. Lithium's flag table is complete by then. */
    private static final class Table {
        static final int SIZE = constant(FLAGS, "NUM_TRACKED_FLAGS");
        /** The index of the flag of randomly ticking blocks. */
        static final int TICKING = COUNT_TICKS == null ? -1 : Integer.numberOfTrailingZeros(constant(DATA_HELPER, "RANDOM_TICKING_FLAG_MASK"));
    }

    /** True when GA2 can keep Lithium's counters right after writing a section at once. */
    static boolean tracked() {
        return FIELD != null || EXACT;
    }

    /** True when GA2 can keep the randomly ticking blocks right after writing a section at once. */
    static boolean ticksTracked() {
        return EXACT && TICKS != null && COUNT_TICKS != null;
    }

    /** True when Lithium's counters are kept by its callback, which GA2's own section write then calls ({@link #afterSwap}). */
    static boolean trackerFound() {
        return TRACK != null;
    }

    /** As {@link #trackerFound}, for the randomly ticking blocks. */
    static boolean tickTrackerFound() {
        return TRACK_TICKS != null;
    }

    /**
     * Runs Lithium's updates after GA2's section write swapped {@code old} for {@code state}, where vanilla's method runs them.
     * Nothing without Lithium's callbacks.
     */
    public static void afterSwap(LevelChunkSection section, int x, int y, int z, BlockState state, boolean useLocks, BlockState old) {
        if (TRACK == null && TRACK_TICKS == null) {
            return;
        }
        try {
            if (TRACK != null) {
                TRACK.invokeExact(section, x, y, z, state, useLocks, INFO, old);
            }
            if (TRACK_TICKS != null) {
                TRACK_TICKS.invokeExact(section, x, y, z, state, useLocks, INFO, old);
            }
        } catch (Throwable t) {
            throw Reflect.unchecked(t);
        }
        if (VERIFYING_BLOCKS && VERIFY_BLOCKS.sample()) {
            verify(VERIFY_BLOCKS, section, "block write");
        }
    }

    /** A new tally of blocks per Lithium flag for {@link #add} and {@link #set}. Null when there is nothing to set. */
    @Nullable
    public static int[] tally() {
        return EXACT ? new int[Table.SIZE] : null;
    }

    /** Counts {@code count} blocks of {@code state} in a {@link #tally}. */
    public static void add(int[] tally, BlockState state, int count) {
        for (int flags = flags(state); flags != 0; flags &= flags - 1) {
            int i = Integer.numberOfTrailingZeros(flags);
            if (i >= tally.length) {
                return; // a flag Lithium does not count
            }
            tally[i] += count;
        }
    }

    /**
     * Sets Lithium's data after GA2 wrote {@code section}'s blocks at once. {@code tally} holds {@code counted} of its blocks, the rest
     * are air. With an older Lithium, the counters are dropped and it counts them again when it next asks.
     */
    public static void set(LevelChunkSection section, @Nullable int[] tally, int counted) {
        try {
            if (FIELD != null) {
                FIELD.invokeExact(section, (short[]) null);
                return;
            }
            if (!EXACT || tally == null) {
                return;
            }
            short[] counts = (short[]) COUNTS.invokeExact(section);
            if (counts == null) {
                return;
            }
            Arrays.fill(counts, (short) 0);
            for (int i = 0; i < tally.length; i++) {
                counts[i] = (short) tally[i];
            }
            BlockState air = Blocks.AIR.defaultBlockState();
            if (counted < BLOCKS && flags(air) != 0) {
                for (int flags = flags(air); flags != 0; flags &= flags - 1) {
                    int i = Integer.numberOfTrailingZeros(flags);
                    if (i < counts.length) {
                        counts[i] += (short) (BLOCKS - counted);
                    }
                }
            }
            byte[] ticks = ticksTracked() ? (byte[]) TICKS.invokeExact(section) : null;
            if (ticks != null) {
                if (counts[Table.TICKING] == 0) {
                    Arrays.fill(ticks, (byte) 0);
                } else {
                    COUNT_TICKS.invokeExact(section.getStates(), ticks);
                }
            }
        } catch (Throwable t) {
            throw Reflect.unchecked(t);
        }
        if (VERIFYING && VERIFY.sample()) {
            verify(VERIFY, section, "section write");
        }
    }

    /**
     * Sets Lithium's data after GA2 replaced {@code from} with {@code targets} (null entries: not replaced) in {@code section}'s
     * storage. Nothing to do while the states count alike, as stone and deepslate do.
     */
    public static void replaced(LevelChunkSection section, BlockState from, BlockState[] targets) {
        if (FIELD != null) {
            set(section, null, 0);
            return;
        }
        if (!EXACT) {
            return;
        }
        boolean alike = true;
        for (BlockState target : targets) {
            alike &= target == null || flags(target) == flags(from);
        }
        if (!alike) {
            PalettedContainer.Data<BlockState> data = section.getStates().data;
            Palette<BlockState> palette = data.palette();
            BitStorage storage = data.storage();
            int[] ids = new int[palette.getSize()];
            storage.getAll(id -> ids[id]++);
            int[] tally = tally();
            for (int id = 0; id < ids.length; id++) {
                if (ids[id] != 0) {
                    add(tally, palette.valueFor(id), ids[id]);
                }
            }
            set(section, tally, BLOCKS);
        } else if (VERIFYING && VERIFY.sample()) {
            verify(VERIFY, section, "replaced blocks");
        }
    }

    /**
     * A copy of {@code section} that can be written to. {@code LevelChunkSection.copy} leaves Lithium's data out, and Lithium's tick
     * update then fails on the first randomly ticking block. The copy's data is Lithium's own count.
     */
    public static LevelChunkSection copy(LevelChunkSection section) {
        if (!EXACT) {
            return section.copy();
        }
        LevelChunkSection copy = new LevelChunkSection(section.getStates().copy(), section.getBiomes().copy());
        copy.nonEmptyBlockCount = section.nonEmptyBlockCount;
        copy.tickingBlockCount = section.tickingBlockCount;
        copy.fluidCount = section.fluidCount;
        copy.tickingFluidCount = section.tickingFluidCount;
        return copy;
    }

    private static int flags(BlockState state) {
        try {
            return (int) STATE_FLAGS.invokeExact(state);
        } catch (Throwable t) {
            throw Reflect.unchecked(t);
        }
    }

    /** Compares {@code section}'s data with what Lithium counts for a new section of the same blocks. */
    private static void verify(VerifyCounter counter, LevelChunkSection section, String where) {
        LevelChunkSection fresh = new LevelChunkSection(section.getStates().copy(), section.getBiomes());
        String expected = describe(fresh), got = describe(section);
        counter.result(expected.equals(got), where, expected, got);
    }

    private static String describe(LevelChunkSection section) {
        try {
            byte[] ticks = TICKS == null ? null : (byte[]) TICKS.invokeExact(section);
            return Arrays.toString((short[]) COUNTS.invokeExact(section)) + " " + Arrays.toString(ticks);
        } catch (Throwable t) {
            throw Reflect.unchecked(t);
        }
    }

    @Nullable
    private static MethodHandle tracker(String handler) {
        MethodHandle h = Reflect.mergedMethod(LevelChunkSection.class, "$" + handler, false, void.class, int.class, int.class, int.class,
            BlockState.class, boolean.class, CallbackInfoReturnable.class, BlockState.class);
        return h == null ? null : h.asType(MethodType.methodType(void.class, LevelChunkSection.class, int.class, int.class, int.class, BlockState.class,
            boolean.class, CallbackInfoReturnable.class, BlockState.class));
    }

    @Nullable
    private static MethodHandle field() {
        try {
            Field f = LevelChunkSection.class.getDeclaredField("countsByFlag");
            if (f.getType() != short[].class || Modifier.isStatic(f.getModifiers())) {
                return null;
            }
            f.setAccessible(true);
            return MethodHandles.lookup().unreflectSetter(f);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    /** {@code owner}'s public method {@code name} without parameters, as {@code (owner)type}. */
    @Nullable
    private static MethodHandle virtual(Class<?> owner, String name, Class<?> type) {
        try {
            return MethodHandles.publicLookup().findVirtual(owner, name, MethodType.methodType(type));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    /** {@code getter} of the section's Lithium data object, as {@code (LevelChunkSection)type}. */
    @Nullable
    private static MethodHandle ofData(String getter, Class<?> type) {
        try {
            Class<?> data = Reflect.type(SECTION_DATA);
            if (data == null) {
                return null;
            }
            return MethodHandles.filterReturnValue(
                MethodHandles.publicLookup().findVirtual(LevelChunkSection.class, "lithium$getSectionData", MethodType.methodType(data)),
                MethodHandles.publicLookup().findVirtual(data, getter, MethodType.methodType(type)));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    @Nullable
    private static MethodHandle tickCounter() {
        Class<?> helper = Reflect.type(DATA_HELPER);
        if (helper == null) {
            return null;
        }
        try {
            return MethodHandles.publicLookup().findStatic(helper, "naiveInitializeData", MethodType.methodType(void.class, PalettedContainer.class, byte[].class));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    private static int constant(String type, String name) {
        try {
            return Reflect.type(type).getField(name).getInt(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Lithium's " + name + " not found", e);
        }
    }
}
