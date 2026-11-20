package dev.denismasterherobrine.generatoraccelerator2.storage;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import java.io.IOException;
import java.nio.channels.ClosedChannelException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;
import org.slf4j.Logger;
import javax.annotation.Nullable;

/**
 * Region files synced in batches instead of on every chunk write.
 *
 * <p>A singleplayer world, and a dedicated server with {@code sync-chunk-writes=true} (the default), opens its region files
 * with {@code DSYNC}: every write waits until the disk has the data. A chunk save is two such writes, its sectors and then
 * the 8 KB header at the start of the file, so on a hard disk a save costs two head moves and two flushes, 10 to 30 ms, on
 * the one IO thread each storage has. That holds a hard disk to about 50 saved chunks a second whatever the processors do,
 * and the worldgen thread waits for that thread near every new region.
 *
 * <p>Here the files are opened without {@code DSYNC}. The IO thread writes the same bytes to the same places, and the file
 * is forced to the disk once per batch: when {@link #MAX_BATCH} chunks were written since the last force, or
 * {@link #delayMs} after the first of them. A few threads of their own ({@link #SYNC_THREADS}) force both, each file on one of
 * them, so the IO thread, which also reads the chunks worldgen waits for, does not stand in the disk's queue, and one slow
 * force (hundreds of ms on a disk busy with other writes) does not hold up the other files. Only when a file is
 * {@link #MAX_INLINE} writes behind does the IO thread force it itself. Vanilla's own flush points
 * stay: {@code RegionFile.flush} (a {@code /save-all flush}, the shutdown) and {@code close} force the file as before. So
 * what reaches the disk is the same, and a crash loses at most the last few batches, the way vanilla's {@code sync-chunk-writes=false}
 * loses the last writes. {@code syncDelayMs = 0} in the storage config keeps vanilla's write-through, as does any other mod's
 * change to the region file's writes ({@link HookTargets#STORAGE_REGION_SYNC}).
 */
public final class RegionSync {
    private RegionSync() {}

    private static final Logger LOGGER = Ga2Log.get("Storage");
    /** Writes to a file before it is forced ahead of its time. */
    static final int MAX_BATCH = 64;
    /**
     * Writes after which the IO thread forces the file itself: the sync threads are that far behind (a disk busy with other
     * writes), and a crash would otherwise lose more than a few batches.
     */
    static final int MAX_INLINE = 8 * MAX_BATCH;
    /**
     * Threads that force files at the same time. A force waits for the disk, and an NVMe drive serves several at once; with
     * one thread a busy disk queued the files behind each other until the IO thread had to force them itself.
     * {@code -Dgeneratoraccelerator2.syncThreads}.
     */
    static final int SYNC_THREADS = Math.max(1, Integer.getInteger("generatoraccelerator2.syncThreads", 3));
    public static final LongAdder WRITES = new LongAdder();
    public static final LongAdder FORCES = new LongAdder();
    /** Forces because a batch was full, because its time was up, and by vanilla's own flush. */
    public static final LongAdder FORCES_FULL = new LongAdder();
    public static final LongAdder FORCES_DUE = new LongAdder();
    /** Forces on the IO thread because the sync thread was {@link #MAX_INLINE} writes behind. */
    public static final LongAdder FORCES_INLINE = new LongAdder();
    public static final LongAdder FLUSHES = new LongAdder();

    /** What the region file mixin gives this class. */
    public interface Batched {
        boolean ga2$batched();

        void ga2$setBatched(boolean batched);

        /** {@code System.nanoTime()} of the first write since the last force, or 0 when clean. */
        long ga2$dirtySince();

        void ga2$setDirtySince(long nanos);

        int ga2$dirtyWrites();

        void ga2$setDirtyWrites(int writes);

        boolean ga2$closed();

        FileChannel ga2$channel();
    }

