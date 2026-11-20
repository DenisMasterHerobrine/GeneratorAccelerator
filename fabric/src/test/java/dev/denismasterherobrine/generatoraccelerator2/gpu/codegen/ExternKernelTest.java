package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static org.junit.jupiter.api.Assertions.*;
import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.ir.interpreter.*;
import com.sixik.gpu.ir.optimizer.*;
import dev.denismasterherobrine.generatoraccelerator2.compat.lithostitched.CellularReference;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.ExternSamplers;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.ExternKernel;
import java.util.*;
import org.junit.jupiter.api.Test;

/** Bit-exact CPU and raw/optimized IR checks of both shipped cellular device samplers. */
class ExternKernelTest {
    /** Every FNL transform, distance function and return type preserves float bits and original coordinate conversions. */
    @Test void fastNoise_allModes_matchesOriginalJvmAndIr() {
        var jit = AsmJit.compile(ExternFixture.probe(), AsmJit.Options.DEFAULT.withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        double[] points = ExternFixture.points();
        for (int transform = 0; transform < 4; transform++) for (int distance = 0; distance < 4; distance++) for (int ret = 0; ret < 7; ret++) {
            var form = ExternFixture.fastNoise(transform, distance, ret); var data = ExternFixture.pack(form); var e = data.entry();
            for (int i = 0; i < points.length / 3; i++) assertBits(CellularReference.sample(form, points[i*3],points[i*3+1],points[i*3+2]),
                ExternKernel.sample(data.values(),e.kind(),e.ints(),e.floats(),e.vectors(),points[i*3],points[i*3+1],points[i*3+2]));
            for (var module : List.of(jit.module(), optimized.module())) {
                double[] output = new double[5]; Arrays.fill(output, 999.0);
                var run = Interpreter.run(module, NdRange.of1D(5), data.values(), points, output, e.kind(), e.ints(), e.floats(), e.vectors(), 4);
                assertTrue(run.isOk(), run.diagnostics().toString());
                for (int i=0;i<4;i++) assertBits(CellularReference.sample(form,points[i*3],points[i*3+1],points[i*3+2]),output[i]);
                assertBits(999.0, output[4]);
            }
        }
        JavaToGpuCompiler.compile(ExternFixture.probe(), JavaToGpuCompilerTest.TARGET);
    }
    /** Both grid dimensions and all return types preserve negative floor division, legacy RNG and double half-factors. */
    @Test void lithostitched_allModes_matchesOriginalJvmAndIr() throws Exception {
        var jit = AsmJit.compile(ExternFixture.probe(), AsmJit.Options.DEFAULT.withBudget(null)); assertTrue(jit.ok(),jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(),OptimizeOptions.DEFAULT.withTimeBudget(null)); assertTrue(optimized.ok(),optimized.failures().toString());
        double[] points = ExternFixture.points();
        for (int vertical : new int[]{0,7}) for(int ret=0;ret<7;ret++) {
            var form=ExternFixture.litho(vertical,ret,0xffc00001deadbeefL); var data=ExternFixture.pack(form);var e=data.entry();
            for(int i=0;i<points.length/3;i++) assertBits(CellularReference.sample(form,points[i*3],points[i*3+1],points[i*3+2]),
                ExternKernel.sample(data.values(),e.kind(),e.ints(),e.floats(),e.vectors(),points[i*3],points[i*3+1],points[i*3+2]));
            for(var module:List.of(jit.module(),optimized.module())) {
                double[] out=new double[5];Arrays.fill(out,999.0);
                var run=Interpreter.run(module,module.functionCount()-1,NdRange.of1D(5),new Interpreter.Options(1000000),
                    new Object[]{data.values(),points,out,e.kind(),e.ints(),e.floats(),e.vectors(),4});
                assertTrue(run.isOk(),"vertical="+vertical+" ret="+ret+" optimized="+(module==optimized.module())+" "+run.diagnostics());
                for(int i=0;i<4;i++)assertBits(CellularReference.sample(form,points[i*3],points[i*3+1],points[i*3+2]),out[i]);
                assertBits(999.0,out[4]);
            }
        }
    }
    /** @param expected independent double @param actual sampled double */
    static void assertBits(double expected,double actual){assertEquals(Double.doubleToRawLongBits(expected),Double.doubleToRawLongBits(actual));}
}
