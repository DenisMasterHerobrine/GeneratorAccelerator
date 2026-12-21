package dev.denismasterherobrine.generatoraccelerator2.compat.simplyimprovedterrain;

import dev.denismasterherobrine.generatoraccelerator2.api.DensityFunctionLowering;
import dev.denismasterherobrine.generatoraccelerator2.compat.Reflect;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.INode;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.ExternSamplers;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.MarkerPairing;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * Simply Improved Terrain's density functions, compiled. The mod rewrites every router: it splits the old blended noise into its
 * three sums, moves the interpolation below the range choices, minimums and maximums, and smooths those. Without these lowerings the
 * overworld's interpolated functions all sit below a function the compiler does not know, so nothing of the terrain is compiled.
 *
 * <p>The noise itself is the mod's too. It replaces the game's Perlin and simplex noise, which {@code noise.NoiseKernels} notices.
 *
 * <p>Recognised by class name and accessors, with no dependency on the mod. The 1.20 builds have the same functions in another
 * package. The compiler checks every lowering against the function itself.
 */
public final class SimplyImprovedTerrainDensity {
    private SimplyImprovedTerrainDensity() {}

    public static final String MOD_ID = "simplyimprovedterrain";
    private static final List<String> PACKAGES = List.of("jpg.k.simplyimprovedterrain.terrain.density.",
        "jpg.k.simplyimprovedterrain.terrain.customdensityfunctions.");
    private static final String MATH = "dev/denismasterherobrine/generatoraccelerator2/compat/simplyimprovedterrain/SmoothMath";

    public static void register() {
        for (String pkg : PACKAGES) {
            add(pkg + "SmoothRangeChoice", SimplyImprovedTerrainDensity::rangeChoice, "input", "whenInRange", "whenOutOfRange");
            add(pkg + "MultiSmoothMinOrMax", SimplyImprovedTerrainDensity::smoothMinOrMax);
            for (String name : List.of("SplitBlendedNoise$Combine", "SplitBlendedNoise$BlendedNoiseCombine")) {
                // the compiler reads this one from its bytecode
                add(pkg + name, null, "minLimitNoise", "maxLimitNoise", "mainNoise");
            }
            for (String name : List.of("SplitBlendedNoise$Part", "SplitBlendedNoise$BlendedNoisePart", "SmoothClamp", "SmoothMapped")) {
                add(pkg + name, SimplyImprovedTerrainDensity::leaf);
            }
        }
    }

    /** {@code children} are the accessors of the functions below this one, for a class that is not a record. */
    @SuppressWarnings("unchecked")
    private static void add(String name, DensityFunctionLowering lowering, String... children) {
        Class<?> type = Reflect.type(name);
        if (type == null || !DensityFunction.class.isAssignableFrom(type)) {
            return;
        }
        Class<? extends DensityFunction> function = (Class<? extends DensityFunction>) type;
        if (lowering != null) {
            DensityFunctionLowering.register(function, lowering);
        }
        if (name.endsWith("MultiSmoothMinOrMax")) {
            MarkerPairing.children(function, fn -> entries(fn).stream().map(Entry::function).toArray(DensityFunction[]::new));
        } else if (children.length > 0) {
            MarkerPairing.children(function, fn -> {
                DensityFunction[] out = new DensityFunction[children.length];
                for (int i = 0; i < out.length; i++) {
                    out[i] = (DensityFunction) get(fn, children[i]);
                }
                return out;
            });
        }
    }

    /**
     * {@code SmoothRangeChoice.compute}: the outer function outside the range, the inner one where the input is further than the
     * smoothing from <i>one</i> border, and a mix in the rest. The rest is empty for a range of two smoothings or more.
     */
    private static Node rangeChoice(DensityFunction fn, DensityFunctionLowering.Context ctx) {
        double min = (double) get(fn, "minInclusive");
        double max = (double) get(fn, "maxExclusive");
        double smoothing = (double) get(fn, "smoothingFactor");
        Node input = ctx.lower((DensityFunction) get(fn, "input"));
        Node in = ctx.lower((DensityFunction) get(fn, "whenInRange"));
        Node out = ctx.lower((DensityFunction) get(fn, "whenOutOfRange"));
        Node inner = in;
        if (!(min + smoothing <= max - smoothing)) {
            Node slide = call(ctx, "rangeSlide", "(DDDD)D", input, constant(ctx, min), constant(ctx, max), constant(ctx, smoothing));
            Node mix = call(ctx, "mix", "(DDD)D", slide, out, in);
            inner = ctx.intern(new Node.RangeChoice(input, max - smoothing, min + smoothing, mix, in, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY));
        }
        return ctx.intern(new Node.RangeChoice(input, min, max, inner, out, fn.minValue(), fn.maxValue()));
    }

