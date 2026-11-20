package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import com.sixik.gpu.codegen.opencl.Target;
import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.frontend.asm.Bindings;
import com.sixik.gpu.frontend.asm.ClassSource;
import com.sixik.gpu.frontend.asm.Links;
import dev.denismasterherobrine.generatoraccelerator2.dfc.analysis.CoordDeps;
import dev.denismasterherobrine.generatoraccelerator2.dfc.analysis.RefCount;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.*;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.*;
import dev.denismasterherobrine.generatoraccelerator2.platform.Names;
import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.ClassNode;

/** ASM lowering of certified corner/block/vein graphs with explicit error pairs, memo state and spline bounds. */
public final class GpuCertifiedEmitter implements Opcodes {
    /**
     * Validates certified graph coverage before creating native stages, without consulting the manual OpenCL emitter.
     * @param plan shared producer analysis
     * @param specs normal noise descriptors
     * @param blended blended noise descriptors
     * @throws IllegalArgumentException when the graph requires the existing FP64 fallback
     */
    public static void validate(GpuGraphPlanner.Plan plan, List<NoiseSpec> specs, List<BlendedSpec> blended) {
        if (!plan.roots.isEmpty()) lower(plan.region, specs, blended, plan.perChunkCorners);
        lowerBlock(new GpuBlockPlan(plan), specs, blended, false, false);
    }
    /** Context: XYZ, three tables, private memo/flags, flat/layout/hoists and optional certified corner value/error planes. */
    private static final String CONTEXT = "III[B[D[F[F[B[D[I[D[F[F";
    /** Certified node result packs value/error floats into a long. */
    private static final String DESC = "(" + CONTEXT + ")J";
    /** GPU segment value-semantic result class. */
    private static final String SEGMENT = Type.getInternalName(CertifiedSplineKernel.Segment.class);
    /** Generated class owner, never loaded into the host JVM. */
    private static final String OWNER = "ga2/generated/CertifiedCorners";
    /** Callable-function and private-parameter annotation descriptors. */
    private static final String DEVICE = "Lcom/sixik/gpu/api/annotations/DeviceFunction;", PRIVATE = "Lcom/sixik/gpu/api/annotations/Private;";

    /** Prevents construction. */
    private GpuCertifiedEmitter() {}

    /**
     * Compiles one shared or per-chunk certified corner producer.
     * @param plan finalized region layout
     * @param specs normal noises
     * @param blended blended noises
     * @param target selected capabilities
     * @param perChunk whether to evaluate listed chunks and their structures
     * @return artifact and independent primitive tables
     */
    public static GpuJavaEmitter.Compiled compile(GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, Target target, boolean perChunk) {
        var input = lower(plan, specs, blended, perChunk);
        return new GpuJavaEmitter.Compiled(JavaToGpuCompiler.compile(input.unit(), target), input.noiseTables(), input.splineTable(), input.roots());
    }

    /**
     * Builds library-backed certified corner bytecode for compilation or interpretation.
     * @param plan finalized graph/layout
     * @param specs normal noise descriptors
     * @param blended blended noise descriptors
     * @param perChunk listed-chunk policy
     * @return temporary frontend input
     */
    static GpuJavaEmitter.Input lower(GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, boolean perChunk) {
        if (plan.corners().isEmpty()) throw new IllegalArgumentException("No certified corner roots");
        var noise = GpuNoiseTables.pack(specs, blended);
        var lowering = new Lowering(plan, noise, perChunk);
        plan.corners().forEach(lowering::collect);
        var generated = new ClassNode(); generated.visit(V21, ACC_PUBLIC | ACC_FINAL, OWNER, null, "java/lang/Object", null);
        generated.visitSource("ga2/dfc/certified-corners", null);
        for (Node node : lowering.nodes) lowering.emitNode(generated, node);
        for (INode integer : lowering.integers) lowering.emitInteger(generated, integer);
        for (Node.SplineMulti spline : lowering.splines) { lowering.emitSegment(generated, spline); lowering.emitSpline(generated, spline); }
        String callback = "(I" + CONTEXT + ")J";
        MethodVisitor mv = generated.visitMethod(ACC_PUBLIC | ACC_STATIC, "value", callback, null, null);
        for (int p : new int[]{7, 8, 10}) mv.visitParameterAnnotation(p, PRIVATE, false).visitEnd();
        mv.visitAnnotation(DEVICE, false).visitEnd(); mv.visitCode();
        Label start = new Label(), end = new Label(); mv.visitLabel(start);
        for (int root = 0; root < plan.corners().size(); root++) {
            Label next = new Label(); mv.visitVarInsn(ILOAD, 0); integer(mv, root); mv.visitJumpInsn(IF_ICMPNE, next);
            context(mv, 1); mv.visitMethodInsn(INVOKESTATIC, OWNER, lowering.names.get(plan.corners().get(root)), DESC, false); mv.visitInsn(LRETURN); mv.visitLabel(next);
        }
        mv.visitInsn(LCONST_0); mv.visitInsn(LRETURN); mv.visitLabel(end); locals(mv, callback, start, end); mv.visitMaxs(96, 40); mv.visitEnd(); generated.visitEnd();
        String library = Type.getInternalName(CertifiedCornerKernel.class);
        Bindings bindings = Bindings.none();
        Map<String, Integer> settings = Map.ofEntries(Map.entry("MEMOS", lowering.coordinateBase() + 2 * lowering.coordinates.size()),
            Map.entry("RESULTS", plan.corners().size() * 2),
            Map.entry("FLAGS", Math.max(1, lowering.memo.size())), Map.entry("BEARD_BASE", lowering.memo.size() * 2),
            Map.entry("ROOTS", plan.corners().size()), Map.entry("HOISTS", Math.max(1, plan.hoisted().size())),
            Map.entry("CW", plan.cellWidth()), Map.entry("CH", plan.cellHeight()), Map.entry("MIN_Y", plan.minY()),
            Map.entry("PER_CHUNK", perChunk ? 1 : 0), Map.entry("BEARD", lowering.nodes.stream().anyMatch(n -> n instanceof Node.Beardifier) ? 1 : 0));
        for (var setting : settings.entrySet()) bindings = bindings.constant(library, setting.getKey(), setting.getValue());
        var unit = new AsmJit.Unit(ClassSource.of(CertifiedCornerKernel.class.getClassLoader()), Map.of(OWNER, generated),
            List.of(AsmJit.Entry.of(library, "corner", descriptor(CertifiedCornerKernel.class, "corner"))), bindings,
            Links.none().redirect(library, "value", callback, OWNER, "value", callback));
        return new GpuJavaEmitter.Input(unit, noise, lowering.table(), List.of("corner"));
    }

    /**
     * Compiles certified block decisions and independent BLOCK/VEIN callbacks.
     * @param plan finalized settings @param specs normal noises @param blended blended noises @param target device capabilities
     * @param densityProbe whether to write diagnostic triples @param perturb whether to perturb density within its bound for acceptance tests
     * @return owned-ready artifact and primitive tables
     */
    public static GpuJavaEmitter.Compiled compileBlock(GpuBlockPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, Target target, boolean densityProbe, boolean perturb) {
        var input = lowerBlock(plan, specs, blended, densityProbe, perturb);
        return new GpuJavaEmitter.Compiled(JavaToGpuCompiler.compile(input.unit(), target), input.noiseTables(), input.splineTable(), input.roots());
    }

