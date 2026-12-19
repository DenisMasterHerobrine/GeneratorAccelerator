package dev.denismasterherobrine.generatoraccelerator2.compat;

import dev.denismasterherobrine.generatoraccelerator2.ConfigFiles;
import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.compat.byepregen.ByePregenMixins;
import dev.denismasterherobrine.generatoraccelerator2.compat.modernfix.ModernFixMixins;
import dev.denismasterherobrine.generatoraccelerator2.compat.yungscavebiomes.YungsCaveBiomesMixins;
import dev.denismasterherobrine.generatoraccelerator2.memory.ProtoDrops;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import javax.annotation.Nullable;
import org.slf4j.Logger;

/**
 * Which mixins of other performance mods GA2 replaces. GA2 takes priority over mods that optimise
 * the same worldgen code (C2ME, ModernFix). Their mixins on the code GA2 owns are cancelled through
 * MixinSquared before they are applied. That code covers noise kernels, density function compilation,
 * aquifer, beardifier, surface rules, carvers and the feature fast paths. GA2's exact paths then run
 * instead of standing down. Everything else those mods do keeps working: chunk systems, lighting,
 * other optimisations and their thread-safety fixes. GA2 adapts to their schedulers instead. Steps run
 * inline on another chunk system's threads.
 *
 * <p>Consulted while mixins are applied, before game classes load, so it must not reference
 * Minecraft types. Turned off by {@code takeOver = false} in
 * {@code config/generatoraccelerator2/compat.toml} or {@code -Dgeneratoraccelerator2.takeOver=false}. Rules marked {@code always} stay:
 * without them the world comes out wrong.
 */
public final class Takeover {
    private Takeover() {}

    private static final Logger LOGGER = Ga2Log.get("Compat");

    /**
     * A cancelled mixin (exact class name, or a package prefix ending in '.') and why GA2 replaces it. {@code when} holds once GA2's
     * replacement is set up, for a mixin whose work GA2 does in its place: until then the mixin applies.
     *
     * @param always cancelled with {@code takeOver = false} too, because the mixin breaks world generation next to GA2
     */
    private record Rule(String mod, String mixin, String reason, BooleanSupplier when, boolean always) {
        Rule(String mod, String mixin, String reason) {
            this(mod, mixin, reason, () -> true, false);
        }

        Rule(String mod, String mixin, String reason, BooleanSupplier when) {
            this(mod, mixin, reason, when, false);
        }

        static Rule always(String mod, String mixin, String reason) {
            return new Rule(mod, mixin, reason, () -> true, true);
        }

        /** Whether the rule is about this mixin, also while GA2's replacement is not set up. */
        boolean names(String className) {
            return mixin.endsWith(".") ? className.startsWith(mixin) : className.equals(mixin);
        }

        boolean matches(String className) {
            return names(className) && when.getAsBoolean();
        }
    }

    private static final String PROTO_DROPS = "Replaced by GA2's version, which lets the same idle chunks go with less work on the server thread and keeps "
        + "the chunks GA2 holds for Chunky.";

    private static final String ROUTER_MEMO = "Replaced by GA2's version, which sets up each chunk's terrain shape the same way.";

