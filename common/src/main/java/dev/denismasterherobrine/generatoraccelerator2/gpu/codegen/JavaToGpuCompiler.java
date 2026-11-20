package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import com.sixik.gpu.codegen.opencl.ClProgram;
import com.sixik.gpu.codegen.opencl.EmitOptions;
import com.sixik.gpu.codegen.opencl.OpenClEmitter;
import com.sixik.gpu.codegen.opencl.Target;
import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.ir.Features;
import com.sixik.gpu.ir.optimizer.OptimizeOptions;
import com.sixik.gpu.ir.optimizer.Optimizer;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClDeviceInfo;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClDeviceLimits;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Compiles Java/ASM kernels for GA2's own OpenCL runtime, without a JavaToGpu runtime or native backend. */
public final class JavaToGpuCompiler {
    /** Prevents instantiation of this compiler utility. */
    private JavaToGpuCompiler() {}

    /**
     * Compiler output with stable logical entry names. Does not retain the class loader, ASM trees or IR.
     * @param program emitted source, options, ABI and resource usage
     * @param moduleId hash of the unoptimized common module
     * @param optimizationLevel actual optimization level, including budget downgrades
     * @param kernels logical Java method names mapped to their emitted ABI
     * @param diagnostics warnings and optimizer budget notes
     */
    public record Artifact(ClProgram program, String moduleId, int optimizationLevel,
                           Map<String, ClProgram.KernelAbi> kernels, List<String> diagnostics) {
        /** Copies collections so callers cannot modify the compiled entry mapping. */
        public Artifact {
            Objects.requireNonNull(program, "program");
            Objects.requireNonNull(moduleId, "moduleId");
            kernels = Map.copyOf(kernels);
            diagnostics = List.copyOf(diagnostics);
        }

        /**
         * Resolves an entry without depending on RELEASE kernel names.
         * @param logicalName original Java entry method name, unique within this artifact
         * @return emitted ABI
         * @throws IllegalArgumentException if the entry is absent
         */
        public ClProgram.KernelAbi kernel(String logicalName) {
            var kernel = kernels.get(logicalName);
            if (kernel == null) {
                throw new IllegalArgumentException("No JavaToGpu entry " + logicalName);
            }
            return kernel;
        }
    }

    /**
     * Frontend options for GA2: synthesized LVT and no time budget. Programs are built off the game threads once per world, and
     * JavaToGpu's default 2 s wall-clock budget is measured on a machine still busy loading the game: a slow start pushed the
     * optimizer to opt=0, which it reports as a failure, and the whole GPU program was turned off.
     */
    private static final AsmJit.Options FRONTEND = AsmJit.Options.DEFAULT.synthesizeLvt(true).withBudget(null);

    /**
     * Compiles with synthesized LVT and no compilation time budget.
     * @param unit generated classes, library, entries and bindings
     * @param target device capabilities used by code generation
     * @return compiled program with mapped entry names
     * @throws IllegalArgumentException on compilation diagnostics or ambiguous entry names
     */
    public static Artifact compile(AsmJit.Unit unit, Target target) {
        return compile(unit, target, FRONTEND, OptimizeOptions.DEFAULT);
    }

    /**
     * Compiles for a selected device, enabling implicit FMA transformations only when both precision modes advertise hardware FMA.
     * @param unit generated classes, entries and bindings
     * @param info selected device identity and extensions
     * @param limits selected device arithmetic and work limits
     * @return compiled artifact with device-appropriate optimizer settings
     */
    public static Artifact compileForDevice(AsmJit.Unit unit, ClDeviceInfo info, ClDeviceLimits limits) {
        return compile(unit, target(info, limits), FRONTEND,
            OptimizeOptions.DEFAULT.withHardwareFma(limits.fmaF32(), limits.fmaF64()));
    }