    /**
     * Builds block/vein helpers with one shared reserved scratch area and separate lazy memo contexts.
     * @param plan graph settings @param specs normal noises @param blended blended noises
     * @param densityProbe whether to write diagnostics @param perturb whether to perturb density for tests
     * @return temporary frontend unit
     */
    static GpuJavaEmitter.Input lowerBlock(GpuBlockPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, boolean densityProbe, boolean perturb) {
        var noise = GpuNoiseTables.pack(specs, blended);
        var block = new Lowering(plan.region, noise, plan.perChunkCorners); var vein = new Lowering(plan.region, noise, plan.perChunkCorners);
        var blockRoots = List.of(plan.blockRoots.get(0), plan.aquifers ? plan.blockRoots.get(1) : new Node.Const(0));
        var veinRoots = plan.veins ? plan.veinRoots : List.<Node>of(new Node.Const(0), new Node.Const(0), new Node.Const(0));
        block.blockPlan = plan; vein.blockPlan = plan; vein.vein = true;
        block.refs = RefCount.of(blockRoots); vein.refs = RefCount.of(veinRoots);
        block.owner = "ga2/generated/CertifiedBlockGraph"; vein.owner = "ga2/generated/CertifiedVeinGraph";
        blockRoots.forEach(block::collect); veinRoots.forEach(vein::collect);
        int reserved = Math.max(block.memo.size(), vein.memo.size()); block.reserved = reserved; vein.reserved = reserved;
        vein.offsets.replaceAll((spline, offset) -> offset + block.splineFloats.size());
        vein.externs.shift(block.splineFloats.size());
        float[] blockTable = block.table();
        float[] table = Arrays.copyOf(blockTable, blockTable.length + vein.splineFloats.size());
        for (int i = 0; i < vein.splineFloats.size(); i++) table[block.certified.values.length + block.splineFloats.size() + i] = vein.splineFloats.get(i);
        var classes = new HashMap<String, ClassNode>();
        for (var lowering : List.of(block, vein)) {
            var generated = new ClassNode(); generated.visit(V21, ACC_PUBLIC | ACC_FINAL, lowering.owner, null, "java/lang/Object", null);
            generated.visitSource("ga2/dfc/certified-" + (lowering.vein ? "vein" : "block"), null);
            for (var node : lowering.nodes) lowering.emitNode(generated, node);
            for (var integer : lowering.integers) lowering.emitInteger(generated, integer);
            for (var spline : lowering.splines) { lowering.emitSegment(generated, spline); lowering.emitSpline(generated, spline); }
            generated.visitEnd(); classes.put(lowering.owner, generated);
        }
        String callback = "(I" + CONTEXT + ")J", linkOwner = "ga2/generated/CertifiedBlockLinks";
        var links = new ClassNode(); links.visit(V21, ACC_PUBLIC | ACC_FINAL, linkOwner, null, "java/lang/Object", null);
        MethodVisitor mv = links.visitMethod(ACC_PUBLIC | ACC_STATIC, "value", callback, null, null);
        for (int p : new int[]{7, 8, 10}) mv.visitParameterAnnotation(p, PRIVATE, false).visitEnd();
        mv.visitAnnotation(DEVICE, false).visitEnd(); mv.visitCode(); Label start = new Label(), end = new Label(); mv.visitLabel(start);
        List<Node> all = new ArrayList<>(blockRoots); all.addAll(veinRoots);
        for (int root = 0; root < all.size(); root++) {
            Label next = new Label(); mv.visitVarInsn(ILOAD, 0); integer(mv, root); mv.visitJumpInsn(IF_ICMPNE, next);
            var lowering = root < 2 ? block : vein; context(mv, 1);
            mv.visitMethodInsn(INVOKESTATIC, lowering.owner, lowering.names.get(all.get(root)), DESC, false); mv.visitInsn(LRETURN); mv.visitLabel(next);
        }
        mv.visitInsn(LCONST_0); mv.visitInsn(LRETURN); mv.visitLabel(end); locals(mv, callback, start, end); mv.visitMaxs(96, 42); mv.visitEnd(); links.visitEnd(); classes.put(linkOwner, links);
        String library = Type.getInternalName(CertifiedBlockKernel.class);
        boolean beard = block.nodes.stream().anyMatch(n -> n instanceof Node.Beardifier);
        Map<String, Integer> settings = Map.ofEntries(Map.entry("MEMOS", Math.max(block.coordinateBase() + 2 * block.coordinates.size(), vein.coordinateBase() + 2 * vein.coordinates.size())),
            Map.entry("FLAGS", Math.max(1, reserved)), Map.entry("BEARD_BASE", reserved * 2),
            Map.entry("CW", plan.region.cellWidth()), Map.entry("CH", plan.region.cellHeight()), Map.entry("MIN_Y", plan.region.minY()), Map.entry("HEIGHT", plan.height),
            Map.entry("ROOTS", plan.region.corners().size()), Map.entry("HOISTS", plan.region.blockHoisted().size()), Map.entry("CELLS", plan.cellsPerChunk), Map.entry("MIN_GRID_Y", plan.minGridY),
            Map.entry("PER_CHUNK", plan.perChunkCorners ? 1 : 0), Map.entry("BEARD", beard ? 1 : 0), Map.entry("AQUIFERS", plan.aquifers ? 1 : 0), Map.entry("VEINS", plan.veins ? 1 : 0),
            Map.entry("FLUID_LAVA", plan.fluidLava ? 1 : 0), Map.entry("LIQUIDS", plan.liquidRegions ? 1 : 0), Map.entry("WRITE_DENSITY", densityProbe ? 1 : 0), Map.entry("PERTURB", perturb ? 1 : 0));
        Bindings bindings = Bindings.none(); for (var setting : settings.entrySet()) bindings = bindings.constant(library, setting.getKey(), setting.getValue());
        bindings = bindings.table(library, "CANONICAL", plan.canonical()).table(Type.getInternalName(BlockKernel.class), "PICKER", plan.picker())
            .constant(Type.getInternalName(BlockKernel.class), "FLUID_LAVA", plan.fluidLava ? 1 : 0);
        var unit = new AsmJit.Unit(ClassSource.of(CertifiedBlockKernel.class.getClassLoader()), classes,
            List.of(AsmJit.Entry.of(library, "block", descriptor(CertifiedBlockKernel.class, "block"))), bindings,
            Links.none().redirect(library, "value", callback, linkOwner, "value", callback));
        return new GpuJavaEmitter.Input(unit, noise, table, List.of("block"));
    }

    /** Per-compilation graph names, memo layout and immutable primitive tables. */
    private static final class Lowering {
        /** Finalized producer geometry and identity maps. */
        private final GpuGraphPlan plan;
        /** Noise metadata and split-coordinate float records. */
        private final GpuNoiseTables noise;
        /** Certified noise records preceding spline records. */
        private final GpuCertifiedTables certified;
        /** Listed-chunk structure policy. */
        private final boolean perChunk;
        /** BLOCK/VEIN settings, null in corner mode. */
        private GpuBlockPlan blockPlan;
        /** Whether interpolators use the vein Y/X/Z order. */
        private boolean vein;
        /** Generated class owner and shared reserved memo-pair base. */
        private String owner = OWNER;
        /** First reserved pair, assigned after collecting both block and vein memos. */
        private int reserved = -1;
        /** Reference counts for lazy nonconstant memos. */
        private RefCount refs;
        /** Chunk dependencies used to reject order-sensitive nested caches. */
        private final CoordDeps dependencies = new CoordDeps(true);
        /** Identity-based graph method names and memo slot indices. */
        private final IdentityHashMap<Node, String> names = new IdentityHashMap<>();
        /** Memo pair index, before multiplication by two. */
        private final IdentityHashMap<Node, Integer> memo = new IdentityHashMap<>();
        /** Children-before-parents graph nodes. */
        private final List<Node> nodes = new ArrayList<>();
        /** Lifted integer names and dependency order. */
        private final IdentityHashMap<INode, String> intNames = new IdentityHashMap<>();
        /** Integer helper nodes. */
        private final List<INode> integers = new ArrayList<>();
        /** Spline names and float-table offsets by identity. */
        private final IdentityHashMap<Node.SplineMulti, Integer> splineIds = new IdentityHashMap<>();
        /** Multi-splines in dependency order. */
        private final List<Node.SplineMulti> splines = new ArrayList<>();
        /** All eagerly sampled spline coordinates, matching legacy LinkedHashMap equality/order. */
        private final Map<Node, Integer> coordinates = new LinkedHashMap<>();
        /** Interleaved spline location/derivative records following the noise table. */
        private final List<Float> splineFloats = new ArrayList<>();
        /** Primitive extern records share splineFloats behind the certified-noise prefix. */
        private final GpuExternTables externs;
        /** Per-spline first float index in the combined record buffer. */
        private final IdentityHashMap<Node.SplineMulti, Integer> offsets = new IdentityHashMap<>();

        /**
     * @param plan graph layout
     * @param noise independent tables
     * @param perChunk listed-chunk policy
     */
        Lowering(GpuGraphPlan plan, GpuNoiseTables noise, boolean perChunk) {
            this.plan = plan; this.noise = noise; this.perChunk = perChunk; certified = new GpuCertifiedTables(noise); refs = RefCount.of(plan.corners());
            externs = new GpuExternTables(splineFloats, certified.values.length);
        }

        /** @return first float reserved for eager spline coordinate pairs */
        int coordinateBase() { return beardBase() + 2 + (blockPlan == null ? 0 : 2 * plan.blockHoisted().size()); }

        /** @return first float reserved for the rounded beardifier value/error */
        int beardBase() { return 2 * (reserved < 0 ? memo.size() : reserved); }

        /** @param node graph expression @return producer-owned hoist index, or -1 */
        int hoistIndex(Node node) { return blockPlan == null ? plan.hoistIndex(node) : vein ? -1 : blockPlan.blockHoistIndex(node); }

        /** @return independent combined noise/spline table */
        float[] table() { float[] s = new float[splineFloats.size()]; for (int i = 0; i < s.length; i++) s[i] = splineFloats.get(i); return certified.append(s); }

