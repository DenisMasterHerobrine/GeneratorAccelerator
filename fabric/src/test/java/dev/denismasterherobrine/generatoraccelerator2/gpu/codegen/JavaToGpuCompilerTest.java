package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

import com.sixik.gpu.codegen.opencl.ClProgram;
import com.sixik.gpu.codegen.opencl.Target;
import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.frontend.asm.Bindings;
import com.sixik.gpu.frontend.asm.ClassSource;
import com.sixik.gpu.frontend.asm.Links;
import com.sixik.gpu.ir.Features;
import com.sixik.gpu.ir.interpreter.Interpreter;
import com.sixik.gpu.ir.interpreter.NdRange;
import com.sixik.gpu.ir.optimizer.OptimizeOptions;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClDeviceInfo;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClDeviceLimits;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.NoiseKernel;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.tree.ClassNode;

/** Compiler/interpreter regression tests independent of any OpenCL driver. */
public class JavaToGpuCompilerTest {
    /** Deterministic generated owner, independent of compile order and process identity. */
    public static final String GENERATED = "ga2/generated/PrivateProbe";
    /** Sufficient feature set for emitting all test kernels without requiring a device. */
    public static final Target TARGET = new Target("opencl", "test", "gpu", Features.FP64 | Features.INT64_ATOMICS, 0, 1);

    /**
     * Creates a library-backed unit for one Java kernel.
     * @param name entry method
     * @param descriptor JVM descriptor
     * @return unit reading library bytecode through the actual game class loader
     */
    public static AsmJit.Unit unit(String name, String descriptor) {
        String owner = PrototypeKernels.class.getName().replace('.', '/');
        return new AsmJit.Unit(ClassSource.of(PrototypeKernels.class.getClassLoader()), Map.of(),
            List.of(AsmJit.Entry.of(owner, name, descriptor)), Bindings.none()
                .table(owner, "WEIGHTS", new int[]{1, 2, 3, 4})
                .table(owner, "OTHER_WEIGHTS", new int[]{1, 2, 3, 4}), Links.none());
    }

    /**
     * Generates a kernel and a noinline helper with an invisible @Private parameter annotation.
     * @param privateParameter whether to annotate the helper array parameter
     * @return generated unit without LVT or serialized class files
     */
    public static AsmJit.Unit generated(boolean privateParameter) {
        ClassNode node = new ClassNode();
        node.visit(V21, ACC_PUBLIC, GENERATED, null, "java/lang/Object", null);
        node.visitSource("ga2/router/private-probe", null);
        MethodVisitor helper = node.visitMethod(ACC_PUBLIC | ACC_STATIC, "memo", "([DD)D", null, null);
        if (privateParameter) {
            helper.visitParameterAnnotation(0, "Lcom/sixik/gpu/api/annotations/Private;", false).visitEnd();
        }
        var annotation = helper.visitAnnotation("Lcom/sixik/gpu/api/annotations/DeviceFunction;", false);
        annotation.visitEnum("inline", "Lcom/sixik/gpu/api/enums/InlinePolicy;", "NEVER");
        annotation.visitEnd();
        helper.visitCode();
        helper.visitVarInsn(ALOAD, 0); helper.visitInsn(ICONST_0); helper.visitVarInsn(DLOAD, 1); helper.visitInsn(DASTORE);
        helper.visitVarInsn(ALOAD, 0); helper.visitInsn(ICONST_1);
        helper.visitVarInsn(DLOAD, 1); helper.visitVarInsn(DLOAD, 1); helper.visitInsn(DMUL); helper.visitInsn(DASTORE);
        helper.visitVarInsn(ALOAD, 0); helper.visitInsn(ICONST_0); helper.visitInsn(DALOAD);
        helper.visitVarInsn(ALOAD, 0); helper.visitInsn(ICONST_1); helper.visitInsn(DALOAD); helper.visitInsn(DADD);
        helper.visitVarInsn(ALOAD, 0); helper.visitInsn(ARRAYLENGTH); helper.visitInsn(I2D); helper.visitInsn(DADD);
        helper.visitInsn(DRETURN); helper.visitMaxs(5, 3); helper.visitEnd();
        MethodVisitor kernel = node.visitMethod(ACC_PUBLIC | ACC_STATIC, "point", "([D[D)V", null, null);
        kernel.visitCode();
        kernel.visitInsn(ICONST_0);
        kernel.visitMethodInsn(INVOKESTATIC, "com/sixik/gpu/api/Gpu", "getGlobalId", "(I)I", false);
        kernel.visitVarInsn(ISTORE, 2);
        Label end = new Label();
        Label position = new Label(); kernel.visitLabel(position); kernel.visitLineNumber(42, position);
        kernel.visitVarInsn(ILOAD, 2); kernel.visitVarInsn(ALOAD, 0); kernel.visitInsn(ARRAYLENGTH);
        kernel.visitJumpInsn(IF_ICMPGE, end);
        kernel.visitInsn(ICONST_2); kernel.visitIntInsn(NEWARRAY, T_DOUBLE); kernel.visitVarInsn(ASTORE, 3);
        kernel.visitVarInsn(ALOAD, 1); kernel.visitVarInsn(ILOAD, 2); kernel.visitInsn(DALOAD); kernel.visitVarInsn(DSTORE, 4);
        kernel.visitVarInsn(ALOAD, 3); kernel.visitVarInsn(DLOAD, 4);
        kernel.visitMethodInsn(INVOKESTATIC, GENERATED, "memo", "([DD)D", false);
        kernel.visitVarInsn(DSTORE, 6);
        kernel.visitVarInsn(ALOAD, 0); kernel.visitVarInsn(ILOAD, 2); kernel.visitVarInsn(DLOAD, 6); kernel.visitInsn(DASTORE);
        kernel.visitLabel(end); kernel.visitInsn(RETURN); kernel.visitMaxs(5, 8); kernel.visitEnd(); node.visitEnd();
        return new AsmJit.Unit(ClassSource.empty(), Map.of(GENERATED, node),
            List.of(new AsmJit.Entry(GENERATED, "point", "([D[D)V", Map.of("compilationProperties", "exact=true;opt=2"), null)));
    }

