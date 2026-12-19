package dev.denismasterherobrine.generatoraccelerator2.compat;

import java.util.List;
import java.util.Set;
import dev.denismasterherobrine.generatoraccelerator2.dfc.Compat;

/**
 * Other mods' changes to {@code ChunkSerializer.read} that leave the section, palette and tick list tags of a loaded chunk
 * alone. Results prepared from those tags on the worker pool ({@code storage.LoadPrep}) therefore still match what
 * {@code read} would make ({@link HookTargets#STORAGE_LOAD_PREP_UNCHANGED}). Each mixin was checked in its bytecode:
 * <ul>
 * <li>Tectonic ({@code ChunkSerializerMixin}, at the head of {@code read}): applies in the overworld, to chunks of some statuses
 * saved before Tectonic's blending version. It adds a {@code blending_data} compound to the chunk's root tag and removes
 * {@code Heightmaps} and {@code isLightOn} from the root tag. {@code read} then primes the heightmaps itself, as it does
 * without GA2. Tectonic only reads the section list. Tectonic's other handler changes {@code write}.</li>
 * <li>Confluence ({@code ChunkSerializerMixin}, at each {@code PoiManager.checkConsistencyWithBlocks} call): reads
 * Confluence's own {@code backup_biome} entry of the section tag. It sets that biome on the section object that
 * {@code read} just made. A prepared section is that same object. Since 1.2.9 the change sits in Confluence's library and copies the
 * section's own biomes when the entry is missing.</li>
 * <li>CorgiLib and Oh The Trees You'll Grow ({@code MixinChunkSerializer}, at the return of {@code read}): each reads its
 * own compounds of the root tag into the chunk's scheduled random ticks. Oh The Trees You'll Grow also marks the chunk unsaved when
 * the parse dropped ticks of an older version ({@link #OTTYG_REGION}). The mark makes the save rewrite the chunk.</li>
 * <li>Architectury ({@code MixinChunkSerializer}). On Forge, at the head of {@code read} and on the argument of the second event
 * post: keeps the level in a thread local and attaches the level to Forge's {@code ChunkDataEvent.Load}. On Fabric, at the return
 * of {@code read}: posts Architectury's own load event with the chunk and its tag. No tag is touched.</li>
 * <li>Leaves Be Gone ({@code ChunkSerializerMixin}, on the chunk's first store in {@code read}): reads its own list of the root tag
 * into the chunk's random block ticks. Leaves Be Gone's other handler adds that list in {@code write}.</li>
 * <li>Starlight ({@code ChunkSerializerMixin}, at the return of {@code read}): reads the light arrays of the section tags into
 * Starlight's own light storage, without changing any tag.</li>
 * <li>Cardinal Components ({@code MixinChunkSerializer}, at the return of {@code read}, read in 5.2.3): reads its own components
 * of the chunk from the root tag. Its other handler adds them to the tag in {@code write}.</li>
 * <li>Data Anchor ({@code ChunkSerializerMixin}, at the return of {@code read}): reads its own {@code TrackedData} compound of the
 * root tag into the chunk. Its other handler adds that compound in {@code write}.</li>
 * </ul>
 * Contains no Minecraft types, because the mixin plugin loads it.
 */
public final class ChunkLoadMixins {
    private ChunkLoadMixins() {}

