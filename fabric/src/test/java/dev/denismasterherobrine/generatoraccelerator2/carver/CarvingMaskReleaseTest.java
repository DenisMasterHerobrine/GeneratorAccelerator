package dev.denismasterherobrine.generatoraccelerator2.carver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import java.lang.reflect.Field;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.placement.CarvingMaskPlacement;
import org.junit.jupiter.api.Test;

/**
 * A carved chunk drops the mask of a step no {@code carving_mask} placement reads, and keeps the mask of a step one reads
 * ({@link CarvingMaskRelease}). Vanilla's {@code seagrass_simple} reads the liquid step. A request for a dropped mask is noticed.
 */
public class CarvingMaskReleaseTest {
    @Test
    void unreadStepsAreDropped() throws ReflectiveOperationException {
        TerrainHarness.World w = TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 5L);
        // the placement made by the registries' data (seagrass_simple). Made here too, in case the harness made none.
        CarvingMaskPlacement.forStep(GenerationStep.Carving.LIQUID);
        ProtoChunk chunk = w.emptyChunk(2, -3);
        assertTrue(HookTargets.allowed(HookTargets.CARVER_MASK_RELEASE), "hook stood down: " + HookTargets.foreign(HookTargets.CARVER_MASK_RELEASE));
        CarvingMask air = chunk.getOrCreateCarvingMask(GenerationStep.Carving.AIR);
        for (int y = -60; y < 100; y += 3) {
            air.set(5, y, 7);
        }
        chunk.getOrCreateCarvingMask(GenerationStep.Carving.LIQUID).set(1, 10, 1);
        long released = CarvingMaskRelease.RELEASED.sum();
        CarvingMaskRelease.carved(chunk, GenerationStep.Carving.AIR);
        CarvingMaskRelease.carved(chunk, GenerationStep.Carving.LIQUID);
        assertNull(chunk.getCarvingMask(GenerationStep.Carving.AIR), "no placement reads the air step: " + CarvingMaskRelease.stats());
        assertNotNull(chunk.getCarvingMask(GenerationStep.Carving.LIQUID), "seagrass_simple reads the liquid step");
        assertEquals(released + 1, CarvingMaskRelease.RELEASED.sum());

        Field broken = CarvingMaskRelease.class.getDeclaredField("broken");
        broken.setAccessible(true);
        long late = CarvingMaskRelease.LATE_READS.sum();
        try {
            chunk.getOrCreateCarvingMask(GenerationStep.Carving.AIR);
            assertEquals(late + 1, CarvingMaskRelease.LATE_READS.sum(), "a request for the dropped mask is noticed");
        } finally {
            // the drop stays on for the other tests of this run
            broken.setBoolean(null, false);
        }
    }
}