        /**
     * @param node graph expression to validate and name before emission
     */
        void collect(Node node) {
            if (names.containsKey(node)) return;
            if (hoistIndex(node) >= 0) { /* Producer owns this subtree. */ }
            else if (node instanceof Node.Marker m) {
                if (m.type() == Node.MarkerType.FLAT_CACHE) plan.flatIndex(m);
                else if (m.type() == Node.MarkerType.INTERPOLATED && blockPlan != null) blockPlan.interpolationIndex(m);
                else {
                    if (m.type() == Node.MarkerType.INTERPOLATED || m.type() == Node.MarkerType.CACHE_ALL_IN_CELL
                        || m.type() == Node.MarkerType.CACHE_2D && !dependencies.of(m.child()).isXzOrConst()) throw new IllegalArgumentException("Invalid certified corner marker " + m.type());
                    collect(m.child());
                }
            } else if (node instanceof Node.Beardifier) { if (vein || blockPlan == null && !perChunk) throw new IllegalArgumentException("Invalid certified beardifier context"); }
            else if (node instanceof Node.Spline s) collectSpline(s.spline());
            else if (node instanceof Node.IntToDouble i) collectInt(i.value());
            else if (node instanceof Node.Select s) { collectCondition(s.cond()); collect(s.whenJump()); collect(s.whenFall()); }
            else if (node instanceof Node.StaticCall s) {
                int extern = GpuExternTables.index(s);
                if (extern >= 0) externs.collect(extern); else checkCall(s);
                for (Object arg : s.args().subList(extern >= 0 ? 1 : 0, s.args().size())) {
                    if (arg instanceof Node n) collect(n); else collectInt((INode) arg);
                }
            } else if (node instanceof Node.NoiseAt n) {
                for (Node coordinate : List.of(n.x(), n.y(), n.z())) {
                    collect(coordinate);
                    collectExactCoordinate(coordinate);
                }
            } else if (node instanceof Node.EndIslands || node instanceof Node.Unsupported) throw new IllegalArgumentException("Uncertified node " + node.getClass().getSimpleName());
            else for (Node child : RefCount.children(node)) collect(child);
            if (node instanceof Node.Const c) constant(c.value());
            if (node instanceof Node.MulOrAdd a) constant(a.argument());
            names.put(node, "n" + nodes.size());
            if (refs.count(node) > 1 && !(node instanceof Node.Const)) memo.put(node, memo.size());
            nodes.add(node);
        }

        /**
     * @param spline reachable spline to register with its eager coordinates
     */
        void collectSpline(Node.SplineSpec spline) {
            if (!(spline instanceof Node.SplineMulti s) || splineIds.containsKey(s)) return;
            if (s.locations().length == 0 || s.locations().length != s.values().size() || s.derivatives().length != s.values().size()) throw new IllegalArgumentException("Malformed certified spline");
            coordinates.computeIfAbsent(s.coordinate(), ignored -> coordinates.size()); collect(s.coordinate());
            for (var child : s.values()) collectSpline(child);
            offsets.put(s, certified.values.length + splineFloats.size());
            for (int i = 0; i < s.locations().length; i++) { splineFloats.add(s.locations()[i]); splineFloats.add(s.derivatives()[i]); }
            splineIds.put(s, splines.size()); splines.add(s);
        }

        /**
     * @param value integer expression to validate and name
     */
        void collectInt(INode value) {
            if (intNames.containsKey(value)) return;
            switch (value) {
                case INode.IntBin b -> { collectInt(b.a()); collectInt(b.b()); }
                case INode.IntNeg n -> collectInt(n.a());
                case INode.DoubleToInt d -> {
                    collect(d.value());
                    if (d.value() instanceof Node.StaticCall s && s.owner().equals("$op") && s.name().equals("dadd")
                        && s.args().getFirst() instanceof Node.IntToDouble i) {
                        collectInt(i.value()); collect((Node) s.args().get(1));
                    }
                }
                case INode.IntStaticCall c -> { if (!key(c.owner(), c.name(), c.desc()).equals("net/minecraft/util/Mth.floor(D)I")) throw new IllegalArgumentException("Uncertified int call"); collect((Node) c.args().getFirst()); }
                case INode.SelectInt s -> { collectCondition(s.cond()); collectInt(s.whenJump()); collectInt(s.whenFall()); }
                default -> { }
            }
            intNames.put(value, "i" + integers.size()); integers.add(value);
        }

        /**
     * @param condition branch dependencies
     */
        void collectCondition(Node.Cond condition) {
            if (condition.kind() == Node.CmpKind.ICMP) { collectInt(condition.intA()); collectInt(condition.intB()); }
            else { collect(condition.a()); collect(condition.b()); }
        }

        /**
     * @param mv helper body
     * @param node child expression
     */
        void callNode(MethodVisitor mv, Node node) {
            String name = names.get(node);
            if (name == null) throw new IllegalStateException("Certified node was not collected: " + node);
            context(mv, 0); mv.visitMethodInsn(INVOKESTATIC, this.owner, name, DESC, false);
        }

        /**
     * @param mv helper body
     * @param value integer expression
     */
        void callInt(MethodVisitor mv, INode value) {
            String name = intNames.get(value);
            if (name == null) throw new IllegalStateException("Certified integer was not collected: " + value);
            context(mv, 0); mv.visitMethodInsn(INVOKESTATIC, this.owner, name, "(" + CONTEXT + ")I", false);
        }

