package dev.denismasterherobrine.generatoraccelerator2.compat.alexscaves;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.biome.BiomeAnswers;
import dev.denismasterherobrine.generatoraccelerator2.compat.CodeShape;
import dev.denismasterherobrine.generatoraccelerator2.compat.CompatAdapters;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.Reflect;
import dev.denismasterherobrine.generatoraccelerator2.surface.compile.Ir;
import dev.denismasterherobrine.generatoraccelerator2.surface.compile.SurfaceEval;
import dev.denismasterherobrine.generatoraccelerator2.surface.compile.SurfaceExtern;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import org.slf4j.Logger;

/**
 * Alex's Caves' two surface conditions, compiled as extern conditions instead of running as opaque rule objects.
 *
 * <p>{@code ACBiomeConditionSource(rarityOffset)} is true at a block of the overworld at y 50 or below whose column lies in the cave
 * biome of that rarity offset. The condition runs per block as an opaque rule object, and each test looks the column up in the mod's
 * Voronoi cells through a per-thread cache. In a 575-mod pack that was 9% of the workers' time. Below y 50 the answer depends only
 * on the column. So it is compiled as {@code y <= 50} and an extern condition cached per column. The extern calls the mod's own
 * lookups in the order the mod's {@code test} does.
 *
 * <p>{@code SimplexConditionSource(noiseMin, noiseMax, noiseScale, yScale, offsetType)} is tested by the Magnetic Caves and Forlorn
 * Hollows rules. It samples the mod's seedless simplex noise at the block, shifted by the offset type, and tests
 * {@code noiseMin < n <= noiseMax}. The extern calls the mod's own noise ({@code ACMath.sampleNoise3D}). An opaque rule anywhere in
 * the overworld's rules made every chunk build its surface through a shadow vanilla context, without GA2's locked sections.
 *
 * <p>Written against Alex's Caves 2.0.10. Each condition's code must have the fingerprints ({@link CodeShape}) of that version, else
 * it stays an opaque object. Every rule of the mod is under its biome condition, which has no GPU form. So the surface of a dimension
 * with these rules is built on the CPU.
 */
public final class AlexsCavesRules {
    private AlexsCavesRules() {}

    private static final Logger LOGGER = Ga2Log.get("Surface");
    static final String SOURCE = "com.github.alexmodguy.alexscaves.server.level.surface.ACSurfaceRuleConditionRegistry$ACBiomeConditionSource";
    static final String CONDITION = SOURCE + "$1ACBiomeCondition";
    private static final String TEST_FINGERPRINT = "e32a18f8c8e7e57f";
    private static final String APPLY_FINGERPRINT = "9fbe2adce3cfb3f4";
    static final String SIMPLEX = "com.github.alexmodguy.alexscaves.server.level.surface.ACSurfaceRuleConditionRegistry$SimplexConditionSource";
    private static final String SIMPLEX_CONDITION = SIMPLEX + "$1NoiseCondition";
    private static final String SIMPLEX_FINGERPRINT = "54d0c1b0d9a0ed45";
    private static final String SEED_HOLDER = "com.github.alexmodguy.alexscaves.server.level.biome.ACWorldSeedHolder";
    private static final String MATH = "com.github.alexmodguy.alexscaves.server.misc.ACMath";
    /** The highest y the condition holds at (the {@code bipush 50} in the mod's test). */
    private static final int MAX_Y = 50;

    private static MethodHandle dimension, seed, rareInfo, offsetId, biomeAt, snapshot, rarityOf;

    public static void register() {
        if (codeKnown() && setUp()) {
            SurfaceExtern.register((SurfaceExtern.CondLowering) AlexsCavesRules::lower);
        }
        if (simplexKnown()) {
            SurfaceExtern.register((SurfaceExtern.CondLowering) AlexsCavesRules::lowerSimplex);
        }
    }

