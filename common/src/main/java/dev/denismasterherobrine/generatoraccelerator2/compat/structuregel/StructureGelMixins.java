package dev.denismasterherobrine.generatoraccelerator2.compat.structuregel;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.List;
import java.util.Set;

/** Structure Gel mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin reads it. */
public final class StructureGelMixins {
    private StructureGelMixins() {}

    public static final String MOD_ID = "structure_gel";
    /**
     * NeoForge's {@code processBlockInfos}, for placements Structure Gel marks as natural (read in 2.21.0 and 2.22.0): at the start it puts its
     * gel-removing processor first when a gel block is in the list, at the end it runs the settings' state modifier over the result.
     * Placements with neither do nothing different. GA2's template clip leaves the others to vanilla's call
     * ({@link StructureGelTemplates}). The third handler rotates Structure Gel's block entities after they load in
     * {@code placeInWorld}, outside the call the clip wraps.
     */
    public static final String TEMPLATE = "com.legacy.structure_gel.core.mixin.common.TemplateMixins$StructureTemplateMixin";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, HookTargets.STRUCTURE_TEMPLATE_CLIP, TEMPLATE,
            Set.of("addGelProcessor_processBlockInfos", "modifyStates_processBlockInfos", "loadBlockEntity"),
            "Structure Gel's structures still place and change their blocks as before. GA2 clips only templates its code leaves alone."));
}