    private static final List<Rule> RULES = List.of(
        // C2ME
        new Rule("c2me", "com.ishland.c2me.opts.dfc.mixin.", "Replaced by GA2's compiled terrain shape."),
        new Rule("c2me", "com.ishland.c2me.opts.math.mixin.MixinOctavePerlinNoiseSampler", "Replaced by GA2's faster noise math."),
        new Rule("c2me", "com.ishland.c2me.opts.math.mixin.MixinPerlinNoiseSampler", "Replaced by GA2's faster noise math."),
        new Rule("c2me", "com.ishland.c2me.opts.natives_math.mixin.MixinDoublePerlinNoiseSampler", "Replaced by GA2's faster noise math."),
        new Rule("c2me", "com.ishland.c2me.opts.natives_math.mixin.MixinInterpolatedNoiseSampler", "Replaced by GA2's faster noise math."),
        new Rule("c2me", "com.ishland.c2me.opts.natives_math.mixin.MixinDFTypesEndIslands", "Replaced by GA2's compiled terrain shape."),
        new Rule("c2me", "com.ishland.c2me.opts.natives_math.mixin.MixinBiomeAccess", "Replaced by GA2's faster biome lookup."),
        new Rule("c2me", "com.ishland.c2me.opts.natives_math.mixin.MixinMultiNoiseUtilEntries", "Replaced by GA2's exact biome search."),
        // native fillArray of the noise and shift nodes. It casts NormalNoise to the native pointer that C2ME's noise mixin adds.
        // That mixin is cancelled above, so a vanilla NoiseChunk fill (a chunk on the vanilla path) would throw. GA2's compiled
        // programs never call fillArray
        new Rule("c2me", "com.ishland.c2me.opts.natives_math.mixin.df.", "Replaced by GA2's compiled terrain shape."),
        // native tables built in every aquifer's constructor for C2ME's aquifer code. That code is cancelled by the next rule
        new Rule("c2me", "com.ishland.c2me.opts.natives_math.mixin.MixinAquiferSamplerImpl", "Replaced by GA2's faster underground water and lava."),
        new Rule("c2me", "com.ishland.c2me.opts.worldgen.vanilla.mixin.aquifer.MixinAquiferSamplerImpl",
            "Replaced by GA2's faster underground water and lava."),
        // C2ME 0.2's fluid picker gives vanilla's fluids. GA2 fills the places vanilla's picker decides itself
        new Rule("c2me", "com.ishland.c2me.opts.worldgen.vanilla.mixin.aquifer.MixinNoiseChunkGenerator",
            "Replaced by GA2's faster underground water and lava."),
        new Rule("c2me", "com.ishland.c2me.opts.worldgen.vanilla.mixin.structure_weight_sampler.MixinStructureWeightSampler",
            "Replaced by GA2's faster terrain blending around structures."),
        new Rule("c2me", "com.ishland.c2me.opts.allocs.mixin.surfacebuilder.", "Replaced by GA2's compiled surface rules."),
        // C2ME 0.2 walks the fill's block rules as an array. The answers are vanilla's
        new Rule("c2me", "com.ishland.c2me.opts.allocs.mixin.noise.MixinChainedBlockSource", "Replaced by GA2's faster terrain fill."),
        new Rule("c2me", "com.ishland.c2me.opts.allocs.mixin.object_pooling_caching.MixinOreFeature", "Replaced by GA2's faster ore placement."),
        // these mixins' test methods would send the predicate programs through the own test of each combined/offset predicate
        new Rule("c2me", "com.ishland.c2me.opts.allocs.mixin.predicates.", "Replaced by GA2's faster placement checks."),
        // this mixin overwrites isShapeFullBlock with a per-thread LRU. The overwrite keeps GA2's flag on the shape out
        new Rule("c2me", "com.ishland.c2me.opts.worldgen.vanilla.mixin.tlcache.MixinBlock", "Replaced by GA2's faster full-block check."),
        new Rule("c2me", "com.ishland.c2me.opts.worldgen.general.mixin.random_instances.MixinRedirectAtomicSimpleRandom",
            "Replaced by GA2's faster caves and geodes."),
        // C2ME's IO rewrite swaps the chunk IOWorker for its own subclass. GA2's region scan, parallel read and
        // region write would never run. C2ME's own config can turn this module off (ioSystem.replaceImpl)
        new Rule("c2me", "com.ishland.c2me.rewrites.chunkio.mixin.", "Replaced by GA2's faster chunk saving and loading."),
        // ModernFix: the mixins of ModernFix's surface rule package work as a set. The context mixin carries the chunk's
        // biomes from the generator's buildSurface to the biome conditions through a thread local. GA2's surface builder
        // would leave that thread local behind, so the whole package goes. ModernFix's other worldgen allocation tweaks
        // stay (vanilla behaviour, untouched hooks)
        new Rule("modernfix", "org.embeddedt.modernfix.common.mixin.perf.optimize_surface_rules.", "Replaced by GA2's compiled surface rules."),
        new Rule("modernfix", "org.embeddedt.modernfix.common.mixin.perf.worldgen_allocation.MaterialRuleListMixin",
            "Replaced by GA2's faster terrain fill."),
        // ModernFix's soft template cache. A later ModernFix also changes the repository's get, which turned GA2's template loads off.
        // GA2 makes the same soft cache itself (structure.TemplateLoads), so templates still leave memory as with ModernFix
        new Rule("modernfix", ModernFixMixins.DYNAMIC_STRUCTURES,
            "Replaced by GA2's template loads. Loaded templates are still kept the soft way ModernFix keeps them, so memory use stays the same."),
        new Rule("modernfix", "org.embeddedt.modernfix.common.mixin.perf.worldgen_allocation.ClimateParameterListMixin",
            "Replaced by GA2's exact biome search, which uses the biome tree this tweak delays."),
        // ModernFix 5.28's flat climate search (beta). Its wrapper of the parameter list's search answers before GA2's callback. The whole
        // package goes, because its mixins cast the tree and its leaves to each other's interfaces
        new Rule("modernfix", "org.embeddedt.modernfix.common.mixin.perf.flat_climate_search.", "Replaced by GA2's exact biome search."),
        // ModernFix 5.28's column cache (beta) hands out a new climate sampler. GA2 finds its compiled program by the sampler the chunk
        // made, so the program was lost. The program keeps the values of a column itself (dfc.runtime.BoundSampler)
        new Rule("modernfix", "org.embeddedt.modernfix.common.mixin.perf.climate_column_cache.", "Replaced by GA2's compiled biome climate."),
        // ModernFix 5.28 remembers what a shared piece of the noise router maps to, as GA2 does (dfc.runtime.MapAllMemo). Its
        // NoiseChunk mixin stays. Without these two, its visitor only calls vanilla's wrap
        new Rule("modernfix", "org.embeddedt.modernfix.common.mixin.perf.worldgen_allocation.DensityFunctionsHolderHolderMixin", ROUTER_MEMO),
        new Rule("modernfix", "org.embeddedt.modernfix.common.mixin.perf.worldgen_allocation.SplineCoordinateMixin", ROUTER_MEMO),
        // ModernFix's release of idle proto chunks. Both mixins go together: the holder's casts the chunk map to the other's interface
        new Rule("modernfix", ModernFixMixins.RELEASE_PROTOCHUNKS_HOLDER, PROTO_DROPS, ProtoDrops::takesOver),
        new Rule("modernfix", ModernFixMixins.RELEASE_PROTOCHUNKS_MAP, PROTO_DROPS, ProtoDrops::takesOver),
        // Lithium: only Lithium's section packing goes. The packing reuses the order of a hash palette, so the saved bytes
        // are not vanilla's. Lithium's lock removal, palettes and the rest stay. Radium keeps Lithium's classes, Canary has its own copy
        new Rule("lithium", "me.jellysquid.mods.lithium.mixin.chunk.serialization.PalettedContainerMixin",
            "Replaced by GA2's exact chunk saving, which keeps saved data identical to vanilla."),
        new Rule("canary", "com.abdelaziz.canary.mixin.chunk.serialization.PalettedContainerMixin",
            "Replaced by GA2's exact chunk saving, which keeps saved data identical to vanilla."),
        // Lithium's generation region keeps its chunks in an array of its own and overwrites the region's chunk and block lookups.
        // GA2's region cache and in-place reads do that work, and they stand down for any overwrite of those lookups
        new Rule("lithium", "me.jellysquid.mods.lithium.mixin.gen.chunk_region.", "Replaced by GA2's faster generation region lookups."),
        new Rule("canary", "com.abdelaziz.canary.mixin.gen.chunk_region.", "Replaced by GA2's faster generation region lookups."),
        // zfastnoise: zfastnoise's noise fill replaces the generator's fill task with its own loop over the NoiseChunk. GA2's
        // fill (FastFill with its section writes and compiled cells) therefore never ran.
        new Rule("zfastnoise", "org.codeberg.zenxarch.fastnoise.mixin.perf.noise.", "Replaced by GA2's faster terrain fill."),
        // zfastnoise's biome fill redirects the fill call in doCreateBiomes to its own loop. It asks for the same biomes in vanilla's order.
        // The GPU's biomes (gpu.biomes) stood down for it, and the CPU's fill went past GA2's fill hook (mixin.biome.BiomeFillMixin)
        new Rule("zfastnoise", "org.codeberg.zenxarch.fastnoise.mixin.perf.biome.", "Replaced by GA2's GPU biomes and faster biome search."),
        // its builds for 26.1 also have a surface builder of their own (1.0.40) and an ore vein rule of their own (1.1.1), both with
        // vanilla's result
        new Rule("zfastnoise", "org.codeberg.zenxarch.fastnoise.mixin.perf.surface.", "Replaced by GA2's compiled surface rules."),
        new Rule("zfastnoise", "org.codeberg.zenxarch.fastnoise.mixin.perf.ore.", "Replaced by GA2's compiled terrain shape."),
        // Noisium (NoisiumForked): Noisium's generator mixin replaces the fill's section writes, and GA2's fill and GPU noise hooks
        // stood down for it. The results are vanilla's either way. Noisium's material rule, biome section fill and cell size caches
        // also give vanilla's results. All of Noisium's mixins go
        new Rule("noisium", "io.github.steveplays28.noisium.mixin.", "Replaced by GA2's faster terrain fill and GPU terrain."),
        // GA2 does the same step itself (compat.yungscavebiomes.FrostedCaves)
        new Rule("yungscavebiomes", YungsCaveBiomesMixins.AQUIFER,
            "Replaced by GA2's own Frosted Caves water, so the faster underground water and lava keep running.", YungsCaveBiomesMixins::frostedReplaced),
        // ByePregen. Its Arena keeps a new chunk's blocks outside the palette GA2 writes to (see ByePregenMixins). The density columns and the
        // biome fill are parts of the Arena: ByePregen's own worldgen.arena.enabled = false turns them off as well
        Rule.always(ByePregenMixins.MOD_ID, ByePregenMixins.PACKAGE + "arena.",
            "Replaced by GA2's faster terrain fill. With both, ores and trees went missing."),
        Rule.always(ByePregenMixins.MOD_ID, ByePregenMixins.PACKAGE + "dfc.", "Replaced by GA2's compiled terrain shape."),
        Rule.always(ByePregenMixins.MOD_ID, ByePregenMixins.PACKAGE + "worldgen.biome.", "Replaced by GA2's GPU biomes and faster biome search."),
        // these mixins do jobs of GA2's and have no options of their own, or are on by default
        new Rule(ByePregenMixins.MOD_ID, ByePregenMixins.PACKAGE + "worldgen.noise.", "Replaced by GA2's compiled terrain shape."),
        new Rule(ByePregenMixins.MOD_ID, ByePregenMixins.PACKAGE + "climate.", "Replaced by GA2's exact biome search."),
        new Rule(ByePregenMixins.MOD_ID, ByePregenMixins.PACKAGE + "surface.", "Replaced by GA2's compiled surface rules."),
        // the section cache is only read by ByePregen's feature mixins
        new Rule(ByePregenMixins.MOD_ID, ByePregenMixins.PACKAGE + "feature.", "Replaced by GA2's faster ores, trees and placement checks."),
        new Rule(ByePregenMixins.MOD_ID, ByePregenMixins.PACKAGE + "worldgen.cache.", "Replaced by GA2's faster block reads during generation."),
        // drops every leaf tick made during generation. GA2 only leaves out those that change nothing
        new Rule(ByePregenMixins.MOD_ID, ByePregenMixins.PACKAGE + "worldgen.feature.LeavesBlockWorldgenTickMixin", "Replaced by GA2's exact leaf updates."),
        // saves new chunks from ChunkMap.save's head, past ChunkSerializer.write and GA2's storage hooks
        new Rule(ByePregenMixins.MOD_ID, ByePregenMixins.PACKAGE + "chunkio.", "Replaced by GA2's faster chunk saving and loading."),
        new Rule(ByePregenMixins.MOD_ID, ByePregenMixins.PACKAGE + "postprocess.", "Replaced by GA2's version, which leaves out updates that change nothing."),
        // both go together: the first makes all containers share one lock object, which only works while the second makes locking do nothing
        new Rule(ByePregenMixins.MOD_ID, ByePregenMixins.PACKAGE + "palette.PalettedContainerThreadingDetectorMixin", "Replaced by GA2's lighter block storage locks."),
        new Rule(ByePregenMixins.MOD_ID, ByePregenMixins.PACKAGE + "palette.PalettedContainerNoLithiumMixin", "Replaced by GA2's lighter block storage locks."));