    /** Runs the raw frontend module, preserving interpreter diagnostics on failure. */
    @Test
    void privateScratch_generatedAnnotation_preservesMutationsAndLength() {
        var unit = generated(true);
        var jit = AsmJit.compile(unit, AsmJit.Options.DEFAULT.synthesizeLvt(true));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        double[] input = {0, -0.0, -2, 3.5, Double.MIN_VALUE, Double.POSITIVE_INFINITY, Double.NaN};
        double[] output = new double[input.length];
        var result = Interpreter.run(jit.module(), NdRange.of1D(input.length), output, input);
        assertTrue(result.isOk(), result.diagnostics().toString());
        for (int i = 0; i < input.length; i++) {
            assertEquals(Double.doubleToLongBits(input[i] + input[i] * input[i] + 2), Double.doubleToLongBits(output[i]));
        }
        var artifact = JavaToGpuCompiler.compile(unit, TARGET);
        assertTrue(artifact.program().source().contains("__private double*"));
        assertTrue(artifact.program().source().contains("noinline"));
    }

    /** Library pointer offsets and struct results must remain compatible with private scratch. */
    @Test
    void library_valuesWithStructPointerAndFma_matchInterpreter() {
        var unit = unit("values", "([D[D)V");
        var jit = AsmJit.compile(unit, AsmJit.Options.DEFAULT.synthesizeLvt(true));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        double[] input = {999, 0, -0.0, -2, 0.125, Double.MIN_VALUE, 1.0e100};
        double[] output = new double[input.length - 1];
        var result = Interpreter.run(jit.module(), NdRange.of1D(output.length), output, input);
        assertTrue(result.isOk(), result.diagnostics().toString());
        for (int i = 0; i < output.length; i++) {
            double value = input[i + 1];
            assertEquals(Double.doubleToRawLongBits(value + Math.fma(value, value, 1.0) + 2), Double.doubleToRawLongBits(output[i]));
        }
        assertEquals(4, JavaToGpuCompiler.compile(unit, TARGET).kernel("values").params().size());
    }

    /** CAS inserts one winner per work-group and only needs four bytes of local storage. */
    @Test
    void localCas_conflictingKeys_selectsOneWinnerPerGroup() {
        var unit = unit("localCas", "([I[I)V");
        var jit = AsmJit.compile(unit, AsmJit.Options.DEFAULT.synthesizeLvt(true));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        int[] output = new int[32], wins = new int[2];
        var result = Interpreter.run(jit.module(), NdRange.of1D(32, 16), output, wins);
        assertTrue(result.isOk(), result.diagnostics().toString());
        assertArrayEquals(new int[]{1, 1}, wins);
        for (int i = 0; i < output.length; i++) {
            assertEquals(output[i / 16 * 16], output[i]);
        }
        var artifact = JavaToGpuCompiler.compile(unit, TARGET);
        assertEquals(4, artifact.kernel("localCas").localMemoryBytes());
        assertTrue(artifact.program().source().contains("atomic_cmpxchg"));
    }

