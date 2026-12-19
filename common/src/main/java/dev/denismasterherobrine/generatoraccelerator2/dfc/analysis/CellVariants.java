package dev.denismasterherobrine.generatoraccelerator2.dfc.analysis;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import java.util.IdentityHashMap;
import java.util.Map;
import javax.annotation.Nullable;

/**
 * A shorter per-block tree for cells whose corners prove that one operand of a minimum or maximum wins at every block.
 *
 * <p>Vanilla's final density is {@code min(terrain, noodle caves)}. The noodle side reads four interpolated fields. In most cells
 * that hold a surface it cannot be the smaller one: its toggle is negative over the whole cell, which makes it the constant 64, or
 * its lowest possible value lies above the terrain's highest. The whole-cell classification ({@link CellBounds}) already bounds
 * both operands from the cell's corners. When the first operand's upper bound is below the second's lower bound, the first is
 * strictly smaller at every block, and {@code min} returns it. Vanilla's own short cut ({@code a < b.min}) returns it too. So a
 * program for the tree with the minimum replaced by its first operand computes the same doubles there. The same holds for a
 * maximum with the bounds the other way round.
 *
 * <p>The node taken is the first minimum or maximum on the way down from the root through operations that are always evaluated.
 * Its second operand must be pure arithmetic over interpolated corners, constants, y gradients and noises, so leaving it out skips
 * nothing that keeps state.
 */
public final class CellVariants {
    private CellVariants() {}

    /** The node whose first operand may stand in for it, and the tree with that done. */
    public record Plan(Node.Ap2 node, Node root) {}

    /** The plan for a cell program's {@code root}, or null when it has no such node. */
    @Nullable
    public static Plan find(Node root, Map<Node.Marker, Integer> lerpIndex) {
        Node replaced = replace(root, lerpIndex, 0);
        return replaced == null ? null : new Plan(FOUND.get(), replaced);
    }

    /** The node the last {@link #replace} on this thread took. */
    private static final ThreadLocal<Node.Ap2> FOUND = new ThreadLocal<>();

    @Nullable
    private static Node replace(Node n, Map<Node.Marker, Integer> lerpIndex, int depth) {
        if (depth > 16) {
            return null;
        }
        switch (n) {
            case Node.Ap2 a when a.type() == Node.Ap2Type.MIN || a.type() == Node.Ap2Type.MAX -> {
                if (!pure(a.b(), lerpIndex, new IdentityHashMap<>()) || !reads(a.b(), new IdentityHashMap<>())) {
                    return null;
                }
                FOUND.set(a);
                return a.a();
            }
            case Node.Ap2 a when a.type() == Node.Ap2Type.ADD -> {
                // a sum evaluates both sides. The side that holds the terrain is the one that is not the beardifier or a constant
                boolean leftPlain = a.a() instanceof Node.Beardifier || a.a() instanceof Node.Const;
                boolean rightPlain = a.b() instanceof Node.Beardifier || a.b() instanceof Node.Const;
                if (leftPlain == rightPlain) {
                    return null;
                }
                Node inner = replace(leftPlain ? a.b() : a.a(), lerpIndex, depth + 1);
                return inner == null ? null : leftPlain ? new Node.Ap2(a.type(), a.a(), inner, a.min(), a.max()) : new Node.Ap2(a.type(), inner, a.b(), a.min(), a.max());
            }
            case Node.MulOrAdd m -> {
                Node inner = replace(m.input(), lerpIndex, depth + 1);
                return inner == null ? null : new Node.MulOrAdd(m.mul(), inner, m.argument(), m.min(), m.max());
            }
            case Node.Mapped m -> {
                Node inner = replace(m.input(), lerpIndex, depth + 1);
                return inner == null ? null : new Node.Mapped(m.type(), inner, m.min(), m.max());
            }
            case Node.Clamp c -> {
                Node inner = replace(c.input(), lerpIndex, depth + 1);
                return inner == null ? null : new Node.Clamp(inner, c.lo(), c.hi());
            }
            default -> {
                return null;
            }
        }
    }

    /** Whether evaluating {@code n} only reads corners and computes: nothing below it keeps state or calls out. */
    private static boolean pure(Node n, Map<Node.Marker, Integer> lerpIndex, Map<Node, Boolean> seen) {
        if (seen.put(n, Boolean.TRUE) != null) {
            return true;
        }
        return switch (n) {
            case Node.Const c -> true;
            case Node.YGradient y -> true;
            case Node.Ap2 a -> pure(a.a(), lerpIndex, seen) && pure(a.b(), lerpIndex, seen);
            case Node.MulOrAdd m -> pure(m.input(), lerpIndex, seen);
            case Node.Mapped m -> pure(m.input(), lerpIndex, seen);
            case Node.Clamp c -> pure(c.input(), lerpIndex, seen);
            case Node.RangeChoice r -> pure(r.input(), lerpIndex, seen) && pure(r.inRange(), lerpIndex, seen) && pure(r.outRange(), lerpIndex, seen);
            case Node.Noise x -> true;
            case Node.Marker m -> m.type() == Node.MarkerType.INTERPOLATED && lerpIndex.containsKey(m);
            default -> false;
        };
    }

    /** Whether {@code n} reads an interpolated corner or samples a noise, so that leaving it out saves work. */
    private static boolean reads(Node n, Map<Node, Boolean> seen) {
        if (seen.put(n, Boolean.TRUE) != null) {
            return false;
        }
        if (n instanceof Node.Marker || n instanceof Node.Noise) {
            return true;
        }
        for (Node c : RefCount.children(n)) {
            if (reads(c, seen)) {
                return true;
            }
        }
        return false;
    }
}
