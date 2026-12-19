package dev.denismasterherobrine.generatoraccelerator2.compat.biomeswevegone;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.compat.CodeShape;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.List;
import java.util.Set;

/**
 * Oh The Biomes We've Gone mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin
 * plugin reads it.
 */
public final class BiomesWeveGoneMixins {
    private BiomesWeveGoneMixins() {}

    public static final String MOD_ID = "biomeswevegone";
    /**
     * Also runs vanilla's eroded badlands extension for the mod's shattered glacier and eroded borealis biomes
     * ({@code injectShatteredGlacierExtension}). It runs before the heightmap read that starts the rule walk. The mixin's
     * other change to SurfaceSystem is the band lookup that the mod's bands rule asks for. buildSurface does not call it.
     */
    public static final String SURFACE = "net.potionstudios.biomeswevegone.mixin.SurfaceSystemMixin";
    /** Builds crag garden and basalt barrera terrain at the return of the SURFACE task, after its generator call ({@code injectCragTerrain}). */
    public static final String STEP = "net.potionstudios.biomeswevegone.mixin.ChunkStatusMixin";

    private static final String ARCHES = "net.potionstudios.biomeswevegone.world.level.levelgen.structure.arch.";
    public static final String ARCH_STRUCTURE = "net.potionstudios.biomeswevegone.world.level.levelgen.structure.arch.ArchStructure";
    public static final String ARCH_PIECE = "net.potionstudios.biomeswevegone.world.level.levelgen.structure.arch.ArchPiece";
    private static final String OWN = "dev.denismasterherobrine.generatoraccelerator2.compat.biomeswevegone.mixin.";
    /** Applied only with {@link #archShapeKnown}. */
    public static final String ARCH_STRUCTURE_MIXIN = OWN + "ArchStructureMixin";
    /** Applied only with {@link #archPlacementKnown}. */
    public static final String ARCH_PIECE_MIXIN = OWN + "ArchPieceInspectMixin";

    /** The loop that {@link ArchShape} replaces. The same code in 2.3.6, 2.5.2, 2.6.0 and 2.6.3 for NeoForge. */
    static final List<CodeShape.Known> ARCH_SHAPE = List.of(
        new CodeShape.Known(ARCH_STRUCTURE, "generate", Set.of("2bf82962b2efea79")));
    /**
     * What places an arch's piece. Reviewed: it reads the piece's fields, collects positions in a set of its own and writes the
     * chunk being decorated. Nothing of the piece, the start or the structure changes.
     */
    static final List<CodeShape.Known> ARCH_PLACEMENT = List.of(
        new CodeShape.Known(ARCH_PIECE, "postProcess", Set.of("78498110b5ffbecc")),
        new CodeShape.Known(ARCH_PIECE, "lambda$postProcess$0", Set.of("c6494715abd57941")),
        new CodeShape.Known(ARCH_PIECE, "lambda$postProcess$1", Set.of("8f2eefe4555c3bff")),
        new CodeShape.Known(ARCHES + "ArchConfig$ArchGeneratorConfig", "generate", Set.of("93b026134c5b31c3")),
        new CodeShape.Known(ARCHES + "ArchConfig$GenerationConfig", "generate", Set.of("c9f23931fcf9c5de")),
        new CodeShape.Known(ARCH_STRUCTURE, "between", Set.of("ea45c9a69fec9d17")),
        new CodeShape.Known(ARCH_STRUCTURE, "between3D", Set.of("5aa0488e500b297f")),
        new CodeShape.Known(ARCH_STRUCTURE, "generate", Set.of("2bf82962b2efea79")));

    private static volatile Boolean archShape;
    private static volatile Boolean archPlacement;

    public static boolean archShapeKnown() {
        Boolean k = archShape;
        if (k == null) {
            archShape = k = known(ARCH_SHAPE, "arches use own loop");
        }
        return k;
    }

    /** Also that the structure does nothing after a placement (vanilla's {@code afterPlace} is empty). */
    public static boolean archPlacementKnown() {
        Boolean k = archPlacement;
        if (k == null) {
            archPlacement = k = known(ARCH_PLACEMENT, "arches placed one chunk at a time")
                && !CodeShape.declares(CodeShape.classNode(ARCH_STRUCTURE), "afterPlace");
        }
        return k;
    }

    private static boolean known(List<CodeShape.Known> methods, String otherwise) {
        String unknown = CodeShape.firstUnknown(methods);
        if (unknown != null) {
            Ga2Log.get("Compat").info("{}: unknown code -> {}", unknown, otherwise);
        }
        return unknown == null;
    }

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, HookTargets.SURFACE_BUILD, SURFACE, Set.of("injectShatteredGlacierExtension"),
            "Shattered Glacier and Eroded Borealis surfaces still generate. GA2 runs them inside its own faster surface step."),
        new KnownMixins.Entry(MOD_ID, HookTargets.GPU_SURFACE, SURFACE, Set.of("injectShatteredGlacierExtension"),
            "Shattered Glacier and Eroded Borealis surfaces still generate. Their chunks build the surface on the CPU, the others on the GPU."),
        new KnownMixins.Entry(MOD_ID, HookTargets.SURFACE_STEP_BODY, STEP, Set.of("injectCragTerrain"),
            "Crag Garden and Basalt Barrera terrain still generates. GA2 builds it on the same worker thread, right after the surface step."));
}
