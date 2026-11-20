package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import com.sixik.gpu.api.Gpu;
import com.sixik.gpu.api.annotations.DeviceFunction;
import com.sixik.gpu.api.annotations.Kernel;
import com.sixik.gpu.api.annotations.Local;
import com.sixik.gpu.api.annotations.WorkGroup;
import com.sixik.gpu.api.types.LocalIntPtr;

/** Surface section I/O. Block ids are unsigned 16-bit values in chunk/X/Z/Y order. */
public final class SurfaceSectionKernel {
    /** Input metadata stride in ints, shared with the noise packer. */
    public static final int INPUT_META = 32;
    /** Output metadata stride: palette size, bits, 256 ids and 256 counts. */
    public static final int OUTPUT_META = 514;
    /** Prevents construction of the device library. */
    private SurfaceSectionKernel() {}

    /**
     * Decodes packed noise sections and makes the snapshot used to replay surface writes.
     * @param storage 256 four-bit words per active section
     * @param meta 32 ints of noise metadata per section
     * @param blocks destination column-ordered ids
     * @param before destination snapshot in the same order
     * @param chunks active chunk count
     * @param height dimension height in blocks
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void unpack(long[] storage, int[] meta, char[] blocks, char[] before, int chunks, int height) {
        int g = Gpu.getGlobalId(0);
        if (g >= chunks * 256 * height) return;
        int chunk = g / (256 * height), column = g / height & 255, y = g % height;
        int section = chunk * (height / 16) + (y >> 4), m = section * INPUT_META;
        int id = 0;
        if ((meta[m] & 255) != 0) {
            int index = ((y & 15) << 8) | ((column & 15) << 4) | (column >> 4);
            int pi = (int) (storage[section * 256 + (index >> 4)] >>> ((index & 15) * 4)) & 15;
            if (pi != 0) id = meta[m + pi];
        }
        blocks[g] = (char) id;
        before[g] = (char) id;
    }

    /**
     * Reduces each column to the first available height above either worldgen predicate.
     * @param blocks surface ids in chunk/X/Z/Y order
     * @param flags per-state bits: world surface 1, ocean floor 2, fluid 4
     * @param stops world-surface and ocean-floor heights, adjacent per column
     * @param chunks active chunk count
     * @param height dimension height in blocks
     * @param minY first block Y in the dimension
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void heights(char[] blocks, byte[] flags, int[] stops, int chunks, int height, int minY) {
        int g = Gpu.getGlobalId(0);
        if (g >= chunks * 256) return;
        int ws = minY, of = minY, remaining = 3;
        for (int y = height - 1; y >= 0 && remaining != 0; y--) {
            int hits = flags[blocks[g * height + y]] & remaining;
            if ((hits & 1) != 0) ws = minY + y + 1;
            if ((hits & 2) != 0) of = minY + y + 1;
            remaining ^= hits;
        }
        stops[g * 2] = ws;
        stops[g * 2 + 1] = of;
    }

    /**
     * Records the earliest write to a state in a 64-slot open-addressed table.
     * @param keys local keys, initially -1
     * @param first local first write ranks, initially MAX_VALUE
     * @param over local overflow flag
     * @param id state id, in [0,65535]
     * @param rank vanilla write rank, or -1 for the input palette
     */
    @DeviceFunction
    static void note(@Local int[] keys, @Local int[] first, @Local int[] over, int id, int rank) {
        int hash = hash(id);
        for (int p = 0; p < 64; p++) {
            int slot = (hash + p) & 63;
            int old = Gpu.atomicCmpxchg(LocalIntPtr.of(keys, slot), -1, id);
            if (old == -1 || old == id) {
                Gpu.atomicMin(LocalIntPtr.of(first, slot), rank);
                return;
            }
        }
        Gpu.atomicOr(LocalIntPtr.of(over, 0), 1);
    }

