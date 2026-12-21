package dev.denismasterherobrine.generatoraccelerator2.carver;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.denismasterherobrine.generatoraccelerator2.mixin.scheduling.ChunkAccessAccessor;
import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import java.lang.reflect.Method;
import java.util.Arrays;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import org.junit.jupiter.api.Test;

/**
 * Simply Improved Terrain runs the carvers before it fills the terrain. The chunk keeps its NoiseChunk and its masks then. They go
 * once a chunk with a surface is carved.
 */
public class EarlyCarversTest {
    @Test
    void onlyTheCarverStepReleasesTheFill() throws ReflectiveOperationException {
        TerrainHarness.World w = TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 5L);
        ProtoChunk chunk = w.emptyChunk(4, 9);
        w.noiseChunk(chunk);
        chunk.getOrCreateCarvingMask(GenerationStep.Carving.AIR).set(3, 20, 3);
        Method carved = Arrays.stream(NoiseBasedChunkGenerator.class.getDeclaredMethods())
            .filter(m -> m.getName().contains("ga2$carved") && m.getParameterCount() == 2).findFirst().orElseThrow();
        carved.setAccessible(true);

        chunk.setPersistedStatus(ChunkStatus.BIOMES);
        carved.invoke(null, chunk, GenerationStep.Carving.AIR);
        assertNotNull(((ChunkAccessAccessor) (ChunkAccess) chunk).ga2$noiseChunk(), "the fill is still to come");
        assertNotNull(chunk.getCarvingMask(GenerationStep.Carving.AIR), "the carver step is still to come");

        chunk.setPersistedStatus(ChunkStatus.SURFACE);
        carved.invoke(null, chunk, GenerationStep.Carving.AIR);
        assertNull(((ChunkAccessAccessor) (ChunkAccess) chunk).ga2$noiseChunk(), "nothing reads the NoiseChunk after the carver step");
    }
}
