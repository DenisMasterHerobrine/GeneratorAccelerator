package dev.denismasterherobrine.generatoraccelerator2.storage;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;

/**
 * {@code PalettedContainer.count} through a small table instead of a hash map.
 *
 * <p>A section built from saved data counts its blocks: how many are not air, how many tick. Vanilla's count asks a new
 * {@code Int2IntOpenHashMap} to add one for each of the section's 4,096 entries and then hands each id's total to the consumer.
 * That was half of the worker time of reading a saved chunk in a profiled pregeneration, which reads the chunks next to its
 * requests back from disk (Dec 2026). Here the ids of a section with its own palette (4 to 8 bits per entry) are counted in an
 * array of 16 to 256 ints, straight from the storage's longs. The consumer gets the same totals for the same values, by rising id
 * instead of in the map's order. A consumer that adds them up, as {@code LevelChunkSection.recalcBlockCounts} does, ends with the
 * same sums.
 *
 * <p>A single-valued container, ids too wide for the table (the registry's own ids) and any storage but vanilla's take vanilla's
 * count. {@code -Dgeneratoraccelerator2.fastCount=false} turns it off, as does another mod's change to {@code count}
 * ({@link HookTargets#STORAGE_FAST_COUNT}).
 */
public final class FastCount {
    private FastCount() {}

    /** Not final so tests can compare both ways. */
    public static boolean ENABLED = !"false".equals(System.getProperty("generatoraccelerator2.fastCount"));
    private static final HookTargets.Hook HOOK = HookTargets.hook(HookTargets.STORAGE_FAST_COUNT);
    private static final int MAX_BITS = 8;
    private static final ThreadLocal<int[]> COUNTS = ThreadLocal.withInitial(() -> new int[1 << MAX_BITS]);

    public static final LongAdder COUNTED = new LongAdder();

    public static boolean on() {
        return ENABLED && HOOK.allowed();
    }

    /** Hands {@code consumer} each value of {@code data} with its number of entries. Returns false when vanilla's count is to run. */
    public static <T> boolean count(PalettedContainer.Data<T> data, PalettedContainer.CountConsumer<T> consumer) {
        Palette<T> palette = data.palette();
        if (palette.getSize() == 1 || !(data.storage() instanceof SimpleBitStorage storage)) {
            return false;
        }
        int bits = storage.getBits();
        if (bits > MAX_BITS) {
            return false;
        }
        long[] words = storage.getRaw();
        int size = storage.getSize();
        int perWord = 64 / bits;
        long mask = (1L << bits) - 1L;
        int full = size / perWord;
        if (words.length < full + (size > full * perWord ? 1 : 0)) {
            return false;
        }
        int[] counts = COUNTS.get();
        int ids = 1 << bits;
        try {
            for (int w = 0; w < full; w++) {
                long word = words[w];
                for (int k = 0; k < perWord; k++) {
                    counts[(int) (word & mask)]++;
                    word >>>= bits;
                }
            }
            int rest = size - full * perWord;
            if (rest > 0) {
                long word = words[full];
                for (int k = 0; k < rest; k++) {
                    counts[(int) (word & mask)]++;
                    word >>>= bits;
                }
            }
            for (int id = 0; id < ids; id++) {
                int n = counts[id];
                if (n != 0) {
                    consumer.accept(palette.valueFor(id), n);
                }
            }
        } finally {
            Arrays.fill(counts, 0, ids, 0);
        }
        COUNTED.increment();
        return true;
    }

    public static String stats() {
        String state = !ENABLED ? " (off by -Dgeneratoraccelerator2.fastCount=false)"
            : HookTargets.inspected(HookTargets.STORAGE_FAST_COUNT) && !HookTargets.allowed(HookTargets.STORAGE_FAST_COUNT)
                ? " (off: " + HookTargets.foreign(HookTargets.STORAGE_FAST_COUNT) + " change it)" : "";
        return String.format(Locale.ROOT, "sections' blocks counted through a table: %,d", COUNTED.sum()) + state;
    }
}
