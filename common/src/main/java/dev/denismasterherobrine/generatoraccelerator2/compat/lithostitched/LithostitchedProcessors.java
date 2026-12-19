package dev.denismasterherobrine.generatoraccelerator2.compat.lithostitched;

import com.google.common.collect.MapMaker;
import com.mojang.datafixers.util.Either;
import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.compat.CodeShape;
import dev.denismasterherobrine.generatoraccelerator2.compat.Reflect;
import dev.denismasterherobrine.generatoraccelerator2.structure.TemplatePlacement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentMap;
import javax.annotation.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorList;

/**
 * Lithostitched's structure processors that work block by block, for the clip of template placements ({@link TemplatePlacement}).
 * Villages of ChoiceTheorem's Overhauled Villages use them on most pieces, and every such placement ran over its whole template.
 *
 * <p>Each random of these processors comes from the world seed and a block, piece or template position ({@code RandomSettings}),
 * never from the settings' shared random, so the blocks can be processed in any number and order. {@code block_swap} and
 * {@code set_block} work on the block alone. {@code condition}, {@code reference} and {@code apply_random} only run the
 * {@code processBlock} of the processors they hold, which must be known themselves (checked recursively). So does the unbound
 * reference Lithostitched adds to vanilla's non-jigsaw pieces (ruined portals, igloos, shipwrecks and others), for the list of its
 * name in the level's registry. A name without a list, or with an empty one as Lithostitched ships them, leaves the block as it
 * is. Lithostitched 1.5.0 puts a plain reference in its place before the template is processed.
 *
 * <p>A condition is known when it is built of {@code all_of}, {@code any_of}, {@code not}, {@code true}, {@code random_chance},
 * {@code matching_blocks} and {@code position} with a vanilla position test. {@code matching_biomes} is left out: its biome lookups
 * go through the climate search's per-thread last result, which a clipped placement would leave elsewhere. The code relied on is
 * fingerprinted ({@link CodeShape}, Lithostitched 1.5.0 to 1.8.1).
 */
public final class LithostitchedProcessors {
    private LithostitchedProcessors() {}

    private static final String PACKAGE = "dev.worldgen.lithostitched.";
    /** The processors' package: {@code impl} since 1.7. */
    private static final String PROCESSOR = first("ReferenceStructureProcessor", PACKAGE + "impl.worldgen.processor.", PACKAGE + "worldgen.processor.");
    private static final String BLOCK_SWAP = PROCESSOR + "BlockSwapStructureProcessor";
    private static final String SET_BLOCK = PROCESSOR + "SetBlockProcessor";
    private static final String CONDITION = PROCESSOR + "ConditionProcessor";
    private static final String REFERENCE = PROCESSOR + "ReferenceStructureProcessor";
    private static final String APPLY_RANDOM = PROCESSOR + "ApplyRandomStructureProcessor";
    private static final String UNBOUND = PROCESSOR + "UnboundReferenceProcessor";
    /** Part of the API since 1.6. */
    private static final String RANDOM_SETTINGS = first("RandomSettings", PACKAGE + "api.worldgen.processor.", PACKAGE + "worldgen.processor.") + "RandomSettings";
    private static final String CONDITIONS = PACKAGE + "worldgen.processor.condition.";
    private static final String WEIGHTED_SET = PACKAGE + "api.util.WeightedHolderSet";

