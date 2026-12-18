package dev.denismasterherobrine.generatoraccelerator2.compat.lithostitched;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.api.DensityFunctionLowering;
import dev.denismasterherobrine.generatoraccelerator2.compat.Reflect;
import dev.denismasterherobrine.generatoraccelerator2.dfc.analysis.GridTests;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.CoordSubstitution;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.INode;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.PointSites;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.ExternSamplers;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import net.minecraft.util.InclusiveRange;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;

/**
 * Lithostitched's {@code cellular} density function. It walks a 3x3 (or 3x3x3) grid of cells with Java's legacy random and returns a
 * distance or the nearest cell's value. That walk has no IR form, so it is a call by index ({@link ExternSamplers}): into the mod's
 * own object on the CPU, into a transcription ({@link #CL}) on the GPU. The transcription is checked against the live object on a
 * spread of points before anything uses it. Lithostitched reads the world seed from a static field, which it sets before the worlds
 * are created.
 *
 * <p>An optional condition evaluates another function at the winning cells' points, and the function gives a fallback value when the
 * answer is out of range. With a condition, the walk's value and the winning cells' points both come from the transcription, on the
 * CPU too. The condition is then compiled like any other function, at those points ({@link CoordSubstitution}). Inside a NoiseChunk
 * its {@code flat_cache} markers answer a point in the chunk's own grid from a quart corner, so a chunk that holds a cell's point can
 * see another answer than every other chunk. {@link CellSites} finds those chunks.
 */
final class LithostitchedCellular {
    private LithostitchedCellular() {}

    static final String CELLULAR = "dev.worldgen.lithostitched.impl.worldgen.densityfunction.CellularDensityFunction";
    static final String CONDITION = CELLULAR + "$CellCondition";
    static final String GRID = CELLULAR + "$GridDimensions";
    private static final String HOOKS = "dev.worldgen.lithostitched.impl.LithostitchedInternalHooks";
    /** Return types as {@code ReturnType} orders them. */
    private static final List<String> RETURNS = List.of("CELL_VALUE", "DISTANCE_1", "DISTANCE_2", "DISTANCE_2_ADD", "DISTANCE_2_SUB", "DISTANCE_2_MUL",
        "DISTANCE_2_DIV");
    private static final float[] NO_TABLE = new float[0];
    private static volatile boolean refusalLogged;

    static Node lower(DensityFunction fn, DensityFunctionLowering.Context ctx) {
        Object[] c = Reflect.components(fn, CELLULAR, "condition", "gridDimensions", "jitter", "returnType", "salt");
        if (c == null || !(c[0] instanceof Optional<?> condition) || !(c[2] instanceof Float jitter) || !(c[3] instanceof Enum<?> returnType)
            || !(c[4] instanceof Integer salt)) {
            return null;
        }
        Object[] grid = Reflect.components(c[1], GRID, "horizontal", "vertical");
        int ret = RETURNS.indexOf(returnType.name());
        if (grid == null || !(grid[0] instanceof Integer h) || !(grid[1] instanceof Integer v) || h <= 0 || v < 0 || ret < 0) {
            return null;
        }
        // CellularDensityFunction: nextIntBetweenInclusive(0, (int) ((float) size * jitter)), in float as the mod computes it
        int[] p = { h, v, (int) ((float) h * jitter), (int) ((float) v * jitter), ret, salt, 0, 0 };
        String noSeed = seed(p);
        Node value;
        if (condition.isPresent()) {
            Object[] cc = Reflect.components(condition.get(), CONDITION, "function", "range", "fallbackValue");
            if (cc == null || !(cc[0] instanceof DensityFunction function) || !(cc[1] instanceof InclusiveRange<?> range)
                || !(range.minInclusive() instanceof Double lo) || !(range.maxInclusive() instanceof Double hi) || !(cc[2] instanceof Double fallback)) {
                return null;
            }
            String why = noSeed != null ? noSeed : h > MAX_CELL || v > MAX_CELL ? "cells of " + Math.max(h, v) + " blocks" : differs(fn, c, p);
            if (why != null) {
                ctx.decline("the cells: " + why);
                return null;
            }
            value = conditional(ctx, p, function, lo, hi, fallback);
            if (value == null) {
                return null;
            }
        } else {
            ExternSamplers.Sampler sampler = (x, y, z) -> fn.compute(new DensityFunction.SinglePointContext((int) x, (int) y, (int) z));
            int index = ExternSamplers.register(fn, sampler);
            String why = noSeed != null ? noSeed : differs(fn, p);
            ExternSamplers.registerGpu(index, why != null ? refuse(why) : form(p));
            value = call(ctx, index, v == 0);
        }
        return ctx.intern(new Node.MulOrAdd(true, value, 1.0, fn.minValue(), fn.maxValue()));
    }

