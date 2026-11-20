package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static org.junit.jupiter.api.Assertions.*;
import com.sixik.gpu.frontend.asm.AsmJit;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.SurfaceBuildKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.surface.SurfaceSpec;
import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import java.util.List;
import java.util.Arrays;
import com.sixik.gpu.ir.interpreter.Interpreter;
import com.sixik.gpu.ir.interpreter.NdRange;
import com.sixik.gpu.ir.optimizer.Optimizer;
import com.sixik.gpu.ir.optimizer.OptimizeOptions;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Dimension-level frontend coverage for generated rules, including all vanilla predicates and bands. */
class SurfaceBuildKernelTest {
    /** @param preset vanilla dimension rules */
    @ParameterizedTest @EnumSource(value = TerrainHarness.Preset.class, names = {"OVERWORLD", "AMPLIFIED"})
    void rules_actualDimension_compileThroughJavaToGpu(TerrainHarness.Preset preset) {
        var w = TerrainHarness.world(preset, 12345);
        var ns = w.settings.noiseSettings();
        var states = List.of(Blocks.AIR.defaultBlockState(), w.settings.defaultBlock(), w.settings.defaultFluid());
        var biomes = List.copyOf(w.biomeSource.possibleBiomes());
        var spec = new SurfaceSpec(w.generator, w.settings, w.randomState, states, biomes, w.seed, ns.minY(), ns.height(), w.heights);
        var plan = spec.javaPlan();
        var unit = GpuSurfaceEmitter.lower(plan);
        var result = AsmJit.compile(unit, AsmJit.Options.DEFAULT.synthesizeLvt(true).withBudget(null));
        assertTrue(result.ok(), result.diagnostics().toString());
        var optimized = Optimizer.optimize(result.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        char[] expected = null;
        int height = ns.height(), minY = ns.minY(), biome = 0;
        for (int i = 0; i < biomes.size(); i++) if ((plan.table[plan.config[7] + i * 2] & 3) == 0) { biome = i; break; }
        char[] window = new char[spec.windowInts]; Arrays.fill(window, (char) biome);
        int[] tops = new int[256]; Arrays.fill(tops, minY + 12);
        for (int pass = 0; pass < 2; pass++) {
            char[] blocks = new char[256 * height + 3]; Arrays.fill(blocks, (char) 1);
            blocks[blocks.length - 1] = 65535;
            int[] cpar = {-1874999, 1874999, 64, 68, 61, 71, 0, 0};
            // the column noise first, for every column and slot, as the batch launches it
            var noiseKernel = result.kernels().get(4);
            assertEquals("noise", noiseKernel.entry().name());
            int slots = plan.config[16] + SurfaceBuildKernel.EXTRA_SLOTS, nf = noiseKernel.function();
            double[] samples = new double[256 * slots];
            int[] seen = new int[plan.config[17] * slots];
            if (pass == 1) nf = optimized.newIndexOf(nf);
            var sampled = Interpreter.run(pass == 0 ? result.module() : optimized.module(), nf, NdRange.of1D(samples.length),
                Interpreter.Options.DEFAULT, new Object[]{plan.noises.permutations(), plan.noises.octaves(), plan.config, plan.factors, plan.table, tops, window, cpar, seen, samples, 1});
            assertTrue(sampled.isOk(), sampled.diagnostics().toString());
            int fn = result.kernels().get(0).function(); if (pass == 1) fn = optimized.newIndexOf(fn);
            var run = Interpreter.run(pass == 0 ? result.module() : optimized.module(), fn, NdRange.of1D(1), Interpreter.Options.DEFAULT,
                new Object[]{plan.noises.permutations(), plan.noises.octaves(), plan.config, plan.factors, plan.table, plan.kinds,
                    blocks, tops, window, cpar, new int[1], samples, seen, 1});
            assertTrue(run.isOk(), run.diagnostics().toString());
            if (pass == 0) expected = blocks; else assertArrayEquals(expected, blocks);
            assertEquals(65535, blocks[blocks.length - 1]);
        }
        var compiled = JavaToGpuCompiler.compile(unit, JavaToGpuCompilerTest.TARGET);
        assertEquals(5, compiled.kernels().size());
        assertEquals(0, compiled.kernel("build").localMemoryBytes());
        assertTrue(compiled.program().source().contains("atomic_cmpxchg"));
    }
}
