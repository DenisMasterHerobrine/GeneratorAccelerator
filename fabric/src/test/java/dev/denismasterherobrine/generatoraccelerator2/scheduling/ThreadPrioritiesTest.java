package dev.denismasterherobrine.generatoraccelerator2.scheduling;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.denismasterherobrine.generatoraccelerator2.scheduling.ThreadPriorities.Level;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/** {@link ThreadPriorities}: what each setting gives the threads, and that the default reaches a real thread. */
class ThreadPrioritiesTest {
    /** The priority of a mailbox thread created by a thread of the given priority. */
    private static int mailboxPriority(int creator) throws Exception {
        CompletableFuture<Integer> got = new CompletableFuture<>();
        Thread t = new Thread(() -> MailboxThreads.dedicated("test mailbox").execute(() -> got.complete(Thread.currentThread().getPriority())));
        t.setPriority(creator);
        t.start();
        return got.get();
    }

    @Test
    void balancedIsTheDefault() throws Exception {
        assertEquals(Level.BALANCED, Level.of(SchedulingConfig.threadPriorities()));
        assertEquals(Level.BALANCED, Level.of("typo"));
        assertEquals(7, mailboxPriority(8), "below the server thread's 8");
        assertEquals(5, mailboxPriority(5), "no raise where the server thread runs at normal priority");
        assertEquals(3, mailboxPriority(3), "never above its creator");
    }

    @Test
    void balancedRaisesOnlyThePipeline() {
        assertEquals(7, ThreadPriorities.packets(Level.BALANCED, 8));
        assertEquals(5, ThreadPriorities.packets(Level.BALANCED, 5));
        assertEquals(5, ThreadPriorities.gpuBuild(Level.BALANCED, 8));
    }

    @Test
    void offRaisesNothing() {
        assertEquals(Level.OFF, Level.of("Off"));
        assertEquals(5, ThreadPriorities.pipeline(Level.OFF, 8));
        assertEquals(5, ThreadPriorities.packets(Level.OFF, 8));
        assertEquals(5, ThreadPriorities.gpuBuild(Level.OFF, 8));
        assertEquals(3, ThreadPriorities.pipeline(Level.OFF, 3));
    }

    @Test
    void highIsTheOldBehaviour() {
        assertEquals(7, ThreadPriorities.pipeline(Level.HIGH, 8));
        assertEquals(6, ThreadPriorities.packets(Level.HIGH, 5));
        assertEquals(8, ThreadPriorities.packets(Level.HIGH, 8));
        assertEquals(8, ThreadPriorities.gpuBuild(Level.HIGH, 5));
    }
}
