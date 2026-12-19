package dev.denismasterherobrine.generatoraccelerator2.compat.spectrum;

import dev.denismasterherobrine.generatoraccelerator2.compat.CompatAdapters;
import dev.denismasterherobrine.generatoraccelerator2.compat.FeatureTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import dev.denismasterherobrine.generatoraccelerator2.compat.pastel.PastelGeodes;
import dev.denismasterherobrine.generatoraccelerator2.state.PoiStates;
import java.util.List;
import java.util.Set;

/** Spectrum mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin reads it. */
public final class SpectrumMixins {
    private SpectrumMixins() {}

    public static final String MOD_ID = "spectrum";
    /**
     * At the tail of {@code GeodeFeature.place}, after a geode is placed in full: gemstone ores of the geode's inner block around the
     * geode, from the mod's data, written through the level and drawn from the feature's random. The same handler as Pastel's (Pastel
     * is its port), read only from the context.
     */
    public static final String GEODE_ORES = "de.dafuqs.spectrum.mixin.GeodesGenerateWithGemstoneOresMixin";

    /**
     * At the head of {@code ServerLevel.onBlockStateChange}: a game event for the changed block ({@code emitBlockChangedEvent}). A game
     * event reaches its listeners through {@code getChunkNow}, which has no chunk for worldgen's threads, so nothing happens there. On the
     * server thread GA2 keeps the call. The mixin's other handlers change entity spawns, sleeping and the time of day.
     */
    public static final String SERVER_LEVEL = "de.dafuqs.spectrum.mixin.ServerWorldMixin";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, HookTargets.STATE_POI_SKIP, SERVER_LEVEL,
            Set.of("emitBlockChangedEvent", "emitSpawnEntityEvent", "sleepThroughDay", "applyWakeupEffects"),
            "Spectrum's block-change events still fire on the main thread. GA2 skips them on generation threads, where they reach nothing."),
        new KnownMixins.Entry(MOD_ID, FeatureTargets.compatKey("geode"), GEODE_ORES, Set.of("generate"),
            "Spectrum's gemstone ores around geodes still generate. GA2's faster geodes place them at the same point vanilla does."));

    public static void register() {
        CompatAdapters.register(FeatureTargets.compatKey("geode"), GEODE_ORES,
            PastelGeodes::bindTail);
        // Spectrum's block change event acts on the server thread only. There, the POI skip then keeps the call.
        CompatAdapters.register(HookTargets.STATE_POI_SKIP, SERVER_LEVEL, () -> {
            PoiStates.keepOnServerThread();
            return true;
        });
    }
}
