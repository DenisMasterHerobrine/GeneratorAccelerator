package dev.denismasterherobrine.generatoraccelerator2.compat.moogs;

import dev.denismasterherobrine.generatoraccelerator2.compat.ProcessorCode;
import dev.denismasterherobrine.generatoraccelerator2.structure.TemplatePlacement;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Moog's Structure Lib processors the template clip takes ({@link TemplatePlacement}, {@link ProcessorCode}). Moog's pool
 * elements add the hanging entity anchor to every piece, so without it each piece of Moog's structures ran over its whole template.
 *
 * <p>The anchor and the armor stand processor only handle entities. The vault and trial spawner randomizers rewrite a block's NBT
 * from the block alone. The spawner randomizer and the loot swap draw from the settings' random at the block's position. The
 * pillar processor builds pillars under trigger blocks of the chunk being generated, and only returns a block elsewhere.
 * {@code flood_with_water} is left out: it schedules fluid ticks for water blocks outside that chunk too. Fingerprints are of
 * Moog's Structure Lib 3.1.2 and 4.1.1.
 */
public final class MoogsProcessors {
    private MoogsProcessors() {}

    private static final String PROCESSORS = "com.finndog.moogs_structures.world.processors.";

    public static void register() {
        ProcessorCode.register(List.of(
            new ProcessorCode.Entry(PROCESSORS + "HangingEntityAnchorProcessor", TemplatePlacement.NO_OP, Map.of()),
            new ProcessorCode.Entry(PROCESSORS + "EquipArmorStandProcessor", TemplatePlacement.NO_OP, Map.of()),
            new ProcessorCode.Entry(PROCESSORS + "VaultRandomizingProcessor", TemplatePlacement.PLAIN, Map.of("processBlock", Set.of("a8f92e5594959dc1"))),
            new ProcessorCode.Entry(PROCESSORS + "TrialSpawnerRandomizingProcessor", TemplatePlacement.PLAIN, Map.of("processBlock", Set.of("da00413166bc68a3", "abdcf11d55e0f50a"))),
            new ProcessorCode.Entry(PROCESSORS + "SpawnerRandomizingProcessor", TemplatePlacement.DRAWS, Map.of("processBlock", Set.of("637a00c174f4c5f7"),
                "buildSpawnerNbt", Set.of("d1906ffc9c8c50cc", "e8872ce0d2e7ff14"), "pickWeightedRandom", Set.of("9d5f6a7838040167"))),
            new ProcessorCode.Entry(PROCESSORS + "VanillaLootSwapProcessor", TemplatePlacement.DRAWS, Map.of("processBlock", Set.of("0d075b12db05959e"))),
            new ProcessorCode.Entry(PROCESSORS + "PillarProcessor", TemplatePlacement.CENTER_DRAWS, Map.of("processBlock", Set.of("0cb47457e9fafe49", "8ae249170b4dc8a0"),
                "getReturnBlock", Set.of("8e67c56b58cf9242")))));
    }
}
