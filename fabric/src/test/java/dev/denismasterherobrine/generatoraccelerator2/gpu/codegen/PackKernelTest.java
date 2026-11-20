package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static org.junit.jupiter.api.Assertions.*;

import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.frontend.asm.ClassSource;
import com.sixik.gpu.ir.interpreter.NdRange;
import com.sixik.gpu.ir.optimizer.OptimizeOptions;
import com.sixik.gpu.ir.optimizer.Optimizer;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.PackKernel;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Palette order, local reductions, signed long words and heightmap predicates against an independent CPU fill traversal. */
class PackKernelTest {
    /**
     * Creates compiler input for one shipped packing entry.
     * @param name logical method name
     * @param descriptor JVM signature
     * @return library-backed input
     */
    private static AsmJit.Unit unit(String name, String descriptor) {
        return new AsmJit.Unit(ClassSource.of(PackKernel.class.getClassLoader()), Map.of(),
            List.of(AsmJit.Entry.of(PackKernel.class.getName().replace('.', '/'), name, descriptor)));
    }

    /** Complete work-groups share local histograms and retain the vanilla first-write palette for each density-cell width. */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 4, 8, 16})
    void pack_localReductionsAndPalettes_matchesCpuBeforeAndAfterOptimization(int cellWidth) {
        var data = PackFixture.create(cellWidth);
        var unit = unit("pack", "([B[J[I[JIII)V");
        var jit = AsmJit.compile(unit, AsmJit.Options.DEFAULT.withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        for (var module : List.of(jit.module(), optimized.module())) {
            long[] storage = new long[data.storage().length + 3], marks = new long[data.marks().length + 3];
            int[] meta = new int[data.meta().length + 3];
            Arrays.fill(storage, 999); Arrays.fill(marks, 999); Arrays.fill(meta, 999);
            var run = com.sixik.gpu.ir.interpreter.Interpreter.run(module, NdRange.of1D(data.storage().length, 256),
                data.input(), storage, meta, marks, PackFixture.HEIGHT, cellWidth, PackFixture.FLUIDS);
            assertTrue(run.isOk(), run.diagnostics().toString());
            PackFixture.verify(data, storage, meta, marks, data.tops());
        }
        var compiled = JavaToGpuCompiler.compile(unit, JavaToGpuCompilerTest.TARGET);
        assertEquals(256, compiled.kernel("pack").reqdWorkGroup()[0]);
        assertEquals(4292, compiled.kernel("pack").localMemoryBytes());
    }

    /** Heightmaps preserve negative Y, all-air sentinels and differing fluid/motion predicates. */
    @ParameterizedTest
    @ValueSource(ints = {0, PackFixture.NON_AIR})
    void heights_emptyAndMixedColumns_matchesCpuAndGuardsPaddedLanes(int nonAirMask) {
        var data = PackFixture.create(4);
        var unit = unit("heights", "([B[IIIIII)V");
        var jit = AsmJit.compile(unit, AsmJit.Options.DEFAULT.withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        int[] output = new int[data.tops().length + 3]; Arrays.fill(output, 999);
        var run = com.sixik.gpu.ir.interpreter.Interpreter.run(jit.module(), NdRange.of1D(PackFixture.CHUNKS * 256 + 3),
            data.input(), output, PackFixture.CHUNKS, PackFixture.HEIGHT, PackFixture.MIN_Y, nonAirMask, nonAirMask == 0 ? 0 : PackFixture.MOTION);
        assertTrue(run.isOk(), run.diagnostics().toString());
        int[] expected = data.tops().clone(); if (nonAirMask == 0) Arrays.fill(expected, Integer.MIN_VALUE);
        assertArrayEquals(expected, Arrays.copyOf(output, expected.length));
        for (int i = expected.length; i < output.length; i++) assertEquals(999, output[i]);
        JavaToGpuCompiler.compile(unit, JavaToGpuCompilerTest.TARGET);
    }
}