    /** Long CAS uses only the base atomic extension, not the extended operations. */
    @Test
    void longCas_manyItems_requiresOnlyBaseAtomics() {
        var unit = unit("longCas", "([J)V");
        var jit = AsmJit.compile(unit, AsmJit.Options.DEFAULT.synthesizeLvt(true));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        long[] total = {0};
        var result = Interpreter.run(jit.module(), NdRange.of1D(64), (Object) total);
        assertTrue(result.isOk(), result.diagnostics().toString());
        assertEquals(64L, total[0]);
        var artifact = JavaToGpuCompiler.compile(unit, TARGET);
        assertEquals(Features.INT64_ATOMICS, artifact.program().requiredFeatures());
        assertTrue(artifact.program().source().contains("atom_cmpxchg"));
        assertFalse(artifact.program().source().contains("cl_khr_int64_extended_atomics"));
    }

    /** Table metadata must deduplicate contents and keep unused array-length ABI arguments. */
    @Test
    void constants_sameTables_countOnceAndAlwaysEmitLength() {
        var artifact = JavaToGpuCompiler.compile(unit("constants", "([I)V"), TARGET);
        assertEquals(16, artifact.program().constantBytes());
        assertEquals(List.of(ClProgram.Param.BUFFER, ClProgram.Param.LENGTH),
            artifact.kernel("constants").params().stream().map(ClProgram.Param::kind).toList());
    }

    /** Repeated generated units must retain stable hashes and entry mapping across optimization levels. */
    @Test
    void compile_repeatedAndDifferentOptLevels_preservesIdentityAndMapping() {
        var frontend = AsmJit.Options.DEFAULT.synthesizeLvt(true).withBudget(null);
        var a = JavaToGpuCompiler.compile(generated(true), TARGET, frontend, OptimizeOptions.NONE);
        var b = JavaToGpuCompiler.compile(generated(true), TARGET, frontend, OptimizeOptions.DEFAULT);
        var c = JavaToGpuCompiler.compile(generated(true), TARGET, frontend, OptimizeOptions.DEFAULT);
        assertEquals(a.moduleId(), b.moduleId());
        assertEquals(b.moduleId(), c.moduleId());
        assertEquals(b.program().source(), c.program().source());
        assertEquals(0, a.optimizationLevel());
        assertEquals(2, b.optimizationLevel());
        assertEquals("point", b.kernel("point").debugName());
        assertEquals("k" + b.kernel("point").function(), b.kernel("point").name());
    }

    /** Private-to-global mismatches must fail with the generator position, never silently compile. */
    @Test
    void compile_missingPrivateAnnotation_reportsGpu0121() {
        var failure = assertThrows(IllegalArgumentException.class, () -> JavaToGpuCompiler.compile(generated(false), TARGET));
        assertTrue(failure.getMessage().contains("GPU0121"), failure.getMessage());
        assertTrue(failure.getMessage().contains("private-probe:42"), failure.getMessage());
    }

    /** @Private is restricted to array parameters of device functions and cannot conflict with another address space. */
    @ParameterizedTest
    @ValueSource(strings = {"kernel", "scalar", "conflict"})
    void compile_invalidPrivatePlacement_reportsGpu0123(String placement) {
        var unit = generated(true);
        var node = unit.generated().get(GENERATED);
        var method = node.methods.stream().filter(m -> m.name.equals(placement.equals("kernel") ? "point" : "memo")).findFirst().orElseThrow();
        int parameter = placement.equals("scalar") ? 1 : 0;
        String annotation = placement.equals("conflict") ? "Global" : "Private";
        method.visitParameterAnnotation(parameter, "Lcom/sixik/gpu/api/annotations/" + annotation + ";", false).visitEnd();
        var failure = assertThrows(IllegalArgumentException.class, () -> JavaToGpuCompiler.compile(unit, TARGET));
        assertTrue(failure.getMessage().contains("GPU0123"), failure.getMessage());
    }

