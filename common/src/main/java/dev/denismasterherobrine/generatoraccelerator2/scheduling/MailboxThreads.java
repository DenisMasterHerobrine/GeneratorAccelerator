package dev.denismasterherobrine.generatoraccelerator2.scheduling;

import dev.denismasterherobrine.generatoraccelerator2.mixin.scheduling.UtilInvoker;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Own threads for a dimension's chunk scheduling mailboxes.
 *
 * <p>Vanilla runs the task sorter, the worldgen mailbox and the light mailbox on the shared worker pool.
 * A pool worker drains its own queue before it looks at other work. So once the steps run in parallel, the
 * mailboxes wait behind hundreds of step bodies, and dispatch stalls. The light engine, one thread's worth
 * of work by design, only gets to run when the pool runs dry, and so holds finished chunks back from FULL.
 * Here the sorter and the worldgen mailbox share one thread, and the light mailbox gets another. Both threads
 * only schedule and light, and nothing they run waits on the pool. What runs, and in what order within each
 * mailbox, is unchanged.
 */
public final class MailboxThreads {
    private MailboxThreads() {}

    private static final AtomicInteger IDS = new AtomicInteger();

    /**
     * A single daemon thread that exits after 30 s without work. Unless {@code threadPriorities} is off, it runs above
     * the worker pool, at Java priority 7 (Windows' "above normal"). Priorities 5 and 6 are both "normal" on Windows.
     * These threads are single stages that every chunk goes through. At the workers' priority, the system gave them a
     * time slice only now and then while the pool kept every processor busy. A light update of 10,000 entries took
     * 185-370 ms instead of a few. The threads wait parked when idle. They never outrank the thread that creates them.
     * That thread is the server thread, making the dimension's chunk map. Vanilla runs it at 8 on machines with more than
     * 4 processors. So mods that lower the integrated server's priority so the client renders smoothly (ModernFix) keep
     * that order.
     */
    public static Executor dedicated(String name) {
        int id = IDS.incrementAndGet();
        int priority = ThreadPriorities.pipeline();
        ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), task -> {
            Thread thread = new Thread(task, name + " #" + id);
            thread.setDaemon(true);
            thread.setPriority(priority);
            // as on vanilla's worker threads, which ran this work before: a crash report ends the game, anything else is logged
            thread.setUncaughtExceptionHandler(UtilInvoker::ga2$onThreadException);
            return thread;
        });
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }
}
