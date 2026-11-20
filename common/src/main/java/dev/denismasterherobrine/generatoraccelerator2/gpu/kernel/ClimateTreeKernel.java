package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import com.sixik.gpu.api.annotations.DeviceFunction;
import com.sixik.gpu.api.annotations.Private;

/** Primitive climate R-tree search with the legacy traversal, long wrapping arithmetic and explicit tie counts. */
public final class ClimateTreeKernel {
    /** Prevents construction. */
    private ClimateTreeKernel() {}

    /**
     * Computes vanilla interval distance, including inverted ranges and wrapping subtraction.
     * @param min interval lower bound in quantized climate units
     * @param max interval upper bound
     * @param query quantized query
     * @return query-max when positive, otherwise max(min-query,0)
     */
    @DeviceFunction
    public static long parameterDistance(long min, long max, long query) {
        long above = query - max, below = min - query;
        return above > 0L ? above : Math.max(below, 0L);
    }

    /**
     * Computes offset[id] + sum(distance(bounds[id,d],query[d])^2), d=0..5, with Java long overflow.
     * @param bounds twelve bounds per node
     * @param offsets seventh dimension's precomputed squared distance
     * @param id node index
     * @param query six private quantized parameters
     * @return signed wrapping squared distance in quantized units squared
     */
    @DeviceFunction
    public static long distance(long[] bounds, long[] offsets, int id, @Private long[] query) {
        long result = offsets[id];
        for (int axis = 0; axis < 6; axis++) {
            long t = parameterDistance(bounds[id * 12 + axis * 2], bounds[id * 12 + axis * 2 + 1], query[axis]); result += t * t;
        }
        return result;
    }

    /**
     * Searches depth first, entering subtrees at distance <= best so all nearest-leaf ties are counted.
     * @param bounds bounds per node
     * @param offsets squared offset terms
     * @param first first child per node
     * @param counts child count per node, zero for leaves
     * @param keys biome identity number per leaf, read only in other mode
     * @param root root node
     * @param excluded biome key excluded in other mode
     * @param other zero for ordinary search, one for another biome
     * @param query six private quantized parameters
     * @param stack reusable private 64-int traversal stack, matching the legacy depth limit
     * @return tie count in high 32 bits, selected node in low 32 bits; other mode returns -1 when absent
     */
    @DeviceFunction
    public static long search(long[] bounds, long[] offsets, int[] first, int[] counts, int[] keys, int root, int excluded, int other,
                              @Private long[] query, @Private int[] stack) {
        if (counts[root] == 0) {
            int accepted = 1; if (other != 0 && keys[root] == excluded) accepted = 0;
            return pack(accepted != 0 ? root : -1, accepted);
        }
        int sp = 0; stack[0] = first[root] + counts[root]; stack[1] = first[root];
        int best = other != 0 ? -1 : 0, ties = 0; long bestDistance = Long.MAX_VALUE;
        while (sp >= 0) {
            int child = stack[2 * sp + 1]; if (child == stack[2 * sp]) { sp--; continue; }
            stack[2 * sp + 1] = child + 1;
            long d = distance(bounds, offsets, child, query);
            if (d <= bestDistance) {
                int count = counts[child];
                if (count == 0) {
                    int accepted = 1; if (other != 0 && keys[child] == excluded) accepted = 0;
                    if (accepted != 0) { if (d < bestDistance) { bestDistance = d; best = child; ties = 1; } else ties++; }
                } else { int at = first[child]; sp++; stack[2 * sp] = at + count; stack[2 * sp + 1] = at; }
            }
        }
        return pack(best, ties);
    }

    /**
     * Computes the handed nearest leaf of a different biome, excluding every leaf of the first leaf's biome.
     * @param bounds node bounds
     * @param offsets offset terms
     * @param first child starts
     * @param counts child counts
     * @param keys per-leaf biome keys
     * @param root tree root
     * @param leaf unique nearest leaf
     * @param query private climate point
     * @param stack reusable traversal scratch
     * @return unique other leaf, -2 if absent, -1 on a tie
     */
    @DeviceFunction
    public static int other(long[] bounds, long[] offsets, int[] first, int[] counts, int[] keys, int root, int leaf,
                            @Private long[] query, @Private int[] stack) {
        long result = search(bounds, offsets, first, counts, keys, root, keys[leaf], 1, query, stack);
        int selected = (int) result; return selected < 0 ? -2 : (int) (result >>> 32) == 1 ? selected : -1;
    }

    /** @param leaf signed node index @param ties nonnegative tie count @return bit-preserving packed node/count */
    @DeviceFunction
    public static long pack(int leaf, int ties) { return ((long) ties << 32) | ((long) leaf & 0xffffffffL); }
}
