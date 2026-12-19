package dev.denismasterherobrine.generatoraccelerator2.compat.lithostitched;

import com.google.common.collect.MapMaker;
import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.compat.CodeShape;
import dev.denismasterherobrine.generatoraccelerator2.compat.Reflect;
import dev.denismasterherobrine.generatoraccelerator2.structure.TemplatePlacement;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentMap;
import javax.annotation.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorList;

/**
 * Lithostitched's structure processors that work block by block, for the clip of template placements ({@link TemplatePlacement}).
 * Villages of ChoiceTheorem's Overhauled Villages use them on most pieces, and every such placement ran over its whole template.
 *
 * <p>Each random of these processors comes from the world seed and a block, piece or template position ({@code RandomSettings}),
 * never from the settings' shared random, so the blocks can be processed in any number and order. {@code block_swap} and
 * {@code set_block} work on the block alone. {@code condition}, {@code reference} and {@code apply_random} only run the
 * {@code processBlock} of the processors they hold, which must be known themselves (checked recursively). Lithostitched adds an
 * unbound reference to vanilla's non-jigsaw pieces (ruined portals, igloos, shipwrecks and others). It binds that at the start of each
 * placement, so a plain reference is what processes the template. A condition is known when it is built of {@code all_of},
 * {@code any_of}, {@code not}, {@code true}, {@code random_chance}, {@code matching_blocks} and {@code position} with a vanilla
 * position test. {@code matching_biomes} is left out: its biome lookups go through the climate search's per-thread last result, which
 * a clipped placement would leave elsewhere. The code relied on is fingerprinted ({@link CodeShape}, Lithostitched 1.4.11).
 */
public final class LithostitchedProcessors {
    private LithostitchedProcessors() {}

    public static final String MOD_ID = "lithostitched";
    private static final String PACKAGE = "dev.worldgen.lithostitched.";
    private static final String PROCESSOR = PACKAGE + "worldgen.processor.";
    private static final String BLOCK_SWAP = PROCESSOR + "BlockSwapStructureProcessor";
    private static final String SET_BLOCK = PROCESSOR + "SetBlockProcessor";
    private static final String CONDITION = PROCESSOR + "ConditionProcessor";
    private static final String REFERENCE = PROCESSOR + "ReferenceStructureProcessor";
    private static final String APPLY_RANDOM = PROCESSOR + "ApplyRandomStructureProcessor";
    private static final String RANDOM_SETTINGS = PACKAGE + "worldgen.processor.RandomSettings";
    private static final String CONDITIONS = PACKAGE + "worldgen.processor.condition.";

    /** The methods the verdicts rely on. */
    private static final List<CodeShape.Known> KNOWN = List.of(
        new CodeShape.Known(BLOCK_SWAP, "processBlock", Set.of("06775aae5021bc71")),
        new CodeShape.Known(SET_BLOCK, "processBlock", Set.of("121e03330bccb0bf")),
        new CodeShape.Known(SET_BLOCK, "withState", Set.of("2796c5498a2c7bf8")),
        new CodeShape.Known(CONDITION, "processBlock", Set.of("0e6c3329d34ab7cb")),
        new CodeShape.Known(APPLY_RANDOM, "processBlock", Set.of("66a2a56c15f025c2")),
        new CodeShape.Known(REFERENCE, "processBlock", Set.of("69fb1cec0510ff5f")),
        new CodeShape.Known(RANDOM_SETTINGS, "create", Set.of("08551852f4bcff7d")),
        new CodeShape.Known(CONDITIONS + "AllOf", "test", Set.of("e411baa9c014d4cf")),
        new CodeShape.Known(CONDITIONS + "AnyOf", "test", Set.of("170d6230282ec4af")),
        new CodeShape.Known(CONDITIONS + "Not", "test", Set.of("522876fe54b4d752")),
        new CodeShape.Known(CONDITIONS + "RandomChance", "test", Set.of("712816addcde7be1")),
        new CodeShape.Known(CONDITIONS + "True", "test", Set.of("79e17e1dae2c59d8")),
        new CodeShape.Known(CONDITIONS + "MatchingBlocks", "test", Set.of("a556b09075229f26")),
        new CodeShape.Known(CONDITIONS + "Position", "test", Set.of("622d5e9cfc03d9ec")));

    /** Verdicts by processor; {@link #UNKNOWN} for one that cannot be clipped. Processors are immutable, so a verdict holds. */
    private static final ConcurrentMap<StructureProcessor, Object> VERDICTS = new MapMaker().weakKeys().makeMap();
    private static final Object UNKNOWN = new Object();
    /** Verdicts by processor list. A list belongs to one registry load. */
    private static final ConcurrentMap<StructureProcessorList, Object> LIST_VERDICTS = new MapMaker().weakKeys().makeMap();