    private static final Map<String, String> CANCELLED = new ConcurrentHashMap<>();
    private static volatile Boolean enabled;
    /** Set once MixinSquared asks about any mixin. Without MixinSquared nothing is taken over. */
    private static volatile boolean consulted;
    private static volatile boolean consultChecked;

    /**
     * Whether GA2 takes {@code mixinClassName} over once its own version of the work is set up. The code that sets it up asks this at mod
     * construction, so a rule's {@code when} does not count here. Mixin asks {@link #shouldCancel} only when the mixin's target class
     * loads, often well into worldgen.
     */
    public static boolean willCancel(String mixinClassName) {
        if (!enabled()) {
            return false;
        }
        for (Rule rule : RULES) {
            if (rule.names(mixinClassName)) {
                return true;
            }
        }
        return false;
    }

    /** Called by MixinSquared for every mixin of every config. */
    public static boolean shouldCancel(List<String> targets, String mixinClassName) {
        consulted = true;
        if (mixinClassName.startsWith("dev.denismasterherobrine.generatoraccelerator2.")) {
            return false;
        }
        Rule rule = rule(mixinClassName, enabled());
        if (rule == null) {
            return false;
        }
        if (mixinClassName.equals(ModernFixMixins.RELEASE_PROTOCHUNKS_MAP)) {
            ProtoDrops.tookOver();
        }
        if (CANCELLED.putIfAbsent(mixinClassName, rule.mod + ": " + rule.reason) == null) {
            LOGGER.info("takeover {}: cancelled {} on {} ({})", rule.mod, mixinClassName, targets, rule.reason);
        }
        return true;
    }

