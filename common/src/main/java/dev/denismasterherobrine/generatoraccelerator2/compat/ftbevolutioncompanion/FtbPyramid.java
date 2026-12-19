package dev.denismasterherobrine.generatoraccelerator2.compat.ftbevolutioncompanion;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.compat.Reflect;
import dev.denismasterherobrine.generatoraccelerator2.gpu.GpuBiomeVetoes;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.BiomeSource;

/**
 * The spawn pyramid's biome box ({@link FtbEvolutionCompanionMixins#MULTI_NOISE_SOURCE}), read as {@code PyramidBiome.override} reads it:
 * the overworld's source and a box in quart coordinates, set when the level loads (read in 26.1.2.24). The GPU leaves the biomes of
 * chunks that reach into the box to the CPU's step, which runs the override. Every other chunk's biomes are the source's own.
 */
public final class FtbPyramid {
    private FtbPyramid() {}

    private static final String PYRAMID = "dev.ftb.mods.ftbevolutioncompanion.spawn.PyramidBiome";

    private static MethodHandle source;
    private static MethodHandle minX;
    private static MethodHandle maxX;
    private static MethodHandle minZ;
    private static MethodHandle maxZ;

    /** Reads the box's fields and has the GPU's biome step ask it. False when they are not as read: GPU biomes then stay off. */
    public static synchronized boolean register() {
        if (source != null) {
            return true;
        }
        Class<?> pyramid = Reflect.type(PYRAMID);
        if (pyramid == null) {
            return false;
        }
        try {
            source = getter(pyramid, "overworldSource", Object.class);
            minX = getter(pyramid, "minX", int.class);
            maxX = getter(pyramid, "maxX", int.class);
            minZ = getter(pyramid, "minZ", int.class);
            maxZ = getter(pyramid, "maxZ", int.class);
        } catch (ReflectiveOperationException | RuntimeException e) {
            source = null;
            Ga2Log.get("Compat").info("FTB Evolution Companion pyramid biome: unknown shape ({}) -> GPU biomes off", e.toString());
            return false;
        }
        GpuBiomeVetoes.register(FtbPyramid::reaches);
        return true;
    }

    private static MethodHandle getter(Class<?> owner, String name, Class<?> type) throws ReflectiveOperationException {
        Field f = owner.getDeclaredField(name);
        if (!f.trySetAccessible()) {
            throw new IllegalAccessException(name);
        }
        return MethodHandles.lookup().unreflectGetter(f).asType(MethodType.methodType(type));
    }

    /** Whether the chunk's quart columns reach into the box of the source the override answers for. */
    private static boolean reaches(BiomeSource biomeSource, ChunkPos pos) {
        try {
            if (biomeSource != (Object) source.invokeExact()) {
                return false;
            }
            int qx = pos.x() << 2;
            int qz = pos.z() << 2;
            return qx + 3 >= (int) minX.invokeExact() && qx <= (int) maxX.invokeExact()
                && qz + 3 >= (int) minZ.invokeExact() && qz <= (int) maxZ.invokeExact();
        } catch (Throwable t) {
            throw Reflect.unchecked(t);
        }
    }
}