    /** Set between {@code RegionFileStorage}'s decision and the constructor it then runs on the same thread. */
    private static final ThreadLocal<boolean[]> CLAIM = ThreadLocal.withInitial(() -> new boolean[1]);
    private static final Set<Batched> DIRTY = ConcurrentHashMap.newKeySet();
    /** Files handed to the sync threads and not yet forced: one force at a time per file. */
    private static final Set<Batched> QUEUED = ConcurrentHashMap.newKeySet();
    private static final Object TIMER_LOCK = new Object();
    private static volatile Thread timer;
    private static final AtomicInteger SYNC_THREAD_IDS = new AtomicInteger();
    /** The sync threads. They end after 30 s without work. */
    private static final ThreadPoolExecutor SYNC = syncThreads();

    private static ThreadPoolExecutor syncThreads() {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(SYNC_THREADS, SYNC_THREADS, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
            Thread t = new Thread(r, "GA2 Region Sync #" + SYNC_THREAD_IDS.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /** The sync delay, or 0 for vanilla's write-through. {@code -Dgeneratoraccelerator2.syncDelayMs} overrides the config. */
    public static int delayMs() {
        Integer property = Integer.getInteger("generatoraccelerator2.syncDelayMs");
        if (property != null) {
            return Math.max(0, property);
        }
        return StorageConfig.syncDelayMs();
    }

    public static boolean enabled() {
        return delayMs() > 0 && HookTargets.allowed(HookTargets.STORAGE_REGION_SYNC);
    }

    /**
     * Whether a synced write costs enough here for batching to pay, decided once per run by {@link #probe}. Null until probed.
     * Measured on a Windows desktop: a write-through write of a chunk and its header costs 0.3 to 0.5 ms more than a plain
     * write on a hard disk (the disk's own cache takes the write) and 0.16 ms on an NVMe drive, while a full flush costs 35 to
     * 40 ms on the hard disks and 2 ms on the NVMe drive. Batching loses on those hard disks. It pays where the system waits for
     * the platter on every write-through write, 10 to 30 ms each, and on a drive whose force is cheap: a batch of 64 costs the
     * NVMe drive 0.06 ms per write against 0.19 write-through. The probe times both ways.
     */
    private static volatile Boolean worthIt;
    /** Write-through cost, in ms per 8 KB write, from which batching pays. 0 skips the probe and batches everywhere. {@code -Dgeneratoraccelerator2.syncProbeMs}. */
    static final double PROBE_THRESHOLD_MS = Double.parseDouble(System.getProperty("generatoraccelerator2.syncProbeMs", "2.0"));
    /** Batching also pays where a batched write costs less than this share of a write-through write. */
    static final double BATCH_SHARE = 0.6;
    private static volatile double probedMs = Double.NaN;

    /**
     * The {@code sync} flag a region file is opened with. A file that would be synced on every write is opened without
     * {@code DSYNC} and claimed for batching, when a probe in {@code folder} finds write-through writes slow: the constructor
     * that follows on this thread takes the claim ({@link #consumeClaim}). Without a folder nothing is probed and batching is on.
     */
    public static boolean openUnsynced(boolean sync, @Nullable Path folder) {
        if (!sync || !enabled()) {
            return sync;
        }
        if (folder != null) {
            Boolean worth = worthIt;
            if (worth == null) {
                synchronized (TIMER_LOCK) {
                    worth = worthIt;
                    if (worth == null) {
                        worth = probe(folder);
                        worthIt = worth;
                    }
                }
            }
            if (!worth) {
                return true;
            }
        }
        CLAIM.get()[0] = true;
        return false;
    }

    /** Times a few write-through writes of a region sector's size in {@code folder}, on the storage's own disk. */
    private static boolean probe(Path folder) {
        if (PROBE_THRESHOLD_MS <= 0.0) {
            return true;
        }
        Path file = folder.resolve(".ga2-sync-probe");
        try {
            Files.createDirectories(folder);
            ByteBuffer buffer = ByteBuffer.allocate(8192);
            for (int i = 0; i < buffer.capacity(); i++) {
                buffer.put(i, (byte) (i * 31));
            }
            double ms;
            double plainMs;
            double forceMs;
            int writes = 4;
            try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.DSYNC)) {
                buffer.position(0);
                channel.write(buffer, 0L); // the file's first write, which also makes it
                long start = System.nanoTime();
                for (int i = 1; i <= writes; i++) {
                    buffer.position(0);
                    channel.write(buffer, (long) i * 8192L);
                }
                ms = (System.nanoTime() - start) / 1e6 / writes;
            }
            // the batched way: plain writes, then one force of the file
            try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
                long start = System.nanoTime();
                for (int i = 1; i <= writes; i++) {
                    buffer.position(0);
                    channel.write(buffer, (long) (i + writes) * 8192L);
                }
                long written = System.nanoTime();
                channel.force(false);
                plainMs = (written - start) / 1e6 / writes;
                forceMs = (System.nanoTime() - written) / 1e6;
            } finally {
                Files.deleteIfExists(file);
            }
            probedMs = ms;
            // A batch of MAX_BATCH writes costs its plain writes and one force. On an NVMe drive that is 0.03 + 2 / 64 ms per write
            // against 0.19 ms write-through. On a hard disk with a write cache the force alone costs 35-40 ms, and batching loses.
            double batchedMs = plainMs + forceMs / MAX_BATCH;
            boolean worth = ms >= PROBE_THRESHOLD_MS || batchedMs < BATCH_SHARE * ms;
            LOGGER.info("region write-through costs {} ms per write, batched {} ms (force {} ms) -> {}", String.format(Locale.ROOT, "%.2f", ms),
                String.format(Locale.ROOT, "%.3f", batchedMs), String.format(Locale.ROOT, "%.1f", forceMs),
                worth ? "files synced in batches" : "vanilla's write-through kept");
            return worth;
        } catch (IOException e) {
            LOGGER.info("region write-through probe failed ({}) -> vanilla's write-through kept", e.toString());
            return false;
        }
    }

