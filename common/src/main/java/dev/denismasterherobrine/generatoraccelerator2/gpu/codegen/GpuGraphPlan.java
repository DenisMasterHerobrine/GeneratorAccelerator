package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.dfc.analysis.CoordDeps;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Backend-independent roots and layouts for the migrated region stages; contains no OpenCL source or native objects. */
public final class GpuGraphPlan {
    /** Accepted order-sensitive SinglePointContext caches: descending surface walks or checked floodedness columns. */
    public enum Cache2d { WALK, FLOODED }
    /** Flat-cache markers in plane-major buffer order. */
    private final List<Node.Marker> flats;
    /** Flat marker identities mapped to plane indices, immutable after construction. */
    private final Map<Node.Marker, Integer> flatIndices;
    /** Hoisted X/Z roots in the region's interleaved column order. */
    private final List<Node> hoisted;
    /** Hoist identities resolved to interleaved column offsets. */
    private final Map<Node, Integer> hoistIndices;
    /** Corner roots in plane-major density buffer order, shared by full and sparse per-chunk evaluation. */
    private final List<Node> corners;
    /** X/Z-only block-tree roots in interleaved block-column order. */
    private final List<Node> blockHoisted;
    /** Horizontal distance between density corners, in blocks. */
    private final int cellWidth;
    /** Vertical density-corner spacing in blocks. */
    private final int cellHeight;
    /** Lowest density corner Y in blocks, aligned to cellHeight. */
    private final int minY;

    /**
     * Captures immutable migration metadata from the graph planner.
     * @param flats flat markers in buffer order
     * @param hoisted X/Z hoisted expressions in buffer order
     * @param cellWidth positive horizontal density-cell width in blocks
     * @throws IllegalArgumentException for duplicate flat identities or invalid cell width
     */
    public GpuGraphPlan(List<Node.Marker> flats, List<Node> hoisted, int cellWidth) {
        this(flats, hoisted, List.of(), cellWidth, 1, 0);
    }

    /**
     * Captures layouts for flat, hoist and shared FP64 corner stages.
     * @param flats flat markers in plane order
     * @param hoisted hoisted roots in interleaved order
     * @param corners shared corner roots in plane order
     * @param cellWidth positive horizontal cell width dividing 16, in blocks
     * @param cellHeight positive vertical cell height in blocks
     * @param minY first corner Y in blocks, aligned to cellHeight
     * @throws IllegalArgumentException for duplicate identities, invalid cells or hoist roots reading chunk state/Y
     */
    public GpuGraphPlan(List<Node.Marker> flats, List<Node> hoisted, List<Node> corners,
                        int cellWidth, int cellHeight, int minY) {
        this(flats, hoisted, corners, List.of(), cellWidth, cellHeight, minY);
    }

    /**
     * Captures layouts for the migrated region stages, including per-block X/Z work.
     * @param flats flat markers in plane order
     * @param hoisted density-corner-column roots in interleaved order
     * @param corners corner roots in plane order
     * @param blockHoisted block-column roots in interleaved order
     * @param cellWidth positive horizontal cell width dividing 16, in blocks
     * @param cellHeight positive vertical cell height in blocks
     * @param minY first corner Y in blocks, aligned to cellHeight
     * @throws IllegalArgumentException for invalid cells, duplicate identities or non-X/Z hoisted roots
     */
    public GpuGraphPlan(List<Node.Marker> flats, List<Node> hoisted, List<Node> corners, List<Node> blockHoisted,
                        int cellWidth, int cellHeight, int minY) {
        if (cellWidth <= 0 || 16 % cellWidth != 0) throw new IllegalArgumentException("Invalid GPU density cell width " + cellWidth);
        if (cellHeight <= 0 || minY % cellHeight != 0) throw new IllegalArgumentException("Invalid GPU vertical corner layout");
        this.flats = List.copyOf(flats);
        this.hoisted = List.copyOf(hoisted);
        this.cellWidth = cellWidth;
        this.cellHeight = cellHeight;
        this.minY = minY;
        this.corners = List.copyOf(corners);
        this.blockHoisted = List.copyOf(blockHoisted);
        Map<Node.Marker, Integer> indices = new IdentityHashMap<>();
        for (int i = 0; i < flats.size(); i++) {
            Node.Marker marker = flats.get(i);
            if (marker.type() != Node.MarkerType.FLAT_CACHE || indices.put(marker, i) != null) {
                throw new IllegalArgumentException("GPU flat layout needs distinct FLAT_CACHE markers");
            }
        }
        flatIndices = Collections.unmodifiableMap(indices);
        CoordDeps dependencies = new CoordDeps(true);
        Map<Node, Integer> hoistLookup = new IdentityHashMap<>();
        for (int i = 0; i < this.hoisted.size(); i++) {
            Node root = this.hoisted.get(i);
            if (hoistLookup.put(root, i) != null) throw new IllegalArgumentException("Duplicate GPU hoist root identity");
            if (!dependencies.of(root).isXzOrConst()) {
                throw new IllegalArgumentException("GPU hoist root depends on Y or chunk state: " + root.getClass().getSimpleName());
            }
        }
        hoistIndices = Collections.unmodifiableMap(hoistLookup);
        Map<Node, Boolean> blockSeen = new IdentityHashMap<>();
        for (Node root : this.blockHoisted) {
            if (blockSeen.put(root, Boolean.TRUE) != null || !dependencies.of(root).isXzOrConst()) {
                throw new IllegalArgumentException("Invalid GPU block-hoist root: " + root.getClass().getSimpleName());
            }
        }
    }

    /** @return flat markers in plane order; immutable */
    public List<Node.Marker> flats() { return flats; }

    /** @return X/Z roots in interleaved column order; immutable */
    public List<Node> hoisted() { return hoisted; }

    /** @return horizontal corner spacing in blocks */
    public int cellWidth() { return cellWidth; }

    /** @return immutable shared corner roots in plane order */
    public List<Node> corners() { return corners; }

    /** @return immutable block-column roots in interleaved order */
    public List<Node> blockHoisted() { return blockHoisted; }

    /** @return vertical corner spacing in blocks */
    public int cellHeight() { return cellHeight; }

    /** @return first corner Y in blocks */
    public int minY() { return minY; }

    /**
     * Resolves a hoisted subtree that a corner helper can replace with a buffer read.
     * @param node expression identity
     * @return interleaved root offset, or -1 if this node is evaluated by the corner stage
     */
    public int hoistIndex(Node node) { return hoistIndices.getOrDefault(node, -1); }

    /**
     * Resolves a flat marker by identity, even when two markers have equal record contents.
     * @param marker marker identity to resolve
     * @return flat-cache plane index
     * @throws IllegalArgumentException if not planned
     */
    public int flatIndex(Node.Marker marker) {
        Integer index = flatIndices.get(marker);
        if (index == null) throw new IllegalArgumentException("Unplanned GPU flat marker");
        return index;
    }
}
