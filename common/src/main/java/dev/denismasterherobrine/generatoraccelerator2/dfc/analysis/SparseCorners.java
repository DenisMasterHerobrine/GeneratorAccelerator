package dev.denismasterherobrine.generatoraccelerator2.dfc.analysis;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Interpolated fields that are read only behind a gate, so their corners need computing only where the gate can open.
 *
 * <p>Vanilla computes every interpolated field at every cell corner. Some fields are read by nothing unless another field allows
 * it:
 * <ul>
 * <li><b>Ore vein ridges.</b> The vein rule reads {@code vein_ridged} and {@code vein_gap} only for a block whose toggle passes
 *     the rule's threshold at the block's height. The toggle is interpolated, so it lies within its cell's corners.</li>
 * <li><b>A range choice's arm.</b> The noodle caves are {@code range_choice(toggle, -1000000, 0, 64, thickness + ridges)}. The
 *     thickness and the ridges are read only where the toggle is outside the range. A block's toggle lies within its cell's
 *     corners, so a cell whose corners all lie inside the range never reads them. The whole-cell bounds ({@link CellBounds}) take
 *     an arm the same way.</li>
 * </ul>
 * A field qualifies when every path from every router field to it passes through the gate, and when its own tree is pure
 * arithmetic over noises, so that leaving a corner out skips nothing that keeps state. The gate's own field is computed at every
 * corner. The noise fill then asks for the gated fields only at the corners of cells whose gate can open
 * ({@code ChunkBinding.planSparse}).
 */
public final class SparseCorners {
    private SparseCorners() {}

    /** The vein rule's toggle gates the roots. {@link Gate#min} and {@link Gate#max} are unused. */
    public static final int VEIN = 0;
    /** The roots are read where the gate root's value is inside {@code [min, max)}. */
    public static final int IN_RANGE = 1;
    /** The roots are read where the gate root's value is outside {@code [min, max)}. */
    public static final int OUT_OF_RANGE = 2;

    /** One gate: the root that decides, how, and the roots (column root indexes, ascending) it gates. */
    public record Gate(int kind, int gateRoot, double min, double max, int[] roots) {}

    /**
     * The gates of a router. {@code roots} are every router field by name, {@code rootMarkers} the column program's roots in order.
     * Empty when nothing qualifies.
     */
    public static List<Gate> find(Map<String, Node> roots, List<Node.Marker> rootMarkers) {
        Map<Node.Marker, Integer> index = new IdentityHashMap<>();
        for (int i = 0; i < rootMarkers.size(); i++) {
            index.put(rootMarkers.get(i), i);
        }
        List<Gate> gates = new ArrayList<>();
        boolean[] taken = new boolean[rootMarkers.size()];

        // the vein rule: fields below vein_ridged and vein_gap that nothing else reads
        Node toggle = roots.get("vein_toggle");
        if (toggle instanceof Node.Marker t && t.type() == Node.MarkerType.INTERPOLATED && index.containsKey(t)) {
            List<Node> others = new ArrayList<>();
            for (Map.Entry<String, Node> e : roots.entrySet()) {
                if (!e.getKey().equals("vein_ridged") && !e.getKey().equals("vein_gap")) {
                    others.add(e.getValue());
                }
            }
            Map<Node.Marker, Boolean> elsewhere = reached(others, null, false);
            List<Node> veins = new ArrayList<>();
            if (roots.get("vein_ridged") != null) {
                veins.add(roots.get("vein_ridged"));
            }
            if (roots.get("vein_gap") != null) {
                veins.add(roots.get("vein_gap"));
            }
            TreeSet<Integer> gated = new TreeSet<>();
            for (Node.Marker m : reached(veins, null, false).keySet()) {
                Integer r = index.get(m);
                if (r != null && m != t && !elsewhere.containsKey(m) && sparseSafe(m.child())) {
                    gated.add(r);
                }
            }
            add(gates, taken, new Gate(VEIN, index.get(t), 0.0, 0.0, toArray(gated)));
        }

        // range choices over an interpolated field: fields that only one arm reads
        List<Node> all = new ArrayList<>(roots.values());
        List<Node.RangeChoice> choices = new ArrayList<>();
        collectChoices(all, choices);
        for (Node.RangeChoice rc : choices) {
            Node.Marker g = (Node.Marker) rc.input();
            for (int arm = 0; arm < 2; arm++) {
                boolean in = arm == 0;
                Map<Node.Marker, Boolean> without = reached(all, rc, in);
                List<Node> armRoot = List.of(in ? rc.inRange() : rc.outRange());
                TreeSet<Integer> gated = new TreeSet<>();
                for (Node.Marker m : reached(armRoot, null, false).keySet()) {
                    Integer r = index.get(m);
                    if (r != null && m != g && !taken[r] && !without.containsKey(m) && sparseSafe(m.child())) {
                        gated.add(r);
                    }
                }
                add(gates, taken, new Gate(in ? IN_RANGE : OUT_OF_RANGE, index.get(g), rc.minInclusive(), rc.maxExclusive(), toArray(gated)));
            }
        }
        // a gate's own root must be computed everywhere
        gates.removeIf(g -> taken[g.gateRoot()]);
        return gates;
    }