        /**
     * @param owner generated class
     * @param node validated graph expression
     */
        void emitNode(ClassNode owner, Node node) {
            MethodVisitor mv = method(owner, names.get(node), DESC, 0); Label start = new Label(), end = new Label(); mv.visitLabel(start);
            for (int slot : new int[]{13, 15, 17, 19}) { mv.visitInsn(LCONST_0); mv.visitVarInsn(LSTORE, slot); }
            Integer id = memo.get(node);
            if (id != null) {
                Label compute = new Label(); mv.visitVarInsn(ALOAD, 7); integer(mv, id); mv.visitInsn(BALOAD); mv.visitJumpInsn(IFEQ, compute);
                pairRead(mv, id * 2); mv.visitInsn(LRETURN); mv.visitLabel(compute);
            }
            if (hoistIndex(node) >= 0) {
                if (blockPlan != null) pairRead(mv, beardBase() + 2 + hoistIndex(node) * 2);
                else { mv.visitVarInsn(ALOAD, 10); layout(mv, 4); integer(mv, hoistIndex(node)); mv.visitInsn(IADD); mv.visitInsn(DALOAD); invoke(mv, CertifiedMathKernel.class, "rounded"); }
            } else if (node instanceof Node.Const c) mv.visitLdcInsn(constant(c.value()));
            else if (node instanceof Node.Ap2 a) emitAp2(mv, a);
            else if (node instanceof Node.MulOrAdd a) { callNode(mv, a.input()); folded(mv, a.argument(), a.mul()); }
            else if (node instanceof Node.Mapped a) { callNode(mv, a.input()); integer(mv, a.type().ordinal()); invoke(mv, CertifiedDfcKernel.class, "mapped"); }
            else if (node instanceof Node.Clamp a) {
                callNode(mv, a.input()); mv.visitLdcInsn((float) a.lo()); mv.visitLdcInsn((float) a.hi());
                mv.visitLdcInsn(ceil(Math.max(Math.abs(a.lo() - (float) a.lo()), Math.abs(a.hi() - (float) a.hi())))); invoke(mv, CertifiedDfcKernel.class, "clamp");
            } else if (node instanceof Node.YGradient a) {
                mv.visitVarInsn(ILOAD, 1); mv.visitInsn(I2D); mv.visitLdcInsn((double) a.fromY()); mv.visitLdcInsn((double) a.toY()); mv.visitLdcInsn(a.fromValue()); mv.visitLdcInsn(a.toValue());
                invoke(mv, NoiseKernel.class, "clampedMap"); invoke(mv, CertifiedMathKernel.class, "rounded");
            } else if (node instanceof Node.RangeChoice a) emitRange(mv, a);
            else if (node instanceof Node.Noise a) emitNormal(mv, a.spec(), new double[]{a.xzScale(), a.yScale(), a.xzScale()}, null);
            else if (node instanceof Node.ShiftedNoise a) {
                callNode(mv, a.shiftX()); mv.visitVarInsn(LSTORE, 13); callNode(mv, a.shiftY()); mv.visitVarInsn(LSTORE, 15); callNode(mv, a.shiftZ()); mv.visitVarInsn(LSTORE, 17);
                emitNormal(mv, a.spec(), new double[]{a.xzScale(), a.yScale(), a.xzScale()}, new int[]{13, 15, 17});
            } else if (node instanceof Node.ShiftA a) { emitNormal(mv, a.spec(), new double[]{0.25, 0, 0.25}, null); scale4(mv); }
            else if (node instanceof Node.ShiftB a) { emitNormal(mv, a.spec(), new double[]{0.25, 0.25, 0}, new int[]{-3, -1, -1}); scale4(mv); }
            else if (node instanceof Node.Shift a) { emitNormal(mv, a.spec(), new double[]{0.25, 0.25, 0.25}, null); scale4(mv); }
            else if (node instanceof Node.NoiseAt a) {
                coordinateNode(mv, a.x(), 13, 23); coordinateNode(mv, a.y(), 15, 24); coordinateNode(mv, a.z(), 17, 25);
                normalMetadata(mv, a.spec()); for (int slot : new int[]{13, 15, 17}) mv.visitVarInsn(LLOAD, slot);
                for (int slot : new int[]{23, 24, 25}) mv.visitVarInsn(FLOAD, slot); mv.visitVarInsn(ALOAD, 9); invoke(mv, CertifiedNoiseKernel.class, "normal");
            } else if (node instanceof Node.Blended a) {
                mv.visitVarInsn(ALOAD, 3); mv.visitVarInsn(ALOAD, 5); integer(mv, certified.blendedBase + a.spec() * GpuCertifiedTables.BLENDED);
                for (int axis = 0; axis < 3; axis++) mv.visitVarInsn(ILOAD, axis); mv.visitVarInsn(ALOAD, 9); invoke(mv, CertifiedNoiseKernel.class, "blended");
            } else if (node instanceof Node.Weird a) {
                if (a.spec() < 0) mv.visitInsn(LCONST_0);
                else {
                    callNode(mv, a.input()); mv.visitVarInsn(LSTORE, 13); normalMetadata(mv, a.spec());
                    for (int axis = 0; axis < 3; axis++) mv.visitVarInsn(ILOAD, axis); mv.visitVarInsn(LLOAD, 13); integer(mv, a.type1() ? 1 : 0); mv.visitVarInsn(ALOAD, 9);
                    invoke(mv, CertifiedNoiseKernel.class, "weird");
                }
            } else if (node instanceof Node.Marker a) {
                if (a.type() == Node.MarkerType.FLAT_CACHE) {
                    mv.visitVarInsn(ALOAD, 8); integer(mv, plan.flatIndex(a)); layout(mv, 3); mv.visitInsn(IMUL);
                    mv.visitVarInsn(ILOAD, 0); integer(mv, 2); mv.visitInsn(ISHR); layout(mv, 0); mv.visitInsn(ISUB); layout(mv, 2); mv.visitInsn(IMUL); mv.visitInsn(IADD);
                    mv.visitVarInsn(ILOAD, 2); integer(mv, 2); mv.visitInsn(ISHR); layout(mv, 1); mv.visitInsn(ISUB); mv.visitInsn(IADD); mv.visitInsn(DALOAD); invoke(mv, CertifiedMathKernel.class, "rounded");
                } else if (a.type() == Node.MarkerType.INTERPOLATED && blockPlan != null) {
                    mv.visitVarInsn(ALOAD, 11); mv.visitVarInsn(ALOAD, 12); mv.visitVarInsn(ALOAD, 9); integer(mv, blockPlan.interpolationIndex(a));
                    for (int axis = 0; axis < 3; axis++) { mv.visitVarInsn(ILOAD, axis); integer(mv, axis == 1 ? plan.cellHeight() : plan.cellWidth()); mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "floorMod", "(II)I", false); mv.visitInsn(I2F); integer(mv, axis == 1 ? plan.cellHeight() : plan.cellWidth()); mv.visitInsn(I2F); mv.visitInsn(FDIV); }
                    integer(mv, vein ? 1 : 0); invoke(mv, CertifiedBlockKernel.class, "interpolate");
                } else callNode(mv, a.child());
            } else if (node instanceof Node.Beardifier) {
                if (blockPlan != null) { mv.visitVarInsn(ALOAD, 9); integer(mv, 16); mv.visitInsn(ICONST_1); mv.visitInsn(IASTORE); }
                pairRead(mv, beardBase());
            }
            else if (node instanceof Node.BlendDensity a) callNode(mv, a.input());
            else if (node instanceof Node.BlendAlpha) mv.visitLdcInsn(constant(1));
            else if (node instanceof Node.BlendOffset) mv.visitInsn(LCONST_0);
            else if (node instanceof Node.RoundFloat a) { callNode(mv, a.value()); invoke(mv, CertifiedDfcKernel.class, "roundFloat"); }
            else if (node instanceof Node.IntToDouble a) { callInt(mv, a.value()); invoke(mv, CertifiedDfcKernel.class, "integer"); }
            else if (node instanceof Node.Select a) {
                Label yes = new Label(), done = new Label(); condition(mv, a.cond(), yes);
                callNode(mv, a.whenFall()); mv.visitVarInsn(LSTORE, 19); mv.visitJumpInsn(GOTO, done);
                mv.visitLabel(yes); callNode(mv, a.whenJump()); mv.visitVarInsn(LSTORE, 19); mv.visitLabel(done); mv.visitVarInsn(LLOAD, 19);
            } else if (node instanceof Node.StaticCall a) emitCall(mv, a);
            else if (node instanceof Node.Spline a) {
                for (var coordinate : eagerCoordinates(a.spline())) {
                    callNode(mv, coordinate); mv.visitVarInsn(LSTORE, 13); pairStore(mv, coordinateBase() + 2 * coordinates.get(coordinate), 13);
                }
                callSpline(mv, a.spline(), 0);
            } else throw new IllegalArgumentException("Uncertified node " + node);
            mv.visitVarInsn(LSTORE, 19);
            if (id != null) { pairStore(mv, id * 2, 19); mv.visitVarInsn(ALOAD, 7); integer(mv, id); mv.visitInsn(ICONST_1); mv.visitInsn(BASTORE); }
            mv.visitVarInsn(LLOAD, 19); mv.visitInsn(LRETURN); mv.visitLabel(end); locals(mv, DESC, start, end);
            for (int slot : new int[]{13, 15, 17, 19, 37}) mv.visitLocalVariable("v" + slot, "J", null, start, end, slot);
            if (node instanceof Node.StaticCall c && GpuExternTables.index(c) >= 0)
                for (int slot : new int[]{27, 29, 31}) mv.visitLocalVariable("coordinate" + slot, "D", null, start, end, slot);
            for (int slot : new int[]{21}) mv.visitLocalVariable("i" + slot, "I", null, start, end, slot);
            for (int slot : new int[]{23, 24, 25}) mv.visitLocalVariable("e" + slot, "F", null, start, end, slot);
            mv.visitMaxs(96, 42); mv.visitEnd();
        }

        /**
     * @param mv body
     * @param a lazy binary operation
     */
        void emitAp2(MethodVisitor mv, Node.Ap2 a) {
            if (a.type() == Node.Ap2Type.ADD || a.type() == Node.Ap2Type.MUL) {
                Node.Const k = a.a() instanceof Node.Const c ? c : a.b() instanceof Node.Const c ? c : null;
                if (k != null) { callNode(mv, a.a() == k ? a.b() : a.a()); folded(mv, k.value(), a.type() == Node.Ap2Type.MUL); return; }
            }
            callNode(mv, a.a()); mv.visitVarInsn(LSTORE, 13);
            Label compute = new Label(), done = new Label();
            if (a.type() != Node.Ap2Type.ADD) {
                mv.visitVarInsn(LLOAD, 13); invoke(mv, CertifiedMathKernel.class, "hi");
                mv.visitLdcInsn(a.type() == Node.Ap2Type.MUL ? 0.0f : a.type() == Node.Ap2Type.MIN ? ceil(a.b().min()) : floor(a.b().max()));
                mv.visitInsn(a.type() == Node.Ap2Type.MIN ? FCMPG : FCMPL); mv.visitJumpInsn(a.type() == Node.Ap2Type.MUL ? IFNE : a.type() == Node.Ap2Type.MIN ? IFGE : IFLE, compute);
                if (a.type() == Node.Ap2Type.MUL) {
                    double bound = Math.max(Math.abs(a.b().min()), Math.abs(a.b().max()));
                    mv.visitVarInsn(LLOAD, 13); mv.visitLdcInsn(bound < 0x1p100 ? ceil(bound) : 0.0f); integer(mv, bound < 0x1p100 ? 1 : 0); mv.visitVarInsn(ALOAD, 9); invoke(mv, CertifiedDfcKernel.class, "zeroProduct");
                } else mv.visitVarInsn(LLOAD, 13);
                mv.visitVarInsn(LSTORE, 19); mv.visitJumpInsn(GOTO, done); mv.visitLabel(compute);
            }
            callNode(mv, a.b()); mv.visitVarInsn(LSTORE, 15); mv.visitVarInsn(LLOAD, 13); mv.visitVarInsn(LLOAD, 15);
            if (a.type() == Node.Ap2Type.MIN || a.type() == Node.Ap2Type.MAX) { integer(mv, a.type() == Node.Ap2Type.MAX ? 1 : 0); invoke(mv, CertifiedDfcKernel.class, "minmax"); }
            else invoke(mv, CertifiedMathKernel.class, a.type() == Node.Ap2Type.ADD ? "add" : "multiply");
            mv.visitVarInsn(LSTORE, 19); mv.visitLabel(done); mv.visitVarInsn(LLOAD, 19);
        }

