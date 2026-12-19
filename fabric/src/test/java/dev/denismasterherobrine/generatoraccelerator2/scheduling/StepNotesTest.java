package dev.denismasterherobrine.generatoraccelerator2.scheduling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/** A note another mod leaves in a thread local at a step's start reaches its code on the worker. */
class StepNotesTest {
    private static final ThreadLocal<String> MOD = new ThreadLocal<>();

    private static final StepNotes.Note NOTE = new StepNotes.Note() {
        @Override
        public Object take() {
            String s = MOD.get();
            MOD.remove();
            return s;
        }

        @Override
        public void leave(Object note) {
            MOD.set((String) note);
        }
    };

    @Test
    void noteMovesToTheWorker() {
        StepNotes notes = new StepNotes();
        notes.register(NOTE);
        String[] seen = new String[2];
        MOD.set("overworld");
        Runnable work = notes.carry(() -> seen[0] = MOD.get());
        assertNull(MOD.get());
        CompletableFuture.runAsync(() -> {
            work.run();
            seen[1] = MOD.get();
        }).join();
        assertEquals("overworld", seen[0]);
        assertNull(seen[1]);
    }

    @Test
    void withoutNoteTheCallIsTheSame() {
        StepNotes notes = new StepNotes();
        notes.register(NOTE);
        Runnable call = () -> {};
        assertSame(call, notes.carry(call));
    }
}
