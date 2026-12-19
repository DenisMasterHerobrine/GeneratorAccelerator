package dev.denismasterherobrine.generatoraccelerator2.compat.moogs;

import dev.denismasterherobrine.generatoraccelerator2.carver.CarverRunner;
import dev.denismasterherobrine.generatoraccelerator2.compat.CompatAdapters;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.Reflect;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * The blocks Moog's Structure Lib keeps from the carvers ({@link MoogsMixins}), in GA2's carver runner. {@code CarverGuard.carving()}
 * is the guard its wrapper of {@code applyCarvers} noted for the chunk, null for a chunk without such structures nearby.
 * {@code keeps(x, y, z)} takes the block's position in the chunk and answers from the structures' boxes alone.
 */
public final class MoogsCarvers {
    private MoogsCarvers() {}

    private static final String GUARD = "com.finndog.moogs_structures.world.structures.CarverGuard";

    public static void register() {
        CompatAdapters.register(HookTargets.CARVER_ENTRY, MoogsMixins.STEP, () -> Reflect.type(GUARD) != null);
        CompatAdapters.register(HookTargets.CARVER_REPLAY, MoogsMixins.CARVER, MoogsCarvers::setUp);
    }

    private static boolean setUp() {
        Class<?> guard = Reflect.type(GUARD);
        if (guard == null) {
            return false;
        }
        MethodHandle carving;
        MethodHandle keeps;
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            carving = lookup.findStatic(guard, "carving", MethodType.methodType(guard)).asType(MethodType.methodType(Object.class));
            keeps = lookup.findVirtual(guard, "keeps", MethodType.methodType(boolean.class, int.class, int.class, int.class))
                .asType(MethodType.methodType(boolean.class, Object.class, int.class, int.class, int.class));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
        CarverRunner.keptBlocks = () -> {
            try {
                Object current = (Object) carving.invokeExact();
                return current == null ? null : (x, y, z) -> keeps(keeps, current, x, y, z);
            } catch (Throwable t) {
                throw Reflect.unchecked(t);
            }
        };
        return true;
    }

    private static boolean keeps(MethodHandle keeps, Object guard, int x, int y, int z) {
        try {
            return (boolean) keeps.invokeExact(guard, x, y, z);
        } catch (Throwable t) {
            throw Reflect.unchecked(t);
        }
    }
}
