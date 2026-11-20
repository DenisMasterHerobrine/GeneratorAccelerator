package dev.denismasterherobrine.generatoraccelerator2.gpu.surface;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.JavaToGpuSurfaceProgram;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.slf4j.Logger;

/**
 * Records the game's JavaToGpu surface program and a sample of its batches' inputs to a file, so a bench replays them on the
 * device without the game's mods ({@code SurfaceReplayBench}). {@code -Dgeneratoraccelerator2.gpu.surfaceCapture=<file>} arms
 * it: the first dimension that builds a JavaToGpu surface program writes its generated rules class and tables, then every
 * {@code surfaceCapture.every}-th batch (default 20) until {@code surfaceCapture.batches} of them (default 300). A batch is the
 * host buffers exactly as uploaded: section storage, section metadata, heightmap, biome windows and chunk parameters. The file is
 * gzip; a writer thread of its own compresses, so the GPU thread only copies the buffers.
 */
public final class SurfaceCapture {
    private static final Logger LOGGER = Ga2Log.get("GPU");
    private static final String PROPERTY = "generatoraccelerator2.gpu.surfaceCapture";
    /** A capture was asked for in the JVM arguments. */
    public static final boolean ARMED = System.getProperty(PROPERTY) != null;
    private static final int EVERY = Math.max(1, Integer.getInteger(PROPERTY + ".every", 20));
    private static final int BATCHES = Math.max(1, Integer.getInteger(PROPERTY + ".batches", 300));
    private static final int MAGIC = 0x47413253, VERSION = 1;
    /** One capture per game: the first dimension's. */
    private static final AtomicBoolean TAKEN = new AtomicBoolean();

    private final Path file;
    private final DataOutputStream out;
    private final ExecutorService writer;
    /** Every how many batches one is kept, and how many are kept at most. */
    private final int every, limit;
    private int seenBatches, written;
    private volatile boolean done;

    private SurfaceCapture(Path file, DataOutputStream out, int every, int limit) {
        this.file = file;
        this.out = out;
        this.every = every;
        this.limit = limit;
        this.writer = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "GA2 surface capture");
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * The capture of {@code program}'s batches, or null when none is armed, one is already taken, or the file cannot be opened.
     * Writes the program at once.
     * @param program the dimension's JavaToGpu surface program
     * @return capture or null
     */
    static SurfaceCapture open(JavaToGpuSurfaceProgram program) {
        if (!ARMED || program.rulesClass() == null || !TAKEN.compareAndSet(false, true)) {
            return null;
        }
        return open(Path.of(System.getProperty(PROPERTY)).toAbsolutePath(), program.rulesClass(), program.data(), EVERY, BATCHES);
    }