    /**
     * The biome answers kept for points outside a region ({@code biome.BiomeAnswers}) with Alex's Caves' lookup in the source. The
     * lookup reads the mod's seed holder and biome map. Both are set while the server starts. Nothing is kept before both are.
     */
    public static void registerBiomeAnswers() {
        Class<?> seeds = Reflect.type(SEED_HOLDER);
        Class<?> maps = Reflect.type("com.github.alexmodguy.alexscaves.server.level.biome.ACBiomeMapHolder");
        if (seeds == null || maps == null) {
            return;
        }
        try {
            MethodHandles.Lookup l = MethodHandles.publicLookup();
            MethodHandle seedsSet = l.findStatic(seeds, "isInitialized", MethodType.methodType(boolean.class));
            MethodHandle mapsSet = l.findStatic(maps, "isInitialized", MethodType.methodType(boolean.class));
            BiomeAnswers.requireReady(source -> {
                try {
                    return (boolean) seedsSet.invokeExact() && (boolean) mapsSet.invokeExact();
                } catch (Throwable t) {
                    return false;
                }
            });
            CompatAdapters.register(
                HookTargets.BIOME_ANSWERS, AlexsCavesMixins.BIOME_SOURCE, () -> true);
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOGGER.info("Alex's Caves biome lookup: {} -> biomes outside a region looked up each time", e.toString());
        }
    }

    private static boolean codeKnown() {
        String test = CodeShape.fingerprint(CodeShape.method(CodeShape.classNode(CONDITION), "test", "()Z"));
        String apply = CodeShape.fingerprint(CodeShape.method(CodeShape.classNode(SOURCE), "apply",
            "(Lnet/minecraft/world/level/levelgen/SurfaceRules$Context;)Lnet/minecraft/world/level/levelgen/SurfaceRules$Condition;"));
        if (!test.equals(TEST_FINGERPRINT) || !apply.equals(APPLY_FINGERPRINT)) {
            LOGGER.info("Alex's Caves biome surface condition: unknown code (test {}, apply {}) -> runs as an object", test, apply);
            return false;
        }
        return true;
    }

    private static boolean simplexKnown() {
        String test = CodeShape.fingerprint(CodeShape.method(CodeShape.classNode(SIMPLEX_CONDITION), "test", "()Z"));
        if (!test.equals(SIMPLEX_FINGERPRINT)) {
            LOGGER.info("Alex's Caves simplex surface condition: unknown code ({}) -> runs as an object", test);
            return false;
        }
        return Noise.DIMENSION != null && Noise.SAMPLE != null;
    }

    private static boolean setUp() {
        Class<?> holder = Reflect.type(SEED_HOLDER);
        Class<?> rarity = Reflect.type("com.github.alexmodguy.alexscaves.server.level.biome.ACBiomeRarity");
        Class<?> info = Reflect.type("com.github.alexmodguy.alexscaves.server.misc.VoronoiGenerator$VoronoiInfo");
        Class<?> config = Reflect.type("com.github.alexmodguy.alexscaves.server.config.BiomeGenerationConfig");
        Class<?> noiseCondition = Reflect.type("com.github.alexmodguy.alexscaves.server.config.BiomeGenerationNoiseCondition");
        if (holder == null || rarity == null || info == null || config == null || noiseCondition == null) {
            return false;
        }
        try {
            MethodHandles.Lookup l = MethodHandles.publicLookup();
            dimension = l.findStatic(holder, "getDimension", MethodType.methodType(ResourceKey.class));
            seed = l.findStatic(holder, "getSeed", MethodType.methodType(long.class));
            rareInfo = l.findStatic(rarity, "getRareBiomeInfoForQuad", MethodType.methodType(info, long.class, int.class, int.class))
                .asType(MethodType.methodType(Object.class, long.class, int.class, int.class));
            offsetId = l.findStatic(rarity, "getRareBiomeOffsetId", MethodType.methodType(int.class, info)).asType(MethodType.methodType(int.class, Object.class));
            biomeAt = l.findStatic(rarity, "getACBiomeForPosition", MethodType.methodType(ResourceKey.class, long.class, int.class, int.class));
            snapshot = l.findStatic(config, "getBiomesSnapshot", MethodType.methodType(Map.class));
            rarityOf = l.findVirtual(noiseCondition, "getRarityOffset", MethodType.methodType(int.class)).asType(MethodType.methodType(int.class, Object.class));
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOGGER.info("Alex's Caves biome surface condition: {} -> runs as an object", e.toString());
            return false;
        }
    }

