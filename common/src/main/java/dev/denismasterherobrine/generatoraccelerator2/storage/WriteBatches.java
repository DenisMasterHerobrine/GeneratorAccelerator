package dev.denismasterherobrine.generatoraccelerator2.storage;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.LongAdder;
import javax.annotation.Nullable;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import org.slf4j.Logger;

/**
 * Chunk saves that wait together are written together.
 *
 * <p>Vanilla's IO thread writes one waiting save per task. A save is two writes to the region file: the chunk's sectors, then the
 * 8 KB header at the start of the file. With synced writes (singleplayer on Windows, {@code sync-chunk-writes=true}) each of the
 * two waits for the disk. The thread also answers every load in between, so a burst of saves keeps it busy for seconds.
 *
 * <p>Here one task takes the saves that wait, up to {@link #MAX_SAVES}, in vanilla's order. Each save runs vanilla's
 * {@code RegionFile.write}: the same sector choice, the same header entry, the same bytes. Three things wait for the group's end:
 * <ul>
 * <li>the chunk's bytes. Saves whose sectors follow each other go to the file in one write. Between two chunks the rest of the
 * first one's last sector is written as zeros. Nothing reads those bytes.</li>
 * <li>the header. It is written once per region file, after every chunk of the group is in the file.</li>
 * <li>what vanilla does after the header: the delete of the chunk's external file and the release of the chunk's old sectors.</li>
 * </ul>
 * So the file never names sectors that are not written yet, and old sectors are not written over while the header on disk
 * still names them. That is vanilla's order. A group of 64 saves is two writes instead of 128. A save that waits alone is
 * written as vanilla writes it.
 *
 * <p>Old sectors stay taken until the group's end, so a chunk saved again in the same group as a neighbour can land in other
 * sectors than vanilla would pick. The file is as valid and as large.
 *
 * <p>If a write of the group fails, the file's header goes back to what it was before the group and the group's sectors are
 * free again. Each save of that file then fails as in vanilla ("Failed to store chunk").
 *
 * <p>Removals of a chunk, region files in another format and any other mod's change to the region file's writes keep
 * vanilla's single writes ({@link HookTargets#STORAGE_WRITE_BATCHES}). Off with {@code writeBatches = false} in
 * {@code storage.toml} or {@code -Dgeneratoraccelerator2.writeBatches=false}.
 */
public final class WriteBatches {
    private WriteBatches() {}

    /** Not final so tests can compare both ways. */
    public static boolean ENABLED = !"false".equals(System.getProperty("generatoraccelerator2.writeBatches"));
    private static final HookTargets.Hook HOOK = HookTargets.hook(HookTargets.STORAGE_WRITE_BATCHES);
    /** Saves in one group at most. */
    public static final int MAX_SAVES = Math.max(2, Integer.getInteger("generatoraccelerator2.writeBatches.max", 64));
    /** A group takes no further save once it ran this long. Requests wait behind it. */
    public static final long BUDGET_NANOS = 2_000_000L;
    static final int SECTOR = 4096;
    /** A run's buffer. A chunk in a region file is under 256 sectors, so one always fits. */
    static final int RUN_BYTES = 256 * SECTOR;
    private static final byte[] ZEROS = new byte[SECTOR];
    private static final int POOLED = 8;

    public static final LongAdder GROUPS = new LongAdder();
    public static final LongAdder SAVES = new LongAdder();
    public static final LongAdder DATA_WRITES = new LongAdder();
    public static final LongAdder HEADER_WRITES = new LongAdder();
    public static final LongAdder FAILED = new LongAdder();

    public static boolean enabled() {
        return ENABLED && StorageConfig.writeBatches() && HOOK.allowed();
    }

    /** What the region file mixin gives this class. */
    public interface File {
        /** The file's part of the group being written, or null. */
        @Nullable
        Deferred ga2$deferred();

        void ga2$setDeferred(@Nullable Deferred deferred);

        FileChannel ga2$batchChannel();

        /** The 8 KB header: offsets, then timestamps. */
        ByteBuffer ga2$headerBuffer();

