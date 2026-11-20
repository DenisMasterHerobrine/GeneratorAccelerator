package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import com.sixik.gpu.api.Gpu;
import com.sixik.gpu.api.annotations.Kernel;

/** Reduces aquifer metadata and exports the terrain snapshot consumed by CPU surface and carver steps. */
public final class TerrainKernel {
    /** Prevents construction of the static device library. */
    private TerrainKernel() {}

    /**
     * Finds the highest fluid level among the aquifer cells visible to each chunk.
     * @param cells five ints per cell: centre X/Y/Z, fluid level, state id
     * @param levels one maximum level per region chunk, or Integer.MIN_VALUE when all cells are empty
     * @param chunks active region chunk count
     * @param cellsPerChunk positive number of aquifer cells per chunk
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void levels(int[] cells, int[] levels, int chunks, int cellsPerChunk) {
        int chunk = Gpu.getGlobalId(0);
        if (chunk >= chunks) return;
        int maximum = Integer.MIN_VALUE;
        for (int i = 0; i < cellsPerChunk; i++) maximum = Math.max(maximum, cells[(chunk * cellsPerChunk + i) * 5 + 3]);
        levels[chunk] = maximum;
    }

    /**
     * Combines order-sensitive floodedness CACHE_2D conflicts for every region chunk.
     * @param conflicts one integer conflict mask per aquifer cell
     * @param flags one bitwise OR of the chunk's conflict masks per region chunk
     * @param chunks active region chunk count
     * @param cellsPerChunk positive number of aquifer cells per chunk
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void flags(int[] conflicts, int[] flags, int chunks, int cellsPerChunk) {
        int chunk = Gpu.getGlobalId(0);
        if (chunk >= chunks) return;
        int mask = 0;
        for (int i = 0; i < cellsPerChunk; i++) mask |= conflicts[chunk * cellsPerChunk + i];
        flags[chunk] = mask;
    }

    /**
     * Exports each listed chunk's aquifer cells, 5-by-5 preliminary surface heights and final aquifer update flag.
     * A cell occupies two output ints: fluid level, then {@code lava | (ox<<8) | (oy<<12) | (oz<<16)}.
     * Offsets ox/oy/oz are the centre's block offsets from its 16-by-12-by-16 aquifer grid cell; lava is one for state id 3.
     * Output order is [listed chunk][2*cellsPerChunk+26]; source region chunks are in X/Z order, Z fastest.
     * @param listed region chunk indices, in requested batch order
     * @param cells five ints per aquifer cell, in region chunk order
     * @param surface shared quart-column heights, X/Z order, Z fastest
     * @param surfaceIn each region chunk's own 25 quart-column heights, used when perChunkSurface is true
     * @param blocks decided bytes in [listed chunk][X][Z][Y] order, with update flag in bit 7
     * @param output terrain snapshot ints, in listed chunk order
     * @param chunks active listed chunk count
     * @param cellsPerChunk positive aquifer grid size, a multiple of nine
     * @param minGridY lowest aquifer grid Y, in twelve-block rows
     * @param height dimension height, in blocks
     * @param chunkX first region chunk X
     * @param chunkZ first region chunk Z
     * @param regionSide positive region width and depth, in chunks
     * @param surfaceQx first shared surface quart X
     * @param surfaceQz first shared surface quart Z
     * @param surfaceZ number of shared surface quart columns along Z
     * @param perChunkSurface one to use each chunk's own flat-cache view, zero to use the shared view
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void terrain(int[] listed, int[] cells, int[] surface, int[] surfaceIn, byte[] blocks, int[] output,
                               int chunks, int cellsPerChunk, int minGridY, int height, int chunkX, int chunkZ, int regionSide,
                               int surfaceQx, int surfaceQz, int surfaceZ, int perChunkSurface) {
        int g = Gpu.getGlobalId(0);
        int stride = 2 * cellsPerChunk + 26;
        if (g >= chunks * stride) return;
        int index = g / stride, element = g % stride, chunk = listed[index];
        int cx = chunkX + chunk / regionSide, cz = chunkZ + chunk % regionSide;
        if (element < 2 * cellsPerChunk) {
            int cell = element >> 1, source = (chunk * cellsPerChunk + cell) * 5;
            if ((element & 1) == 0) {
                output[g] = cells[source + 3];
            } else {
                int gridX = cx - 1 + cell % 3, gridZ = cz - 1 + (cell / 3) % 3, gridY = minGridY + cell / 9;
                int ox = cells[source] - gridX * 16, oy = cells[source + 1] - gridY * 12, oz = cells[source + 2] - gridZ * 16;
                output[g] = (cells[source + 4] == 3 ? 1 : 0) | (ox << 8) | (oy << 12) | (oz << 16);
            }
        } else if (element == stride - 1) {
            output[g] = (blocks[index * 256 * height + 255 * height] >> 7) & 1;
        } else {
            int column = element - 2 * cellsPerChunk;
            int qx = cx * 4 + column / 5, qz = cz * 4 + column % 5;
            output[g] = perChunkSurface != 0 ? surfaceIn[chunk * 25 + column] : surface[(qx - surfaceQx) * surfaceZ + qz - surfaceQz];
        }
    }
}