    /** Cells larger than this have points too far apart for {@link #NEAREST}'s packing. */
    private static final int MAX_CELL = 1 << 23;
    /**
     * Return types of the transcription besides the mod's: where the nearest cell's point lies, from the asked position. {@code NEAREST}
     * gives {@code (dx + 2^25) * 2^26 + (dz + 2^25)} and {@code NEAREST + 1} gives dy. The two after them do so for the second cell.
     */
    private static final int NEAREST = 7, SECOND = 9;
    private static final double HALF = 0x1p25, UNIT = 0x1p26;

    /** Puts the world seed into {@code p}. Read for every compile, because every world compiles its own routers. Returns why not, or null. */
    private static String seed(int[] p) {
        try {
            long seed = Reflect.type(HOOKS).getField("WORLD_SEED").getLong(null);
            p[6] = (int) seed;
            p[7] = (int) (seed >>> 32);
            return null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "the world seed (" + e + ")";
        }
    }

    private static ExternSamplers.GpuForm form(int[] p) {
        int kind = p[4] < NEAREST ? ExternSamplers.GpuForm.LITHO_CELLULAR : ExternSamplers.GpuForm.LITHO_CELL_POINT;
        return new ExternSamplers.GpuForm(kind, p, NO_TABLE, NO_TABLE);
    }

    private static ExternSamplers.GpuForm refuse(String why) {
        if (!refusalLogged) {
            refusalLogged = true;
            Ga2Log.get("Compat").info("Lithostitched cellular: {} -> CPU", why);
        }
        return null;
    }

    /** Sampler {@code index} at the point's block. A 2D grid never reads y. */
    private static Node call(DensityFunctionLowering.Context ctx, int index, boolean flat) {
        Node x = ctx.intern(new Node.IntToDouble(new INode.IntCoord(0)));
        Node y = flat ? ctx.intern(new Node.Const(0.0)) : ctx.intern(new Node.IntToDouble(new INode.IntCoord(1)));
        Node z = ctx.intern(new Node.IntToDouble(new INode.IntCoord(2)));
        return ctx.intern(new Node.StaticCall(ExternSamplers.OWNER, ExternSamplers.NAME, ExternSamplers.DESC, List.of(new INode.IntConst(index), x, y, z)));
    }

    /** The transcription with return type {@code ret}, as a sampler of both the CPU and the GPU. */
    private static Node transcribed(DensityFunctionLowering.Context ctx, int[] p, int ret) {
        int[] q = p.clone();
        q[4] = ret;
        ExternSamplers.Sampler sampler = (x, y, z) -> sample(q, (int) x, (int) y, (int) z);
        int index = ExternSamplers.register(sampler, sampler);
        ExternSamplers.registerGpu(index, form(q));
        return call(ctx, index, p[1] == 0);
    }

    // ---- condition -------------------------------------------------------------------------------

