package dev.denismasterherobrine.generatoraccelerator2.storage;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.Logger;

/**
 * The external chunk files ({@code c.<x>.<z>.mcc}) of each region folder, so a chunk write deletes one only when it exists.
 *
 * <p>A chunk whose compressed data passes 1 MB is written to its own file next to the region files. Every other chunk write then
 * deletes that file, in case an earlier save of the chunk made one ({@code RegionFile.write}'s commit, {@code Files.deleteIfExists}).
 * The file almost never exists, and the delete is a file system call on the IO thread for every saved chunk: 30 to 40 us each on
 * a Windows desktop, about as long as writing the chunk itself to an NVMe disk.
 *
 * <p>Here each folder is listed once, at its first delete. The external files written later are added and the deleted ones
 * removed. A delete runs when the folder holds the file, as vanilla's. Otherwise it is left out. Which file a chunk's data is read
 * from is decided by the region file's entry for the chunk, so a file the list misses (made by another program while the game
 * runs) is never read and is only left on disk. Every 64th delete left out still runs, timed, to report what the others would
 * have cost. A folder that cannot be listed keeps every delete. {@code -Dgeneratoraccelerator2.externalChunkDeletes=false} keeps
 * every delete too.
 */
public final class ExternalChunks {
    private ExternalChunks() {}

    private static final Logger LOGGER = Ga2Log.get("Storage");
    public static final boolean ENABLED = !"false".equals(System.getProperty("generatoraccelerator2.externalChunkDeletes"));
    private static final HookTargets.Hook HOOK = HookTargets.hook(HookTargets.STORAGE_EXTERNAL_FILES);
    private static final int SAMPLE_EVERY = 64;
    /** A folder that could not be listed. */
    private static final Set<String> UNKNOWN = Set.of();

    /** The external files of each folder, by file name. */
    private static final Map<Path, Set<String>> FOLDERS = new ConcurrentHashMap<>();

    public static final LongAdder LISTED = new LongAdder(), DELETED = new LongAdder(), DELETE_NANOS = new LongAdder(), LEFT_OUT = new LongAdder();
    public static final LongAdder SAMPLES = new LongAdder(), SAMPLE_NANOS = new LongAdder();

    public static boolean on() {
        return ENABLED && HOOK.allowed();
    }

    private static Set<String> files(Path folder) {
        Set<String> known = FOLDERS.get(folder);
        if (known == null) {
            known = FOLDERS.computeIfAbsent(folder, ExternalChunks::list);
        }
        return known;
    }

    private static Set<String> list(Path folder) {
        Set<String> names = ConcurrentHashMap.newKeySet();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(folder, "c.*.mcc")) {
            for (Path file : stream) {
                names.add(file.getFileName().toString());
            }
        } catch (NoSuchFileException e) {
            // no folder yet, so no file
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("external chunk files of {} not listed ({}) -> deletes kept", folder, e.toString());
            return UNKNOWN;
        }
        LISTED.increment();
        return names;
    }

    /** True when the delete of {@code file} must run: the folder may hold it, or the skip is off. */
    public static boolean mayExist(Path file) {
        if (!on()) {
            return true;
        }
        Path folder = file.getParent();
        if (folder == null) {
            return true;
        }
        Set<String> known = files(folder);
        return known == UNKNOWN || known.contains(file.getFileName().toString());
    }

    /** Vanilla deleted {@code file}, or found it gone, in {@code nanos}. */
    public static void deleted(Path file, long nanos) {
        DELETED.increment();
        DELETE_NANOS.add(nanos);
        Path folder = file.getParent();
        if (folder != null) {
            Set<String> known = FOLDERS.get(folder);
            if (known != null && known != UNKNOWN) {
                known.remove(file.getFileName().toString());
            }
        }
    }

    /** A delete left out. True when this one runs anyway as a timed sample. */
    public static boolean leftOut() {
        LEFT_OUT.increment();
        return LEFT_OUT.sum() % SAMPLE_EVERY == 0;
    }

    public static void sampled(long nanos) {
        SAMPLES.increment();
        SAMPLE_NANOS.add(nanos);
    }

    /** Vanilla is writing {@code file}, a chunk too large for its region file. */
    public static void created(Path file) {
        Path folder = file.getParent();
        if (folder != null && on()) {
            Set<String> known = files(folder);
            if (known != UNKNOWN) {
                known.add(file.getFileName().toString());
            }
        }
    }

    /** The server stopped. Another world may use the same folders next. */
    public static void serverStopped() {
        FOLDERS.clear();
    }

    public static String stats() {
        long leftOut = LEFT_OUT.sum();
        long samples = SAMPLES.sum();
        double each = samples == 0 ? 0.0 : SAMPLE_NANOS.sum() / 1e3 / samples;
        String state = !ENABLED ? " (off by -Dgeneratoraccelerator2.externalChunkDeletes=false)"
            : HookTargets.inspected(HookTargets.STORAGE_EXTERNAL_FILES) && !HookTargets.allowed(HookTargets.STORAGE_EXTERNAL_FILES)
                ? " (off: " + HookTargets.foreign(HookTargets.STORAGE_EXTERNAL_FILES) + " change it)" : "";
        long deleted = DELETED.sum();
        return String.format(Locale.ROOT, "external chunk files (.mcc): deletes of missing files left out %,d (sampled %,d, %.1f us each, about %.0f ms "
                + "of IO thread time saved), deletes run %,d (%.1f us each), folders listed %,d",
            leftOut, samples, each, (leftOut - samples) * each / 1e3, deleted, deleted == 0 ? 0.0 : DELETE_NANOS.sum() / 1e3 / deleted, LISTED.sum()) + state;
    }
}
