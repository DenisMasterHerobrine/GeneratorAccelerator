package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.TreeSet;

/** Independent geometric corner-set oracle for repeated and neighboring cells in two listed chunks. */
public final class RecheckFixture {
    /** Horizontal/vertical cell counts and per-chunk corner grid dimensions, in elements. */
    public static final int PER = 4, CY = 4, NY = 5, MARKS = 250;

    /** Prevents construction of a static fixture. */
    private RecheckFixture() {}

    /** @return 128 uncertain cells containing duplicates, neighbors, top cells and both listed chunks */
    public static int[] cells() {
        int[] values = new int[128];
        int[] pattern = {0, 1, 1, 4, 16, 63, 64, 127, 64, 80, 65, 124};
        for (int i = 0; i < values.length; i++) values[i] = pattern[i % pattern.length];
        return values;
    }

    /**
     * Constructs expected corner positions with explicit X/Z/Y offsets; list order is intentionally unspecified.
     * @param reported number of uncertain cells reported before capacity truncation
     * @param capacity retained cell-list capacity
     * @return sorted unique corner indices
     */
    public static int[] expected(int reported, int capacity) {
        int[] cells = cells();
        TreeSet<Integer> corners = new TreeSet<>();
        for (int i = 0; i < Math.min(reported, capacity); i++) {
            int cell = cells[i], li = cell / (PER * PER * CY);
            int x = cell / (PER * CY) % PER, z = cell / CY % PER, y = cell % CY;
            for (int dx = 0; dx <= 1; dx++) for (int dz = 0; dz <= 1; dz++) for (int dy = 0; dy <= 1; dy++) {
                corners.add(li * (PER + 1) * (PER + 1) * NY + (x + dx) * (PER + 1) * NY + (z + dz) * NY + y + dy);
            }
        }
        return corners.stream().mapToInt(Integer::intValue).toArray();
    }

    /**
     * Verifies counter conservation, unique atomic output, exact marks and preserved padded tails.
     * @param reported initial uncertain cell count
     * @param capacity retained cell capacity
     * @param counts counter output with at least sixteen ints
     * @param marks mark output with MARKS active ints and optional sentinel tail
     * @param corners corner-list output prefilled with sentinel 999
     */
    public static void verify(int reported, int capacity, int[] counts, int[] marks, int[] corners) {
        int[] expected = expected(reported, capacity);
        assertEquals(reported, counts[0]); assertEquals(expected.length, counts[1]);
        int[] actual = Arrays.copyOf(corners, counts[1]); Arrays.sort(actual);
        assertArrayEquals(expected, actual);
        for (int i = 2; i < 16; i++) assertEquals(0, counts[i]);
        for (int i = 16; i < counts.length; i++) assertEquals(999, counts[i]);
        for (int i = 0; i < MARKS; i++) assertEquals(Arrays.binarySearch(expected, i) >= 0 ? 1 : 0, marks[i], "mark " + i);
        for (int i = MARKS; i < marks.length; i++) assertEquals(999, marks[i]);
        for (int i = expected.length; i < corners.length; i++) assertEquals(999, corners[i]);
    }
}
