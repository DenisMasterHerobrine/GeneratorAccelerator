package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static org.junit.jupiter.api.Assertions.*;

import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.frontend.asm.ClassSource;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.TerrainKernel;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Independent terrain snapshot oracle with shuffled chunks, negative coordinates and distinct surface cache views. */
public final class TerrainFixture {
    /** Region geometry in chunks, dimension height in blocks and lowest twelve-block aquifer grid row. */
    public static final int SIDE = 2, CHUNKS = SIDE * SIDE, HEIGHT = 32, CHUNK_X = -13, CHUNK_Z = -7, MIN_GRID_Y = -7;
    /** Three aquifer rows, each with three by three horizontal cells. */
    public static final int CELLS = 27, STRIDE = 2 * CELLS + 26;
    /** Existing shared preliminary-surface halo in quart coordinates. */
    public static final int SURFACE_X = 4 * SIDE + 23, SURFACE_Z = 4 * SIDE + 15, QX = 4 * CHUNK_X - 16, QZ = 4 * CHUNK_Z - 8;

    /** Prevents construction of a static test fixture. */
    private TerrainFixture() {}

    /**
     * Holds primitive input arrays and independently assembled expected metadata.
     * @param listed shuffled active region chunk indices
     * @param cells five ints per aquifer cell
     * @param conflicts per-cell masks, including sign-bit masks
     * @param surface shared surface heights
     * @param surfaceIn per-chunk surface heights, deliberately different from the shared view
     * @param blocks decided block bytes in listed chunk order
     * @param levels expected per-region-chunk maximum levels
     * @param flags expected per-region-chunk conflict masks
     * @param terrain expected terrain snapshots in listed chunk order
     */
    public record Data(int[] listed, int[] cells, int[] conflicts, int[] surface, int[] surfaceIn, byte[] blocks,
                       int[] levels, int[] flags, int[] terrain) {}

    /**
     * Builds one compiler module containing all three shipped metadata kernels.
     * @return library-backed AsmJit compiler input
     */
    public static AsmJit.Unit unit() {
        String owner = TerrainKernel.class.getName().replace('.', '/');
        return new AsmJit.Unit(ClassSource.of(TerrainKernel.class.getClassLoader()), Map.of(), List.of(
            AsmJit.Entry.of(owner, "levels", "([I[III)V"), AsmJit.Entry.of(owner, "flags", "([I[III)V"),
            AsmJit.Entry.of(owner, "terrain", "([I[I[I[I[B[IIIIIIIIIIII)V")));
    }

    /**
     * Assembles expected cell words directly from chosen offsets, before expanding them into absolute source coordinates.
     * @param perChunkSurface whether expected snapshots read the per-chunk surface view
     * @return inputs and independent expected output arrays
     */
    public static Data create(boolean perChunkSurface) {
        int[] listed = {3, 0, 2};
        int[] cells = new int[CHUNKS * CELLS * 5], conflicts = new int[CHUNKS * CELLS], packed = new int[CHUNKS * 2 * CELLS];
        int[] levels = new int[CHUNKS], flags = new int[CHUNKS]; Arrays.fill(levels, Integer.MIN_VALUE);
        for (int b = 0; b < CHUNKS; b++) {
            int cx = CHUNK_X + b / SIDE, cz = CHUNK_Z + b % SIDE, cell = 0;
            for (int y = 0; y < 3; y++) for (int z = -1; z <= 1; z++) for (int x = -1; x <= 1; x++) {
                int ox = (b + 2 * cell) % 10, oy = (b + cell) % 9, oz = (3 * b + 7 * cell) % 10;
                int level = b == 0 ? Integer.MIN_VALUE : b == 1 && cell == CELLS - 1 ? Integer.MAX_VALUE : -1000 + cell * 11 - b * 17;
                int type = (b + cell) % 4;
                int source = (b * CELLS + cell) * 5;
                cells[source] = (cx + x) * 16 + ox; cells[source + 1] = (MIN_GRID_Y + y) * 12 + oy;
                cells[source + 2] = (cz + z) * 16 + oz; cells[source + 3] = level; cells[source + 4] = type;
                int target = (b * CELLS + cell) * 2;
                packed[target] = level; packed[target + 1] = (type == 3 ? 1 : 0) + ox * 256 + oy * 4096 + oz * 65536;
                int mask = b == 0 ? 0 : cell == 0 ? 1 : cell == CELLS / 2 ? 0x80000000 : cell == CELLS - 1 ? 4 : 0;
                conflicts[b * CELLS + cell] = mask; flags[b] |= mask;
                if (level > levels[b]) levels[b] = level;
                cell++;
            }
        }
        int[] surface = new int[SURFACE_X * SURFACE_Z], surfaceIn = new int[CHUNKS * 25];
        for (int x = 0; x < SURFACE_X; x++) for (int z = 0; z < SURFACE_Z; z++) surface[x * SURFACE_Z + z] = sharedHeight(QX + x, QZ + z);
        for (int b = 0; b < CHUNKS; b++) for (int column = 0; column < 25; column++) surfaceIn[b * 25 + column] = 200000 + b * 100 + column;
        byte[] blocks = new byte[listed.length * 256 * HEIGHT];
        int[] terrain = new int[listed.length * STRIDE];
        for (int i = 0; i < listed.length; i++) {
            int b = listed[i], cx = CHUNK_X + b / SIDE, cz = CHUNK_Z + b % SIDE;
            System.arraycopy(packed, b * 2 * CELLS, terrain, i * STRIDE, 2 * CELLS);
            for (int x = 0; x < 5; x++) for (int z = 0; z < 5; z++) {
                int column = x * 5 + z;
                terrain[i * STRIDE + 2 * CELLS + column] = perChunkSurface ? 200000 + b * 100 + column : sharedHeight(cx * 4 + x, cz * 4 + z);
            }
            int mark = i & 1;
            blocks[i * 256 * HEIGHT + 255 * HEIGHT] = (byte) (0x7f | (mark * 128));
            // A marked neighbour would expose a wrong column or height when reading the final fill flag.
            blocks[i * 256 * HEIGHT + 255 * HEIGHT + 1] = (byte) ((1 - mark) * 128);
            terrain[(i + 1) * STRIDE - 1] = mark;
        }
        return new Data(listed, cells, conflicts, surface, surfaceIn, blocks, levels, flags, terrain);
    }

    /**
     * Defines shared heights directly in world quart coordinates, independently of flattened buffer indexing.
     * @param qx world quart X
     * @param qz world quart Z
     * @return distinct synthetic height, in blocks
     */
    private static int sharedHeight(int qx, int qz) { return 100000 + qx * 31 - qz * 7; }

    /**
     * Verifies a complete result and the untouched pooled tail.
     * @param expected independent active results
     * @param actual output followed by sentinel 999
     */
    public static void verify(int[] expected, int[] actual) {
        assertArrayEquals(expected, Arrays.copyOf(actual, expected.length));
        for (int i = expected.length; i < actual.length; i++) assertEquals(999, actual[i]);
    }
}