        void ga2$writeHeaderNow() throws IOException;

        void ga2$freeSectors(int from, int count);
    }

    /** What vanilla runs after the header write of a save. */
    private record Commit(RegionFile.CommitOp op, Path externalFile, boolean external) {}

    private static final ArrayDeque<Deferred> POOL = new ArrayDeque<>();

    /** One region file's part of a group: the bytes not written yet and what waits for the header. Used on the storage's IO thread. */
    public static final class Deferred {
        private final ByteBuffer run = ByteBuffer.allocateDirect(RUN_BYTES);
        private final byte[] headerBefore = new byte[2 * SECTOR];
        /** Pairs of first sector and sector count: the group's own sectors, and the old ones to release. */
        private final IntArrayList taken = new IntArrayList();
        private final IntArrayList frees = new IntArrayList();
        private final ArrayList<Commit> commits = new ArrayList<>();
        private File file;
        private long runStart;
        private int runLength;
        private boolean headerDirty;
        private boolean finished;
        private int saves;
        /** How many of the calls that wait reached this class. Each save makes one of each (two byte writes for an external chunk). */
        private int gathers;
        private int headers;
        private int commitsSeen;
        @Nullable
        private IOException failure;

        private static Deferred take(File file) {
            Deferred deferred;
            synchronized (POOL) {
                deferred = POOL.pollFirst();
            }
            if (deferred == null) {
                deferred = new Deferred();
            }
            deferred.file = file;
            deferred.finished = false;
            deferred.failure = null;
            deferred.headerDirty = false;
            deferred.saves = 0;
            deferred.gathers = 0;
            deferred.headers = 0;
            deferred.commitsSeen = 0;
            deferred.runLength = 0;
            ByteBuffer header = file.ga2$headerBuffer().duplicate();
            header.clear();
            header.get(deferred.headerBefore);
            return deferred;
        }

        private void release() {
            this.file = null;
            this.taken.clear();
            this.frees.clear();
            this.commits.clear();
            synchronized (POOL) {
                if (POOL.size() < POOLED) {
                    POOL.addFirst(this);
                }
            }
        }

        /** {@code FileChannel.write(data, position)} of a chunk's sectors: kept, and written with the run it belongs to. */
        public int gather(ByteBuffer data, long position) throws IOException {
            int n = data.remaining();
            this.gathers++;
            // noted first: a failed group gives back every sector vanilla took for it
            this.taken.add((int) (position / SECTOR));
            this.taken.add(sectors(n));
            if (this.failure != null) {
                throw new IOException("an earlier write of this group failed", this.failure);
            }
            if (n > this.run.capacity()) {
                this.writeRun();
                this.writeAt(data, position);
                return n;
            }
            int aligned = align(this.runLength);
            if (this.runLength > 0 && (position != this.runStart + aligned || aligned + n > this.run.capacity())) {
                this.writeRun();
            }
            if (this.runLength == 0) {
                this.runStart = position;
                this.run.clear();
            } else {
                this.run.put(ZEROS, 0, aligned - this.runLength);
                this.runLength = aligned;
            }
            this.run.put(data);
            this.runLength += n;
            return n;
        }

        /** The header write of a save waits for the group's end. */
        public void headerLater() {
            this.headers++;
            this.headerDirty = true;
        }

        /** The release of a save's old sectors waits for the header. */
        public void freeLater(int from, int count) {
            this.frees.add(from);
            this.frees.add(count);
        }

        /** A save's commit waits for the header. {@code external}: the commit moves a new external file in place. */
        public void commitLater(RegionFile.CommitOp op, Path externalFile, boolean external) {
            this.commitsSeen++;
            this.commits.add(new Commit(op, externalFile, external));
        }

        /**
         * Whether each of {@code written} saves handed over its bytes, its header write and its commit. If a wrapper of
         * {@code RegionFile.write} is missing, one of them ran at once instead.
         */
        boolean sound(int written) {
            return this.gathers >= written && this.headers == written && this.commitsSeen == written;
        }

