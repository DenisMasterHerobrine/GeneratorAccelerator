package dev.denismasterherobrine.generatoraccelerator2.compat.lithium;

import dev.denismasterherobrine.generatoraccelerator2.compat.CompatAdapters;
import dev.denismasterherobrine.generatoraccelerator2.compat.FeatureTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import dev.denismasterherobrine.generatoraccelerator2.platform.Names;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Lithium mixins that GA2 handles ({@link KnownMixins}). Overwritten methods are named as the game runs them: Mojang's names on
 * NeoForge, intermediary ones on Fabric. Read in Lithium 0.15.4. Contains no Minecraft types, because the mixin plugin reads it.
 */
public final class LithiumMixins {
    private LithiumMixins() {}

    public static final String MOD_ID = "lithium";
    /**
     * In {@code LevelChunkSection.setBlockState(x, y, z, state)}, redirects the call of the locking form to the form without
     * the container's thread check. GA2's exact writer makes that same call in place of the method.
     */
    public static final String NO_LOCKING = "net.caffeinemc.mods.lithium.mixin.chunk.no_locking.LevelChunkSectionMixin";

    /**
     * Lithium's {@code world.temperature_cache}. It overwrites {@code Biome.getTemperature} to return
     * {@code getHeightAdjustedTemperature} without vanilla's per-thread cache of that value. ModernFix's
     * {@code remove_biome_temperature_cache} does the same. Every temperature therefore stays vanilla's. GA2's GPU surface
     * computes the height-adjusted temperature itself, and it stays exact because the values match.
     */
    public static final String TEMPERATURE = "net.caffeinemc.mods.lithium.mixin.world.temperature_cache.BiomeMixin";
    private static final Set<String> GET_TEMPERATURE = Set.of(KnownMixins.overwrite("getTemperature"), KnownMixins.overwrite("method_21740"));

    /**
     * Lithium's {@code world.chunk_ticking.spread_ice}: redirects in {@code Biome.shouldFreeze} that read the fluid once. GA2's snow
     * and freeze path only leaves out columns too warm to freeze, which {@code shouldFreeze} turns away before those redirects.
     */
    public static final String SPREAD_ICE = "net.caffeinemc.mods.lithium.mixin.world.chunk_ticking.spread_ice.BiomeMixin";
    private static final Set<String> SPREAD_ICE_HANDLERS = Set.of("getNull", "skipFluidCheck", "fluidCheckAndGetBlock");

    /** Lithium's {@code block.flatten_states}: {@code FluidState.isEmpty} from a field. GA2's version caches the same answer. */
    public static final String FLATTEN_STATES = "net.caffeinemc.mods.lithium.mixin.block.flatten_states.FluidStateMixin";
    private static final Set<String> IS_EMPTY = Set.of(KnownMixins.overwrite("isEmpty"), KnownMixins.overwrite("method_15769"));

    /** Lithium's {@code shapes.blockstate_cache}: {@code Block.isShapeFullBlock} from a lossy table. GA2's version keeps the same answer on the shape. */
    public static final String BLOCKSTATE_CACHE = "net.caffeinemc.mods.lithium.mixin.shapes.blockstate_cache.BlockMixin";
    private static final Set<String> IS_SHAPE_FULL_BLOCK = Set.of(KnownMixins.overwrite("isShapeFullBlock"), KnownMixins.overwrite("method_9614"));

    /**
     * Lithium's {@code world.chunk_access}: an overwrite of {@code ServerChunkCache.getChunk(x, z, status, load)} with its own
     * cache of the last chunks asked on the server thread. Off the server thread it hands the call to the server thread as
     * vanilla does. GA2's callback at the head of the method still answers a chunk that already has the status first.
     */
    public static final String CHUNK_ACCESS = "net.caffeinemc.mods.lithium.mixin.world.chunk_access.ServerChunkCacheMixin";
    /** The overwritten {@code getChunk} by its runtime name, and the overwrite's own methods it calls. */
    private static final Set<String> GET_CHUNK = Set.of(KnownMixins.overwrite("getChunk"), KnownMixins.overwrite("method_12121"),
        KnownMixins.overwrite("getChunkOffThread"), KnownMixins.overwrite("getChunkBlocking"), KnownMixins.overwrite("createChunkLoadTicket"),
        KnownMixins.overwrite("addToCache"), KnownMixins.overwrite("createCacheKey"), "getChunkOffThread$0");

    /**
     * Lithium's {@code chunk.no_locking} for containers: {@code PalettedContainer.acquire} and {@code release} do nothing. Those
     * only detect misuse from two threads, and GA2's packet preparation writes each container from one thread.
     */
    public static final String NO_LOCKING_CONTAINER = "net.caffeinemc.mods.lithium.mixin.chunk.no_locking.PalettedContainerMixin";
    private static final Set<String> ACQUIRE_RELEASE = Set.of(KnownMixins.overwrite("acquire"), KnownMixins.overwrite("release"),
        KnownMixins.overwrite("method_12334"), KnownMixins.overwrite("method_12335"));