        /**
     * @param mv body
     * @param argument constant operand
     * @param mul whether to multiply
     */
        void folded(MethodVisitor mv, double argument, boolean mul) {
            mv.visitLdcInsn((float) argument); mv.visitLdcInsn(ceil(Math.abs(argument - (double) (float) argument))); integer(mv, mul ? 1 : 0); invoke(mv, CertifiedDfcKernel.class, "constant");
        }

        /**
     * @param mv body
     * @param choice lazy/hull branch
     */
        void emitRange(MethodVisitor mv, Node.RangeChoice choice) {
            callNode(mv, choice.input()); float low = ceil(choice.minInclusive()), high = ceil(choice.maxExclusive());
            mv.visitLdcInsn(low); mv.visitLdcInsn(high); mv.visitLdcInsn(ceil(Math.abs(choice.minInclusive() - low))); mv.visitLdcInsn(ceil(Math.abs(choice.maxExclusive() - high)));
            invoke(mv, CertifiedDfcKernel.class, "choice"); mv.visitVarInsn(ISTORE, 21);
            Label skipA = new Label(), skipB = new Label(), certain = new Label(), out = new Label(), done = new Label();
            mv.visitVarInsn(ILOAD, 21); mv.visitJumpInsn(IFEQ, skipA); callNode(mv, choice.inRange()); mv.visitVarInsn(LSTORE, 15); mv.visitLabel(skipA);
            mv.visitVarInsn(ILOAD, 21); mv.visitInsn(ICONST_1); mv.visitJumpInsn(IF_ICMPEQ, skipB); callNode(mv, choice.outRange()); mv.visitVarInsn(LSTORE, 17); mv.visitLabel(skipB);
            mv.visitVarInsn(ILOAD, 21); mv.visitInsn(ICONST_2); mv.visitInsn(IAND); mv.visitJumpInsn(IFEQ, certain);
            mv.visitVarInsn(LLOAD, 15); mv.visitVarInsn(LLOAD, 17); invoke(mv, CertifiedMathKernel.class, "hull"); mv.visitVarInsn(LSTORE, 19); mv.visitJumpInsn(GOTO, done);
            mv.visitLabel(certain); mv.visitVarInsn(ILOAD, 21); mv.visitJumpInsn(IFEQ, out); mv.visitVarInsn(LLOAD, 15); mv.visitVarInsn(LSTORE, 19); mv.visitJumpInsn(GOTO, done);
            mv.visitLabel(out); mv.visitVarInsn(LLOAD, 17); mv.visitVarInsn(LSTORE, 19); mv.visitLabel(done); mv.visitVarInsn(LLOAD, 19);
        }

        /**
     * @param mv body
     * @param spec noise spec index
     */
        void normalMetadata(MethodVisitor mv, int spec) {
            var s = noise.specs().get(spec); mv.visitVarInsn(ALOAD, 3); mv.visitVarInsn(ALOAD, 5); integer(mv, s.permutationOffset()); integer(mv, s.octaveOffset() / 6 * 9);
            integer(mv, s.firstCount()); integer(mv, s.octaveCount()); mv.visitLdcInsn((float) s.valueFactor());
        }

        /**
     * @param mv body
     * @param spec spec index
     * @param scales XYZ scales
     * @param shifts shift pair locals, or a negative axis selector for ShiftB
     */
        void emitNormal(MethodVisitor mv, int spec, double[] scales, int[] shifts) {
            normalMetadata(mv, spec);
            for (int axis = 0; axis < 3; axis++) {
                int source = shifts != null && shifts[0] == -3 ? (axis == 0 ? 2 : 0) : axis;
                mv.visitVarInsn(ILOAD, source); mv.visitLdcInsn(scales[axis]); invoke(mv, CertifiedMathKernel.class, "coordinate");
                if (shifts != null && shifts[0] >= 0) {
                    mv.visitVarInsn(LLOAD, shifts[axis]); invoke(mv, CertifiedMathKernel.class, "hi"); mv.visitInsn(FCONST_0); invoke(mv, CertifiedMathKernel.class, "pair"); invoke(mv, CertifiedMathKernel.class, "ffAdd");
                }
            }
            for (int axis = 0; axis < 3; axis++) {
                if (shifts != null && shifts[0] >= 0) { mv.visitVarInsn(LLOAD, shifts[axis]); invoke(mv, CertifiedMathKernel.class, "lo"); } else mv.visitInsn(FCONST_0);
            }
            mv.visitVarInsn(ALOAD, 9); invoke(mv, CertifiedNoiseKernel.class, "normal");
        }

        /**
     * @param mv body: packed noise on stack
     */
        void scale4(MethodVisitor mv) {
            mv.visitVarInsn(LSTORE, 19); mv.visitVarInsn(LLOAD, 19); invoke(mv, CertifiedMathKernel.class, "hi"); mv.visitLdcInsn(4.0f); mv.visitInsn(FMUL);
            mv.visitVarInsn(LLOAD, 19); invoke(mv, CertifiedMathKernel.class, "lo"); mv.visitLdcInsn(4.0f); mv.visitInsn(FMUL); invoke(mv, CertifiedMathKernel.class, "pair");
        }

        /**
     * @param mv body
     * @param node coordinate node
     * @param valueLocal split coordinate local
     * @param errorLocal input error local
     */
        void coordinateNode(MethodVisitor mv, Node node, int valueLocal, int errorLocal) {
            if (exactCoordinate(mv, node)) { mv.visitVarInsn(LSTORE, valueLocal); mv.visitInsn(FCONST_0); mv.visitVarInsn(FSTORE, errorLocal); return; }
            Node shift = node; Node exact = null;
            if (node instanceof Node.StaticCall s && s.owner().equals("$op") && s.name().equals("dadd") && isExactCoordinate((Node) s.args().getFirst())) { exact = (Node) s.args().getFirst(); shift = (Node) s.args().get(1); }
            callNode(mv, shift); mv.visitVarInsn(LSTORE, 37);
            if (exact != null) exactCoordinate(mv, exact);
            mv.visitVarInsn(LLOAD, 37); invoke(mv, CertifiedMathKernel.class, "hi"); mv.visitInsn(FCONST_0); invoke(mv, CertifiedMathKernel.class, "pair");
            if (exact != null) invoke(mv, CertifiedMathKernel.class, "ffAdd"); mv.visitVarInsn(LSTORE, valueLocal);
            mv.visitVarInsn(LLOAD, 37); invoke(mv, CertifiedMathKernel.class, "lo"); mv.visitVarInsn(FSTORE, errorLocal);
        }

        /**
     * @param node coordinate shape
     * @return whether legacy preserves it in float-float
     */
        boolean isExactCoordinate(Node node) {
            return node instanceof Node.IntToDouble || node instanceof Node.Const c && Double.doubleToRawLongBits(c.value()) == 0
                || node instanceof Node.StaticCall s && s.owner().equals("$op") && s.name().equals("dmul") && s.args().getFirst() instanceof Node.IntToDouble && s.args().get(1) instanceof Node.Const;
        }

        /**
         * Collects the integer dependencies read directly by noise coordinate emission, even when their double wrapper is hoisted.
         * @param node noise coordinate expression
         */
        void collectExactCoordinate(Node node) {
            if (node instanceof Node.IntToDouble i) collectInt(i.value());
            else if (node instanceof Node.StaticCall s && s.owner().equals("$op")) {
                if (s.name().equals("dmul") && isExactCoordinate(s)) collectInt(((Node.IntToDouble) s.args().getFirst()).value());
                else if (s.name().equals("dadd") && isExactCoordinate((Node) s.args().getFirst())) collectExactCoordinate((Node) s.args().getFirst());
            }
        }

        /**
     * @param mv body
     * @param node coordinate node
     * @return whether a split coordinate was emitted
     */
        boolean exactCoordinate(MethodVisitor mv, Node node) {
            if (node instanceof Node.Const c && Double.doubleToRawLongBits(c.value()) == 0) { mv.visitInsn(LCONST_0); return true; }
            if (node instanceof Node.IntToDouble i) { callInt(mv, i.value()); invoke(mv, CertifiedMathKernel.class, "ffInt"); return true; }
            if (isExactCoordinate(node) && node instanceof Node.StaticCall s) {
                callInt(mv, ((Node.IntToDouble) s.args().getFirst()).value()); mv.visitLdcInsn(((Node.Const) s.args().get(1)).value()); invoke(mv, CertifiedMathKernel.class, "coordinate"); return true;
            }
            return false;
        }