    /** The rule that cancels the mixin, or null. With {@code takeOver} off only the rules marked {@code always} count. */
    @Nullable
    private static Rule rule(String mixinClassName, boolean takeOver) {
        for (Rule rule : RULES) {
            if ((takeOver || rule.always) && rule.matches(mixinClassName)) {
                return rule;
            }
        }
        return null;
    }

    /** Whether a mixin is cancelled with {@code takeOver} on or off (tests). */
    static boolean cancels(String mixinClassName, boolean takeOver) {
        return rule(mixinClassName, takeOver) != null;
    }

    /**
     * Warns once if MixinSquared never asked about a mixin. MixinSquared asks when a mixin's target class loads. By the time a server
     * starts, many targets of GA2's own mixins have loaded. A jar built without the bundled MixinSquared shows up here.
     */
    public static void checkConsulted() {
        if (consultChecked) {
            return;
        }
        consultChecked = true;
        if (enabled() && !consulted) {
            LOGGER.warn("MixinSquared never consulted -> no takeover, other mods' mixins on GA2's code stay and GA2 hooks may stand down");
        }
    }

    /** Cancelled mixin class name to "mod: reason", for {@code /ga2 compat report}. */
    public static Map<String, String> cancelled() {
        return Collections.unmodifiableMap(CANCELLED);
    }

    public static boolean enabled() {
        Boolean e = enabled;
        if (e == null) {
            e = readSwitch("takeOver", "generatoraccelerator2.takeOver");
            enabled = e;
            if (!e) {
                LOGGER.warn("takeover off -> foreign worldgen mixins kept, GA2 hooks may stand down");
            }
        }
        return e;
    }

    /** The config is not loaded yet when mixins apply, so the switch is read from the file directly (default: on). */
    private static boolean readSwitch(String key, String systemProperty) {
        String property = System.getProperty(systemProperty);
        if (property != null) {
            return Boolean.parseBoolean(property);
        }
        try {
            // the folder's file, or an older version's file not moved yet. The move happens when the mod is constructed, after mixins
            Path file = ConfigFiles.existing("compat");
            if (Files.exists(file)) {
                for (String line : Files.readAllLines(file)) {
                    String l = line.trim();
                    int eq = l.indexOf('=');
                    if (eq > 0 && l.substring(0, eq).trim().equals(key)) {
                        return !l.substring(eq + 1).trim().startsWith("false");
                    }
                }
            }
        } catch (Exception e) {
            LOGGER.warn("compat config: read of {} failed -> on", key, e);
        }
        return true;
    }
}
