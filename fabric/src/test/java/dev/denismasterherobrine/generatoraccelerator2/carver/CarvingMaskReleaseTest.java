package dev.denismasterherobrine.generatoraccelerator2.carver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import java.lang.reflect.Field;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ProtoChunk;
import org.junit.jupiter.api.Test;

/** A carved chunk drops its carving mask ({@link CarvingMaskRelease}). A request for a dropped mask is noticed. */
public class CarvingMaskReleaseTest {
    @Test
    void carvedChunkDropsItsMask() throws ReflectiveOperationException {
        TerrainHarness.World w = TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 5L);
        ProtoChunk chunk = w.emptyChunk(2, -3);
        assertTrue(HookTargets.allowed(HookTargets.CARVER_MASK_RELEASE), "hook stood down: " + HookTargets.foreign(HookTargets.CARVER_MASK_RELEASE));
        CarvingMask mask = chunk.getOrCreateCarvingMask();
        for (int y = -60; y < 100; y += 3) {
            mask.set(5, y, 7);
        }
        long released = CarvingMaskRelease.RELEASED.sum();
        CarvingMaskRelease.carved(chunk);
        assertNull(chunk.getCarvingMask(), "nothing reads the mask of a carved chunk: " + CarvingMaskRelease.stats());
        assertEquals(released + 1, CarvingMaskRelease.RELEASED.sum());

        Field broken = CarvingMaskRelease.class.getDeclaredField("broken");
        broken.setAccessible(true);
        long late = CarvingMaskRelease.LATE_READS.sum();
        try {
            chunk.getOrCreateCarvingMask();
            assertEquals(late + 1, CarvingMaskRelease.LATE_READS.sum(), "a request for the dropped mask is noticed");
        } finally {
            // the drop stays on for the other tests of this run
            broken.setBoolean(null, false);
        }
    }
}
