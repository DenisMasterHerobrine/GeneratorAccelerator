package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import com.sixik.gpu.api.Gpu;
import com.sixik.gpu.api.annotations.DeviceFunction;
import com.sixik.gpu.api.annotations.Kernel;
import com.sixik.gpu.api.annotations.Local;
import com.sixik.gpu.api.annotations.Private;
import com.sixik.gpu.api.annotations.Struct;
import com.sixik.gpu.api.annotations.WorkGroup;
import com.sixik.gpu.api.types.GlobalLongPtr;
import com.sixik.gpu.api.types.LocalIntPtr;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.NoiseKernel;

/** Minimal device-library contracts required by DFC memoization, certified math and surface packing. */
public final class PrototypeKernels {
    /** Bindings.table input; repeated contents must occupy constant memory only once. */
    public static final int[] WEIGHTS = {1, 2, 3, 4};
    /** Duplicate table used to verify ABI constant-memory accounting. */
    public static final int[] OTHER_WEIGHTS = {1, 2, 3, 4};

    /** Prevents instantiation. */
    private PrototypeKernels() {}

    /** Value result that can represent a certified value and its error without reference mutation. */
    @Struct
    public static final class Value {
        /** Computed binary64 value. */
        public double value;
        /** Binary64 error or auxiliary result. */
        public double error;

        /** Initializes a zero value for host-side tools. */
        public Value() {}

        /**
         * Constructs an independent value result.
         * @param value computed value
         * @param error auxiliary result
         */
        public Value(double value, double error) {
            this.value = value;
            this.error = error;
        }
    }

    /**
     * Exercises a struct result, global pointer offset, private scratch and explicit FMA.
     * @param input source array, read at base
     * @param base source element index
     * @param memo work-item-private scratch with two elements
     * @return value containing the input and its explicit fused square-plus-one
     */
    @DeviceFunction
    static Value evaluate(com.sixik.gpu.api.types.GlobalDoublePtr input, int base, @Private double[] memo) {
        memo[0] = input.get(base);
        memo[1] = Math.fma(memo[0], memo[0], 1.0);
        return new Value(memo[0], memo[1]);
    }

    /**
     * Computes reference values through a static Java device library.
     * @param out result array
     * @param input array with one leading sentinel
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void values(double[] out, double[] input) {
        int i = Gpu.getGlobalId(0);
        if (i < out.length) {
            double[] memo = new double[2];
            Value result = evaluate(com.sixik.gpu.api.types.GlobalDoublePtr.of(input, 1), i, memo);
            out[i] = result.value + result.error + memo.length;
        }
    }

    /**
     * Reads a local array in a helper to verify its explicit parameter address space.
     * @param key work-group-shared key table
     * @param slot table index
     * @return key at the slot
     */
    @DeviceFunction
    static int localKey(@Local int[] key, int slot) {
        return key[slot];
    }

    /**
     * Inserts conflicting keys with real CAS; all lanes participate in both barriers.
     * @param out chosen key for each work-item
     * @param wins one counter per work-group, incremented only by the successful inserter
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    @WorkGroup(x = 16)
    public static void localCas(int[] out, int[] wins) {
        @Local int[] key = new int[1];
        int local = Gpu.getLocalId(0);
        int group = Gpu.getGroupId(0);
        if (local == 0) {
            key[0] = -1;
        }
        Gpu.barrier();
        int old = Gpu.atomicCmpxchg(LocalIntPtr.of(key, 0), -1, local);
        if (old == -1) {
            Gpu.atomicAdd(com.sixik.gpu.api.types.GlobalIntPtr.of(wins, group), 1);
        }
        Gpu.barrier();
        out[Gpu.getGlobalId(0)] = localKey(key, 0);
    }

    /**
     * Adds with a CAS loop, requiring only base 64-bit atomics.
     * @param total shared atomic accumulator, initially zero
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void longCas(long[] total) {
        // Atomic load via CAS avoids mixing a non-atomic read with concurrent writes.
        long old = Gpu.atomicCmpxchg(GlobalLongPtr.of(total, 0), 0L, 0L);
        while (true) {
            long seen = Gpu.atomicCmpxchg(GlobalLongPtr.of(total, 0), old, old + 1L);
            if (seen == old) {
                break;
            }
            old = seen;
        }
    }

    /**
     * Reads both bindings without reading out.length, verifying unconditional array LENGTH emission.
     * @param out results, at least the launch size
     */
    @Kernel
    public static void constants(int[] out) {
        int i = Gpu.getGlobalId(0);
        out[i] = WEIGHTS[i & 3] + OTHER_WEIGHTS[i & 3];
    }

    /**
     * Intentionally incompatible parameter used by a frontend diagnostic test.
     * @param input global array
     * @return its first element
     */
    @DeviceFunction
    static int globalFirst(int[] input) {
        return input[0];
    }

    /**
     * Intentionally passes private memory to a global helper.
     * @param out one result element
     */
    @Kernel
    public static void wrongSpace(int[] out) {
        int[] memo = new int[1];
        out[0] = globalFirst(memo);
    }

    /**
     * Exercises an FP64 noise root followed by a binary32 spline, as in DFC terrain graphs.
     * @param out spline outputs, one per sample
     * @param xyz integer block coordinates in X/Y/Z triples
     * @param permutation concatenated octave permutation tables
     * @param octaves packed octave parameters
     * @param firstCount first bank octave count
     * @param count total octave count
     * @param factor NormalNoise output factor
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void density(double[] out, int[] xyz, byte[] permutation, double[] octaves, int firstCount, int count, double factor) {
        int i = Gpu.getGlobalId(0);
        if (i < out.length) {
            double noise = NoiseKernel.normal(permutation, octaves, firstCount, count, factor,
                (double) xyz[i * 3] * 0.1, (double) xyz[i * 3 + 1] * 0.2, (double) xyz[i * 3 + 2] * 0.1);
            out[i] = (double) NoiseKernel.spline((float) noise, -0.5f, 0.75f, -0.25f, 1.0f, 0.0f, 0.5f);
        }
    }

    /**
     * Exercises the optimizer's fp=contract rewrite when the selected device has hardware FMA.
     * @param out output values
     * @param x multiplicands
     * @param y multiplicands
     * @param z addends
     */
    @Kernel(compilationProperties = "fp=contract;opt=2")
    public static void contract(float[] out, float[] x, float[] y, float[] z) {
        int i = Gpu.getGlobalId(0);
        if (i < out.length) {
            float product = x[i] * y[i];
            out[i] = product + z[i];
        }
    }
}
