package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import com.sixik.gpu.codegen.opencl.Target;
import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.frontend.asm.Bindings;
import com.sixik.gpu.frontend.asm.ClassSource;
import com.sixik.gpu.frontend.asm.Links;
import dev.denismasterherobrine.generatoraccelerator2.dfc.analysis.RefCount;
import dev.denismasterherobrine.generatoraccelerator2.dfc.analysis.CoordDeps;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.INode;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.BlendedSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.lift.StaticCalls;
import dev.denismasterherobrine.generatoraccelerator2.platform.Names;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.NoiseKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.BlockKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.APointKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.ClimateKernel;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;

/**
 * Lowers supported DFC graphs to JavaToGpu bytecode with explicit point, region and chunk evaluation policies.
 * Point mode treats markers transparently. Flat mode also mirrors NoiseChunk's constant ADD/MUL folding.
 * Column modes read filled flat planes; corners also read hoisted buffers. Listed-chunk FP64 corners evaluate each
 * chunk's own vanilla/enhanced beardifier, including sparse FP64 corner rechecks. Block and vein helpers read produced corners
 * in their distinct interpolation orders and link into full/sparse FP64 block decisions. APOINT preserves chunk flat ranges,
 * vertical WALK state and lazy FLOODED capture for preliminary surfaces/aquifer statuses. Checked cellular extern forms
 * share the existing global float table with spline records.
 */
public final class GpuJavaEmitter implements Opcodes {
    /** Device context: block xyz, global tables, private memo values/validity, flat buffer, private layout and hoist buffer. */
    private static final String NODE_DESC = "(III[B[D[F[D[B[D[I[D)D";
    /** Same context parameters as NODE_DESC, returning a binary32 spline value. */
    private static final String SPLINE_DESC = "(III[B[D[F[D[B[D[I[D)F";
    /** Same context as NODE_DESC, returning a JVM int expression. */
    private static final String INT_DESC = "(III[B[D[F[D[B[D[I[D)I";
    /** Point entry parameters: packed xyz, permutation/octave/spline tables, output, logical point count. */
    private static final String KERNEL_DESC = "([I[B[D[F[DI)V";
    /** Region entry parameters: three tables, output, quart origin X/Z and column counts X/Z. */
    private static final String FLAT_DESC = "([B[D[F[DIIII)V";
    /** Hoist entry: tables, flat input, hoist output, quart origin/shape, block origin and corner-column shape. */
    private static final String HOIST_DESC = "([B[D[F[D[DIIIIIIII)V";
    /** Corner entry: tables, flat/hoist inputs, output, quart origin/shape, block origin and corner XYZ shape. */
    private static final String CORNER_DESC = "([B[D[F[D[D[DIIIIIIIII)V";
    /** Listed-chunk corners: tables, region inputs/output, region geometry, list and packed structure buffers. */
    private static final String CHUNK_CORNER_DESC = "([B[D[F[D[D[DIIIIIIIIII[I[I[I[I[F[I)V";
    /** Listed-chunk corner ABI followed by sparse corner indices and active counters; n denotes sparse capacity. */
    private static final String RECHECK_CORNER_DESC = "([B[D[F[D[D[DIIIIIIIIII[I[I[I[I[F[I[I[I)V";
    /** Evaluation policies are explicit so flat markers cannot accidentally become transparent in a consumer stage. */
    private enum Mode { POINT, FLAT, HOIST, BHOIST, CORNER, CORNER_PC, RECHECK_CORNER, BLOCK, VEIN, APOINT, CLIMATE }
    /** Internal JVM name of primitive device helpers shipped in the mod. */
    private static final String NOISE_KERNEL = "dev/denismasterherobrine/generatoraccelerator2/gpu/kernel/NoiseKernel";
    /** Internal name of the primitive structure adaptation library. */
    private static final String BEARD_KERNEL = "dev/denismasterherobrine/generatoraccelerator2/gpu/kernel/BeardKernel";
    /** Internal name of the shipped block decision library and its linked graph callback. */
    private static final String BLOCK_KERNEL = "dev/denismasterherobrine/generatoraccelerator2/gpu/kernel/BlockKernel";
    /** Internal name of the surface/status device library. */
    private static final String APOINT_KERNEL = "dev/denismasterherobrine/generatoraccelerator2/gpu/kernel/APointKernel";
    /** Invisible annotation descriptor marking generated callable functions. */
    private static final String DEVICE_FUNCTION = "Lcom/sixik/gpu/api/annotations/DeviceFunction;";
    /** Stable owner name; generated classes remain per-compilation trees and are never loaded into the JVM. */
    private static final String GENERATED_OWNER = "ga2/generated/DfcGraph";

    /** Prevents construction of this preparation utility. */
    private GpuJavaEmitter() {}

    /**
     * Compiled kernel and the primitive tables it must bind at launch, without retained DFC or compiler trees.
     * @param program compiled source and ABI
     * @param noiseTables independent primitive noise tables
     * @param splineTable interleaved locations and derivatives, in floats
     * @param roots logical output names in buffer order
     */
    public record Compiled(JavaToGpuCompiler.Artifact program, GpuNoiseTables noiseTables, float[] splineTable,
                           List<String> roots) {
        /** Copies table/name storage so callers cannot mutate the prepared artifact. */
        public Compiled {
            Objects.requireNonNull(program, "program");
            Objects.requireNonNull(noiseTables, "noiseTables");
            splineTable = splineTable.clone();
            roots = List.copyOf(roots);
        }

        /** @return a private copy of the interleaved spline table */
        @Override
        public float[] splineTable() {
            return splineTable.clone();
        }
    }

    /**
     * Compiles named roots as a single one-dimensional kernel. Coordinates are packed as x/y/z
     * triples; output values are interleaved by point then root.
     *
     * @param roots named DFC expressions in output order
     * @param specs NormalNoise specs referenced by node indices
     * @param target device capabilities for JavaToGpu code generation
     * @return program plus packed noise and spline buffers
     * @throws IllegalArgumentException if a root uses a node outside this first lowering slice
     */
    public static Compiled compile(Map<String, Node> roots, List<NoiseSpec> specs, Target target) {
        Input input = lower(roots, specs);
        return new Compiled(JavaToGpuCompiler.compile(input.unit(), target), input.noiseTables(), input.splineTable(), input.roots());
    }

    /**
     * Compiles point roots including BlendedNoise.
     * @param roots named output expressions
     * @param specs NormalNoise descriptors
     * @param blended BlendedNoise descriptors
     * @param target selected device capabilities
     * @return compiled graph with independent tables
     */
    public static Compiled compile(Map<String, Node> roots, List<NoiseSpec> specs, List<BlendedSpec> blended, Target target) {
        Input input = lower(roots, specs, blended, false);
        return new Compiled(JavaToGpuCompiler.compile(input.unit(), target), input.noiseTables(), input.splineTable(), input.roots());
    }

    /**
     * Generated compiler input, retained only during compilation or test interpretation.
     * @param unit generated ASM and primitive helper class source
     * @param noiseTables independent noise data
     * @param splineTable independent spline data
     * @param roots output names in order
     */
    record Input(AsmJit.Unit unit, GpuNoiseTables noiseTables, float[] splineTable, List<String> roots) {}

    /**
     * Compiles surface walks and aquifer cell statuses in one program with shared primitive tables.
     * @param plan finalized point roots and context policies
     * @param specs normal noise descriptors
     * @param blended blended noise descriptors
     * @param target selected device capabilities
     * @return compiled three-entry point program
     */
    public static Compiled compilePoint(GpuPointPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, Target target) {
        Input input = lowerPoint(plan, specs, blended);
        return new Compiled(JavaToGpuCompiler.compile(input.unit(), target), input.noiseTables(), input.splineTable(), input.roots());
    }

    /**
     * Compiles climate columns and biome search over generated SinglePointContext callbacks.
     * @param plan finalized climate roots and policies
     * @param specs normal noises
     * @param blended blended noises
     * @param target device capabilities
     * @return two-entry program and independent primitive tables
     */
    public static Compiled compileClimate(GpuClimatePlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, Target target) {
        Input input = lowerClimate(plan, specs, blended);
        return new Compiled(JavaToGpuCompiler.compile(input.unit(), target), input.noiseTables(), input.splineTable(), input.roots());
    }

    /**
     * Lowers climate point roots. Every sample is inside its own chunk, so flat caches always read producer planes.
     * @param plan graph and output settings
     * @param specs normal noises
     * @param blended blended noises
     * @return temporary compiler input for compilation or interpretation
     */
    static Input lowerClimate(GpuClimatePlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended) {
        var noise = GpuNoiseTables.pack(specs, blended); var lowering = new Lowering(specs, noise, Mode.CLIMATE, plan.region);
        lowering.refCounts = RefCount.of(plan.roots); plan.roots.forEach(lowering::collect); lowering.packSplines();
        String owner = "ga2/generated/ClimateGraph", library = org.objectweb.asm.Type.getInternalName(ClimateKernel.class);
        ClassNode generated = graphClass(owner, lowering); String callback = "(I" + NODE_DESC.substring(1);
        MethodVisitor mv = generated.visitMethod(ACC_PUBLIC | ACC_STATIC, "value", callback, null, null);
        for (int p : new int[]{7, 8, 10}) mv.visitParameterAnnotation(p, "Lcom/sixik/gpu/api/annotations/Private;", false).visitEnd();
        mv.visitAnnotation(DEVICE_FUNCTION, false).visitEnd(); mv.visitCode(); Label start = new Label(), end = new Label(); mv.visitLabel(start);
        for (int root = 0; root < plan.roots.size(); root++) {
            Label next = new Label(); mv.visitVarInsn(ILOAD, 0); pushInt(mv, root); mv.visitJumpInsn(IF_ICMPNE, next);
            for (int p = 1; p <= 11; p++) mv.visitVarInsn(p <= 3 ? ILOAD : ALOAD, p);
            mv.visitMethodInsn(INVOKESTATIC, owner, lowering.nodeNames.get(plan.roots.get(root)), NODE_DESC, false); mv.visitInsn(DRETURN); mv.visitLabel(next);
        }
        mv.visitInsn(DCONST_0); mv.visitInsn(DRETURN); mv.visitLabel(end);
        var types = org.objectweb.asm.Type.getArgumentTypes(callback);
        for (int p = 0; p < types.length; p++) mv.visitLocalVariable("arg" + p, types[p].getDescriptor(), null, start, end, p);
        mv.visitMaxs(20, 12); mv.visitEnd();
        var bindings = Bindings.none().constant(library, "MEMOS", Math.max(1, lowering.memoIds.size()))
            .constant(library, "MIN_Y", plan.region.minY()).constant(library, "QUARTS_Y", plan.height / 4)
            .constant(library, "QUART_PARAMETERS", plan.quartParameters()).constant(library, "REGIONS", plan.regions ? 1 : 0)
            .constant(library, "TARGETS", plan.targets ? 1 : 0).constant(library, "HAND", plan.hand ? 1 : 0).table(library, "COLUMNS", plan.columns());
        var entries = List.of("climate", "biome").stream().map(name -> AsmJit.Entry.of(library, name, climateDescriptor(name))).toList();
        relaxInlining(generated);
        var unit = new AsmJit.Unit(ClassSource.of(ClimateKernel.class.getClassLoader()), Map.of(owner, generated), entries, bindings,
            Links.none().redirect(library, "value", callback, owner, "value", callback));
        return new Input(unit, noise, lowering.splineTable, List.of("climate", "biome"));
    }

    /** @param name climate or biome @return shipped entry's JVM descriptor */
    public static String climateDescriptor(String name) {
        return org.objectweb.asm.Type.getMethodDescriptor(java.util.Arrays.stream(ClimateKernel.class.getDeclaredMethods())
            .filter(method -> method.getName().equals(name)).findFirst().orElseThrow());
    }

    /**
     * Builds SinglePointContext helpers and links their dispatcher to the shipped point library.
     * @param plan point graph and settings
     * @param specs normal noises
     * @param blended blended noises
     * @return temporary compiler input for code generation or interpretation
     */
    static Input lowerPoint(GpuPointPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended) {
        GpuNoiseTables noise = GpuNoiseTables.pack(specs, blended);
        Lowering lowering = new Lowering(specs, noise, Mode.APOINT, plan.region);
        lowering.pointPlan = plan; lowering.refCounts = RefCount.of(plan.roots);
        plan.roots.forEach(lowering::collect); lowering.packSplines();
        int capture = lowering.memoIds.size(), memos = capture + 1;
        lowering.reservedBase = capture;
        int[] keep = new int[memos];
        for (var slot : lowering.memoIds.entrySet()) {
            if (lowering.walkMemo.containsValue(slot.getValue()) || lowering.pointDependencies.of(slot.getKey()).isXzOrConst()) keep[slot.getValue()] = 1;
        }
        String owner = "ga2/generated/APointGraph";
        ClassNode generated = graphClass(owner, lowering);
        String callback = "(I" + NODE_DESC.substring(1);
        MethodVisitor mv = generated.visitMethod(ACC_PUBLIC | ACC_STATIC, "value", callback, null, null);
        for (int p : new int[]{7, 8, 10}) mv.visitParameterAnnotation(p, "Lcom/sixik/gpu/api/annotations/Private;", false).visitEnd();
        mv.visitAnnotation(DEVICE_FUNCTION, false).visitEnd(); mv.visitCode();
        Label start = new Label(), end = new Label(); mv.visitLabel(start);
        for (int root = 0; root < plan.roots.size(); root++) {
            Label next = new Label(); mv.visitVarInsn(ILOAD, 0); pushInt(mv, root); mv.visitJumpInsn(IF_ICMPNE, next);
            for (int p = 1; p <= 11; p++) mv.visitVarInsn(p <= 3 ? ILOAD : ALOAD, p);
            mv.visitMethodInsn(INVOKESTATIC, owner, lowering.nodeNames.get(plan.roots.get(root)), NODE_DESC, false);
            mv.visitInsn(DRETURN); mv.visitLabel(next);
        }
        mv.visitInsn(DCONST_0); mv.visitInsn(DRETURN); mv.visitLabel(end);
        var types = org.objectweb.asm.Type.getArgumentTypes(callback);
        for (int p = 0; p < types.length; p++) mv.visitLocalVariable("arg" + p, types[p].getDescriptor(), null, start, end, p);
        mv.visitMaxs(20, 12); mv.visitEnd();
        Bindings bindings = Bindings.none();
        Map<String, Integer> settings = new LinkedHashMap<>();
        settings.put("MEMOS", memos); settings.put("CAPTURE", capture); settings.put("MIN_Y", plan.region.minY());
        settings.put("HEIGHT", plan.height); settings.put("CH", plan.region.cellHeight()); settings.put("MIN_GRID_Y", plan.minGridY);
        settings.put("CELLS_Y", plan.cellsY); settings.put("CELLS", plan.cellsPerChunk);
        settings.put("PER_CHUNK", plan.surfacePerChunk ? 1 : 0); settings.put("FLUID_LAVA", plan.fluidLava ? 1 : 0);
        settings.put("FLOODED", plan.cache2d == GpuGraphPlan.Cache2d.FLOODED ? 1 : 0);
        for (var setting : settings.entrySet()) bindings = bindings.constant(APOINT_KERNEL, setting.getKey(), setting.getValue());
        bindings = bindings.table(APOINT_KERNEL, "KEEP", keep).table(APOINT_KERNEL, "PICKER", plan.picker())
            .table(APOINT_KERNEL, "OX", new int[]{0, -2, -1, 0, 1, -3, -2, -1, 1, -2, -1, 0, 1})
            .table(APOINT_KERNEL, "OZ", new int[]{0, -1, -1, -1, -1, 0, 0, 0, 0, 1, 1, 1, 1});
        var entries = List.of("surface", "surfaceIn", "status").stream()
            .map(name -> AsmJit.Entry.of(APOINT_KERNEL, name, pointDescriptor(name))).toList();
        relaxInlining(generated);
        var unit = new AsmJit.Unit(ClassSource.of(APointKernel.class.getClassLoader()), Map.of(owner, generated), entries,
            bindings, Links.none().redirect(APOINT_KERNEL, "value", callback, owner, "value", callback));
        return new Input(unit, noise, lowering.splineTable, List.of("surface", "surfaceIn", "status"));
    }

