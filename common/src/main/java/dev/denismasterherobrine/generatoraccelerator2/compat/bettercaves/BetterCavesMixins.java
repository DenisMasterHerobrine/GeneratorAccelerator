package dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.compat.CodeShape;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;

/**
 * YUNG's Better Caves mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin reads
 * it.
 */
public final class BetterCavesMixins {
    private static final Logger LOGGER = Ga2Log.get("Compat");

    private BetterCavesMixins() {}

    public static final String MOD_ID = "bettercaves";
    /**
     * The aquifer's {@code computeSubstance}. At its return the mod replaces every block below its "liquid altitude" that the
     * aquifer did not leave solid with the column's liquid block of its liquid regions (water, lava, or none, which makes the
     * block solid), as the original Better Caves flooded its caves. The regions are the mod's own per-chunk data, which it
     * makes from the chunk position alone. GA2's aquifer fast path, its whole-cell air test, the carvers' aquifer of a GPU
     * chunk and the GPU's block kernels apply the same step to their answers ({@code aquifer.LiquidRegions}).
     */
    public static final String AQUIFER = "com.yungnickyoung.minecraft.bettercaves.mixin.aquiferfix.AquiferMixin";

    /**
     * The start of {@code ChunkStatusTasks.generateCarvers}. The mod leaves the level in a thread local, and its carver carves only when
     * it finds the level there. GA2 takes that note to the worker that carves ({@code LevelNote}).
     */
    public static final String CARVER_STEP = "com.yungnickyoung.minecraft.bettercaves.mixin.ChunkStatusTasksMixin";

    /** GA2's mixin on its own GPU aquifer. Applies only with {@link #asksTheAquifer}. */
    public static final String GPU_AQUIFER_MIXIN = "dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves.mixin.GpuAquiferMixin";
    private static final String PROVIDER = "com/yungnickyoung/minecraft/bettercaves/duck/ILiquidRegionsProvider";
    private static final String REGIONS = "com/yungnickyoung/minecraft/bettercaves/worldgen/liquidregion/LiquidRegions";
    private static final String GETTER = "bettercaves$getLiquidRegions";

    private static final String MOD = "com.yungnickyoung.minecraft.bettercaves.";
    public static final String CONSTANTS = MOD + "BCConstants";
    public static final String CONFIG = MOD + "worldgen.BetterCavesWorldCarverConfig";
    public static final String CAVE_LAYER = MOD + "worldgen.layer.CaveLayer";
    public static final String CAVERN_LAYER = MOD + "worldgen.layer.CavernLayer";
    public static final String ABSTRACT_CARVER = MOD + "worldgen.carver.AbstractCarver";
    public static final String CAVE_CARVER = MOD + "worldgen.carver.CaveCarver";
    public static final String CAVERN_CARVER = MOD + "worldgen.carver.CavernCarver";
    public static final String NOISE_RANGE = MOD + "worldgen.carver.CarverNoiseRange";
    public static final String NOISE_GEN = MOD + "noise.NoiseGen";
    public static final String NOISE_LIBRARY = "com.yungnickyoung.minecraft.yungsapi.noise.INoiseLibrary";
    public static final String FAST_NOISE = "com.yungnickyoung.minecraft.yungsapi.noise.FastNoise";

    private static final String CARVING = "dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves.mixin.";
    /** GA2's carving and the mixin that inspects what it stands in for. Applied only with {@link #carvingKnown}. */
    public static final Set<String> CARVING_MIXINS = Set.of(CARVING + "CaveLayersMixin", CARVING + "CaveCarversInspectMixin");
    /** The mod's side of a comparison of both carvings. */
    public static final String CARVE_NOTES_MIXIN = CARVING + "CarveBlockNotesMixin";

    /**
     * A method whose work GA2 does, with the fingerprints ({@link CodeShape}) of its code.
     *
     * @param desc the descriptor, or null for the only method of that name
     */
    private record Known(String owner, String method, String desc, Set<String> fingerprints) {}

    /**
     * The carving loops of Better Caves 1.21.1-3.1.4 to 3.1.7 (both loaders), which {@link CaveCarving} and {@link ColumnCarver} do. 3.1.4
     * differs in the debug view only, which keeps the mod's own code.
     */
    private static final List<Known> CARVING_CODE = List.of(
        new Known(CAVE_LAYER, "carveChunk", null, Set.of("b7c406f9f08d511c", "27563ca2fb8902c4")),
        new Known(CAVERN_LAYER, "carveChunk", null, Set.of("6bf543ef695ba57a")),
        new Known(CAVE_CARVER, "carveColumn", null, Set.of("722e28d5ecf9f507")),
        new Known(CAVE_CARVER, "preprocessCaveNoiseCol", null, Set.of("fd3fa9d7848c5bfd")),
        new Known(CAVE_CARVER, "generateThresholds", null, Set.of("c3998723baaa9c6c")),
        new Known(CAVERN_CARVER, "carveColumn", null, Set.of("762813ad96fa3481")),
        new Known(NOISE_RANGE, "contains", null, Set.of("ca81a801532d7dd5")),
        new Known(NOISE_RANGE, "getSmoothAmp", null, Set.of("6f7f4c447b2d9013")),
        new Known(NOISE_GEN, "interpolateNoiseCube", null, Set.of("35387981357882a5")),
        new Known(NOISE_GEN, "generateNoiseColumn", null, Set.of("755b0ebc66cdd567")),
        new Known(CONSTANTS, "<clinit>", null, Set.of("9da1292e8559ace8")));