    /**
     * Opens a capture file and writes the program.
     * @param file capture file
     * @param rulesClass generated rules class bytes
     * @param t the program's tables
     * @param every one batch kept in every this many
     * @param limit batches kept at most
     * @return capture, or null when the file cannot be written
     */
    static SurfaceCapture open(Path file, byte[] rulesClass, JavaToGpuSurfaceProgram.Tables t, int every, int limit) {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            var out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(file), 1 << 16), 1 << 16));
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            bytes(out, rulesClass);
            bytes(out, t.perm());
            out.writeInt(t.oct().length);
            for (double v : t.oct()) out.writeDouble(v);
            ints(out, t.config());
            out.writeInt(t.factors().length);
            for (double v : t.factors()) out.writeDouble(v);
            ints(out, t.table());
            bytes(out, t.kinds());
            bytes(out, t.flags());
            out.writeBoolean(t.parallel());
            LOGGER.info("surface capture: program and every {}th batch, {} batches, to {}", every, limit, file);
            return new SurfaceCapture(file, out, every, limit);
        } catch (IOException e) {
            LOGGER.warn("surface capture: cannot write {} -> no capture ({})", file, e.toString());
            return null;
        }
    }

    /**
     * GPU thread, after a batch's host buffers are filled and before they are flipped: copies the sampled batches' buffers and
     * hands them to the writer thread.
     * @param chunks the batch's chunk count
     * @param buffers storage, metadata, heightmap, windows and chunk parameters, each filled up to its position
     */
    void batch(int chunks, ByteBuffer... buffers) {
        if (done || seenBatches++ % every != 0) {
            return;
        }
        byte[][] copies = new byte[buffers.length][];
        for (int i = 0; i < buffers.length; i++) {
            ByteBuffer view = buffers[i].duplicate();
            view.flip();
            copies[i] = new byte[view.remaining()];
            view.get(copies[i]);
        }
        boolean last = ++written >= limit;
        if (last) {
            done = true;
        }
        writer.execute(() -> {
            try {
                out.writeInt(chunks);
                out.writeInt(copies.length);
                for (byte[] c : copies) bytes(out, c);
                if (last) finish();
            } catch (IOException e) {
                LOGGER.warn("surface capture: write failed ({}) -> stopped", e.toString());
                done = true;
            }
        });
    }

    /** Ends the file now (fewer batches than asked when the dimension closes first). Any thread. */
    void close() {
        if (!done) {
            done = true;
            writer.execute(this::finishQuietly);
        }
        writer.shutdown();
    }

    /** Waits for the writer thread to end the file (tests). */
    void await() throws InterruptedException {
        writer.shutdown();
        writer.awaitTermination(1, java.util.concurrent.TimeUnit.MINUTES);
    }

    private void finishQuietly() {
        try {
            finish();
        } catch (IOException e) {
            LOGGER.warn("surface capture: close failed ({})", e.toString());
        }
    }

    /** Writer thread: the end marker, then closes the gzip stream. */
    private void finish() throws IOException {
        out.writeInt(0);
        out.close();
        LOGGER.info("surface capture: {} batches written to {}", written, file);
    }

    private static void bytes(DataOutputStream out, byte[] b) throws IOException {
        out.writeInt(b.length);
        out.write(b);
    }

    private static void ints(DataOutputStream out, int[] v) throws IOException {
        out.writeInt(v.length);
        for (int x : v) out.writeInt(x);
    }

    /** A captured batch: chunk count and its host buffers in upload order (storage, metadata, heightmap, windows, chunk parameters). */
    public record Batch(int chunks, byte[][] buffers) {}

    /** A read capture: the generated rules class, the tables, and the batches in capture order. */
    public record Capture(byte[] rulesClass, JavaToGpuSurfaceProgram.Tables tables, List<Batch> batches) {}

    /**
     * Reads a capture. A file the game did not finish (it exited first) yields the batches written before its end.
     * @param file capture file
     * @return the capture
     * @throws IOException when the file is not a capture
     */
    public static Capture read(Path file) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(file), 1 << 16), 1 << 16))) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION) {
                throw new IOException(file + " is not a surface capture of version " + VERSION);
            }
            byte[] rules = bytes(in);
            byte[] perm = bytes(in);
            double[] oct = doubles(in);
            int[] config = ints(in);
            double[] factors = doubles(in);
            int[] table = ints(in);
            byte[] kinds = bytes(in);
            byte[] flags = bytes(in);
            boolean parallel = in.readBoolean();
            var tables = new JavaToGpuSurfaceProgram.Tables(perm, oct, config, factors, table, kinds, flags, parallel);
            List<Batch> batches = new ArrayList<>();
            try {
                for (int chunks; (chunks = in.readInt()) > 0; ) {
                    byte[][] buffers = new byte[in.readInt()][];
                    for (int i = 0; i < buffers.length; i++) buffers[i] = bytes(in);
                    batches.add(new Batch(chunks, buffers));
                }
            } catch (EOFException truncated) {
                // the game exited before the end marker: keep the whole batches read so far
            }
            return new Capture(rules, tables, batches);
        }
    }

    private static byte[] bytes(DataInputStream in) throws IOException {
        byte[] b = new byte[in.readInt()];
        in.readFully(b);
        return b;
    }

    private static int[] ints(DataInputStream in) throws IOException {
        int[] v = new int[in.readInt()];
        for (int i = 0; i < v.length; i++) v[i] = in.readInt();
        return v;
    }

    private static double[] doubles(DataInputStream in) throws IOException {
        double[] v = new double[in.readInt()];
        for (int i = 0; i < v.length; i++) v[i] = in.readDouble();
        return v;
    }
}
