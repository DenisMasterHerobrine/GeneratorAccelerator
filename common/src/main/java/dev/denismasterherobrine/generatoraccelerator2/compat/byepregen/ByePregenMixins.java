package dev.denismasterherobrine.generatoraccelerator2.compat.byepregen;

import dev.denismasterherobrine.generatoraccelerator2.compat.CompatAdapters;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.List;
import java.util.Set;

/**
 * ByePregen's mixins ({@link KnownMixins} and the takeover rules). Contains no Minecraft types, because the mixin plugin reads it.
 *
 * <p>ByePregen's Arena gives every new chunk a subclass of {@code PalettedContainer} that keeps the blocks in storage of its own. The
 * {@code data} field GA2 reads and writes is one dummy shared by all of them. GA2's ores and trees went there and were lost. No method
 * of {@code PalettedContainer} changes, so no hook notices. The Arena mixins are therefore cancelled even with {@code takeOver = false}.
 *
 * <p>Kept: the accessors and raw id lookups (nothing but added interfaces), and ByePregen's optional light engine and chunk ticking.
 * None of the kept code casts to an interface of a cancelled mixin.
 */
public final class ByePregenMixins {
    private ByePregenMixins() {}

    public static final String MOD_ID = "byepregen";
    public static final String PACKAGE = "com.moepus.byepregen.mixin.";

    /** On the server thread's part of {@code ServerChunkCache.getChunk}: a full chunk that is there already is returned without waiting. */
    public static final String READY_CHUNK = PACKAGE + "server.chunk.ServerChunkCacheReadyChunkMixin";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, HookTargets.CHUNK_PRESENT_OFF_THREAD, READY_CHUNK, Set.of("testReadyLevelChunk", "returnReadyLevelChunk"),
            "ByePregen still hands out finished chunks quickly on the server thread. Generator Accelerator 2 does it for the other threads."));

    /** Nothing to set up: ByePregen's answer runs on the server thread only, GA2's off it. */
    public static void register() {
        CompatAdapters.register(HookTargets.CHUNK_PRESENT_OFF_THREAD, READY_CHUNK, () -> true);
    }
}
