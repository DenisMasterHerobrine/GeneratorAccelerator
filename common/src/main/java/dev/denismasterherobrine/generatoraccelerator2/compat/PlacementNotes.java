package dev.denismasterherobrine.generatoraccelerator2.compat;

import java.util.List;
import java.util.Set;

/**
 * Other mods' mixins in {@code StructureStart.placeInChunk} that several chunks may run for one start at the same time
 * ({@code structure.PlacementLocks}). Contains no Minecraft types, because the mixin plugin reads it.
 * <ul>
 * <li>Moog's Structure Lib (since 4.1.1) and Zeta note the structure being placed in a thread local and clear it afterwards.
 * <li>Lithostitched gives every piece the start's reference position. That position comes from the first piece's box, which no
 * placement of a jigsaw start or an arch moves, so every chunk writes an equal value.
 * </ul>
 */
public final class PlacementNotes {
    private PlacementNotes() {}

    private static final String MOOGS = "com.finndog.moogs_structures.mixins.structures.StructureStartMixin";
    private static final String ZETA = "org.violetmoon.zeta.mixin.mixins.StructureStartMixin";
    private static final String LITHOSTITCHED = "dev.worldgen.lithostitched.mixin.common.processor.StructureStartMixin";
    private static final Set<String> MOOGS_HANDLERS = Set.of("notePlacing");
    private static final Set<String> ZETA_HANDLERS = Set.of("injectReference", "resetReference");
    private static final Set<String> LITHOSTITCHED_HANDLERS = Set.of("storeReferencePos");
    private static final String WHAT = "This mod still knows which structure is being placed. GA2 lets several chunks place one structure at once.";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry("moogs_structures", HookTargets.STRUCTURE_JIGSAW_PLACEMENT, MOOGS, MOOGS_HANDLERS, WHAT),
        new KnownMixins.Entry("moogs_structures", HookTargets.STRUCTURE_SMALL_PIECES, MOOGS, MOOGS_HANDLERS, WHAT),
        new KnownMixins.Entry("moogs_structures", HookTargets.BWG_ARCH_PLACEMENT, MOOGS, MOOGS_HANDLERS, WHAT),
        new KnownMixins.Entry("zeta", HookTargets.STRUCTURE_JIGSAW_PLACEMENT, ZETA, ZETA_HANDLERS, WHAT),
        new KnownMixins.Entry("zeta", HookTargets.STRUCTURE_SMALL_PIECES, ZETA, ZETA_HANDLERS, WHAT),
        new KnownMixins.Entry("zeta", HookTargets.BWG_ARCH_PLACEMENT, ZETA, ZETA_HANDLERS, WHAT),
        new KnownMixins.Entry("lithostitched", HookTargets.STRUCTURE_JIGSAW_PLACEMENT, LITHOSTITCHED, LITHOSTITCHED_HANDLERS, WHAT),
        new KnownMixins.Entry("lithostitched", HookTargets.BWG_ARCH_PLACEMENT, LITHOSTITCHED, LITHOSTITCHED_HANDLERS, WHAT));

    static void register() {
        for (KnownMixins.Entry e : ENTRIES) {
            CompatAdapters.register(e.hook(), e.mixin(), () -> true);
        }
    }
}
