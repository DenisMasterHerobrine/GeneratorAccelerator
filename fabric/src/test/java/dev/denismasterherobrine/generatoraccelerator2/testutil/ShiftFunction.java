package dev.denismasterherobrine.generatoraccelerator2.testutil;

import dev.denismasterherobrine.generatoraccelerator2.api.DensityFunctionLowering;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.CoordSubstitution;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.INode;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import java.util.List;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * A density function that asks its input at another position: {@code ((int) (x + shiftX), (int) (y + shiftY), (int) (z + shiftZ))}.
 * It is the tests' own, registered as a mod would register one ({@link #register}), to check functions that read a
 * {@code flat_cache} away from their own position.
 */
public record ShiftFunction(DensityFunction input, DensityFunction shiftX, DensityFunction shiftY, DensityFunction shiftZ) implements DensityFunction {
    public static void register() {
        DensityFunctionLowering.register(ShiftFunction.class, (fn, ctx) -> ((ShiftFunction) fn).lower(ctx));
    }

    private Node lower(DensityFunctionLowering.Context ctx) {
        INode x = coordinate(ctx, 0, ctx.lower(this.shiftX));
        INode y = coordinate(ctx, 1, ctx.lower(this.shiftY));
        INode z = coordinate(ctx, 2, ctx.lower(this.shiftZ));
        try {
            Node at = CoordSubstitution.at(ctx.lower(this.input), x, y, z, ctx);
            double min = this.minValue(), max = this.maxValue();
            if (Double.doubleToRawLongBits(at.min()) == Double.doubleToRawLongBits(min) && Double.doubleToRawLongBits(at.max()) == Double.doubleToRawLongBits(max)) {
                return at;
            }
            return ctx.intern(new Node.MulOrAdd(true, at, 1.0, min, max));
        } catch (CoordSubstitution.Declined e) {
            ctx.decline("input at a shifted position: " + e.getMessage());
            return null;
        }
    }

    private static INode coordinate(DensityFunctionLowering.Context ctx, int axis, Node shift) {
        INode coordinate = new INode.IntCoord(axis);
        if (shift instanceof Node.Const k && k.value() == 0.0) {
            return coordinate;
        }
        Node sum = ctx.intern(new Node.StaticCall("$op", "dadd", "(DD)D", List.of(ctx.intern(new Node.IntToDouble(coordinate)), shift)));
        return new INode.DoubleToInt(sum);
    }

    @Override
    public double compute(FunctionContext context) {
        return this.input.compute(new SinglePointContext((int) ((double) context.blockX() + this.shiftX.compute(context)),
            (int) ((double) context.blockY() + this.shiftY.compute(context)), (int) ((double) context.blockZ() + this.shiftZ.compute(context))));
    }

    @Override
    public void fillArray(double[] densities, ContextProvider applier) {
        applier.fillAllDirectly(densities, this);
    }

    @Override
    public DensityFunction mapAll(Visitor visitor) {
        return new ShiftFunction(this.input.mapAll(visitor), this.shiftX.mapAll(visitor), this.shiftY.mapAll(visitor), this.shiftZ.mapAll(visitor));
    }

    @Override
    public double minValue() {
        return this.input.minValue();
    }

    @Override
    public double maxValue() {
        return this.input.maxValue();
    }

    @Override
    public KeyDispatchDataCodec<? extends DensityFunction> codec() {
        return null;
    }
}