    /** The noises of YUNG's API 1.21.1-5.1.1 to 5.1.9 (both loaders), which {@link ColumnNoise} computes. Its class initializer holds the gradients. */
    private static final List<Known> NOISE_CODE = List.of(
        new Known(FAST_NOISE, "GetNoise", "(FFF)F", Set.of("532a18c52793a8f3")),
        new Known(FAST_NOISE, "SingleSimplexFractalRigidMulti", "(FFF)F", Set.of("a1f1fb7d2eabe260")),
        new Known(FAST_NOISE, "SingleSimplex", "(IFFF)F", Set.of("20780ce30a6f06af")),
        new Known(FAST_NOISE, "SingleCubicFractalRigidMulti", "(FFF)F", Set.of("552bae2835f582e8")),
        new Known(FAST_NOISE, "SingleCubic", "(IFFF)F", Set.of("dbd0d96355770fd4")),
        new Known(FAST_NOISE, "GradCoord3D", null, Set.of("e3eb71e97cb35c21")),
        new Known(FAST_NOISE, "ValCoord3D", null, Set.of("1514eaa502a71f2c")),
        new Known(FAST_NOISE, "CubicLerp", null, Set.of("5368cefd95878b25")),
        new Known(FAST_NOISE, "FastFloor", null, Set.of("17d17b962067aaed")),
        new Known(FAST_NOISE, "<clinit>", null, Set.of("c812c112b35ad665")));

    private static volatile Boolean carvingKnown;
    private static volatile Boolean noiseKnown;

    /** True when the carving loops have the code GA2's carving was written against. Logs what differs. */
    public static boolean carvingKnown() {
        Boolean k = carvingKnown;
        if (k == null) {
            carvingKnown = k = known(CARVING_CODE, "caves use the mod's own carving");
            if (k) {
                // asked again when the first chunk is carved. The classes are read while mixins are applied
                noiseKnown();
            }
        }
        return k;
    }

    /** True when YUNG's noises have the code GA2's were written against. Otherwise GA2's carving asks the library block by block. */
    public static boolean noiseKnown() {
        Boolean k = noiseKnown;
        if (k == null) {
            noiseKnown = k = known(NOISE_CODE, "cave noise asked block by block");
        }
        return k;
    }

    private static boolean known(List<Known> methods, String otherwise) {
        Map<String, ClassNode> nodes = new HashMap<>();
        for (Known k : methods) {
            String got = CodeShape.fingerprint(CodeShape.method(nodes.computeIfAbsent(k.owner(), CodeShape::classNode), k.method(), k.desc()));
            if (!k.fingerprints().contains(got)) {
                LOGGER.info("{}.{}: unknown code ({}) -> {}", k.owner(), k.method(), got, otherwise);
                return false;
            }
        }
        return true;
    }

    /**
     * Whether the mod's carver takes the liquid regions from the aquifer it is given. Builds before 2.0.6, 3.1.5 and 4.1.1 take them from
     * the level. Some of the builds since then cast the aquifer without a check.
     */
    public static boolean asksTheAquifer() {
        ClassNode provider = CodeShape.classNode(PROVIDER.replace('/', '.'));
        return provider != null && CodeShape.method(provider, GETTER, "()L" + REGIONS + ";") != null;
    }

    /**
     * Adds the mod's {@code ILiquidRegionsProvider} to GA2's GPU aquifer. The carvers get that aquifer on a chunk with the GPU's terrain.
     * Its {@code liquidRegions()} answers.
     */
    public static void provideRegions(ClassNode aquifer) {
        if (aquifer.interfaces.contains(PROVIDER)) {
            return;
        }
        aquifer.interfaces.add(PROVIDER);
        MethodNode getter = new MethodNode(Opcodes.ACC_PUBLIC, GETTER, "()L" + REGIONS + ";", null, null);
        getter.visitVarInsn(Opcodes.ALOAD, 0);
        getter.visitMethodInsn(Opcodes.INVOKEVIRTUAL, aquifer.name, "liquidRegions", "()Ljava/lang/Object;", false);
        getter.visitTypeInsn(Opcodes.CHECKCAST, REGIONS);
        getter.visitInsn(Opcodes.ARETURN);
        getter.visitMaxs(1, 1);
        aquifer.methods.add(getter);
    }

    /** The key of the aquifer changes GA2 runs itself as the mod's liquid-region step. */
    public static final String AQUIFER_LIQUID_REGIONS = "aquifer.liquidRegions";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, AQUIFER_LIQUID_REGIONS, AQUIFER, Set.of("fixAquiferLiquids", "setLiquidRegions"),
            "Better Caves' liquid regions still flood the caves below their altitude. GA2 applies the mod's own regions to its aquifer answers, on the CPU and on the GPU."),
        new KnownMixins.Entry(MOD_ID, HookTargets.CARVER_STEP, CARVER_STEP, Set.of("attachCavegenContext"),
            "Better Caves' caves still generate. GA2 carves several chunks at once and tells the mod which dimension each one is in."));
}
