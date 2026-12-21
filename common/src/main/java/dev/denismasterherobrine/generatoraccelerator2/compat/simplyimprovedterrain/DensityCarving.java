package dev.denismasterherobrine.generatoraccelerator2.compat.simplyimprovedterrain;

import dev.denismasterherobrine.generatoraccelerator2.compat.CompatAdapters;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.Reflect;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.FinalDensityOverlay;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.List;
import net.minecraft.world.level.levelgen.DensityFunction;
import org.jetbrains.annotations.Nullable;

/**
 * Simply Improved Terrain's carvers work on the density. Its {@code CarvedDensityFunction} wraps every chunk's final density and
 * lowers it around the caves and canyons the chunk collected. GA2 makes a second one per chunk that reads the compiled
 * final density and shares everything else with the chunk's: the collected shapes, which the mod adds later, and the carving masks,
 * which the function marks as it computes.
 */
public final class DensityCarving {
    private DensityCarving() {}

    private static final String FUNCTION = "jpg.k.simplyimprovedterrain.carving.CarvedDensityFunction";
    /** The function's fields in the order its full constructor takes them. The first is the density to carve. */
    private static final List<String> FIELDS = List.of("base", "chunkSectionCarverEllipsoidCollections", "carverShapes", "carvingMasks",
        "adaptiveMetaballDensityEvaluator3D", "xChunkBlockMin", "zChunkBlockMin", "yChunkBlockMin", "mapAllCollectionTransferMode");

    private static Field[] fields;
    private static Constructor<?> constructor;

    public static void register() {
        CompatAdapters.register(HookTargets.NOISE_FINAL_DENSITY, SimplyImprovedTerrainMixins.NOISE_CHUNK, () -> constructor != null);
        Class<?> type = Reflect.type(FUNCTION);
        if (type == null) {
            return;
        }
        try {
            Field[] found = new Field[FIELDS.size()];
            Class<?>[] types = new Class<?>[found.length];
            for (int i = 0; i < found.length; i++) {
                found[i] = type.getDeclaredField(FIELDS.get(i));
                found[i].setAccessible(true);
                types[i] = found[i].getType();
            }
            Constructor<?> full = type.getDeclaredConstructor(types);
            full.setAccessible(true);
            fields = found;
            constructor = full;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return; // another version of the mod. The hook stays off and every chunk computes its final density itself
        }
        FinalDensityOverlay.register(DensityCarving::over);
    }

    @Nullable
    private static DensityFunction over(FinalDensityOverlay.Request request) {
        if (request.function().getClass() != constructor.getDeclaringClass()) {
            return null;
        }
        try {
            Object[] arguments = new Object[fields.length];
            arguments[0] = request.input();
            for (int i = 1; i < arguments.length; i++) {
                arguments[i] = fields[i].get(request.function());
            }
            return (DensityFunction) constructor.newInstance(arguments);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(FUNCTION, e);
        }
    }
}