    public static void register() {
        String unknown = CodeShape.firstUnknown(KNOWN);
        if (unknown != null) {
            Ga2Log.get("Compat").info("{}: unknown code -> Lithostitched's processors keep their placements whole", unknown);
            return;
        }
        TemplatePlacement.addClassifier(LithostitchedProcessors::classify);
    }

    @Nullable
    private static TemplatePlacement.Kind classify(StructureProcessor processor, RegistryAccess registries) {
        String name = processor.getClass().getName();
        if (!name.startsWith(PROCESSOR)) {
            return null;
        }
        Object v = VERDICTS.get(processor);
        if (v == null) {
            TemplatePlacement.Kind kind = verdict(processor, registries);
            v = kind == null ? UNKNOWN : kind;
            VERDICTS.put(processor, v);
        }
        return v == UNKNOWN ? null : (TemplatePlacement.Kind) v;
    }

    @Nullable
    private static TemplatePlacement.Kind verdict(StructureProcessor processor, RegistryAccess registries) {
        switch (processor.getClass().getName().substring(PROCESSOR.length())) {
            case "BlockSwapStructureProcessor", "SetBlockProcessor" -> {
                return TemplatePlacement.PLAIN;
            }
            case "ConditionProcessor" -> {
                if (!knownCondition(Reflect.field(processor, CONDITION, "condition"))) {
                    return null;
                }
                TemplatePlacement.Kind then = all(Reflect.field(processor, CONDITION, "thenRun"), registries);
                TemplatePlacement.Kind otherwise = all(Reflect.field(processor, CONDITION, "elseRun"), registries);
                return then == null || otherwise == null ? null : then.and(otherwise);
            }
            case "ReferenceStructureProcessor" -> {
                return lists(Reflect.field(processor, REFERENCE, "processorLists"), registries);
            }
            case "ApplyRandomStructureProcessor" -> {
                return lists(Reflect.field(processor, APPLY_RANDOM, "processorLists"), registries);
            }
            default -> {
                return null;
            }
        }
    }

    /** The kind of the list's processors together, or null if one is unknown. */
    @Nullable
    private static TemplatePlacement.Kind list(StructureProcessorList list, RegistryAccess registries) {
        Object v = LIST_VERDICTS.get(list);
        if (v == null) {
            TemplatePlacement.Kind kind = all(list.list(), registries);
            v = kind == null ? UNKNOWN : kind;
            LIST_VERDICTS.put(list, v);
        }
        return v == UNKNOWN ? null : (TemplatePlacement.Kind) v;
    }

    /** The kinds of the processor lists of {@code holders} (a holder set or a list of holders) together, or null if one is unknown. */
    @Nullable
    private static TemplatePlacement.Kind lists(@Nullable Object holders, RegistryAccess registries) {
        if (!(holders instanceof Iterable<?> each)) {
            return null;
        }
        TemplatePlacement.Kind kind = TemplatePlacement.NO_OP;
        for (Object h : each) {
            if (!(h instanceof Holder<?> holder) || !(holder.value() instanceof StructureProcessorList list)) {
                return null;
            }
            TemplatePlacement.Kind k = list(list, registries);
            if (k == null) {
                return null;
            }
            kind = kind.and(k);
        }
        return kind;
    }

    /** The kinds of {@code processors} together ({@code NO_OP} for none), or null if one is unknown. */
    @Nullable
    private static TemplatePlacement.Kind all(@Nullable Object processors, RegistryAccess registries) {
        if (!(processors instanceof List<?> list)) {
            return null;
        }
        TemplatePlacement.Kind kind = TemplatePlacement.NO_OP;
        for (Object p : list) {
            TemplatePlacement.Kind k = p instanceof StructureProcessor sp ? TemplatePlacement.kind(sp, registries) : null;
            if (k == null) {
                return null;
            }
            kind = kind.and(k);
        }
        return kind;
    }

    private static boolean knownCondition(@Nullable Object condition) {
        if (condition == null) {
            return false;
        }
        String name = condition.getClass().getName();
        if (!name.startsWith(CONDITIONS)) {
            return false;
        }
        switch (name.substring(CONDITIONS.length())) {
            case "AllOf", "AnyOf" -> {
                if (!(Reflect.field(condition, name, "conditions") instanceof List<?> parts)) {
                    return false;
                }
                for (Object part : parts) {
                    if (!knownCondition(part)) {
                        return false;
                    }
                }
                return true;
            }
            case "Not" -> {
                return knownCondition(Reflect.field(condition, name, "condition"));
            }
            case "True", "RandomChance", "MatchingBlocks" -> {
                return true;
            }
            case "Position" -> {
                // vanilla's position tests read only the positions and the block's own random
                Object predicate = Reflect.field(condition, name, "predicate");
                return predicate != null && predicate.getClass().getName().startsWith("net.minecraft.");
            }
            default -> {
                return false;
            }
        }
    }
}
