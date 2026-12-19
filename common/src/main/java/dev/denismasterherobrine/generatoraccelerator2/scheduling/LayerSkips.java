package dev.denismasterherobrine.generatoraccelerator2.scheduling;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import java.util.Locale;

/**
 * A generation task's layer leaves out the chunks that already have the layer's status.
 *
 * <p>A chunk request makes a task that walks the statuses in order. For each status it visits every chunk within the status'
 * radius of the request ({@code ChunkGenerationTask.scheduleLayer}): 23 by 23 chunks for the first two statuses of a full
 * chunk, 1,252 visits over all twelve. A pregenerator's next request lies one chunk beside the last, so nearly every visited
 * chunk has the status already. Vanilla still reads the chunk's saved status (the holder's first future, its result, the chunk,
 * for a loaded full chunk the chunk it wraps), tries to start the step on the holder (an atomic compare and exchange that fails)
 * and then finds the status' finished future. That walk was a fifth of the chunk scheduling thread's time in a profiled
 * pregeneration (Dec 2026).
 *
 * <p>Here a chunk whose future for the status is finished with a chunk, and whose holder still allows the status, is answered
 * at once: {@code GenerationChunkHolder.getChunkIfPresent}. For such a chunk vanilla's call returns true and changes nothing: the
 * saved status is not before the layer's status, so no generation is asked for, the step is not started a second time, and the
 * finished future's result is a chunk. Every other chunk takes vanilla's call.
 * {@code -Dgeneratoraccelerator2.layerSkips=false} turns it off, as does another mod's change to the call or to what it reads
 * ({@link HookTargets#LAYER_SKIPS}).
 */
public final class LayerSkips {
    private LayerSkips() {}

    private static final boolean SWITCH = !"false".equals(System.getProperty("generatoraccelerator2.layerSkips"));
    private static final HookTargets.Hook HOOK = HookTargets.hook(HookTargets.LAYER_SKIPS);

    /** Counted without a lock by each dimension's scheduling thread, so about right. */
    private static long skipped;
    private static long asked;

    public static boolean on() {
        return SWITCH && HOOK.allowed();
    }

    public static void skipped() {
        skipped++;
    }

    public static void asked() {
        asked++;
    }

    public static String stats() {
        long s = skipped;
        long a = asked;
        String state = !SWITCH ? " (off by -Dgeneratoraccelerator2.layerSkips=false)"
            : HookTargets.inspected(HookTargets.LAYER_SKIPS) && !HookTargets.allowed(HookTargets.LAYER_SKIPS)
                ? " (off: " + HookTargets.foreign(HookTargets.LAYER_SKIPS) + " change it)" : "";
        return String.format(Locale.ROOT, "generation tasks' layer visits: %,d of chunks that had the status already, left out; %,d asked (%.1f%% left out)",
            s, a, s + a == 0 ? 0.0 : 100.0 * s / (s + a)) + state;
    }

    public static void resetCounts() {
        skipped = 0;
        asked = 0;
    }
}
