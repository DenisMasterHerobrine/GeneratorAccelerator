package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import com.sixik.gpu.api.Gpu;
import com.sixik.gpu.api.annotations.Kernel;
import com.sixik.gpu.api.types.GlobalIntPtr;

/** Certified-path bookkeeping kernels, with logical buffer lengths and exact integer atomics. */
public final class RecheckKernel {
    /** Prevents construction of a static device library. */
    private RecheckKernel() {}

    /**
     * Clears the active cells, corner marks and counters; pooled tails are outside the logical array lengths.
     * @param cellFlags one int per active batch cell
     * @param cornerMarks one int per active per-chunk corner
     * @param counts active counter/reason ints
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void zero(int[] cellFlags, int[] cornerMarks, int[] counts) {
        int g = Gpu.getGlobalId(0);
        if (g < cellFlags.length) cellFlags[g] = 0;
        if (g < cornerMarks.length) cornerMarks[g] = 0;
        if (g < counts.length) counts[g] = 0;
    }

    /**
     * Lists the eight corners of each retained uncertain cell once, using CAS on the per-chunk mark grid.
     * A cell index encodes [listed chunk][X cell][Z cell][Y cell]. Its corner grid index is
     * {@code ((li*(per+1)^2+(cellX+dx)*(per+1)+cellZ+dz)*ncy+cellY+dy)}.
     * The corner number's bits supply dx, dz, dy respectively. Shared chunk-border positions remain independent per chunk.
     * @param cells retained uncertain cell indices
     * @param counts cell count at 0 and atomically increased unique corner count at 1
     * @param marks initially zero per-chunk corner marks
     * @param corners output unique corner indices, at least eight times capacity
     * @param capacity maximum retained cells; counts[0] may exceed this after cell-list overflow
     * @param ncy vertical corner count, equal to cellsY+1
     * @param per horizontal cells per chunk, positive
     * @param cellsY vertical cells per chunk, positive
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void mark(int[] cells, int[] counts, int[] marks, int[] corners, int capacity, int ncy, int per, int cellsY) {
        int g = Gpu.getGlobalId(0);
        int cell = g / 8;
        if (cell >= Math.min(counts[0], capacity)) return;
        int corner = g % 8;
        int index = cells[cell];
        int cy = index % cellsY, remainder = index / cellsY;
        int cz = remainder % per;
        remainder /= per;
        int cx = remainder % per, li = remainder / per;
        int width = per + 1;
        int output = (li * width * width + (cx + ((corner >> 2) & 1)) * width + cz + ((corner >> 1) & 1)) * ncy + cy + (corner & 1);
        if (Gpu.atomicCmpxchg(GlobalIntPtr.of(marks, output), 0, 1) == 0) {
            int slot = Gpu.atomicAdd(GlobalIntPtr.of(counts, 1), 1);
            corners[slot] = output;
        }
    }
}