    /** @param id unsigned state id
     * @return high six bits of the wrapping multiplicative hash
     */
    @DeviceFunction
    static int hash(int id) { return (id * 0x9E3779B1) >>> 26; }

    /** @param keys completed local state table
     * @param id state known to be present
     * @return local slot for the state
     */
    @DeviceFunction
    static int slot(@Local int[] keys, int id) {
        int hash = hash(id);
        for (int p = 0; p < 64; p++) {
            int s = (hash + p) & 63;
            if (keys[s] == id) return s;
        }
        return 0;
    }

    /** @param index section storage index (Y/Z/X)
     * @return local snapshot index (X/Z/Y)
     */
    @DeviceFunction
    public static int columnIndex(int index) {
        return ((index & 15) << 8) | (index & 240) | (index >> 8);
    }

    /** @param index snapshot index (X/Z/Y)
     * @return vanilla write rank (X, Z, descending Y)
     */
    @DeviceFunction
    public static int writeRank(int index) { return index ^ 15; }

    /** @param palette local state ids
     * @param size live palette entries
     * @param state state to look up
     * @return palette slot, or -1
     */
    @DeviceFunction
    static int find(@Local int[] palette, int size, int state) {
        for (int i = 0; i < size; i++) if (palette[i] == state) return i;
        return -1;
    }

    /**
     * Replays writes on one lane when the parallel hash table cannot describe the section or parallel resizing is disabled.
     * On resize, only states present immediately before the triggering write rejoin the palette, in storage index order.
     * @param a local before snapshot
     * @param f local after snapshot
     * @param palette local palette, initially containing the input ids
     * @param shape local output size and bits
     * @param size input palette size
     */
    @DeviceFunction
    static void replay(@Local char[] a, @Local char[] f, @Local int[] palette, @Local int[] shape, int size) {
        palette[0] = 0;
        int bits = 4;
        for (int rank = 0; rank < 4096; rank++) {
            int e = writeRank(rank), state = f[e];
            if (a[e] == state || find(palette, size, state) >= 0) continue;
            if (size == 1 << bits) {
                if (bits == 8) { shape[0] = -1; shape[1] = bits; return; }
                bits++;
                size = 0;
                for (int index = 0; index < 4096; index++) {
                    int at = columnIndex(index);
                    int id = writeRank(at) < rank ? f[at] : a[at];
                    if (find(palette, size, id) < 0) palette[size++] = id;
                }
            }
            palette[size++] = state;
        }
        shape[0] = size;
        shape[1] = bits;
    }

