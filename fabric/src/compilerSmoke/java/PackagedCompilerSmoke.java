import com.sixik.gpu.codegen.opencl.Target;
import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.frontend.asm.ClassSource;
import com.sixik.gpu.frontend.asm.Bindings;
import com.sixik.gpu.frontend.asm.Links;
import com.sixik.gpu.ir.Features;
import com.sixik.gpu.api.annotations.Kernel;
import com.sixik.gpu.api.annotations.DeviceFunction;
import com.sixik.gpu.api.annotations.Private;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.JavaToGpuCompiler;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.NoiseKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.BeardKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.RecheckKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.PackKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.TerrainKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.BlockKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.RngKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.APointKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.CertifiedMathKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.CertifiedNoiseKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.CertifiedSplineKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.CertifiedCornerKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.CertifiedBlockKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.ClimateKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.SurfaceBuildKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.SurfaceSectionKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.ExternKernel;
import java.util.List;
import java.util.Map;

/** Runs against a remapped platform jar and ASM 9.7 only, without Minecraft, LWJGL or a JavaToGpu native runtime. */
public class PackagedCompilerSmoke {
    /**
     * Compiles the packaged arithmetic device library and checks its expanded ABI.
     * @param args unused command-line arguments
     * @throws AssertionError if the packaged library or its ABI is incomplete
     */
    public static void main(String[] args) {
        var source = ClassSource.of(PackagedCompilerSmoke.class.getClassLoader());
        String externOwner = ExternKernel.class.getName().replace('.', '/');
        var externUnit = new AsmJit.Unit(source, Map.of(), List.of(AsmJit.Entry.of(externOwner, "probe", "([F[D[DIIIII)V")));
        var externArtifact = JavaToGpuCompiler.compile(externUnit,
            new Target("opencl", "smoke", "gpu", Features.FP64 | Features.EXACT_DIVIDE_SQRT, 0, 1));
        if (externArtifact.kernel("probe").params().size() != 11) throw new AssertionError("Missing packaged cellular sampler ABI");
        String owner = "dev/denismasterherobrine/generatoraccelerator2/gpu/kernel/ArithmeticKernel";
        var unit = new AsmJit.Unit(source, Map.of(), List.of(AsmJit.Entry.of(owner, "arithmetic", "([F[D[F[DI)V")));
        var artifact = JavaToGpuCompiler.compile(unit, new Target("opencl", "smoke", "gpu", Features.FP64, 0, 1));
        if (artifact.kernel("arithmetic").params().size() != 9 || artifact.moduleId().length() != 64) {
            throw new AssertionError("Missing packaged kernel ABI");
        }
        String probeOwner = PackagedCompilerSmoke.class.getName().replace('.', '/');
        var noiseUnit = new AsmJit.Unit(source, Map.of(), List.of(AsmJit.Entry.of(probeOwner, "noise", "([B[D[F)V")));
        var noiseArtifact = JavaToGpuCompiler.compile(noiseUnit,
            new Target("opencl", "smoke", "gpu", Features.FP64 | Features.EXACT_DIVIDE_SQRT, 0, 1));
        if (noiseArtifact.kernel("noise").params().size() != 6) {
            throw new AssertionError("Missing packaged noise-library ABI");
        }
        var structureUnit = new AsmJit.Unit(source, Map.of(), List.of(AsmJit.Entry.of(probeOwner, "structure", "([I[I[I[F[I[D)V")));
        var structureArtifact = JavaToGpuCompiler.compile(structureUnit,
            new Target("opencl", "smoke", "gpu", Features.FP64 | Features.EXACT_DIVIDE_SQRT, 0, 1));
        if (structureArtifact.kernel("structure").params().size() != 12) {
            throw new AssertionError("Missing packaged structure-library ABI");
        }
        String recheckOwner = RecheckKernel.class.getName().replace('.', '/');
        var recheckUnit = new AsmJit.Unit(source, Map.of(), List.of(AsmJit.Entry.of(recheckOwner, "zero", "([I[I[I)V"),
            AsmJit.Entry.of(recheckOwner, "mark", "([I[I[I[IIIII)V")));
        var recheckArtifact = JavaToGpuCompiler.compile(recheckUnit, new Target("opencl", "smoke", "gpu", 0, 0, 1));
        if (recheckArtifact.kernel("mark").params().size() != 12 || recheckArtifact.kernel("zero").params().size() != 6) {
            throw new AssertionError("Missing packaged certified-bookkeeping ABI");
        }
        String packOwner = PackKernel.class.getName().replace('.', '/');
        var packUnit = new AsmJit.Unit(source, Map.of(), List.of(AsmJit.Entry.of(packOwner, "pack", "([B[J[I[JIII)V"),
            AsmJit.Entry.of(packOwner, "heights", "([B[IIIIII)V")));
        var packArtifact = JavaToGpuCompiler.compile(packUnit, new Target("opencl", "smoke", "gpu", 0, 0, 1));
        if (packArtifact.kernel("pack").reqdWorkGroup()[0] != 256 || packArtifact.kernel("pack").localMemoryBytes() != 4292
            || packArtifact.kernel("pack").params().size() != 11 || packArtifact.kernel("heights").params().size() != 9) {
            throw new AssertionError("Missing packaged packing ABI/resources");
        }
        String terrainOwner = TerrainKernel.class.getName().replace('.', '/');
        var terrainUnit = new AsmJit.Unit(source, Map.of(), List.of(AsmJit.Entry.of(terrainOwner, "levels", "([I[III)V"),
            AsmJit.Entry.of(terrainOwner, "flags", "([I[III)V"), AsmJit.Entry.of(terrainOwner, "terrain", "([I[I[I[I[B[IIIIIIIIIIII)V")));
        var terrainArtifact = JavaToGpuCompiler.compile(terrainUnit, new Target("opencl", "smoke", "gpu", 0, 0, 1));
        if (terrainArtifact.kernel("levels").params().size() != 6 || terrainArtifact.kernel("flags").params().size() != 6
            || terrainArtifact.kernel("terrain").params().size() != 23 || terrainArtifact.kernel("terrain").localMemoryBytes() != 0) {
            throw new AssertionError("Missing packaged aquifer-metadata ABI");
        }
        var blockUnit = new AsmJit.Unit(source, Map.of(), List.of(AsmJit.Entry.of(probeOwner, "blockMath", "([D[J[D)V")));
        var blockArtifact = JavaToGpuCompiler.compile(blockUnit, new Target("opencl", "smoke", "gpu", Features.FP64, 0, 1));
        if (blockArtifact.kernel("blockMath").params().size() != 6) throw new AssertionError("Missing packaged block interpolation/RNG ABI");
        String blockOwner = BlockKernel.class.getName().replace('.', '/');
        String blockDescriptor = org.objectweb.asm.Type.getMethodDescriptor(java.util.Arrays.stream(BlockKernel.class.getDeclaredMethods())
            .filter(method -> method.getName().equals("block")).findFirst().orElseThrow());
        String callback = "(IIII[B[D[F[D[B[D[I[D)D";
        Bindings blockBindings = Bindings.none();
        Map<String, Integer> blockSettings = Map.ofEntries(Map.entry("MEMOS", 1), Map.entry("RESERVED", 0), Map.entry("CW", 4), Map.entry("CH", 8),
            Map.entry("MIN_Y", -64), Map.entry("HEIGHT", 384), Map.entry("ROOTS", 1), Map.entry("HOISTS", 0), Map.entry("CELLS", 315),
            Map.entry("MIN_GRID_Y", -7), Map.entry("PER_CHUNK", 1), Map.entry("BEARD", 1), Map.entry("AQUIFERS", 1), Map.entry("VEINS", 1),
            Map.entry("FLUID_LAVA", 0), Map.entry("LIQUIDS", 1), Map.entry("WRITE_DENSITY", 0));
        for (var setting : blockSettings.entrySet()) blockBindings = blockBindings.constant(blockOwner, setting.getKey(), setting.getValue());
        blockBindings = blockBindings.table(blockOwner, "CANONICAL", new int[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9})
            .table(blockOwner, "PICKER", new int[]{Integer.MIN_VALUE, -54, 3, -54, 63, 2});
        for (int sparse = 0; sparse < 2; sparse++) {
            var fullBlockUnit = new AsmJit.Unit(source, Map.of(), List.of(AsmJit.Entry.of(blockOwner, "block", blockDescriptor)),
                blockBindings.constant(blockOwner, "RECHECK", sparse), Links.none().redirect(blockOwner, "value", callback, probeOwner, "blockValue", callback));
            var fullBlock = JavaToGpuCompiler.compile(fullBlockUnit,
                new Target("opencl", "smoke", "gpu", Features.FP64 | Features.EXACT_DIVIDE_SQRT, 0, 1));
            if (fullBlock.kernel("block").params().size() != 49 || fullBlock.kernel("block").localMemoryBytes() != 0) {
                throw new AssertionError("Missing packaged full/sparse block ABI");
            }
        }
        String pointOwner = APointKernel.class.getName().replace('.', '/');
        Bindings pointBindings = Bindings.none();
        Map<String, Integer> pointSettings = Map.ofEntries(Map.entry("MEMOS", 2), Map.entry("CAPTURE", 1), Map.entry("MIN_Y", -64),
            Map.entry("HEIGHT", 384), Map.entry("CH", 8), Map.entry("MIN_GRID_Y", -7), Map.entry("CELLS_Y", 35),
            Map.entry("CELLS", 315), Map.entry("PER_CHUNK", 1), Map.entry("FLOODED", 1), Map.entry("FLUID_LAVA", 0));
        for (var setting : pointSettings.entrySet()) pointBindings = pointBindings.constant(pointOwner, setting.getKey(), setting.getValue());
        pointBindings = pointBindings.table(pointOwner, "KEEP", new int[]{1, 0}).table(pointOwner, "PICKER", new int[]{Integer.MIN_VALUE, -54, 3, -54, 63, 2})
            .table(pointOwner, "OX", new int[]{0, -2, -1, 0, 1, -3, -2, -1, 1, -2, -1, 0, 1})
            .table(pointOwner, "OZ", new int[]{0, -1, -1, -1, -1, 0, 0, 0, 0, 1, 1, 1, 1});
        var pointEntries = java.util.Arrays.stream(APointKernel.class.getDeclaredMethods())
            .filter(method -> List.of("surface", "surfaceIn", "status").contains(method.getName()))
            .map(method -> AsmJit.Entry.of(pointOwner, method.getName(), org.objectweb.asm.Type.getMethodDescriptor(method))).toList();
        var pointUnit = new AsmJit.Unit(source, Map.of(), pointEntries, pointBindings,
            Links.none().redirect(pointOwner, "value", callback, probeOwner, "blockValue", callback));
        var pointArtifact = JavaToGpuCompiler.compile(pointUnit,
            new Target("opencl", "smoke", "gpu", Features.FP64 | Features.EXACT_DIVIDE_SQRT, 0, 1));
        if (pointArtifact.kernel("surface").params().size() != 18 || pointArtifact.kernel("surfaceIn").params().size() != 18
            || pointArtifact.kernel("status").params().size() != 29) throw new AssertionError("Missing packaged point surface/status ABI");
        var certifiedProbe = new AsmJit.Unit(source, Map.of(), List.of(AsmJit.Entry.of(probeOwner, "certifiedMath", "([B[F[J)V")));
        JavaToGpuCompiler.compile(certifiedProbe, new Target("opencl", "smoke", "gpu", Features.FP64, 0, 1));
        String certifiedOwner = CertifiedCornerKernel.class.getName().replace('.', '/');
        String certifiedDesc = org.objectweb.asm.Type.getMethodDescriptor(java.util.Arrays.stream(CertifiedCornerKernel.class.getDeclaredMethods())
            .filter(method -> method.getName().equals("corner")).findFirst().orElseThrow());
        String certifiedCallback = "(IIII[B[D[F[F[B[D[I[D[F[F)J";
        Map<String, Integer> certifiedSettings = Map.ofEntries(Map.entry("MEMOS", 4), Map.entry("FLAGS", 1), Map.entry("BEARD_BASE", 0),
            Map.entry("RESULTS", 2), Map.entry("ROOTS", 1), Map.entry("HOISTS", 1), Map.entry("CW", 4), Map.entry("CH", 8),
            Map.entry("MIN_Y", -64), Map.entry("BEARD", 1));
        for (int listed = 0; listed < 2; listed++) {
            Bindings settings = Bindings.none();
            for (var setting : certifiedSettings.entrySet()) settings = settings.constant(certifiedOwner, setting.getKey(), setting.getValue());
            settings = settings.constant(certifiedOwner, "PER_CHUNK", listed);
            var unit32 = new AsmJit.Unit(source, Map.of(), List.of(AsmJit.Entry.of(certifiedOwner, "corner", certifiedDesc)), settings,
                Links.none().redirect(certifiedOwner, "value", certifiedCallback, probeOwner, "certifiedValue", certifiedCallback));
            var artifact32 = JavaToGpuCompiler.compile(unit32, new Target("opencl", "smoke", "gpu", Features.FP64, 0, 1));
            if (artifact32.kernel("corner").params().size() != 37) throw new AssertionError("Missing packaged certified corner ABI");
        }
        String block32Owner = CertifiedBlockKernel.class.getName().replace('.', '/');
        String block32Desc = org.objectweb.asm.Type.getMethodDescriptor(java.util.Arrays.stream(CertifiedBlockKernel.class.getDeclaredMethods())
            .filter(method -> method.getName().equals("block")).findFirst().orElseThrow());
        Map<String, Integer> block32Settings = Map.ofEntries(Map.entry("MEMOS", 8), Map.entry("FLAGS", 1), Map.entry("BEARD_BASE", 0),
            Map.entry("CW", 4), Map.entry("CH", 8), Map.entry("MIN_Y", -64), Map.entry("HEIGHT", 384), Map.entry("ROOTS", 1), Map.entry("HOISTS", 1),
            Map.entry("CELLS", 324), Map.entry("MIN_GRID_Y", -7), Map.entry("BEARD", 1), Map.entry("AQUIFERS", 1), Map.entry("VEINS", 1),
            Map.entry("FLUID_LAVA", 0), Map.entry("LIQUIDS", 1), Map.entry("WRITE_DENSITY", 1), Map.entry("PERTURB", 0));
        for (int listed = 0; listed < 2; listed++) {
            Bindings settings = Bindings.none(); for (var setting : block32Settings.entrySet()) settings = settings.constant(block32Owner, setting.getKey(), setting.getValue());
            settings = settings.constant(block32Owner, "PER_CHUNK", listed).table(block32Owner, "CANONICAL", new int[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15})
                .constant(blockOwner, "FLUID_LAVA", 0).table(blockOwner, "PICKER", new int[]{Integer.MIN_VALUE, -54, 3, -54, 63, 2});
            var unit32 = new AsmJit.Unit(source, Map.of(), List.of(AsmJit.Entry.of(block32Owner, "block", block32Desc)), settings,
                Links.none().redirect(block32Owner, "value", certifiedCallback, probeOwner, "certifiedValue", certifiedCallback));
            var artifact32 = JavaToGpuCompiler.compile(unit32, new Target("opencl", "smoke", "gpu", Features.FP64, 0, 1));
            if (artifact32.kernel("block").params().size() != 55 || artifact32.kernel("block").localMemoryBytes() != 0) throw new AssertionError("Missing packaged certified block ABI");
        }
        String climateOwner = ClimateKernel.class.getName().replace('.', '/');
        for (int options = 0; options < 2; options++) {
            var settings = Bindings.none().constant(climateOwner, "MEMOS", 4).constant(climateOwner, "MIN_Y", -64).constant(climateOwner, "QUARTS_Y", 96)
                .constant(climateOwner, "QUART_PARAMETERS", 1).constant(climateOwner, "REGIONS", options).constant(climateOwner, "TARGETS", options)
                .constant(climateOwner, "HAND", options).table(climateOwner, "COLUMNS", new int[]{1, 1, 1, 1, 0, 1});
            var entries = List.of("climate", "biome").stream().map(name -> AsmJit.Entry.of(climateOwner, name,
                org.objectweb.asm.Type.getMethodDescriptor(java.util.Arrays.stream(ClimateKernel.class.getDeclaredMethods()).filter(method -> method.getName().equals(name)).findFirst().orElseThrow()))).toList();
            var climateUnit = new AsmJit.Unit(source, Map.of(), entries, settings, Links.none().redirect(climateOwner, "value", callback, probeOwner, "blockValue", callback));
            var compiled = JavaToGpuCompiler.compile(climateUnit, new Target("opencl", "smoke", "gpu", Features.FP64, 0, 1));
            if (compiled.kernel("climate").params().size() != 20 || compiled.kernel("biome").params().size() != 48
                || compiled.kernel("biome").localMemoryBytes() != 0) throw new AssertionError("Missing packaged climate/biome ABI");
        }
        String surfaceOwner = SurfaceBuildKernel.class.getName().replace('.', '/');
        String sectionOwner = SurfaceSectionKernel.class.getName().replace('.', '/');
        String surfaceCallback = "([B[D[I[D[I[B[C[I[C[I[D[I)I";
        var surfaceUnit = new AsmJit.Unit(source, Map.of(), List.of(
            AsmJit.Entry.of(surfaceOwner, "build", "([B[D[I[D[I[B[C[I[C[I[I[D[II)V"),
            AsmJit.Entry.of(sectionOwner, "unpack", "([J[I[C[CII)V"),
            AsmJit.Entry.of(sectionOwner, "pack", "([C[C[I[B[J[I[JII)V"),
            AsmJit.Entry.of(sectionOwner, "heights", "([C[B[IIII)V"),
            AsmJit.Entry.of(surfaceOwner, "noise", "([B[D[I[D[I[I[C[I[I[DI)V")),
            Bindings.none().constant(surfaceOwner, "SLOTS", 3),
            Links.none().redirect(surfaceOwner, "apply", surfaceCallback, probeOwner, "surfaceValue", surfaceCallback));
        var surfaceArtifact = JavaToGpuCompiler.compile(surfaceUnit, new Target("opencl", "smoke", "gpu", Features.FP64, 0, 1));
        if (surfaceArtifact.kernel("build").params().size() != 27 || surfaceArtifact.kernel("pack").params().size() != 16
            || surfaceArtifact.kernel("pack").reqdWorkGroup()[0] != 256) throw new AssertionError("Missing packaged surface ABI");
        System.out.println("Packaged compiler OK: all migrated stages including surface and cellular externs, opt=" + artifact.optimizationLevel());
    }

