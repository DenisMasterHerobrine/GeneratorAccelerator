package dev.denismasterherobrine.generatoraccelerator2.gpu.surface;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The surface timeline keeps each minute apart, averages per batch and per chunk, and drops minutes older than its ring. */
public class SurfaceTimelineTest {
    private static final long MIN = 60_000L;

    @Test
    void minutesAreKeptApart() {
        SurfaceTimeline t = new SurfaceTimeline();
        long base = 1_000L * MIN; // 16:40 UTC
        // minute 0: two timed batches of 10 chunks
        t.add(base + 1_000, 10, 20_000_000L, 10_000_000L, 2_000_000L, 4_000_000L);
        t.add(base + 2_000, 10, 40_000_000L, 30_000_000L, 4_000_000L, 8_000_000L);
        // minute 1: one batch without device times
        t.add(base + MIN + 5, 4, 4_000_000L, 40_000_000L, -1, -1);
        List<String> lines = t.lines(base + MIN + 30_000, ZoneOffset.UTC);
        assertEquals(2, lines.size(), String.join("\n", lines));
        assertEquals("    16:40  2 batches of 10.0 chunks: chunks waited for a batch 3.00 ms, batch 20.00 ms (queued on the device 3.00, kernels 6.00)",
            lines.get(0));
        assertEquals("    16:41  1 batches of 4.0 chunks: chunks waited for a batch 1.00 ms, batch 40.00 ms", lines.get(1));
    }

    @Test
    void oldMinutesLeave() {
        SurfaceTimeline t = new SurfaceTimeline();
        long base = 2_000L * MIN;
        t.add(base, 1, 0, 1_000_000L, -1, -1);
        // the same ring slot a whole ring later starts afresh
        long later = base + SurfaceTimeline.MINUTES * MIN;
        t.add(later, 2, 0, 3_000_000L, -1, -1);
        List<String> lines = t.lines(later, ZoneOffset.UTC);
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).contains("1 batches of 2.0 chunks"), lines.get(0));
        // past the shown window
        assertTrue(t.lines(later + SurfaceTimeline.SHOWN * MIN, ZoneOffset.UTC).isEmpty());
        assertFalse(t.lines(later + (SurfaceTimeline.SHOWN - 1) * MIN, ZoneOffset.UTC).isEmpty());
    }
}
