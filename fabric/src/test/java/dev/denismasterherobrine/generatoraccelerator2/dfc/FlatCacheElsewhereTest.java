package dev.denismasterherobrine.generatoraccelerator2.dfc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.compat.lithostitched.LithostitchedFunctions;
import dev.denismasterherobrine.generatoraccelerator2.dfc.codegen.FlatGrid;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.DfcHooks;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.Ga2RandomState;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.ProgramSet;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.SurfaceLevels;
import dev.denismasterherobrine.generatoraccelerator2.mixin.gpu.NoiseChunkSamplerInvoker;
import dev.worldgen.lithostitched.impl.LithostitchedInternalHooks;
import dev.worldgen.lithostitched.impl.worldgen.densityfunction.CellularDensityFunction;
import dev.worldgen.lithostitched.impl.worldgen.densityfunction.CellularDensityFunction.CellCondition;
import dev.worldgen.lithostitched.impl.worldgen.densityfunction.CellularDensityFunction.GridDimensions;
import dev.worldgen.lithostitched.impl.worldgen.densityfunction.CellularDensityFunction.ReturnType;
import dev.worldgen.lithostitched.impl.worldgen.densityfunction.ShiftDensityFunction;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.InclusiveRange;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Functions that read a {@code flat_cache} at another position than their own: Lithostitched's {@code shift}, and the cell condition of
 * its {@code cellular} (stand-ins with the mod's class names and code). Inside a chunk's grid, vanilla's wrapper answers from the stored
 * quart corner. Outside, it asks its function at the position itself. So a value can depend on the chunk that asks.
 *
 * <p>Each function goes into the interpolated and the per-block part of a small router, and into its surface levels. A patch of
 * neighbouring chunks is then generated on one world, so the chunks share border columns and surface levels wherever GA2 lets them.
 * Every corner, cell value and level must be vanilla's.
 */
public class FlatCacheElsewhereTest {
    private static HolderGetter<NormalNoise.NoiseParameters> noises;
    private static NoiseGeneratorSettings overworld;

    @BeforeAll
    static void setUp() {
        LithostitchedFunctions.register();
        LithostitchedInternalHooks.WORLD_SEED = 987654321L;
        HolderLookup.Provider lookup = VanillaRegistries.createLookup();
        noises = lookup.lookupOrThrow(Registries.NOISE);
        overworld = lookup.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD).value();
    }

    private static DensityFunction noise(ResourceKey<NormalNoise.NoiseParameters> key, double xz, double y) {
        return DensityFunctions.noise(noises.getOrThrow(key), xz, y);
    }

    private static DensityFunction k(double v) {
        return DensityFunctions.constant(v);
    }

    private static DensityFunction shift(DensityFunction input, double x, double y, double z) {
        return new ShiftDensityFunction(input, k(x), k(y), k(z));
    }

    private static DensityFunction cells(DensityFunction condition, double lo, double hi, int h, int v, float jitter, ReturnType type) {
        return DensityFunctions.mul(k(0.02), new CellularDensityFunction(Optional.of(new CellCondition(condition, new InclusiveRange<>(lo, hi), 90.0)),
            new GridDimensions(h, v), jitter, type, 77));
    }

    /** What a function's values allow: border columns shared by every chunk, by every chunk but some, or by none. */
    private enum Shared { ALL, SOME, NONE }

    private record Case(DensityFunction fn, Shared columns) {}

    /** Noises that change within a quart, so a stored corner differs from the position itself. */
    private static Map<String, Case> cases() {
        DensityFunction e = noise(Noises.EROSION, 40.0, 0.0), c = noise(Noises.CONTINENTALNESS, 30.0, 0.0), t = noise(Noises.TEMPERATURE, 30.0, 25.0);
        DensityFunction flat = DensityFunctions.flatCache(e), flat3 = DensityFunctions.flatCache(t);
        DensityFunction lithosphere = DensityFunctions.flatCache(DensityFunctions.cache2d(DensityFunctions.add(e, DensityFunctions.flatCache(DensityFunctions.cache2d(c)))));
        Map<String, Case> m = new LinkedHashMap<>();
        m.put("x + 1", new Case(shift(flat, 1.0, 0.0, 0.0), Shared.ALL));
        m.put("x + 1.9, z + 2", new Case(shift(flat, 1.9, 0.0, 2.0), Shared.ALL));
        m.put("x + 4", new Case(shift(flat, 4.0, 0.0, 0.0), Shared.ALL));
        m.put("z - 12, reads y", new Case(shift(flat3, 0.0, 0.0, -12.0), Shared.NONE));
        m.put("x + 5, z - 3", new Case(shift(flat, 5.0, 0.0, -3.0), Shared.NONE));
        m.put("y + 7", new Case(shift(flat3, 0.0, 7.0, 0.0), Shared.ALL));
        m.put("x + 2.5, y - 20, z + 1.2", new Case(shift(flat3, 2.5, -20.0, 1.2), Shared.ALL));
        m.put("a shift that varies", new Case(new ShiftDensityFunction(flat, DensityFunctions.mul(k(9.0), c), k(0.0), DensityFunctions.mul(k(-7.0), t)), Shared.NONE));
        m.put("a shift that reads the cache", new Case(new ShiftDensityFunction(flat3, DensityFunctions.mul(k(6.0), flat), flat, k(0.0)), Shared.NONE));
        // two shifts that stay in the quart together, and two that leave it
        m.put("x + 3 - 2, z + 2", new Case(shift(DensityFunctions.add(c, shift(flat, 3.0, 0.0, 0.0)), -2.0, 0.0, 2.0), Shared.ALL));
        m.put("x - 3 - 2, z + 2", new Case(shift(DensityFunctions.add(c, shift(flat, -3.0, 0.0, 0.0)), -2.0, 0.0, 2.0), Shared.NONE));
        m.put("a shift in a flat_cache in a shift", new Case(shift(DensityFunctions.flatCache(shift(flat, 3.0, 0.0, 1.0)), 2.0, 0.0, 0.0), Shared.ALL));
        m.put("nested caches", new Case(shift(lithosphere, 3.0, 0.0, 3.0), Shared.ALL));
        // Lithosphere's rain shadow: a slope over one block. It is 0 inside a chunk, because both blocks read the same corner
        m.put("slope over x + 1", new Case(DensityFunctions.flatCache(DensityFunctions.cache2d(DensityFunctions.add(DensityFunctions.mul(k(-1.0), lithosphere),
            shift(lithosphere, 1.0, 0.0, 0.0)))), Shared.ALL));
        for (ReturnType type : ReturnType.values()) {
            m.put("cells of 24, " + type, new Case(cells(flat, -0.1, 0.3, 24, 0, 0.9f, type), Shared.SOME));
        }
        m.put("cells of 60 over nested caches", new Case(cells(lithosphere, -0.2, 0.2, 60, 0, 0.7f, ReturnType.DISTANCE_1), Shared.SOME));
        m.put("cells of 24 by 9", new Case(cells(DensityFunctions.add(flat, t), -0.2, 0.4, 24, 9, 1.0f, ReturnType.DISTANCE_2_SUB), Shared.SOME));
        m.put("cells of 70 by 50", new Case(cells(DensityFunctions.add(flat, t), -0.2, 0.4, 70, 50, 1.0f, ReturnType.DISTANCE_2_DIV), Shared.SOME));
        m.put("cells of 40 by 20 over a flat_cache that reads y", new Case(cells(flat3, -0.2, 0.4, 40, 20, 0.8f, ReturnType.DISTANCE_1), Shared.SOME));
        m.put("cells over a function without caches", new Case(cells(e, -0.1, 0.3, 24, 0, 0.9f, ReturnType.DISTANCE_2_ADD), Shared.ALL));
        m.put("cells in a flat_cache", new Case(DensityFunctions.flatCache(DensityFunctions.cache2d(cells(lithosphere, -0.2, 0.2, 36, 0, 0.7f, ReturnType.DISTANCE_1))),
            Shared.SOME));
        m.put("cells in a shift", new Case(shift(cells(flat, -0.1, 0.3, 24, 0, 0.9f, ReturnType.DISTANCE_2_MUL), 5.0, 3.0, -9.0), Shared.SOME));
        m.put("cells of 3D in a shift", new Case(shift(cells(flat, -0.1, 0.3, 24, 10, 0.9f, ReturnType.DISTANCE_1), 5.0, 3.0, -9.0), Shared.NONE));
        m.put("cells over cells", new Case(cells(DensityFunctions.flatCache(cells(flat, -0.1, 0.3, 30, 0, 0.9f, ReturnType.CELL_VALUE)), 0.0, 1.0, 26, 0, 0.5f,
            ReturnType.DISTANCE_1), Shared.SOME));
        m.put("cells over a shift", new Case(cells(shift(flat, 1.0, 0.0, 0.0), -0.1, 0.3, 24, 0, 0.9f, ReturnType.DISTANCE_1), Shared.NONE));
        return m;
    }

    private static NoiseGeneratorSettings settings(DensityFunction fn, NoiseSettings size) {
        DensityFunction zero = DensityFunctions.zero(), gradient = DensityFunctions.yClampedGradient(size.minY(), size.minY() + size.height(), 1.0, -1.0);
        // the height the surface level's walk starts at reads the function too
        DensityFunction top = DensityFunctions.add(k(size.minY() + size.height() - 10), DensityFunctions.mul(k(5.0), fn));
        NoiseRouter router = new NoiseRouter(zero, zero, zero, zero, fn, DensityFunctions.mul(k(2.0), DensityFunctions.flatCache(fn)), zero, zero, DensityFunctions.add(gradient, fn), zero,
            DensityFunctions.findTopSurface(DensityFunctions.add(DensityFunctions.add(gradient, fn), k(-0.390625)), top, size.minY(), size.getCellHeight()),
            DensityFunctions.add(DensityFunctions.interpolated(DensityFunctions.add(gradient, fn)), DensityFunctions.mul(k(0.5), fn)), zero, zero, zero);
        return new NoiseGeneratorSettings(size, overworld.defaultBlock(), overworld.defaultFluid(), router, overworld.surfaceRule(), List.of(), 32, false, false, false, false);
    }

    private static final int[][] PATCH = { { 0, 0 }, { 1, 0 }, { 0, 1 }, { 1, 1 }, { 0, -1 }, { -1, 0 }, { -1, -1 }, { 2, 1 } };

    /** Every value of a patch of chunks around the corner of {@code (cx, cz)}, and the surface levels they ask, against vanilla. */
    private static long comparePatch(String label, NoiseGeneratorSettings settings, long seed, int cx, int cz, boolean fill) {
        RandomState vanillaState = RandomState.create(settings, noises, seed), state = RandomState.create(settings, noises, seed);
        long n = 0;
        Random r = new Random(seed);
        for (int[] at : PATCH) {
            int x0 = cx + at[0], z0 = cz + at[1];
            String where = label + " chunk " + x0 + "," + z0;
            if (fill) {
                n += ChunkCompare.compareChunk(where, settings, state, x0, z0, DensityFunctions.BeardifierMarker.INSTANCE, DensityFunctions.BeardifierMarker.INSTANCE);
            }
            // a chunk's levels, then those of a one-cell NoiseChunk, as NoiseBasedChunkGenerator makes for a column's height
            for (int cells : new int[] { 16 / settings.noiseSettings().getCellWidth(), 1 }) {
                NoiseChunk[] vanilla = new NoiseChunk[1];
                DfcHooks.runVanilla(() -> vanilla[0] = chunk(cells, vanillaState, settings, x0, z0));
                NoiseChunk fast = chunk(cells, state, settings, x0, z0);
                for (int q = 0; q < 80; q++) {
                    int x = x0 * 16 - 24 + r.nextInt(64), z = z0 * 16 - 24 + r.nextInt(64);
                    int[] want = new int[1];
                    DfcHooks.runVanilla(() -> want[0] = vanilla[0].preliminarySurfaceLevel(x, z));
                    assertEquals(want[0], fast.preliminarySurfaceLevel(x, z), where + ", " + cells + " cells, level at " + x + "," + z);
                    n++;
                }
                if (cells == 1) {
                    continue;
                }
                // the climate of the chunk's quarts, as the BIOMES step asks for it, and of some beyond the chunk
                Climate.Sampler climate = ((NoiseChunkSamplerInvoker) fast).ga2$cachedClimateSampler(state.router(), List.of());
                Climate.Sampler[] reference = new Climate.Sampler[1];
                DfcHooks.runVanilla(() -> reference[0] = ((NoiseChunkSamplerInvoker) vanilla[0]).ga2$cachedClimateSampler(vanillaState.router(), List.of()));
                for (int q = 0; q < 400; q++) {
                    int qx = x0 * 4 + (q < 320 ? q & 3 : r.nextInt(12) - 4), qz = z0 * 4 + (q < 320 ? q >> 2 & 3 : r.nextInt(12) - 4), qy = -4 + (q >> 4);
                    Climate.TargetPoint[] want = new Climate.TargetPoint[1];
                    DfcHooks.runVanilla(() -> want[0] = reference[0].sample(qx, qy, qz));
                    assertEquals(want[0], climate.sample(qx, qy, qz), where + ", climate at quart " + qx + "," + qy + "," + qz);
                    n++;
                }
            }
        }
        return n;
    }

    private static NoiseChunk chunk(int cells, RandomState state, NoiseGeneratorSettings settings, int cx, int cz) {
        return new NoiseChunk(cells, state, cx * 16, cz * 16, settings.noiseSettings(), DensityFunctions.BeardifierMarker.INSTANCE, settings, ChunkCompare.PICKER, Blender.empty());
    }

    @Test
    void neighbouringChunksMatchVanilla() {
        NoiseSettings size = NoiseSettings.create(-16, 64, 1, 2);
        long walked = SurfaceLevels.COLUMNS.sum();
        List<String> wrong = new ArrayList<>();
        for (Map.Entry<String, Case> e : cases().entrySet()) {
            NoiseGeneratorSettings settings = settings(e.getValue().fn(), size);
            ProgramSet set = ((Ga2RandomState) (Object) RandomState.create(settings, noises, 5L)).ga2$programs();
            assertFalse(set.report().hasFallbacks(), e.getKey() + ": " + set.report().lines());
            int own = 0;
            for (int i = 0; i < 64; i++) {
                own += set.columnSharing().own(new FlatGrid((i & 7) << 2, (i >> 3) << 2, 5), -16, 64) ? 1 : 0;
            }
            Shared shared = set.columnSharing().never() ? Shared.NONE : own == 0 ? Shared.ALL : Shared.SOME;
            if (shared != e.getValue().columns()) {
                wrong.add(e.getKey() + ": shared by " + shared + " (" + own + " of 64 chunks keep their columns), expected " + e.getValue().columns());
            }
            long n = comparePatch(e.getKey(), settings, 5L, 0, 0, true) + comparePatch(e.getKey(), settings, 6L, -40, 1000, true);
            System.out.println("[FlatCacheElsewhereTest] " + e.getKey() + ": " + n + " values identical to vanilla; columns shared by " + shared
                + (shared == Shared.SOME ? " (" + own + " of 64 chunks keep theirs)" : ""));
        }
        assertEquals(List.of(), wrong);
        assertTrue(SurfaceLevels.COLUMNS.sum() > walked, "the compiled surface walk was never used");
    }

    /** Cells 8 blocks wide: a chunk's corner columns are 8 apart, its grid still holds every quart. */
    @Test
    void wideCellsMatchVanilla() {
        NoiseSettings size = NoiseSettings.create(0, 32, 2, 1);
        for (String name : List.of("x + 1.9, z + 2", "x + 5, z - 3", "cells of 24, DISTANCE_1", "cells of 24 by 9", "slope over x + 1")) {
            comparePatch(name + ", wide", settings(cases().get(name).fn(), size), 7L, 3, -2, false);
        }
    }

    /** Random positions, over caches that read y and caches that do not. */
    @Test
    void randomShiftsMatchVanilla() {
        NoiseSettings size = NoiseSettings.create(0, 32, 1, 2);
        Random r = new Random(20261218L);
        DensityFunction e = DensityFunctions.flatCache(noise(Noises.EROSION, 40.0, 0.0)), t = DensityFunctions.flatCache(noise(Noises.TEMPERATURE, 30.0, 25.0));
        int rounds = "full".equals(System.getProperty("ga2.fuzz")) ? 400 : 24;
        long n = 0;
        for (int i = 0; i < rounds; i++) {
            DensityFunction fn = r.nextBoolean() ? e : t;
            StringBuilder label = new StringBuilder(fn == e ? "xz" : "xyz");
            for (int d = 1 + r.nextInt(2); d > 0; d--) {
                double x = amount(r), y = amount(r), z = amount(r);
                fn = shift(fn, x, y, z);
                label.append(" + (").append(x).append(", ").append(y).append(", ").append(z).append(")");
                if (d > 1 && r.nextBoolean()) {
                    fn = DensityFunctions.flatCache(fn);
                    label.append(" cached");
                }
            }
            n += comparePatch(label.toString(), settings(fn, size), i, r.nextInt(40) - 20, r.nextInt(40) - 20, true);
        }
        System.out.println("[FlatCacheElsewhereTest] " + rounds + " random shifts: " + n + " values identical to vanilla");
    }

    private static double amount(Random r) {
        return switch (r.nextInt(4)) {
            case 0 -> 0.0;
            case 1 -> r.nextInt(17) - 8;
            case 2 -> (r.nextInt(9) - 4) * 4;
            default -> (r.nextDouble() - 0.5) * 12.0;
        };
    }
}
