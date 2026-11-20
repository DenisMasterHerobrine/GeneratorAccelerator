package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.ClimateTreeKernel;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/** Compares original climate tree arithmetic and traversal with Java device helpers; excludes GPU throughput. */
@BenchmarkMode(Mode.AverageTime) @OutputTimeUnit(TimeUnit.NANOSECONDS) @State(Scope.Thread)
@Warmup(iterations = 5, time = 1) @Measurement(iterations = 5, time = 1) @Fork(1)
public class ClimateKernelBenchmark {
    /** Six bounds pairs per node and seventh-axis offset terms, in quantized climate units. */
    private long[] bounds, offsets, query;
    /** Contiguous child layout, biome keys and reusable host traversal scratch. */
    private int[] first, counts, keys, stack;
    /** Node chosen for the distance microbenchmark. */
    private int node;

    /** Creates a two-level forest and all scratch before measurement. */
    @Setup public void setup() {
        first = new int[]{1, 4, 7, 10, 0, 0, 0, 0, 0, 0, 0, 0, 0}; counts = new int[]{3, 3, 3, 3, 0, 0, 0, 0, 0, 0, 0, 0, 0};
        bounds = new long[first.length * 12]; offsets = new long[first.length]; keys = new int[first.length]; query = new long[]{500, -1000, 2000, 0, 1200, -700}; stack = new int[64]; node = 5;
        for (int id = 0; id < first.length; id++) for (int d = 0; d < 6; d++) {
            bounds[id * 12 + d * 2] = counts[id] == 0 ? (id * 311 + d * 127) % 4000 - 2000 : -10000;
            bounds[id * 12 + d * 2 + 1] = counts[id] == 0 ? bounds[id * 12 + d * 2] + 1000 : 10000;
        }
        for (int id = 0; id < first.length; id++) { offsets[id] = id * 17; keys[id] = id % 3; }
    }

    /** @param id node index @return original wrapping distance formula over the same private query layout */
    private long originalDistanceAt(int id) {
        long result = offsets[id];
        for (int d = 0; d < 6; d++) { long above = query[d] - bounds[id * 12 + d * 2 + 1], below = bounds[id * 12 + d * 2] - query[d]; long t = above > 0 ? above : Math.max(below, 0L); result += t * t; }
        return result;
    }

    /** @return original distance, consumed by JMH */
    @Benchmark public long originalDistance() { return originalDistanceAt(node); }

    /** @return migrated distance, consumed by JMH */
    @Benchmark public long javaDistance() { return ClimateTreeKernel.distance(bounds, offsets, node, query); }

    /** @return original iterative search's packed leaf/tie count, using preallocated scratch */
    @Benchmark public long originalSearch() {
        if (counts[0] == 0) return (1L << 32);
        int sp = 0; stack[0] = first[0] + counts[0]; stack[1] = first[0]; int best = 0, ties = 0; long bestDistance = Long.MAX_VALUE;
        while (sp >= 0) {
            int child = stack[2 * sp + 1]; if (child == stack[2 * sp]) { sp--; continue; }
            stack[2 * sp + 1] = child + 1; long distance = originalDistanceAt(child);
            if (distance <= bestDistance) {
                if (counts[child] == 0) { if (distance < bestDistance) { bestDistance = distance; best = child; ties = 1; } else ties++; }
                else { int at = first[child]; sp++; stack[2 * sp] = at + counts[child]; stack[2 * sp + 1] = at; }
            }
        }
        return ((long) ties << 32) | ((long) best & 0xffffffffL);
    }

    /** @return migrated iterative search's packed leaf/tie count; GC profiler checks the preallocated host path */
    @Benchmark public long javaSearch() { return ClimateTreeKernel.search(bounds, offsets, first, counts, keys, 0, 0, 0, query, stack); }
}
