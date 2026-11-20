package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import com.sixik.gpu.api.Gpu;
import com.sixik.gpu.api.annotations.DeviceFunction;
import com.sixik.gpu.api.annotations.Kernel;
import com.sixik.gpu.api.annotations.Local;
import com.sixik.gpu.api.annotations.WorkGroup;
import com.sixik.gpu.api.types.LocalIntPtr;

/** Converts decided block bytes into GA2's section palettes, packed words, fluid marks and worldgen heightmaps. */
public final class PackKernel {
    /** Prevents construction of the static device library. */
    private PackKernel() {}

    /**
     * Returns the first-write rank within one section of vanilla's cell-based fill.
     * The order is cell X, cell Z, descending Y, then X and Z inside the cell:
     * {@code ((((x/cw)*(16/cw)+z/cw)*16+15-y)*(cw*cw))+(x%cw)*cw+z%cw}.
     * @param x local X, in [0,15]
     * @param y local section Y, in [0,15]
     * @param z local Z, in [0,15]
     * @param cw horizontal cell width in blocks, positive and dividing 16
     * @return unique fill rank, in [0,4095]
     */
    @DeviceFunction
    public static int fillRank(int x, int y, int z, int cw) {
        return ((((x / cw) * (16 / cw) + z / cw) * 16 + (15 - y)) * (cw * cw)) + (x % cw) * cw + z % cw;
    }

    /**
     * Packs one section per 256-lane work-group. Input is [listed chunk][X][Z][Y], with a seven-bit state id and update flag.
     * Output words hold sixteen four-bit palette indices in section-linear order (Y/Z/X), with air at palette index zero.
     * Metadata has 32 ints per section: palette size/update bit, fifteen ordered state ids, then sixteen state counts.
     * All lanes reach all three local-memory barriers, and the launch must contain complete section groups.
     * @param input decided block bytes; ids must be in [0,15]
     * @param storage 256 packed longs per section
     * @param meta 32 metadata ints per section
     * @param marks 64 fluid-update mask longs per section
     * @param height dimension height in blocks, positive and divisible by 16
     * @param cellWidth horizontal cell width in blocks, positive and dividing 16
     * @param fluidMask bit set for every state id carrying fluid
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    @WorkGroup(x = 256)
    public static void pack(byte[] input, long[] storage, int[] meta, long[] marks, int height, int cellWidth, int fluidMask) {
        int group = Gpu.getGroupId(0), lane = Gpu.getLocalId(0);
        int sections = height / 16;
        int chunk = group / sections, section = group % sections;
        int source = chunk * (256 * height) + section * 16;
        @Local int[] histogram = new int[16];
        @Local int[] first = new int[16];
        @Local int[] map = new int[16];
        @Local int[] anyMark = new int[1];
        @Local byte[] blocks = new byte[4096];
        if (lane < 16) { histogram[lane] = 0; first[lane] = Integer.MAX_VALUE; map[lane] = 0; }
        if (lane == 0) anyMark[0] = 0;
        for (int element = lane; element < 4096; element += 256) {
            blocks[element] = input[source + (element >> 4) * height + (element & 15)];
        }
        Gpu.barrier();
        int marked = 0;
        for (int k = 0; k < 16; k++) {
            int i = lane * 16 + k, x = i & 15, z = (i >> 4) & 15, y = i >> 8;
            int value = blocks[(x * 16 + z) * 16 + y] & 255;
            int id = value & 127;
            Gpu.atomicAdd(LocalIntPtr.of(histogram, id), 1);
            if (id != 0) Gpu.atomicMin(LocalIntPtr.of(first, id), fillRank(x, y, z, cellWidth));
            if ((value & 128) != 0 && ((fluidMask >>> id) & 1) != 0) marked = 1;
        }
        if (marked != 0) Gpu.atomicOr(LocalIntPtr.of(anyMark, 0), 1);
        Gpu.barrier();
        if (lane == 0) {
            int count = 0;
            int[] order = new int[16];
            for (int id = 1; id < 16; id++) if (histogram[id] > 0) order[count++] = id;
            for (int a = 1; a < count; a++) {
                int value = order[a], c = a - 1;
                while (c >= 0 && first[order[c]] > first[value]) { order[c + 1] = order[c]; c--; }
                order[c + 1] = value;
            }
            for (int a = 0; a < count; a++) map[order[a]] = a + 1;
            int base = group * 32;
            meta[base] = (count == 0 ? 0 : count + 1) | (anyMark[0] << 8);
            for (int a = 0; a < 15; a++) meta[base + 1 + a] = a < count ? order[a] : -1;
            for (int a = 0; a < 16; a++) meta[base + 16 + a] = histogram[a];
        }
        Gpu.barrier();
        long word = 0;
        for (int j = 0; j < 16; j++) {
            int i = lane * 16 + j, x = i & 15, z = (i >> 4) & 15, y = i >> 8;
            int id = blocks[(x * 16 + z) * 16 + y] & 127;
            word |= (long) map[id] << (4 * j);
        }
        storage[group * 256 + lane] = word;
        if (lane < 64) {
            long mask = 0;
            for (int j = 0; j < 64; j++) {
                int i = lane * 64 + j, x = i & 15, z = (i >> 4) & 15, y = i >> 8;
                int value = blocks[(x * 16 + z) * 16 + y] & 255;
                int id = value & 127;
                if ((value & 128) != 0 && ((fluidMask >>> id) & 1) != 0) mask |= 1L << j;
            }
            marks[group * 64 + lane] = mask;
        }
    }

    /**
     * Finds world-surface and ocean-floor tops from decided block ids, scanning each column downwards.
     * Missing tops use Integer.MIN_VALUE; stored heights are block Y, before the host's heightmap encoding.
     * @param input decided block bytes in [chunk][X][Z][Y] order
     * @param tops pairs [world surface,ocean floor] in [chunk][Z][X] order
     * @param chunks positive active chunk count
     * @param height positive dimension height in blocks
     * @param minY lowest dimension block Y
     * @param nonAirMask world-surface predicate bits by state id
     * @param motionMask ocean-floor predicate bits by state id
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void heights(byte[] input, int[] tops, int chunks, int height, int minY, int nonAirMask, int motionMask) {
        int g = Gpu.getGlobalId(0);
        if (g >= chunks * 256) return;
        int chunk = g / 256, column = g % 256, x = column & 15, z = column >> 4;
        int source = chunk * (256 * height) + (x * 16 + z) * height;
        int surface = Integer.MIN_VALUE, ocean = Integer.MIN_VALUE;
        for (int y = height - 1; y >= 0; y--) {
            int id = input[source + y] & 127;
            if (surface == Integer.MIN_VALUE && ((nonAirMask >>> id) & 1) != 0) surface = minY + y;
            if (((motionMask >>> id) & 1) != 0) { ocean = minY + y; break; }
        }
        tops[g * 2] = surface; tops[g * 2 + 1] = ocean;
    }
}
