package dev.denismasterherobrine.generatoraccelerator2.compat.biolith;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.denismasterherobrine.generatoraccelerator2.compat.CompatAdapters;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.gpu.GpuSurfaceJob;
import dev.denismasterherobrine.generatoraccelerator2.surface.ColumnHooks;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.BlockColumn;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.SurfaceRules;

/**
 * Biolith's surface builders, run by GA2's surface builder. Biolith wraps two of vanilla's biome tests in the column loop
 * ({@link BiolithMixins#SURFACE}). Before the eroded badlands test, Biolith runs every registered builder's {@code generate}.
 * Before the frozen ocean test, which follows the rule walk, Biolith runs every builder's {@code generateLate}. The test
 * itself runs after that. GA2 calls the two wrapper handlers at those places with the values that vanilla's loop holds.
 * The test is passed as the wrapped operation. The registered builders are other mods' code and may touch the chunk
 * directly, so GA2's surface builder runs with the chunk's sections unlocked.
 *
 * <p>Biolith 1.0 injects its code before the tests instead of wrapping them, and both calls follow the rule walk: {@code generate}
 * before the frozen ocean test, {@code generateLate} before the deep frozen ocean test.
 */
public final class BiolithSurface {
    private BiolithSurface() {}

    public static void register() {
        for (String mixin : List.of(BiolithMixins.SURFACE, BiolithMixins.SURFACE_SYSTEM)) {
            ColumnHooks.register(mixin, BiolithSurface::hooks);
            // Biolith's two handlers only run the builders that mods registered. With none they change nothing, so the GPU's surface
            // may be the build. While some are registered, the CPU builds each chunk's surface
            CompatAdapters.register(HookTargets.GPU_SURFACE, mixin, () -> BUILDERS != null);
        }
        GpuSurfaceJob.addCpuCondition(BiolithSurface::hasBuilders);
    }

    /** Biolith's registered surface builders ({@code SurfaceBuilderCollector.getBuilders}), or null when this version has no such list. */
    private static final MethodHandle BUILDERS = builders();

