package dev.denismasterherobrine.generatoraccelerator2.compat.moogs;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.List;
import java.util.Set;

/**
 * Moog's Structure Lib mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin
 * reads it.
 *
 * <p>Since 4.1.1 caves leave a margin around the library's structures. {@link #STEP} wraps {@code applyCarvers} and notes the
 * chunk's kept blocks for the thread. GA2's carver runner is called inside that wrapper. {@link #CARVER} makes {@code carveEllipsoid}
 * take a kept block for one that is carved already. {@link MoogsCarvers} asks the same question in the runner.
 */
public final class MoogsMixins {
    private MoogsMixins() {}

    public static final String MOD_ID = "moogs_structures";
    public static final String STEP = "com.finndog.moogs_structures.mixins.structures.CarverGuardMixin";
    public static final String CARVER = "com.finndog.moogs_structures.mixins.structures.WorldCarverGuardMixin";
    private static final String WHAT = "Caves still stop at Moog's structures. GA2's faster cave carving asks the mod which blocks to leave alone.";

    /** The handlers' names with the mod's prefix, and without it as Mixin merges them. */
    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, HookTargets.CARVER_ENTRY, STEP, Set.of("moogs_structures_guardCarving", "guardCarving"), WHAT),
        new KnownMixins.Entry(MOD_ID, HookTargets.CARVER_REPLAY, CARVER, Set.of("moogs_structures_keepGuardedBlock", "keepGuardedBlock"), WHAT));
}
