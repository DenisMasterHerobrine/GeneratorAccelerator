package dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves;

import java.util.concurrent.atomic.AtomicReferenceArray;
import javax.annotation.Nullable;

/**
 * The liquid tables of the chunks a dimension generated last. Better Caves makes a table of 256 blocks per chunk and keeps every one of them
 * until the game closes, about 1.4 KB per chunk or half a gigabyte for a world of 390,000 chunks. A chunk's table is read by its own
 * noise fill and its carvers only. The table follows from the chunk's position, so one that had to make room is simply made again.
 */
public final class LiquidTables {
    /** Chunks along a side of the square in which no two chunks share a place. */
    private static final int SIDE = 64;

    private record Kept(int x, int z, Object table) {}

    private final AtomicReferenceArray<Kept> places = new AtomicReferenceArray<>(SIDE * SIDE);

    private static int place(int x, int z) {
        return (x & SIDE - 1) * SIDE + (z & SIDE - 1);
    }

    @Nullable
    public Object get(int x, int z) {
        Kept kept = this.places.get(place(x, z));
        return kept != null && kept.x == x && kept.z == z ? kept.table : null;
    }

    public void put(int x, int z, Object table) {
        this.places.set(place(x, z), new Kept(x, z, table));
    }
}