    /**
     * Lithium's {@code util.block_tracking}: a callback in {@code LevelChunkSection.setBlockState} that keeps the section's block
     * counters up to date, while they are filled. GA2's noise fill writes a section's palette at once and then sets the counters
     * to what Lithium would have reached ({@link LithiumSections}).
     */
    public static final String BLOCK_TRACKING = "net.caffeinemc.mods.lithium.mixin.util.block_tracking.LevelChunkSectionMixin";

    /**
     * Lithium's {@code world.chunk_ticking.random_block_ticking}, on by default since 0.24: a second callback in
     * {@code LevelChunkSection.setBlockState}, which keeps the randomly ticking blocks per 248 blocks. Random ticks find their block by
     * it. GA2's fill sets it along with the counters ({@link LithiumSections}).
     */
    public static final String RANDOM_TICKS = "net.caffeinemc.mods.lithium.mixin.world.chunk_ticking.random_block_ticking.LevelChunkSectionMixin";

    /**
     * Lithium's {@code block.fluid.flow}: its own search for the directions a fluid spreads to, with vanilla's result, and a cheaper sign
     * test. GA2 leaves out the tick of a water or lava source held in by sources of its own fluid and walls ({@code fluid.StillWater}).
     * Lithium's search turns a side with a source or a wall away as vanilla's does ({@code canMaybePassThrough}). Nothing spreads there
     * with Lithium either. A source never asks the hole test below it.
     */
    public static final String FLUID_FLOW = "net.caffeinemc.mods.lithium.mixin.block.fluid.flow.FlowingFluidMixin";
    private static final Set<String> FLUID_FLOW_HANDLERS = Set.of("getSpread", "isSign", KnownMixins.overwrite("canPassThrough"),
        KnownMixins.overwrite("isWaterHole"));

    /**
     * Lithium's {@code block.hopper}: a callback at the head of {@code BlockBehaviour.updateShape}. It does nothing except for a hopper
     * next to a composter, where it drops what the hopper remembers about its neighbours. GA2 only leaves updates out while a chunk is
     * generated or before its first tick, when no hopper remembers anything.
     */
    public static final String SHAPE_UPDATES = "net.caffeinemc.mods.lithium.mixin.block.hopper.BlockBehaviourMixin";

    /**
     * Lithium's {@code gen.cached_generator_settings}: an overwrite of {@code NoiseBasedChunkGenerator.getSeaLevel} that remembers the
     * settings' sea level. The noise fill reads the same value.
     */
    public static final String SEA_LEVEL = "net.caffeinemc.mods.lithium.mixin.gen.cached_generator_settings.NoiseBasedChunkGeneratorMixin";

    /**
     * Lithium's {@code world.block_entity_ticking.sleeping.sculk_catalyst}: a callback at the return of {@code SculkSpreader.addCursors}
     * that wakes a placed catalyst. The spreader of a generated sculk patch has no listener.
     */
    public static final String SCULK_CURSORS = "net.caffeinemc.mods.lithium.mixin.world.block_entity_ticking.sleeping.sculk_catalyst.SculkSpreaderMixin";

    /** The handlers of the two callbacks in {@code setBlockState}. */
    static final String TRACK_COUNTS = "updateFlagCounters";
    static final String TRACK_TICKS = "updateRandomTickableBlockCounts";

    /** The signature GA2's section write calls Lithium's callbacks with (Mojang names). */
    private static final String TRACKER_DESC = "(IIILnet/minecraft/world/level/block/state/BlockState;ZLorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;"
        + "Lnet/minecraft/world/level/block/state/BlockState;)V";

    /**
     * False when {@code target} has one of Lithium's two callbacks with another signature than GA2's section write calls. GA2's body
     * replaces vanilla's, and with it the callback's call ({@code LithiumSections.afterSwap}), so it then stays out.
     */
    public static boolean overwriteCallsFit(ClassNode target) {
        for (MethodNode m : target.methods) {
            if ((m.name.endsWith("$" + TRACK_COUNTS) || m.name.endsWith("$" + TRACK_TICKS)) && !Names.mojangDesc(m.desc).equals(TRACKER_DESC)) {
                return false;
            }
        }
        return true;
    }