    /**
     * References the shipped helper class by resource, including the new packed-table offset and spline interval overloads.
     * @param permutations packed octave permutations
     * @param octaves packed six-double octave records
     * @param output single result, unused during this compilation-only smoke test
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void noise(byte[] permutations, double[] octaves, float[] output) {
        float value = (float) NoiseKernel.normal(permutations, 512, octaves, 6, 1, 2, 1.0, 1.25, -2.5, 3.75);
        value += (float) NoiseKernel.blended(permutations, octaves, 12, -123, -64, 17);
        output[0] = NoiseKernel.splineInterval(value, -0.5f, 0.75f, -0.25f, 1.0f, 0.0f, 0.5f);
    }

    /**
     * References the shipped structure helpers and their floating-point bit intrinsics without game dependencies.
     * @param pieces packed structure pieces
     * @param junctions packed junction coordinates
     * @param index listed-chunk metadata
     * @param kernel vanilla Gaussian floats
     * @param enhanced enhanced adaptation headers/kernel bits
     * @param output single result, unused in this compilation-only smoke test
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void structure(int[] pieces, int[] junctions, int[] index, float[] kernel, int[] enhanced, double[] output) {
        output[0] = BeardKernel.density(pieces, junctions, index, kernel, enhanced, 0, -16, 64, 17);
        output[1] = BeardKernel.overrides(pieces, index, enhanced, 0, -16, 64, 17);
    }

    /**
     * References both interpolation orders and the private-state RNG helpers from the shipped platform jar.
     * @param corners eight FP64 input corners
     * @param randoms primitive RNG output
     * @param output two interpolation values
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void blockMath(double[] corners, long[] randoms, double[] output) {
        output[0] = BlockKernel.interpolate(corners, 0, 4, 2, 0.25, 0.625, 0.75, 0);
        output[1] = BlockKernel.interpolate(corners, 0, 4, 2, 0.25, 0.625, 0.75, 1);
        long[] state = new long[2]; RngKernel.at(state, 1L, -1L, -30000000, -64, 30000000);
        randoms[0] = RngKernel.next(state); randoms[1] = Float.floatToRawIntBits(RngKernel.nextFloat(state));
    }

    /**
     * Supplies a smoke-only graph callback while compiling every shipped block decision helper.
     * @param root callback selector
     * @param x block X
     * @param y block Y
     * @param z block Z
     * @param permutation noise permutation table
     * @param octaves noise records
     * @param splines spline table
     * @param memo private memo values
     * @param valid private validity flags
     * @param flat flat input
     * @param layout private layout
     * @param corners corner input
     * @return simple coordinate-based value; the smoke test compiles but does not execute this method
     */
    @DeviceFunction
    public static double blockValue(int root, int x, int y, int z, byte[] permutation, double[] octaves, float[] splines,
                                    @Private double[] memo, @Private byte[] valid, double[] flat, @Private int[] layout, double[] corners) {
        return (double) root + (double) x + (double) y + (double) z;
    }

