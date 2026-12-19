package dev.denismasterherobrine.generatoraccelerator2.compat;

import java.util.List;
import java.util.Set;
import dev.denismasterherobrine.generatoraccelerator2.dfc.Compat;

/**
 * Other mods' changes to {@code ChunkSerializer.read} that leave the section, palette and tick list tags of a loaded chunk
 * alone. Results prepared from those tags on the worker pool ({@code storage.LoadPrep}) therefore still match what
 * {@code read} would make ({@link HookTargets#STORAGE_LOAD_PREP_UNCHANGED}). Each mixin was checked in its bytecode:
 * <ul>
 * <li>Tectonic ({@code ChunkDataMixin}, at the head of {@code read}): applies in the overworld, to chunks of some statuses
 * saved before Tectonic's blending version. It adds a {@code blending_data} compound to the chunk's root tag and removes
 * {@code Heightmaps} and {@code isLightOn} from the root tag. {@code read} then primes the heightmaps itself, as it does
 * without GA2. Tectonic only reads the section list. Tectonic's other handler changes {@code write}.</li>
 * <li>Confluence ({@code ChunkSerializerMixin}, at each {@code PoiManager.checkConsistencyWithBlocks} call): reads
 * Confluence's own {@code backup_biome} entry of the section tag. It sets that biome on the section object that
 * {@code read} just made. A prepared section is that same object. Since 1.2.9 the change sits in Confluence's library and copies the
 * section's own biomes when the entry is missing.</li>
 * <li>CorgiLib and Oh The Trees You'll Grow ({@code MixinChunkSerializer}, at the return of {@code read}): each reads its
 * own compounds of the root tag into the chunk's scheduled random ticks.</li>
 * <li>Architectury ({@code MixinChunkSerializer}). On NeoForge, at the head of {@code read} and on the argument of the second event
 * post: keeps the level in a thread local and attaches the level to NeoForge's {@code ChunkDataEvent.Load}. On Fabric, at the return
 * of {@code read}: posts Architectury's own load event with the chunk and its tag. No tag is touched.</li>
 * <li>Leaves Be Gone ({@code ChunkSerializerMixin}, on the chunk's first store in {@code read}): reads its own list of the root tag
 * into the chunk's random block ticks. Leaves Be Gone's other handler adds that list in {@code write}.</li>
 * <li>ScalableLux (Starlight's {@code ChunkSerializerMixin}, at the return of {@code read}): reads the light arrays of the section
 * tags into ScalableLux's own light storage, without changing any tag.</li>
 * <li>Cardinal Components ({@code MixinChunkSerializer}, at the return of {@code read}, read in 6.1.3): reads its own components
 * of the chunk from the root tag. Its other handler adds them to the tag in {@code write}.</li>
 * <li>Data Anchor ({@code ChunkSerializerMixin}, at the return of {@code read}): reads its own {@code TrackedData} compound of the
 * root tag into the chunk. Its other handler adds that compound in {@code write}.</li>
 * </ul>
 * Contains no Minecraft types, because the mixin plugin loads it.
 */
public final class ChunkLoadMixins {
    private ChunkLoadMixins() {}

    public static final String TECTONIC_ID = "tectonic";
    public static final String TECTONIC = "dev.worldgen.tectonic.mixin.ChunkDataMixin";
    public static final String CONFLUENCE_ID = "confluence";
    public static final String CONFLUENCE = "org.confluence.mod.mixin.chunk.ChunkSerializerMixin";
    /** Confluence's library, a mod of its own inside Confluence's jar. */
    public static final String CONFLUENCE_LIB_ID = "confluence_magic_lib";
    public static final String CONFLUENCE_LIB = "org.confluence.lib.mixin.chunk.ChunkSerializerMixin";
    public static final String CORGILIB_ID = "corgilib";
    public static final String CORGILIB = "corgitaco.corgilib.mixin.chunk.MixinChunkSerializer";
    public static final String OTTYG_ID = "ohthetreesyoullgrow";
    public static final String OTTYG = "dev.corgitaco.ohthetreesyoullgrow.mixin.chunk.MixinChunkSerializer";
    public static final String ARCHITECTURY_ID = "architectury";
    public static final String ARCHITECTURY_NEOFORGE = "dev.architectury.mixin.forge.neoforge.MixinChunkSerializer";
    public static final String ARCHITECTURY_FABRIC = "dev.architectury.mixin.fabric.MixinChunkSerializer";
    public static final String LEAVES_BE_GONE_ID = "leavesbegone";
    public static final String LEAVES_BE_GONE = "fuzs.leavesbegone.mixin.ChunkSerializerMixin";
    public static final String SCALABLELUX_ID = "scalablelux";
    public static final String SCALABLELUX = "ca.spottedleaf.starlight.mixin.common.world.ChunkSerializerMixin";
    public static final String CARDINAL_COMPONENTS_ID = "cardinal-components-chunk";
    public static final String CARDINAL_COMPONENTS = "org.ladysnake.cca.mixin.chunk.common.MixinChunkSerializer";
    public static final String DATA_ANCHOR_ID = "dataanchor";
    public static final String DATA_ANCHOR = "dev.corgitaco.dataanchor.mixin.ChunkSerializerMixin";

    private static final String WHAT = "This mod's chunk save and load changes still work. "
        + "They do not touch the block or tick data GA2 prepares, so faster chunk loading stays on.";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(TECTONIC_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, TECTONIC, Set.of("tectonic$read", "tectonic$write"), WHAT),
        new KnownMixins.Entry(CONFLUENCE_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, CONFLUENCE, Set.of("read", "write", "lambda$read$0"), WHAT),
        new KnownMixins.Entry(CONFLUENCE_LIB_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, CONFLUENCE_LIB, Set.of("read", "write", "lambda$read$0"), WHAT),
        new KnownMixins.Entry(CORGILIB_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, CORGILIB, Set.of("readScheduledRandomTicks", "writeScheduledRandomTicks"), WHAT),
        new KnownMixins.Entry(OTTYG_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, OTTYG, Set.of("readScheduledRandomTicks", "writeScheduledRandomTicks"), WHAT),
        new KnownMixins.Entry(ARCHITECTURY_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, ARCHITECTURY_NEOFORGE, Set.of("read", "modifyProtoChunkLevel"), WHAT),
        new KnownMixins.Entry(ARCHITECTURY_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, ARCHITECTURY_FABRIC, Set.of("load"), WHAT),
        new KnownMixins.Entry(LEAVES_BE_GONE_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, LEAVES_BE_GONE, Set.of("leavesbegone$read", "leavesbegone$write"), WHAT),
        new KnownMixins.Entry(SCALABLELUX_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, SCALABLELUX, Set.of("saveLightHook", "loadLightHook"), WHAT),
        new KnownMixins.Entry(CARDINAL_COMPONENTS_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, CARDINAL_COMPONENTS, Set.of("deserialize", "serialize"), WHAT),
        // the handlers are dataAnchor$read and dataAnchor$write
        new KnownMixins.Entry(DATA_ANCHOR_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, DATA_ANCHOR, Set.of("read", "write"), WHAT));

    /** None of these mixins needs setup. The prepared parts are used as they are. */
    public static void register() {
        for (KnownMixins.Entry e : ENTRIES) {
            if (Compat.isLoaded(e.modId())) {
                CompatAdapters.register(e.hook(), e.mixin(), () -> true);
            }
        }
    }
}