    /** The methods the verdicts rely on. */
    private static final List<CodeShape.Known> KNOWN = List.of(
        new CodeShape.Known(BLOCK_SWAP, "processBlock", Set.of("523621b71f7bc4e7", "40ac8271170e2274", "8e5aea40a6a18a28")),
        new CodeShape.Known(SET_BLOCK, "processBlock", Set.of("45078083ad747306", "ad2d1844bc7e5dab", "ec1a40675f030b66", "121e03330bccb0bf")),
        new CodeShape.Known(SET_BLOCK, "withState", Set.of("8673b2cd93f86c94", "2796c5498a2c7bf8")),
        new CodeShape.Known(CONDITION, "processBlock", Set.of("8d4b39a8ccbf68e2", "6acc0179b595e8bd", "0e6c3329d34ab7cb")),
        new CodeShape.Known(APPLY_RANDOM, "processBlock", Set.of("73916d2d4ed64dae", "0f7aab10449eaf4b", "346085b27a915414")),
        new CodeShape.Known(REFERENCE, "processBlock", Set.of("b180ab901292f319", "69fb1cec0510ff5f")),
        new CodeShape.Known(UNBOUND, "processBlock", Set.of("00713b662c1aeccd", "c4683bb43816a14a", "4a45fb1cc653c99a")),
        new CodeShape.Known(PACKAGE + "Lithostitched", "registry", Set.of("b9ed14d5fa9b23aa")),
        new CodeShape.Known(RANDOM_SETTINGS, "create", Set.of("ca6a70efc411567a", "855e7ee4d14c23af", "08551852f4bcff7d")),
        new CodeShape.Known(CONDITIONS + "AllOf", "test", Set.of("776a5e738a96f079", "e411baa9c014d4cf")),
        new CodeShape.Known(CONDITIONS + "AnyOf", "test", Set.of("f48f263e69d1021a", "170d6230282ec4af")),
        new CodeShape.Known(CONDITIONS + "Not", "test", Set.of("1bfa1444c1d712df", "522876fe54b4d752")),
        new CodeShape.Known(CONDITIONS + "RandomChance", "test", Set.of("c25f80c73046af27", "712816addcde7be1")),
        new CodeShape.Known(CONDITIONS + "True", "test", Set.of("750102bdd7ce163c", "79e17e1dae2c59d8")),
        new CodeShape.Known(CONDITIONS + "MatchingBlocks", "test", Set.of("9eb290b781fc5f4b", "b157102c999953ea", "d8ac6505e5ca3d4d", "93f0e814dc4dc67d")),
        new CodeShape.Known(CONDITIONS + "Position", "test", Set.of("cbe2bd1f46bb366b", "622d5e9cfc03d9ec")));

    /** Verdicts by processor; {@link #UNKNOWN} for one that cannot be clipped. Processors are immutable, so a verdict holds. */
    private static final ConcurrentMap<StructureProcessor, Object> VERDICTS = new MapMaker().weakKeys().makeMap();
    private static final Object UNKNOWN = new Object();
    /** Verdicts by processor list. A list belongs to one registry load. */
    private static final ConcurrentMap<StructureProcessorList, Object> LIST_VERDICTS = new MapMaker().weakKeys().makeMap();

    /** The first of two packages that has the class, or the second. */
    private static String first(String className, String now, String before) {
        return CodeShape.classNode(now + className) != null ? now : before;
    }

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
        if (name.equals(UNBOUND)) {
            // a new one for every placement. Its verdict follows the registry's list.
            return unbound(processor, registries);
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
                Object weighted = Reflect.field(processor, APPLY_RANDOM, "processorLists");
                if (weighted instanceof HolderSet<?>) {
                    return lists(weighted, registries); // before 1.7
                }
                Object set = weighted == null ? null : Reflect.field(weighted, WEIGHTED_SET, "set");
                if (!(set instanceof Either<?, ?> either)) {
                    return null;
                }
                Optional<?> left = either.left();
                if (left.isPresent()) {
                    return lists(left.get(), registries);
                }
                List<Object> holders = new ArrayList<>();
                try {
                    Object list = either.right().orElseThrow();
                    for (Object w : (List<?>) list.getClass().getMethod("unwrap").invoke(list)) {
                        holders.add(w.getClass().getMethod("value").invoke(w));
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    return null;
                }
                return lists(holders, registries);
            }
            default -> {
                return null;
            }
        }
    }

    /** The kind of the list the unbound reference names, or null when it is unknown. */
    @Nullable
    private static TemplatePlacement.Kind unbound(StructureProcessor processor, RegistryAccess registries) {
        if (!(Reflect.field(processor, UNBOUND, "name") instanceof ResourceKey<?> key)) {
            return null;
        }
        Optional<StructureProcessorList> list = registries.registryOrThrow(Registries.PROCESSOR_LIST).getOptional(key.location());
        return list.isEmpty() ? TemplatePlacement.NO_OP : list(list.get(), registries);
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