        private void writeRun() throws IOException {
            if (this.runLength == 0) {
                return;
            }
            this.run.flip();
            this.runLength = 0;
            this.writeAt(this.run, this.runStart);
            this.run.clear();
        }

        private void writeAt(ByteBuffer data, long position) throws IOException {
            try {
                FileChannel channel = this.file.ga2$batchChannel();
                long at = position;
                while (data.hasRemaining()) {
                    at += channel.write(data, at);
                }
                DATA_WRITES.increment();
            } catch (IOException e) {
                this.failure = e;
                throw e;
            }
        }

        /**
         * Writes the gathered bytes, then the header, then runs what waited for the header. After a failed write the header is
         * the one from before the group and the group's sectors are free. Returns the failure, or null. A second call returns
         * the first one's answer.
         */
        @Nullable
        public IOException finish() {
            if (this.finished) {
                return this.failure;
            }
            this.finished = true;
            File file = this.file;
            file.ga2$setDeferred(null);
            if (this.failure == null) {
                try {
                    this.writeRun();
                    if (this.headerDirty) {
                        file.ga2$writeHeaderNow();
                        HEADER_WRITES.increment();
                    }
                } catch (IOException e) {
                    this.failure = e;
                }
            }
            if (this.failure != null) {
                ByteBuffer header = file.ga2$headerBuffer().duplicate();
                header.clear();
                header.put(this.headerBefore);
                for (int i = 0; i < this.taken.size(); i += 2) {
                    file.ga2$freeSectors(this.taken.getInt(i), this.taken.getInt(i + 1));
                }
                FAILED.increment();
                return this.failure;
            }
            for (int i = 0; i < this.commits.size(); i++) {
                try {
                    commit(this.commits.get(i));
                } catch (IOException e) {
                    if (this.failure == null) {
                        this.failure = e;
                    }
                }
            }
            for (int i = 0; i < this.frees.size(); i += 2) {
                file.ga2$freeSectors(this.frees.getInt(i), this.frees.getInt(i + 1));
            }
            if (this.saves > 0 && file instanceof RegionSync.Batched batched) {
                RegionSync.written(batched, this.saves);
            }
            return this.failure;
        }

        /** {@code mixin.storage.RegionFileExternalMixin}'s commit, with the commit called directly. */
        private static void commit(Commit commit) throws IOException {
            if (commit.external) {
                commit.op.run();
            } else if (ExternalChunks.mayExist(commit.externalFile)) {
                long start = System.nanoTime();
                commit.op.run();
                ExternalChunks.deleted(commit.externalFile, System.nanoTime() - start);
            } else if (ExternalChunks.leftOut()) {
                long start = System.nanoTime();
                commit.op.run();
                ExternalChunks.sampled(System.nanoTime() - start);
            }
        }
    }

    /** The saves one IO task writes together. One per group, on the storage's IO thread. */
    public static final class Batch {
        private final ArrayList<Deferred> files = new ArrayList<>(4);
        private final ArrayList<IOException> fileFailures = new ArrayList<>(4);
        private final ArrayList<ChunkPos> positions = new ArrayList<>();
        private final ArrayList<CompletableFuture<Void>> results = new ArrayList<>();
        private final ArrayList<Exception> errors = new ArrayList<>();
        private final IntArrayList fileOf = new IntArrayList();
        /** Files before this index have their header written. */
        private int open;
        private int failedSaves;

        /** The next save of the group. */
        public void begin(ChunkPos pos, CompletableFuture<Void> result) {
            this.positions.add(pos);
            this.results.add(result);
            this.errors.add(null);
            this.fileOf.add(-1);
        }

