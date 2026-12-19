package dev.denismasterherobrine.generatoraccelerator2.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.compat.lithostitched.LithostitchedFunctions;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.DfcHooks;
import dev.denismasterherobrine.generatoraccelerator2.mixin.aquifer.FluidStatusAccessor;
import dev.denismasterherobrine.generatoraccelerator2.mixin.gpu.AquiferStatusInvoker;
import dev.worldgen.lithostitched.impl.worldgen.densityfunction.ShiftDensityFunction;
import java.lang.reflect.Field;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The two router functions a chunk without a NoiseChunk evaluates on the CPU ({@link GpuTerrain}): the barrier noise at a carver's blocks,
 * and the surface level beyond the chunk. In a NoiseChunk, a {@code flat_cache} in them answers with its quart's value. The GPU's data is
 * made from the NoiseChunk here, so the test needs no GPU.
 */
public class GpuTerrainTest {
    private static HolderGetter<NormalNoise.NoiseParameters> noises;
    private static NoiseGeneratorSettings overworld;

    @BeforeAll
    static void setUp() {
        LithostitchedFunctions.register();
        HolderLookup.Provider lookup = VanillaRegistries.createLookup();
        noises = lookup.lookupOrThrow(Registries.NOISE);
        overworld = lookup.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD).value();
    }

    private static final Aquifer.FluidPicker PICKER = (x, y, z) -> y < -54 ? new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState())
        : new Aquifer.FluidStatus(63, Blocks.WATER.defaultBlockState());

    private static DensityFunction k(double v) {
        return DensityFunctions.constant(v);
    }

    private static NoiseGeneratorSettings settings(DensityFunction barrier, DensityFunction levels) {
        NoiseRouter r = overworld.noiseRouter();
        NoiseRouter router = new NoiseRouter(barrier != null ? barrier : r.barrierNoise(), r.fluidLevelFloodednessNoise(), r.fluidLevelSpreadNoise(), r.lavaNoise(), r.temperature(),
            r.vegetation(), r.continents(), r.erosion(), r.depth(), r.ridges(), levels != null ? levels : r.preliminarySurfaceLevel(), r.finalDensity(), r.veinToggle(),
            r.veinRidged(), r.veinGap());
        return new NoiseGeneratorSettings(overworld.noiseSettings(), overworld.defaultBlock(), overworld.defaultFluid(), router, overworld.surfaceRule(), List.of(), 63, false, true,
            false, false);
    }

    private static NoiseChunk chunk(RandomState state, NoiseGeneratorSettings settings, int cx, int cz) {
        NoiseChunk[] out = new NoiseChunk[1];
        DfcHooks.runVanilla(() -> out[0] = new NoiseChunk(4, state, cx * 16, cz * 16, settings.noiseSettings(), DensityFunctions.BeardifierMarker.INSTANCE, settings, PICKER,
            Blender.empty()));
        return out[0];
    }

    private static int skipSamplingAboveY(Aquifer aquifer) {
        try {
            Field f = Aquifer.NoiseBasedAquifer.class.getDeclaredField("skipSamplingAboveY");
            f.setAccessible(true);
            return f.getInt(aquifer);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** The chunk's data as the GPU gives it, read from a NoiseChunk. */
    private static GpuTerrain terrain(RandomState state, NoiseGeneratorSettings settings, NoiseChunk chunk, int cx, int cz, boolean levelsElsewhere) {
        int minY = settings.noiseSettings().minY(), height = settings.noiseSettings().height();
        int minGridY = Math.floorDiv(minY, 12) - 1, cells = (Math.floorDiv(minY + height, 12) + 1 - minGridY + 1) * 9;
        int[] data = new int[2 * cells + 27];
        for (int c = 0; c < cells; c++) {
            int ii = c % 3, t = c / 3, kk = t % 3, jj = t / 3, gx = cx - 1 + ii, gy = minGridY + jj, gz = cz - 1 + kk;
            RandomSource r = state.aquiferRandom().at(gx, gy, gz);
            int ox = r.nextInt(10), oy = r.nextInt(9), oz = r.nextInt(10);
            var s = (FluidStatusAccessor) (Object) GpuTerrain.statusOf((AquiferStatusInvoker) chunk.aquifer(), gx, gy, gz, BlockPos.asLong(gx * 16 + ox, gy * 12 + oy, gz * 16 + oz));
            data[2 * c] = s.ga2$fluidLevel();
            data[2 * c + 1] = (s.ga2$fluidType().is(Blocks.LAVA) ? 1 : 0) | ox << 8 | oy << 12 | oz << 16;
        }
        for (int q = 0; q < 25; q++) {
            data[2 * cells + q] = chunk.preliminarySurfaceLevel((cx * 4 + q / 5) << 2, (cz * 4 + q % 5) << 2);
        }
        data[2 * cells + 25] = skipSamplingAboveY(chunk.aquifer());
        var spec = new GpuTerrain.Spec(cells, minGridY, minY, height, settings.noiseSettings().getCellHeight(), settings.defaultFluid(), PICKER, state.router().barrierNoise(),
            state.router().preliminarySurfaceLevel(), levelsElsewhere);
        return new GpuTerrain(spec, data, cx, cz);
    }

    @Test
    void carversReadTheQuartsBarrierNoise() {
        DensityFunction flat = DensityFunctions.flatCache(DensityFunctions.noise(noises.getOrThrow(Noises.EROSION), 40.0, 0.0));
        DensityFunction readsY = DensityFunctions.flatCache(DensityFunctions.noise(noises.getOrThrow(Noises.TEMPERATURE), 30.0, 25.0));
        List<DensityFunction> barriers = List.of(overworld.noiseRouter().barrierNoise(), DensityFunctions.mul(k(3.0), flat), DensityFunctions.mul(k(3.0), readsY),
            new ShiftDensityFunction(DensityFunctions.mul(k(3.0), readsY), k(5.0), k(2.0), k(-6.0)));
        for (int b = 0; b < barriers.size(); b++) {
            NoiseGeneratorSettings settings = settings(barriers.get(b), null);
            RandomState state = RandomState.create(settings, noises, 1234567L);
            long blocks = 0, atTheBlock = 0;
            for (int[] at : new int[][] { { 0, 0 }, { -7, 12 }, { 300, -41 } }) {
                int cx = at[0], cz = at[1];
                NoiseChunk chunk = chunk(state, settings, cx, cz);
                Aquifer want = chunk.aquifer();
                GpuTerrain terrain = terrain(state, settings, chunk, cx, cz, false);
                Aquifer got = terrain.aquifer();
                for (int y = -52; y < 62; y++) {
                    for (int i = 0; i < 256; i++) {
                        var pos = new DensityFunction.SinglePointContext(cx * 16 + (i & 15), y, cz * 16 + (i >> 4));
                        String where = "barrier " + b + " at " + pos.blockX() + ", " + y + ", " + pos.blockZ();
                        assertEquals(want.computeSubstance(pos, 0.0), got.computeSubstance(pos, 0.0), where);
                        assertEquals(want.shouldScheduleFluidUpdate(), got.shouldScheduleFluidUpdate(), where);
                        atTheBlock += terrain.barrier().compute(pos) != state.router().barrierNoise().compute(pos) ? 1 : 0;
                        blocks++;
                    }
                }
            }
            System.out.println("[GpuTerrainTest] barrier " + b + ": " + blocks + " blocks as the NoiseChunk's aquifer gives them; " + atTheBlock + " where the function itself differs");
            assertEquals(b == 0, atTheBlock == 0);
        }
    }

    @Test
    void levelsBeyondTheChunkMatchTheNoiseChunk() {
        DensityFunction gradient = DensityFunctions.yClampedGradient(-64, 320, 3.0, -3.0);
        DensityFunction t = DensityFunctions.noise(noises.getOrThrow(Noises.TEMPERATURE), 30.0, 5.0);
        DensityFunction e = DensityFunctions.noise(noises.getOrThrow(Noises.EROSION), 30.0, 9.0);
        // a flat cache at another column, next to a cache_2d, which keeps the first value of a walk
        DensityFunction density = DensityFunctions.add(gradient, DensityFunctions.add(new ShiftDensityFunction(DensityFunctions.flatCache(e), k(-9.0), k(0.0), k(5.0)),
            DensityFunctions.cache2d(t)));
        // the walk's start reads a flat cache elsewhere too
        DensityFunction top = DensityFunctions.add(k(300.0), DensityFunctions.mul(k(8.0), new ShiftDensityFunction(DensityFunctions.flatCache(e), k(6.0), k(0.0), k(-7.0))));
        NoiseGeneratorSettings settings = settings(null, DensityFunctions.findTopSurface(DensityFunctions.add(density, k(-0.390625)), top, -64, 8));
        RandomState state = RandomState.create(settings, noises, 7L);
        int beyond = 0;
        for (int[] at : new int[][] { { 0, 0 }, { -7, 12 } }) {
            int cx = at[0], cz = at[1];
            NoiseChunk chunk = chunk(state, settings, cx, cz);
            GpuTerrain terrain = terrain(state, settings, chunk, cx, cz, true);
            for (int qx = -8; qx < 14; qx++) {
                for (int qz = -8; qz < 14; qz++) {
                    int x = (cx * 4 + qx) << 2, z = (cz * 4 + qz) << 2;
                    int[] want = new int[1];
                    DfcHooks.runVanilla(() -> want[0] = chunk.preliminarySurfaceLevel(x, z));
                    assertEquals(want[0], terrain.preliminarySurfaceLevel(x, z), "level at " + x + ", " + z + " for chunk " + cx + ", " + cz);
                    beyond += qx < 0 || qz < 0 || qx > 4 || qz > 4 ? 1 : 0;
                }
            }
        }
        assertTrue(beyond > 0);
        System.out.println("[GpuTerrainTest] " + beyond + " levels beyond the chunk as the NoiseChunk walks them");
    }
}