    /**
     * The walk's value where the condition holds at the cells it depends on, else the fallback. The mod asks about the nearest cell
     * unless it returns the second distance, and about the second cell unless it returns only the nearest cell's distance or value.
     */
    private static Node conditional(DensityFunctionLowering.Context ctx, int[] p, DensityFunction function, double lo, double hi, double fallback) {
        Node condition = ctx.lower(function);
        PointSites sites = CellSites.of(p, function, condition, lo, hi);
        Node otherwise = ctx.intern(new Node.Const(fallback));
        Node value = transcribed(ctx, p, p[4]);
        try {
            if (p[4] >= 2) {
                value = LithostitchedFunctions.inRange(ctx, atCell(ctx, p, SECOND, condition, sites), lo, hi, value, otherwise);
            }
            if (p[4] != 2) {
                value = LithostitchedFunctions.inRange(ctx, atCell(ctx, p, NEAREST, condition, sites), lo, hi, value, otherwise);
            }
            return value;
        } catch (CoordSubstitution.Declined e) {
            ctx.decline("the condition at a cell's position: " + e.getMessage());
            return null;
        }
    }

    /** {@code condition} at the point of the cell that {@code which} packs. */
    private static Node atCell(DensityFunctionLowering.Context ctx, int[] p, int which, Node condition, PointSites sites) throws CoordSubstitution.Declined {
        Node packed = transcribed(ctx, p, which);
        Node high = ctx.intern(new Node.StaticCall("java/lang/Math", "floor", "(D)D", List.of(op(ctx, "dmul", packed, constant(ctx, 1.0 / UNIT)))));
        INode x = offset(ctx, 0, op(ctx, "dsub", high, constant(ctx, HALF)));
        INode z = offset(ctx, 2, op(ctx, "dsub", op(ctx, "dsub", packed, op(ctx, "dmul", high, constant(ctx, UNIT))), constant(ctx, HALF)));
        // a 2D grid's points lie at y 0
        INode y = p[1] == 0 ? new INode.IntConst(0) : offset(ctx, 1, transcribed(ctx, p, which + 1));
        return CoordSubstitution.at(condition, x, y, z, sites, ctx);
    }

    /** The block coordinate {@code axis} plus a whole number. */
    private static INode offset(DensityFunctionLowering.Context ctx, int axis, Node by) {
        return new INode.DoubleToInt(op(ctx, "dadd", ctx.intern(new Node.IntToDouble(new INode.IntCoord(axis))), by));
    }

    private static Node op(DensityFunctionLowering.Context ctx, String name, Node a, Node b) {
        return ctx.intern(new Node.StaticCall("$op", name, "(DD)D", List.of(a, b)));
    }

    private static Node constant(DensityFunctionLowering.Context ctx, double v) {
        return ctx.intern(new Node.Const(v));
    }

    /**
     * The cell points of a grid, and what a condition answers there. Inside a chunk's flat-cache grid, the condition's
     * {@code flat_cache} markers answer from the point's quart corner. Only whether the answer is in range matters, so a chunk is
     * told apart only when that changes.
     */
    private static final class CellSites implements PointSites {
        private final int[] p;
        /** The condition's interned node: the same for every function that asks the same condition in this compile. */
        private final Node condition;
        private final double lo, hi;
        private final DensityFunction anywhere;
        private final DensityFunction inGrid;

        private CellSites(int[] p, DensityFunction function, Node condition, double lo, double hi) {
            this.p = p.clone();
            this.p[4] = 0; // the points are the same whatever the function returns
            this.condition = condition;
            this.lo = lo;
            this.hi = hi;
            this.anywhere = function;
            this.inGrid = function.mapAll(f -> f instanceof DensityFunctions.MarkerOrMarked m && m.type() == DensityFunctions.Marker.Type.FlatCache
                ? new AtCorner(m.wrapped()) : f);
        }

        /** Null when the condition's answer never depends on the chunk. */
        static PointSites of(int[] p, DensityFunction function, Node condition, double lo, double hi) {
            return GridTests.readsGrid(condition) ? new CellSites(p, function, condition, lo, hi) : null;
        }

