package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static org.junit.jupiter.api.Assertions.*;

import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.ir.interpreter.Interpreter;
import com.sixik.gpu.ir.interpreter.NdRange;
import com.sixik.gpu.ir.optimizer.OptimizeOptions;
import com.sixik.gpu.ir.optimizer.Optimizer;
import java.util.Arrays;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Aquifer reductions and terrain ABI checks against a snapshot assembled from independent grid offsets and world coordinates. */
class TerrainKernelTest {
    /**
     * Checks raw and optimized kernels, both preliminary surface views and guards beyond the active output.
     * @param perChunkSurface whether the snapshot uses the per-chunk surface cache
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void metadata_negativeCoordinatesAndShuffledChunks_matchesIndependentSnapshot(boolean perChunkSurface) {
        var data = TerrainFixture.create(perChunkSurface);
        var unit = TerrainFixture.unit();
        var jit = AsmJit.compile(unit, AsmJit.Options.DEFAULT.withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        for (int pass = 0; pass < 2; pass++) {
            var module = pass == 0 ? jit.module() : optimized.module();
            int levelsFunction = jit.kernels().get(0).function(), flagsFunction = jit.kernels().get(1).function(), terrainFunction = jit.kernels().get(2).function();
            if (pass != 0) {
                levelsFunction = optimized.newIndexOf(levelsFunction); flagsFunction = optimized.newIndexOf(flagsFunction);
                terrainFunction = optimized.newIndexOf(terrainFunction);
            }
            int[] levels = new int[TerrainFixture.CHUNKS + 3], flags = new int[levels.length], terrain = new int[data.terrain().length + 3];
            Arrays.fill(levels, 999); Arrays.fill(flags, 999); Arrays.fill(terrain, 999);
            var reduced = Interpreter.run(module, levelsFunction, NdRange.of1D(levels.length), Interpreter.Options.DEFAULT,
                new Object[]{data.cells(), levels, TerrainFixture.CHUNKS, TerrainFixture.CELLS});
            assertTrue(reduced.isOk(), reduced.diagnostics().toString());
            var conflicts = Interpreter.run(module, flagsFunction, NdRange.of1D(flags.length), Interpreter.Options.DEFAULT,
                new Object[]{data.conflicts(), flags, TerrainFixture.CHUNKS, TerrainFixture.CELLS});
            assertTrue(conflicts.isOk(), conflicts.diagnostics().toString());
            var snapshot = Interpreter.run(module, terrainFunction, NdRange.of1D(terrain.length), Interpreter.Options.DEFAULT,
                new Object[]{data.listed(), data.cells(), data.surface(), data.surfaceIn(), data.blocks(), terrain,
                data.listed().length, TerrainFixture.CELLS, TerrainFixture.MIN_GRID_Y, TerrainFixture.HEIGHT,
                TerrainFixture.CHUNK_X, TerrainFixture.CHUNK_Z, TerrainFixture.SIDE, TerrainFixture.QX, TerrainFixture.QZ,
                TerrainFixture.SURFACE_Z, perChunkSurface ? 1 : 0});
            assertTrue(snapshot.isOk(), snapshot.diagnostics().toString());
            TerrainFixture.verify(data.levels(), levels); TerrainFixture.verify(data.flags(), flags); TerrainFixture.verify(data.terrain(), terrain);
        }
        var compiled = JavaToGpuCompiler.compile(unit, JavaToGpuCompilerTest.TARGET);
        assertEquals(6, compiled.kernel("levels").params().size()); assertEquals(6, compiled.kernel("flags").params().size());
        assertEquals(23, compiled.kernel("terrain").params().size()); assertEquals(0, compiled.kernel("terrain").localMemoryBytes());
    }
}