    private static void add(List<Gate> gates, boolean[] taken, Gate gate) {
        if (gate.roots().length == 0) {
            return;
        }
        for (Gate g : gates) {
            // a root that gates others stays dense
            for (int r : gate.roots()) {
                if (r == g.gateRoot()) {
                    return;
                }
            }
        }
        for (int r : gate.roots()) {
            taken[r] = true;
        }
        gates.add(gate);
    }

    private static int[] toArray(TreeSet<Integer> set) {
        return set.stream().mapToInt(Integer::intValue).toArray();
    }

    /** Range choices whose input is an interpolated marker itself, in first-visit order. Not below interpolated markers. */
    private static void collectChoices(List<Node> roots, List<Node.RangeChoice> out) {
        Map<Node, Boolean> seen = new IdentityHashMap<>();
        for (Node r : roots) {
            collectChoices(r, out, seen);
        }
    }

    private static void collectChoices(Node n, List<Node.RangeChoice> out, Map<Node, Boolean> seen) {
        if (seen.put(n, Boolean.TRUE) != null) {
            return;
        }
        if (n instanceof Node.Marker m && m.type() == Node.MarkerType.INTERPOLATED) {
            return;
        }
        if (n instanceof Node.RangeChoice rc && rc.input() instanceof Node.Marker m && m.type() == Node.MarkerType.INTERPOLATED) {
            out.add(rc);
        }
        for (Node c : RefCount.children(n)) {
            collectChoices(c, out, seen);
        }
    }

    /**
     * The interpolated markers the per-block evaluation of {@code roots} can read. The walk stops at interpolated markers. With
     * {@code cut}, that range choice's one arm ({@code cutIn}: its in-range arm) is not entered.
     */
    private static Map<Node.Marker, Boolean> reached(List<Node> roots, Node.RangeChoice cut, boolean cutIn) {
        Map<Node.Marker, Boolean> out = new IdentityHashMap<>();
        Map<Node, Boolean> seen = new IdentityHashMap<>();
        for (Node r : roots) {
            reach(r, cut, cutIn, out, seen);
        }
        return out;
    }

    private static void reach(Node n, Node.RangeChoice cut, boolean cutIn, Map<Node.Marker, Boolean> out, Map<Node, Boolean> seen) {
        if (seen.put(n, Boolean.TRUE) != null) {
            return;
        }
        if (n instanceof Node.Marker m && m.type() == Node.MarkerType.INTERPOLATED) {
            out.put(m, Boolean.TRUE);
            return;
        }
        if (n == cut) {
            reach(cut.input(), cut, cutIn, out, seen);
            reach(cutIn ? cut.outRange() : cut.inRange(), cut, cutIn, out, seen);
            return;
        }
        for (Node c : RefCount.children(n)) {
            reach(c, cut, cutIn, out, seen);
        }
    }

    /** Whether a root's tree is arithmetic over noises and y alone: computing it at fewer corners changes nothing else. */
    private static boolean sparseSafe(Node n) {
        return safe(n, new IdentityHashMap<>());
    }

    private static boolean safe(Node n, Map<Node, Boolean> seen) {
        if (seen.put(n, Boolean.TRUE) != null) {
            return true;
        }
        if (n instanceof Node.Const || n instanceof Node.YGradient || n instanceof Node.Noise || n instanceof Node.ShiftA || n instanceof Node.ShiftB
            || n instanceof Node.Shift) {
            return true;
        } else if (n instanceof Node.Ap2 a) {
            return safe(a.a(), seen) && safe(a.b(), seen);
        } else if (n instanceof Node.MulOrAdd m) {
            return safe(m.input(), seen);
        } else if (n instanceof Node.Mapped m) {
            return safe(m.input(), seen);
        } else if (n instanceof Node.Clamp c) {
            return safe(c.input(), seen);
        } else if (n instanceof Node.RangeChoice r) {
            return safe(r.input(), seen) && safe(r.inRange(), seen) && safe(r.outRange(), seen);
        } else if (n instanceof Node.ShiftedNoise s) {
            return safe(s.shiftX(), seen) && safe(s.shiftY(), seen) && safe(s.shiftZ(), seen);
        } else if (n instanceof Node.Marker m) {
            return m.type() == Node.MarkerType.CACHE_ONCE && safe(m.child(), seen);
        } else {
            return false;
        }
    }
}
