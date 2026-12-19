package dev.denismasterherobrine.generatoraccelerator2.dfc.ir;

import javax.annotation.Nullable;

/**
 * The positions at which a function asks another function, when they are known ahead: the cell points of a world's cellular grid, for
 * example. Inside a chunk's flat-cache grid a {@code flat_cache} answers from its quart corner, so the asked function may give the
 * chunk another answer there than it gives every other chunk ({@link Node.InFlatGrid}). Where none of the positions does, the chunk's
 * values are the world's.
 *
 * <p>Equal sites must be equal objects. They are part of interned nodes.
 */
public interface PointSites {
    /**
     * Whether one of the positions lies in the block columns {@code [x0, x1]} by {@code [z0, z1]} and gives another answer inside a
     * chunk's grid than outside one. The asking function is evaluated at heights {@code [y0, y1]}.
     */
    boolean differIn(int x0, int z0, int x1, int z1, int y0, int y1);

    /** These sites for a function asked at heights of its own, or null when the positions depend on the asking height. */
    @Nullable
    PointSites atAnyHeight();
}
