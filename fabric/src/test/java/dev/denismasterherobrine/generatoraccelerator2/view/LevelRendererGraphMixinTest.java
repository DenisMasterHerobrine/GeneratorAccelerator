package dev.denismasterherobrine.generatoraccelerator2.view;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The visibility graph's full rebuilds run on their own thread, from the camera of the moment they were scheduled. The sections at
 * the view's edge are kept when a rebuilt graph is shown.
 */
class LevelRendererGraphMixinTest {
    private static Optional<Class<?>> renderer() {
        try {
            return Optional.of(Class.forName("net.minecraft.client.renderer.LevelRenderer", false, LevelRendererGraphMixinTest.class.getClassLoader()));
        } catch (ClassNotFoundException | LinkageError e) {
            return Optional.empty();
        }
    }

    @Test
    void mixinApplied() {
        Optional<Class<?>> c = renderer();
        assumeTrue(c.isPresent(), "no client classes in this environment");
        for (String name : new String[] { "ga2$graphExecutor", "ga2$rebuild", "ga2$scheduledPosition", "ga2$scheduledBlock", "ga2$keepEdge", "ga2$beforeUpdate",
            "ga2$beforeFrustum", "ga2$reset" }) {
            assertTrue(Arrays.stream(c.get().getDeclaredMethods()).anyMatch(m -> m.getName().endsWith(name)), name);
        }
    }

    /** Distance 4 around chunk 0, 0 for the rebuild and around chunk 3, 0 for the camera now. */
    @Test
    void edgeIsBeyondTheRebuildAndWithinTheCamera() throws ReflectiveOperationException {
        Optional<Class<?>> c = renderer();
        assumeTrue(c.isPresent(), "no client classes in this environment");
        Method edge = Arrays.stream(c.get().getDeclaredMethods()).filter(m -> m.getName().endsWith("ga2$edge")).findFirst().orElseThrow();
        edge.setAccessible(true);
        // ahead: beyond the rebuild's distance, within the camera's, the square's corner included
        assertTrue((boolean) edge.invoke(null, 0, 0, 3, 0, 4, 6, 0));
        assertTrue((boolean) edge.invoke(null, 0, 0, 3, 0, 4, 7, 4));
        // decided by the rebuild
        assertFalse((boolean) edge.invoke(null, 0, 0, 3, 0, 4, 2, 0));
        assertFalse((boolean) edge.invoke(null, 0, 0, 3, 0, 4, 4, 4));
        // behind the camera, out of view
        assertFalse((boolean) edge.invoke(null, 0, 0, 3, 0, 4, -3, 0));
        // beyond both
        assertFalse((boolean) edge.invoke(null, 0, 0, 3, 0, 4, 9, 0));
    }
}