    /** @param root callback selector @param x X @param y Y @param z Z @param permutation bytes @param octaves double records @param records float records @param memo private floats @param valid private flags @param flat flat planes @param layout private state @param hoist hoist values @param corners corner values @param errors corner errors @return certified coordinate conversion for packaging verification */
    @DeviceFunction
    public static long certifiedValue(int root, int x, int y, int z, byte[] permutation, double[] octaves, float[] records,
                                      @Private float[] memo, @Private byte[] valid, double[] flat, @Private int[] layout, double[] hoist, float[] corners, float[] errors) {
        return CertifiedMathKernel.rounded((double) (root + x + y + z));
    }

    /** @param perm permutations @param oct octave data @param cfg layout @param factors noise factors @param sp surface table @param kind state kinds @param blocks ids @param tops heights @param win biomes @param ctx private context @param noise the batch's column samples @param seen seen-slot marks @return smoke-only rule reaching the full surface library */
    @DeviceFunction
    public static int surfaceValue(byte[] perm, double[] oct, int[] cfg, double[] factors, int[] sp, byte[] kind, char[] blocks,
                                    int[] tops, char[] win, @Private int[] ctx, double[] noise, int[] seen) {
        if (SurfaceBuildKernel.test(perm, oct, cfg, factors, sp, kind, blocks, tops, win, ctx, noise, seen, 10, 0, 0, 0, 0, 0, 1)) {
            return SurfaceBuildKernel.band(perm, oct, cfg, factors, sp, kind, blocks, tops, win, ctx, noise, seen, 0, 0, 0, 0);
        }
        return -1;
    }

    /** @param permutations noise bytes @param records noise/spline floats @param output packed values; compilation-only probe */
    @Kernel
    public static void certifiedMath(byte[] permutations, float[] records, long[] output) {
        int[] state = new int[12];
        long coordinate = CertifiedMathKernel.ffInt(-29999999);
        output[0] = CertifiedNoiseKernel.normal(permutations, records, 0, 0, 2, 4, 1.25f, coordinate, coordinate, coordinate, 0, 0, 0, state);
        output[1] = CertifiedNoiseKernel.blended(permutations, records, 36, -29999999, -64, 29999999, state);
        var segment = CertifiedSplineKernel.interval(0.25f, -0.5f, 0.75f, 0, 0.5f, output[0], output[1]);
        output[2] = CertifiedMathKernel.pair(segment.value, segment.rounding + segment.children);
    }
}
