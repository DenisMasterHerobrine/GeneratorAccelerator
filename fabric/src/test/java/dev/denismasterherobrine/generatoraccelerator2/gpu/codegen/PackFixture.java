package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import java.util.Arrays;
import java.util.ArrayList;
import static org.junit.jupiter.api.Assertions.*;

/** Independent palette-fill traversal and packed-section oracle for all-air, single-state, fluid and sixteen-state sections. */
public final class PackFixture {
    /** Active chunks, dimension height and first block Y. */
    public static final int CHUNKS = 2, HEIGHT = 32, MIN_Y = -16;
    /** Synthetic state predicates; motion states are a subset of non-air states. */
    public static final int FLUIDS = (1 << 2) | (1 << 3) | (1 << 12), NON_AIR = 65534, MOTION = NON_AIR & ~FLUIDS;

    /** Prevents construction of a static fixture. */
    private PackFixture() {}

    /**
     * Independent primitive input and expected output arrays.
     * @param input decided block bytes
     * @param storage packed palette indices
     * @param meta palette order, counts and mark summary
     * @param marks fluid update masks
     * @param tops world-surface and ocean-floor pairs
     */
    public record Data(byte[] input, long[] storage, int[] meta, long[] marks, int[] tops) {}

    /**
     * Constructs CPU outputs by simulating fill traversal and assigning palette ids when each state is first encountered.
     * @param cellWidth horizontal cell width in blocks
     * @return primitive inputs and independent output oracle
     */
    public static Data create(int cellWidth) {
        int sections = CHUNKS * HEIGHT / 16;
        byte[] input = new byte[CHUNKS * 256 * HEIGHT];
        for (int c = 0; c < CHUNKS; c++) for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) for (int y = 0; y < HEIGHT; y++) {
            int kind = c * (HEIGHT / 16) + y / 16;
            int id = kind == 0 ? 0 : kind == 1 ? 1 : kind == 2 ? 2 + ((x + z + y) & 1) : ((x * 31 + z * 7 + y * 13) ^ (x * z)) & 15;
            input[c * 256 * HEIGHT + (x * 16 + z) * HEIGHT + y] = (byte) (id | ((x + y + z) % 3 == 0 ? 0 : 128));
        }
        long[] storage = new long[sections * 256], marks = new long[sections * 64];
        int[] meta = new int[sections * 32], tops = new int[CHUNKS * 512];
        for (int section = 0; section < sections; section++) {
            int[] counts = new int[16], map = new int[16]; Arrays.fill(map, -1); map[0] = 0;
            var order = new ArrayList<Integer>(); order.add(0);
            int source = section / (HEIGHT / 16) * 256 * HEIGHT + section % (HEIGHT / 16) * 16;
            // This nested traversal is the fill order, independent of the device's minimum-rank reduction and sorting.
            for (int cx = 0; cx < 16; cx += cellWidth) for (int cz = 0; cz < 16; cz += cellWidth) for (int y = 15; y >= 0; y--) {
                for (int dx = 0; dx < cellWidth; dx++) for (int dz = 0; dz < cellWidth; dz++) {
                    int id = input[source + ((cx + dx) * 16 + cz + dz) * HEIGHT + y] & 127;
                    counts[id]++;
                    if (map[id] == -1) { map[id] = order.size(); order.add(id); }
                }
            }
            boolean anyMark = false;
            for (int i = 0; i < 4096; i++) {
                int x = i % 16, z = i / 16 % 16, y = i / 256;
                int value = input[source + (x * 16 + z) * HEIGHT + y] & 255, id = value & 127;
                storage[section * 256 + i / 16] |= (long) map[id] << ((i % 16) * 4);
                if ((value & 128) != 0 && (FLUIDS & (1 << id)) != 0) {
                    marks[section * 64 + i / 64] |= 1L << (i % 64); anyMark = true;
                }
            }
            int base = section * 32;
            meta[base] = (order.size() == 1 ? 0 : order.size()) | (anyMark ? 256 : 0);
            for (int i = 0; i < 15; i++) meta[base + i + 1] = i + 1 < order.size() ? order.get(i + 1) : -1;
            System.arraycopy(counts, 0, meta, base + 16, counts.length);
        }
        Arrays.fill(tops, Integer.MIN_VALUE);
        for (int c = 0; c < CHUNKS; c++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int output = (c * 256 + z * 16 + x) * 2;
            for (int y = 0; y < HEIGHT; y++) {
                int id = input[c * 256 * HEIGHT + (x * 16 + z) * HEIGHT + y] & 127;
                if ((NON_AIR & (1 << id)) != 0) tops[output] = MIN_Y + y;
                if ((MOTION & (1 << id)) != 0) tops[output + 1] = MIN_Y + y;
            }
        }
        return new Data(input, storage, meta, marks, tops);
    }

    /**
     * Verifies bit-packed data and untouched output tails against the independent traversal oracle.
     * @param expected primitive CPU oracle
     * @param storage actual packed words, optionally followed by sentinel 999
     * @param meta actual metadata, optionally followed by sentinel 999
     * @param marks actual fluid masks, optionally followed by sentinel 999
     * @param tops actual heightmap pairs, optionally followed by sentinel 999
     */
    public static void verify(Data expected, long[] storage, int[] meta, long[] marks, int[] tops) {
        assertArrayEquals(expected.storage(), Arrays.copyOf(storage, expected.storage().length));
        assertArrayEquals(expected.meta(), Arrays.copyOf(meta, expected.meta().length));
        assertArrayEquals(expected.marks(), Arrays.copyOf(marks, expected.marks().length));
        assertArrayEquals(expected.tops(), Arrays.copyOf(tops, expected.tops().length));
        for (int i = expected.storage().length; i < storage.length; i++) assertEquals(999, storage[i]);
        for (int i = expected.meta().length; i < meta.length; i++) assertEquals(999, meta[i]);
        for (int i = expected.marks().length; i < marks.length; i++) assertEquals(999, marks[i]);
        for (int i = expected.tops().length; i < tops.length; i++) assertEquals(999, tops[i]);
    }
}