    /** {@code MultiSmoothMinOrMax.compute}, which knows two entries only. */
    private static Node smoothMinOrMax(DensityFunction fn, DensityFunctionLowering.Context ctx) {
        List<Entry> entries = entries(fn);
        if (entries.size() != 2) {
            return null;
        }
        Entry a = entries.get(0);
        Entry b = entries.get(1);
        double smoothing = a.smoothing() + b.smoothing();
        if ((boolean) get(fn, "isMin")) {
            smoothing = -smoothing;
        }
        Node value = call(ctx, "smoothMax", "(DDD)D", ctx.lower(a.function()), ctx.lower(b.function()), constant(ctx, smoothing));
        // value * 1.0 with the bounds the function reports, which decide whether a min or max above it asks for its second argument
        return ctx.intern(new Node.MulOrAdd(true, value, 1.0, fn.minValue(), fn.maxValue()));
    }

    /**
     * A function that no visitor looks into: a sum of the split blended noise, or a smooth clamp or mapping, whose {@code mapAll}
     * keeps its input as it is. A chunk does not wrap the caches in such an input. So the function is called whole, as a function of
     * the position.
     */
    private static Node leaf(DensityFunction fn, DensityFunctionLowering.Context ctx) {
        int[] visited = new int[1];
        fn.mapAll(f -> {
            visited[0]++;
            return f;
        });
        // the split noise shows its blended noise to the visitor, which has no functions below it
        boolean noise = fn.getClass().getName().endsWith("Part");
        if (visited[0] > (noise ? 2 : 1)) {
            ctx.decline("its input is visited");
            return null;
        }
        int index = ExternSamplers.register(fn, (x, y, z) -> fn.compute(new DensityFunction.SinglePointContext((int) x, (int) y, (int) z)));
        Node value = ctx.intern(new Node.StaticCall(ExternSamplers.OWNER, ExternSamplers.NAME, ExternSamplers.DESC,
            List.of(new INode.IntConst(index), coordinate(ctx, 0), coordinate(ctx, 1), coordinate(ctx, 2))));
        return ctx.intern(new Node.MulOrAdd(true, value, 1.0, fn.minValue(), fn.maxValue()));
    }

    private static Node coordinate(DensityFunctionLowering.Context ctx, int axis) {
        return ctx.intern(new Node.IntToDouble(new INode.IntCoord(axis)));
    }

    private static Node constant(DensityFunctionLowering.Context ctx, double value) {
        return ctx.intern(new Node.Const(value));
    }

    private static Node call(DensityFunctionLowering.Context ctx, String name, String desc, Object... args) {
        return ctx.intern(new Node.StaticCall(MATH, name, desc, List.of(args)));
    }

    /** One argument of a smooth minimum or maximum. */
    private record Entry(DensityFunction function, double smoothing) {}

    private static List<Entry> entries(DensityFunction fn) {
        List<Entry> out = new ArrayList<>(2);
        for (Object entry : (List<?>) get(fn, "entries")) {
            out.add(new Entry((DensityFunction) get(entry, "function"), (double) get(entry, "smoothingFactor")));
        }
        return out;
    }

    /** The accessors by class. A class holds a few, and every chunk asks them once per function. */
    private static final ClassValue<Method[]> ACCESSORS = new ClassValue<>() {
        @Override
        protected Method[] computeValue(Class<?> type) {
            List<Method> out = new ArrayList<>();
            for (Method m : Reflect.declaredMethods(type)) {
                if (m.getParameterCount() == 0 && m.trySetAccessible()) {
                    out.add(m);
                }
            }
            return out.toArray(new Method[0]);
        }
    };

    private static Object get(Object target, String accessor) {
        for (Method m : ACCESSORS.get(target.getClass())) {
            if (m.getName().equals(accessor)) {
                try {
                    return m.invoke(target);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(target.getClass().getName() + "." + accessor, e);
                }
            }
        }
        throw new IllegalStateException("no " + target.getClass().getName() + "." + accessor);
    }
}
