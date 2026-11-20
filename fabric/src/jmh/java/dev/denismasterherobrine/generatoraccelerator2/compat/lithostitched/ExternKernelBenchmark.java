package dev.denismasterherobrine.generatoraccelerator2.compat.lithostitched;

import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.ExternKernel;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/** Compares unchanged CPU cellular math with device helpers on the JVM; excludes GPU execution and cold compilation. */
@BenchmarkMode(Mode.AverageTime) @OutputTimeUnit(TimeUnit.NANOSECONDS) @State(Scope.Thread)
@Warmup(iterations = 5, time = 1) @Measurement(iterations = 5, time = 1) @Fork(1)
public class ExternKernelBenchmark {
    /** Original FNL int settings and original Lithostitched int settings. */
    private int[] fnl, litho;
    /** Original FNL frequency/jitter and shared 256-vector table. */
    private float[] parameters, vectors;
    /** Combined device records, with FNL at zero and Lithostitched at 1030. */
    private float[] records;
    /** Mutable, preallocated 48-bit states for the bounded draw comparison. */
    private long[] state, originalState;
    /** Runtime coordinates, in blocks. */
    private int x, y, z;

    /** Prepares all data outside the measured operations. */
    @Setup public void setup() {
        fnl = new int[]{0xffc00001, 2, 3, 6}; parameters = new float[]{0.01375f, 1.75f};
        litho = new int[]{48, 7, 36, 7, 3, -300, (int) 0xffc00001deadbeefL, (int) (0xffc00001deadbeefL >>> 32)};
        vectors = new float[1024]; Random source = new Random(938723);
        for (int i = 0; i < 256; i++) {
            double a = source.nextDouble() * 2 - 1, b = source.nextDouble() * 2 - 1, c = source.nextDouble() * 2 - 1;
            double n = Math.sqrt(a * a + b * b + c * c);
            vectors[i * 4] = (float) (a / n); vectors[i * 4 + 1] = (float) (b / n); vectors[i * 4 + 2] = (float) (c / n);
        }
        records = new float[1038];
        for (int i = 0; i < fnl.length; i++) records[i] = Float.intBitsToFloat(fnl[i]);
        System.arraycopy(parameters, 0, records, 4, 2); System.arraycopy(vectors, 0, records, 6, 1024);
        for (int i = 0; i < litho.length; i++) records[1030 + i] = Float.intBitsToFloat(litho[i]);
        state = new long[]{(735L ^ 25214903917L) & 281474976710655L}; originalState = state.clone();
        x = -29997123; y = -57; z = 29567011;
    }

    /** @return unchanged full FNL cellular evaluation */
    @Benchmark public float originalFastNoise() { return FastNoiseGpu.cellular(fnl, parameters, vectors, x, y, z); }
    /** @return migrated full FNL cellular evaluation */
    @Benchmark public float javaFastNoise() { return ExternKernel.fastNoise(records, 0, 4, 6, x, y, z); }
    /** @return unchanged 27-cell Lithostitched evaluation */
    @Benchmark public double originalLithostitched() { return LithostitchedCellular.sample(litho, x, y, z); }
    /** @return migrated 27-cell Lithostitched evaluation */
    @Benchmark public double javaLithostitched() { return ExternKernel.lithostitched(records, 1030, x, y, z); }
    /** @return original bounded draw with a bound that exercises rejection */
    @Benchmark public int originalNextInt() {
        int bits, value;
        do {
            originalState[0] = (originalState[0] * 25214903917L + 11L) & 281474976710655L;
            bits = (int) (originalState[0] >>> 17); value = bits % 1073741825;
        } while (bits - value + 1073741824 < 0);
        return value;
    }
    /** @return migrated bounded draw with the same bound and 48-bit LCG */
    @Benchmark public int javaNextInt() { return ExternKernel.nextInt(state, 1073741825); }
}