    /**
     * Resolves a shipped point entry signature during cold compilation.
     * @param name surface, surfaceIn or status
     * @return JVM method descriptor
     */
    public static String pointDescriptor(String name) {
        return org.objectweb.asm.Type.getMethodDescriptor(java.util.Arrays.stream(APointKernel.class.getDeclaredMethods())
            .filter(method -> method.getName().equals(name)).findFirst().orElseThrow());
    }

    /**
     * Compiles FP64 block decisions with separately lowered block and vein interpolation policies.
     * @param plan immutable decision settings and finalized graph layouts
     * @param specs NormalNoise descriptors
     * @param blended BlendedNoise descriptors
     * @param target selected device capabilities
     * @param densityProbe whether to retain the existing region-indexed density diagnostic
     * @return compiled block kernel with independent primitive tables
     */
    public static Compiled compileBlock(GpuBlockPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, Target target, boolean densityProbe) {
        return compileBlock(plan, specs, blended, target, densityProbe, false);
    }

    /**
     * Compiles full or sparse FP64 block decisions using the same device library.
     * @param plan finalized graph and decision settings
     * @param specs normal noises
     * @param blended blended noises
     * @param target device capabilities
     * @param densityProbe whether to write region-indexed density diagnostics
     * @param recheck whether to consume the certified cell list over per-chunk cval planes
     * @return compiled full or sparse block stage
     */
    public static Compiled compileBlock(GpuBlockPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, Target target, boolean densityProbe, boolean recheck) {
        Input input = lowerBlock(plan, specs, blended, densityProbe, recheck);
        return new Compiled(JavaToGpuCompiler.compile(input.unit(), target), input.noiseTables(), input.splineTable(), input.roots());
    }

    /**
     * Builds the library-backed entry and generated callback targets without loading generated classes into the JVM.
     * @param plan block/vein roots and compile-time settings
     * @param specs normal noises
     * @param blended blended noises
     * @param densityProbe whether the entry writes density samples
     * @return temporary input for compilation or interpreter validation
     */
    static Input lowerBlock(GpuBlockPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, boolean densityProbe) {
        return lowerBlock(plan, specs, blended, densityProbe, false);
    }

    /**
     * Builds a full or sparse block entry with fixed corner-buffer policy.
     * @param plan graph and decision settings
     * @param specs normal noises
     * @param blended blended noises
     * @param densityProbe whether to emit density diagnostics
     * @param recheck whether to use sparse listed cells
     * @return temporary compiler input
     */
    static Input lowerBlock(GpuBlockPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, boolean densityProbe, boolean recheck) {
        GpuNoiseTables noise = GpuNoiseTables.pack(specs, blended);
        Lowering block = new Lowering(specs, noise, Mode.BLOCK, plan.region), vein = new Lowering(specs, noise, Mode.VEIN, plan.region);
        List<Node> veinRoots = plan.veins ? plan.veinRoots : List.of(new Node.Const(0), new Node.Const(0), new Node.Const(0));
        List<Node> blockRoots = List.of(plan.blockRoots.get(0), plan.aquifers ? plan.blockRoots.get(1) : new Node.Const(0));
        block.blockPlan = plan; vein.blockPlan = plan;
        block.refCounts = RefCount.of(blockRoots); vein.refCounts = RefCount.of(veinRoots);
        blockRoots.forEach(block::collect); veinRoots.forEach(vein::collect);
        block.packSplines(); vein.packSplines();
        int splineOffset = block.splineTable.length;
        vein.splineOffsets.replaceAll((spline, offset) -> offset + splineOffset);
        vein.externs.shift(splineOffset);
        float[] splines = java.util.Arrays.copyOf(block.splineTable, splineOffset + vein.splineTable.length);
        System.arraycopy(vein.splineTable, 0, splines, splineOffset, vein.splineTable.length);
        int reserved = Math.max(block.memoIds.size(), vein.memoIds.size());
        block.reservedBase = reserved; vein.reservedBase = reserved;
        String blockOwner = "ga2/generated/BlockGraph", veinOwner = "ga2/generated/VeinGraph", linkOwner = "ga2/generated/BlockLinks";
        ClassNode blockClass = graphClass(blockOwner, block), veinClass = graphClass(veinOwner, vein);
        ClassNode linkClass = new ClassNode(); linkClass.visit(V21, ACC_PUBLIC | ACC_FINAL, linkOwner, null, "java/lang/Object", null);
        String callback = "(I" + NODE_DESC.substring(1);
        MethodVisitor mv = linkClass.visitMethod(ACC_PUBLIC | ACC_STATIC, "value", callback, null, null);
        for (int p : new int[]{7, 8, 10}) mv.visitParameterAnnotation(p, "Lcom/sixik/gpu/api/annotations/Private;", false).visitEnd();
        mv.visitAnnotation(DEVICE_FUNCTION, false).visitEnd(); mv.visitCode();
        Label start = new Label(), end = new Label(); mv.visitLabel(start);
        List<Node> allRoots = new ArrayList<>(blockRoots); allRoots.addAll(veinRoots);
        for (int root = 0; root < allRoots.size(); root++) {
            Label next = new Label(); mv.visitVarInsn(ILOAD, 0); pushInt(mv, root); mv.visitJumpInsn(IF_ICMPNE, next);
            for (int p = 1; p <= 11; p++) mv.visitVarInsn(p <= 3 ? ILOAD : ALOAD, p);
            Lowering lowering = root < 2 ? block : vein;
            mv.visitMethodInsn(INVOKESTATIC, root < 2 ? blockOwner : veinOwner, lowering.nodeNames.get(allRoots.get(root)), NODE_DESC, false);
            mv.visitInsn(DRETURN); mv.visitLabel(next);
        }
        mv.visitInsn(DCONST_0); mv.visitInsn(DRETURN); mv.visitLabel(end);
        var callbackTypes = org.objectweb.asm.Type.getArgumentTypes(callback);
        String[] callbackNames = {"root", "x", "y", "z", "permutations", "octaves", "splines", "memo", "valid", "flat", "layout", "corners"};
        for (int p = 0; p < callbackTypes.length; p++) mv.visitLocalVariable(callbackNames[p], callbackTypes[p].getDescriptor(), null, start, end, p);
        mv.visitMaxs(20, 12); mv.visitEnd(); linkClass.visitEnd();
        boolean beard = block.nodes.stream().anyMatch(n -> n instanceof Node.Beardifier) || vein.nodes.stream().anyMatch(n -> n instanceof Node.Beardifier);
        Bindings bindings = Bindings.none();
        Map<String, Integer> settings = new LinkedHashMap<>();
        settings.put("RESERVED", reserved); settings.put("MEMOS", Math.max(1, reserved + 1 + plan.region.blockHoisted().size()));
        settings.put("CW", plan.region.cellWidth()); settings.put("CH", plan.region.cellHeight()); settings.put("MIN_Y", plan.region.minY());
        settings.put("HEIGHT", plan.height); settings.put("ROOTS", plan.region.corners().size()); settings.put("HOISTS", plan.region.blockHoisted().size());
        settings.put("CELLS", plan.cellsPerChunk); settings.put("MIN_GRID_Y", plan.minGridY);
        settings.put("PER_CHUNK", plan.perChunkCorners || recheck ? 1 : 0); settings.put("BEARD", beard ? 1 : 0);
        settings.put("AQUIFERS", plan.aquifers ? 1 : 0); settings.put("VEINS", plan.veins ? 1 : 0);
        settings.put("FLUID_LAVA", plan.fluidLava ? 1 : 0); settings.put("LIQUIDS", plan.liquidRegions ? 1 : 0);
        settings.put("WRITE_DENSITY", densityProbe ? 1 : 0);
        settings.put("RECHECK", recheck ? 1 : 0);
        for (var setting : settings.entrySet()) bindings = bindings.constant(BLOCK_KERNEL, setting.getKey(), setting.getValue());
        bindings = bindings.table(BLOCK_KERNEL, "PICKER", plan.picker()).table(BLOCK_KERNEL, "CANONICAL", plan.canonical());
        Links links = Links.none().redirect(BLOCK_KERNEL, "value", callback, linkOwner, "value", callback);
        AsmJit.Entry entry = AsmJit.Entry.of(BLOCK_KERNEL, "block", blockDescriptor());
        relaxInlining(blockClass, veinClass, linkClass);
        var unit = new AsmJit.Unit(ClassSource.of(BlockKernel.class.getClassLoader()),
            Map.of(blockOwner, blockClass, veinOwner, veinClass, linkOwner, linkClass), List.of(entry), bindings, links);
        return new Input(unit, noise, splines, List.of("block"));
    }

    /** @return shipped block kernel's JVM descriptor, read during cold preparation */
    public static String blockDescriptor() {
        return org.objectweb.asm.Type.getMethodDescriptor(java.util.Arrays.stream(BlockKernel.class.getDeclaredMethods())
            .filter(method -> method.getName().equals("block")).findFirst().orElseThrow());
    }

    /**
     * Emits named generated helpers for a prepared evaluation policy.
     * @param owner generated internal class name
     * @param lowering assigned nodes and private state layout
     * @return generated class tree, never loaded into the host JVM
     */
    private static ClassNode graphClass(String owner, Lowering lowering) {
        ClassNode generated = new ClassNode(); generated.visit(V21, ACC_PUBLIC | ACC_FINAL | ACC_SUPER, owner, null, "java/lang/Object", null);
        generated.visitSource("ga2/dfc/" + lowering.mode.name().toLowerCase(java.util.Locale.ROOT), null);
        for (Node node : lowering.nodes) lowering.emitNode(generated, owner, node);
        for (Node.SplineSpec spline : lowering.splines) lowering.emitSpline(generated, owner, spline);
        for (INode integer : lowering.ints) lowering.emitInt(generated, owner, integer);
        generated.visitEnd(); return generated;
    }

    /**
     * Creates point bytecode without loading generated JVM classes or retaining Minecraft objects in the result.
     * @param roots ordered named expressions
     * @param specs CPU noise descriptors
     * @return temporary compiler input
     * @throws IllegalArgumentException when an expression is outside the supported subset
     */
    static Input lower(Map<String, Node> roots, List<NoiseSpec> specs) {
        return lower(roots, specs, List.of(), false);
    }

    /**
     * Compiles the flat-cache children in their existing buffer order, using the NoiseChunk constant-folding policy.
     * @param roots flat-cache children, at least one
     * @param specs shared NormalNoise specs
     * @param target selected device capabilities
     * @return flat kernel and independent packed tables
     * @throws IllegalArgumentException when a child cannot be expressed by this backend
     */
    public static Compiled compileFlat(List<Node> roots, List<NoiseSpec> specs, Target target) {
        return compileFlat(roots, specs, List.of(), target);
    }

    /**
     * Compiles a flat stage with both noise table formats.
     * @param roots ordered flat children
     * @param specs normal noises
     * @param blended blended noises
     * @param target device capabilities
     * @return compiled flat stage
     */
    public static Compiled compileFlat(List<Node> roots, List<NoiseSpec> specs, List<BlendedSpec> blended, Target target) {
        Map<String, Node> named = new LinkedHashMap<>();
        for (int i = 0; i < roots.size(); i++) named.put("flat" + i, roots.get(i));
        Input input = lower(named, specs, blended, true);
        return new Compiled(JavaToGpuCompiler.compile(input.unit(), target), input.noiseTables(), input.splineTable(), input.roots());
    }

    /**
     * Compiles corner-column hoisted roots that consume the region's flat-cache buffer.
     * @param plan backend-independent flat and hoist layouts
     * @param specs NormalNoise descriptors
     * @param blended BlendedNoise descriptors
     * @param target selected device capabilities
     * @return compiled hoist stage with independent tables
     * @throws IllegalArgumentException for missing roots or unsupported context-sensitive expressions
     */
    public static Compiled compileHoist(GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, Target target) {
        Input input = lowerHoist(plan, specs, blended);
        return new Compiled(JavaToGpuCompiler.compile(input.unit(), target), input.noiseTables(), input.splineTable(), input.roots());
    }

    /**
     * Builds hoist input for compilation or interpretation.
     * @param plan flat identities, ordered hoist roots and corner spacing
     * @param specs normal noises
     * @param blended blended noises
     * @return temporary compiler input
     */
    static Input lowerHoist(GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended) {
        Map<String, Node> named = new LinkedHashMap<>();
        for (int i = 0; i < plan.hoisted().size(); i++) named.put("hoist" + i, plan.hoisted().get(i));
        return lower(named, specs, blended, Mode.HOIST, plan);
    }

    /**
     * Compiles X/Z block-tree roots at one sample per block column, consuming the region's flat planes.
     * @param plan immutable region layout with block-column roots
     * @param specs normal noises
     * @param blended blended noises
     * @param target selected device capabilities
     * @return compiled block-hoist stage with independent primitive tables
     */
    public static Compiled compileBlockHoist(GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, Target target) {
        Input input = lowerBlockHoist(plan, specs, blended);
        return new Compiled(JavaToGpuCompiler.compile(input.unit(), target), input.noiseTables(), input.splineTable(), input.roots());
    }

    /**
     * Builds block-column compiler input for compilation or oracle interpretation.
     * @param plan flat layout and ordered block-hoist roots
     * @param specs normal noises
     * @param blended blended noises
     * @return temporary compiler input
     */
    static Input lowerBlockHoist(GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended) {
        Map<String, Node> named = new LinkedHashMap<>();
        for (int i = 0; i < plan.blockHoisted().size(); i++) named.put("bhoist" + i, plan.blockHoisted().get(i));
        return lower(named, specs, blended, Mode.BHOIST, plan);
    }

    /**
     * Compiles shared FP64 corners without chunk-specific structure contributions.
     * @param plan immutable flat, hoist and corner layout
     * @param specs normal noises
     * @param blended blended noises
     * @param target device capabilities
     * @return corner program and independent tables
     * @throws IllegalArgumentException for unsupported state, including beardifier
     */
    public static Compiled compileCorner(GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, Target target) {
        Input input = lowerCorner(plan, specs, blended);
        return new Compiled(JavaToGpuCompiler.compile(input.unit(), target), input.noiseTables(), input.splineTable(), input.roots());
    }

    /**
     * Builds corner compiler input for compilation or oracle interpretation.
     * @param plan immutable region layout
     * @param specs normal noises
     * @param blended blended noises
     * @return temporary compiler input
     */
    static Input lowerCorner(GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended) {
        return lowerCorners(plan, specs, blended, Mode.CORNER);
    }

    /**
     * Compiles FP64 corners with each listed chunk's own structure adaptation.
     * @param plan immutable region layouts and corner roots
     * @param specs normal noises
     * @param blended blended noises
     * @param target selected device capabilities
     * @return listed-chunk corner program and independent primitive tables
     */
    public static Compiled compileChunkCorner(GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, Target target) {
        Input input = lowerChunkCorner(plan, specs, blended);
        return new Compiled(JavaToGpuCompiler.compile(input.unit(), target), input.noiseTables(), input.splineTable(), input.roots());
    }

    /**
     * Builds listed-chunk compiler input for compilation or interpretation.
     * @param plan immutable region geometry and corner roots
     * @param specs normal noises
     * @param blended blended noises
     * @return temporary compiler input
     */
    static Input lowerChunkCorner(GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended) {
        return lowerCorners(plan, specs, blended, Mode.CORNER_PC);
    }

    /**
     * Compiles sparse FP64 corner rechecks into the same per-chunk output layout as full corner filling.
     * @param plan immutable corner geometry and ordered roots
     * @param specs normal noises
     * @param blended blended noises
     * @param target selected device capabilities
     * @return sparse corner program with independent primitive tables
     */
    public static Compiled compileRecheckCorner(GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, Target target) {
        Input input = lowerRecheckCorner(plan, specs, blended);
        return new Compiled(JavaToGpuCompiler.compile(input.unit(), target), input.noiseTables(), input.splineTable(), input.roots());
    }

