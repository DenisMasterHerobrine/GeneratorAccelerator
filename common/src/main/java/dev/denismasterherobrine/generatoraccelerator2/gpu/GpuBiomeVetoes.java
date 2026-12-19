package dev.denismasterherobrine.generatoraccelerator2.gpu;

import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiPredicate;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.BiomeSource;

/**
 * Chunks whose biomes another mod's handled change decides at some positions ({@code compat/<modid>}). The GPU fills the biomes of
 * every other chunk. These go to the CPU's biome step, which runs the change.
 */
public final class GpuBiomeVetoes {
    private GpuBiomeVetoes() {}

    public static final LongAdder VETOED = new LongAdder();

    private static volatile BiPredicate<BiomeSource, ChunkPos> cpu = (s, p) -> false;

    public static synchronized void register(BiPredicate<BiomeSource, ChunkPos> test) {
        cpu = cpu.or(test);
    }

    /** Whether the chunk's biomes have to come from the CPU's step. */
    public static boolean cpu(BiomeSource source, ChunkPos pos) {
        if (cpu.test(source, pos)) {
            VETOED.increment();
            return true;
        }
        return false;
    }
}
