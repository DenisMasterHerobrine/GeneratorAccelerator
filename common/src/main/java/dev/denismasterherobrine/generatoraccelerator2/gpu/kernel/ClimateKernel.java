package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import com.sixik.gpu.api.Gpu;
import com.sixik.gpu.api.annotations.DeviceFunction;
import com.sixik.gpu.api.annotations.Extern;
import com.sixik.gpu.api.annotations.Kernel;
import com.sixik.gpu.api.annotations.Private;
import com.sixik.gpu.api.types.GlobalIntPtr;

/** Climate column sampling, quantization and biome search over the existing region/tree buffers. */
public final class ClimateKernel {
    /** Private memo capacity in doubles/bytes. */
    public static int MEMOS;
    /** Dimension minimum Y in blocks, quart height and number of per-quart target parameters. */
    public static int MIN_Y, QUARTS_Y, QUART_PARAMETERS;
    /** Compile-time zero/one output policies. */
    public static int REGIONS, TARGETS, HAND;
    /** Six zero/one flags: column roots versus roots sampled per quart. */
    public static int[] COLUMNS;

    /** Prevents construction. */
    private ClimateKernel() {}

    /**
     * Calls a linked SinglePointContext root; private state lasts only for this climate point.
     * @param root parameter index in temperature/vegetation/continents/erosion/depth/ridges order
     * @param x block X
     * @param y block Y
     * @param z block Z
     * @param permutations noise bytes
     * @param octaves noise doubles
     * @param splines spline floats
     * @param memo private memo values
     * @param valid private lazy flags
     * @param flat flat planes
     * @param layout private region/chunk geometry
     * @param columns unused producer buffer, sharing the existing DFC callback signature
     * @return sampled parameter before float quantization
     */
    @Extern @DeviceFunction
    public static double value(int root, int x, int y, int z, byte[] permutations, double[] octaves, float[] splines,
                               @Private double[] memo, @Private byte[] valid, double[] flat, @Private int[] layout, double[] columns) { return 0.0; }

    /**
     * Mirrors Climate.quantizeCoord: float conversion, float multiplication, then truncating long conversion.
     * @param value sampled parameter
     * @return quantized parameter in units of 1/10000
     */
    @DeviceFunction
    public static long quantize(double value) { return (long) ((float) value * 10000.0f); }

    /**
     * Encodes one target for CPU consumers, reserving Integer.MIN_VALUE for resampling out-of-int values.
     * @param value quantized long parameter
     * @return exact int or Integer.MIN_VALUE when outside [-2147483647,2147483647]
     */
    @DeviceFunction
    public static int target(long value) { return value >= -2147483647L && value <= 2147483647L ? (int) value : Integer.MIN_VALUE; }

