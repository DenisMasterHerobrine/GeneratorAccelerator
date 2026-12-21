package dev.denismasterherobrine.generatoraccelerator2.noise;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import java.util.Random;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.synth.ImprovedNoise;
import net.minecraft.world.level.levelgen.synth.PerlinNoise;
import org.slf4j.Logger;

/**
 * Whether the game's own noise still computes what GA2's copies compute. GA2 carries vanilla's Perlin noise in its own code
 * ({@link FusedNoise}) and evaluates whole octave sums with it, so those sums never call the game's noise classes. A mod that gives
 * the game another noise (Simply Improved Terrain rotates the noise's domain, for example) would lose it there.
 *
 * <p>The copies are compared with the game's methods by value, bit for bit, at fixed points. The same values mean the same noise, so
 * a mod that only makes vanilla's noise faster keeps GA2's copies in place, whatever way it changed the methods.
 */
public final class NoiseKernels {
    private NoiseKernels() {}

    private static final Logger LOGGER = Ga2Log.get("Compat");
    private static final int POINTS = 256;

    /** {@code ImprovedNoise.noise} and {@code PerlinNoise.wrap} compute what {@link FusedNoise} computes. */
    public static final boolean PERLIN = perlin();

    private static boolean perlin() {
        Random random = new Random(0x6A2L);
        for (int i = 0; i < POINTS; i++) {
            double v = (random.nextDouble() * 2.0 - 1.0) * (i % 4 == 0 ? 1.0E9 : 1.0E5);
            if (!same(PerlinNoise.wrap(v), FusedNoise.wrap(v))) {
                return foreign("PerlinNoise.wrap");
            }
        }
        ImprovedNoise noise = new ImprovedNoise(new LegacyRandomSource(0x6A2L));
        int[] perm = ((Ga2ImprovedNoise) (Object) noise).ga2$perm();
        for (int i = 0; i < POINTS; i++) {
            double x = (random.nextDouble() * 2.0 - 1.0) * 1000.0;
            double y = (random.nextDouble() * 2.0 - 1.0) * 1000.0;
            double z = (random.nextDouble() * 2.0 - 1.0) * 1000.0;
            if (!same(noise.noise(x, y, z), FusedNoise.noise(perm, noise.xo, noise.yo, noise.zo, x, y, z))) {
                return foreign("ImprovedNoise.noise");
            }
            double yScale = random.nextDouble() * 10.0;
            double yMax = random.nextDouble() * 4.0 - 1.0;
            if (!same(noise.noise(x, y, z, yScale, yMax), FusedNoise.noiseY(perm, noise.xo, noise.yo, noise.zo, x, y, z, yScale, yMax))) {
                return foreign("ImprovedNoise.noise with y scale");
            }
        }
        return true;
    }

    private static boolean foreign(String method) {
        LOGGER.info("{} computes another noise than vanilla's -> called as it is, no fused octaves, no GPU", method);
        return false;
    }

    /** The same double, bit for bit. */
    public static boolean same(double a, double b) {
        return Double.doubleToRawLongBits(a) == Double.doubleToRawLongBits(b);
    }
}
