package dev.denismasterherobrine.generatoraccelerator2.view;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.scheduling.ThreadPriorities;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.TracingExecutor;
import net.minecraft.util.Mth;
import org.slf4j.Logger;

/**
 * Own threads for the client's section meshes and its section occlusion graph.
 *
 * <p>Vanilla builds both on the shared worker pool. The integrated server generates, lights and loads chunks on that
 * same pool. A pool worker drains its own queue before it takes work from outside. So while the server keeps the pool
 * busy, a mesh or a graph rebuild waits behind the server's tasks. A stale graph comes from an old camera position. It
 * stops at sections that are not meshed yet, and the sections behind them drop out of view until the next rebuild.
 * Sections then vanish and come back as the camera moves. Here meshes and graph rebuilds run on threads of their own.
 * What runs, and its results, are unchanged.
 */
public final class RenderThreads {
    private RenderThreads() {}

    private static final Logger LOGGER = Ga2Log.get("Render");

    /** {@code -Dgeneratoraccelerator2.renderThreads=false} keeps vanilla's shared pool. */
    public static final boolean ENABLED = !"false".equals(System.getProperty("generatoraccelerator2.renderThreads"));
    /**
     * {@code -Dgeneratoraccelerator2.renderThreads.keepEdge=false} shows a rebuilt graph as vanilla does
     * ({@code SectionOcclusionGraphMixin}).
     */
    public static final boolean KEEP_EDGE = !"false".equals(System.getProperty("generatoraccelerator2.renderThreads.keepEdge"));
    /** Chunks beyond the view distance that a graph's section tree has room for on every side. */
    private static final int EDGE_ROOM = 4;
    private static volatile TracingExecutor mesh;
    private static volatile TracingExecutor graph;

    /** The executor for section meshes. */
    public static TracingExecutor mesh(TracingExecutor vanilla) {
        if (!ENABLED) {
            return vanilla;
        }
        TracingExecutor e = mesh;
        if (e == null) {
            synchronized (RenderThreads.class) {
                e = mesh;
                if (e == null) {
                    int threads = meshThreads();
                    int priority = workerPriority();
                    e = new TracingExecutor(pool("GA2 Section Mesh", threads, priority));
                    mesh = e;
                    LOGGER.info("section meshes: {} own threads at priority {} -> on (-Dgeneratoraccelerator2.renderThreads=false for the shared pool)", threads, priority);
                }
            }
        }
        return e;
    }

    /**
     * The executor for full rebuilds of the section occlusion graph. One rebuild runs at a time. Its one thread runs
     * at the worker pool's priority, or above it with {@code threadPriorities} on high. A rebuild starts from the
     * camera of its start. The longer it takes, the further the camera has moved when it is shown. It takes at most one
     * processor thread, so the server thread keeps the others.
     */
    public static TracingExecutor graph(TracingExecutor vanilla) {
        if (!ENABLED) {
            return vanilla;
        }
        TracingExecutor e = graph;
        if (e == null) {
            synchronized (RenderThreads.class) {
                e = graph;
                if (e == null) {
                    int priority = ThreadPriorities.graph(workerPriority());
                    e = new TracingExecutor(pool("GA2 Section Graph", 1, priority));
                    graph = e;
                    LOGGER.info("visibility graph: own thread at priority {}, sections at the view's edge kept {}", priority,
                        KEEP_EDGE ? "-> on (-Dgeneratoraccelerator2.renderThreads.keepEdge=false for vanilla)" : "-> off");
                }
            }
        }
        return e;
    }

    /**
     * The view distance a graph's section tree is made for. The tree sorts its sections into a cube. Vanilla's cube starts at
     * the view's western and northern edge, and its side is rounded up to a power of two. All its spare room lies to the east and
     * south, and at some distances there is hardly any. The sections kept at the view's edge need room on every side. The
     * distance returned puts the view in the middle of a cube with room for {@link #EDGE_ROOM} more chunks around it. The tree
     * finds the same sections in view, and lists the nearest ones first as before.
     */
    public static int treeDistance(int viewDistance) {
        if (!KEEP_EDGE) {
            return viewDistance;
        }
        int side = Mth.smallestEncompassingPowerOfTwo((viewDistance + EDGE_ROOM) * 2 + 1);
        return (side - 1) / 2;
    }

    /** Half the processor threads, from 1 to 8. {@code -Dgeneratoraccelerator2.renderThreads.mesh=N} sets the count. */
    private static int meshThreads() {
        int fallback = Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors() / 2));
        try {
            int n = Integer.parseInt(System.getProperty("generatoraccelerator2.renderThreads.mesh", "0"));
            return n > 0 ? Math.min(n, 64) : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    /**
     * The priority of the shared worker pool's threads, where vanilla meshes. Mods may change it. ModernFix runs the pool and
     * the integrated server below normal priority. Meshing above them would take the processor from the server thread while
     * the camera moves, and chunk generation would stall.
     */
    private static int workerPriority() {
        int priority = 0;
        try {
            for (Thread t : Thread.getAllStackTraces().keySet()) {
                if (t.getName().startsWith("Worker-Main-")) {
                    priority = Math.max(priority, t.getPriority());
                }
            }
        } catch (SecurityException e) {
            // no access to the other threads
        }
        return priority > 0 ? priority : Thread.NORM_PRIORITY;
    }

    /** Daemon threads that exit after 30 s without work. */
    private static ExecutorService pool(String name, int threads, int priority) {
        AtomicInteger ids = new AtomicInteger();
        ThreadPoolExecutor executor = new ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), task -> {
            Thread thread = new Thread(task, name + " #" + ids.incrementAndGet());
            thread.setDaemon(true);
            thread.setPriority(priority);
            thread.setUncaughtExceptionHandler((t, ex) -> LOGGER.error("uncaught exception on {}", t.getName(), ex));
            return thread;
        });
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }
}