        @Override
        public boolean differIn(int x0, int z0, int x1, int z1, int y0, int y1) {
            int h = p[0], v = p[1], reach = p[2];
            boolean flat = v == 0;
            // a cell's point lies at most the jitter's reach past the cell's corner
            int gx0 = Math.floorDiv(x0 - reach, h), gx1 = Math.floorDiv(x1, h), gz0 = Math.floorDiv(z0 - reach, h), gz1 = Math.floorDiv(z1, h);
            // a position at y asks the cells one layer around its own
            int gy0 = flat ? 0 : Math.floorDiv(y0, v) - 1, gy1 = flat ? 0 : Math.floorDiv(y1, v) + 1;
            int[] at = new int[3];
            for (int gx = gx0; gx <= gx1; gx++) {
                for (int gz = gz0; gz <= gz1; gz++) {
                    for (int gy = gy0; gy <= gy1; gy++) {
                        point(p, gx, gy, gz, at);
                        if (at[0] >= x0 && at[0] <= x1 && at[2] >= z0 && at[2] <= z1) {
                            DensityFunction.FunctionContext there = new DensityFunction.SinglePointContext(at[0], at[1], at[2]);
                            if (holds(anywhere.compute(there)) != holds(inGrid.compute(there))) {
                                return true;
                            }
                        }
                    }
                }
            }
            return false;
        }

        /** {@code InclusiveRange.isValueInRange}. */
        private boolean holds(double value) {
            return Double.compare(value, lo) >= 0 && Double.compare(value, hi) <= 0;
        }

        @Override
        public PointSites atAnyHeight() {
            return p[1] == 0 ? this : null;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof CellSites s && s.condition == condition && Double.compare(s.lo, lo) == 0 && Double.compare(s.hi, hi) == 0 && Arrays.equals(s.p, p);
        }

        @Override
        public int hashCode() {
            return 31 * Arrays.hashCode(p) + System.identityHashCode(condition);
        }
    }

    /** {@code NoiseChunk.FlatCache} for a position in its grid: the function at the position's quart corner, at y 0. */
    private record AtCorner(DensityFunction function) implements DensityFunction {
        @Override
        public double compute(FunctionContext context) {
            return function.compute(new SinglePointContext(context.blockX() & -4, 0, context.blockZ() & -4));
        }

        @Override
        public void fillArray(double[] array, ContextProvider provider) {
            provider.fillAllDirectly(array, this);
        }

        @Override
        public DensityFunction mapAll(Visitor visitor) {
            return visitor.apply(new AtCorner(function.mapAll(visitor)));
        }

        @Override
        public double minValue() {
            return function.minValue();
        }

        @Override
        public double maxValue() {
            return function.maxValue();
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            throw new UnsupportedOperationException("made by GA2 for its own evaluation");
        }
    }

    // ---- check -----------------------------------------------------------------------------------

    /** Where the transcription differs from {@code fn} (without a condition) on a spread of points, or null. */
    private static String differs(DensityFunction fn, int[] p) {
        Random r = new Random(0x63656C6CL);
        for (int i = 0; i < 1024; i++) {
            int span = i < 512 ? 4096 : 30_000_000;
            int x = r.nextInt(2 * span) - span, y = r.nextInt(1024) - 512, z = r.nextInt(2 * span) - span;
            double want = fn.compute(new DensityFunction.SinglePointContext(x, y, z));
            double got = sample(p, x, y, z);
            if (Double.doubleToRawLongBits(want) != Double.doubleToRawLongBits(got)) {
                return "the transcription differs at " + x + ", " + y + ", " + z + " (" + want + " vs " + got + ")";
            }
        }
        return null;
    }

