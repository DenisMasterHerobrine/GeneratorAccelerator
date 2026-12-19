package dev.denismasterherobrine.generatoraccelerator2.compat;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.Notices;
import dev.denismasterherobrine.generatoraccelerator2.dfc.Compat;
import dev.denismasterherobrine.generatoraccelerator2.platform.Platform;
import java.util.List;
import org.slf4j.Logger;

/**
 * Mods that GA2 makes obsolete, or that cause trouble next to it. Each one was checked in its 1.21.1 jar (docs/COMPAT.md).
 *
 * <p>Mods marked {@code inMetadata} are also in the loaders' metadata: {@code discouraged} in {@code neoforge.mods.toml} and
 * {@code conflicts} in {@code fabric.mod.json}. NeoForge shows the reason itself, on its loading warnings screen at every start.
 * Fabric only logs a conflict, without a reason, so GA2 shows the text there once ({@link Notices}). {@code ModNoticesTest}
 * keeps this list and both files the same.
 */
public final class ModNotices {
    private ModNotices() {}

    /**
     * @param text plain sentences for players. NeoForge runs the metadata reason through a message format, so the text must not
     *             contain an apostrophe, a brace or a percent sign.
     */
    public record Entry(String modId, boolean inMetadata, String text) {}

    public static final List<Entry> ENTRIES = List.of(
        // Takeover cancels every Noisium mixin. NoisiumForked has the same mod id and package
        new Entry("noisium", true, "Generator Accelerator 2 generates terrain faster by itself and turns all of Noisium off. You can remove Noisium."),
        // Takeover cancels the noise fill and the biome fill. Only an accessor that nothing calls then stays
        new Entry("zfastnoise", true, "Generator Accelerator 2 generates terrain and biomes faster by itself and turns all of Fast Noise off. "
            + "You can remove Fast Noise."),
        // disableProtoSave (on by default) drops an unfinished chunk with what its neighbours' decoration already placed in it.
        // The unload limit is 20 per tick instead of 200, until 20,000 chunks wait instead of 2,000
        new Entry("smoothchunk", true, "With its default settings, Smooth Chunk Save does not save unfinished chunks. Trees and structures can then be cut off at "
            + "chunk borders. It also unloads chunks slowly, so they can fill the memory during pregeneration. Remove it, or set disableProtoSave to false and "
            + "chunkUnloadLimit to 200 in config/smoothchunk.json."),
        // ByePregen's Arena loses the blocks GA2 writes. Takeover cancels it and everything else GA2 does itself (byepregen.ByePregenMixins)
        new Entry("byepregen", true, "Generator Accelerator 2 and ByePregen speed up the same parts of world generation. With both, ores and trees went "
            + "missing, so Generator Accelerator 2 turns those parts of ByePregen off. You can remove ByePregen, unless you use its optional light "
            + "engine or chunk ticking."),
        new Entry("scalablelux", false, "ScalableLux and Generator Accelerator 2 both speed up light. ScalableLux replaces the light engine, so the light "
            + "speedups of Generator Accelerator 2 do nothing while it is installed. Both mods work together, but you only need one of them for light."));

    /** Logs the notice of every listed mod that is loaded, and queues those the loader does not show itself. */
    public static void post() {
        Logger logger = Ga2Log.get("Compat");
        for (Entry e : ENTRIES) {
            if (!Compat.isLoaded(e.modId())) {
                continue;
            }
            logger.warn(e.text());
            if (!e.inMetadata() || !Platform.isNeoForge()) {
                Notices.post(e.text());
            }
        }
    }
}
