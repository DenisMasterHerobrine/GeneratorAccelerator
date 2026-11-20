package dev.denismasterherobrine.generatoraccelerator2.gpu;

import static org.junit.jupiter.api.Assertions.*;

import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.Apply;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.ChunkCompare;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.GpuWorldgen;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.JavaToGpuSurfaceProgram;
import dev.denismasterherobrine.generatoraccelerator2.gpu.surface.SurfaceBatches;
import dev.denismasterherobrine.generatoraccelerator2.surface.SurfaceHooks;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * The surface build kernel ({@code sbuild}) on a datapack's surface rules: Terralith's, as in the game run. The game's path: noise,
 * biomes and the surface on the GPU through {@code GpuWorldgen} and {@code SurfaceBatches}, the JavaToGpu backend, precision
 * {@code auto} (fp32, doubtful cells rechecked). The surface goes in batches of exactly {@code ga2.bench.wave} chunks (the bench
 * pumps its own {@code SurfaceBatches} on the world's surface program), as small as the game's (6 to 7 chunks on average). A batch
 * costs about a millisecond almost whatever its size (the longest column walk), so the time per chunk depends on the batch size
 * first; compare runs at the same batch size.
 *
 * <p>Squares of {@code side}² chunks are drawn (from the world seed) inside Chunky's 5000-block-radius square; the first warms up.
 * Kernel times come from OpenCL event profiling ({@code SurfaceBatches.DEVICE_NANOS}), per chunk asked. In every round
 * {@code ga2.bench.check} chunks the GPU built itself are compared with vanilla's surface on the CPU over the same noise, so the
 * bench also checks that a faster kernel stays exact.
 *
 * <pre>{@code
 * gradlew :fabric:testGpuBench --tests "*SurfaceBuildBench*" --no-configuration-cache
 *     -Dga2.bench.surface=true -Dga2.gpu.datapack=<Terralith jar or folder holding data/>
 *     [-Dga2.bench.side=12] [-Dga2.bench.rounds=16] [-Dga2.bench.wave=6] [-Dga2.bench.check=4]
 *     [-Dga2.compare.precision=auto] [-Dga2.gpu.seed=1234567]
 * }</pre>
 * Without {@code ga2.gpu.datapack} the bench runs on the vanilla overworld.
 */
@Tag("gpu-performance")
@EnabledIfSystemProperty(named = "ga2.bench.surface", matches = "true")
@Timeout(value = 30, unit = TimeUnit.MINUTES)
class SurfaceBuildBench {
    /** Half the side of Chunky's 5000-block-radius square, in chunks. */
    private static final int RADIUS = 312;

    private static void log(String fmt, Object... args) {
        System.out.println("[SurfaceBench] " + String.format(Locale.ROOT, fmt, args));
    }

    @Test
    void sbuild() throws Exception {
        assertTrue(Boolean.getBoolean("generatoraccelerator2.gpu.profile"), "needs -Dgeneratoraccelerator2.gpu.profile=true (testGpuBench sets it)");
        int side = Integer.getInteger("ga2.bench.side", 12), rounds = Integer.getInteger("ga2.bench.rounds", 16);
        int wave = Integer.getInteger("ga2.bench.wave", 6), check = Integer.getInteger("ga2.bench.check", 4);
        assertTrue(side >= 1 && side <= 64 && rounds >= 1 && wave >= 1 && check >= 0, "bounded side/rounds/wave/check");
        String precision = System.getProperty("ga2.compare.precision", "auto");
        try (var fixture = new GpuComparisonSupport("surface")) {
            var device = GpuComparisonSupport.device();
            GpuWorldgen world = null;
            try {
                world = fixture.open(device, "javatogpu", precision);
                var s = fixture.setup;
                log("device %s; %s", device.describe(), world.status());
                log("%d rounds of %d chunks after a warm-up round, surface asked %d chunks at a time, %d chunks a round checked against vanilla",
                    rounds, side * side, wave, check);
                // the bench's own batches on the world's surface program, pumped by this thread: each wave is one batch
                var own = new SurfaceBatches(device.cl, device.context, device.queue, device.hostQueue,
                    new JavaToGpuSurfaceProgram(device, world.surfaceSpec.javaPlan()), world.surfaceSpec, world.height, () -> {});
                try {
                    measure(s, world, own, side, rounds, wave, check);
                } finally {
                    device.cl.finish(device.queue);
                    own.close();
                }
            } finally {
                GpuComparisonSupport.close(device, world);
                GpuComparisonSupport.closeDevice(device);
            }
        }
    }

    /** The warm-up round and {@code rounds} measured ones, with the vanilla checks; prints the per-round and overall times. */
    private static void measure(GpuProbe.Setup s, GpuWorldgen world, SurfaceBatches own, int side, int rounds, int wave, int check) throws Exception {
        Random random = new Random(s.world.seed);
        List<double[]> usPerChunk = new ArrayList<>();
        List<Double> msPerBatch = new ArrayList<>();
        int checked = 0, asked = 0, toCpu = 0;
        long[] first = null;
        long allBatches = 0;
        for (int round = 0; round <= rounds; round++) {
            int ox = random.nextInt(2 * RADIUS - side) - RADIUS, oz = random.nextInt(2 * RADIUS - side) - RADIUS;
            long[] before = deviceNanos();
            long batches = SurfaceBatches.BATCHES.sum();
            long start = System.nanoTime();
            var r = GpuBuildBench.surfaceRound(s, world, ox, oz, side, wave, own);
            long wall = System.nanoTime() - start;
            long[] after = deviceNanos();
            long roundBatches = SurfaceBatches.BATCHES.sum() - batches;
            int n = r.results().size(), cpu = (int) r.results().stream().filter(SurfaceBatches.Result::cpu).count();
            assertTrue(n > 0, "no chunk reached the surface at " + ox + "," + oz);
            double[] us = new double[after.length];
            for (int k = 0; k < us.length; k++) {
                us[k] = (after[k] - before[k]) / 1e3 / n;
            }
            double batchMs = roundBatches == 0 ? 0 : (after[1] - before[1]) / 1e6 / roundBatches;
            log("%s at chunk %d,%d: %d chunks (%d left to the CPU), %d batches; sbuild %.1f us/chunk (%.2f ms/batch); sunpack %.1f, spack %.1f, sheights %.1f us/chunk; wall %.0f ms",
                round == 0 ? "warm-up" : "round " + round, ox, oz, n, cpu, roundBatches, us[1], batchMs, us[0], us[2], us[3], wall / 1e6);
            if (round == 0) {
                first = after;
            } else {
                usPerChunk.add(us);
                msPerBatch.add(batchMs);
                allBatches += roundBatches;
                asked += n;
                toCpu += cpu;
            }
            for (int i = 0, done = 0; i < n && done < check; i++) {
                // spread the checked chunks over the square
                int at = (int) ((long) i * 7919 % n);
                if (r.results().get(at).cpu()) {
                    continue;
                }
                String diff = compare(s, world, r, at);
                assertNull(diff, "surface of chunk " + r.positions().get(at) + " differs from vanilla's");
                done++;
                checked++;
            }
        }
        String[] names = SurfaceBatches.KERNELS;
        StringBuilder line = new StringBuilder();
        for (int k = 0; k < names.length; k++) {
            int kk = k;
            line.append(String.format(Locale.ROOT, " %s %.1f", names[k], median(usPerChunk.stream().mapToDouble(u -> u[kk]).toArray())));
        }
        log("medians of %d rounds, us/chunk:%s; sbuild %.2f ms/batch", rounds, line, median(msPerBatch.stream().mapToDouble(Double::doubleValue).toArray()));
        // the squares are the same every run (drawn from the seed), so the mean over all of them is the number to compare
        double mean = (deviceNanos()[1] - first[1]) / 1e3 / asked;
        log("sbuild over all %d rounds: %.1f us/chunk in batches of %.1f chunks (the game's /ga2 gpu: sbuild ms in all / surface chunks "
            + "asked, in its batches of 6 to 7 chunks)", rounds, mean, (double) asked / allBatches);
        log("%d chunks asked, %d left to the CPU; %d chunks identical to vanilla's surface", asked, toCpu, checked);
    }

    /** Device time of the surface kernels ({@link SurfaceBatches#KERNELS} order), ns since the process started. */
    private static long[] deviceNanos() {
        return Arrays.stream(SurfaceBatches.DEVICE_NANOS).mapToLong(a -> a.sum()).toArray();
    }

    private static double median(double[] xs) {
        double[] sorted = xs.clone();
        Arrays.sort(sorted);
        return sorted[sorted.length / 2];
    }

    /**
     * The GPU's surface of the round's chunk {@code at} against vanilla's on the CPU: two fresh chunks with the same biomes and the
     * GPU's noise; one gets the GPU's answer, the other vanilla's {@code buildSurface} with the round's neighbours' biomes.
     *
     * @return the first difference, or null
     */
    private static String compare(GpuProbe.Setup s, GpuWorldgen wg, GpuBuildBench.SurfaceRound r, int at) {
        ChunkPos p = r.positions().get(at);
        ProtoChunk gpu = GpuBuildBench.biomeChunk(s, wg, p.x, p.z, r.biome(p.x, p.z));
        ProtoChunk cpu = GpuBuildBench.biomeChunk(s, wg, p.x, p.z, r.biome(p.x, p.z));
        for (ProtoChunk c : new ProtoChunk[] { gpu, cpu }) {
            assertTrue(Apply.noise(wg, c, r.noise().get(at)), "noise not applied");
            c.setPersistedStatus(ChunkStatus.NOISE);
        }
        assertTrue(Apply.surface(wg, gpu, r.results().get(at)), "surface not applied");
        var w = s.world;
        BiomeManager biomes = new BiomeManager((x, y, z) -> {
            int cx = QuartPos.toSection(x), cz = QuartPos.toSection(z);
            ChunkAccess c = cx == p.x && cz == p.z ? cpu : r.chunk(cx, cz);
            return c.getNoiseBiome(x, y, z);
        }, w.zoomSeed);
        // the NoiseChunk the NOISE step leaves (without one, buildSurface makes it from the structures, which the bench has none of)
        w.noiseChunk(cpu);
        SurfaceHooks.runVanilla(() -> w.generator.buildSurface(cpu, w.generationContext(), w.randomState, null, biomes, w.registries.biomes,
            Blender.empty()));
        return ChunkCompare.blocks(cpu, gpu);
    }
}