    /**
     * {@link #differs(DensityFunction, int[])} for a function with a condition, whose components are {@code c}. Two functions made from
     * the mod's own records answer for it: one without the condition for the values, and one whose condition notes the positions it
     * is asked about.
     */
    private static String differs(DensityFunction fn, Object[] c, int[] p) {
        Probe probe = new Probe();
        DensityFunction plain, noting;
        try {
            Object condition = ((Optional<?>) c[0]).orElseThrow();
            plain = (DensityFunction) record(fn.getClass(), Optional.empty(), c[1], c[2], c[3], c[4]);
            Object noted = record(condition.getClass(), probe, new InclusiveRange<>(0.0, 1.0), 0.0);
            // the mod asks both cells for the return types after the second distance
            noting = (DensityFunction) record(fn.getClass(), Optional.of(noted), c[1], c[2], ((Enum<?>) c[3]).getDeclaringClass().getEnumConstants()[3], c[4]);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "its records (" + e + ")";
        }
        String why = differs(plain, p);
        if (why != null) {
            return why;
        }
        int[] q = p.clone();
        Random r = new Random(0x706F696E74L);
        for (int i = 0; i < 1024; i++) {
            int span = i < 512 ? 4096 : 30_000_000;
            int x = r.nextInt(2 * span) - span, y = r.nextInt(1024) - 512, z = r.nextInt(2 * span) - span;
            probe.asked = 0;
            noting.compute(new DensityFunction.SinglePointContext(x, y, z));
            for (int cell = 0; cell < 2; cell++) {
                q[4] = cell == 0 ? NEAREST : SECOND;
                double packed = sample(q, x, y, z), high = Math.floor(packed / UNIT);
                q[4]++;
                int px = (int) (x + (high - HALF)), py = p[1] == 0 ? 0 : (int) (y + sample(q, x, y, z)), pz = (int) (z + (packed - high * UNIT - HALF));
                if (probe.asked != 2 || probe.at[cell * 3] != px || probe.at[cell * 3 + 1] != py || probe.at[cell * 3 + 2] != pz) {
                    return "the points of the cells differ at " + x + ", " + y + ", " + z;
                }
            }
        }
        return null;
    }

    /** A new record of {@code type} with the given components, in order. */
    private static Object record(Class<?> type, Object... components) throws ReflectiveOperationException {
        Class<?>[] types = Arrays.stream(type.getRecordComponents()).map(RecordComponent::getType).toArray(Class[]::new);
        Constructor<?> constructor = type.getDeclaredConstructor(types);
        constructor.setAccessible(true);
        try {
            return constructor.newInstance(components);
        } catch (InvocationTargetException e) {
            throw new ReflectiveOperationException(e.getCause());
        }
    }

    /** Notes the first two positions it is asked about. */
    private static final class Probe implements DensityFunction.SimpleFunction {
        final int[] at = new int[6];
        int asked;

        @Override
        public double compute(FunctionContext context) {
            if (asked < 2) {
                at[asked * 3] = context.blockX();
                at[asked * 3 + 1] = context.blockY();
                at[asked * 3 + 2] = context.blockZ();
            }
            asked++;
            return 0.5;
        }

        @Override
        public double minValue() {
            return 0.0;
        }

        @Override
        public double maxValue() {
            return 1.0;
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            throw new UnsupportedOperationException("made by GA2 for its own check");
        }
    }

    // ---- transcription ---------------------------------------------------------------------------

    private static final long MULTIPLIER = 25214903917L, MASK = 281474976710655L;

    /** The point of cell {@code (gx, gy, gz)}, as {@link #sample} finds it. */
    private static void point(int[] p, int gx, int gy, int gz, int[] at) {
        int h = p[0], v = p[1];
        boolean flat = v == 0;
        long[] st = { (cellSeed(p, gx, gy, gz) ^ MULTIPLIER) & MASK };
        at[0] = gx * h + nextInt(st, p[2] + 1);
        at[1] = flat ? 0 : gy * v + nextInt(st, p[3] + 1);
        at[2] = gz * h + nextInt(st, p[2] + 1);
    }

    /** The seed the mod gives a cell's random. A 2D grid has no y term. */
    private static long cellSeed(int[] p, int gx, int gy, int gz) {
        long seed = (p[6] & 0xFFFFFFFFL) | ((long) p[7] << 32);
        long s = (long) gx * 341873128712L + (long) gz * 132897987541L + seed + (long) p[5];
        return p[1] == 0 ? s : s + (long) gy * 297845856431L;
    }

