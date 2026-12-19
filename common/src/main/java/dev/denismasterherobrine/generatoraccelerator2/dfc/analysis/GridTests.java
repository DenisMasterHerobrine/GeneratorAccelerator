package dev.denismasterherobrine.generatoraccelerator2.dfc.analysis;

import dev.denismasterherobrine.generatoraccelerator2.dfc.codegen.FlatGrid;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.INode;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.PointSites;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;

/**
 * Whether a function's values depend on the chunk that asks, through the chunk's flat-cache grid ({@link Node.InFlatGrid}). Chunks share
 * values at quart-aligned columns: the corner columns on their borders, and the surface levels around them. The grids of two chunks
 * differ, so a test that can answer differently keeps the values private.
 */
public final class GridTests {
    private GridTests() {}

    /** Blocks above and below the noise at which functions are still asked (the aquifer's cells reach past it). */
    private static final int MARGIN = 64;

    /** The distinct grid tests reached from {@code roots}, below cache markers too. */
    public static List<Node.InFlatGrid> of(Iterable<? extends Node> roots) {
        List<Node.InFlatGrid> out = new ArrayList<>();
        for (Node n : reached(roots)) {
            if (n instanceof Node.InFlatGrid g) {
                out.add(g);
            }
        }
        return out;
    }

    /** Whether {@code root}, asked at any position, can read a chunk's grid: a {@code flat_cache}, or a test made for one. */
    public static boolean readsGrid(Node root) {
        for (Node n : reached(List.of(root))) {
            if (n instanceof Node.InFlatGrid || n instanceof Node.Marker m && m.type() == Node.MarkerType.FLAT_CACHE) {
                return true;
            }
        }
        return false;
    }

    private static Set<Node> reached(Iterable<? extends Node> roots) {
        Set<Node> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayDeque<Node> stack = new ArrayDeque<>();
        for (Node r : roots) {
            stack.push(r);
        }
        while (!stack.isEmpty()) {
            Node n = stack.pop();
            if (seen.add(n)) {
                for (Node c : RefCount.children(n)) {
                    stack.push(c);
                }
            }
        }
        return seen;
    }

    /**
     * What chunks need to know before they share values at quart-aligned columns.
     *
     * @param never a test depends on the chunk in a way that is not known ahead
     * @param sites the known positions. A chunk whose grid changes an answer at one of them keeps its values to itself ({@link #own})
     */
    public record Sharing(boolean never, List<PointSites> sites) {
        /** Whether the chunk with this grid, over noise from {@code minY} up, must neither read nor write shared values. */
        public boolean own(FlatGrid grid, int minY, int height) {
            return never || differ(sites, grid, minY, height);
        }
    }

    /**
     * Whether chunks can share the values of {@code roots}.
     *
     * @param inGrid every chunk that shares a column has it in its own grid (a corner column), so a test of the column's own quart
     *     answers yes for all of them
     */
    public static Sharing sharing(Iterable<? extends Node> roots, boolean inGrid) {
        boolean never = false;
        Set<PointSites> sites = new LinkedHashSet<>();
        for (Node.InFlatGrid t : of(roots)) {
            if (t.sites() != null) {
                sites.add(t.sites());
            } else if (!unmoved(t) && !(inGrid && inside(t, true))) {
                never = true;
            }
        }
        return new Sharing(never, List.copyOf(sites));
    }

