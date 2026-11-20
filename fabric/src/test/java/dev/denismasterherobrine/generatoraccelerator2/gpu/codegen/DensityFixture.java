package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

/**
 * Actual Minecraft noise and a DFC spline graph used as an independent oracle for the primitive GPU library.
 * @param spec CPU noise description
 * @param permutation concatenated unsigned octave tables
 * @param octaves six doubles per octave
 * @param xyz block coordinates in triples
 * @param expected DFC interpreter results at those coordinates
 */
public record DensityFixture(NoiseSpec spec, byte[] permutation, double[] octaves, int[] xyz, double[] expected) {
    /** @return deterministic samples including octave wrap boundaries, negative coordinates and world-border distances */
    public static DensityFixture create() {
        var spec = NoiseSpec.of(NormalNoise.create(new XoroshiroRandomSource(42L), -4, 1.0, 0.0, 0.5));
        int count = spec.first.count + spec.second.count;
        byte[] permutation = new byte[count * 512];
        double[] octaves = new double[count * 6];
        int at = 0;
        for (var bank : List.of(spec.first, spec.second)) {
            for (int i = 0; i < bank.count; i++, at++) {
                for (int j = 0; j < 512; j++) permutation[at * 512 + j] = (byte) bank.perm[i][j];
                int d = at * 6;
                octaves[d] = bank.xo[i]; octaves[d + 1] = bank.yo[i]; octaves[d + 2] = bank.zo[i];
                octaves[d + 3] = bank.amp[i]; octaves[d + 4] = bank.inputFactor[i]; octaves[d + 5] = bank.valueFactor[i];
            }
        }
        var root = root(spec);
        var oracle = new dev.denismasterherobrine.generatoraccelerator2.dfc.program.Interpreter(List.of(spec), List.of());
        int[] xyz = new int[257 * 3];
        double[] expected = new double[257];
        int[] boundaries = {0, 1, -1, 16777215, 16777216, 16777217, 29999999, -29999999, -16777217};
        Random random = new Random(3003L);
        for (int i = 0; i < expected.length; i++) {
            int x = i < boundaries.length ? boundaries[i] : random.nextInt(60000001) - 30000000;
            int y = random.nextInt(4096) - 2048;
            int z = i < boundaries.length ? -x : random.nextInt(60000001) - 30000000;
            xyz[3 * i] = x; xyz[3 * i + 1] = y; xyz[3 * i + 2] = z;
            expected[i] = oracle.eval(root, new DensityFunction.SinglePointContext(x, y, z));
        }
        return new DensityFixture(spec, permutation, octaves, xyz, expected);
    }

    /** @return the exact two-knot FP64-noise to FP32-spline probe used by this fixture */
    public Node root() {
        return root(spec);
    }

    /** @return a small ordered DFC graph covering noise, shifts, arithmetic, range choice and spline lowering */
    public Map<String, Node> roots() {
        double max = spec.maxValue;
        Node spline = root();
        Node noise = new Node.Noise(0, 0.1, 0.2, max);
        Node shifted = new Node.ShiftedNoise(new Node.MulOrAdd(false, noise, 0.125, noise.min() + 0.125, noise.max() + 0.125),
            new Node.YGradient(-64, 320, -1.0, 1.0), new Node.Const(0.25), 0.1, 0.2, 0, max);
        Node branch = new Node.RangeChoice(noise, -0.1, 0.1,
            new Node.Mapped(Node.MappedType.SQUEEZE, new Node.MulOrAdd(true, noise, 2.0, noise.min() * 2.0, noise.max() * 2.0), -1.0, 1.0),
            new Node.Clamp(new Node.Mapped(Node.MappedType.ABS, shifted, 0.0, max), 0.0, 1.0), -1.0, 1.0);
        Node combined = new Node.Ap2(Node.Ap2Type.ADD, spline, branch, spline.min() - 1.0, spline.max() + 1.0);
        Map<String, Node> roots = new LinkedHashMap<>();
        roots.put("density", spline);
        roots.put("shifted", shifted);
        roots.put("branch", branch);
        roots.put("combined", combined);
        return roots;
    }

    private static Node root(NoiseSpec spec) {
        var noise = new Node.Noise(0, 0.1, 0.2, spec.maxValue);
        return new Node.Spline(new Node.SplineMulti(noise, new float[]{-0.5f, 0.75f},
            List.of(new Node.SplineConst(-0.25f), new Node.SplineConst(1.0f)), new float[]{0.0f, 0.5f}),
            Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY);
    }
}