    /**
     * {@code CellularDensityFunction.sample2D} and {@code sample3D} without a condition, on {@code WorldgenRandom}'s legacy random.
     * Return types from {@link #NEAREST} on give the winning cells' points. {@link #CL} is the same code in OpenCL.
     */
    static double sample(int[] p, int bx, int by, int bz) {
        int h = p[0], v = p[1], jh = p[2], jv = p[3];
        boolean flat = v == 0;
        int gx = Math.floorDiv(bx, h), gz = Math.floorDiv(bz, h), gy = flat ? 0 : Math.floorDiv(by, v);
        float d1 = Float.MAX_VALUE, d2 = Float.MAX_VALUE, value = Float.MAX_VALUE;
        int x1 = 0, y1 = 0, z1 = 0, x2 = 0, y2 = 0, z2 = 0;
        long[] st = new long[1];
        for (int xo = -1; xo <= 1; xo++) {
            for (int yo = flat ? 0 : -1; yo <= (flat ? 0 : 1); yo++) {
                for (int zo = -1; zo <= 1; zo++) {
                    st[0] = (cellSeed(p, gx + xo, gy + yo, gz + zo) ^ MULTIPLIER) & MASK;
                    int dx = (gx + xo) * h + nextInt(st, jh + 1) - bx;
                    // a 2D grid's points lie at y 0, and their height does not count
                    int dy = flat ? 0 : (gy + yo) * v + nextInt(st, jv + 1) - by;
                    int dz = (gz + zo) * h + nextInt(st, jh + 1) - bz;
                    float cell = (float) next(st, 24) * 5.9604645E-8F;
                    float distance = flat ? (float) Math.sqrt((double) dx * dx + (double) dz * dz)
                        : (float) Math.sqrt((double) dx * dx + (double) dy * dy + (double) dz * dz);
                    if (distance < d2) {
                        if (distance < d1) {
                            d2 = d1;
                            x2 = x1;
                            y2 = y1;
                            z2 = z1;
                            d1 = distance;
                            x1 = dx;
                            y1 = dy;
                            z1 = dz;
                            value = cell;
                        } else {
                            d2 = distance;
                            x2 = dx;
                            y2 = dy;
                            z2 = dz;
                        }
                    }
                }
            }
        }
        return switch (p[4]) {
            case 0 -> (double) value;
            case 1 -> (double) d1;
            case 2 -> (double) d2;
            case 3 -> (double) (d2 + d1) * 0.5;
            case 4 -> (double) (d2 - d1);
            case 5 -> (double) (d2 * d1) * 0.5;
            case 6 -> (double) (d1 / d2);
            case NEAREST -> (x1 + HALF) * UNIT + (z1 + HALF);
            case NEAREST + 1 -> y1;
            case SECOND -> (x2 + HALF) * UNIT + (z2 + HALF);
            default -> y2;
        };
    }

    private static int next(long[] st, int bits) {
        st[0] = st[0] * MULTIPLIER + 11L & MASK;
        return (int) (st[0] >> 48 - bits);
    }

    /** {@code BitRandomSource.nextInt(bound)}. */
    private static int nextInt(long[] st, int bound) {
        if ((bound & bound - 1) == 0) {
            return (int) ((long) bound * (long) next(st, 31) >> 31);
        }
        int j, k;
        do {
            j = next(st, 31);
            k = j % bound;
        } while (j - k + (bound - 1) < 0);
        return k;
    }

