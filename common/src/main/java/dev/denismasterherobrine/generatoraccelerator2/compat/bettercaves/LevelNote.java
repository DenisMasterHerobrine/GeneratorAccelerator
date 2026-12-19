package dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves;

import dev.denismasterherobrine.generatoraccelerator2.scheduling.StepNotes;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerLevel;

/**
 * A level Better Caves keeps in a thread local for its own code further down a chunk step. {@link StepNotes} takes it to the worker that
 * runs the step.
 */
public final class LevelNote implements StepNotes.Note {
    private static final String CONTEXTS = "com.yungnickyoung.minecraft.bettercaves.worldgen.context.";
    /**
     * Builds before 2.0.6: set around every step, for the mod's liquid step on the aquifer's answers. An answer without it
     * keeps the aquifer's own liquid. Newer builds have another class under this name.
     */
    private static final String AQUIFER = CONTEXTS + "AquiferContext";

    private final MethodHandle pop;
    private final MethodHandle level;
    private final MethodHandle push;

    private LevelNote(Class<?> context) throws ReflectiveOperationException {
        MethodHandles.Lookup lookup = MethodHandles.publicLookup();
        this.pop = lookup.findStatic(context, "pop", MethodType.methodType(context)).asType(MethodType.methodType(Object.class));
        this.level = lookup.findVirtual(context, "getServerLevel", MethodType.methodType(ServerLevel.class))
            .asType(MethodType.methodType(ServerLevel.class, Object.class));
        this.push = lookup.findStatic(context, "push", MethodType.methodType(void.class, ServerLevel.class));
    }

    /** The note kept by {@code context}, or null when this build of the mod has no such class. */
    @Nullable
    private static LevelNote of(String context) {
        try {
            return new LevelNote(Class.forName(context, true, LevelNote.class.getClassLoader()));
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    /** The mod's carver needs no note here. The mod sets its other one at the start of the generator call, on the worker. */
    public static void register() {
        LevelNote aquifer = of(AQUIFER);
        if (aquifer != null) {
            StepNotes.registerForAll(aquifer);
        }
    }

    @Override
    public Object take() {
        try {
            Object context = pop.invokeExact();
            return context == null ? null : (ServerLevel) level.invokeExact(context);
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    @Override
    public void leave(Object note) {
        try {
            push.invokeExact((ServerLevel) note);
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }
}