        /** The save being written goes to {@code file}, whose writes wait for the group's end from here on. */
        public void defer(File file) {
            Deferred deferred = file.ga2$deferred();
            int index = -1;
            if (deferred != null) {
                for (int i = this.open; i < this.files.size(); i++) {
                    if (this.files.get(i) == deferred) {
                        index = i;
                        break;
                    }
                }
            }
            if (index < 0) {
                if (deferred != null) {
                    // left by a group that did not end as it should: its bytes and header go to the file before anything new
                    deferred.finish();
                }
                deferred = Deferred.take(file);
                file.ga2$setDeferred(deferred);
                index = this.files.size();
                this.files.add(deferred);
                this.fileFailures.add(null);
            }
            deferred.saves++;
            if (!this.fileOf.isEmpty()) {
                this.fileOf.set(this.fileOf.size() - 1, index);
            }
        }

        /**
         * The save being written takes vanilla's own write, which writes the header at once. The files of the group so far get
         * their bytes and headers first.
         */
        public void direct() {
            this.finishFiles();
        }

        /** The save being written failed. */
        public void failed(Exception error) {
            this.errors.set(this.errors.size() - 1, error);
            this.failedSaves++;
        }

        /**
         * The save being written returned. Checks that its file kept back what a group keeps back. If not, another mod changed
         * the write in a way the inspection missed: the files are written now and groups are off for the rest of the run.
         */
        public void written(Logger logger) {
            int file = this.fileOf.getInt(this.fileOf.size() - 1);
            if (file < this.open || this.failedSaves > 0) {
                return;
            }
            Deferred deferred = this.files.get(file);
            if (!deferred.sound(deferred.saves)) {
                ENABLED = false;
                logger.warn("region file writes do not reach GA2 as expected -> saves written one at a time again");
                this.finishFiles();
            }
        }

        private void finishFiles() {
            for (int i = this.open; i < this.files.size(); i++) {
                try {
                    this.fileFailures.set(i, this.files.get(i).finish());
                } catch (RuntimeException e) {
                    // the other files of the group still get their bytes and headers
                    this.fileFailures.set(i, new IOException("region file group not finished", e));
                }
            }
            this.open = this.files.size();
        }

        /** Ends the group: the files are written, and every save gets its answer. Failures are logged as {@code IOWorker} logs them. */
        public void end(Logger logger) {
            this.finishFiles();
            for (Deferred file : this.files) {
                file.release();
            }
            int saves = this.positions.size();
            GROUPS.increment();
            SAVES.add(saves);
            for (int i = 0; i < saves; i++) {
                Exception error = this.errors.get(i);
                int file = this.fileOf.getInt(i);
                if (error == null && file >= 0) {
                    error = this.fileFailures.get(file);
                }
                if (error == null) {
                    this.results.get(i).complete(null);
                } else {
                    logger.error("Failed to store chunk {}", this.positions.get(i), error);
                    this.results.get(i).completeExceptionally(error);
                }
            }
        }

        public int saves() {
            return this.positions.size();
        }
    }

    static int sectors(int bytes) {
        return (bytes + SECTOR - 1) / SECTOR;
    }

    private static int align(int bytes) {
        return (bytes + SECTOR - 1) & -SECTOR;
    }

    public static String stats() {
        long groups = GROUPS.sum();
        long saves = SAVES.sum();
        String state = !ENABLED ? " (off by -Dgeneratoraccelerator2.writeBatches=false)"
            : !StorageConfig.writeBatches() ? " (off in storage.toml)"
            : HookTargets.inspected(HookTargets.STORAGE_WRITE_BATCHES) && !HookTargets.allowed(HookTargets.STORAGE_WRITE_BATCHES)
                ? " (off: " + HookTargets.foreign(HookTargets.STORAGE_WRITE_BATCHES) + " change it)" : "";
        return String.format(Locale.ROOT, "saves written in groups: %,d in %,d groups (%.1f each), %,d data writes and %,d header writes "
                + "instead of %,d writes, failed groups %,d", saves, groups, groups == 0 ? 0.0 : (double) saves / groups, DATA_WRITES.sum(),
            HEADER_WRITES.sum(), 2 * saves, FAILED.sum()) + state;
    }

    public static void resetCounts() {
        GROUPS.reset();
        SAVES.reset();
        DATA_WRITES.reset();
        HEADER_WRITES.reset();
        FAILED.reset();
    }
}