        /**
     * @param mv body
     * @param condition comparison
     * @param yes jump target for a true condition
     */
        void condition(MethodVisitor mv, Node.Cond condition, Label yes) {
            int opcode = switch (condition.op()) { case EQ -> IFEQ; case NE -> IFNE; case LT -> IFLT; case GE -> IFGE; case GT -> IFGT; case LE -> IFLE; };
            if (condition.kind() == Node.CmpKind.ICMP) { callInt(mv, condition.intA()); callInt(mv, condition.intB()); opcode += IF_ICMPEQ - IFEQ; }
            else {
                callNode(mv, condition.a()); mv.visitVarInsn(LSTORE, 13); callNode(mv, condition.b()); mv.visitVarInsn(LSTORE, 15);
                mv.visitVarInsn(LLOAD, 13); mv.visitVarInsn(LLOAD, 15); integer(mv, condition.kind() == Node.CmpKind.DCMPL ? -1 : 1); integer(mv, condition.a() == condition.b() ? 1 : 0); mv.visitVarInsn(ALOAD, 9); invoke(mv, CertifiedDfcKernel.class, "compare");
            }
            mv.visitJumpInsn(opcode, yes);
        }

        /**
     * @param owner class
     * @param node lifted integer expression
     */
        void emitInteger(ClassNode owner, INode node) {
            String desc = "(" + CONTEXT + ")I"; MethodVisitor mv = method(owner, intNames.get(node), desc, 0); Label start = new Label(), end = new Label(); mv.visitLabel(start);
            mv.visitInsn(LCONST_0); mv.visitVarInsn(LSTORE, 13); mv.visitInsn(LCONST_0); mv.visitVarInsn(LSTORE, 15);
            switch (node) {
                case INode.IntConst c -> integer(mv, c.value());
                case INode.IntCoord c -> mv.visitVarInsn(ILOAD, c.axis());
                case INode.IntNeg n -> { callInt(mv, n.a()); mv.visitInsn(INEG); }
                case INode.IntBin b -> {
                    callInt(mv, b.a()); callInt(mv, b.b()); mv.visitInsn(switch (b.op()) { case ADD -> IADD; case SUB -> ISUB; case MUL -> IMUL; case DIV -> IDIV; case REM -> IREM; case SHL -> ISHL; case SHR -> ISHR; case USHR -> IUSHR; case AND -> IAND; case OR -> IOR; case XOR -> IXOR; });
                }
                case INode.DoubleToInt c -> {
                    if (c.value() instanceof Node.StaticCall s && s.owner().equals("$op") && s.name().equals("dadd") && s.args().getFirst() instanceof Node.IntToDouble i) {
                        callInt(mv, i.value()); callNode(mv, (Node) s.args().get(1)); mv.visitVarInsn(ALOAD, 9); invoke(mv, CertifiedDfcKernel.class, "shiftedToInt");
                    } else { callNode(mv, c.value()); integer(mv, 0); mv.visitVarInsn(ALOAD, 9); invoke(mv, CertifiedDfcKernel.class, "toInt"); }
                }
                case INode.IntStaticCall c -> { callNode(mv, (Node) c.args().getFirst()); integer(mv, 1); mv.visitVarInsn(ALOAD, 9); invoke(mv, CertifiedDfcKernel.class, "toInt"); }
                case INode.SelectInt c -> {
                    Label yes = new Label(), done = new Label(); condition(mv, c.cond(), yes); callInt(mv, c.whenFall()); mv.visitVarInsn(ISTORE, 21); mv.visitJumpInsn(GOTO, done);
                    mv.visitLabel(yes); callInt(mv, c.whenJump()); mv.visitVarInsn(ISTORE, 21); mv.visitLabel(done); mv.visitVarInsn(ILOAD, 21);
                }
            }
            mv.visitInsn(IRETURN); mv.visitLabel(end); locals(mv, desc, start, end); mv.visitLocalVariable("a", "J", null, start, end, 13); mv.visitLocalVariable("b", "J", null, start, end, 15); mv.visitLocalVariable("choice", "I", null, start, end, 21); mv.visitMaxs(96, 42); mv.visitEnd();
        }

        /**
     * @param call source static call
     * @return canonical primitive key, rejecting unsupported certified calls
     */
        String checkCall(Node.StaticCall call) {
            String k = key(call.owner(), call.name(), call.desc());
            if (!Set.of("$op.dadd", "$op.dsub", "$op.dmul", "$op.ddiv", "java/lang/Math.abs(D)D", "java/lang/Math.min(DD)D", "java/lang/Math.max(DD)D", "java/lang/Math.floor(D)D", "java/lang/Math.ceil(D)D", "java/lang/Math.sqrt(D)D", "net/minecraft/util/Mth.clamp(DDD)D", "net/minecraft/util/Mth.clampedMap(DDDDD)D").contains(k)) throw new IllegalArgumentException("Uncertified static call " + k);
            return k;
        }

        /**
     * @param mv body
     * @param call source primitive call
     */
        void emitCall(MethodVisitor mv, Node.StaticCall call) {
            int extern = GpuExternTables.index(call);
            if (extern >= 0) { emitExtern(mv, call, externs.entry(extern)); return; }
            String k = checkCall(call);
            if (k.equals("net/minecraft/util/Mth.clampedMap(DDDDD)D") && call.args().getFirst() instanceof Node.IntToDouble i && call.args().subList(1, 5).stream().allMatch(n -> n instanceof Node.Const)) {
                callInt(mv, i.value()); mv.visitInsn(I2D); for (Object arg : call.args().subList(1, 5)) mv.visitLdcInsn(((Node.Const) arg).value()); invoke(mv, NoiseKernel.class, "clampedMap"); invoke(mv, CertifiedMathKernel.class, "rounded"); return;
            }
            for (Object arg : call.args()) callNode(mv, (Node) arg);
            switch (k) {
                case "$op.dadd", "$op.dsub", "$op.dmul" -> invoke(mv, CertifiedMathKernel.class, k.endsWith("dadd") ? "add" : k.endsWith("dsub") ? "subtract" : "multiply");
                case "$op.ddiv" -> { mv.visitVarInsn(ALOAD, 9); invoke(mv, CertifiedDfcKernel.class, "divide"); }
                case "java/lang/Math.abs(D)D" -> { integer(mv, 0); invoke(mv, CertifiedDfcKernel.class, "mapped"); }
                case "java/lang/Math.min(DD)D", "java/lang/Math.max(DD)D" -> { integer(mv, k.contains(".max") ? 1 : 0); invoke(mv, CertifiedDfcKernel.class, "minmax"); }
                case "java/lang/Math.floor(D)D", "java/lang/Math.ceil(D)D", "java/lang/Math.sqrt(D)D" -> { integer(mv, k.contains(".floor") ? 0 : k.contains(".ceil") ? 1 : 2); mv.visitVarInsn(ALOAD, 9); invoke(mv, CertifiedDfcKernel.class, "function"); }
                case "net/minecraft/util/Mth.clamp(DDD)D" -> { mv.visitVarInsn(ALOAD, 9); invoke(mv, CertifiedDfcKernel.class, "dynamicClamp"); }
                default -> throw new IllegalArgumentException("Unsupported certified clampedMap shape");
            }
        }

        /**
         * Calls an exact device sampler. Coordinate-only arithmetic remains FP64; other inputs
         * use their certified value and set the existing discontinuity mask when uncertain.
         * @param mv body
         * @param call sampler call
         * @param entry packed table offsets
         */
        void emitExtern(MethodVisitor mv, Node.StaticCall call, GpuExternTables.Entry entry) {
            for (int i = 1; i < 4; i++) {
                Node coordinate = (Node) call.args().get(i);
                if (!externCoordinate(mv, coordinate)) {
                    callNode(mv, coordinate);
                    mv.visitVarInsn(ALOAD, 9);
                    invoke(mv, ExternKernel.class, "certifiedCoordinate");
                }
                // Packed certified pairs occupy long slots 13/15/17; the frontend must see distinct double locals here.
                mv.visitVarInsn(DSTORE, 27 + (i - 1) * 2);
            }
            mv.visitVarInsn(ALOAD, 5); integer(mv, entry.kind()); integer(mv, entry.ints());
            integer(mv, entry.floats()); integer(mv, entry.vectors());
            mv.visitVarInsn(DLOAD, 27); mv.visitVarInsn(DLOAD, 29); mv.visitVarInsn(DLOAD, 31);
            invoke(mv, ExternKernel.class, "sample");
            invoke(mv, ExternKernel.class, "certifiedValue");
        }