    public static final String TECTONIC_ID = "tectonic";
    public static final String TECTONIC = "dev.worldgen.tectonic.mixin.ChunkSerializerMixin";
    public static final String CONFLUENCE_ID = "confluence";
    public static final String CONFLUENCE = "org.confluence.mod.mixin.chunk.ChunkSerializerMixin";
    /** Confluence's library, a mod of its own inside Confluence's jar. */
    public static final String CONFLUENCE_LIB_ID = "confluence_magic_lib";
    public static final String CONFLUENCE_LIB = "org.confluence.lib.mixin.chunk.ChunkSerializerMixin";
    public static final String CORGILIB_ID = "corgilib";
    public static final String CORGILIB = "corgitaco.corgilib.mixin.chunk.MixinChunkSerializer";
    public static final String OTTYG_ID = "ohthetreesyoullgrow";
    public static final String OTTYG = "dev.corgitaco.ohthetreesyoullgrow.mixin.chunk.MixinChunkSerializer";
    /**
     * Replaces the parse in {@code RegionFileStorage.read}: the tag without the scheduled ticks an older version saved. GA2's parallel
     * read parses with the mod's handler ({@code compat.ohthetrees.OhTheTreesReads}). It keeps nothing between two chunks.
     */
    public static final String OTTYG_REGION = "dev.corgitaco.ohthetreesyoullgrow.mixin.chunk.MixinRegionFileStorage";
    public static final String ARCHITECTURY_ID = "architectury";
    public static final String ARCHITECTURY_FORGE = "dev.architectury.mixin.forge.MixinChunkSerializer";
    public static final String ARCHITECTURY_FABRIC = "dev.architectury.mixin.fabric.MixinChunkSerializer";
    public static final String LEAVES_BE_GONE_ID = "leavesbegone";
    public static final String LEAVES_BE_GONE = "fuzs.leavesbegone.mixin.ChunkSerializerMixin";
    public static final String STARLIGHT_ID = "starlight";
    public static final String STARLIGHT = "ca.spottedleaf.starlight.mixin.common.world.ChunkSerializerMixin";
    public static final String CARDINAL_COMPONENTS_ID = "cardinal-components-chunk";
    public static final String CARDINAL_COMPONENTS = "dev.onyxstudios.cca.mixin.chunk.common.MixinChunkSerializer";
    public static final String DATA_ANCHOR_ID = "dataanchor";
    public static final String DATA_ANCHOR = "dev.corgitaco.dataanchor.mixin.ChunkSerializerMixin";

    private static final String WHAT = "This mod's chunk save and load changes still work. "
        + "They do not touch the block or tick data GA2 prepares, so faster chunk loading stays on.";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(TECTONIC_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, TECTONIC, Set.of("tectonic$read", "tectonic$write"), WHAT),
        new KnownMixins.Entry(CONFLUENCE_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, CONFLUENCE, Set.of("read", "write", "lambda$read$0"), WHAT),
        new KnownMixins.Entry(CONFLUENCE_LIB_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, CONFLUENCE_LIB, Set.of("read", "write", "lambda$read$0"), WHAT),
        new KnownMixins.Entry(CORGILIB_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, CORGILIB, Set.of("readScheduledRandomTicks", "writeScheduledRandomTicks"), WHAT),
        new KnownMixins.Entry(OTTYG_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, OTTYG, Set.of("readScheduledRandomTicks", "writeScheduledRandomTicks", "markLegacyTicksStripped"), WHAT),
        new KnownMixins.Entry(OTTYG_ID, HookTargets.STORAGE_PARALLEL_READ, OTTYG_REGION, Set.of("readSkippingLegacyTicks"),
            "Oh The Trees You'll Grow still drops old saved ticks from chunks. GA2 parses chunks with its code on several threads."),
        new KnownMixins.Entry(ARCHITECTURY_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, ARCHITECTURY_FORGE, Set.of("read", "modifyProtoChunkLevel"), WHAT),
        new KnownMixins.Entry(ARCHITECTURY_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, ARCHITECTURY_FABRIC, Set.of("load"), WHAT),
        new KnownMixins.Entry(LEAVES_BE_GONE_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, LEAVES_BE_GONE, Set.of("leavesbegone$read", "leavesbegone$write"), WHAT),
        new KnownMixins.Entry(STARLIGHT_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, STARLIGHT, Set.of("saveLightHook", "loadLightHook"), WHAT),
        new KnownMixins.Entry(CARDINAL_COMPONENTS_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, CARDINAL_COMPONENTS, Set.of("deserialize", "serialize"), WHAT),
        // the handlers are dataAnchor$read and dataAnchor$write
        new KnownMixins.Entry(DATA_ANCHOR_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, DATA_ANCHOR, Set.of("read", "write"), WHAT));

    /** The changes to {@code ChunkSerializer.read} need no setup. The prepared parts are used as they are. */
    public static void register() {
        for (KnownMixins.Entry e : ENTRIES) {
            if (e.hook().equals(HookTargets.STORAGE_LOAD_PREP_UNCHANGED) && Compat.isLoaded(e.modId())) {
                CompatAdapters.register(e.hook(), e.mixin(), () -> true);
            }
        }
    }
}
