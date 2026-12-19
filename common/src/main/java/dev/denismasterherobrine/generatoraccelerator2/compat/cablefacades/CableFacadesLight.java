package dev.denismasterherobrine.generatoraccelerator2.compat.cablefacades;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.compat.CompatAdapters;
import dev.denismasterherobrine.generatoraccelerator2.compat.Reflect;
import dev.denismasterherobrine.generatoraccelerator2.light.FastLight;
import dev.denismasterherobrine.generatoraccelerator2.parallellight.ParallelLight;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LightChunkGetter;

/**
 * Whether a server level has cable facades ({@link CableFacadesMixins#LIGHT_ENGINE}), asked as the mod's own lookup asks it:
 * {@code CableFacadeSavedData.get(level).isEmpty()}. GA2's light engines of such a level run vanilla's code, with the mod's change.
 */
public final class CableFacadesLight {
    private CableFacadesLight() {}

    private static final String DATA = "com.portingdeadmods.cable_facades.data.CableFacadeSavedData";

    private static MethodHandle get;
    private static MethodHandle isEmpty;

    public static void register() {
        for (var e : CableFacadesMixins.ENTRIES) {
            CompatAdapters.register(e.hook(), e.mixin(), CableFacadesLight::setUp);
        }
    }

    private static synchronized boolean setUp() {
        if (get != null) {
            return true;
        }
        Class<?> data = Reflect.type(DATA);
        if (data == null) {
            return false;
        }
        try {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            MethodHandle g = lookup.findStatic(data, "get", MethodType.methodType(data, ServerLevel.class))
                .asType(MethodType.methodType(Object.class, ServerLevel.class));
            isEmpty = lookup.findVirtual(data, "isEmpty", MethodType.methodType(boolean.class)).asType(MethodType.methodType(boolean.class, Object.class));
            get = g;
        } catch (ReflectiveOperationException | RuntimeException e) {
            Ga2Log.get("Compat").info("Cable Facades saved data: unknown shape ({}) -> faster light off", e.toString());
            return false;
        }
        FastLight.addVeto(CableFacadesLight::hasFacades);
        ParallelLight.addEngineVeto(CableFacadesLight::hasFacades);
        return true;
    }

    /** Whether the level of {@code source} is a server level with any facade. */
    private static boolean hasFacades(LightChunkGetter source) {
        if (!(source.getLevel() instanceof ServerLevel level)) {
            return false;
        }
        try {
            return !(boolean) isEmpty.invokeExact((Object) get.invokeExact(level));
        } catch (Throwable t) {
            throw Reflect.unchecked(t);
        }
    }
}