    /**
     * Builds sparse corner input for compilation or independent IR interpretation.
     * @param plan region layouts and corner roots
     * @param specs normal noises
     * @param blended blended noises
     * @return temporary compiler input
     */
    static Input lowerRecheckCorner(GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended) {
        return lowerCorners(plan, specs, blended, Mode.RECHECK_CORNER);
    }

    /**
     * Names shared or listed-chunk corner roots in the same plane order.
     * @param plan region layout
     * @param specs normal noises
     * @param blended blended noises
     * @param mode shared or chunk-specific corner policy
     * @return temporary compiler input
     */
    private static Input lowerCorners(GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, Mode mode) {
        Map<String, Node> named = new LinkedHashMap<>();
        for (int i = 0; i < plan.corners().size(); i++) named.put("corner" + i, plan.corners().get(i));
        return lower(named, specs, blended, mode, plan);
    }

    /**
     * Builds point or region-flat entry bytecode over the same primitive graph.
     * @param roots ordered named expressions
     * @param specs CPU noise descriptors
     * @param blended BlendedNoise descriptors
     * @param flat whether to use the region entry and chunk arithmetic policy
     * @return compiler input with no retained CPU graph
     * @throws IllegalArgumentException for missing roots, invalid tables or unsupported nodes
     */
    static Input lower(Map<String, Node> roots, List<NoiseSpec> specs, List<BlendedSpec> blended, boolean flat) {
        return lower(roots, specs, blended, flat ? Mode.FLAT : Mode.POINT, null);
    }

    /**
     * Lowers a graph with an explicit marker policy and region layout.
     * @param roots named roots in output order
     * @param specs normal noises
     * @param blended blended noises
     * @param mode evaluation policy
     * @param plan region layout, required in hoist mode
     * @return generated compiler input
     */
    private static Input lower(Map<String, Node> roots, List<NoiseSpec> specs, List<BlendedSpec> blended, Mode mode, GpuGraphPlan plan) {
        Objects.requireNonNull(roots, "roots");
        Objects.requireNonNull(specs, "specs");
        if (roots.isEmpty()) {
            throw new IllegalArgumentException("A JavaToGpu DFC kernel needs at least one root");
        }
        LinkedHashMap<String, Node> orderedRoots = new LinkedHashMap<>(roots);
        for (var entry : orderedRoots.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank() || entry.getValue() == null) {
                throw new IllegalArgumentException("DFC roots need non-empty names and non-null nodes");
            }
        }

        GpuNoiseTables noiseTables = GpuNoiseTables.pack(specs, blended);
        Lowering lowering = new Lowering(specs, noiseTables, mode, plan);
        List<Node> rootNodes = new ArrayList<>(orderedRoots.values());
        lowering.refCounts = RefCount.of(rootNodes);
        for (Node root : rootNodes) {
            lowering.collect(root);
        }
        lowering.packSplines();

        String owner = GENERATED_OWNER;
        ClassNode generated = new ClassNode();
        generated.visit(V21, ACC_PUBLIC | ACC_FINAL | ACC_SUPER, owner, null, "java/lang/Object", null);
        generated.visitSource("ga2/dfc/java-to-gpu", null);
        for (Node node : lowering.nodes) {
            lowering.emitNode(generated, owner, node);
        }
        for (Node.SplineSpec spline : lowering.splines) {
            lowering.emitSpline(generated, owner, spline);
        }
        for (INode integer : lowering.ints) {
            lowering.emitInt(generated, owner, integer);
        }
        switch (mode) {
            case FLAT -> emitFlatKernel(generated, owner, rootNodes, lowering);
            case HOIST, BHOIST -> emitHoistKernel(generated, owner, rootNodes, lowering);
            case CORNER -> emitCornerKernel(generated, owner, rootNodes, lowering);
            case CORNER_PC, RECHECK_CORNER -> emitChunkCornerKernel(generated, owner, rootNodes, lowering);
            case POINT -> emitKernel(generated, owner, orderedRoots, lowering);
            default -> throw new IllegalArgumentException("Block contexts require lowerBlock");
        }
        generated.visitEnd();