    /**
     * Recreates vanilla's palette, word storage, histogram and changed-fluid marks using one 256-lane group per section.
     * All exits before barriers depend on work-group uniform values read after a local fence.
     * @param before column-ordered input snapshot
     * @param blocks column-ordered surface result
     * @param meta input palette metadata
     * @param flags per-state worldgen predicates and fluid bit
     * @param storage 512 destination words per section
     * @param output 514 destination ints per section
     * @param marks 64 changed-fluid words per section in Y/Z/X order
     * @param height dimension height in blocks
     * @param parallel 1 for parallel resize, 0 for serial replay
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    @WorkGroup(x = 256)
    public static void pack(char[] before, char[] blocks, int[] meta, byte[] flags, long[] storage, int[] output, long[] marks,
                            int height, int parallel) {
        int group = Gpu.getGroupId(0), lane = Gpu.getLocalId(0), sections = height / 16;
        int source = (group / sections) * (256 * height) + (group % sections) * 16;
        int input = group * INPUT_META, out = group * OUTPUT_META;
        @Local char[] a = new char[4096];
        @Local char[] f = new char[4096];
        @Local int[] palette = new int[256];
        @Local int[] hist = new int[256];
        @Local int[] keys = new int[64];
        @Local int[] first = new int[64];
        @Local int[] over = new int[1];
        @Local int[] changed = new int[1];
        @Local int[] count = new int[1];
        @Local int[] shape = new int[2];
        @Local int[] inPalette = new int[64];
        @Local int[] candidate = new int[64];
        @Local int[] firstIndex = new int[64];
        @Local int[] candidates = new int[1];
        @Local int[] present = new int[1];
        @Local int[] trigger = new int[1];
        if (lane == 0) { over[0] = 0; changed[0] = 0; count[0] = 0; }
        if (lane < 64) { keys[lane] = -1; first[lane] = Integer.MAX_VALUE; }
        Gpu.barrier();
        int different = 0;
        for (int e = lane; e < 4096; e += 256) {
            int index = source + (e >> 4) * height + (e & 15);
            char old = before[index], value = blocks[index];
            a[e] = old;
            f[e] = value;
            if (old != value) different = 1;
        }
        if (different != 0) Gpu.atomicOr(LocalIntPtr.of(changed, 0), 1);
        Gpu.barrier();
        if (Gpu.assumeUniform(changed[0]) == 0) {
            if (lane < 64) marks[group * 64 + lane] = 0L;
            if (lane == 0) output[out] = 0;
            return;
        }
        if (lane < 64) {
            long mask = 0;
            for (int bit = 0; bit < 64; bit++) {
                int e = columnIndex(lane * 64 + bit), state = f[e];
                if (a[e] != state && (flags[state] & 4) != 0) mask |= 1L << bit;
            }
            marks[group * 64 + lane] = mask;
        }
        int psize = Gpu.assumeUniform(meta[input] & 255);
        if (lane < psize) {
            int id = lane == 0 ? 0 : meta[input + lane];
            palette[lane] = id;
            note(keys, first, over, id, -1);
        }
        int last = -1;
        for (int y = 15; y >= 0; y--) {
            int e = lane * 16 + y, id = f[e];
            if (id != last && id != a[e]) {
                note(keys, first, over, id, writeRank(e));
                last = id;
            }
        }
        Gpu.barrier();
        int rank = -1;
        if (lane < 64 && first[lane] >= 0 && first[lane] < 4096) {
            int position = first[lane];
            rank = 0;
            for (int j = 0; j < 64; j++) if (first[j] >= 0 && first[j] < position) rank++;
            Gpu.atomicAdd(LocalIntPtr.of(count, 0), 1);
        }
        Gpu.barrier();
        int total = psize + Gpu.assumeUniform(count[0]), overflow = Gpu.assumeUniform(over[0]);
        if (overflow == 0 && total <= 16) {
            if (rank >= 0) palette[psize + rank] = keys[lane];
            if (lane == 0) { shape[0] = total; shape[1] = 4; }
        } else if (overflow == 0 && parallel != 0) {
            resize(a, f, keys, first, palette, shape, inPalette, candidate, firstIndex, candidates, present, trigger, psize, lane);
        } else if (lane == 0) {
            replay(a, f, palette, shape, psize);
        }
        Gpu.barrier();
        int size = Gpu.assumeUniform(shape[0]), bits = Gpu.assumeUniform(shape[1]);
        if (size < 0) {
            if (lane == 0) output[out] = -1;
            return;
        }
        hist[lane] = 0;
        Gpu.barrier();
        int perWord = 64 / bits, words = (4096 + perWord - 1) / perWord;
        for (int w = lane; w < words; w += 256) {
            long word = 0;
            int previous = -1, pi = 0, run = 0;
            for (int j = 0; j < perWord; j++) {
                int index = w * perWord + j;
                if (index >= 4096) break;
                int id = f[columnIndex(index)];
                if (id != previous) {
                    if (run != 0) Gpu.atomicAdd(LocalIntPtr.of(hist, pi), run);
                    pi = find(palette, size, id);
                    previous = id;
                    run = 0;
                }
                run++;
                word |= (long) pi << (j * bits);
            }
            if (run != 0) Gpu.atomicAdd(LocalIntPtr.of(hist, pi), run);
            storage[group * 512 + w] = word;
        }
        Gpu.barrier();
        if (lane == 0) { output[out] = size; output[out + 1] = bits; }
        if (lane < size) { output[out + 2 + lane] = palette[lane]; output[out + 258 + lane] = hist[lane]; }
    }

    /**
     * Resolves palette resizes in rounds. Sorts candidates by write rank and, at each trigger, rebuilds the
     * palette from the states then present, ranked by their first Y/Z/X index before the triggering write.
     * @param a local before snapshot
     * @param f local after snapshot
     * @param keys local state table
     * @param first local first-write ranks
     * @param palette local output ids
     * @param shape local output size and bits
     * @param inPalette local hash-slot membership
     * @param candidate local next write rank per hash slot
     * @param firstIndex local first storage index per hash slot
     * @param candidates local candidate count
     * @param present local live state count
     * @param trigger local hash slot of the resize trigger
     * @param size input palette size
     * @param lane work-item index in [0,255]
     */
    @DeviceFunction
    static void resize(@Local char[] a, @Local char[] f, @Local int[] keys, @Local int[] first, @Local int[] palette,
                       @Local int[] shape, @Local int[] inPalette, @Local int[] candidate, @Local int[] firstIndex,
                       @Local int[] candidates, @Local int[] present, @Local int[] trigger, int size, int lane) {
        if (lane < 64) inPalette[lane] = keys[lane] != -1 && first[lane] < 0 ? 1 : 0;
        int cursor = 0, bits = 4;
        while (true) {
            if (lane < 64) candidate[lane] = Integer.MAX_VALUE;
            if (lane == 0) { candidates[0] = 0; present[0] = 0; }
            Gpu.barrier();
            for (int y = 15; y >= 0; y--) {
                int e = lane * 16 + y, rank = writeRank(e), id = f[e];
                if (rank >= cursor && a[e] != id) {
                    int s = slot(keys, id);
                    if (inPalette[s] == 0) Gpu.atomicMin(LocalIntPtr.of(candidate, s), rank);
                }
            }
            Gpu.barrier();
            int room = (1 << bits) - size;
            if (lane < 64 && candidate[lane] != Integer.MAX_VALUE) {
                int position = candidate[lane], rank = 0;
                for (int j = 0; j < 64; j++) if (candidate[j] < position) rank++;
                if (rank < room) palette[size + rank] = keys[lane];
                if (rank == room) trigger[0] = lane;
                Gpu.atomicAdd(LocalIntPtr.of(candidates, 0), 1);
            }
            Gpu.barrier();
            int nc = Gpu.assumeUniform(candidates[0]);
            if (nc <= room) {
                if (lane == 0) { shape[0] = size + nc; shape[1] = bits; }
                break;
            }
            if (bits == 8) {
                if (lane == 0) { shape[0] = -1; shape[1] = bits; }
                break;
            }
            int t = Gpu.assumeUniform(trigger[0]), at = Gpu.assumeUniform(candidate[t]);
            if (lane < 64) firstIndex[lane] = Integer.MAX_VALUE;
            Gpu.barrier();
            for (int index = lane; index < 4096; index += 256) {
                int e = columnIndex(index), state = writeRank(e) < at ? f[e] : a[e];
                Gpu.atomicMin(LocalIntPtr.of(firstIndex, slot(keys, state)), index);
            }
            Gpu.barrier();
            if (lane < 64) {
                int index = firstIndex[lane];
                if (index != Integer.MAX_VALUE) {
                    int rank = 0;
                    for (int j = 0; j < 64; j++) if (firstIndex[j] < index) rank++;
                    palette[rank] = keys[lane];
                    Gpu.atomicAdd(LocalIntPtr.of(present, 0), 1);
                }
                inPalette[lane] = index != Integer.MAX_VALUE || lane == t ? 1 : 0;
            }
            Gpu.barrier();
            size = Gpu.assumeUniform(present[0]) + 1;
            if (lane == 0) palette[size - 1] = keys[t];
            cursor = at + 1;
            bits++;
            Gpu.barrier();
        }
    }
}