        /** @param mv body
         * @param coordinate expression made only of coordinates and FP64 arithmetic
         * @return whether the exact legacy FP64 coordinate expression was emitted
         */
        boolean externCoordinate(MethodVisitor mv, Node coordinate) {
            if (!isExternCoordinate(coordinate)) return false;
            if (coordinate instanceof Node.Const c) mv.visitLdcInsn(c.value());
            else if (coordinate instanceof Node.IntToDouble n) { mv.visitVarInsn(ILOAD, ((INode.IntCoord) n.value()).axis()); mv.visitInsn(I2D); }
            else {
                var n = (Node.StaticCall) coordinate;
                externCoordinate(mv, (Node) n.args().getFirst()); externCoordinate(mv, (Node) n.args().get(1));
                mv.visitInsn(n.name().equals("dadd") ? DADD : n.name().equals("dsub") ? DSUB : DMUL);
            }
            return true;
        }

        /** @param node extern coordinate expression
         * @return whether legacy exactDouble can emit it using ordinary double arithmetic
         */
        boolean isExternCoordinate(Node node) {
            if (node instanceof Node.Const || node instanceof Node.IntToDouble n && n.value() instanceof INode.IntCoord) return true;
            return node instanceof Node.StaticCall n && n.owner().equals("$op")
                && Set.of("dadd", "dsub", "dmul").contains(n.name()) && n.args().size() == 2
                && n.args().getFirst() instanceof Node a && n.args().get(1) instanceof Node b
                && isExternCoordinate(a) && isExternCoordinate(b);
        }

        /**
     * @param mv body
     * @param index memo float offset: first component
     * @param slot pair local
     */
        void pairStore(MethodVisitor mv, int index, int slot) {
            for (int c = 0; c < 2; c++) { mv.visitVarInsn(ALOAD, 6); integer(mv, index + c); mv.visitVarInsn(LLOAD, slot); invoke(mv, CertifiedMathKernel.class, c == 0 ? "hi" : "lo"); mv.visitInsn(FASTORE); }
        }

        /**
     * @param mv body
     * @param index memo first float offset
     */
        void pairRead(MethodVisitor mv, int index) {
            for (int c = 0; c < 2; c++) { mv.visitVarInsn(ALOAD, 6); integer(mv, index + c); mv.visitInsn(FALOAD); } invoke(mv, CertifiedMathKernel.class, "pair");
        }

        /**
     * @param mv body
     * @param spline child spline
     * @param shift common-context local offset
     */
        void callSpline(MethodVisitor mv, Node.SplineSpec spline, int shift) {
            if (spline instanceof Node.SplineConst c) mv.visitLdcInsn(CertifiedMathKernel.pair(c.value(), 0));
            else { context(mv, shift); mv.visitMethodInsn(INVOKESTATIC, this.owner, "s" + splineIds.get((Node.SplineMulti) spline), DESC, false); }
        }

        /**
     * @param owner class
     * @param s registered spline whose endpoints call lower-depth spline helpers
     */
        void emitSegment(ClassNode owner, Node.SplineMulti s) {
            String desc = "(IF" + CONTEXT + ")L" + SEGMENT + ";";
            MethodVisitor mv = method(owner, "t" + splineIds.get(s), desc, 2); Label start = new Label(), end = new Label(); mv.visitLabel(start);
            Label fallback = new Label(); Label[] cases = new Label[s.values().size() + 1]; for (int i = 0; i < cases.length; i++) cases[i] = new Label();
            mv.visitVarInsn(ILOAD, 0); mv.visitTableSwitchInsn(-1, s.values().size() - 1, fallback, cases);
            for (int interval = -1; interval < s.values().size(); interval++) {
                mv.visitLabel(cases[interval + 1]); mv.visitVarInsn(FLOAD, 1);
                if (interval < 0 || interval == s.values().size() - 1) {
                    int i = interval < 0 ? 0 : interval;
                    mv.visitLdcInsn(s.locations()[i]); mv.visitLdcInsn(s.derivatives()[i]); callSpline(mv, s.values().get(i), 2); invoke(mv, CertifiedSplineKernel.class, "end");
                } else {
                    mv.visitLdcInsn(s.locations()[interval]); mv.visitLdcInsn(s.locations()[interval + 1]); mv.visitLdcInsn(s.derivatives()[interval]); mv.visitLdcInsn(s.derivatives()[interval + 1]);
                    callSpline(mv, s.values().get(interval), 2); callSpline(mv, s.values().get(interval + 1), 2); invoke(mv, CertifiedSplineKernel.class, "interval");
                }
                mv.visitInsn(ARETURN);
            }
            mv.visitLabel(fallback); mv.visitInsn(FCONST_0); mv.visitInsn(FCONST_0); mv.visitInsn(FCONST_0); mv.visitLdcInsn(0L); invoke(mv, CertifiedSplineKernel.class, "end"); mv.visitInsn(ARETURN);
            mv.visitLabel(end); locals(mv, desc, start, end); mv.visitMaxs(96, 42); mv.visitEnd();
        }

        /**
     * @param mv spline body
     * @param s spline
     * @param interval local interval index
     * @param coordinate local coordinate
     */
        void segmentCall(MethodVisitor mv, Node.SplineMulti s, int interval, int coordinate) {
            mv.visitVarInsn(ILOAD, interval); mv.visitVarInsn(FLOAD, coordinate); context(mv, 0);
            mv.visitMethodInsn(INVOKESTATIC, this.owner, "t" + splineIds.get(s), "(IF" + CONTEXT + ")L" + SEGMENT + ";", false);
        }

        /**
     * @param mv body
     * @param s spline
     * @param coordinate float local to search
     */
        void find(MethodVisitor mv, Node.SplineMulti s, int coordinate) {
            mv.visitVarInsn(ALOAD, 5); integer(mv, offsets.get(s)); integer(mv, s.values().size()); mv.visitVarInsn(FLOAD, coordinate); invoke(mv, CertifiedSplineKernel.class, "find");
        }