    static Ir.Cond lower(SurfaceRules.ConditionSource source, SurfaceExtern.Context ctx) {
        if (!source.getClass().getName().equals(SOURCE) || !(Reflect.field(source, SOURCE, "rarityOffset") instanceof Integer offset)) {
            return null;
        }
        Ir.Cond below = ctx.cond(SurfaceRules.not(SurfaceRules.yBlockCheck(VerticalAnchor.absolute(MAX_Y + 1), 0)));
        return ctx.all(List.of(below, ctx.extern(new Column(offset))));
    }

    @Nullable
    static Ir.Cond lowerSimplex(SurfaceRules.ConditionSource source, SurfaceExtern.Context ctx) {
        Object[] c = Reflect.components(source, SIMPLEX, "noiseMin", "noiseMax", "noiseScale", "yScale", "offsetType");
        if (c == null || !(c[0] instanceof Float min) || !(c[1] instanceof Float max) || !(c[2] instanceof Float scale) || !(c[3] instanceof Float yScale)
            || !(c[4] instanceof Integer offset)) {
            return null;
        }
        return ctx.extern(new Simplex(min, max, scale, yScale, offset));
    }

    /** The mod's dimension lookup and noise, opened once. */
    private static final class Noise {
        @Nullable
        static final MethodHandle DIMENSION = open(SEED_HOLDER, "getDimension", MethodType.methodType(ResourceKey.class));
        @Nullable
        static final MethodHandle SAMPLE = open(MATH, "sampleNoise3D", MethodType.methodType(float.class, int.class, int.class, int.class, float.class));

        @Nullable
        private static MethodHandle open(String owner, String name, MethodType type) {
            Class<?> c = Reflect.type(owner);
            if (c == null) {
                return null;
            }
            try {
                return MethodHandles.publicLookup().findStatic(c, name, type);
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }
    }

    /** The simplex condition's {@code test}, on the block GA2's evaluation is at. */
    private record Simplex(float min, float max, float scale, float yScale, int offset) implements SurfaceExtern.Cond {
        @Override
        public boolean test(SurfaceEval s) {
            double n;
            try {
                ResourceKey<?> level = (ResourceKey<?>) Noise.DIMENSION.invokeExact();
                if (level != null && !Level.OVERWORLD.equals(level)) {
                    return false;
                }
                int x = s.blockX + offset * 1000;
                int y = (int) ((float) s.blockY * yScale + (float) (offset * 2000));
                int z = s.blockZ - offset * 3000;
                n = (double) (float) Noise.SAMPLE.invokeExact(x, y, z, scale);
            } catch (Throwable t) {
                throw Reflect.unchecked(t);
            }
            return n > (double) min && n <= (double) max;
        }

        @Override
        public Ir.Scope scope() {
            // without a y scale, the noise's y is the offset's alone
            return yScale == 0.0F ? Ir.Scope.COLUMN : Ir.Scope.BLOCK;
        }

        @Override
        public boolean positional() {
            return true;
        }
    }

    /** The column's part of the mod's test: the level, the seed, the rare biome's cell, the biome there and its config. */
    private static final class Column implements SurfaceExtern.Cond {
        private final int offset;

        Column(int offset) {
            this.offset = offset;
        }

        @Override
        public boolean test(SurfaceEval s) {
            try {
                // the mod's condition takes the dimension when it is made for a chunk; per column here, the same value
                if (!Level.OVERWORLD.equals((ResourceKey<?>) dimension.invokeExact())) {
                    return false;
                }
                long worldSeed = (long) seed.invokeExact();
                if (worldSeed == 0L) {
                    return false;
                }
                Object cell = rareInfo.invokeExact(worldSeed, s.blockX >> 2, s.blockZ >> 2);
                if (cell == null || (int) offsetId.invokeExact(cell) != offset) {
                    return false;
                }
                ResourceKey<?> biome = (ResourceKey<?>) biomeAt.invokeExact(worldSeed, s.blockX, s.blockZ);
                if (biome == null) {
                    return false;
                }
                Object noise = ((Map<?, ?>) snapshot.invokeExact()).get(biome);
                return noise != null && (int) rarityOf.invokeExact(noise) == offset;
            } catch (Throwable t) {
                throw Reflect.unchecked(t);
            }
        }

        @Override
        public Ir.Scope scope() {
            return Ir.Scope.COLUMN;
        }

        @Override
        public boolean positional() {
            return true;
        }
    }
}
