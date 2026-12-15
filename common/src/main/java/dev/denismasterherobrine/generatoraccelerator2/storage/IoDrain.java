package dev.denismasterherobrine.generatoraccelerator2.storage;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import it.unimi.dsi.fastutil.ints.Int2BooleanFunction;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.Util;

/**
 * A region storage's IO mailbox runs its queued tasks back to back.
 *
 * <p>Vanilla's mailbox runs one task per turn and then asks its executor for the next turn. For the IO workers the executor is
 * the IO pool, which hands each turn to an idle thread. The thread that just ran a task is not idle yet at that moment, so every
 * task wakes another thread: a load, the note of a save and the write of a save each cost a hand-over between two "IO-Worker"
 * threads, several thousand a second while chunks generate. The work in between is often a few microseconds.
 *
 * <p>Here a turn of a mailbox on the IO pool takes up to {@link #MAX_TASKS} tasks. They are the same tasks in the same order
 * (the mailbox's own queue decides, requests before writes), each run once by one thread at a time. The pool starts a thread
 * whenever it needs one, so no other mailbox waits for this one. Mailboxes on other executors keep one task per turn.
 * {@code -Dgeneratoraccelerator2.ioDrain=false} turns it off, as does another mod's change to the mailbox's turn
 * ({@link HookTargets#STORAGE_IO_DRAIN}).
 */
public final class IoDrain {
    private IoDrain() {}

    private static final boolean SWITCH = !"false".equals(System.getProperty("generatoraccelerator2.ioDrain"));
    private static final HookTargets.Hook HOOK = HookTargets.hook(HookTargets.STORAGE_IO_DRAIN);
    /** Tasks per turn at most. */
    public static final int MAX_TASKS = 256;
    /** {@code pollUntil}'s test: whether another task may run after {@code ran} of them. */
    public static final Int2BooleanFunction MANY = ran -> ran < MAX_TASKS;

    public static final LongAdder TURNS = new LongAdder();
    public static final LongAdder TASKS = new LongAdder();

    /** Whether a mailbox on {@code dispatcher} takes several tasks per turn. */
    public static boolean appliesTo(Executor dispatcher) {
        return SWITCH && dispatcher == Util.ioPool() && HOOK.allowed();
    }

    /** A turn ran {@code tasks} tasks. */
    public static void ran(int tasks) {
        TURNS.increment();
        TASKS.add(tasks);
    }

    public static String stats() {
        long turns = TURNS.sum();
        long tasks = TASKS.sum();
        String state = !SWITCH ? " (off by -Dgeneratoraccelerator2.ioDrain=false)"
            : HookTargets.inspected(HookTargets.STORAGE_IO_DRAIN) && !HookTargets.allowed(HookTargets.STORAGE_IO_DRAIN)
                ? " (off: " + HookTargets.foreign(HookTargets.STORAGE_IO_DRAIN) + " change it)" : "";
        return String.format(Locale.ROOT, "IO threads' tasks run back to back: %,d tasks in %,d turns (%.1f each, %,d hand-overs between threads left out)",
            tasks, turns, turns == 0 ? 0.0 : (double) tasks / turns, Math.max(0, tasks - turns)) + state;
    }

    public static void resetCounts() {
        TURNS.reset();
        TASKS.reset();
    }
}
