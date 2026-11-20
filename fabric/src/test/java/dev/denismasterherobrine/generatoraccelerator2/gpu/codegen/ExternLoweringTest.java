package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static org.junit.jupiter.api.Assertions.*;
import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.ir.interpreter.*;
import com.sixik.gpu.ir.optimizer.*;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.*;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.ExternSamplers;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Dynamic graph lowering, raw int-bit tables, shared vectors and certified discontinuity contracts. */
class ExternLoweringTest {
    /** Process-wide sampler slot assignment must not change the pre-optimizer module identity or emitted source. */
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void compilationIdentity_ignoresRegistrySlots(boolean certified) {
        var form = ExternFixture.fastNoise(2, 1, 3);
        JavaToGpuCompiler.Artifact previous = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            var call = ExternFixture.call(ExternFixture.register(form));
            var unit = certified ? GpuCertifiedEmitter.lower(new GpuGraphPlan(List.of(), List.of(), List.of(call), 4, 8, -16), List.of(), List.of(), false).unit()
                : GpuJavaEmitter.lower(Map.of("extern", call), List.of()).unit();
            var artifact = JavaToGpuCompiler.compile(unit, JavaToGpuCompilerTest.TARGET);
            if (previous != null) {
                assertEquals(previous.moduleId(), artifact.moduleId());
                assertEquals(previous.program().source(), artifact.program().source());
            }
            previous = artifact;
        }
    }

    /** Both extern families coexist with normal spline records without changing the six-parameter point ABI. */
    @Test void graph_mixedExternsAndSplines_matchesCpuBeforeAndAfterOptimization() {
        int fnl = ExternFixture.register(ExternFixture.fastNoise(2,3,6)), litho = ExternFixture.register(ExternFixture.litho(7,3,0xffc00001deadbeefL));
        var a=ExternFixture.call(fnl); var b=ExternFixture.call(litho);
        Node spline=new Node.Spline(new Node.SplineMulti(a,new float[]{-1,0,1},
            List.of(new Node.SplineConst(-0.2f),new Node.SplineConst(0.3f),new Node.SplineConst(0.7f)),new float[]{0,0,0}),-2,2);
        var roots=new LinkedHashMap<String,Node>();roots.put("fnl",a);roots.put("litho",b);roots.put("spline",spline);
        var input=GpuJavaEmitter.lower(roots,List.of());
        var jit=AsmJit.compile(input.unit(),AsmJit.Options.DEFAULT.synthesizeLvt(true).withBudget(null));assertTrue(jit.ok(),jit.diagnostics().toString());
        var opt=Optimizer.optimize(jit.module(),OptimizeOptions.DEFAULT.withTimeBudget(null));assertTrue(opt.ok(),opt.failures().toString());
        int[] xyz={0,-64,0,-29999999,17,29999999,16777217,-111,-16777217};
        var oracle=new dev.denismasterherobrine.generatoraccelerator2.dfc.program.Interpreter(List.of(),List.of());
        for(var module:List.of(jit.module(),opt.module())) {
            double[] out=new double[12];Arrays.fill(out,999);
            var run=Interpreter.run(module,NdRange.of1D(5),xyz,input.noiseTables().permutations(),input.noiseTables().octaves(),input.splineTable(),out,3);
            assertTrue(run.isOk(),run.diagnostics().toString());
            for(int i=0;i<3;i++) {
                var ctx=new net.minecraft.world.level.levelgen.DensityFunction.SinglePointContext(xyz[i*3],xyz[i*3+1],xyz[i*3+2]);int r=0;
                for(Node root:roots.values())ExternKernelTest.assertBits(oracle.eval(root,ctx),out[i*3+r++]);
            }
            for(int i=9;i<12;i++)ExternKernelTest.assertBits(999,out[i]);
        }
        assertEquals(11,JavaToGpuCompiler.compile(input.unit(),JavaToGpuCompilerTest.TARGET).kernel("sample").params().size());
    }

    /** Shared vector identity is packed once, int NaN payloads survive, and unavailable forms reject before driver construction. */
    @Test void tables_sharedVectorsAndUnsupportedForms_preservePrimitiveContract() {
        List<Float> values=new ArrayList<>();var tables=new GpuExternTables(values,11);
        int a=ExternFixture.register(ExternFixture.fastNoise(0,0,0)),b=ExternFixture.register(ExternFixture.fastNoise(3,3,6));
        var ea=tables.collect(a);var eb=tables.collect(b);
        assertEquals(ea.vectors(),eb.vectors());assertEquals(1036,values.size());
        assertEquals(0xffc00001,Float.floatToRawIntBits(values.get(ea.ints()-11)));
        tables.shift(71);assertEquals(ea.ints()+71,tables.entry(a).ints());
        int missing=ExternSamplers.register(new Object(),(x,y,z)->0);
        assertThrows(IllegalArgumentException.class,()->GpuJavaEmitter.lower(Map.of("cpu-only",ExternFixture.call(missing)),List.of()));
        assertThrows(IllegalArgumentException.class,()->GpuExternTables.validate(new ExternSamplers.GpuForm(7,new int[0],new float[0],new float[0])));
    }

    /** Exact coordinate arithmetic survives large ints; uncertain coordinates retain the legacy 256 recheck bit. */
    @ParameterizedTest @ValueSource(booleans={false,true})
    void certified_exactAndUncertainCoordinates_compileWithoutChangingAbi(boolean uncertainInput) {
        int id=ExternFixture.register(ExternFixture.fastNoise(1,0,2));
        var integerCall=ExternFixture.call(id);
        var exactArgs=new ArrayList<Object>(integerCall.args());
        exactArgs.set(2,new Node.StaticCall("$op","dadd","(DD)D",List.of(integerCall.args().get(2),new Node.Const(0.375))));
        var original=new Node.StaticCall(integerCall.owner(),integerCall.name(),integerCall.desc(),exactArgs);
        Node uncertain=new Node.YGradient(-16,16,-0.123456789,0.987654321);
        var args=new ArrayList<Object>(original.args());args.set(2,uncertain);
        var roots=List.<Node>of(uncertainInput ? new Node.StaticCall(ExternSamplers.OWNER,ExternSamplers.NAME,ExternSamplers.DESC,args) : original);
        var plan=new GpuGraphPlan(List.of(),List.of(),roots,4,8,-16);
        var input=GpuCertifiedEmitter.lower(plan,List.of(),List.of(),false);
        var jit=AsmJit.compile(input.unit(),AsmJit.Options.DEFAULT.synthesizeLvt(true).withBudget(null));assertTrue(jit.ok(),jit.diagnostics().toString());
        var opt=Optimizer.optimize(jit.module(),OptimizeOptions.DEFAULT.withTimeBudget(null));assertTrue(opt.ok(),opt.failures().toString());
        for(var module:List.of(jit.module(),opt.module())) {
            float[] vals=new float[1],errors=new float[1];
            var run=Interpreter.run(module,NdRange.of1D(1),input.noiseTables().permutations(),input.noiseTables().octaves(),input.splineTable(),
                new double[1],new double[1],vals,errors,-8,-8,9,9,-29999984,29999984,1,1,1,1,1,new int[]{0},new int[1],new int[1],new int[16],new float[1],new int[1]);
            assertTrue(run.isOk(),run.diagnostics().toString());
            var form = ExternFixture.fastNoise(1, 0, 2);
            double expected = dev.denismasterherobrine.generatoraccelerator2.compat.lithostitched.CellularReference.sample(
                form, -29999984, uncertainInput ? (double) (float) -0.123456789 : -15.625, 29999984);
            assertEquals(Float.floatToRawIntBits((float) expected), Float.floatToRawIntBits(vals[0]), "fractional coordinate must not be truncated to an integer");
            if(uncertainInput) assertTrue(errors[0]<0,"uncertain extern coordinate must trigger a cell recheck");
            else {
                // The corner entry applies the existing minimum-normal bound floor even to exact helper results.
                assertEquals(Float.floatToRawIntBits(Float.MIN_NORMAL),Float.floatToRawIntBits(errors[0]));
            }
        }
        assertEquals(37,JavaToGpuCompiler.compile(input.unit(),JavaToGpuCompilerTest.TARGET).kernel("corner").params().size());
    }
}
