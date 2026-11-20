package dev.denismasterherobrine.generatoraccelerator2.gpu.surface;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Surface batches minute by minute, for {@code /ga2 gpu}. A total over the whole run hides a device that got slower halfway: in one
 * benchmark the workers' wait for surface answers doubled in the last two minutes. Each minute keeps where a batch's time went: the
 * chunks' wait for a batch, the batch's wait in the device's queue (behind other work and its own uploads), its kernels, and its
 * whole time from launch until the GPU thread saw it done. The GPU thread records; any thread reads.
 */
public final class SurfaceTimeline {
    /** Minutes kept. */
    static final int MINUTES = 30;
    /** Minutes {@link #lines} shows at most. */
    static final int SHOWN = 15;

    private final long[] minute = new long[MINUTES];
    private final long[] batches = new long[MINUTES];
    private final long[] chunks = new long[MINUTES];
    private final long[] slotWait = new long[MINUTES];
    private final long[] total = new long[MINUTES];
    private final long[] timed = new long[MINUTES];
    private final long[] queued = new long[MINUTES];
    private final long[] kernels = new long[MINUTES];

    /** The run's timeline. */
    public static final SurfaceTimeline RUN = new SurfaceTimeline();

    /**
     * Adds a finished batch.
     * @param millis wall clock when it finished ({@link System#currentTimeMillis})
     * @param n chunks in the batch
     * @param slotWaitNanos the chunks' summed wait from their request to the batch's launch
     * @param totalNanos from the launch until the GPU thread saw the batch done
     * @param queuedNanos from enqueueing the first kernel until it started on the device, or -1 without device times
     * @param kernelNanos from the first kernel's start to the last kernel's end, or -1 without device times
     */
    public synchronized void add(long millis, int n, long slotWaitNanos, long totalNanos, long queuedNanos, long kernelNanos) {
        long m = millis / 60_000L;
        int i = (int) Math.floorMod(m, (long) MINUTES);
        if (minute[i] != m) {
            minute[i] = m;
            batches[i] = chunks[i] = slotWait[i] = total[i] = timed[i] = queued[i] = kernels[i] = 0;
        }
        batches[i]++;
        chunks[i] += n;
        slotWait[i] += slotWaitNanos;
        total[i] += totalNanos;
        if (queuedNanos >= 0 && kernelNanos >= 0) {
            timed[i]++;
            queued[i] += queuedNanos;
            kernels[i] += kernelNanos;
        }
    }

    /**
     * One line per minute with batches, oldest first, of the last {@link #SHOWN} minutes up to {@code nowMillis}. Times are averages
     * per batch in ms, the chunks' wait per chunk.
     */
    public synchronized List<String> lines(long nowMillis, ZoneId zone) {
        long now = nowMillis / 60_000L;
        List<String> out = new ArrayList<>();
        for (long m = now - SHOWN + 1; m <= now; m++) {
            int i = (int) Math.floorMod(m, (long) MINUTES);
            if (minute[i] != m || batches[i] == 0) {
                continue;
            }
            long b = batches[i];
            StringBuilder s = new StringBuilder(String.format(Locale.ROOT, "    %s  %,d batches of %.1f chunks: chunks waited for a batch %.2f ms, batch %.2f ms",
                LocalTime.ofInstant(Instant.ofEpochMilli(m * 60_000L), zone).withSecond(0).withNano(0), b, (double) chunks[i] / b,
                slotWait[i] / 1e6 / chunks[i], total[i] / 1e6 / b));
            if (timed[i] > 0) {
                s.append(String.format(Locale.ROOT, " (queued on the device %.2f, kernels %.2f)", queued[i] / 1e6 / timed[i], kernels[i] / 1e6 / timed[i]));
            }
            out.add(s.toString());
        }
        return out;
    }
}
