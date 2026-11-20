package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.BlendedSpec;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Packed primitive tables used by JavaToGpu density kernels. */
public final class GpuNoiseTables {
    /**
     * Per-spec offsets and octave counts in the packed arrays.
     * @param permutationOffset first expanded permutation, in bytes
     * @param octaveOffset first octave record, in doubles
     * @param firstCount number of live first-bank octaves
     * @param octaveCount total number of live octaves in both banks
     * @param valueFactor outer NormalNoise normalization multiplier
     */
    public record Spec(int permutationOffset, int octaveOffset, int firstCount, int octaveCount, double valueFactor) {}

    /** Concatenated expanded permutations, 512 unsigned bytes per live octave; one zero byte when empty. */
    private final byte[] permutations;
    /** Normal six-double octave records followed by blended headers/banks; one zero double when both tables are empty. */
    private final double[] octaves;
    /** Immutable spec descriptors in original NoiseSpec index order. */
    private final List<Spec> specs;
    /** First double of each BlendedNoise record: five parameters followed by forty (permutation offset,xo,yo,zo) records. */
    private final List<Integer> blendedOffsets;

    /**
     * Takes ownership of freshly packed arrays, copying only the descriptor list.
     * @param permutations expanded permutation bytes
     * @param octaves packed octave doubles
     * @param specs per-spec offsets and counts
     * @param blendedOffsets blended record header offsets, in doubles
     */
    private GpuNoiseTables(byte[] permutations, double[] octaves, List<Spec> specs, List<Integer> blendedOffsets) {
        this.permutations = permutations;
        this.octaves = octaves;
        this.specs = List.copyOf(specs);
        this.blendedOffsets = List.copyOf(blendedOffsets);
    }

    /**
     * Packs live octave permutations and their six-double records in spec order during world preparation.
     * @param source original noise specs, non-null; may be empty
     * @return independent primitive tables; arrays have at least one element for OpenCL buffer allocation
     * @throws IllegalArgumentException if a permutation is not a 512-element expanded table
     */
    public static GpuNoiseTables pack(List<NoiseSpec> source) {
        return pack(source, List.of());
    }

    /**
     * Packs NormalNoise and BlendedNoise into independently indexed records sharing the same primitive buffers.
     * @param source NormalNoise descriptors in CPU index order
     * @param blended BlendedNoise descriptors in CPU index order
     * @return immutable table descriptors and defensively copied data accessors
     * @throws IllegalArgumentException if a live permutation is not expanded to 512 entries
     */
    public static GpuNoiseTables pack(List<NoiseSpec> source, List<BlendedSpec> blended) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(blended, "blended");
        ByteArrayOutputStream permutationBytes = new ByteArrayOutputStream();
        List<Double> octaveValues = new ArrayList<>();
        List<Spec> specs = new ArrayList<>(source.size());
        for (NoiseSpec spec : source) {
            int permutationOffset = permutationBytes.size();
            int octaveOffset = octaveValues.size();
            append(spec.first, permutationBytes, octaveValues);
            int firstCount = spec.first.count;
            append(spec.second, permutationBytes, octaveValues);
            specs.add(new Spec(permutationOffset, octaveOffset, firstCount,
                spec.first.count + spec.second.count, spec.valueFactor));
        }
        List<Integer> blendedOffsets = new ArrayList<>(blended.size());
        for (BlendedSpec spec : blended) {
            blendedOffsets.add(octaveValues.size());
            octaveValues.add(spec.xzMultiplier); octaveValues.add(spec.yMultiplier);
            octaveValues.add(spec.xzFactor); octaveValues.add(spec.yFactor); octaveValues.add(spec.smearScaleMultiplier);
            appendBlended(spec.mainPerm, spec.mainXo, spec.mainYo, spec.mainZo, permutationBytes, octaveValues);
            appendBlended(spec.minPerm, spec.minXo, spec.minYo, spec.minZo, permutationBytes, octaveValues);
            appendBlended(spec.maxPerm, spec.maxXo, spec.maxYo, spec.maxZo, permutationBytes, octaveValues);
        }
        byte[] permutations = permutationBytes.toByteArray();
        if (permutations.length == 0) permutations = new byte[1];
        double[] octaves = new double[Math.max(1, octaveValues.size())];
        for (int i = 0; i < octaveValues.size(); i++) {
            octaves[i] = octaveValues.get(i);
        }
        return new GpuNoiseTables(permutations, octaves, specs, blendedOffsets);
    }

    /**
     * Appends a fixed-size blended bank, retaining null octave positions as offset -1.
     * @param permutations CPU permutation per octave, null when absent
     * @param xo X offsets
     * @param yo Y offsets
     * @param zo Z offsets
     * @param bytes concatenated unsigned permutations
     * @param values packed double records
     */
    private static void appendBlended(int[][] permutations, double[] xo, double[] yo, double[] zo,
                                      ByteArrayOutputStream bytes, List<Double> values) {
        for (int i = 0; i < permutations.length; i++) {
            if (permutations[i] == null) values.add(-1.0);
            else {
                values.add((double) bytes.size());
                if (permutations[i].length != 512) throw new IllegalArgumentException("BlendedNoise permutation must contain 512 values");
                for (int value : permutations[i]) bytes.write(value);
            }
            values.add(xo[i]); values.add(yo[i]); values.add(zo[i]);
        }
    }

    /**
     * Appends one bank's live octaves in vanilla accumulation order.
     * @param source compact CPU bank
     * @param permutations destination byte stream
     * @param octaves destination six-double records
     * @throws IllegalArgumentException if an expanded permutation has the wrong size
     */
    private static void append(NoiseSpec.Perlin source, ByteArrayOutputStream permutations, List<Double> octaves) {
        for (int i = 0; i < source.count; i++) {
            int[] permutation = source.perm[i];
            if (permutation.length != 512) {
                throw new IllegalArgumentException("ImprovedNoise expanded permutation must contain 512 values");
            }
            for (int value : permutation) {
                permutations.write(value);
            }
            octaves.add(source.xo[i]);
            octaves.add(source.yo[i]);
            octaves.add(source.zo[i]);
            octaves.add(source.amp[i]);
            octaves.add(source.inputFactor[i]);
            octaves.add(source.valueFactor[i]);
        }
    }

    /** @return copied concatenated 512-byte expanded permutations */
    public byte[] permutations() {
        return permutations.clone();
    }

    /** @return copied six-double octave records */
    public double[] octaves() {
        return octaves.clone();
    }

    /** @return immutable per-spec offsets and counts */
    public List<Spec> specs() {
        return specs;
    }

    /** @return immutable double-buffer offsets of BlendedNoise records in CPU spec order */
    public List<Integer> blendedOffsets() {
        return blendedOffsets;
    }
}
