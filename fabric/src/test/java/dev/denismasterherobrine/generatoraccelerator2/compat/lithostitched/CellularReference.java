package dev.denismasterherobrine.generatoraccelerator2.compat.lithostitched;

import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.ExternSamplers;

/** Test bridge to the unchanged, previously object-validated cellular implementations and legacy OpenCL. */
public final class CellularReference {
    /** Prevents construction. */
    private CellularReference() {}
    /** @param form sampler parameters @param x X @param y Y @param z Z @return original CPU result */
    public static double sample(ExternSamplers.GpuForm form, double x, double y, double z) {
        return form.kind() == 1 ? FastNoiseGpu.cellular(form.ints(), form.floats(), form.table(), x, y, z)
            : LithostitchedCellular.sample(form.ints(), (int) x, (int) y, (int) z);
    }
    /** @return original CL library and its two raw test entries */
    public static String source() {
        return "#pragma OPENCL EXTENSION cl_khr_fp64 : enable\n#pragma OPENCL FP_CONTRACT OFF\n" + FastNoiseGpu.CL + LithostitchedCellular.CL;
    }
    /** Registers the unchanged manual libraries for tests which construct IR without the mod's compatibility bootstrap. */
    public static void registerSources() {
        ExternSamplers.addGpuSource(FastNoiseGpu.CL);
        ExternSamplers.addGpuSource(LithostitchedCellular.CL);
    }
}
