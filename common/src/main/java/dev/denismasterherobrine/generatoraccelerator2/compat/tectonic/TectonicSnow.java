package dev.denismasterherobrine.generatoraccelerator2.compat.tectonic;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.compat.CompatAdapters;
import dev.denismasterherobrine.generatoraccelerator2.compat.FeatureTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.OptionalInt;

/**
 * Tectonic's snow start offset, read as Tectonic's biome mixin reads it, on every call. Tectonic 3 keeps it at
 * {@code ConfigHandler.getState().general.snowStartOffset}, Tectonic 2 at {@code ConfigHandler.getConfig().featuresModule().snowStartOffset()}.
 * Used for the GPU's surface temperature. The value is read when a surface spec is made, and again before each chunk's surface
 * ({@code SurfaceSpec.current}). A changed config leaves the surface to the CPU.
 */
public final class TectonicSnow {
    private TectonicSnow() {}

    private static volatile Object reader;
    private static final Object NONE = new Object();

    /** {@code state}: () to the config state, {@code general}: state to the part with the offset, {@code offset}: that part to the int. */
    private record Reader(MethodHandle state, MethodHandle general, MethodHandle offset) {}

    /** The offset, or empty when this version of Tectonic keeps it elsewhere. */
    public static OptionalInt offset() {
        Object r = reader;
        if (r == null) {
            synchronized (TectonicSnow.class) {
                r = reader;
                if (r == null) {
                    reader = r = resolve();
                }
            }
        }
        if (!(r instanceof Reader rd)) {
            return OptionalInt.empty();
        }
        try {
            Object state = rd.state.invoke();
            Object general = rd.general.invoke(state);
            return OptionalInt.of((int) rd.offset.invoke(general));
        } catch (Throwable t) {
            return OptionalInt.empty();
        }
    }

    private static Object resolve() {
        ClassLoader loader = TectonicSnow.class.getClassLoader();
        Throwable first;
        try {
            return tectonic3(loader);
        } catch (Throwable t) {
            first = t;
        }
        try {
            return tectonic2(loader);
        } catch (Throwable t) {
            Ga2Log.get("Compat").info("Tectonic snow start offset unreadable ({}; {}) -> GPU surface off", first.toString(), t.toString());
            return NONE;
        }
    }

    /** {@code ConfigHandler.getState().general.snowStartOffset}, public fields. */
    private static Reader tectonic3(ClassLoader loader) throws Throwable {
        Class<?> handler = Class.forName("dev.worldgen.tectonic.config.ConfigHandler", true, loader);
        Method getState = handler.getMethod("getState");
        Field generalField = getState.getReturnType().getField("general");
        Field offsetField = generalField.getType().getField("snowStartOffset");
        if (offsetField.getType() != int.class) {
            throw new NoSuchFieldException("snowStartOffset is a " + offsetField.getType());
        }
        MethodHandles.Lookup lookup = MethodHandles.publicLookup();
        MethodHandle state = lookup.unreflect(getState).asType(MethodType.methodType(Object.class));
        MethodHandle general = lookup.unreflectGetter(generalField).asType(MethodType.methodType(Object.class, Object.class));
        MethodHandle offset = lookup.unreflectGetter(offsetField).asType(MethodType.methodType(int.class, Object.class));
        if (state.invoke() == null) {
            throw new IllegalStateException("no config loaded");
        }
        return new Reader(state, general, offset);
    }

    /** {@code ConfigHandler.getConfig().featuresModule().snowStartOffset()}, record accessors. */
    private static Reader tectonic2(ClassLoader loader) throws Throwable {
        Class<?> handler = Class.forName("dev.worldgen.tectonic.config.ConfigHandler", true, loader);
        Method getConfig = handler.getMethod("getConfig");
        Method features = getConfig.getReturnType().getMethod("featuresModule");
        Method offsetMethod = features.getReturnType().getMethod("snowStartOffset");
        if (offsetMethod.getReturnType() != int.class) {
            throw new NoSuchMethodException("snowStartOffset is a " + offsetMethod.getReturnType());
        }
        MethodHandles.Lookup lookup = MethodHandles.publicLookup();
        MethodHandle state = lookup.unreflect(getConfig).asType(MethodType.methodType(Object.class));
        MethodHandle general = lookup.unreflect(features).asType(MethodType.methodType(Object.class, Object.class));
        MethodHandle offset = lookup.unreflect(offsetMethod).asType(MethodType.methodType(int.class, Object.class));
        if (state.invoke() == null) {
            throw new IllegalStateException("no config loaded");
        }
        return new Reader(state, general, offset);
    }

    public static void register() {
        CompatAdapters.register(HookTargets.GPU_SURFACE, TectonicMixins.BIOME, () -> offset().isPresent());
        // a non-negative offset only warms each height, so the always-warm bound of the freeze and snow skip still holds
        CompatAdapters.register(FeatureTargets.compatKey("climate"), TectonicMixins.BIOME, () -> offset().orElse(-1) >= 0);
    }

    /**
     * Whether the GPU's surface applies Tectonic's offset. The biome mixin is the only handled change to the temperature methods
     * that changes values. The handled ModernFix and Lithium overwrites return vanilla's values.
     */
    public static boolean applies() {
        return HookTargets.handledMixins(HookTargets.GPU_SURFACE).contains(TectonicMixins.BIOME);
    }
}
