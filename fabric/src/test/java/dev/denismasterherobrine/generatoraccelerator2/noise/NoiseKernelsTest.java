package dev.denismasterherobrine.generatoraccelerator2.noise;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.BlendedSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.EndIslandsSpec;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.synth.BlendedNoise;
import net.minecraft.world.level.levelgen.synth.PerlinNoise;
import org.junit.jupiter.api.Test;

/**
 * Another mod may replace the game's noise (Simply Improved Terrain), and GA2 then calls the game's methods. Without such a mod
 * nothing counts as replaced. The loops over the levels that GA2 runs for a replaced noise give vanilla's values on vanilla's levels.
 */
public class NoiseKernelsTest {
    @Test
    void vanillaNoiseIsNotForeign() {
        assertTrue(NoiseKernels.PERLIN, "vanilla's Perlin noise");
        assertFalse(BlendedSpec.foreign(), "vanilla's blended noise");
        assertTrue(EndIslandsSpec.Simplex.VANILLA, "vanilla's simplex noise");
    }

    @Test
    void perlinLevelsMatchTheFusedOctaves() throws ReflectiveOperationException {
        PerlinNoise noise = PerlinNoise.create(new LegacyRandomSource(17L), List.of(-7, -6, -4, -3, 0, 1));
        Method levels = levels(PerlinNoise.class);
        for (int i = 0; i < 4000; i++) {
            double x = (i * 37 % 1009 - 500) * 13.37, y = i % 384 - 64, z = (i * 91 % 2003 - 1000) * 7.77;
            double yScale = i % 3 == 0 ? 0.0 : 0.125 * (i % 5), yMax = i % 7 * 0.5;
            assertEquals(noise.getValue(x, y, z, yScale, yMax, false), (double) call(levels, noise, x, y, z, yScale, yMax, false), "point " + i);
        }
    }

    @Test
    void blendedLevelsMatchTheFusedOctaves() throws ReflectiveOperationException {
        BlendedNoise noise = new BlendedNoise(new LegacyRandomSource(99L), 0.25, 0.125, 80.0, 160.0, 8.0);
        Method levels = levels(BlendedNoise.class);
        for (int i = 0; i < 4000; i++) {
            DensityFunction.SinglePointContext at = new DensityFunction.SinglePointContext((i * 37 % 1009 - 500) * 211, i % 384 - 64, (i * 91 % 2003 - 1000) * 97);
            assertEquals(noise.compute(at), (double) call(levels, noise, at), "point " + i);
        }
    }

    private static Method levels(Class<?> type) {
        Method m = Arrays.stream(type.getDeclaredMethods()).filter(c -> c.getName().contains("ga2$levels")).findFirst().orElseThrow();
        m.setAccessible(true);
        return m;
    }

    private static Object call(Method m, Object target, Object... arguments) throws ReflectiveOperationException {
        try {
            return m.invoke(target, arguments);
        } catch (InvocationTargetException e) {
            throw new AssertionError(e.getCause());
        }
    }
}