    /** True once per {@link #openUnsynced} that returned false, for the region file constructed right after it. */
    public static boolean consumeClaim() {
        boolean[] claim = CLAIM.get();
        boolean claimed = claim[0];
        claim[0] = false;
        return claimed;
    }

    /** A chunk or header write of {@code file} ended. */
    public static void written(Batched file) {
        if (!file.ga2$batched()) {
            return;
        }
        WRITES.increment();
        int writes = file.ga2$dirtyWrites() + 1;
        file.ga2$setDirtyWrites(writes);
        if (file.ga2$dirtySince() == 0L) {
            file.ga2$setDirtySince(System.nanoTime());
            DIRTY.add(file);
            ensureTimer();
        }
        if (writes >= MAX_INLINE) {
            // the sync threads are behind: the writes a crash could lose stop growing here, and this thread waits for the disk
            force(file, FORCES_INLINE);
        } else if (writes >= MAX_BATCH) {
            // A force takes hundreds of ms on a busy disk, and the IO thread also reads the chunks worldgen waits for.
            // A sync thread forces the file instead.
            queue(file, FORCES_FULL);
        }
    }

    /** Hands {@code file} to a sync thread, unless it already waits for one. */
    private static boolean queue(Batched file, LongAdder reason) {
        if (!QUEUED.add(file)) {
            return false;
        }
        try {
            SYNC.execute(() -> {
                try {
                    // forced meanwhile by vanilla's flush, its close or the IO thread
                    if (file.ga2$dirtySince() != 0L) {
                        force(file, reason);
                    }
                } finally {
                    QUEUED.remove(file);
                }
            });
        } catch (RuntimeException e) {
            QUEUED.remove(file);
            throw e;
        }
        return true;
    }

    /** Whether {@code file} waits for a sync thread. */
    static boolean waitsForSync(Batched file) {
        return QUEUED.contains(file);
    }

