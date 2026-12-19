package dev.denismasterherobrine.generatoraccelerator2.view;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Optional;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.junit.jupiter.api.Test;

/** The section occlusion graph keeps the sections at the view's edge when a rebuilt graph is shown. */
class SectionGraphMixinTest {
    private static Optional<Class<?>> client(String name) {
        try {
            return Optional.of(Class.forName("net.minecraft.client.renderer." + name, true, SectionGraphMixinTest.class.getClassLoader()));
        } catch (ClassNotFoundException | LinkageError e) {
            return Optional.empty();
        }
    }

    private static boolean has(Class<?> c, String suffix) {
        return Arrays.stream(c.getDeclaredMethods()).anyMatch(m -> m.getName().endsWith(suffix));
    }

    @Test
    void mixinApplied() {
        Optional<Class<?>> c = client("SectionOcclusionGraph");
        assumeTrue(c.isPresent(), "no client classes in this environment");
        for (String name : new String[] { "ga2$keepEdge", "ga2$keepChunk", "ga2$beforeUpdate", "ga2$beforeFrustum", "ga2$rebuild", "ga2$reset" }) {
            assertTrue(has(c.get(), name), name);
        }
        assertTrue(has(client("SectionOcclusionGraph$GraphStorage").orElseThrow(), "ga2$treeDistance"), "the tree's room");
    }

    /** Distance 4 around chunk 0, 0 for the rebuild and around chunk 3, 0 for the camera now. */
    @Test
    void edgeIsBeyondTheRebuildAndWithinTheCamera() throws ReflectiveOperationException {
        Optional<Class<?>> c = client("SectionOcclusionGraph");
        assumeTrue(c.isPresent(), "no client classes in this environment");
        Method edge = Arrays.stream(c.get().getDeclaredMethods()).filter(m -> m.getName().endsWith("ga2$edge")).findFirst().orElseThrow();
        edge.setAccessible(true);
        // ahead: beyond the rebuild's distance, within the camera's
        assertTrue((boolean) edge.invoke(null, 0, 0, 3, 0, 4, 6, 0));
        // decided by the rebuild
        assertFalse((boolean) edge.invoke(null, 0, 0, 3, 0, 4, 2, 0));
        // behind the camera, out of view
        assertFalse((boolean) edge.invoke(null, 0, 0, 3, 0, 4, -3, 0));
        // beyond both
        assertFalse((boolean) edge.invoke(null, 0, 0, 3, 0, 4, 9, 0));
    }

    /** The tree's box holds the view and four more chunks on every side, at every view distance. */
    @Test
    void treeHasRoomAroundTheView() throws ReflectiveOperationException {
        Optional<Class<?>> c = client("Octree");
        assumeTrue(c.isPresent(), "no client classes in this environment");
        var root = c.get().getDeclaredField("root");
        root.setAccessible(true);
        for (int distance = 2; distance <= 64; distance++) {
            int made = RenderThreads.treeDistance(distance);
            Object tree = c.get().getConstructor(SectionPos.class, int.class, int.class, int.class).newInstance(SectionPos.of(100, 5, -100), made, 24, -64);
            Object branch = root.get(tree);
            var field = branch.getClass().getDeclaredField("boundingBox");
            field.setAccessible(true);
            BoundingBox box = (BoundingBox) field.get(branch);
            int room = distance + 4;
            assertTrue(box.minX() <= (100 - room) * 16 && box.maxX() >= (100 + room) * 16 + 15, "x at " + distance + ": " + box);
            assertTrue(box.minZ() <= (-100 - room) * 16 && box.maxZ() >= (-100 + room) * 16 + 15, "z at " + distance + ": " + box);
            // at most one level more than vanilla's
            assertTrue(box.getXSpan() <= 2 * 16 * Mth.smallestEncompassingPowerOfTwo(distance * 2 + 1), "side at " + distance + ": " + box);
        }
    }
}
