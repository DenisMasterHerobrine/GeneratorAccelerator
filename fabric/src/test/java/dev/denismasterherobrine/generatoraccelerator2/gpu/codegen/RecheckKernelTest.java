package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static org.junit.jupiter.api.Assertions.*;

import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.frontend.asm.ClassSource;
import com.sixik.gpu.ir.interpreter.Interpreter;
import com.sixik.gpu.ir.interpreter.NdRange;
import com.sixik.gpu.ir.optimizer.OptimizeOptions;
import com.sixik.gpu.ir.optimizer.Optimizer;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.RecheckKernel;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Exact integer bookkeeping and CAS deduplication before and after JavaToGpu optimization. */
class RecheckKernelTest {
    /**
     * Creates a unit with one shipped Java bookkeeping entry.
     * @param name logical entry
     * @param descriptor JVM method signature
     * @return library-backed compiler input
     */
    private static AsmJit.Unit unit(String name, String descriptor) {
        return new AsmJit.Unit(ClassSource.of(RecheckKernel.class.getClassLoader()), Map.of(),
            List.of(AsmJit.Entry.of(RecheckKernel.class.getName().replace('.', '/'), name, descriptor)));
    }

    /** Different logical ranges and padded work-items leave every active slot reset. */
    @Test
    void zero_differentRanges_clearsEveryLogicalElement() {
        var jit = AsmJit.compile(unit("zero", "([I[I[I)V"), AsmJit.Options.DEFAULT.withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        int[] cells = {1, 2, 3}, corners = {4, 5, 6, 7, 8}, counts = {9};
        var run = Interpreter.run(jit.module(), NdRange.of1D(8), cells, corners, counts);
        assertTrue(run.isOk(), run.diagnostics().toString());
        assertArrayEquals(new int[3], cells); assertArrayEquals(new int[5], corners); assertArrayEquals(new int[1], counts);
    }

    /** Overflowed cell lists are capped, repeated corners have one winner, and different chunks retain separate border positions. */
    @ParameterizedTest
    @CsvSource({"0,7", "130,3", "128,128"})
    void mark_duplicatesAndOverflow_matchesIndependentCornerSet(int reported, int capacity) {
        var unit = unit("mark", "([I[I[I[IIIII)V");
        var jit = AsmJit.compile(unit, AsmJit.Options.DEFAULT.withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        for (var module : List.of(jit.module(), optimized.module())) {
            int[] counts = new int[16], marks = new int[RecheckFixture.MARKS], corners = new int[capacity * 8 + 3];
            counts[0] = reported; Arrays.fill(corners, 999);
            var run = Interpreter.run(module, NdRange.of1D(capacity * 8 + 3), RecheckFixture.cells(), counts, marks, corners,
                capacity, RecheckFixture.NY, RecheckFixture.PER, RecheckFixture.CY);
            assertTrue(run.isOk(), run.diagnostics().toString());
            RecheckFixture.verify(reported, capacity, counts, marks, corners);
        }
        JavaToGpuCompiler.compile(unit, JavaToGpuCompilerTest.TARGET);
    }
}
