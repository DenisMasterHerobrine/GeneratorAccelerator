package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.PackKernel;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/** Compares original fill-rank arithmetic with the migrated helper on the JVM; GPU packing time is excluded. */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class PackKernelBenchmark {
    /** Mutable local block coordinates and horizontal cell width, in blocks. */
    private int x, y, z, cellWidth;

    /** Initializes an interior position with a nonzero intra-cell offset. */
    @Setup
    public void setup() { x = 13; y = 7; z = 3; cellWidth = 4; }

    /** @return the original manual emitter's fill-rank formula, consumed by JMH */
    @Benchmark
    public int originalFillRank() {
        return ((((x / cellWidth) * (16 / cellWidth) + z / cellWidth) * 16 + 15 - y) * (cellWidth * cellWidth))
            + (x % cellWidth) * cellWidth + z % cellWidth;
    }

    /** @return the migrated device helper evaluated on the JVM, consumed by JMH */
    @Benchmark
    public int javaFillRank() { return PackKernel.fillRank(x, y, z, cellWidth); }
}
