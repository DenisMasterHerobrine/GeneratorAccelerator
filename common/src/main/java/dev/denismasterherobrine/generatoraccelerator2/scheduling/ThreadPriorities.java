package dev.denismasterherobrine.generatoraccelerator2.scheduling;

import java.util.Locale;

/**
 * The priorities of GA2's own threads, from {@code threadPriorities} in {@code scheduling.toml}. Threads take their priority when
 * they start. Callers always set it, because a new thread starts with its creator's priority, and vanilla runs the server thread
 * at 8 on machines with more than 4 processors.
 */
public final class ThreadPriorities {
    private ThreadPriorities() {}

    enum Level {
        OFF, BALANCED, HIGH;

        /** An unknown name gives the default. */
        static Level of(String name) {
            return switch (name.trim().toLowerCase(Locale.ROOT)) {
                case "off" -> OFF;
                case "high" -> HIGH;
                default -> BALANCED;
            };
        }
    }

    private static final int NORMAL = Thread.NORM_PRIORITY;
    /** Windows' "above normal". Windows runs 5 and 6 alike. */
    private static final int RAISED = Thread.NORM_PRIORITY + 2;

    private static Level level() {
        return Level.of(SchedulingConfig.threadPriorities());
    }

    private static int creator() {
        return Thread.currentThread().getPriority();
    }

    /** The chunk scheduling and light threads, which every chunk waits for. Never above the current thread. */
    public static int pipeline() {
        return pipeline(level(), creator());
    }

    static int pipeline(Level level, int creator) {
        return Math.min(level == Level.OFF ? NORMAL : RAISED, creator);
    }

    /** The chunk packet threads, which the server thread waits for. */
    public static int packets() {
        return packets(level(), creator());
    }

    static int packets(Level level, int creator) {
        return level == Level.HIGH ? Math.max(NORMAL + 1, creator) : pipeline(level, creator);
    }

    /** The client's visibility graph thread. {@code workers} is the worker pool's priority. */
    public static int graph(int workers) {
        return level() == Level.HIGH ? Math.max(NORMAL + 1, workers) : workers;
    }

    /** The GPU program builds. They keep several processors busy for seconds, so only {@code high} raises them. */
    public static int gpuBuild() {
        return gpuBuild(level(), creator());
    }

    static int gpuBuild(Level level, int creator) {
        return level == Level.HIGH ? NORMAL + 3 : Math.min(NORMAL, creator);
    }

    /** The stall watch. It sleeps nearly all the time, and only its wake-ups must be on time. */
    public static int stallWatch() {
        return level() == Level.OFF ? Math.min(NORMAL, creator()) : Thread.MAX_PRIORITY;
    }

    /** Work nothing waits for yet. */
    public static int background() {
        return level() == Level.OFF ? Math.min(NORMAL, creator()) : Thread.MIN_PRIORITY;
    }
}
