package dev.denismasterherobrine.generatoraccelerator2.compat;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.Notices;
import dev.denismasterherobrine.generatoraccelerator2.dfc.Compat;
import dev.denismasterherobrine.generatoraccelerator2.platform.Platform;
import java.util.List;
import org.slf4j.Logger;

/**
 * Mods that GA2 makes obsolete, or that cause trouble next to it (docs/COMPAT.md).
 *
 * <p>Mods marked {@code inMetadata} are also {@code conflicts} in {@code fabric.mod.json}. Fabric only logs a conflict, without a
 * reason, and Forge's {@code mods.toml} has no such entry for 1.20.1. GA2 shows the text itself, once ({@link Notices}).
 * {@code ModNoticesTest} keeps this list and that file the same.
 */
public final class ModNotices {
    private ModNotices() {}

    /**
     * @param text plain sentences for players, without an apostrophe, a brace or a percent sign: loaders run such texts through a
     *             message format
     */
    public record Entry(String modId, boolean inMetadata, String text) {}

    public static final List<Entry> ENTRIES = List.of(
        // Takeover cancels every Noisium mixin. NoisiumForked has the same mod id and package
        new Entry("noisium", true, "Generator Accelerator 2 generates terrain faster by itself and turns all of Noisium off. You can remove Noisium."),
        // Takeover cancels the noise fill and the biome fill. Only an accessor that nothing calls then stays
        new Entry("zfastnoise", true, "Generator Accelerator 2 generates terrain and biomes faster by itself and turns all of Fast Noise off. "
            + "You can remove Fast Noise."),
        // disableProtoSave (on by default) drops an unfinished chunk with what its neighbours' decoration already placed in it.
        // The unload limit is 20 per tick instead of 200. Version 3 has neither (#applies)
        new Entry("smoothchunk", true, "With its default settings, Smooth Chunk Save does not save unfinished chunks. Trees and structures can then be cut off at "
            + "chunk borders. It also unloads chunks slowly, so they can fill the memory during pregeneration. Remove it, or set disableProtoSave to false and "
            + "chunkUnloadLimit to 200 in config/smoothchunk.json."),
        // ByePregen's Arena loses the blocks GA2 writes. Takeover cancels it and everything else GA2 does itself (byepregen.ByePregenMixins)
        new Entry("byepregen", true, "Generator Accelerator 2 and ByePregen speed up the same parts of world generation. With both, ores and trees went "
            + "missing, so Generator Accelerator 2 turns those parts of ByePregen off. You can remove ByePregen, unless you use its optional light "
            + "engine or chunk ticking."),
        new Entry("starlight", false, "Starlight and Generator Accelerator 2 both speed up light. Starlight replaces the light engine, so the light "
            + "speedups of Generator Accelerator 2 do nothing while it is installed. Both mods work together, but you only need one of them for light."),
        new Entry("scalablelux", false, "ScalableLux and Generator Accelerator 2 both speed up light. ScalableLux replaces the light engine, so the light "
            + "speedups of Generator Accelerator 2 do nothing while it is installed. Both mods work together, but you only need one of them for light."));

    /** Whether the entry's text is true of the loaded version of the mod. */
    static boolean applies(Entry e, String version) {
        return !e.modId().equals("smoothchunk") || !version.startsWith("3.") && !version.startsWith("1.20.1-3.");
    }

    private static String version(String modId) {
        for (Platform.ModEntry mod : Platform.mods()) {
            if (mod.id().equals(modId)) {
                return mod.version();
            }
        }
        return "";
    }

    /** Logs the notice of every listed mod that is loaded, and queues it for the loader's screen. */
    public static void post() {
        Logger logger = Ga2Log.get("Compat");
        for (Entry e : ENTRIES) {
            if (Compat.isLoaded(e.modId()) && applies(e, version(e.modId()))) {
                logger.warn(e.text());
                Notices.post(e.text());
            }
        }
    }
}