        String entryName = switch (mode) { case POINT -> "sample"; case FLAT -> "flat"; case HOIST -> "hoist"; case BHOIST -> "bhoist"; case CORNER -> "corner"; case CORNER_PC -> "corner_pc"; case RECHECK_CORNER -> "recheck_corners"; default -> throw new IllegalArgumentException("Block context"); };
        String entryDescriptor = switch (mode) { case POINT -> KERNEL_DESC; case FLAT -> FLAT_DESC; case HOIST, BHOIST -> HOIST_DESC; case CORNER -> CORNER_DESC; case CORNER_PC -> CHUNK_CORNER_DESC; case RECHECK_CORNER -> RECHECK_CORNER_DESC; default -> throw new IllegalArgumentException("Block context"); };
        AsmJit.Entry entry = new AsmJit.Entry(owner, entryName, entryDescriptor,
            Map.of("compilationProperties", "exact=true;opt=2"), null);
        relaxInlining(generated);
        AsmJit.Unit unit = new AsmJit.Unit(ClassSource.of(NoiseKernel.class.getClassLoader()),
            Map.of(owner, generated), List.of(entry), Bindings.none(), Links.none());
        return new Input(unit, noiseTables, lowering.splineTable(), List.copyOf(orderedRoots.keySet()));
    }

    /**
     * Emits each listed chunk's independent corner planes, including distinct values on shared chunk borders.
     * For g, li=g/(pc*ncy), column=(g%(pc*ncy))/ncy and cy=g%ncy, with pc=(16/cellWidth+1)^2.
     * Sparse mode first selects root=g/capacity and reads the corner index from the device list at g%capacity;
     * only indices below counts[1] are touched. Its output retains the full chunk/root/column/Y layout.
     * The list selects a region chunk; its own beard density is stored in a reserved private memo element.
     * @param generated destination class
     * @param owner generated internal name
     * @param roots corner planes in buffer order
     * @param lowering assigned helper names, scratch and region geometry
     */
    private static void emitChunkCornerKernel(ClassNode generated, String owner, List<Node> roots, Lowering lowering) {
        boolean sparse = lowering.mode == Mode.RECHECK_CORNER;
        boolean beard = lowering.nodes.stream().anyMatch(node -> node instanceof Node.Beardifier);
        int shift = sparse ? 2 : 0;
        int global = 22 + shift, chunkSamples = 23 + shift, listed = 24 + shift, remainder = 25 + shift;
        int column = 26 + shift, cy = 27 + shift, chunk = 28 + shift, ix = 29 + shift, iz = 30 + shift;
        int lcx = 31 + shift, lcz = 32 + shift, x = 33 + shift, y = 34 + shift, z = 35 + shift;
        int memo = 36 + shift, valid = 37 + shift, layout = 38 + shift, rootIndex = 39 + shift;
        MethodVisitor mv = generated.visitMethod(ACC_PUBLIC | ACC_STATIC, sparse ? "recheck_corners" : "corner_pc",
            sparse ? RECHECK_CORNER_DESC : CHUNK_CORNER_DESC, null, null);
        mv.visitCode();
        Label start = new Label(), done = new Label(); mv.visitLabel(start);
        int per = 16 / lowering.plan.cellWidth(), width = per + 1, pc = width * width;
        pushInt(mv, 0); mv.visitMethodInsn(INVOKESTATIC, "com/sixik/gpu/api/Gpu", "getGlobalId", "(I)I", false);
        mv.visitVarInsn(ISTORE, global);
        pushInt(mv, pc); mv.visitVarInsn(ILOAD, 13); mv.visitInsn(IMUL); mv.visitVarInsn(ISTORE, chunkSamples);
        if (sparse) {
            mv.visitVarInsn(ILOAD, global); mv.visitVarInsn(ILOAD, 15); mv.visitInsn(IDIV); mv.visitVarInsn(ISTORE, rootIndex);
            mv.visitVarInsn(ILOAD, rootIndex); pushInt(mv, roots.size()); mv.visitJumpInsn(IF_ICMPGE, done);
            mv.visitVarInsn(ILOAD, global); mv.visitVarInsn(ILOAD, 15); mv.visitInsn(IREM); mv.visitVarInsn(ISTORE, remainder);
            mv.visitVarInsn(ILOAD, remainder); mv.visitVarInsn(ALOAD, 23); pushInt(mv, 1); mv.visitInsn(IALOAD);
            mv.visitJumpInsn(IF_ICMPGE, done);
            mv.visitVarInsn(ALOAD, 22); mv.visitVarInsn(ILOAD, remainder); mv.visitInsn(IALOAD); mv.visitVarInsn(ISTORE, global);
        } else {
            mv.visitVarInsn(ILOAD, global); mv.visitVarInsn(ILOAD, 15); mv.visitVarInsn(ILOAD, chunkSamples); mv.visitInsn(IMUL);
            mv.visitJumpInsn(IF_ICMPGE, done);
        }
        mv.visitVarInsn(ILOAD, global); mv.visitVarInsn(ILOAD, chunkSamples); mv.visitInsn(IDIV); mv.visitVarInsn(ISTORE, listed);
        mv.visitVarInsn(ILOAD, global); mv.visitVarInsn(ILOAD, chunkSamples); mv.visitInsn(IREM); mv.visitVarInsn(ISTORE, remainder);
        mv.visitVarInsn(ILOAD, remainder); mv.visitVarInsn(ILOAD, 13); mv.visitInsn(IDIV); mv.visitVarInsn(ISTORE, column);
        mv.visitVarInsn(ILOAD, remainder); mv.visitVarInsn(ILOAD, 13); mv.visitInsn(IREM); mv.visitVarInsn(ISTORE, cy);
        mv.visitVarInsn(ALOAD, 16); mv.visitVarInsn(ILOAD, listed); mv.visitInsn(IALOAD); mv.visitVarInsn(ISTORE, chunk);
        mv.visitVarInsn(ILOAD, chunk); mv.visitVarInsn(ILOAD, 14); mv.visitInsn(IDIV); mv.visitVarInsn(ISTORE, ix);
        mv.visitVarInsn(ILOAD, chunk); mv.visitVarInsn(ILOAD, 14); mv.visitInsn(IREM); mv.visitVarInsn(ISTORE, iz);
        mv.visitVarInsn(ILOAD, column); pushInt(mv, width); mv.visitInsn(IDIV); mv.visitVarInsn(ISTORE, lcx);
        mv.visitVarInsn(ILOAD, column); pushInt(mv, width); mv.visitInsn(IREM); mv.visitVarInsn(ISTORE, lcz);
        mv.visitVarInsn(ILOAD, 10); mv.visitVarInsn(ILOAD, ix); pushInt(mv, 16); mv.visitInsn(IMUL); mv.visitInsn(IADD);
        mv.visitVarInsn(ILOAD, lcx); pushInt(mv, lowering.plan.cellWidth()); mv.visitInsn(IMUL); mv.visitInsn(IADD); mv.visitVarInsn(ISTORE, x);
        pushInt(mv, lowering.plan.minY() / lowering.plan.cellHeight()); mv.visitVarInsn(ILOAD, cy); mv.visitInsn(IADD);
        pushInt(mv, lowering.plan.cellHeight()); mv.visitInsn(IMUL); mv.visitVarInsn(ISTORE, y);
        mv.visitVarInsn(ILOAD, 11); mv.visitVarInsn(ILOAD, iz); pushInt(mv, 16); mv.visitInsn(IMUL); mv.visitInsn(IADD);
        mv.visitVarInsn(ILOAD, lcz); pushInt(mv, lowering.plan.cellWidth()); mv.visitInsn(IMUL); mv.visitInsn(IADD); mv.visitVarInsn(ISTORE, z);
        pushInt(mv, lowering.memoIds.size() + 1); mv.visitIntInsn(NEWARRAY, T_DOUBLE); mv.visitVarInsn(ASTORE, memo);
        pushInt(mv, Math.max(1, lowering.memoIds.size())); mv.visitIntInsn(NEWARRAY, T_BYTE); mv.visitVarInsn(ASTORE, valid);
        pushInt(mv, 5); mv.visitIntInsn(NEWARRAY, T_INT); mv.visitVarInsn(ASTORE, layout);
        int[] layoutArgs = {6, 7, 9, 8};
        for (int i = 0; i < layoutArgs.length; i++) {
            mv.visitVarInsn(ALOAD, layout); pushInt(mv, i); mv.visitVarInsn(ILOAD, layoutArgs[i]);
            if (i == 3) { mv.visitVarInsn(ILOAD, 9); mv.visitInsn(IMUL); }
            mv.visitInsn(IASTORE);
        }
        mv.visitVarInsn(ALOAD, layout); pushInt(mv, 4);
        mv.visitVarInsn(ILOAD, ix); pushInt(mv, per); mv.visitInsn(IMUL); mv.visitVarInsn(ILOAD, lcx); mv.visitInsn(IADD);
        mv.visitVarInsn(ILOAD, 12); mv.visitInsn(IMUL);
        mv.visitVarInsn(ILOAD, iz); pushInt(mv, per); mv.visitInsn(IMUL); mv.visitInsn(IADD);
        mv.visitVarInsn(ILOAD, lcz); mv.visitInsn(IADD);
        pushInt(mv, Math.max(1, lowering.plan.hoisted().size())); mv.visitInsn(IMUL); mv.visitInsn(IASTORE);
        if (!sparse && beard) emitCornerBeard(mv, lowering, memo, listed, x, y, z);
        for (int r = 0; r < roots.size(); r++) {
            Label nextRoot = new Label();
            if (sparse) {
                mv.visitVarInsn(ILOAD, rootIndex); pushInt(mv, r); mv.visitJumpInsn(IF_ICMPNE, nextRoot);
                if (beard) emitCornerBeard(mv, lowering, memo, listed, x, y, z);
            }
            mv.visitVarInsn(ALOAD, 5); mv.visitVarInsn(ILOAD, listed); pushInt(mv, roots.size()); mv.visitInsn(IMUL);
            pushInt(mv, r); mv.visitInsn(IADD); pushInt(mv, pc); mv.visitInsn(IMUL); mv.visitVarInsn(ILOAD, column); mv.visitInsn(IADD);
            mv.visitVarInsn(ILOAD, 13); mv.visitInsn(IMUL); mv.visitVarInsn(ILOAD, cy); mv.visitInsn(IADD);
            mv.visitVarInsn(ILOAD, x); mv.visitVarInsn(ILOAD, y); mv.visitVarInsn(ILOAD, z);
            mv.visitVarInsn(ALOAD, 0); mv.visitVarInsn(ALOAD, 1); mv.visitVarInsn(ALOAD, 2);
            mv.visitVarInsn(ALOAD, memo); mv.visitVarInsn(ALOAD, valid);
            mv.visitVarInsn(ALOAD, 3); mv.visitVarInsn(ALOAD, layout); mv.visitVarInsn(ALOAD, 4);
            mv.visitMethodInsn(INVOKESTATIC, owner, lowering.nodeNames.get(roots.get(r)), NODE_DESC, false); mv.visitInsn(DASTORE);
            mv.visitLabel(nextRoot);
        }
        mv.visitLabel(done); mv.visitInsn(RETURN);
        Label end = new Label(); mv.visitLabel(end);
        String[] names = {"permutation", "octaves", "splineTable", "flat", "hoist", "output", "qx0", "qz0", "nqx", "nqz",
            "bx0", "bz0", "ncz", "ncy", "hchunks", "n", "list", "pieces", "junctions", "beardIndex", "beardKernel", "enhanced",
            "index", "chunkSamples", "li", "remainder", "column", "cy", "chunk", "ix", "iz", "lcx", "lcz", "x", "y", "z", "memo", "memoValid", "layout"};
        String[] descriptors = {"[B", "[D", "[F", "[D", "[D", "[D", "I", "I", "I", "I", "I", "I", "I", "I", "I", "I",
            "[I", "[I", "[I", "[I", "[F", "[I", "I", "I", "I", "I", "I", "I", "I", "I", "I", "I", "I", "I", "I", "I", "[D", "[B", "[I"};
        for (int i = 0; i < names.length; i++) mv.visitLocalVariable(names[i], descriptors[i], null, start, end, i < 22 ? i : i + shift);
        if (sparse) {
            mv.visitLocalVariable("cornerList", "[I", null, start, end, 22);
            mv.visitLocalVariable("counts", "[I", null, start, end, 23);
            mv.visitLocalVariable("rootIndex", "I", null, start, end, rootIndex);
        }
        mv.visitMaxs(96, sparse ? 42 : 39); mv.visitEnd();
    }

    /**
     * Stores one sample's structure density in the reserved private memo slot.
     * @param mv destination entry
     * @param lowering planned scratch indices
     * @param memo private double-array local
     * @param listed listed-chunk index local
     * @param x block X local
     * @param y block Y local
     * @param z block Z local
     */
    private static void emitCornerBeard(MethodVisitor mv, Lowering lowering, int memo, int listed, int x, int y, int z) {
        mv.visitVarInsn(ALOAD, memo); pushInt(mv, lowering.memoIds.size());
        mv.visitVarInsn(ALOAD, 17); mv.visitVarInsn(ALOAD, 18); mv.visitVarInsn(ALOAD, 19);
        mv.visitVarInsn(ALOAD, 20); mv.visitVarInsn(ALOAD, 21);
        mv.visitVarInsn(ILOAD, listed); mv.visitVarInsn(ILOAD, x); mv.visitVarInsn(ILOAD, y); mv.visitVarInsn(ILOAD, z);
        mv.visitMethodInsn(INVOKESTATIC, BEARD_KERNEL, "density", "([I[I[I[F[IIIII)D", false); mv.visitInsn(DASTORE);
    }

    /**
     * Emits root-major shared corners. For g, column=g/ncy and y=minY+(g%ncy)*cellHeight;
     * X/Z are bx0+(column/ncz)*cellWidth and bz0+(column%ncz)*cellWidth.
     * @param generated destination class
     * @param owner generated internal name
     * @param roots corner planes in buffer order
     * @param lowering assigned helpers and region layout
     */
    private static void emitCornerKernel(ClassNode generated, String owner, List<Node> roots, Lowering lowering) {
        MethodVisitor mv = generated.visitMethod(ACC_PUBLIC | ACC_STATIC, "corner", CORNER_DESC, null, null);
        mv.visitCode();
        Label start = new Label(), done = new Label(); mv.visitLabel(start);
        pushInt(mv, 0); mv.visitMethodInsn(INVOKESTATIC, "com/sixik/gpu/api/Gpu", "getGlobalId", "(I)I", false);
        mv.visitVarInsn(ISTORE, 15);
        mv.visitVarInsn(ILOAD, 12); mv.visitVarInsn(ILOAD, 13); mv.visitInsn(IMUL);
        mv.visitVarInsn(ILOAD, 14); mv.visitInsn(IMUL); mv.visitVarInsn(ISTORE, 24);
        mv.visitVarInsn(ILOAD, 15); mv.visitVarInsn(ILOAD, 24); mv.visitJumpInsn(IF_ICMPGE, done);
        mv.visitVarInsn(ILOAD, 15); mv.visitVarInsn(ILOAD, 14); mv.visitInsn(IDIV); mv.visitVarInsn(ISTORE, 16);
        mv.visitVarInsn(ILOAD, 15); mv.visitVarInsn(ILOAD, 14); mv.visitInsn(IREM); mv.visitVarInsn(ISTORE, 17);
        mv.visitVarInsn(ILOAD, 10); mv.visitVarInsn(ILOAD, 16); mv.visitVarInsn(ILOAD, 13); mv.visitInsn(IDIV);
        pushInt(mv, lowering.plan.cellWidth()); mv.visitInsn(IMUL); mv.visitInsn(IADD); mv.visitVarInsn(ISTORE, 18);
        pushInt(mv, lowering.plan.minY() / lowering.plan.cellHeight()); mv.visitVarInsn(ILOAD, 17); mv.visitInsn(IADD);
        pushInt(mv, lowering.plan.cellHeight()); mv.visitInsn(IMUL); mv.visitVarInsn(ISTORE, 19);
        mv.visitVarInsn(ILOAD, 11); mv.visitVarInsn(ILOAD, 16); mv.visitVarInsn(ILOAD, 13); mv.visitInsn(IREM);
        pushInt(mv, lowering.plan.cellWidth()); mv.visitInsn(IMUL); mv.visitInsn(IADD); mv.visitVarInsn(ISTORE, 20);
        pushInt(mv, Math.max(1, lowering.memoIds.size())); mv.visitIntInsn(NEWARRAY, T_DOUBLE); mv.visitVarInsn(ASTORE, 21);
        pushInt(mv, Math.max(1, lowering.memoIds.size())); mv.visitIntInsn(NEWARRAY, T_BYTE); mv.visitVarInsn(ASTORE, 22);
        pushInt(mv, 5); mv.visitIntInsn(NEWARRAY, T_INT); mv.visitVarInsn(ASTORE, 23);
        int[] layoutArgs = {6, 7, 9, 8};
        for (int i = 0; i < layoutArgs.length; i++) {
            mv.visitVarInsn(ALOAD, 23); pushInt(mv, i); mv.visitVarInsn(ILOAD, layoutArgs[i]);
            if (i == 3) { mv.visitVarInsn(ILOAD, 9); mv.visitInsn(IMUL); }
            mv.visitInsn(IASTORE);
        }
        mv.visitVarInsn(ALOAD, 23); pushInt(mv, 4); mv.visitVarInsn(ILOAD, 16);
        pushInt(mv, Math.max(1, lowering.plan.hoisted().size())); mv.visitInsn(IMUL); mv.visitInsn(IASTORE);
        for (int r = 0; r < roots.size(); r++) {
            mv.visitVarInsn(ALOAD, 5); pushInt(mv, r); mv.visitVarInsn(ILOAD, 24); mv.visitInsn(IMUL);
            mv.visitVarInsn(ILOAD, 15); mv.visitInsn(IADD);
            mv.visitVarInsn(ILOAD, 18); mv.visitVarInsn(ILOAD, 19); mv.visitVarInsn(ILOAD, 20);
            mv.visitVarInsn(ALOAD, 0); mv.visitVarInsn(ALOAD, 1); mv.visitVarInsn(ALOAD, 2);
            mv.visitVarInsn(ALOAD, 21); mv.visitVarInsn(ALOAD, 22);
            mv.visitVarInsn(ALOAD, 3); mv.visitVarInsn(ALOAD, 23); mv.visitVarInsn(ALOAD, 4);
            mv.visitMethodInsn(INVOKESTATIC, owner, lowering.nodeNames.get(roots.get(r)), NODE_DESC, false);
            mv.visitInsn(DASTORE);
        }
        mv.visitLabel(done); mv.visitInsn(RETURN);
        Label end = new Label(); mv.visitLabel(end);
        String[] names = {"permutation", "octaves", "splineTable", "flat", "hoist", "output", "qx0", "qz0", "nqx", "nqz",
            "bx0", "bz0", "ncx", "ncz", "ncy", "index", "column", "cy", "x", "y", "z", "memo", "memoValid", "layout", "count"};
        String[] descriptors = {"[B", "[D", "[F", "[D", "[D", "[D", "I", "I", "I", "I", "I", "I", "I", "I", "I", "I",
            "I", "I", "I", "I", "I", "[D", "[B", "[I", "I"};
        for (int i = 0; i < names.length; i++) mv.visitLocalVariable(names[i], descriptors[i], null, start, end, i);
        mv.visitMaxs(96, 25); mv.visitEnd();
    }

    /**
     * Emits {@code output[g * roots + r]} at density-corner or block-column X/Z and Y=0.
     * Layout holds quart origin X/Z, quart Z count and flat-plane stride, respectively.
     * @param generated destination class
     * @param owner generated internal name
     * @param roots hoisted expressions in interleaved buffer order
     * @param lowering assigned helpers and immutable region layout
     */
    private static void emitHoistKernel(ClassNode generated, String owner, List<Node> roots, Lowering lowering) {
        boolean blocks = lowering.mode == Mode.BHOIST;
        int spacing = blocks ? 1 : lowering.plan.cellWidth();
        MethodVisitor mv = generated.visitMethod(ACC_PUBLIC | ACC_STATIC, blocks ? "bhoist" : "hoist", HOIST_DESC, null, null);
        mv.visitCode();
        Label start = new Label(), done = new Label(); mv.visitLabel(start);
        pushInt(mv, 0); mv.visitMethodInsn(INVOKESTATIC, "com/sixik/gpu/api/Gpu", "getGlobalId", "(I)I", false);
        mv.visitVarInsn(ISTORE, 13);
        mv.visitVarInsn(ILOAD, 11); mv.visitVarInsn(ILOAD, 12); mv.visitInsn(IMUL); mv.visitVarInsn(ISTORE, 14);
        mv.visitVarInsn(ILOAD, 13); mv.visitVarInsn(ILOAD, 14); mv.visitJumpInsn(IF_ICMPGE, done);
        mv.visitVarInsn(ILOAD, 9); mv.visitVarInsn(ILOAD, 13); mv.visitVarInsn(ILOAD, 12); mv.visitInsn(IDIV);
        pushInt(mv, spacing); mv.visitInsn(IMUL); mv.visitInsn(IADD); mv.visitVarInsn(ISTORE, 15);
        pushInt(mv, 0); mv.visitVarInsn(ISTORE, 16);
        mv.visitVarInsn(ILOAD, 10); mv.visitVarInsn(ILOAD, 13); mv.visitVarInsn(ILOAD, 12); mv.visitInsn(IREM);
        pushInt(mv, spacing); mv.visitInsn(IMUL); mv.visitInsn(IADD); mv.visitVarInsn(ISTORE, 17);
        pushInt(mv, Math.max(1, lowering.memoIds.size())); mv.visitIntInsn(NEWARRAY, T_DOUBLE); mv.visitVarInsn(ASTORE, 18);
        pushInt(mv, Math.max(1, lowering.memoIds.size())); mv.visitIntInsn(NEWARRAY, T_BYTE); mv.visitVarInsn(ASTORE, 19);
        pushInt(mv, 4); mv.visitIntInsn(NEWARRAY, T_INT); mv.visitVarInsn(ASTORE, 20);
        int[] layoutArgs = {5, 6, 8, 7};
        for (int i = 0; i < layoutArgs.length; i++) {
            mv.visitVarInsn(ALOAD, 20); pushInt(mv, i); mv.visitVarInsn(ILOAD, layoutArgs[i]);
            if (i == 3) { mv.visitVarInsn(ILOAD, 8); mv.visitInsn(IMUL); }
            mv.visitInsn(IASTORE);
        }
        for (int r = 0; r < roots.size(); r++) {
            mv.visitVarInsn(ALOAD, 4); mv.visitVarInsn(ILOAD, 13); pushInt(mv, roots.size()); mv.visitInsn(IMUL);
            pushInt(mv, r); mv.visitInsn(IADD);
            mv.visitVarInsn(ILOAD, 15); mv.visitVarInsn(ILOAD, 16); mv.visitVarInsn(ILOAD, 17);
            mv.visitVarInsn(ALOAD, 0); mv.visitVarInsn(ALOAD, 1); mv.visitVarInsn(ALOAD, 2);
            mv.visitVarInsn(ALOAD, 18); mv.visitVarInsn(ALOAD, 19);
            mv.visitVarInsn(ALOAD, 3); mv.visitVarInsn(ALOAD, 20); mv.visitVarInsn(ALOAD, 4);
            mv.visitMethodInsn(INVOKESTATIC, owner, lowering.nodeNames.get(roots.get(r)), NODE_DESC, false);
            mv.visitInsn(DASTORE);
        }
        mv.visitLabel(done); mv.visitInsn(RETURN);
        Label end = new Label(); mv.visitLabel(end);
        String[] names = {"permutation", "octaves", "splineTable", "flat", "output", "qx0", "qz0", "nqx", "nqz",
            "bx0", "bz0", "ncx", "ncz", "index", "columns", "x", "y", "z", "memo", "memoValid", "layout"};
        String[] descriptors = {"[B", "[D", "[F", "[D", "[D", "I", "I", "I", "I", "I", "I", "I", "I", "I", "I",
            "I", "I", "I", "[D", "[B", "[I"};
        for (int i = 0; i < names.length; i++) mv.visitLocalVariable(names[i], descriptors[i], null, start, end, i);
        mv.visitMaxs(96, 21); mv.visitEnd();
    }

    /**
     * Emits point coordinates and interleaved output, guarding padded lanes before allocation or reads.
     * @param generated destination class
     * @param owner generated internal owner name
     * @param roots output roots in order
     * @param lowering assigned node names and memo slots
     */
    private static void emitKernel(ClassNode generated, String owner, Map<String, Node> roots, Lowering lowering) {
        MethodVisitor mv = generated.visitMethod(ACC_PUBLIC | ACC_STATIC, "sample", KERNEL_DESC, null, null);
        mv.visitCode();
        Label start = new Label();
        mv.visitLabel(start);
        mv.visitInsn(ICONST_0);
        mv.visitMethodInsn(INVOKESTATIC, "com/sixik/gpu/api/Gpu", "getGlobalId", "(I)I", false);
        mv.visitVarInsn(ISTORE, 6);
        Label done = new Label();
        mv.visitVarInsn(ILOAD, 6);
        mv.visitVarInsn(ILOAD, 5);
        mv.visitJumpInsn(IF_ICMPGE, done);
        pushInt(mv, Math.max(1, lowering.memoIds.size()));
        mv.visitIntInsn(NEWARRAY, T_DOUBLE);
        mv.visitVarInsn(ASTORE, 11);
        pushInt(mv, Math.max(1, lowering.memoIds.size()));
        mv.visitIntInsn(NEWARRAY, T_BYTE);
        mv.visitVarInsn(ASTORE, 12);
        pushInt(mv, 4); mv.visitIntInsn(NEWARRAY, T_INT); mv.visitVarInsn(ASTORE, 13);
        mv.visitVarInsn(ILOAD, 6);
        pushInt(mv, 3);
        mv.visitInsn(IMUL);
        mv.visitVarInsn(ISTORE, 7);
        mv.visitVarInsn(ALOAD, 0);
        mv.visitVarInsn(ILOAD, 7);
        mv.visitInsn(IALOAD);
        mv.visitVarInsn(ISTORE, 8);
        mv.visitVarInsn(ALOAD, 0);
        mv.visitVarInsn(ILOAD, 7);
        mv.visitInsn(ICONST_1);
        mv.visitInsn(IADD);
        mv.visitInsn(IALOAD);
        mv.visitVarInsn(ISTORE, 9);
        mv.visitVarInsn(ALOAD, 0);
        mv.visitVarInsn(ILOAD, 7);
        mv.visitInsn(ICONST_2);
        mv.visitInsn(IADD);
        mv.visitInsn(IALOAD);
        mv.visitVarInsn(ISTORE, 10);
        List<Node> rootNodes = List.copyOf(roots.values());
        for (int r = 0; r < rootNodes.size(); r++) {
            String function = lowering.nodeNames.get(rootNodes.get(r));
            if (function == null) {
                throw new IllegalStateException("Missing DFC root method");
            }
            mv.visitVarInsn(ALOAD, 4);
            mv.visitVarInsn(ILOAD, 6);
            pushInt(mv, roots.size());
            mv.visitInsn(IMUL);
            pushInt(mv, r);
            mv.visitInsn(IADD);
            mv.visitVarInsn(ILOAD, 8);
            mv.visitVarInsn(ILOAD, 9);
            mv.visitVarInsn(ILOAD, 10);
            mv.visitVarInsn(ALOAD, 1);
            mv.visitVarInsn(ALOAD, 2);
            mv.visitVarInsn(ALOAD, 3);
            mv.visitVarInsn(ALOAD, 11);
            mv.visitVarInsn(ALOAD, 12);
            mv.visitVarInsn(ALOAD, 4); mv.visitVarInsn(ALOAD, 13); mv.visitVarInsn(ALOAD, 4);
            mv.visitMethodInsn(INVOKESTATIC, owner, function, NODE_DESC, false);
            mv.visitInsn(DASTORE);
        }
        mv.visitLabel(done);
        Label end = new Label();
        mv.visitLabel(end);
        mv.visitInsn(RETURN);
        addKernelLocals(mv, start, end);
        mv.visitMaxs(64, 14);
        mv.visitEnd();
    }

    /**
     * Emits {@code out[root * nqx * nqz + g]} at {@code ((qx0+g/nqz)*4, 0, (qz0+g%nqz)*4)}.
     * @param generated destination class
     * @param owner generated internal name
     * @param roots flat-cache planes in buffer order
     * @param lowering assigned node names and memo slots
     */
    private static void emitFlatKernel(ClassNode generated, String owner, List<Node> roots, Lowering lowering) {
        MethodVisitor mv = generated.visitMethod(ACC_PUBLIC | ACC_STATIC, "flat", FLAT_DESC, null, null);
        mv.visitCode();
        Label start = new Label(), done = new Label();
        mv.visitLabel(start);
        pushInt(mv, 0);
        mv.visitMethodInsn(INVOKESTATIC, "com/sixik/gpu/api/Gpu", "getGlobalId", "(I)I", false);
        mv.visitVarInsn(ISTORE, 8);
        mv.visitVarInsn(ILOAD, 6); mv.visitVarInsn(ILOAD, 7); mv.visitInsn(IMUL); mv.visitVarInsn(ISTORE, 14);
        mv.visitVarInsn(ILOAD, 8); mv.visitVarInsn(ILOAD, 14); mv.visitJumpInsn(IF_ICMPGE, done);
        mv.visitVarInsn(ILOAD, 4); mv.visitVarInsn(ILOAD, 8); mv.visitVarInsn(ILOAD, 7); mv.visitInsn(IDIV);
        mv.visitInsn(IADD); pushInt(mv, 2); mv.visitInsn(ISHL); mv.visitVarInsn(ISTORE, 9);
        pushInt(mv, 0); mv.visitVarInsn(ISTORE, 10);
        mv.visitVarInsn(ILOAD, 5); mv.visitVarInsn(ILOAD, 8); mv.visitVarInsn(ILOAD, 7); mv.visitInsn(IREM);
        mv.visitInsn(IADD); pushInt(mv, 2); mv.visitInsn(ISHL); mv.visitVarInsn(ISTORE, 11);
        pushInt(mv, Math.max(1, lowering.memoIds.size())); mv.visitIntInsn(NEWARRAY, T_DOUBLE); mv.visitVarInsn(ASTORE, 12);
        pushInt(mv, Math.max(1, lowering.memoIds.size())); mv.visitIntInsn(NEWARRAY, T_BYTE); mv.visitVarInsn(ASTORE, 13);
        pushInt(mv, 4); mv.visitIntInsn(NEWARRAY, T_INT); mv.visitVarInsn(ASTORE, 15);
        for (int root = 0; root < roots.size(); root++) {
            mv.visitVarInsn(ALOAD, 3);
            pushInt(mv, root); mv.visitVarInsn(ILOAD, 14); mv.visitInsn(IMUL);
            mv.visitVarInsn(ILOAD, 8); mv.visitInsn(IADD);
            mv.visitVarInsn(ILOAD, 9); mv.visitVarInsn(ILOAD, 10); mv.visitVarInsn(ILOAD, 11);
            mv.visitVarInsn(ALOAD, 0); mv.visitVarInsn(ALOAD, 1); mv.visitVarInsn(ALOAD, 2);
            mv.visitVarInsn(ALOAD, 12); mv.visitVarInsn(ALOAD, 13);
            mv.visitVarInsn(ALOAD, 3); mv.visitVarInsn(ALOAD, 15); mv.visitVarInsn(ALOAD, 3);
            mv.visitMethodInsn(INVOKESTATIC, owner, lowering.nodeNames.get(roots.get(root)), NODE_DESC, false);
            mv.visitInsn(DASTORE);
        }
        mv.visitLabel(done); mv.visitInsn(RETURN);
        Label end = new Label(); mv.visitLabel(end);
        String[] names = { "permutation", "octaves", "splineTable", "output", "qx0", "qz0", "nqx", "nqz",
            "index", "x", "y", "z", "memo", "memoValid", "columns", "layout" };
        String[] descriptors = { "[B", "[D", "[F", "[D", "I", "I", "I", "I", "I", "I", "I", "I", "[D", "[B", "I", "[I" };
        for (int i = 0; i < names.length; i++) mv.visitLocalVariable(names[i], descriptors[i], null, start, end, i);
        mv.visitMaxs(64, 16); mv.visitEnd();
    }

    /** Per-compilation DAG planning and bytecode emission; discarded with the compiler input. */
    private static final class Lowering {
        /** CPU spec list used only for index validation. */
        private final List<NoiseSpec> specs;
        /** Primitive noise offsets referenced as constants in generated calls. */
        private final GpuNoiseTables noiseTables;
        /** Whether constant ADD/MUL operands follow the NoiseChunk folding policy. */
        private final boolean chunkArithmetic;
        /** Marker evaluation policy for this stage. */
        private final Mode mode;
        /** Region buffer layout; absent for standalone point/flat compilation. */
        private final GpuGraphPlan plan;
        /** Block/vein-specific layouts; absent for region-only modes. */
        private GpuBlockPlan blockPlan;
        /** SinglePointContext geometry and accepted cache_2d policy. */
        private GpuPointPlan pointPlan;
        /** Point dependencies preserve Y-sensitive flat-cache children outside a chunk. */
        private final CoordDeps pointDependencies = new CoordDeps(false);
        /** Equal vanilla WALK wrappers share their first evaluation's memo slot. */
        private final Map<Object, Integer> walkMemo = new java.util.HashMap<>();
        /** Shared reserved scratch base across block and vein helpers, or -1 for region stages. */
        private int reservedBase = -1;
        /** Cached chunk coordinate dependencies for rejecting order-sensitive cache_2d expressions. */
        private final CoordDeps dependencies = new CoordDeps(true);
        /** Stable device method name per node identity. */
        private final IdentityHashMap<Node, String> nodeNames = new IdentityHashMap<>();
        /** Distinct reachable nodes, children before parents. */
        private final List<Node> nodes = new ArrayList<>();
        /** Stable names for distinct lifted integer expressions. */
        private final IdentityHashMap<INode, String> intNames = new IdentityHashMap<>();
        /** Integer expressions in dependency order. */
        private final List<INode> ints = new ArrayList<>();
        /** Private scratch indices for shared nonconstant nodes. */
        private final IdentityHashMap<Node, Integer> memoIds = new IdentityHashMap<>();
        /** Reference counts across all output roots, used for lazy scratch planning. */
        private RefCount refCounts;
        /** Stable method name per spline identity. */
        private final IdentityHashMap<Node.SplineSpec, String> splineNames = new IdentityHashMap<>();
        /** Distinct spline expressions, children before parents. */
        private final List<Node.SplineSpec> splines = new ArrayList<>();
        /** First float of each spline's location/derivative records. */
        private final IdentityHashMap<Node.SplineMulti, Integer> splineOffsets = new IdentityHashMap<>();
        /** Packed location/derivative pairs, with a dummy element when unused. */
        private float[] splineTable = new float[0];
        /** Combined extern and spline records; populated only while preparing bytecode. */
        private final List<Float> tableValues = new ArrayList<>();
        /** Checked extern descriptors using the same third global table as splines. */
        private final GpuExternTables externs = new GpuExternTables(tableValues, 0);

        /**
         * @param specs CPU descriptors
         * @param noiseTables packed data
         * @param mode marker and chunk-folding policy
         * @param plan region layout for consumer stages
         */
        private Lowering(List<NoiseSpec> specs, GpuNoiseTables noiseTables, Mode mode, GpuGraphPlan plan) {
            this.specs = specs;
            this.noiseTables = noiseTables;
            this.chunkArithmetic = mode != Mode.POINT;
            this.mode = mode;
            this.plan = plan;
        }

        /**
         * @param node reachable expression to validate, name and assign a lazy memo slot when shared
         */
        private void collect(Node node) {
            if (nodeNames.containsKey(node)) return;
            if (mode == Mode.BLOCK && blockPlan.blockHoistIndex(node) >= 0) {
                // The block-column producer owns this subtree.
            } else if (isCorner() && plan.hoistIndex(node) >= 0) {
                // The hoist producer owns this subtree; corner helpers only read its already computed value.
            } else if (node instanceof Node.Ap2 n) {
                collect(n.a()); collect(n.b());
            } else if (node instanceof Node.MulOrAdd n) {
                collect(n.input());
            } else if (node instanceof Node.Mapped n) {
                collect(n.input());
            } else if (node instanceof Node.Clamp n) {
                collect(n.input());
            } else if (node instanceof Node.RangeChoice n) {
                collect(n.input()); collect(n.inRange()); collect(n.outRange());
            } else if (node instanceof Node.ShiftedNoise n) {
                collect(n.shiftX()); collect(n.shiftY()); collect(n.shiftZ()); checkSpec(n.spec());
            } else if (node instanceof Node.Noise n) {
                checkSpec(n.spec());
            } else if (node instanceof Node.ShiftA n) {
                checkSpec(n.spec());
            } else if (node instanceof Node.ShiftB n) {
                checkSpec(n.spec());
            } else if (node instanceof Node.Shift n) {
                checkSpec(n.spec());
            } else if (node instanceof Node.NoiseAt n) {
                collect(n.x()); collect(n.y()); collect(n.z()); checkSpec(n.spec());
            } else if (node instanceof Node.Weird n) {
                collect(n.input());
                if (n.spec() >= 0) checkSpec(n.spec());
            } else if (node instanceof Node.Blended n) {
                if (n.spec() < 0 || n.spec() >= noiseTables.blendedOffsets().size()) {
                    throw new IllegalArgumentException("DFC blended spec index is out of range: " + n.spec());
                }
            } else if (node instanceof Node.RoundFloat n) {
                collect(n.value());
            } else if (node instanceof Node.IntToDouble n) {
                collectInt(n.value());
            } else if (node instanceof Node.Select n) {
                collectCond(n.cond()); collect(n.whenJump()); collect(n.whenFall());
            } else if (node instanceof Node.StaticCall n) {
                int extern = GpuExternTables.index(n);
                if (extern >= 0) {
                    externs.collect(extern);
                    // The process-wide registry slot is a lookup key, not part of the generated device program.
                    collectArgs(n.args().subList(1, n.args().size()));
                } else {
                    checkCall(n.owner(), n.name(), n.desc());
                    collectArgs(n.args());
                }
            } else if (node instanceof Node.Spline n) {
                collectSpline(n.spline());
            } else if (node instanceof Node.Marker n) {
                if (mode == Mode.CLIMATE) {
                    if (n.type() == Node.MarkerType.FLAT_CACHE) plan.flatIndex(n);
                    else {
                        if (n.type() == Node.MarkerType.CACHE_2D && !pointDependencies.of(n.child()).isXzOrConst()) throw new IllegalArgumentException("Y-dependent climate cache_2d");
                        collect(n.child());
                    }
                } else if (mode == Mode.APOINT) {
                    if (n.type() == Node.MarkerType.FLAT_CACHE) plan.flatIndex(n);
                    if (n.type() == Node.MarkerType.CACHE_2D && !pointDependencies.of(n.child()).isXzOrConst()
                        && pointPlan.cache2d == null) throw new IllegalArgumentException("Unclassified point cache_2d");
                    collect(n.child());
                    if (n.type() == Node.MarkerType.CACHE_2D && !pointDependencies.of(n.child()).isXzOrConst()
                        && pointPlan.cache2d == GpuGraphPlan.Cache2d.WALK) {
                        Object key = n.vanilla() != null ? n.vanilla() : n;
                        memoIds.put(n, walkMemo.computeIfAbsent(key, ignored -> memoIds.size()));
                    } else if (n.type() == Node.MarkerType.CACHE_2D && pointDependencies.of(n.child()).isXzOrConst()
                        && !(n.child() instanceof Node.Const) && !memoIds.containsKey(n)) {
                        // An XZ column value: its slot is kept across the column's Y steps (KEEP), like vanilla's cache_2d.
                        memoIds.put(n, memoIds.size());
                    }
                } else if (isBlock() && n.type() == Node.MarkerType.INTERPOLATED) {
                    blockPlan.interpolationIndex(n);
                } else if (readsRegionCaches() && n.type() == Node.MarkerType.FLAT_CACHE) {
                    plan.flatIndex(n);
                } else {
                    if (readsRegionCaches() && (n.type() == Node.MarkerType.INTERPOLATED
                        || n.type() == Node.MarkerType.CACHE_ALL_IN_CELL
                        || (n.type() == Node.MarkerType.CACHE_2D && !dependencies.of(n.child()).isXzOrConst()))) {
                        throw new IllegalArgumentException("JavaToGpu " + mode + " cannot evaluate marker " + n.type());
                    }
                    collect(n.child());
                }
            } else if (node instanceof Node.BlendDensity n) {
                collect(n.input());
            } else if (node instanceof Node.Beardifier && (usesChunkBeard() || isBlock())) {
                // The listed-chunk entry computes this sample's structure density once into reserved private scratch.
            } else if (!(node instanceof Node.Const || node instanceof Node.YGradient || node instanceof Node.BlendAlpha
                || node instanceof Node.BlendOffset)) {
                throw new IllegalArgumentException("JavaToGpu DFC lowering does not support " + node.getClass().getSimpleName());
            }
            nodeNames.put(node, "n" + nodes.size());
            if (refCounts.count(node) > 1 && !(node instanceof Node.Const) && !memoIds.containsKey(node)) {
                memoIds.put(node, memoIds.size());
            }
            nodes.add(node);
        }

        /** @param node lifted integer expression to validate and name before its callers */
        private void collectInt(INode node) {
            if (intNames.containsKey(node)) return;
            switch (node) {
                case INode.IntConst ignored -> { }
                case INode.IntCoord coord -> {
                    if (coord.axis() < 0 || coord.axis() > 2) throw new IllegalArgumentException("Invalid DFC coordinate axis " + coord.axis());
                }
                case INode.IntBin binary -> { collectInt(binary.a()); collectInt(binary.b()); }
                case INode.IntNeg negative -> collectInt(negative.a());
                case INode.DoubleToInt cast -> collect(cast.value());
                case INode.IntStaticCall call -> { checkCall(call.owner(), call.name(), call.desc()); collectArgs(call.args()); }
                case INode.SelectInt select -> { collectCond(select.cond()); collectInt(select.whenJump()); collectInt(select.whenFall()); }
            }
            intNames.put(node, "i" + ints.size());
            ints.add(node);
        }

        /** @param condition lazy JVM branch whose operand dependencies must be planned */
        private void collectCond(Node.Cond condition) {
            if (condition.kind() == Node.CmpKind.ICMP) {
                collectInt(condition.intA()); collectInt(condition.intB());
            } else {
                collect(condition.a()); collect(condition.b());
            }
        }

        /** @param args mixed primitive argument expressions, evaluated from left to right at runtime */
        private void collectArgs(List<Object> args) {
            for (Object arg : args) {
                if (arg instanceof Node node) collect(node);
                else if (arg instanceof INode integer) collectInt(integer);
                else throw new IllegalArgumentException("Invalid DFC static-call argument");
            }
        }

        /**
         * Resolves runtime mappings and accepts only the static-call subset already certified by the manual backend.
         * @param owner runtime or Mojang owner
         * @param name runtime or Mojang method name
         * @param descriptor primitive method signature
         * @return canonical target key, or a JVM arithmetic instruction name
         * @throws IllegalArgumentException for a call without an exact device implementation
         */
        private String checkCall(String owner, String name, String descriptor) {
            if (owner.equals("$op") && List.of("dadd", "dsub", "dmul", "ddiv", "drem").contains(name)) return name;
            String key = Names.mojangClass(owner) + '.' + Names.mojangMethod(name) + Names.mojangDesc(descriptor);
            return switch (key) {
                case "java/lang/Math.abs(D)D", "java/lang/Math.min(DD)D", "java/lang/Math.max(DD)D",
                    "java/lang/Math.floor(D)D", "java/lang/Math.ceil(D)D", "java/lang/Math.sqrt(D)D",
                    "net/minecraft/util/Mth.clamp(DDD)D", "net/minecraft/util/Mth.clampedMap(DDDDD)D",
                    "net/minecraft/util/Mth.floor(D)I" -> key;
                default -> throw new IllegalArgumentException("JavaToGpu DFC lowering does not support static call " + key);
            };
        }

        /**
         * @param spline reachable spline to validate and name, including all coordinate dependencies
         */
        private void collectSpline(Node.SplineSpec spline) {
            if (splineNames.containsKey(spline)) return;
            if (spline instanceof Node.SplineMulti multi) {
                if (multi.locations().length == 0 || multi.locations().length != multi.values().size()
                    || multi.locations().length != multi.derivatives().length) {
                    throw new IllegalArgumentException("Malformed DFC spline table");
                }
                collect(multi.coordinate());
                for (Node.SplineSpec value : multi.values()) collectSpline(value);
            } else if (!(spline instanceof Node.SplineConst)) {
                throw new IllegalArgumentException("Unsupported DFC spline node " + spline.getClass().getSimpleName());
            }
            splineNames.put(spline, "s" + splines.size());
            splines.add(spline);
        }

        /**
         * @param index original CPU noise index
         * @throws IllegalArgumentException if outside the descriptor table
         */
        private void checkSpec(int index) {
            if (index < 0 || index >= specs.size()) {
                throw new IllegalArgumentException("DFC noise spec index is out of range: " + index);
            }
        }

        /** Packs all spline locations and derivatives into contiguous float pairs. */
        private void packSplines() {
            List<Float> values = tableValues;
            for (Node.SplineSpec spline : splines) {
                if (spline instanceof Node.SplineMulti multi) {
                    int offset = values.size();
                    splineOffsets.put(multi, offset);
                    for (int i = 0; i < multi.locations().length; i++) {
                        values.add(multi.locations()[i]);
                        values.add(multi.derivatives()[i]);
                    }
                }
            }
            splineTable = new float[values.size()];
            for (int i = 0; i < splineTable.length; i++) splineTable[i] = values.get(i);
            if (splineTable.length == 0) splineTable = new float[1];
        }

        /**
         * @param generated destination class
         * @param owner generated name
         * @param node density expression to emit
         */
        private void emitNode(ClassNode generated, String owner, Node node) {
            MethodVisitor mv = deviceMethod(generated, nodeNames.get(node), NODE_DESC);
            mv.visitCode();
            Label start = new Label();
            mv.visitLabel(start);
            // Keep branch operands off the JVM stack: AsmJit's structured scope analysis needs explicit locals at joins.
            mv.visitInsn(DCONST_0); mv.visitVarInsn(DSTORE, 11);
            mv.visitInsn(DCONST_0); mv.visitVarInsn(DSTORE, 13);
            Integer memoId = memoIds.get(node);
            if (memoId != null) {
                Label compute = new Label();
                mv.visitVarInsn(ALOAD, 7);
                pushInt(mv, memoId);
                mv.visitInsn(BALOAD);
                mv.visitJumpInsn(IFEQ, compute);
                mv.visitVarInsn(ALOAD, 6);
                pushInt(mv, memoId);
                mv.visitInsn(DALOAD);
                mv.visitInsn(DRETURN);
                mv.visitLabel(compute);
            }
            if (mode == Mode.BLOCK && blockPlan.blockHoistIndex(node) >= 0) {
                mv.visitVarInsn(ALOAD, 6); pushInt(mv, reservedBase + 1 + blockPlan.blockHoistIndex(node)); mv.visitInsn(DALOAD);
            } else if (isCorner() && plan.hoistIndex(node) >= 0) {
                mv.visitVarInsn(ALOAD, 10); emitLayout(mv, 4); pushInt(mv, plan.hoistIndex(node));
                mv.visitInsn(IADD); mv.visitInsn(DALOAD);
            } else if (node instanceof Node.Const n) {
                mv.visitLdcInsn(n.value());
            } else if (node instanceof Node.Ap2 n) {
                emitAp2(mv, owner, n);
            } else if (node instanceof Node.MulOrAdd n) {
                callNode(mv, owner, n.input());
                mv.visitLdcInsn(n.argument());
                mv.visitInsn(n.mul() ? DMUL : DADD);
            } else if (node instanceof Node.Mapped n) {
                emitMapped(mv, owner, n);
            } else if (node instanceof Node.Clamp n) {
                callNode(mv, owner, n.input());
                mv.visitLdcInsn(n.lo());
                mv.visitLdcInsn(n.hi());
                mv.visitMethodInsn(INVOKESTATIC, NOISE_KERNEL, "clamp", "(DDD)D", false);
            } else if (node instanceof Node.RangeChoice n) {
                emitRange(mv, owner, n);
            } else if (node instanceof Node.YGradient n) {
                mv.visitVarInsn(ILOAD, 1); mv.visitInsn(I2D);
                mv.visitLdcInsn((double) n.fromY()); mv.visitLdcInsn((double) n.toY());
                mv.visitLdcInsn(n.fromValue()); mv.visitLdcInsn(n.toValue());
                mv.visitMethodInsn(INVOKESTATIC, NOISE_KERNEL, "clampedMap", "(DDDDD)D", false);
            } else if (node instanceof Node.Noise n) {
                emitNoiseCall(mv, n.spec(), () -> emitCoordinates(mv, 0, n.xzScale()),
                    () -> emitCoordinates(mv, 1, n.yScale()), () -> emitCoordinates(mv, 2, n.xzScale()));
            } else if (node instanceof Node.ShiftedNoise n) {
                emitNoiseCall(mv, n.spec(), () -> emitCoordinatePlus(mv, owner, 0, n.xzScale(), n.shiftX()),
                    () -> emitCoordinatePlus(mv, owner, 1, n.yScale(), n.shiftY()),
                    () -> emitCoordinatePlus(mv, owner, 2, n.xzScale(), n.shiftZ()));
            } else if (node instanceof Node.ShiftA n) {
                emitNoiseCall(mv, n.spec(), () -> emitCoordinates(mv, 0, 0.25), () -> mv.visitLdcInsn(0.0),
                    () -> emitCoordinates(mv, 2, 0.25));
                mv.visitLdcInsn(4.0); mv.visitInsn(DMUL);
            } else if (node instanceof Node.ShiftB n) {
                emitNoiseCall(mv, n.spec(), () -> emitCoordinates(mv, 2, 0.25), () -> emitCoordinates(mv, 0, 0.25),
                    () -> mv.visitLdcInsn(0.0));
                mv.visitLdcInsn(4.0); mv.visitInsn(DMUL);
            } else if (node instanceof Node.Shift n) {
                emitNoiseCall(mv, n.spec(), () -> emitCoordinates(mv, 0, 0.25), () -> emitCoordinates(mv, 1, 0.25),
                    () -> emitCoordinates(mv, 2, 0.25));
                mv.visitLdcInsn(4.0); mv.visitInsn(DMUL);
            } else if (node instanceof Node.NoiseAt n) {
                emitNoiseCall(mv, n.spec(), () -> callNode(mv, owner, n.x()), () -> callNode(mv, owner, n.y()),
                    () -> callNode(mv, owner, n.z()));
            } else if (node instanceof Node.Weird n) {
                callNode(mv, owner, n.input()); pushInt(mv, n.type1() ? 1 : 0);
                mv.visitMethodInsn(INVOKESTATIC, NOISE_KERNEL, "rarity", "(DI)D", false);
                mv.visitVarInsn(DSTORE, 13);
                if (n.spec() < 0) mv.visitInsn(DCONST_0);
                else emitNoiseCall(mv, n.spec(), () -> emitRarityCoord(mv, 0), () -> emitRarityCoord(mv, 1), () -> emitRarityCoord(mv, 2));
                mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "abs", "(D)D", false);
                mv.visitVarInsn(DSTORE, 11); mv.visitVarInsn(DLOAD, 13); mv.visitVarInsn(DLOAD, 11); mv.visitInsn(DMUL);
            } else if (node instanceof Node.Blended n) {
                mv.visitVarInsn(ALOAD, 3); mv.visitVarInsn(ALOAD, 4); pushInt(mv, noiseTables.blendedOffsets().get(n.spec()));
                mv.visitVarInsn(ILOAD, 0); mv.visitVarInsn(ILOAD, 1); mv.visitVarInsn(ILOAD, 2);
                mv.visitMethodInsn(INVOKESTATIC, NOISE_KERNEL, "blended", "([B[DIIII)D", false);
            } else if (node instanceof Node.RoundFloat n) {
                callNode(mv, owner, n.value()); mv.visitInsn(D2F); mv.visitInsn(F2D);
            } else if (node instanceof Node.IntToDouble n) {
                callInt(mv, owner, n.value()); mv.visitInsn(I2D);
            } else if (node instanceof Node.Select n) {
                Label jump = new Label(), endSelect = new Label();
                emitCond(mv, owner, n.cond(), jump);
                callNode(mv, owner, n.whenFall()); mv.visitVarInsn(DSTORE, 13); mv.visitJumpInsn(GOTO, endSelect);
                mv.visitLabel(jump); callNode(mv, owner, n.whenJump()); mv.visitVarInsn(DSTORE, 13);
                mv.visitLabel(endSelect); mv.visitVarInsn(DLOAD, 13);
            } else if (node instanceof Node.StaticCall n) {
                emitCall(mv, owner, n.owner(), n.name(), n.desc(), n.args());
            } else if (node instanceof Node.Spline n) {
                // Shared coordinates first, outside the interval switches: lanes in different intervals then read memos
                // instead of evaluating the same noise in divergent branches.
                for (Node coordinate : prefetchedCoordinates(n.spline())) {
                    callNode(mv, owner, coordinate); mv.visitInsn(POP2);
                }
                callSpline(mv, owner, n.spline());
                mv.visitInsn(F2D);
            } else if (node instanceof Node.Marker n) {
                if (mode == Mode.CLIMATE && n.type() == Node.MarkerType.FLAT_CACHE) emitFlatRead(mv, n);
                else if (mode == Mode.APOINT && n.type() == Node.MarkerType.FLAT_CACHE) emitPointFlat(mv, owner, n);
                else if (mode == Mode.APOINT && n.type() == Node.MarkerType.CACHE_2D
                    && !pointDependencies.of(n.child()).isXzOrConst() && pointPlan.cache2d == GpuGraphPlan.Cache2d.FLOODED) {
                    callNode(mv, owner, n.child()); mv.visitVarInsn(DSTORE, 13);
                    mv.visitVarInsn(ALOAD, 9); pushInt(mv, 6); pushInt(mv, 1); mv.visitInsn(IASTORE);
                    mv.visitVarInsn(ALOAD, 6); pushInt(mv, reservedBase); mv.visitVarInsn(DLOAD, 13); mv.visitInsn(DASTORE);
                    mv.visitVarInsn(DLOAD, 13);
                } else if (isBlock() && n.type() == Node.MarkerType.INTERPOLATED) emitBlockInterpolation(mv, n);
                else if (readsRegionCaches() && n.type() == Node.MarkerType.FLAT_CACHE) emitFlatRead(mv, n);
                else callNode(mv, owner, n.child());
            } else if (node instanceof Node.BlendDensity n) {
                // Point contexts and accepted GPU chunks have no old-world Blender; GpuWorldgen rejects blending requests.
                callNode(mv, owner, n.input());
            } else if (node instanceof Node.BlendAlpha) {
                mv.visitLdcInsn(1.0);
            } else if (node instanceof Node.BlendOffset) {
                mv.visitLdcInsn(0.0);
            } else if (node instanceof Node.Beardifier && (usesChunkBeard() || isBlock())) {
                if (isBlock()) { mv.visitVarInsn(ALOAD, 9); pushInt(mv, 8); pushInt(mv, 1); mv.visitInsn(IASTORE); }
                mv.visitVarInsn(ALOAD, 6); pushInt(mv, isBlock() ? reservedBase : memoIds.size()); mv.visitInsn(DALOAD);
            } else {
                throw new IllegalStateException("Unplanned DFC node " + node);
            }
            if (memoId != null) {
                mv.visitVarInsn(DSTORE, 11);
                mv.visitVarInsn(ALOAD, 6);
                pushInt(mv, memoId);
                mv.visitVarInsn(DLOAD, 11);
                mv.visitInsn(DASTORE);
                mv.visitVarInsn(ALOAD, 7);
                pushInt(mv, memoId);
                mv.visitInsn(ICONST_1);
                mv.visitInsn(BASTORE);
                mv.visitVarInsn(DLOAD, 11);
            }
            mv.visitInsn(DRETURN);
            Label end = new Label();
            mv.visitLabel(end);
            addContextLocals(mv, start, end);
            mv.visitLocalVariable("temporary", "D", null, start, end, 11);
            mv.visitLocalVariable("branchResult", "D", null, start, end, 13);
            if (mode == Mode.APOINT) mv.visitLocalVariable("quartOffset", "I", null, start, end, 15);
            mv.visitMaxs(96, 17);
            mv.visitEnd();
        }

        /**
         * Reads {@code flat[plane*stride + ((x>>2)-qx0)*nqz + ((z>>2)-qz0)]}.
         * The quart origin, Z count and stride come from the launch's private layout array.
         * @param mv helper body with the common context parameters
         * @param marker planned flat-cache identity
         */
        private void emitFlatRead(MethodVisitor mv, Node.Marker marker) {
            mv.visitVarInsn(ALOAD, 8);
            pushInt(mv, plan.flatIndex(marker)); emitLayout(mv, 3); mv.visitInsn(IMUL);
            mv.visitVarInsn(ILOAD, 0); pushInt(mv, 2); mv.visitInsn(ISHR); emitLayout(mv, 0); mv.visitInsn(ISUB);
            emitLayout(mv, 2); mv.visitInsn(IMUL); mv.visitInsn(IADD);
            mv.visitVarInsn(ILOAD, 2); pushInt(mv, 2); mv.visitInsn(ISHR); emitLayout(mv, 1); mv.visitInsn(ISUB);
            mv.visitInsn(IADD); mv.visitInsn(DALOAD);
        }

        /**
         * Reads a flat plane inside the chunk's inclusive 5x5 quart range, evaluating its child elsewhere.
         * @param mv generated node body
         * @param owner generated class
         * @param marker planned flat-cache marker
         */
        private void emitPointFlat(MethodVisitor mv, String owner, Node.Marker marker) {
            Label outside = new Label(), done = new Label();
            for (int axis = 0; axis <= 2; axis += 2) {
                mv.visitVarInsn(ILOAD, axis); pushInt(mv, 2); mv.visitInsn(ISHR); emitLayout(mv, axis == 0 ? 4 : 5);
                mv.visitInsn(ISUB); mv.visitVarInsn(ISTORE, 15);
                mv.visitVarInsn(ILOAD, 15); mv.visitJumpInsn(IFLT, outside);
                mv.visitVarInsn(ILOAD, 15); pushInt(mv, 5); mv.visitJumpInsn(IF_ICMPGE, outside);
            }
            emitFlatRead(mv, marker); mv.visitVarInsn(DSTORE, 13); mv.visitJumpInsn(GOTO, done);
            mv.visitLabel(outside); callNode(mv, owner, marker.child()); mv.visitVarInsn(DSTORE, 13);
            mv.visitLabel(done); mv.visitVarInsn(DLOAD, 13);
        }

        /** @return whether flat markers read the region input instead of evaluating their children */
        private boolean readsRegionCaches() { return mode == Mode.HOIST || mode == Mode.BHOIST || isCorner() || isBlock(); }

        /** @return whether this helper evaluates block or vein roots over produced corner planes */
        private boolean isBlock() { return mode == Mode.BLOCK || mode == Mode.VEIN; }

        /**
         * Reads a planned corner root in the context's required interpolation order.
         * @param mv generated helper
         * @param marker interpolated marker identity
         */
        private void emitBlockInterpolation(MethodVisitor mv, Node.Marker marker) {
            mv.visitVarInsn(ALOAD, 10); emitLayout(mv, 4); pushInt(mv, blockPlan.interpolationIndex(marker));
            emitLayout(mv, 5); mv.visitInsn(IMUL); mv.visitInsn(IADD);
            emitLayout(mv, 6); emitLayout(mv, 7);
            mv.visitVarInsn(ILOAD, 0); pushInt(mv, 15); mv.visitInsn(IAND); pushInt(mv, plan.cellWidth()); mv.visitInsn(IREM); mv.visitInsn(I2D);
            mv.visitLdcInsn((double) plan.cellWidth()); mv.visitInsn(DDIV);
            mv.visitVarInsn(ILOAD, 1); pushInt(mv, plan.minY()); mv.visitInsn(ISUB); pushInt(mv, plan.cellHeight()); mv.visitInsn(IREM); mv.visitInsn(I2D);
            mv.visitLdcInsn((double) plan.cellHeight()); mv.visitInsn(DDIV);
            mv.visitVarInsn(ILOAD, 2); pushInt(mv, 15); mv.visitInsn(IAND); pushInt(mv, plan.cellWidth()); mv.visitInsn(IREM); mv.visitInsn(I2D);
            mv.visitLdcInsn((double) plan.cellWidth()); mv.visitInsn(DDIV); pushInt(mv, mode == Mode.VEIN ? 1 : 0);
            mv.visitMethodInsn(INVOKESTATIC, BLOCK_KERNEL, "interpolate", "([DIIIDDDI)D", false);
        }

        /** @return whether this helper evaluates shared or listed-chunk density corners */
        private boolean isCorner() { return mode == Mode.CORNER || usesChunkBeard(); }

        /** @return whether the entry supplies a sample's own per-chunk structure density */
        private boolean usesChunkBeard() { return mode == Mode.CORNER_PC || mode == Mode.RECHECK_CORNER; }

        /**
         * Pushes a layout field as an int.
         * @param mv helper body
         * @param index layout field index in elements
         */
        private static void emitLayout(MethodVisitor mv, int index) {
            mv.visitVarInsn(ALOAD, 9); pushInt(mv, index); mv.visitInsn(IALOAD);
        }

        /**
         * @param mv method body
         * @param owner generated name
         * @param node operation with vanilla short-circuit bounds
         */
        private void emitAp2(MethodVisitor mv, String owner, Node.Ap2 node) {
            if (chunkArithmetic && (node.type() == Node.Ap2Type.ADD || node.type() == Node.Ap2Type.MUL)) {
                Node.Const constant = node.a() instanceof Node.Const c ? c : node.b() instanceof Node.Const c ? c : null;
                if (constant != null) {
                    callNode(mv, owner, node.a() == constant ? node.b() : node.a());
                    mv.visitLdcInsn(constant.value());
                    mv.visitInsn(node.type() == Node.Ap2Type.MUL ? DMUL : DADD);
                    return;
                }
            }
            callNode(mv, owner, node.a());
            mv.visitVarInsn(DSTORE, 11);
            switch (node.type()) {
                case ADD -> { mv.visitVarInsn(DLOAD, 11); callNode(mv, owner, node.b()); mv.visitInsn(DADD); }
                case MUL -> {
                    Label nonZero = new Label(), end = new Label();
                    mv.visitVarInsn(DLOAD, 11); mv.visitInsn(DCONST_0); mv.visitInsn(DCMPL); mv.visitJumpInsn(IFNE, nonZero);
                    mv.visitInsn(DCONST_0); mv.visitVarInsn(DSTORE, 13); mv.visitJumpInsn(GOTO, end);
                    mv.visitLabel(nonZero); mv.visitVarInsn(DLOAD, 11); callNode(mv, owner, node.b()); mv.visitInsn(DMUL);
                    mv.visitVarInsn(DSTORE, 13); mv.visitLabel(end); mv.visitVarInsn(DLOAD, 13);
                }
                case MIN -> {
                    Label keep = new Label(), end = new Label();
                    mv.visitVarInsn(DLOAD, 11); mv.visitLdcInsn(node.b().min()); mv.visitInsn(DCMPG); mv.visitJumpInsn(IFLT, keep);
                    mv.visitVarInsn(DLOAD, 11); callNode(mv, owner, node.b());
                    mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "min", "(DD)D", false);
                    mv.visitVarInsn(DSTORE, 13); mv.visitJumpInsn(GOTO, end);
                    mv.visitLabel(keep); mv.visitVarInsn(DLOAD, 11); mv.visitVarInsn(DSTORE, 13);
                    mv.visitLabel(end); mv.visitVarInsn(DLOAD, 13);
                }
                case MAX -> {
                    Label keep = new Label(), end = new Label();
                    mv.visitVarInsn(DLOAD, 11); mv.visitLdcInsn(node.b().max()); mv.visitInsn(DCMPL); mv.visitJumpInsn(IFGT, keep);
                    mv.visitVarInsn(DLOAD, 11); callNode(mv, owner, node.b());
                    mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "max", "(DD)D", false);
                    mv.visitVarInsn(DSTORE, 13); mv.visitJumpInsn(GOTO, end);
                    mv.visitLabel(keep); mv.visitVarInsn(DLOAD, 11); mv.visitVarInsn(DSTORE, 13);
                    mv.visitLabel(end); mv.visitVarInsn(DLOAD, 13);
                }
            }
        }

        /**
         * @param mv method body
         * @param owner generated name
         * @param node unary density mapping in vanilla arithmetic order
         */
        private void emitMapped(MethodVisitor mv, String owner, Node.Mapped node) {
            callNode(mv, owner, node.input());
            switch (node.type()) {
                case ABS -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "abs", "(D)D", false);
                case SQUARE -> { mv.visitInsn(DUP2); mv.visitInsn(DMUL); }
                case CUBE -> { mv.visitInsn(DUP2); mv.visitInsn(DUP2); mv.visitInsn(DMUL); mv.visitInsn(DMUL); }
                case HALF_NEGATIVE, QUARTER_NEGATIVE -> {
                    Label positive = new Label(), end = new Label();
                    mv.visitVarInsn(DSTORE, 11);
                    mv.visitVarInsn(DLOAD, 11); mv.visitInsn(DCONST_0); mv.visitInsn(DCMPL); mv.visitJumpInsn(IFGT, positive);
                    mv.visitVarInsn(DLOAD, 11); mv.visitLdcInsn(node.type() == Node.MappedType.HALF_NEGATIVE ? 0.5 : 0.25);
                    mv.visitInsn(DMUL); mv.visitVarInsn(DSTORE, 13); mv.visitJumpInsn(GOTO, end);
                    mv.visitLabel(positive); mv.visitVarInsn(DLOAD, 11); mv.visitVarInsn(DSTORE, 13);
                    mv.visitLabel(end); mv.visitVarInsn(DLOAD, 13);
                }
                case SQUEEZE -> {
                    mv.visitLdcInsn(-1.0); mv.visitLdcInsn(1.0);
                    mv.visitMethodInsn(INVOKESTATIC, NOISE_KERNEL, "clamp", "(DDD)D", false);
                    mv.visitVarInsn(DSTORE, 11);
                    mv.visitVarInsn(DLOAD, 11); mv.visitLdcInsn(2.0); mv.visitInsn(DDIV);
                    mv.visitVarInsn(DLOAD, 11); mv.visitVarInsn(DLOAD, 11); mv.visitInsn(DMUL);
                    mv.visitVarInsn(DLOAD, 11); mv.visitInsn(DMUL); mv.visitLdcInsn(24.0); mv.visitInsn(DDIV);
                    mv.visitInsn(DSUB);
                }
            }
        }

        /**
         * @param mv method body
         * @param owner generated name
         * @param node lazy lower-inclusive, upper-exclusive choice
         */
        private void emitRange(MethodVisitor mv, String owner, Node.RangeChoice node) {
            Label out = new Label(), end = new Label();
            callNode(mv, owner, node.input()); mv.visitVarInsn(DSTORE, 11);
            mv.visitVarInsn(DLOAD, 11); mv.visitLdcInsn(node.minInclusive()); mv.visitInsn(DCMPG); mv.visitJumpInsn(IFLT, out);
            mv.visitVarInsn(DLOAD, 11); mv.visitLdcInsn(node.maxExclusive()); mv.visitInsn(DCMPG); mv.visitJumpInsn(IFGE, out);
            callNode(mv, owner, node.inRange()); mv.visitVarInsn(DSTORE, 13); mv.visitJumpInsn(GOTO, end);
            mv.visitLabel(out); callNode(mv, owner, node.outRange()); mv.visitVarInsn(DSTORE, 13);
            mv.visitLabel(end); mv.visitVarInsn(DLOAD, 13);
        }

        /**
         * Pushes table metadata and emits xyz evaluations in order before invoking the primitive NormalNoise function.
         * @param mv method body
         * @param specIndex CPU spec index
         * @param x callback emitting X double bytecode, run only during preparation
         * @param y callback emitting Y double bytecode
         * @param z callback emitting Z double bytecode
         */
        private void emitNoiseCall(MethodVisitor mv, int specIndex, Runnable x, Runnable y, Runnable z) {
            GpuNoiseTables.Spec spec = noiseTables.specs().get(specIndex);
            mv.visitVarInsn(ALOAD, 3); pushInt(mv, spec.permutationOffset());
            mv.visitVarInsn(ALOAD, 4); pushInt(mv, spec.octaveOffset());
            pushInt(mv, spec.firstCount()); pushInt(mv, spec.octaveCount()); mv.visitLdcInsn(spec.valueFactor());
            x.run(); y.run(); z.run();
            mv.visitMethodInsn(INVOKESTATIC, NOISE_KERNEL, "normal", "([BI[DIIIDDDD)D", false);
        }

        /**
         * Pushes a coordinate divided by the already evaluated rarity in double local 13.
         * @param mv method body
         * @param axis xyz coordinate parameter slot
         */
        private void emitRarityCoord(MethodVisitor mv, int axis) {
            mv.visitVarInsn(ILOAD, axis); mv.visitInsn(I2D); mv.visitVarInsn(DLOAD, 13); mv.visitInsn(DDIV);
        }

        /**
         * Emits a lifted integer function with JVM overflow and branch semantics.
         * @param generated class destination
         * @param owner generated name
         * @param integer lifted JVM expression
         */
        private void emitInt(ClassNode generated, String owner, INode integer) {
            MethodVisitor mv = deviceMethod(generated, intNames.get(integer), INT_DESC);
            mv.visitCode();
            Label start = new Label(), end = new Label(); mv.visitLabel(start);
            mv.visitInsn(ICONST_0); mv.visitVarInsn(ISTORE, 11);
            switch (integer) {
                case INode.IntConst constant -> pushInt(mv, constant.value());
                case INode.IntCoord coordinate -> mv.visitVarInsn(ILOAD, coordinate.axis());
                case INode.IntNeg negative -> { callInt(mv, owner, negative.a()); mv.visitInsn(INEG); }
                case INode.DoubleToInt cast -> { callNode(mv, owner, cast.value()); mv.visitInsn(D2I); }
                case INode.IntBin binary -> {
                    callInt(mv, owner, binary.a()); callInt(mv, owner, binary.b());
                    mv.visitInsn(switch (binary.op()) {
                        case ADD -> IADD; case SUB -> ISUB; case MUL -> IMUL; case DIV -> IDIV; case REM -> IREM;
                        case SHL -> ISHL; case SHR -> ISHR; case USHR -> IUSHR; case AND -> IAND; case OR -> IOR; case XOR -> IXOR;
                    });
                }
                case INode.IntStaticCall call -> emitCall(mv, owner, call.owner(), call.name(), call.desc(), call.args());
                case INode.SelectInt select -> {
                    Label jump = new Label(), join = new Label();
                    emitCond(mv, owner, select.cond(), jump);
                    callInt(mv, owner, select.whenFall()); mv.visitVarInsn(ISTORE, 11); mv.visitJumpInsn(GOTO, join);
                    mv.visitLabel(jump); callInt(mv, owner, select.whenJump()); mv.visitVarInsn(ISTORE, 11);
                    mv.visitLabel(join); mv.visitVarInsn(ILOAD, 11);
                }
            }
            mv.visitInsn(IRETURN); mv.visitLabel(end);
            addContextLocals(mv, start, end); mv.visitLocalVariable("branchResult", "I", null, start, end, 11);
            mv.visitMaxs(96, 12); mv.visitEnd();
        }

        /**
         * Invokes an integer helper with the current context.
         * @param mv method body
         * @param owner generated name
         * @param node integer expression to invoke
         */
        private void callInt(MethodVisitor mv, String owner, INode node) {
            loadContext(mv);
            mv.visitMethodInsn(INVOKESTATIC, owner, intNames.get(node), INT_DESC, false);
        }

        /**
         * Emits a branch preserving the original JVM comparison, including unordered NaN direction.
         * @param mv method body
         * @param owner generated name
         * @param condition exact JVM compare semantics
         * @param jump taken target
         */
        private void emitCond(MethodVisitor mv, String owner, Node.Cond condition, Label jump) {
            int opcode = switch (condition.op()) {
                case EQ -> IFEQ; case NE -> IFNE; case LT -> IFLT; case GE -> IFGE; case GT -> IFGT; case LE -> IFLE;
            };
            if (condition.kind() == Node.CmpKind.ICMP) {
                callInt(mv, owner, condition.intA()); callInt(mv, owner, condition.intB());
                opcode += IF_ICMPEQ - IFEQ;
            } else {
                callNode(mv, owner, condition.a()); callNode(mv, owner, condition.b());
                mv.visitInsn(condition.kind() == Node.CmpKind.DCMPL ? DCMPL : DCMPG);
            }
            mv.visitJumpInsn(opcode, jump);
        }

        /**
         * Emits a checked arithmetic/JDK call or a primitive replacement for Mth without reading Minecraft bytecode.
         * @param mv method body
         * @param generated generated owner
         * @param owner source call owner
         * @param name source method name
         * @param descriptor primitive descriptor
         * @param arguments primitive argument expressions in order
         */
        private void emitCall(MethodVisitor mv, String generated, String owner, String name, String descriptor, List<Object> arguments) {
            var call = new Node.StaticCall(owner, name, descriptor, arguments);
            int extern = GpuExternTables.index(call);
            if (extern >= 0) {
                var entry = externs.entry(extern);
                mv.visitVarInsn(ALOAD, 5);
                pushInt(mv, entry.kind()); pushInt(mv, entry.ints()); pushInt(mv, entry.floats()); pushInt(mv, entry.vectors());
                for (int i = 1; i < 4; i++) callNode(mv, generated, (Node) arguments.get(i));
                mv.visitMethodInsn(INVOKESTATIC, "dev/denismasterherobrine/generatoraccelerator2/gpu/kernel/ExternKernel",
                    "sample", "([FIIIIDDD)D", false);
                return;
            }
            String key = checkCall(owner, name, descriptor);
            char[] sorts = StaticCalls.argSorts(descriptor);
            if (sorts.length != arguments.size()) throw new IllegalArgumentException("DFC call argument count differs from descriptor");
            for (int i = 0; i < sorts.length; i++) {
                Object arg = arguments.get(i);
                if (arg instanceof Node node) callNode(mv, generated, node);
                else callInt(mv, generated, (INode) arg);
                if (sorts[i] == 'F') mv.visitInsn(arg instanceof Node ? D2F : I2F);
            }
            if (owner.equals("$op")) {
                mv.visitInsn(switch (name) { case "dadd" -> DADD; case "dsub" -> DSUB; case "dmul" -> DMUL; case "ddiv" -> DDIV; default -> DREM; });
            } else if (key.startsWith("java/lang/Math.")) {
                mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", Names.mojangMethod(name), descriptor, false);
            } else {
                String helper = key.contains(".clampedMap") ? "clampedMap" : key.contains(".clamp(") ? "clamp" : "floor";
                mv.visitMethodInsn(INVOKESTATIC, NOISE_KERNEL, helper, descriptor, false);
            }
        }

        /**
         * @param mv method body
         * @param axis x/y/z local slot, 0..2
         * @param scale coordinate multiplier
         */
        private void emitCoordinates(MethodVisitor mv, int axis, double scale) {
            mv.visitVarInsn(ILOAD, axis); mv.visitInsn(I2D); mv.visitLdcInsn(scale); mv.visitInsn(DMUL);
        }

        /**
         * @param mv method body
         * @param owner generated name
         * @param axis coordinate slot
         * @param scale multiplier
         * @param offset additive shift expression
         */
        private void emitCoordinatePlus(MethodVisitor mv, String owner, int axis, double scale, Node offset) {
            emitCoordinates(mv, axis, scale); callNode(mv, owner, offset); mv.visitInsn(DADD);
        }

        /**
         * @param generated destination class
         * @param owner generated name
         * @param spline binary32 function to emit
         */
        private void emitSpline(ClassNode generated, String owner, Node.SplineSpec spline) {
            MethodVisitor mv = deviceMethod(generated, splineNames.get(spline), SPLINE_DESC);
            mv.visitCode();
            Label start = new Label();
            mv.visitLabel(start);
            if (spline instanceof Node.SplineConst constant) {
                mv.visitLdcInsn(constant.value());
            } else {
                emitSplineMulti(mv, owner, (Node.SplineMulti) spline);
            }
            Label end = new Label();
            mv.visitLabel(end);
            mv.visitInsn(FRETURN);
            addContextLocals(mv, start, end);
            if (spline instanceof Node.SplineMulti) {
                mv.visitLocalVariable("splineX", "F", null, start, end, 11);
                mv.visitLocalVariable("low", "I", null, start, end, 12);
                mv.visitLocalVariable("high", "I", null, start, end, 13);
                mv.visitLocalVariable("halfway", "I", null, start, end, 14);
                mv.visitLocalVariable("probe", "I", null, start, end, 15);
                mv.visitLocalVariable("interval", "I", null, start, end, 16);
            }
            mv.visitMaxs(96, 17);
            mv.visitEnd();
        }

        /**
         * Emits vanilla binary search and a switch selecting lazy nested endpoint values; no recursive GPU calls are introduced.
         * @param mv method body
         * @param owner generated name
         * @param spline original multipoint expression
         */
        private void emitSplineMulti(MethodVisitor mv, String owner, Node.SplineMulti spline) {
            int count = spline.locations().length;
            int offset = splineOffsets.get(spline);
            callNode(mv, owner, spline.coordinate()); mv.visitInsn(D2F); mv.visitVarInsn(FSTORE, 11);
            mv.visitInsn(ICONST_0); mv.visitVarInsn(ISTORE, 12);
            pushInt(mv, count); mv.visitVarInsn(ISTORE, 13);
            Label search = new Label(), searchDone = new Label(), advance = new Label();
            mv.visitLabel(search);
            mv.visitVarInsn(ILOAD, 13); mv.visitJumpInsn(IFEQ, searchDone);
            mv.visitVarInsn(ILOAD, 13); mv.visitInsn(ICONST_2); mv.visitInsn(IDIV); mv.visitVarInsn(ISTORE, 14);
            mv.visitVarInsn(ILOAD, 12); mv.visitVarInsn(ILOAD, 14); mv.visitInsn(IADD); mv.visitVarInsn(ISTORE, 15);
            mv.visitVarInsn(FLOAD, 11); mv.visitVarInsn(ALOAD, 5); pushInt(mv, offset);
            mv.visitVarInsn(ILOAD, 15); mv.visitInsn(ICONST_2); mv.visitInsn(IMUL); mv.visitInsn(IADD);
            mv.visitInsn(FALOAD); mv.visitInsn(FCMPG); mv.visitJumpInsn(IFGE, advance);
            mv.visitVarInsn(ILOAD, 14); mv.visitVarInsn(ISTORE, 13); mv.visitJumpInsn(GOTO, search);
            mv.visitLabel(advance);
            mv.visitVarInsn(ILOAD, 12); mv.visitVarInsn(ILOAD, 14); mv.visitInsn(IADD); mv.visitInsn(ICONST_1);
            mv.visitInsn(IADD); mv.visitVarInsn(ISTORE, 12);
            mv.visitVarInsn(ILOAD, 13); mv.visitVarInsn(ILOAD, 14); mv.visitInsn(ISUB); mv.visitInsn(ICONST_1);
            mv.visitInsn(ISUB); mv.visitVarInsn(ISTORE, 13); mv.visitJumpInsn(GOTO, search);
            mv.visitLabel(searchDone);
            mv.visitVarInsn(ILOAD, 12); mv.visitInsn(ICONST_1); mv.visitInsn(ISUB); mv.visitVarInsn(ISTORE, 16);
            Label defaultCase = new Label();
            Label[] cases = new Label[count + 1];
            for (int i = 0; i < cases.length; i++) cases[i] = new Label();
            mv.visitVarInsn(ILOAD, 16);
            mv.visitTableSwitchInsn(-1, count - 1, defaultCase, cases);
            for (int interval = -1; interval < count; interval++) {
                Label branch = cases[interval + 1];
                mv.visitLabel(branch);
                if (interval < 0) {
                    emitSplineExtend(mv, owner, spline, 0, offset);
                } else if (interval == count - 1) {
                    emitSplineExtend(mv, owner, spline, count - 1, offset);
                } else {
                    mv.visitVarInsn(FLOAD, 11);
                    emitSplineTableValue(mv, offset, interval, false);
                    emitSplineTableValue(mv, offset, interval + 1, false);
                    callSpline(mv, owner, spline.values().get(interval));
                    callSpline(mv, owner, spline.values().get(interval + 1));
                    emitSplineTableValue(mv, offset, interval, true);
                    emitSplineTableValue(mv, offset, interval + 1, true);
                    mv.visitMethodInsn(INVOKESTATIC, NOISE_KERNEL, "splineInterval", "(FFFFFFF)F", false);
                }
                mv.visitInsn(FRETURN);
            }
            mv.visitLabel(defaultCase);
            mv.visitInsn(FCONST_0);
        }

        /**
         * @param mv method body
         * @param owner generated name
         * @param spline original spline
         * @param index endpoint knot
         * @param offset first float of its records
         */
        private void emitSplineExtend(MethodVisitor mv, String owner, Node.SplineMulti spline, int index, int offset) {
            mv.visitVarInsn(FLOAD, 11);
            emitSplineTableValue(mv, offset, index, false);
            callSpline(mv, owner, spline.values().get(index));
            emitSplineTableValue(mv, offset, index, true);
            mv.visitMethodInsn(INVOKESTATIC, NOISE_KERNEL, "extend", "(FFFF)F", false);
        }

        /**
         * @param mv method body
         * @param offset first record float
         * @param index knot number
         * @param derivative true for derivative, false for location
         */
        private void emitSplineTableValue(MethodVisitor mv, int offset, int index, boolean derivative) {
            mv.visitVarInsn(ALOAD, 5); pushInt(mv, offset + index * 2 + (derivative ? 1 : 0));
            mv.visitInsn(FALOAD);
        }

        /** Whether evaluating a node only computes its value and memos, without reserved flags (beard, FLOODED capture). */
        private final IdentityHashMap<Node, Boolean> sideEffectFree = new IdentityHashMap<>();

        /**
         * @param spline top-level spline
         * @return distinct memoized coordinates of the whole spline tree in first-use order, each free of side effects;
         *     evaluating them early only fills memos the switches would fill lazily
         */
        private List<Node> prefetchedCoordinates(Node.SplineSpec spline) {
            List<Node> out = new ArrayList<>();
            java.util.Set<Object> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
            java.util.ArrayDeque<Node.SplineSpec> work = new java.util.ArrayDeque<>();
            work.push(spline);
            while (!work.isEmpty()) {
                if (!(work.pop() instanceof Node.SplineMulti multi) || !seen.add(multi)) continue;
                Node coordinate = multi.coordinate();
                if (memoIds.containsKey(coordinate) && seen.add(coordinate) && sideEffectFree(coordinate)) out.add(coordinate);
                for (int i = multi.values().size() - 1; i >= 0; i--) work.push(multi.values().get(i));
            }
            return out;
        }

        /** @param root expression @return true if no reachable node writes a reserved flag or capture slot */
        private boolean sideEffectFree(Node root) {
            Boolean known = sideEffectFree.get(root);
            if (known != null) return known;
            boolean free = true;
            java.util.Set<Node> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
            java.util.ArrayDeque<Node> work = new java.util.ArrayDeque<>(List.of(root));
            while (free && !work.isEmpty()) {
                Node node = work.pop();
                if (!seen.add(node)) continue;
                if (node instanceof Node.Beardifier) free = false;
                else if (node instanceof Node.Marker m && mode == Mode.APOINT && m.type() == Node.MarkerType.CACHE_2D
                    && !pointDependencies.of(m.child()).isXzOrConst() && pointPlan.cache2d == GpuGraphPlan.Cache2d.FLOODED) free = false;
                else for (Node child : RefCount.children(node)) work.push(child);
            }
            sideEffectFree.put(root, free);
            return free;
        }

        /**
         * @param mv method body
         * @param owner generated name
         * @param child density function invoked with the current context
         */
        private void callNode(MethodVisitor mv, String owner, Node child) {
            loadContext(mv);
            mv.visitMethodInsn(INVOKESTATIC, owner, nodeNames.get(child), NODE_DESC, false);
        }

        /**
         * @param mv method body
         * @param owner generated name
         * @param spline binary32 function invoked with the current context
         */
        private void callSpline(MethodVisitor mv, String owner, Node.SplineSpec spline) {
            loadContext(mv);
            mv.visitMethodInsn(INVOKESTATIC, owner, splineNames.get(spline), SPLINE_DESC, false);
        }

        /**
         * @param mv destination body receiving xyz, global tables and private scratch arguments on its stack
         */
        private static void loadContext(MethodVisitor mv) {
            mv.visitVarInsn(ILOAD, 0); mv.visitVarInsn(ILOAD, 1); mv.visitVarInsn(ILOAD, 2);
            mv.visitVarInsn(ALOAD, 3); mv.visitVarInsn(ALOAD, 4); mv.visitVarInsn(ALOAD, 5);
            mv.visitVarInsn(ALOAD, 6); mv.visitVarInsn(ALOAD, 7);
            mv.visitVarInsn(ALOAD, 8); mv.visitVarInsn(ALOAD, 9); mv.visitVarInsn(ALOAD, 10);
        }

        /** @return freshly packed preparation-owned spline data, nonempty */
        private float[] splineTable() {
            return splineTable;
        }
    }

    /**
     * @param owner destination class
     * @param name stable method name
     * @param descriptor scalar return signature
     * @return noinline method with private scratch parameters; {@link #relaxInlining} later frees helpers whose
     *     inlining cannot duplicate code
     */
    private static MethodVisitor deviceMethod(ClassNode owner, String name, String descriptor) {
        MethodVisitor mv = owner.visitMethod(ACC_PUBLIC | ACC_STATIC, name, descriptor, null, null);
        mv.visitParameterAnnotation(6, "Lcom/sixik/gpu/api/annotations/Private;", false).visitEnd();
        mv.visitParameterAnnotation(7, "Lcom/sixik/gpu/api/annotations/Private;", false).visitEnd();
        mv.visitParameterAnnotation(9, "Lcom/sixik/gpu/api/annotations/Private;", false).visitEnd();
        var annotation = mv.visitAnnotation(DEVICE_FUNCTION, false);
        annotation.visitEnum("inline", "Lcom/sixik/gpu/api/enums/InlinePolicy;", "NEVER");
        annotation.visitEnd();
        return mv;
    }

    /** Largest helper body, in real JVM instructions, that may be inlined at several call sites. */
    private static final int TINY_HELPER = 40;

    /**
     * Lets the device compiler inline helpers whose inlining cannot duplicate code: a helper with one call site, or a
     * tiny leaf helper that calls no other generated helper. Shared helpers with real bodies (memoized nodes, nested
     * spline values) stay {@code noinline}, so code size stays linear in the graph. Call sites are counted across all
     * classes of one compilation unit.
     * @param classes every generated class of the unit, complete with its kernels and dispatchers
     */
    private static void relaxInlining(ClassNode... classes) {
        Map<String, org.objectweb.asm.tree.MethodNode> helpers = new LinkedHashMap<>();
        for (ClassNode c : classes) for (var m : c.methods) helpers.put(c.name + '.' + m.name + m.desc, m);
        Map<String, Integer> sites = new java.util.HashMap<>();
        Map<org.objectweb.asm.tree.MethodNode, Boolean> leaf = new IdentityHashMap<>();
        for (var m : helpers.values()) {
            boolean calls = false;
            for (var insn : m.instructions) {
                if (insn instanceof org.objectweb.asm.tree.MethodInsnNode call) {
                    String key = call.owner + '.' + call.name + call.desc;
                    if (helpers.containsKey(key)) { sites.merge(key, 1, Integer::sum); calls = true; }
                }
            }
            leaf.put(m, !calls);
        }
        for (var e : helpers.entrySet()) {
            var m = e.getValue();
            int count = sites.getOrDefault(e.getKey(), 0), size = 0;
            for (var insn : m.instructions) if (insn.getOpcode() >= 0) size++;
            if (count > 1 && !(leaf.get(m) && size <= TINY_HELPER)) continue;
            if (m.invisibleAnnotations == null) continue;
            for (var annotation : m.invisibleAnnotations) {
                if (!annotation.desc.equals(DEVICE_FUNCTION) || annotation.values == null) continue;
                for (int i = 0; i + 1 < annotation.values.size(); i += 2) {
                    if ("inline".equals(annotation.values.get(i))) {
                        annotation.values.set(i + 1, new String[]{"Lcom/sixik/gpu/api/enums/InlinePolicy;", "DEFAULT"});
                    }
                }
            }
        }
    }

    /**
     * @param mv device method
     * @param start first context scope label
     * @param end exclusive context scope end
     */
    private static void addContextLocals(MethodVisitor mv, Label start, Label end) {
        mv.visitLocalVariable("x", "I", null, start, end, 0);
        mv.visitLocalVariable("y", "I", null, start, end, 1);
        mv.visitLocalVariable("z", "I", null, start, end, 2);
        mv.visitLocalVariable("permutation", "[B", null, start, end, 3);
        mv.visitLocalVariable("octaves", "[D", null, start, end, 4);
        mv.visitLocalVariable("splineTable", "[F", null, start, end, 5);
        mv.visitLocalVariable("memo", "[D", null, start, end, 6);
        mv.visitLocalVariable("memoValid", "[B", null, start, end, 7);
        mv.visitLocalVariable("flat", "[D", null, start, end, 8);
        mv.visitLocalVariable("layout", "[I", null, start, end, 9);
        mv.visitLocalVariable("hoist", "[D", null, start, end, 10);
    }

    /**
     * @param mv point kernel
     * @param start first scope label
     * @param end exclusive scope end
     */
    private static void addKernelLocals(MethodVisitor mv, Label start, Label end) {
        mv.visitLocalVariable("coordinates", "[I", null, start, end, 0);
        mv.visitLocalVariable("permutation", "[B", null, start, end, 1);
        mv.visitLocalVariable("octaves", "[D", null, start, end, 2);
        mv.visitLocalVariable("splineTable", "[F", null, start, end, 3);
        mv.visitLocalVariable("output", "[D", null, start, end, 4);
        mv.visitLocalVariable("count", "I", null, start, end, 5);
        mv.visitLocalVariable("index", "I", null, start, end, 6);
        mv.visitLocalVariable("coordinateBase", "I", null, start, end, 7);
        mv.visitLocalVariable("x", "I", null, start, end, 8);
        mv.visitLocalVariable("y", "I", null, start, end, 9);
        mv.visitLocalVariable("z", "I", null, start, end, 10);
        mv.visitLocalVariable("memo", "[D", null, start, end, 11);
        mv.visitLocalVariable("memoValid", "[B", null, start, end, 12);
        mv.visitLocalVariable("layout", "[I", null, start, end, 13);
    }

    /**
     * @param mv destination body
     * @param value signed integer constant emitted with the smallest supported instruction
     */
    private static void pushInt(MethodVisitor mv, int value) {
        if (value >= -1 && value <= 5) mv.visitInsn(ICONST_0 + value);
        else if (value >= Byte.MIN_VALUE && value <= Byte.MAX_VALUE) mv.visitIntInsn(BIPUSH, value);
        else if (value >= Short.MIN_VALUE && value <= Short.MAX_VALUE) mv.visitIntInsn(SIPUSH, value);
        else mv.visitLdcInsn(value);
    }
}
