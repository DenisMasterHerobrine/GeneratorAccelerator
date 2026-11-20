package dev.denismasterherobrine.generatoraccelerator2.fabric.gametest;

import dev.denismasterherobrine.generatoraccelerator2.gpu.Gpu;
import dev.denismasterherobrine.generatoraccelerator2.scheduling.StepTrace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * End-to-end worldgen throughput on a real server: square regions of the default overworld are generated through the
 * server's own chunk map up to {@code FULL} (noise, surface, carvers, features, light), as a player or a pregenerator
 * would get them. The GPU mode comes from the usual switches ({@code generatoraccelerator2.gpu}, {@code .gpu.codegen},
 * {@code .gpu.precision}), so one run measures one mode.
 *
 * <p>A warm-up region is generated first (program builds, JIT); then {@code ga2.gametest.rounds} regions of
 * {@code ga2.gametest.side}² chunks far from spawn, each timed from its tickets to its last {@code FULL} chunk. Each
 * round prints chunks per second and the process CPU time spent per chunk, and appends a JSON line to
 * {@code ga2.gametest.output}.</p>
 */
public final class WorldgenBenchmark implements FabricGameTest {
    private static final Logger LOG = LoggerFactory.getLogger("GA2/WorldgenBench");
    /** Keeps a measured chunk at FULL until its round ends; never times out. */
    private static final TicketType<ChunkPos> TICKET = TicketType.create("ga2_worldgen_bench", Comparator.comparingLong(ChunkPos::toLong));
    /** Chunks between region centres: rounds never share a chunk, nor the lower-status ring around them. */
    private static final int SPACING = 96;
    /** The thread that hands chunk requests to the server thread without blocking it. */
    private static final java.util.concurrent.ExecutorService REQUESTS = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "GA2 bench requests"); t.setDaemon(true); return t;
    });
    /** Ticks between rounds for the previous region's tickets to drop and its chunks to start unloading. */
    private static final int PAUSE_TICKS = 60;

    // the game test server ticks as fast as it can (about 0.1 ms idle), so a tick budget is no time limit
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 1_000_000_000)
    public void generateRegions(GameTestHelper helper) {
        int side = Integer.getInteger("ga2.gametest.side", 32), rounds = Integer.getInteger("ga2.gametest.rounds", 3);
        int warmup = Integer.getInteger("ga2.gametest.warmupSide", 16);
        List<Region> regions = new ArrayList<>();
        regions.add(new Region("warmup", 3000, 3000, warmup));
        for (int r = 0; r < rounds; r++) regions.add(new Region("round" + r, 4000 + r * SPACING, 4000, side));
        Run run = new Run(helper.getLevel(), regions);
        helper.succeedWhen(() -> {
            try {
                run.tick();
            } catch (RuntimeException e) {
                LOG.error("[WorldgenBench] failed", e);
                throw e;
            }
            if (!run.finished()) throw new GameTestAssertException("generating " + run.describe());
        });
    }

    /** One square of chunks centred on a chunk. */
    private record Region(String label, int centerX, int centerZ, int side) {
        List<ChunkPos> chunks() {
            List<ChunkPos> out = new ArrayList<>(side * side);
            int x0 = centerX - side / 2, z0 = centerZ - side / 2;
            for (int x = 0; x < side; x++) for (int z = 0; z < side; z++) out.add(new ChunkPos(x0 + x, z0 + z));
            return out;
        }
    }

    /** Drives the regions one after another from the server thread's ticks. */
    private static final class Run {
        private final ServerLevel level;
        private final List<Region> regions;
        private int next, pause;
        private Region current;
        private List<ChunkPos> chunks;
        private final AtomicInteger done = new AtomicInteger(), failed = new AtomicInteger();
        private final AtomicLong lastDone = new AtomicLong();
        private long start, cpuStart;
        private boolean finished;
        /** {@code ga2.gametest.inFlight}: 0 requests a region at once; N keeps at most N chunks pending, like a pregenerator. */
        private static final int IN_FLIGHT = Integer.getInteger("ga2.gametest.inFlight", 0);
        private int issued;

        Run(ServerLevel level, List<Region> regions) { this.level = level; this.regions = regions; }

        boolean finished() { return finished; }

        String describe() { return current == null ? "nothing yet" : current.label() + " " + done.get() + "/" + chunks.size(); }

        /** Server tick starts and chunk completion times of the round, for {@link #tickPacing}. */
        private final java.util.List<Long> ticks = java.util.Collections.synchronizedList(new ArrayList<>()),
            completions = java.util.Collections.synchronizedList(new ArrayList<>());

        void tick() {
            ticks.add(System.nanoTime());
            if (finished) return;
            if (current != null) {
                if (done.get() < chunks.size()) return;
                if (failed.get() > 0) throw new IllegalStateException(failed.get() + " chunks of " + current.label() + " failed to generate");
                report();
                ServerChunkCache cache = level.getChunkSource();
                if (IN_FLIGHT <= 0) for (ChunkPos pos : chunks) cache.removeRegionTicket(TICKET, pos, 0, pos);
                current = null; pause = PAUSE_TICKS;
            }
            if (pause-- > 0) return;
            if (!settled()) return;
            if (next == regions.size()) {
                Gpu.statusLines().forEach(line -> LOG.info("[WorldgenBench] {}", line));
                dev.denismasterherobrine.generatoraccelerator2.parallellight.ParallelLight.statusLines().forEach(line -> LOG.info("[WorldgenBench] light: {}", line));
                finished = true;
                return;
            }
            begin(regions.get(next++));
        }

        /** Loaded chunk count and when it last changed, while the previous region unloads. */
        private int lastLoaded = -1;
        private long loadedSince, settleStart;
        /** {@code ga2.gametest.settleMs}: how long the loaded chunk count must stay put before the next round (default 0: do not wait; the count did not move in the measured runs). */
        private static final long SETTLE_NS = Long.getLong("ga2.gametest.settleMs", 0L) * 1_000_000L;

        /**
         * Whether the previous region has unloaded: the loaded chunk count has not changed for {@link #SETTLE_NS}. Otherwise the server
         * thread would still be saving the old chunks while the next round's chunks wait for it to promote them to FULL.
         */
        private boolean settled() {
            if (SETTLE_NS <= 0) return true;
            long now = System.nanoTime();
            int loaded = level.getChunkSource().getLoadedChunksCount();
            if (lastLoaded < 0) settleStart = now;
            if (loaded != lastLoaded) { lastLoaded = loaded; loadedSince = now; }
            if (now - loadedSince < SETTLE_NS && now - settleStart < 60_000_000_000L) return false;
            LOG.info("[WorldgenBench] settled at {} loaded chunks after {} ms", loaded, (now - settleStart) / 1_000_000);
            lastLoaded = -1;
            return true;
        }

        private void begin(Region region) {
            current = region; chunks = region.chunks(); done.set(0); failed.set(0);
            ServerChunkCache cache = level.getChunkSource();
            if (StepTrace.ENABLED) StepTrace.reset();
            ticks.clear(); completions.clear();
            threadCpu = threadCpu();
            start = System.nanoTime(); cpuStart = cpuNanos(); lastDone.set(start);
            issued = 0;
            lightTasks = dev.denismasterherobrine.generatoraccelerator2.light.LightTasks.snapshot();
            lightLayers = dev.denismasterherobrine.generatoraccelerator2.light.LightLayers.snapshot();
            lightParts = dev.denismasterherobrine.generatoraccelerator2.parallellight.ParallelLightStats.parts();
            startSampler();
            topUp();
        }

        /** Light sums at the round's start, for the round's light lines. */
        private long[] lightTasks, lightLayers, lightParts;

        /** Pool samples of the round: every millisecond, the workers running and the steps queued ({@link #poolLoad}). */
        private volatile Thread sampler;
        private final StringBuilder timeline = new StringBuilder();
        private long samples, activeSum, queuedSum, idleWhileQueued, queueEmpty;

        private void startSampler() {
            samples = activeSum = queuedSum = idleWhileQueued = queueEmpty = 0;
            timeline.setLength(0);
            java.util.concurrent.ExecutorService bg = net.minecraft.Util.backgroundExecutor();
            if (!(bg instanceof java.util.concurrent.ForkJoinPool pool)) return;
            Thread t = new Thread(() -> {
                int parallelism = pool.getParallelism();
                long sliceStart = System.nanoTime(), sliceSamples = 0, sliceActive = 0, sliceQueued = 0;
                long[] cpu = groupCpu();
                while (sampler == Thread.currentThread()) {
                    int active = pool.getActiveThreadCount(), queued = dev.denismasterherobrine.generatoraccelerator2.scheduling.StepLane.queued();
                    samples++; activeSum += active; queuedSum += queued;
                    if (queued > 0 && active < parallelism) idleWhileQueued++;
                    if (queued == 0) queueEmpty++;
                    sliceSamples++; sliceActive += active; sliceQueued += queued;
                    long now = System.nanoTime();
                    if (now - sliceStart >= 200_000_000L) {
                        long[] next = groupCpu();
                        double span = now - sliceStart;
                        timeline.append(String.format(Locale.ROOT, " %.1fs:%d/%d/%d/L%.1f/S%.1f", (now - start) / 1e9, sliceActive / sliceSamples, sliceQueued / sliceSamples,
                            done.get(), (next[0] - cpu[0]) / span, (next[1] - cpu[1]) / span));
                        cpu = next;
                        sliceStart = now; sliceSamples = sliceActive = sliceQueued = 0;
                    }
                    java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);
                }
            }, "GA2 bench sampler");
            t.setDaemon(true);
            sampler = t;
            t.start();
        }

        /** CPU time so far of the light threads (every thread named "GA2 Light...") and of the server thread, in ns. */
        private static long[] groupCpu() {
            var bean = ManagementFactory.getThreadMXBean();
            long light = 0, server = 0;
            for (java.lang.management.ThreadInfo info : bean.getThreadInfo(bean.getAllThreadIds())) {
                if (info == null) continue;
                String name = info.getThreadName();
                if (name.startsWith("GA2 Light")) light += Math.max(0, bean.getThreadCpuTime(info.getThreadId()));
                else if (name.equals("Server thread")) server += Math.max(0, bean.getThreadCpuTime(info.getThreadId()));
            }
            return new long[] { light, server };
        }

        /** The pool's load over the round, and per 200 ms: active workers / queued steps / chunks done / light threads' cores / server thread's cores. */
        private String poolLoad() {
            Thread t = sampler;
            sampler = null;
            if (t == null) return "pool: not a ForkJoinPool";
            try { t.join(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            if (samples == 0) return "pool: no samples";
            return String.format(Locale.ROOT, "pool: %.1f workers active, %.0f steps queued on average; queue empty %.0f%% of the time, "
                + "steps queued beside idle workers %.0f%%; timeline (active/queued/done/light cores/server cores):%s", activeSum / (double) samples, queuedSum / (double) samples,
                100.0 * queueEmpty / samples, 100.0 * idleWhileQueued / samples, timeline);
        }

        /** Requests chunks in row order: all at once, or as a pregenerator does, at most {@link #IN_FLIGHT} not yet FULL (server thread). */
        private void topUp() {
            ServerChunkCache cache = level.getChunkSource();
            while (issued < chunks.size() && (IN_FLIGHT <= 0 || issued - done.get() < IN_FLIGHT)) {
                ChunkPos pos = chunks.get(issued++);
                cache.addRegionTicket(TICKET, pos, 0, pos);
                // on the server thread getChunkFuture waits for the chunk (managedBlock); from another thread it only queues the request
                CompletableFuture.supplyAsync(() -> cache.getChunkFuture(pos.x, pos.z, ChunkStatus.FULL, true), REQUESTS)
                    .thenCompose(future -> future).whenComplete((result, error) -> {
                    if (error != null || result == null || !result.isSuccess()) failed.incrementAndGet();
                    lastDone.accumulateAndGet(System.nanoTime(), Math::max);
                    completions.add(System.nanoTime());
                    done.incrementAndGet();
                    if (IN_FLIGHT > 0) {
                        // a pregenerator lets a finished chunk go and asks for the next one
                        level.getServer().execute(() -> { cache.removeRegionTicket(TICKET, pos, 0, pos); topUp(); });
                    }
                });
            }
        }

        private void report() {
            String pool = poolLoad();
            if (current.label().equals("warmup")) {
                LOG.info("[WorldgenBench] warm-up: {} chunks in {} s", chunks.size(), String.format(Locale.ROOT, "%.2f", (lastDone.get() - start) / 1e9));
                return;
            }
            double seconds = (lastDone.get() - start) / 1e9, cpuSeconds = (cpuNanos() - cpuStart) / 1e9;
            int count = chunks.size();
            String mode = mode() + (IN_FLIGHT > 0 ? "-stream" + IN_FLIGHT : "");
            String line = String.format(Locale.ROOT, "%s %s: %d chunks to FULL in %.2f s = %.1f chunks/s; CPU %.2f ms/chunk, %.1f cores busy",
                mode, current.label(), count, seconds, count / seconds, cpuSeconds * 1e3 / count, cpuSeconds / seconds);
            LOG.info("[WorldgenBench] {}", line);
            LOG.info("[WorldgenBench]   busy threads (cores): {}", threadLoad(seconds));
            LOG.info("[WorldgenBench]   {}", tickPacing());
            LOG.info("[WorldgenBench]   {}", pool);
            LOG.info("[WorldgenBench]   {}", dev.denismasterherobrine.generatoraccelerator2.light.LightTasks.report(lightTasks, count));
            LOG.info("[WorldgenBench]   {}", dev.denismasterherobrine.generatoraccelerator2.light.LightLayers.report(lightLayers, count));
            LOG.info("[WorldgenBench]   {}", dev.denismasterherobrine.generatoraccelerator2.parallellight.ParallelLightStats.partsReport(lightParts, count));
            if (StepTrace.ENABLED) {
                for (String step : StepTrace.report().split("\n")) LOG.info("[WorldgenBench]   steps: {}", step);
            }
            String json = String.format(Locale.ROOT, "{\"mode\":\"%s\",\"round\":\"%s\",\"chunks\":%d,\"seconds\":%.4f,\"chunksPerSecond\":%.2f,"
                + "\"cpuMsPerChunk\":%.3f,\"coresBusy\":%.2f,\"threads\":%d}%n", mode, current.label(), count, seconds, count / seconds,
                cpuSeconds * 1e3 / count, cpuSeconds / seconds, Runtime.getRuntime().availableProcessors());
            String output = System.getProperty("ga2.gametest.output");
            if (output != null) {
                try {
                    Path file = Path.of(output);
                    if (file.getParent() != null) Files.createDirectories(file.getParent());
                    Files.writeString(file, json, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }

        /** @return the GPU switches of this run, e.g. {@code gpu-javatogpu-fp64} or {@code cpu} */
        private static String mode() {
            if (!Boolean.parseBoolean(System.getProperty("generatoraccelerator2.gpu", "true"))) return "cpu";
            return "gpu-" + (dev.denismasterherobrine.generatoraccelerator2.gpu.GpuConfig.javaToGpu() ? "javatogpu" : "manual") + "-"
                + System.getProperty("generatoraccelerator2.gpu.precision", "auto");
        }

        /**
         * @return how chunk completions fall within server ticks: a generation paced by ticks finishes its chunks right after
         *     each tick starts, a free-running one spreads them over the tick
         */
        private String tickPacing() {
            long[] t, c;
            synchronized (ticks) { t = ticks.stream().mapToLong(Long::longValue).toArray(); }
            synchronized (completions) { c = completions.stream().mapToLong(Long::longValue).sorted().toArray(); }
            if (t.length < 2 || c.length == 0) return "tick pacing: too few ticks";
            int[] phase = new int[10]; int counted = 0;
            for (long at : c) {
                int i = java.util.Arrays.binarySearch(t, at); i = i >= 0 ? i : -i - 2;
                if (i < 0 || i + 1 >= t.length) continue;
                double f = (double) (at - t[i]) / (t[i + 1] - t[i]);
                phase[Math.min(9, (int) (f * 10))]++; counted++;
            }
            double tickMs = (t[t.length - 1] - t[0]) / 1e6 / (t.length - 1);
            StringBuilder out = new StringBuilder(String.format(Locale.ROOT, "tick pacing: %d ticks of avg %.1f ms; completions per tenth of a tick:", t.length - 1, tickMs));
            for (int p : phase) out.append(' ').append(counted == 0 ? 0 : Math.round(100.0 * p / counted)).append('%');
            return out.toString();
        }

        /** CPU time per live thread id at the round's start. */
        private java.util.Map<Long, Long> threadCpu = java.util.Map.of();

        private static java.util.Map<Long, Long> threadCpu() {
            var bean = ManagementFactory.getThreadMXBean();
            java.util.Map<Long, Long> out = new java.util.HashMap<>();
            for (long id : bean.getAllThreadIds()) out.put(id, bean.getThreadCpuTime(id));
            return out;
        }

        /**
         * @param seconds round wall time
         * @return CPU time of the round per thread group (digits in names dropped), in cores, busiest first
         */
        private String threadLoad(double seconds) {
            var bean = ManagementFactory.getThreadMXBean();
            java.util.Map<String, Double> groups = new java.util.TreeMap<>();
            for (long id : bean.getAllThreadIds()) {
                var info = bean.getThreadInfo(id);
                long now = bean.getThreadCpuTime(id);
                if (info == null || now < 0) continue;
                double used = (now - threadCpu.getOrDefault(id, 0L)) / 1e9 / seconds;
                groups.merge(info.getThreadName().replaceAll("\\d+", "#"), used, Double::sum);
            }
            return groups.entrySet().stream().filter(e -> e.getValue() >= 0.02)
                .sorted(java.util.Map.Entry.<String, Double>comparingByValue().reversed())
                .map(e -> String.format(Locale.ROOT, "%s %.2f", e.getKey(), e.getValue())).collect(java.util.stream.Collectors.joining(", "));
        }

        private static long cpuNanos() {
            return ((com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean()).getProcessCpuTime();
        }
    }
}