    /**
     * Compiles a unit, preserving function identity across optimizer reordering/removal.
     * @param unit generated classes, library, entries and bindings
     * @param target device capabilities used by code generation
     * @param frontend frontend options, including the total compilation time budget
     * @param optimizer optimizer settings; its budget is limited to the frontend's remaining budget
     * @return artifact independent of the compiler's input objects
     * @throws IllegalArgumentException on frontend, optimizer or code generation failure
     */
    public static Artifact compile(AsmJit.Unit unit, Target target, AsmJit.Options frontend, OptimizeOptions optimizer) {
        Objects.requireNonNull(unit, "unit");
        Objects.requireNonNull(target, "target");
        List<String> notes = new ArrayList<>();
        var jit = AsmJit.compile(unit, frontend);
        for (var diagnostic : jit.diagnostics()) {
            notes.add(AsmJit.position(diagnostic, unit) + ": " + diagnostic.code() + " " + diagnostic.message());
        }
        if (!jit.ok() || jit.module() == null || jit.kernels().size() != unit.entries().size()) {
            throw new IllegalArgumentException("JavaToGpu frontend: " + String.join("; ", notes));
        }
        var optimized = Optimizer.optimize(jit.module(), optimizer.withTimeBudget(jit.remaining(frontend)));
        if (!optimized.ok()) {
            throw new IllegalArgumentException("JavaToGpu optimizer: " + optimized.failures());
        }
        if (optimized.level() != optimizer.level()) {
            notes.add("JavaToGpu compiled at opt=" + optimized.level() + " (requested " + optimizer.level() + ")");
        }
        var emitted = OpenClEmitter.program(optimized.module(), target, EmitOptions.RELEASE);
        if (!emitted.isOk()) {
            throw new IllegalArgumentException("JavaToGpu codegen: " + emitted.diagnostics());
        }
        for (var diagnostic : emitted.diagnostics()) {
            notes.add(diagnostic.toString());
        }
        Map<String, ClProgram.KernelAbi> kernels = new LinkedHashMap<>();
        for (var entry : jit.kernels()) {
            int function = optimized.newIndexOf(entry.function());
            var abi = emitted.value().kernels().stream().filter(k -> k.function() == function).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("JavaToGpu lost entry " + entry.entry().name()));
            if (kernels.putIfAbsent(entry.entry().name(), abi) != null) {
                throw new IllegalArgumentException("Ambiguous JavaToGpu entry name " + entry.entry().name());
            }
        }
        var artifact = new Artifact(emitted.value(), jit.moduleId(), optimized.level(), kernels, notes);
        String dump = System.getProperty("generatoraccelerator2.gpu.dumpSource");
        if (dump != null) {
            try {
                var directory = java.nio.file.Path.of(dump);
                java.nio.file.Files.createDirectories(directory);
                java.nio.file.Files.writeString(directory.resolve("javatogpu-" + artifact.moduleId() + "-opt" + artifact.optimizationLevel() + ".cl"), artifact.program().source());
            } catch (java.io.IOException ignored) { /* A failed debugging aid must not disable world generation. */ }
        }
        return artifact;
    }

    /**
     * Describes the features actually available to generated kernels.
     * @param info selected device and extension list
     * @param limits queried device limits
     * @return code generation target; native approximate math is disabled
     */
    public static Target target(ClDeviceInfo info, ClDeviceLimits limits) {
        int features = info.hasFp64() ? Features.FP64 : 0;
        List<String> extensions = List.of(info.extensions().split("\\s+"));
        if (extensions.contains("cl_khr_int64_base_atomics")) {
            features |= Features.INT64_ATOMICS;
        }
        if (extensions.contains("cl_khr_int64_extended_atomics")) {
            features |= Features.INT64_EXT_ATOMICS;
        }
        if (limits.exactDivideSqrt()) {
            features |= Features.EXACT_DIVIDE_SQRT;
        }
        return new Target("opencl", info.vendor(), "gpu", features, 0, info.computeUnits(), 0, limits.exactDivideSqrt());
    }

    /**
     * Rejects programs exceeding known device capabilities before any driver build.
     * @param program compiler output for one program part
     * @param info selected device information
     * @param limits queried memory and work-group limits
     * @throws IllegalArgumentException if a required feature or resource is unavailable
     */
    public static void validate(ClProgram program, ClDeviceInfo info, ClDeviceLimits limits) {
        int missing = program.requiredFeatures() & ~target(info, limits).features();
        if (missing != 0) {
            throw new IllegalArgumentException("RT-D02: JavaToGpu requires " + Features.describe(missing));
        }
        if (program.constantBytes() > limits.constantMemoryBytes()) {
            throw new IllegalArgumentException("RT-D04: JavaToGpu constant tables need " + program.constantBytes()
                + " bytes, device has " + limits.constantMemoryBytes());
        }
        for (var kernel : program.kernels()) {
            if (kernel.localMemoryBytes() > limits.localMemoryBytes()) {
                throw new IllegalArgumentException("RT-D04: " + kernel.debugName() + " needs " + kernel.localMemoryBytes()
                    + " local bytes, device has " + limits.localMemoryBytes());
            }
            int[] group = kernel.reqdWorkGroup();
            long count = (long) Math.max(1, group[0]) * Math.max(1, group[1]) * Math.max(1, group[2]);
            if (count > limits.maxWorkGroupSize()) {
                throw new IllegalArgumentException("RT-L01: work-group exceeds device limit for " + kernel.debugName());
            }
            long argumentBytes = 0;
            for (var param : kernel.params()) {
                argumentBytes += param.kind() == ClProgram.Param.BUFFER ? Long.BYTES : param.size();
            }
            if (argumentBytes > limits.maxParameterBytes()) {
                throw new IllegalArgumentException("RT-D02: kernel argument size exceeds device limit for " + kernel.debugName());
            }
        }
    }
}
