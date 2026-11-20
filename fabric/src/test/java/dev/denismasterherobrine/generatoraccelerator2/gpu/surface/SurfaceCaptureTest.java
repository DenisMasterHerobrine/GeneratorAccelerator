package dev.denismasterherobrine.generatoraccelerator2.gpu.surface;

import static org.junit.jupiter.api.Assertions.*;

import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.JavaToGpuSurfaceProgram;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A surface capture reads back as written: the program, the sampled batches only, and the batches of a file the game left unfinished. */
class SurfaceCaptureTest {
    private static final JavaToGpuSurfaceProgram.Tables TABLES = new JavaToGpuSurfaceProgram.Tables(new byte[] { 1, 2, 3 },
        new double[] { 0.5, -1.25 }, new int[] { 384, -64, 7 }, new double[] { 3.0 }, new int[] { 9, 8 }, new byte[] { 4 },
        new byte[] { 5, 6 }, true);

    /** A batch's five host buffers, filled up to their positions as {@code SurfaceBatches.pack} leaves them. */
    private static ByteBuffer[] buffers(int seed) {
        ByteBuffer[] b = new ByteBuffer[5];
        for (int i = 0; i < b.length; i++) {
            b[i] = ByteBuffer.allocate(64);
            for (int k = 0; k <= i + seed; k++) b[i].put((byte) (seed * 10 + k));
        }
        return b;
    }

    @Test
    void readsBackTheProgramAndTheSampledBatches(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("surface.cap");
        var capture = SurfaceCapture.open(file, new byte[] { 42, 43 }, TABLES, 2, 10);
        for (int b = 0; b < 5; b++) capture.batch(b + 1, buffers(b));
        capture.close();
        capture.await();
        var read = SurfaceCapture.read(file);
        assertArrayEquals(new byte[] { 42, 43 }, read.rulesClass());
        assertArrayEquals(TABLES.oct(), read.tables().oct());
        assertArrayEquals(TABLES.config(), read.tables().config());
        assertArrayEquals(TABLES.flags(), read.tables().flags());
        assertTrue(read.tables().parallel());
        assertEquals(3, read.batches().size(), "every second of five batches, from the first");
        int[] chunks = read.batches().stream().mapToInt(SurfaceCapture.Batch::chunks).toArray();
        assertArrayEquals(new int[] { 1, 3, 5 }, chunks);
        var third = read.batches().get(2);
        ByteBuffer[] expected = buffers(4);
        for (int i = 0; i < 5; i++) {
            ByteBuffer e = expected[i].flip();
            byte[] bytes = new byte[e.remaining()];
            e.get(bytes);
            assertArrayEquals(bytes, third.buffers()[i], "buffer " + i + " holds only what was filled");
        }
    }

    @Test
    void stopsAtTheLimitAndKeepsAnUnfinishedFilesBatches(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("limit.cap");
        var capture = SurfaceCapture.open(file, new byte[] { 1 }, TABLES, 1, 2);
        for (int b = 0; b < 4; b++) capture.batch(7, buffers(b));
        capture.await();
        assertEquals(2, SurfaceCapture.read(file).batches().size());
        byte[] whole = Files.readAllBytes(file);
        // the game exited mid-write: the gzip stream ends early
        Path cut = dir.resolve("cut.cap");
        Files.write(cut, Arrays.copyOf(whole, whole.length - 12));
        var read = SurfaceCapture.read(cut);
        assertTrue(read.batches().size() <= 2);
        assertArrayEquals(new byte[] { 1 }, read.rulesClass());
    }
}