    /**
     * {@link #sample} in OpenCL. Java's int and long arithmetic wraps, so it is done in unsigned types here, where wrapping is
     * defined. A float quotient is the double quotient rounded once, which is the correctly rounded float quotient.
     */
    static final String CL = """
        ulong lc_next(ulong* st, int bits) { *st = (*st * 25214903917UL + 11UL) & 281474976710655UL; return *st >> (48 - bits); }
        int lc_next_int(ulong* st, int bound) {
          if ((bound & (bound - 1)) == 0) return (int) (((long) bound * (long) (int) lc_next(st, 31)) >> 31);
          int j, k;
          do { j = (int) lc_next(st, 31); k = j % bound; } while ((int) ((uint) j - (uint) k + (uint) (bound - 1)) < 0);
          return k;
        }
        int lc_floor_div(int a, int b) { int q = a / b; return (q * b != a && (a < 0) != (b < 0)) ? q - 1 : q; }
        double litho_cellular(__global const int* p, __global const float* fp, __global const float* rv, double x, double y, double z) {
          int bx = (int) x, by = (int) y, bz = (int) z;
          int h = p[0], v = p[1], jh = p[2], jv = p[3], ret = p[4], salt = p[5];
          ulong seed = (ulong) (uint) p[6] | ((ulong) (uint) p[7] << 32);
          int flat = v == 0;
          int gx = lc_floor_div(bx, h), gz = lc_floor_div(bz, h), gy = flat ? 0 : lc_floor_div(by, v);
          float d1 = FLT_MAX, d2 = FLT_MAX, value = FLT_MAX;
          int3 c1 = (int3) (0), c2 = (int3) (0);
          for (int xo = -1; xo <= 1; xo++) {
            for (int yo = flat ? 0 : -1; yo <= (flat ? 0 : 1); yo++) {
              for (int zo = -1; zo <= 1; zo++) {
                ulong s = (ulong) (long) (gx + xo) * 341873128712UL + (ulong) (long) (gz + zo) * 132897987541UL + seed + (ulong) (long) salt;
                if (!flat) s += (ulong) (long) (gy + yo) * 297845856431UL;
                ulong st = (s ^ 25214903917UL) & 281474976710655UL;
                int3 to;
                to.x = (int) ((uint) (gx + xo) * (uint) h + (uint) lc_next_int(&st, jh + 1) - (uint) bx);
                to.y = flat ? 0 : (int) ((uint) (gy + yo) * (uint) v + (uint) lc_next_int(&st, jv + 1) - (uint) by);
                to.z = (int) ((uint) (gz + zo) * (uint) h + (uint) lc_next_int(&st, jh + 1) - (uint) bz);
                float cell = (float) (int) lc_next(&st, 24) * 5.9604645E-8f;
                double dx = (double) to.x, dy = (double) to.y, dz = (double) to.z;
                float distance = flat ? (float) sqrt(dx * dx + dz * dz) : (float) sqrt(dx * dx + dy * dy + dz * dz);
                if (distance < d2) {
                  if (distance < d1) { d2 = d1; c2 = c1; d1 = distance; c1 = to; value = cell; } else { d2 = distance; c2 = to; }
                }
              }
            }
          }
          switch (ret) {
            case 0: return (double) value;
            case 1: return (double) d1;
            case 2: return (double) d2;
            case 3: return (double) (d2 + d1) * 0.5;
            case 4: return (double) (d2 - d1);
            case 5: return (double) (d2 * d1) * 0.5;
            case 6: return (double) (float) ((double) d1 / (double) d2);
            case 7: return ((double) c1.x + 0x1p25) * 0x1p26 + ((double) c1.z + 0x1p25);
            case 8: return (double) c1.y;
            case 9: return ((double) c2.x + 0x1p25) * 0x1p26 + ((double) c2.z + 0x1p25);
            default: return (double) c2.y;
          }
        }
        /* the setup's check: litho_cellular at given points */
        __kernel void k_litho_cellular_test(__global const int* oi, __global const float* of, int io, int fo, int to, __global const double* xyz, int n,
                                            __global double* out) {
          int g = get_global_id(0);
          if (g >= n) return;
          out[g] = litho_cellular(oi + io, of + fo, of + to, xyz[g * 3], xyz[g * 3 + 1], xyz[g * 3 + 2]);
        }
        """;
}