    /**
     * Samples column roots at the dimension's minimum Y and resets the region's tie count once.
     * @param permutations noise bytes
     * @param octaves noise records
     * @param splines spline table
     * @param flat filled region flat planes
     * @param columns interleaved six-value quart columns; non-column entries remain untouched
     * @param tieCount one-int tie counter, reset by work-item zero
     * @param qx0 flat quart X origin
     * @param qz0 flat quart Z origin
     * @param nqx flat width
     * @param nqz flat depth
     * @param cx0 first region chunk X
     * @param cz0 first region chunk Z
     * @param side region chunk depth
     * @param chunks number of region chunks
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void climate(byte[] permutations, double[] octaves, float[] splines, double[] flat, double[] columns, int[] tieCount,
                               int qx0, int qz0, int nqx, int nqz, int cx0, int cz0, int side, int chunks) {
        int g = Gpu.getGlobalId(0); if (g == 0) tieCount[0] = 0; if (g >= chunks * 16) return;
        int b = g / 16, qx = (g % 16) / 4, qz = g % 4, cx = cx0 + b / side, cz = cz0 + b % side;
        double[] memo = new double[MEMOS]; byte[] valid = new byte[MEMOS]; int[] layout = new int[7];
        layout[0] = qx0; layout[1] = qz0; layout[2] = nqz; layout[3] = nqx * nqz; layout[4] = cx * 4; layout[5] = cz * 4;
        for (int root = 0; root < 6; root++) if (COLUMNS[root] != 0) {
            columns[g * 6 + root] = value(root, cx * 16 + qx * 4, MIN_Y, cz * 16 + qz * 4, permutations, octaves, splines, memo, valid, flat, layout, columns);
        }
    }

    /**
     * Samples quart roots, searches the selected trees and preserves the existing CPU tie/target/hand contracts.
     * Work-items run in column order (Y fastest); output uses [chunk][Y][X][Z].
     * @param permutations noise bytes
     * @param octaves noise records
     * @param splines spline floats
     * @param flat flat planes
     * @param columns sampled column roots
     * @param bounds twelve long bounds per node
     * @param offsets squared seventh-dimension distances
     * @param first first child per node
     * @param counts child counts
     * @param keys biome keys for handed second searches
     * @param roots tree roots by region id, -1 when missing
     * @param defer placeholder flags per leaf
     * @param regions quart-column region map
     * @param output leaf ids with bit 31 marking CPU tie resolution
     * @param fallbacks region-zero fallback leaf per quart
     * @param targets packed column/per-quart climate ints
     * @param hand four handed search answers per quart
     * @param ties bounded seven-long tie records: output quart index then six quantized parameters
     * @param tieCount total tie count, incremented even beyond capacity
     * @param qx0 flat quart X
     * @param qz0 flat quart Z
     * @param nqx flat width
     * @param nqz flat depth
     * @param cx0 first chunk X
     * @param cz0 first chunk Z
     * @param side region chunk depth
     * @param chunks active region chunks
     * @param trees number of region roots
     * @param capacity logical tie-list capacity
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void biome(byte[] permutations, double[] octaves, float[] splines, double[] flat, double[] columns,
                             long[] bounds, long[] offsets, int[] first, int[] counts, int[] keys, int[] roots, int[] defer, int[] regions,
                             int[] output, int[] fallbacks, int[] targets, int[] hand, long[] ties, int[] tieCount,
                             int qx0, int qz0, int nqx, int nqz, int cx0, int cz0, int side, int chunks, int trees, int capacity) {
        int gi = Gpu.getGlobalId(0); if (gi >= chunks * 16 * QUARTS_Y) return;
        int b = gi / (16 * QUARTS_Y), r = gi % (16 * QUARTS_Y), qy = r % QUARTS_Y, qx = r / (4 * QUARTS_Y), qz = (r / QUARTS_Y) % 4;
        int g = b * 16 * QUARTS_Y + qy * 16 + qx * 4 + qz, col = b * 16 + qx * 4 + qz;
        int cx = cx0 + b / side, cz = cz0 + b % side;
        double[] memo = new double[MEMOS]; byte[] valid = new byte[MEMOS]; int[] layout = new int[7];
        layout[0] = qx0; layout[1] = qz0; layout[2] = nqz; layout[3] = nqx * nqz; layout[4] = cx * 4; layout[5] = cz * 4;
        long[] query = new long[6]; int[] stack = new int[64];
        for (int root = 0; root < 6; root++) {
            double v;
            if (COLUMNS[root] != 0) v = columns[col * 6 + root];
            else v = value(root, cx * 16 + qx * 4, MIN_Y + qy * 4, cz * 16 + qz * 4, permutations, octaves, splines, memo, valid, flat, layout, columns);
            query[root] = quantize(v);
        }
        int leaf = 0, n = 2, fallback = 0, hu1 = -1, hp1 = -1, hu2 = -3, hp2 = -3;
        if (REGIONS != 0) {
            int region = regions[col], root = -1; if (region >= 0 && region < trees) root = roots[region];
            if (root >= 0) {
                long found = ClimateTreeKernel.search(bounds, offsets, first, counts, keys, root, 0, 0, query, stack);
                leaf = (int) found; n = (int) (found >>> 32);
                if (HAND != 0 && n == 1) { hu1 = leaf; hp1 = ClimateTreeKernel.other(bounds, offsets, first, counts, keys, root, leaf, query, stack); }
                if (n <= 1 && defer[leaf] != 0) {
                    int root0 = roots[0];
                    if (root0 >= 0) {
                        long found0 = ClimateTreeKernel.search(bounds, offsets, first, counts, keys, root0, 0, 0, query, stack);
                        fallback = (int) found0; int n0 = (int) (found0 >>> 32);
                        if (HAND != 0) { hu2 = -1; if (n0 == 1) { hu2 = fallback; hp2 = ClimateTreeKernel.other(bounds, offsets, first, counts, keys, root0, fallback, query, stack); } }
                        if (n0 > 1) n = n0;
                    } else n = 2;
                }
            }
            fallbacks[g] = fallback;
        } else {
            long found = ClimateTreeKernel.search(bounds, offsets, first, counts, keys, 0, 0, 0, query, stack);
            leaf = (int) found; n = (int) (found >>> 32);
            if (HAND != 0 && n == 1) { hu1 = leaf; hp1 = ClimateTreeKernel.other(bounds, offsets, first, counts, keys, 0, leaf, query, stack); }
        }
        if (HAND != 0) { hand[g * 4] = hu1; hand[g * 4 + 1] = hp1; hand[g * 4 + 2] = hu2; hand[g * 4 + 3] = hp2; }
        output[g] = leaf | (n > 1 ? Integer.MIN_VALUE : 0);
        if (TARGETS != 0) {
            int perQuart = 0;
            for (int root = 0; root < 6; root++) {
                if (COLUMNS[root] != 0) { if (qy == 0) targets[col * 6 + root] = target(query[root]); }
                else { targets[chunks * 96 + g * QUART_PARAMETERS + perQuart] = target(query[root]); perQuart++; }
            }
        }
        if (n > 1) {
            int slot = Gpu.atomicAdd(GlobalIntPtr.of(tieCount, 0), 1);
            if (slot < capacity) { ties[slot * 7] = (long) g; for (int root = 0; root < 6; root++) ties[slot * 7 + root + 1] = query[root]; }
        }
    }
}