    /** Vanilla forced the file itself ({@code flush}). */
    public static void flushed(Batched file) {
        if (file.ga2$batched()) {
            clean(file);
            FLUSHES.increment();
        }
    }

    /** The file is being closed, which forces it. */
    public static void closing(Batched file) {
        if (file.ga2$batched()) {
            clean(file);
        }
    }

    private static void clean(Batched file) {
        file.ga2$setDirtySince(0L);
        file.ga2$setDirtyWrites(0);
        DIRTY.remove(file);
    }

    /**
     * Forces the file. It is marked clean first: a write that lands meanwhile marks it dirty again and is forced with the next
     * batch, whether or not this force caught it. {@code FileChannel.force} may run while the IO thread writes to the channel.
     */
    static void force(Batched file, LongAdder reason) {
        clean(file);
        if (file.ga2$closed()) {
            return;
        }
        try {
            file.ga2$channel().force(true);
            FORCES.increment();
            reason.increment();
        } catch (ClosedChannelException e) {
            // closed meanwhile. close forces the file itself
        } catch (IOException e) {
            LOGGER.warn("region file force failed -> {}", e.toString());
        }
    }

    /** Forces every file whose first unforced write is at least {@code delayNanos} old, on this thread. For the tests. */
    static int forceDue(long now, long delayNanos) {
        return due(now, delayNanos, false);
    }

    /**
     * The files whose first unforced write is at least {@code delayNanos} old: handed to the sync threads ({@code queue}) or
     * forced on this thread.
     */
    private static int due(long now, long delayNanos, boolean queue) {
        int forced = 0;
        for (Batched file : DIRTY) {
            long since = file.ga2$dirtySince();
            if (since != 0L && now - since >= delayNanos) {
                if (queue) {
                    if (queue(file, FORCES_DUE)) {
                        forced++;
                    }
                } else {
                    force(file, FORCES_DUE);
                    forced++;
                }
            }
        }
        return forced;
    }

    /** Files waiting for a force. */
    public static int dirty() {
        return DIRTY.size();
    }

    private static void ensureTimer() {
        if (timer != null) {
            return;
        }
        synchronized (TIMER_LOCK) {
            if (timer == null) {
                Thread t = new Thread(RegionSync::run, "GA2 Region Sync");
                t.setDaemon(true);
                t.setPriority(Thread.NORM_PRIORITY);
                timer = t;
                t.start();
            }
        }
    }

    /** Hands the files whose time is up to the sync threads every half delay. Ends after 30 s without a dirty file. */
    private static void run() {
        long idleSince = 0L;
        while (true) {
            int delay = Math.max(1, delayMs());
            LockSupport.parkNanos((long) Math.max(5, delay / 2) * 1_000_000L);
            long now = System.nanoTime();
            if (DIRTY.isEmpty()) {
                if (idleSince == 0L) {
                    idleSince = now;
                } else if (now - idleSince > 30_000_000_000L) {
                    synchronized (TIMER_LOCK) {
                        if (DIRTY.isEmpty()) {
                            timer = null;
                            return;
                        }
                    }
                }
                continue;
            }
            idleSince = 0L;
            due(now, (long) delay * 1_000_000L, true);
        }
    }

    public static String stats() {
        return "region writes synced in batches: " + WRITES.sum() + " writes, " + FORCES.sum() + " forces (batch full " + FORCES_FULL.sum()
            + ", time up " + FORCES_DUE.sum() + ", on the IO thread " + FORCES_INLINE.sum() + "), vanilla flushes " + FLUSHES.sum() + ", files waiting " + dirty()
            + (enabled() ? ", delay " + delayMs() + " ms, " + SYNC_THREADS + " sync threads" : ", off")
            + (Double.isNaN(probedMs) ? "" : "; write-through probe " + String.format(Locale.ROOT, "%.2f", probedMs) + " ms per write -> "
            + (Boolean.TRUE.equals(worthIt) ? "batching" : "vanilla's write-through"));
    }
}
