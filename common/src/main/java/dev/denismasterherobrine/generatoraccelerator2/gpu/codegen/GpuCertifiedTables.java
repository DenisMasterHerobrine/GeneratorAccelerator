package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import java.util.Arrays;

/** Binary32 tables for certified noise, independent of Minecraft objects and legacy OpenCL layout. */
final class GpuCertifiedTables {
    /** Nine floats per NormalNoise octave: amplitude, value factor, input factor and three split offsets. */
    static final int OCTAVE = 9;
    /** Twelve split header floats and forty permutation-offset/split-offset records per blended noise. */
    static final int BLENDED = 12 + 40 * 7;
    /** First blended record in the float table, after all normal octave records. */
    final int blendedBase;
    /** Noise floats; spline records are appended during lowering. */
    final float[] values;

    /**
     * Converts normal/blended packed doubles to explicit float-float records in the original operation order.
     * @param noise packed independent noise descriptors
     * @throws IllegalArgumentException when an octave input factor is not exactly representable in binary32
     */
    GpuCertifiedTables(GpuNoiseTables noise) {
        double[] source = noise.octaves();
        int octaves = noise.specs().stream().mapToInt(GpuNoiseTables.Spec::octaveCount).sum();
        blendedBase = Math.multiplyExact(octaves, OCTAVE);
        values = new float[Math.max(1, Math.addExact(blendedBase, Math.multiplyExact(noise.blendedOffsets().size(), BLENDED)))];
        for (int i = 0; i < octaves; i++) {
            int d = i * 6, f = i * OCTAVE;
            values[f] = (float) source[d + 3]; values[f + 1] = (float) source[d + 5]; values[f + 2] = (float) source[d + 4];
            if ((double) values[f + 2] != source[d + 4]) throw new IllegalArgumentException("Certified noise input factor is not a float");
            for (int axis = 0; axis < 3; axis++) split(source[d + axis], values, f + 3 + axis * 2);
        }
        for (int b = 0; b < noise.blendedOffsets().size(); b++) {
            int d = noise.blendedOffsets().get(b), f = blendedBase + b * BLENDED;
            double smear = source[d + 1] * source[d + 4];
            double[] parameters = {source[d], source[d + 1], source[d + 2], source[d + 3], smear, smear / source[d + 3]};
            for (int j = 0; j < parameters.length; j++) split(parameters[j], values, f + 2 * j);
            for (int j = 0; j < 40; j++) {
                values[f + 12 + j * 7] = Float.intBitsToFloat((int) source[d + 5 + j * 4]);
                for (int axis = 0; axis < 3; axis++) split(source[d + 6 + j * 4 + axis], values, f + 13 + j * 7 + axis * 2);
            }
        }
    }

    /**
     * @param value source double
     * @param output destination float records
     * @param offset first of two floats
     */
    private static void split(double value, float[] output, int offset) {
        output[offset] = (float) value; output[offset + 1] = (float) (value - (double) output[offset]);
    }

    /**
     * @param splines packed spline records
     * @return new float table containing noise followed by splines
     */
    float[] append(float[] splines) {
        float[] result = Arrays.copyOf(values, values.length + splines.length);
        System.arraycopy(splines, 0, result, values.length, splines.length);
        return result;
    }
}
