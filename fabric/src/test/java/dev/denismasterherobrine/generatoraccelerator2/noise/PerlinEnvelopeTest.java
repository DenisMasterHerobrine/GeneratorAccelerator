package dev.denismasterherobrine.generatoraccelerator2.noise;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Where {@link FusedNoise#BOUND} and {@link FusedNoise#SMEARED_BOUND} come from, and that the kernel stays within them.
 *
 * <p>A corner's gradient term is at most the sum of the two largest distances to that corner. The fade weights are a probability
 * over the corners, independent per axis. At fraction {@code t} in {@code [0, 1/2]} the near corner (distance {@code t}) has weight
 * {@code 1 - fade(t)} and the far corner (distance {@code 1 - t}) has weight {@code fade(t)}. A fraction above 1/2 is the mirror
 * image. So the noise is at most the expected sum of the two largest of three independent distances. Over a bin {@code [l, u]} of
 * fractions, the distances {@code u} and {@code 1 - l} with weight {@code fade(u)} on the far one are at least the true ones in
 * distribution, and the sum of the two largest only grows with each distance. The largest expectation over all bins of 1/256 is
 * the bound. The three axes are alike, so sorted bins suffice.
 */
public class PerlinEnvelopeTest {
    private static final int BINS = 128;

    private static double fade(double t) {
        return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
    }

    @Test
    void theBoundsCoverTheEnvelope() {
        double[] near = new double[BINS];
        double[] far = new double[BINS];
        double[] weight = new double[BINS];
        for (int i = 0; i < BINS; i++) {
            near[i] = (i + 1) / 256.0;
            far[i] = 1.0 - i / 256.0;
            // rounded up: more weight on the larger distance only raises the expectation
            weight[i] = Math.min(1.0, fade(near[i]) * (1.0 + 1e-12) + 1e-15);
        }
        double plain = 0.0;
        for (int i = 0; i < BINS; i++) {
            for (int j = i; j < BINS; j++) {
                for (int k = j; k < BINS; k++) {
                    double e = 0.0;
                    for (int c = 0; c < 8; c++) {
                        double x = (c & 1) == 0 ? near[i] : far[i];
                        double y = (c & 2) == 0 ? near[j] : far[j];
                        double z = (c & 4) == 0 ? near[k] : far[k];
                        double p = ((c & 1) == 0 ? 1.0 - weight[i] : weight[i]) * ((c & 2) == 0 ? 1.0 - weight[j] : weight[j])
                            * ((c & 4) == 0 ? 1.0 - weight[k] : weight[k]);
                        e += p * (x + y + z - Math.min(x, Math.min(y, z)));
                    }
                    plain = Math.max(plain, e);
                }
            }
        }
        // the smeared y distance counts as 1 at both corners, whatever its fade weight
        double smeared = 0.0;
        for (int i = 0; i < BINS; i++) {
            for (int k = i; k < BINS; k++) {
                double e = 0.0;
                for (int c = 0; c < 4; c++) {
                    double x = (c & 1) == 0 ? near[i] : far[i];
                    double z = (c & 2) == 0 ? near[k] : far[k];
                    double p = ((c & 1) == 0 ? 1.0 - weight[i] : weight[i]) * ((c & 2) == 0 ? 1.0 - weight[k] : weight[k]);
                    e += p * (1.0 + Math.max(x, z));
                }
                smeared = Math.max(smeared, e);
            }
        }
        System.out.println(String.format(Locale.ROOT, "PerlinEnvelopeTest: envelope %.6f (bound %.4f), smeared %.6f (bound %.4f)",
            plain, FusedNoise.BOUND, smeared, FusedNoise.SMEARED_BOUND));
        assertTrue(plain * (1.0 + 1e-9) <= FusedNoise.BOUND, "plain envelope " + plain);
        assertTrue(smeared * (1.0 + 1e-9) <= FusedNoise.SMEARED_BOUND, "smeared envelope " + smeared);
        assertTrue(FusedNoise.BOUND < 1.05 && FusedNoise.SMEARED_BOUND < 1.54, "the bounds stay tight");
    }

    /** Random permutations, offsets and points: the kernel stays within the bounds, with and without the smear. */
    @Test
    void theKernelStaysWithinTheBounds() {
        Random random = new Random(42);
        double plain = 0.0;
        double smeared = 0.0;
        // -Dga2.fuzz=full samples 40 tables of 200,000 points. The default is a sample that takes under a second
        boolean full = "full".equals(System.getProperty("ga2.fuzz"));
        for (int table = 0; table < (full ? 40 : 6); table++) {
            byte[] p = new byte[256];
            for (int i = 0; i < 256; i++) {
                p[i] = (byte) i;
            }
            for (int i = 255; i > 0; i--) {
                int j = random.nextInt(i + 1);
                byte t = p[i];
                p[i] = p[j];
                p[j] = t;
            }
            int[] perm = FusedNoise.expand(p);
            double xo = random.nextDouble() * 256.0, yo = random.nextDouble() * 256.0, zo = random.nextDouble() * 256.0;
            for (int i = 0; i < (full ? 200_000 : 40_000); i++) {
                double x = (random.nextDouble() - 0.5) * 2000.0, y = (random.nextDouble() - 0.5) * 2000.0, z = (random.nextDouble() - 0.5) * 2000.0;
                plain = Math.max(plain, Math.abs(FusedNoise.noise(perm, xo, yo, zo, x, y, z)));
                // vanilla's smear: yScale from 684.4 down to 0.02, yMax the unshifted y
                double yScale = 684.412 * Math.scalb(1.0, -random.nextInt(16));
                double v = Math.abs(FusedNoise.noiseY(perm, xo, yo, zo, x, y, z, yScale, y));
                smeared = Math.max(smeared, v);
                assertTrue(v <= FusedNoise.SMEARED_BOUND + 1.1E-7 * yScale, "smeared noise " + v + " at yScale " + yScale);
            }
        }
        assertTrue(plain <= FusedNoise.BOUND, "noise reached " + plain);
        System.out.println(String.format(Locale.ROOT, "PerlinEnvelopeTest: the kernel reached %.4f, smeared %.4f", plain, smeared));
    }
}