        /**
     * @param owner class
     * @param s spline with eager coordinate pair in private memo
     */
        void emitSpline(ClassNode owner, Node.SplineMulti s) {
            MethodVisitor mv = method(owner, "s" + splineIds.get(s), DESC, 0); Label start = new Label(), end = new Label(); mv.visitLabel(start);
            for (int slot : new int[]{13, 14, 17, 18, 19, 20, 21, 22, 27}) { mv.visitInsn(FCONST_0); mv.visitVarInsn(FSTORE, slot); }
            for (int slot : new int[]{16, 23, 24, 25}) { mv.visitInsn(ICONST_0); mv.visitVarInsn(ISTORE, slot); }
            int coordinate = coordinateBase() + coordinates.get(s.coordinate()) * 2;
            mv.visitVarInsn(ALOAD, 6); integer(mv, coordinate); mv.visitInsn(FALOAD); mv.visitVarInsn(FSTORE, 13);
            mv.visitVarInsn(ALOAD, 6); integer(mv, coordinate + 1); mv.visitInsn(FALOAD); mv.visitVarInsn(FSTORE, 14);
            Label exactInput = new Label(), inputReady = new Label(); mv.visitVarInsn(FLOAD, 14); mv.visitInsn(FCONST_0); mv.visitInsn(FCMPL); mv.visitJumpInsn(IFEQ, exactInput);
            mv.visitVarInsn(FLOAD, 14); mv.visitVarInsn(FLOAD, 13); invoke(mv, CertifiedMathKernel.class, "rnd"); mv.visitInsn(FADD); mv.visitVarInsn(FSTORE, 17); mv.visitJumpInsn(GOTO, inputReady);
            mv.visitLabel(exactInput); mv.visitInsn(FCONST_0); mv.visitVarInsn(FSTORE, 17); mv.visitLabel(inputReady);
            find(mv, s, 13); mv.visitVarInsn(ISTORE, 16); segmentCall(mv, s, 16, 13); mv.visitVarInsn(ASTORE, 15);
            String[] fields = {"slope", "rounding", "children", "value"};
            for (int i = 0; i < fields.length; i++) { mv.visitVarInsn(ALOAD, 15); mv.visitFieldInsn(GETFIELD, SEGMENT, fields[i], "F"); mv.visitVarInsn(FSTORE, 18 + i); }
            Label uncertain = new Label(), finish = new Label();
            mv.visitVarInsn(FLOAD, 17); mv.visitInsn(FCONST_0); mv.visitInsn(FCMPL); mv.visitJumpInsn(IFNE, uncertain);
            mv.visitVarInsn(FLOAD, 20); mv.visitInsn(FCONST_0); mv.visitInsn(FCMPL); mv.visitJumpInsn(IFNE, uncertain);
            mv.visitVarInsn(FLOAD, 21); mv.visitInsn(FCONST_0); invoke(mv, CertifiedMathKernel.class, "pair"); mv.visitInsn(LRETURN);
            mv.visitLabel(uncertain); mv.visitVarInsn(FLOAD, 17); mv.visitInsn(FCONST_0); mv.visitInsn(FCMPL); mv.visitJumpInsn(IFLE, finish);
            mv.visitVarInsn(FLOAD, 17); mv.visitLdcInsn(1.001f); mv.visitInsn(FMUL); mv.visitLdcInsn(0x1p-126f); mv.visitInsn(FADD); mv.visitVarInsn(FSTORE, 22);
            mv.visitVarInsn(FLOAD, 13); mv.visitVarInsn(FLOAD, 22); mv.visitInsn(FSUB); mv.visitVarInsn(FSTORE, 27); find(mv, s, 27); mv.visitVarInsn(ISTORE, 23);
            mv.visitVarInsn(FLOAD, 13); mv.visitVarInsn(FLOAD, 22); mv.visitInsn(FADD); mv.visitVarInsn(FSTORE, 27); find(mv, s, 27); mv.visitVarInsn(ISTORE, 24);
            mv.visitVarInsn(ILOAD, 23); mv.visitVarInsn(ISTORE, 25); Label loop = new Label(), next = new Label(); mv.visitLabel(loop);
            mv.visitVarInsn(ILOAD, 25); mv.visitVarInsn(ILOAD, 24); mv.visitJumpInsn(IF_ICMPGT, finish);
            mv.visitVarInsn(ILOAD, 25); mv.visitVarInsn(ILOAD, 16); mv.visitJumpInsn(IF_ICMPEQ, next);
            Label inside = new Label(), upper = new Label(), coordinateReady = new Label();
            mv.visitVarInsn(ILOAD, 25); mv.visitJumpInsn(IFGE, upper); mv.visitLdcInsn(s.locations()[0]); mv.visitVarInsn(FSTORE, 27); mv.visitJumpInsn(GOTO, coordinateReady);
            mv.visitLabel(upper); mv.visitVarInsn(ILOAD, 25); integer(mv, s.values().size() - 1); mv.visitJumpInsn(IF_ICMPNE, inside);
            mv.visitLdcInsn(s.locations()[s.values().size() - 1]); mv.visitVarInsn(FSTORE, 27); mv.visitJumpInsn(GOTO, coordinateReady);
            mv.visitLabel(inside); mv.visitVarInsn(FLOAD, 13); splineTableRead(mv, s, 25, 0); mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "max", "(FF)F", false);
            splineTableRead(mv, s, 25, 2); mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "min", "(FF)F", false); mv.visitVarInsn(FSTORE, 27);
            mv.visitLabel(coordinateReady); segmentCall(mv, s, 25, 27); mv.visitVarInsn(ASTORE, 26);
            for (int i = 0; i < 2; i++) { mv.visitVarInsn(FLOAD, 18 + i); mv.visitVarInsn(ALOAD, 26); mv.visitFieldInsn(GETFIELD, SEGMENT, fields[i], "F"); mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "max", "(FF)F", false); mv.visitVarInsn(FSTORE, 18 + i); }
            mv.visitLabel(next); mv.visitIincInsn(25, 1); mv.visitJumpInsn(GOTO, loop);
            mv.visitLabel(finish); mv.visitVarInsn(FLOAD, 21); mv.visitVarInsn(FLOAD, 18); mv.visitVarInsn(FLOAD, 17); mv.visitInsn(FMUL); mv.visitVarInsn(FLOAD, 20); mv.visitInsn(FADD); mv.visitLdcInsn(2.01f); mv.visitVarInsn(FLOAD, 19); mv.visitInsn(FMUL); mv.visitInsn(FADD); invoke(mv, CertifiedMathKernel.class, "pair"); mv.visitInsn(LRETURN);
            mv.visitLabel(end); locals(mv, DESC, start, end);
            for (int slot : new int[]{13, 14, 17, 18, 19, 20, 21, 22, 27}) mv.visitLocalVariable("f" + slot, "F", null, start, end, slot);
            for (int slot : new int[]{16, 23, 24, 25}) mv.visitLocalVariable("i" + slot, "I", null, start, end, slot);
            for (int slot : new int[]{15, 26}) mv.visitLocalVariable("s" + slot, "L" + SEGMENT + ";", null, start, end, slot);
            mv.visitMaxs(96, 42); mv.visitEnd();
        }

        /**
     * @param mv body
     * @param s spline
     * @param index knot-index local
     * @param delta extra float offset
     */
        void splineTableRead(MethodVisitor mv, Node.SplineMulti s, int index, int delta) {
            mv.visitVarInsn(ALOAD, 5); integer(mv, offsets.get(s) + delta); mv.visitVarInsn(ILOAD, index); mv.visitInsn(ICONST_2); mv.visitInsn(IMUL); mv.visitInsn(IADD); mv.visitInsn(FALOAD);
        }
    }

    /**
     * @param s spline tree
     * @return coordinates in legacy eager order
     */
    private static List<Node> eagerCoordinates(Node.SplineSpec s) { var result = new LinkedHashMap<Node, Boolean>(); eager(s, result); return List.copyOf(result.keySet()); }

    /**
     * @param s spline tree
     * @param result ordered distinct coordinates
     */
    private static void eager(Node.SplineSpec s, Map<Node, Boolean> result) { if (s instanceof Node.SplineMulti m) { result.put(m.coordinate(), true); for (var child : m.values()) eager(child, result); } }

    /**
     * @param owner source owner
     * @param name source name
     * @param desc signature
     * @return canonical call key
     */
    private static String key(String owner, String name, String desc) { return owner.equals("$op") ? "$op." + name : Names.mojangClass(owner) + '.' + Names.mojangMethod(name) + Names.mojangDesc(desc); }

    /**
     * @param value exact finite constant
     * @return packed float/error constant
     * @throws IllegalArgumentException for nonfinite constants
     */
    private static long constant(double value) { if (!Double.isFinite(value)) throw new IllegalArgumentException("Nonfinite certified constant"); return CertifiedMathKernel.pair((float) value, ceil(Math.abs(value - (double) (float) value))); }

    /**
     * @param value real bound
     * @return smallest float at least value
     */
    private static float ceil(double value) { float f = (float) value; return (double) f < value ? Math.nextUp(f) : f; }

    /**
     * @param value real bound
     * @return largest float at most value
     */
    private static float floor(double value) { float f = (float) value; return (double) f > value ? Math.nextDown(f) : f; }

    /**
     * @param mv body
     * @param index layout index
     */
    private static void layout(MethodVisitor mv, int index) { mv.visitVarInsn(ALOAD, 9); integer(mv, index); mv.visitInsn(IALOAD); }

    /**
     * @param mv body
     * @param offset common-context parameter shift
     */
    private static void context(MethodVisitor mv, int offset) { for (int i = 0; i < 13; i++) mv.visitVarInsn(i < 3 ? ILOAD : ALOAD, offset + i); }

    /**
     * @param mv body
     * @param value signed constant
     */
    private static void integer(MethodVisitor mv, int value) { mv.visitLdcInsn(value); }

    /**
     * @param mv body
     * @param type library class
     * @param name unique method name
     */
    private static void invoke(MethodVisitor mv, Class<?> type, String name) { mv.visitMethodInsn(INVOKESTATIC, Type.getInternalName(type), name, descriptor(type, name), false); }

    /**
     * @param type library class
     * @param name unique method name
     * @return JVM descriptor
     */
    public static String descriptor(Class<?> type, String name) { return Type.getMethodDescriptor(Arrays.stream(type.getDeclaredMethods()).filter(m -> m.getName().equals(name)).findFirst().orElseThrow()); }

    /**
     * @param owner class
     * @param name generated name
     * @param desc descriptor
     * @param offset context shift
     * @return started noinline method
     */
    private static MethodVisitor method(ClassNode owner, String name, String desc, int offset) {
        MethodVisitor mv = owner.visitMethod(ACC_PUBLIC | ACC_STATIC, name, desc, null, null);
        for (int p : new int[]{6, 7, 9}) mv.visitParameterAnnotation(p + offset, PRIVATE, false).visitEnd();
        var a = mv.visitAnnotation(DEVICE, false); a.visitEnum("inline", "Lcom/sixik/gpu/api/enums/InlinePolicy;", "NEVER"); a.visitEnd(); mv.visitCode(); return mv;
    }

    /**
     * @param mv body
     * @param desc signature
     * @param start scope start
     * @param end scope end
     */
    private static void locals(MethodVisitor mv, String desc, Label start, Label end) { int slot = 0, index = 0; for (Type t : Type.getArgumentTypes(desc)) { mv.visitLocalVariable("p" + index++, t.getDescriptor(), null, start, end, slot); slot += t.getSize(); } }
}