    private static final String COUNTERS = "Lithium's block counters stay right. GA2 writes new terrain at once and sets the counters along with it.";
    private static final String TRACKING = "Lithium's block counters stay right. GA2's own block write calls Lithium's counter update where vanilla's does.";
    private static final String TICKS_WRITTEN = "Lithium's faster random ticks still work. GA2 writes new terrain at once and sets Lithium's tick data along with it.";
    private static final String TICKS_TRACKED = "Lithium's faster random ticks still work. GA2's own block write calls Lithium's update where vanilla's does.";
    private static final String CHUNKS = "Lithium's faster chunk lookups still work. GA2 still answers a chunk another thread asks for at once when it is there.";
    private static final String ICE = "Lithium's faster ice check still works. GA2 still skips columns too warm to freeze, which never reach it.";
    private static final String EMPTY = "Fluid emptiness is cached by GA2 instead of Lithium. The answers are the same.";
    private static final String SHAPES = "Full block shapes are cached by GA2 instead of Lithium. The answers are the same.";
    private static final String FLOW = "Lithium's faster fluid flow still works. GA2 only leaves alone water and lava that cannot flow anywhere.";
    private static final String HOPPERS = "Lithium's faster hoppers still work. GA2 only skips block updates in new terrain, before any hopper runs.";
    private static final String LOCKS = "Lithium's lock-free block containers still work. GA2 prepares chunk packets from one thread per container.";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, HookTargets.SECTION_WRITE_UNLOCKED, NO_LOCKING, Set.of("setBlockStateNoLocking"),
            "Lithium's faster block writes still work. GA2's own block writer makes the same call."),
        new KnownMixins.Entry(MOD_ID, HookTargets.GPU_SURFACE, TEMPERATURE, GET_TEMPERATURE,
            "Lithium's biome temperature change still works. It gives the same values, so GA2's GPU surface stays exact."),
        new KnownMixins.Entry(MOD_ID, FeatureTargets.compatKey("climate"), TEMPERATURE, GET_TEMPERATURE,
            "Lithium's biome temperature change still works. It gives the same values, so GA2 still skips columns too warm to freeze."),
        new KnownMixins.Entry(MOD_ID, FeatureTargets.compatKey("climate"), SPREAD_ICE, SPREAD_ICE_HANDLERS, ICE),
        new KnownMixins.Entry(MOD_ID, HookTargets.FLUID_EMPTY, FLATTEN_STATES, IS_EMPTY, EMPTY),
        new KnownMixins.Entry(MOD_ID, HookTargets.FULL_BLOCK_SHAPE, BLOCKSTATE_CACHE, IS_SHAPE_FULL_BLOCK, SHAPES),
        new KnownMixins.Entry(MOD_ID, HookTargets.CHUNK_PRESENT_OFF_THREAD, CHUNK_ACCESS, GET_CHUNK, CHUNKS),
        new KnownMixins.Entry(MOD_ID, HookTargets.CHUNK_PACKET_PREP, NO_LOCKING_CONTAINER, ACQUIRE_RELEASE, LOCKS),
        new KnownMixins.Entry(MOD_ID, HookTargets.FLUID_POST_PROCESS, FLUID_FLOW, FLUID_FLOW_HANDLERS, FLOW),
        new KnownMixins.Entry(MOD_ID, FeatureTargets.compatKey("treeLeaves"), SHAPE_UPDATES, Set.of("notifyOnShapeUpdate"), HOPPERS),
        new KnownMixins.Entry(MOD_ID, HookTargets.POST_PROCESS_SHAPES, SHAPE_UPDATES, Set.of("notifyOnShapeUpdate"), HOPPERS),
        new KnownMixins.Entry(MOD_ID, HookTargets.NOISE_FILL, SEA_LEVEL, Set.of(KnownMixins.overwrite("getSeaLevel")),
            "Lithium's remembered sea level still works. GA2's terrain fill gets the same value from it."),
        new KnownMixins.Entry(MOD_ID, FeatureTargets.compatKey("sculk"), SCULK_CURSORS, Set.of("listenToCursorAddition"),
            "Lithium's sleeping sculk catalysts still wake up. GA2's faster sculk patches only run while the world is generated."),
        new KnownMixins.Entry(MOD_ID, HookTargets.NOISE_SECTION_WRITES, BLOCK_TRACKING, Set.of(TRACK_COUNTS), COUNTERS),
        new KnownMixins.Entry(MOD_ID, HookTargets.SECTION_WRITE, BLOCK_TRACKING, Set.of(TRACK_COUNTS), TRACKING),
        new KnownMixins.Entry(MOD_ID, HookTargets.NOISE_SECTION_WRITES, RANDOM_TICKS, Set.of(TRACK_TICKS), TICKS_WRITTEN),
        new KnownMixins.Entry(MOD_ID, HookTargets.SECTION_WRITE, RANDOM_TICKS, Set.of(TRACK_TICKS), TICKS_TRACKED));

    /**
     * GA2's writer makes the same call that Lithium's redirect makes, and the other answers are the same as GA2's. The noise fill needs
     * Lithium's data to be found, GA2's own section write needs Lithium's callbacks.
     */
    public static void register() {
        for (KnownMixins.Entry e : ENTRIES) {
            boolean ticks = e.mixin().equals(RANDOM_TICKS);
            BooleanSupplier ready = e.hook().equals(HookTargets.NOISE_SECTION_WRITES) ? (ticks ? LithiumSections::ticksTracked : LithiumSections::tracked)
                : e.hook().equals(HookTargets.SECTION_WRITE) ? (ticks ? LithiumSections::tickTrackerFound : LithiumSections::trackerFound) : () -> true;
            CompatAdapters.register(e.hook(), e.mixin(), ready);
        }
    }
}