package dev.denismasterherobrine.generatoraccelerator2.compat.vanillabackport;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.List;
import java.util.Set;

/**
 * Vanilla Backport mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin reads it.
 */
public final class VanillaBackportMixins {
    private VanillaBackportMixins() {}

    /** Up to 1.1: renames old leaf litter properties in the chunk tag at the head of {@code ChunkSerializer.read} ({@code remapProperties}). */
    public static final String SERIALIZER = "com.blackgear.vanillabackport.core.mixin.common.level.ChunkSerializerMixin";
    /** The same rename since 1.2. It leaves alone the chunks that carry its marker, which the other handler adds at the return of {@code write}. */
    public static final String LEAF_LITTER = "com.blackgear.vanillabackport.core.mixin.common.leaf_litter.ChunkSerializerMixin";
    /**
     * Since 1.2: at the return of {@code read}, marks the light of the End's chunks saved without its marker as not correct, so they are
     * lit again. It reads the tag and changes only the finished chunk. The other handler adds the marker at the return of {@code write}.
     */
    public static final String END_FLASHES = "com.blackgear.vanillabackport.core.mixin.common.end_flashes.ChunkSerializerMixin";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(VanillaBackportRules.MOD_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, SERIALIZER, Set.of("remapProperties"),
            "Vanilla Backport still renames old leaf litter properties. GA2 reads only those chunks the careful way."),
        new KnownMixins.Entry(VanillaBackportRules.MOD_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, LEAF_LITTER,
            Set.of("vb$readLeafLitterPatch", "vb$writeLeafLitterPatch"),
            "Vanilla Backport still renames old leaf litter properties. GA2 reads only those chunks the careful way."),
        new KnownMixins.Entry(VanillaBackportRules.MOD_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, END_FLASHES,
            Set.of("vb$readEndSkyLightPatch", "vb$writeEndSkyLightPatch"),
            "Vanilla Backport still lights old End chunks again. It does not touch the block or tick data GA2 prepares."));
}
