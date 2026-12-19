package dev.denismasterherobrine.generatoraccelerator2.testutil;

import dev.denismasterherobrine.generatoraccelerator2.dfc.analysis.SkyBounds;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.BoundSampler;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.ChunkBinding;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.FastFill;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.FillHeights;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.LazyInterpolation;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.MapAllMemo;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Single-threaded CPU time per chunk of the BIOMES and NOISE steps (the bulk of worldgen CPU) over fresh chunk
 * positions, with GA2's switchable noise-step changes on and off, so changes of a few percent can be measured
 * without the noise of a server run. {@code gradlew test --tests "*PipelineBench*" -Dga2.bench=true}
 */
@EnabledIfSystemProperty(named = "ga2.bench", matches = "true")
public class PipelineBench {
    private static final int SIDE = 8;

    @Test
    void biomesAndNoise() {
        TerrainHarness.World world = TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 1234567L);
        int rounds = Integer.getInteger("ga2.bench.rounds", 12);
        String[] setups = { "all on", "memo off", "lazy interpolation off", "column heightmaps off", "fast fill off", "sampler columns off", "sky corners off",
            "sparse corners off", "shorter cell program off", "deferred density off", "those three off", "8 octaves cut" };
        // the same world with the old blended noise's 8 weakest limit octaves left out
        String was = System.getProperty("generatoraccelerator2.approx.terrainOctaves");
        System.setProperty("generatoraccelerator2.approx.terrainOctaves", "8");
        TerrainHarness.World cut = new TerrainHarness.World(TerrainHarness.Preset.OVERWORLD, 1234567L);
        if (was == null) {
            System.clearProperty("generatoraccelerator2.approx.terrainOctaves");
        } else {
            System.setProperty("generatoraccelerator2.approx.terrainOctaves", was);
        }
        List<List<long[]>> times = new ArrayList<>();
        for (int s = 0; s < setups.length; s++) {
            times.add(new ArrayList<>());
        }
        int origin = 0;
        // -Dga2.bench.setups=0,4 runs only those setups (indexes into the list above)
        Set<Integer> only = new HashSet<>();
        for (String part : System.getProperty("ga2.bench.setups", "").split(",")) {
            if (!part.isBlank()) {
                only.add(Integer.parseInt(part.trim()));
            }
        }
        TerrainHarness.World[] worlds = new TerrainHarness.World[setups.length];
        for (int r = -3; r < rounds; r++) {
            origin += SIDE + 2;
            for (int s = 0; s < setups.length; s++) {
                if (!only.isEmpty() && !only.contains(s)) {
                    continue;
                }
                set(s);
                try {
                    // every setup fills the same chunks, in a world of its own, so a round's times compare like with like
                    if (worlds[s] == null) {
                        worlds[s] = s == 0 ? world : s == 11 ? cut : new TerrainHarness.World(TerrainHarness.Preset.OVERWORLD, 1234567L);
                    }
                    long[] t = run(worlds[s], origin);
                    if (r >= 0) {
                        times.get(s).add(t);
                    }
                } finally {
                    set(0);
                }
            }
        }
        int chunks = SIDE * SIDE;
        System.out.println("[PipelineBench] switches: " + System.getProperties().stringPropertyNames().stream().filter(p -> p.startsWith("generatoraccelerator2.")).map(p -> p + "=" + System.getProperty(p)).sorted().toList());
        for (int s = 0; s < setups.length; s++) {
            if (times.get(s).isEmpty()) {
                continue;
            }
            long[] biomes = times.get(s).stream().mapToLong(t -> t[0]).sorted().toArray();
            long[] noise = times.get(s).stream().mapToLong(t -> t[1]).sorted().toArray();
            // the noise step against "all on" on the same chunks, round by round
            String paired = "";
            if (s != 0 && times.get(0).size() == times.get(s).size()) {
                double[] delta = new double[noise.length];
                for (int i = 0; i < delta.length; i++) {
                    delta[i] = (times.get(s).get(i)[1] - times.get(0).get(i)[1]) / 1000.0 / chunks;
                }
                java.util.Arrays.sort(delta);
                paired = String.format(Locale.ROOT, ", noise against all on %+.1f us/chunk (quartiles %+.1f, %+.1f)", delta[delta.length / 2],
                    delta[delta.length / 4], delta[3 * delta.length / 4]);
            }
            System.out.printf(Locale.ROOT, "[PipelineBench] %-24s biomes %7.1f us/chunk, noise %7.1f us/chunk (median of %d rounds)%s%n", setups[s],
                biomes[biomes.length / 2] / 1000.0 / chunks, noise[noise.length / 2] / 1000.0 / chunks, biomes.length, paired);
        }
    }

    private static void set(int setup) {
        MapAllMemo.setEnabled(setup != 1);
        LazyInterpolation.ENABLED = setup != 2;
        FillHeights.ENABLED = setup != 3;
        FastFill.ENABLED = setup != 4;
        BoundSampler.COLUMNS = setup != 5;
        SkyBounds.ENABLED = setup != 6;
        ChunkBinding.SPARSE = setup != 7 && setup != 10;
        ChunkBinding.CELL_VARIANTS = setup != 8 && setup != 10;
        FastFill.DEFER_DENSITY = setup != 9 && setup != 10;
    }

    /** @return nanoseconds spent in BIOMES and NOISE over a SIDE x SIDE grid of fresh chunks */
    private static long[] run(TerrainHarness.World world, int origin) {
        ProtoChunk[] chunks = new ProtoChunk[SIDE * SIDE];
        long t0 = System.nanoTime();
        for (int i = 0; i < chunks.length; i++) {
            ProtoChunk chunk = world.emptyChunk(origin + i % SIDE, 3000 + i / SIDE);
            world.noiseChunk(chunk);
            world.generator.createBiomes(Runnable::run, world.randomState, Blender.empty(), null, chunk).join();
            chunk.setStatus(ChunkStatus.BIOMES);
            chunks[i] = chunk;
        }
        long t1 = System.nanoTime();
        for (ProtoChunk chunk : chunks) {
            world.generator.fillFromNoise(Runnable::run, Blender.empty(), world.randomState, null, chunk).join();
        }
        long t2 = System.nanoTime();
        return new long[] { t1 - t0, t2 - t1 };
    }

}