    private static MethodHandle builders() {
        try {
            Class<?> c = Class.forName("com.terraformersmc.biolith.impl.surface.SurfaceBuilderCollector", false, BiolithSurface.class.getClassLoader());
            return MethodHandles.publicLookup().findStatic(c, "getBuilders", MethodType.methodType(Set.class));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    /** Whether some mod registered a Biolith surface builder. True when the list cannot be read. */
    public static boolean hasBuilders() {
        if (BUILDERS == null) {
            return true;
        }
        try {
            return !((Set<?>) BUILDERS.invokeExact()).isEmpty();
        } catch (Throwable t) {
            return true;
        }
    }

    private static final String EARLY = "injectSurfaceBuilders", LATE = "injectLateSurfaceBuilders";

    private static List<ColumnHooks.Hook> hooks() throws ReflectiveOperationException {
        try {
            return wrappers();
        } catch (NoSuchMethodException e) {
            return injections();
        }
    }

    private static List<ColumnHooks.Hook> wrappers() throws ReflectiveOperationException {
        // boolean (Holder instance, ResourceKey key, Operation original, @Local(argsOnly) BiomeManager, @Local(argsOnly) ChunkAccess,
        //          @Local BlockColumn, [@Local SurfaceRules.Context,] @Local(ordinal = 4..6) int i1, j1, k1)
        MethodHandle early = ColumnHooks.handler(EARLY, boolean.class, Holder.class, ResourceKey.class, Operation.class,
            BiomeManager.class, ChunkAccess.class, BlockColumn.class, int.class, int.class, int.class);
        MethodHandle late = ColumnHooks.handler(LATE, boolean.class, Holder.class, ResourceKey.class, Operation.class,
            BiomeManager.class, ChunkAccess.class, BlockColumn.class, SurfaceRules.Context.class, int.class, int.class, int.class);
        return List.of(new Wrapper(EARLY, ColumnHooks.Place.TOP, false) {
            @Override
            boolean call(ColumnHooks.Frame f, ResourceKey<Biome> key, Operation<Boolean> op) throws Throwable {
                return (boolean) early.invoke(f.system, f.biome, key, op, f.biomeManager, f.chunk, f.column, f.x, f.z, f.top);
            }
        }, new Wrapper(LATE, ColumnHooks.Place.FROZEN, true) {
            @Override
            boolean call(ColumnHooks.Frame f, ResourceKey<Biome> key, Operation<Boolean> op) throws Throwable {
                return (boolean) late.invoke(f.system, f.biome, key, op, f.biomeManager, f.chunk, f.column, f.ruleContext, f.x, f.z, f.top);
            }
        });
    }

    /** The handlers of Biolith 1.0. They take every local of vanilla's loop. */
    private static List<ColumnHooks.Hook> injections() throws ReflectiveOperationException {
        // (buildSurface's arguments, CallbackInfo, MutableBlockPos, ChunkPos, int i, int j, BlockColumn, Context, SurfaceRule, MutableBlockPos,
        //  int k, int l, int i1, int j1, int k1, Holder)
        Class<?>[] params = ColumnHooks.injectionParams(BlockPos.MutableBlockPos.class, ChunkPos.class, int.class, int.class, BlockColumn.class,
            SurfaceRules.Context.class, SurfaceRules.SurfaceRule.class, BlockPos.MutableBlockPos.class, int.class, int.class, int.class, int.class, int.class,
            Holder.class);
        return List.of(new Injection(EARLY, ColumnHooks.Place.FROZEN, false, ColumnHooks.handler(EARLY, void.class, params)),
            new Injection(LATE, ColumnHooks.Place.DEEP_FROZEN, true, ColumnHooks.handler(LATE, void.class, params)));
    }

    private abstract static class Builders implements ColumnHooks.Hook {
        private final String handler;
        private final ColumnHooks.Place place;
        private final boolean context;

        Builders(String handler, ColumnHooks.Place place, boolean context) {
            this.handler = handler;
            this.place = place;
            this.context = context;
        }

        @Override
        public String handler() {
            return handler;
        }

        @Override
        public ColumnHooks.Place place() {
            return place;
        }

        @Override
        public boolean needsRuleContext() {
            return context;
        }

        /**
         * The handlers themselves read the NoiseChunk only through the rule context's minimum surface level, which GA2 answers from
         * the GPU's terrain in a chunk without one ({@code GpuSurfaceContextMixin}). A registered builder gets the chunk and may read
         * its NoiseChunk.
         */
        @Override
        public boolean readsNoiseChunk() {
            return hasBuilders();
        }
    }

    private static final class Injection extends Builders {
        private final MethodHandle handle;

        Injection(String handler, ColumnHooks.Place place, boolean context, MethodHandle handle) {
            super(handler, place, context);
            this.handle = handle;
        }

        @Override
        public void run(ColumnHooks.Frame f) throws Throwable {
            ChunkPos pos = f.chunk.getPos();
            // the handlers read neither vanilla's first mutable position nor the rule
            handle.invoke(f.system, f.randomState, f.biomeManager, f.biomes, f.legacy, f.context, f.chunk, f.noiseChunk, f.rule, f.ci,
                (BlockPos.MutableBlockPos) null, pos, pos.getMinBlockX(), pos.getMinBlockZ(), f.column, f.ruleContext, (SurfaceRules.SurfaceRule) null, f.biomePos,
                f.localX, f.localZ, f.x, f.z, f.top, f.biome);
        }
    }

    private abstract static class Wrapper extends Builders {
        Wrapper(String handler, ColumnHooks.Place place, boolean context) {
            super(handler, place, context);
        }

        abstract boolean call(ColumnHooks.Frame f, ResourceKey<Biome> key, Operation<Boolean> op) throws Throwable;

        @Override
        public boolean wrapper() {
            return true;
        }

        @Override
        @SuppressWarnings("unchecked")
        public boolean wrap(ColumnHooks.Frame f, ResourceKey<Biome> key, ColumnHooks.Test original) throws Throwable {
            Operation<Boolean> op = args -> original.is((Holder<Biome>) args[0], (ResourceKey<Biome>) args[1]);
            return call(f, key, op);
        }
    }
}