    /** Feature and resource validation runs before a program is handed to the driver. */
    @Test
    void validate_resourceAndFeatureLimits_rejectsUnsupportedPrograms() {
        ClDeviceInfo info = new ClDeviceInfo(1, 2, "test", "test", "test", "OpenCL 1.2", "test", "cl_khr_fp64", 4, 1,
            1L << 30, 1L << 28, 1, false);
        var limits = new ClDeviceLimits(32, 32, 0, 0, 16, 1024);
        var constants = JavaToGpuCompiler.compile(unit("constants", "([I)V"), TARGET).program();
        assertDoesNotThrow(() -> JavaToGpuCompiler.validate(constants, info, limits));
        var tooLarge = new ClProgram(constants.source(), constants.buildOptions(), 0, constants.kernels(), limits.constantMemoryBytes() + 1);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> JavaToGpuCompiler.validate(tooLarge, info, limits))
            .getMessage().contains("RT-D04"));
        var cas = JavaToGpuCompiler.compile(unit("localCas", "([I[I)V"), TARGET).program();
        assertTrue(assertThrows(IllegalArgumentException.class, () -> JavaToGpuCompiler.validate(cas, info,
            new ClDeviceLimits(3, 32, 0, 0, 16, 1024))).getMessage().contains("RT-D04"));
        var atomic64 = JavaToGpuCompiler.compile(unit("longCas", "([J)V"), TARGET).program();
        var atomicDevice = new ClDeviceInfo(1, 2, "test", "test", "test", "OpenCL 1.2", "test", "cl_khr_fp64 cl_khr_int64_base_atomics", 4, 1,
            1L << 30, 1L << 28, 1, false);
        var atomicUnavailable = new ClDeviceInfo(1, 2, "test", "test", "test", "OpenCL 1.2", "test", "cl_khr_fp64", 4, 1,
            1L << 30, 1L << 28, 1, false);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> JavaToGpuCompiler.validate(atomic64, atomicUnavailable, limits))
            .getMessage().contains("RT-D02"));
    }

    /** Implicit FMA rewrites follow the selected precision-specific hardware feature flags. */
    @Test
    void compileForDevice_hardwareFmaChangesOnlyOptimizerOptions() {
        var info = new ClDeviceInfo(1, 2, "test", "test", "test", "OpenCL 1.2", "test", "cl_khr_fp64", 4, 1,
            1L << 30, 1L << 28, 1, false);
        var unit = unit("contract", "([F[F[F[F)V");
        var withoutFma = JavaToGpuCompiler.compileForDevice(unit, info, new ClDeviceLimits(32768, 65536, 0, 0, 256, 4096));
        var withFma = JavaToGpuCompiler.compileForDevice(unit, info,
            new ClDeviceLimits(32768, 65536, 1L << 5, 1L << 3, 256, 4096));
        assertEquals(withoutFma.moduleId(), withFma.moduleId());
        assertFalse(withoutFma.program().source().contains("fma("), withoutFma.program().source());
        assertTrue(withFma.program().source().contains("fma("), withFma.program().source());
    }

    /** Actual DFC interpreter results must agree with both the Java device library and JavaToGpu IR. */
    @Test
    void density_actualNoiseAndSpline_matchesDfcAndIrInterpreters() {
        var data = DensityFixture.create();
        int first = data.spec().first.count, count = first + data.spec().second.count;
        for (int i = 0; i < data.expected().length; i++) {
            double x = (double) data.xyz()[3 * i] * 0.1;
            double y = (double) data.xyz()[3 * i + 1] * 0.2;
            double z = (double) data.xyz()[3 * i + 2] * 0.1;
            double actual = NoiseKernel.normal(data.permutation(), data.octaves(), first, count, data.spec().valueFactor, x, y, z);
            assertEquals(Double.doubleToRawLongBits(data.spec().getValue(x, y, z)), Double.doubleToRawLongBits(actual), "noise sample " + i);
            double spline = (double) NoiseKernel.spline((float) actual, -0.5f, 0.75f, -0.25f, 1.0f, 0.0f, 0.5f);
            assertEquals(Double.doubleToRawLongBits(data.expected()[i]), Double.doubleToRawLongBits(spline), "spline sample " + i);
        }
        var unit = unit("density", "([D[I[B[DIID)V");
        var jit = AsmJit.compile(unit, AsmJit.Options.DEFAULT.synthesizeLvt(true));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        double[] output = new double[data.expected().length];
        var run = Interpreter.run(jit.module(), NdRange.of1D(output.length), output, data.xyz(), data.permutation(), data.octaves(),
            first, count, data.spec().valueFactor);
        assertTrue(run.isOk(), run.diagnostics().toString());
        for (int i = 0; i < output.length; i++) assertEquals(Double.doubleToRawLongBits(data.expected()[i]), Double.doubleToRawLongBits(output[i]));
    }

    /** A real DFC noise/spline graph lowers to a JavaToGpu kernel with reusable packed tables. */
    @Test
    void dfcNoiseSplineGraph_compilesAndPacksAbiTables() {
        var data = DensityFixture.create();
        var packed = GpuNoiseTables.pack(List.of(data.spec()));
        assertEquals(data.permutation().length, packed.permutations().length);
        assertEquals(data.octaves().length, packed.octaves().length);
        assertEquals(0, packed.specs().get(0).permutationOffset());
        assertEquals(0, packed.specs().get(0).octaveOffset());
        assertEquals(data.spec().first.count, packed.specs().get(0).firstCount());
        assertEquals(data.spec().first.count + data.spec().second.count, packed.specs().get(0).octaveCount());
        assertArrayEquals(data.permutation(), packed.permutations());
        assertArrayEquals(data.octaves(), packed.octaves());

        var compiled = GpuJavaEmitter.compile(data.roots(), List.of(data.spec()), TARGET);
        assertEquals(List.copyOf(data.roots().keySet()), compiled.roots());
        assertEquals(4, compiled.splineTable().length);
        assertEquals("sample", compiled.program().kernel("sample").debugName());
        assertTrue(compiled.program().program().source().contains("__kernel"));
    }
}
