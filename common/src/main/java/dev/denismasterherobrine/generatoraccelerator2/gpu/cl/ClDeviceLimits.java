package dev.denismasterherobrine.generatoraccelerator2.gpu.cl;

/**
 * OpenCL limits used before building generated programs.
 *
 * @param localMemoryBytes local memory available per work-group, in bytes
 * @param constantMemoryBytes maximum constant buffer size, in bytes
 * @param singleFpConfig device's CL_DEVICE_SINGLE_FP_CONFIG bitmask
 * @param doubleFpConfig device's CL_DEVICE_DOUBLE_FP_CONFIG bitmask
 * @param maxWorkGroupSize maximum number of work-items in a work-group
 * @param maxParameterBytes maximum total kernel argument size, in bytes
 */
public record ClDeviceLimits(long localMemoryBytes, long constantMemoryBytes, long singleFpConfig, long doubleFpConfig,
                             long maxWorkGroupSize, long maxParameterBytes) {
    /** Bit of CL_DEVICE_SINGLE_FP_CONFIG for correctly rounded float division and square root. */
    private static final long CORRECTLY_ROUNDED_DIVIDE_SQRT = 1L << 7;
    /** Bit of CL_DEVICE_SINGLE_FP_CONFIG for native single-precision fused multiply-add. */
    private static final long SINGLE_FP_FMA = 1L << 5;
    /** Bit of CL_DEVICE_DOUBLE_FP_CONFIG for native double-precision fused multiply-add. */
    private static final long DOUBLE_FP_FMA = 1L << 5;

    /** @return whether exact float division and square root are supported */
    public boolean exactDivideSqrt() {
        return (singleFpConfig & CORRECTLY_ROUNDED_DIVIDE_SQRT) != 0;
    }

    /** @return whether the device advertises an IEEE-style single-precision fused multiply-add */
    public boolean fmaF32() {
        return (singleFpConfig & SINGLE_FP_FMA) != 0;
    }

    /** @return whether the device advertises an IEEE-style double-precision fused multiply-add */
    public boolean fmaF64() {
        return (doubleFpConfig & DOUBLE_FP_FMA) != 0;
    }
}
