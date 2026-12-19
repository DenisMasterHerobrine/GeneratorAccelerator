package dev.denismasterherobrine.generatoraccelerator2.scheduling;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.annotation.Nullable;

/**
 * Notes other mods leave in a thread local at the start of a step, for their own code inside the generator call. Vanilla runs the
 * whole step on one thread. GA2 runs the generator call on a worker ({@link ParallelSteps}), which takes the notes with it.
 */
public final class StepNotes {
    /** The notes of the STRUCTURE_STARTS step. */
    public static final StepNotes STRUCTURE_STARTS = new StepNotes();
    /** The notes of the CARVERS step. */
    public static final StepNotes CARVERS = new StepNotes();
    /** The notes of the FEATURES step. */
    public static final StepNotes FEATURES = new StepNotes();

    /** One mod's note. */
    public interface Note {
        /** Takes the note off this thread. Null when there is none. */
        @Nullable
        Object take();

        /** Leaves {@code note} on this thread. */
        void leave(Object note);
    }

    private final List<Note> notes = new CopyOnWriteArrayList<>();

    StepNotes() {}

    public void register(Note note) {
        notes.add(note);
    }

    /** A note left at the start of every step, for code that runs in any of the steps GA2 moves. */
    public static void registerForAll(Note note) {
        STRUCTURE_STARTS.register(note);
        CARVERS.register(note);
        FEATURES.register(note);
    }

    /** {@code call} with the notes of the current thread. The notes are gone from the worker's thread after the call. */
    Runnable carry(Runnable call) {
        Runnable work = call;
        for (Note note : notes) {
            Object value = note.take();
            if (value != null) {
                work = with(note, value, work);
            }
        }
        return work;
    }

    private static Runnable with(Note note, Object value, Runnable work) {
        return () -> {
            note.leave(value);
            try {
                work.run();
            } finally {
                note.take();
            }
        };
    }
}