    /** Whether one of {@code sites} gives the chunk with this grid, over noise from {@code minY} up, an answer of its own. */
    public static boolean differ(List<PointSites> sites, FlatGrid grid, int minY, int height) {
        int x0 = grid.quartX() << 2, z0 = grid.quartZ() << 2, size = (grid.side() << 2) - 1;
        for (PointSites s : sites) {
            if (s.differIn(x0, z0, x0 + size, z0 + size, minY - MARGIN, minY + height + MARGIN)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Asked at a quart-aligned column, the test is about the same quart. It answers yes wherever the column is in the grid, and no
     * wherever it is not. With {@code inGrid} only the first is asked for.
     */
    public static boolean inside(Node.InFlatGrid t, boolean inGrid) {
        return new Distances(inGrid).sameQuart(t);
    }

    /**
     * Asked at a quart-aligned column, the test is about a quart corner, and the functions that depend on it do not read y. A
     * {@code flat_cache} stores its function's value at that very corner, so both answers give the same values.
     */
    public static boolean unmoved(Node.InFlatGrid t) {
        Distances d = new Distances(false);
        int[] x = d.of(t.x(), 0), z = d.of(t.z(), 2);
        return !t.height() && x != null && z != null && x[0] == x[1] && z[0] == z[1] && (x[0] & 3) == 0 && (z[0] & 3) == 0;
    }

    /** How far positions lie from the block column that asks, where that column is quart-aligned. Shared nodes are worked out once. */
    private static final class Distances {
        /** The asking column is in the grid. A position below a test of the same quart is then the quart's corner. */
        private final boolean inGrid;
        private final Map<Node, int[]> x = new IdentityHashMap<>(), z = new IdentityHashMap<>();
        private final Map<Node, Boolean> tests = new IdentityHashMap<>();

        Distances(boolean inGrid) {
            this.inGrid = inGrid;
        }

        boolean sameQuart(Node.InFlatGrid t) {
            Boolean known = tests.get(t);
            if (known == null) {
                int[] dx = of(t.x(), 0), dz = of(t.z(), 2);
                known = dx != null && dz != null && dx[0] >= 0 && dx[1] <= 3 && dz[0] >= 0 && dz[1] <= 3;
                tests.put(t, known);
            }
            return known;
        }

        /** The least and the greatest distance of {@code n} from the block coordinate {@code axis}, or null when {@code n} is not that coordinate plus constants. */
        @Nullable
        int[] of(INode n, int axis) {
            if (n instanceof INode.IntCoord c) {
                return c.axis() == axis ? new int[] { 0, 0 } : null;
            } else if (n instanceof INode.IntBin b && b.op() == INode.IntOp.ADD && b.b() instanceof INode.IntConst k) {
                return moved(of(b.a(), axis), k.value());
            } else if (n instanceof INode.IntBin b && b.op() == INode.IntOp.AND && b.b() instanceof INode.IntConst k && k.value() == -4) {
                // a multiple of 4 plus an offset, rounded down to a multiple of 4
                int[] o = of(b.a(), axis);
                return o == null ? null : new int[] { o[0] & -4, o[1] & -4 };
            } else if (n instanceof INode.DoubleToInt d) {
                return ofCast(d.value(), axis);
            } else if (n instanceof INode.SelectInt s) {
                int[] a = of(s.whenJump(), axis);
                Node.InFlatGrid t = inGrid ? asks(s.cond()) : null;
                if (t != null && sameQuart(t)) {
                    return a;
                }
                int[] b = of(s.whenFall(), axis);
                return a == null || b == null ? null : new int[] { Math.min(a[0], b[0]), Math.max(a[1], b[1]) };
            } else {
                return null;
            }
        }

        /** {@link #of} for {@code (int) n}. */
        @Nullable
        private int[] ofCast(Node n, int axis) {
            Map<Node, int[]> known = axis == 0 ? x : z;
            if (known.containsKey(n)) {
                return known.get(n);
            }
            int[] d = n instanceof Node.IntToDouble i ? of(i.value(), axis)
                : n instanceof Node.StaticCall s && s.owner().equals("$op") && s.name().equals("dadd") && s.args().get(0) instanceof Node.IntToDouble i
                    && s.args().get(1) instanceof Node.Const k ? moved(of(i.value(), axis), k.value()) : null;
            known.put(n, d);
            return d;
        }
    }

    /** The grid test that {@code c} holds for ({@code test != 0}), or null. */
    @Nullable
    private static Node.InFlatGrid asks(Node.Cond c) {
        return c.op() == Node.JumpOp.NE && c.kind() == Node.CmpKind.DCMPL && c.a() instanceof Node.InFlatGrid t && c.b() instanceof Node.Const k && k.value() == 0.0 ? t : null;
    }

    /** {@code (int) (v + k)} for a {@code v} at distance {@code offset}: the cast drops the fraction toward zero, so up or down by the sign. */
    @Nullable
    private static int[] moved(@Nullable int[] offset, double k) {
        if (offset == null || !(Math.abs(k) <= 1 << 24)) {
            return null;
        }
        return new int[] { offset[0] + (int) Math.floor(k), offset[1] + (int) Math.ceil(k) };
    }
}
