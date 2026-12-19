package dev.denismasterherobrine.generatoraccelerator2.biome;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.mojang.datafixers.util.Pair;
import dev.denismasterherobrine.generatoraccelerator2.features.HarnessWorld;
import dev.denismasterherobrine.generatoraccelerator2.testutil.Fuzz;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * The flat climate search returns vanilla's leaf for every target and every last result, including exact
 * distance ties (where vanilla's answer depends on the last result) and overflowing inputs.
 */
public class ClimateSearchTest {
    @Test
    void overworldMatchesVanilla() {
        compare(new MultiNoiseBiomeSourceParameterList(MultiNoiseBiomeSourceParameterList.Preset.OVERWORLD, HarnessWorld.registries().biomes.asLookup()).parameters(), Fuzz.size(600_000, 60_000));
    }

    @Test
    void netherMatchesVanilla() {
        compare(new MultiNoiseBiomeSourceParameterList(MultiNoiseBiomeSourceParameterList.Preset.NETHER, HarnessWorld.registries().biomes.asLookup()).parameters(), Fuzz.size(200_000, 20_000));
    }

    @Test
    void tinyListsMatchVanilla() {
        Random r = new Random(5);
        for (int size = 1; size <= 9; size++) {
            List<Pair<Climate.ParameterPoint, Integer>> entries = new ArrayList<>();
            for (int i = 0; i < size; i++) {
                entries.add(Pair.of(randomPoint(r), i));
            }
            compare(new Climate.ParameterList<>(entries), Fuzz.size(20_000, 5_000));
        }
    }

    /** Bounds beyond vanilla's range, and beyond {@code FlatClimateTree.SMALL}, where the walk sums every term. */
    @Test
    void wideListsMatchVanilla() {
        Random r = new Random(9);
        for (long scale : new long[] { 5, 40_000_000 }) {
            for (int size : new int[] { 3, 60, 700 }) {
                List<Pair<Climate.ParameterPoint, Integer>> entries = new ArrayList<>();
                for (int i = 0; i < size; i++) {
                    Climate.ParameterPoint p = randomPoint(r);
                    entries.add(Pair.of(new Climate.ParameterPoint(scaled(p.temperature(), scale), scaled(p.humidity(), scale), scaled(p.continentalness(), scale),
                        scaled(p.erosion(), scale), scaled(p.depth(), scale), scaled(p.weirdness(), scale), p.offset() * scale), i));
                }
                compare(new Climate.ParameterList<>(entries), 20_000);
            }
        }
    }

    private static Climate.Parameter scaled(Climate.Parameter p, long scale) {
        return new Climate.Parameter(p.min() * scale, p.max() * scale);
    }

    /** {@code FlatClimateTree.alone} against a count of the leaves at the nearest distance, ties included. */
    @Test
    void aloneMatchesLeafCount() {
        Climate.ParameterList<Holder<Biome>> list = new MultiNoiseBiomeSourceParameterList(MultiNoiseBiomeSourceParameterList.Preset.OVERWORLD,
            HarnessWorld.registries().biomes.asLookup()).parameters();
        Climate.RTree<Holder<Biome>> tree = list.index;
        FlatClimateTree flat = ((Ga2ClimateTree) (Object) tree).ga2$flat();
        List<Climate.RTree.Leaf<Holder<Biome>>> leaves = new ArrayList<>();
        collect(tree.root, leaves);
        Random r = new Random(77);
        int ties = 0;
        for (int it = 0, n = Fuzz.size(40_000, 8_000); it < n; it++) {
            long[] q = new long[7];
            for (int d = 0; d < 6; d++) {
                q[d] = it % 2 == 0 ? Climate.quantizeCoord((float) (r.nextGaussian() * 0.6)) : (r.nextInt(9) - 4) * 2500L;
            }
            long best = Long.MAX_VALUE;
            int atBest = 0;
            for (Climate.RTree.Leaf<Holder<Biome>> leaf : leaves) {
                long s = 0;
                for (int d = 0; d < 7; d++) {
                    long t = leaf.parameterSpace[d].distance(q[d]);
                    s += t * t;
                }
                if (s < best) {
                    best = s;
                    atBest = 1;
                } else if (s == best) {
                    atBest++;
                }
            }
            int id = flat.search(q[0], q[1], q[2], q[3], q[4], q[5], -1);
            assertEquals(atBest == 1, flat.alone(q[0], q[1], q[2], q[3], q[4], q[5], id), "query " + it + ": " + atBest + " leaves at the nearest distance");
            Object value = flat.leaf(id).value;
            int otherValues = 0;
            for (Climate.RTree.Leaf<Holder<Biome>> leaf : leaves) {
                long s = 0;
                for (int d = 0; d < 7; d++) {
                    long t = leaf.parameterSpace[d].distance(q[d]);
                    s += t * t;
                }
                if (s == best && leaf.value != value) {
                    otherValues++;
                }
            }
            assertEquals(otherValues == 0, flat.alone(q[0], q[1], q[2], q[3], q[4], q[5], id, true), "query " + it + ": " + otherValues + " other values at the nearest distance");
            if (atBest > 1) {
                ties++;
            }
        }
        Assertions.assertTrue(ties > 100, "too few ties to test: " + ties);
    }

    /**
     * {@code FlatClimateTree.secondAlone} against a count of the leaves at the second answer's distance whose biome is neither the
     * second's nor the first's ({@code searchFittest}, Biolith's search).
     */
    @Test
    void secondAloneMatchesLeafCount() {
        Climate.ParameterList<Holder<Biome>> list = new MultiNoiseBiomeSourceParameterList(MultiNoiseBiomeSourceParameterList.Preset.OVERWORLD,
            HarnessWorld.registries().biomes.asLookup()).parameters();
        FlatClimateTree flat = ((Ga2ClimateTree) (Object) list.index).ga2$flat();
        int nodes = flat.nodes();
        int[] keys = new int[nodes + 1];
        Map<Object, Integer> numbers = new IdentityHashMap<>();
        List<Integer> leafIds = new ArrayList<>();
        for (int id = 0; id < nodes; id++) {
            if (flat.leaf(id) != null) {
                keys[id] = numbers.computeIfAbsent(flat.leaf(id).value, k -> numbers.size() + 1);
                leafIds.add(id);
            }
        }
        Random r = new Random(78);
        int[] ids = new int[2];
        long[] distance = new long[2];
        int ties = 0;
        for (int it = 0, n = Fuzz.size(40_000, 8_000); it < n; it++) {
            long[] q = new long[6];
            for (int d = 0; d < 6; d++) {
                q[d] = it % 2 == 0 ? Climate.quantizeCoord((float) (r.nextGaussian() * 0.6)) : (r.nextInt(9) - 4) * 2500L;
            }
            flat.searchFittest(q[0], q[1], q[2], q[3], q[4], q[5], keys, -1, -1, ids, distance);
            int u = ids[0], p = ids[1];
            if (p < 0) {
                continue;
            }
            int others = 0;
            for (int id : leafIds) {
                if (id != p && flat.distanceTo(id, q[0], q[1], q[2], q[3], q[4], q[5]) == distance[1] && keys[id] != keys[p] && keys[id] != keys[u]) {
                    others++;
                }
            }
            assertEquals(others == 0, flat.secondAlone(q[0], q[1], q[2], q[3], q[4], q[5], p, keys, keys[u]), "query " + it + ": " + others + " other biomes at the second distance");
            if (others > 0) {
                ties++;
            }
        }
        Assertions.assertTrue(ties > 20, "too few ties to test: " + ties);
    }

    private static Climate.ParameterPoint randomPoint(Random r) {
        Climate.Parameter[] p = new Climate.Parameter[6];
        for (int d = 0; d < 6; d++) {
            float a = (r.nextInt(9) - 4) * 0.25f;
            float b = a + r.nextInt(3) * 0.25f;
            p[d] = Climate.Parameter.span(a, b);
        }
        return new Climate.ParameterPoint(p[0], p[1], p[2], p[3], p[4], p[5], r.nextInt(3) == 0 ? Climate.quantizeCoord(r.nextFloat() * 0.5f) : 0L);
    }

    /** A quiet search ({@link ClimateSearch#quietly}) answers as a plain one and leaves the thread's last result where it was. */
    @Test
    void quietSearchKeepsLastResult() {
        Climate.ParameterList<Holder<Biome>> list = new MultiNoiseBiomeSourceParameterList(MultiNoiseBiomeSourceParameterList.Preset.OVERWORLD,
            HarnessWorld.registries().biomes.asLookup()).parameters();
        Climate.RTree<Holder<Biome>> tree = list.index;
        List<Climate.RTree.Leaf<Holder<Biome>>> leaves = new ArrayList<>();
        collect(tree.root, leaves);
        Random r = new Random(77);
        for (int it = 0; it < 2_000; it++) {
            Climate.TargetPoint target = new Climate.TargetPoint((r.nextInt(9) - 4) * 2500L, (r.nextInt(9) - 4) * 2500L, (r.nextInt(9) - 4) * 2500L,
                (r.nextInt(9) - 4) * 2500L, (r.nextInt(9) - 4) * 2500L, (r.nextInt(9) - 4) * 2500L);
            Climate.RTree.Leaf<Holder<Biome>> start = leaves.get(r.nextInt(leaves.size()));
            tree.lastResult.set(start);
            Holder<Biome> plain = list.findValue(target);
            tree.lastResult.set(start);
            Holder<Biome> quiet = ClimateSearch.quietly(() -> list.findValue(target));
            assertSame(plain, quiet, "value of query " + it);
            assertSame(start, tree.lastResult.get(), "last result after quiet query " + it);
        }
        Assertions.assertFalse(ClimateSearch.quiet(), "the quiet flag was left on");
    }

    private static <T> void compare(Climate.ParameterList<T> list, int perMode) {
        Climate.RTree<T> tree = list.index;
        List<Climate.RTree.Leaf<T>> leaves = new ArrayList<>();
        collect(tree.root, leaves);
        Random r = new Random(1234);
        long[] q = new long[6];
        Climate.RTree.Leaf<T> vanillaLast = null;
        Climate.RTree.Leaf<T> flatLast = null;
        int checked = 0;
        for (int mode = 0; mode < 4; mode++) {
            for (int it = 0; it < perMode; it++) {
                switch (mode) {
                    case 0 -> {
                        for (int d = 0; d < 6; d++) {
                            q[d] = Climate.quantizeCoord((float) (r.nextGaussian() * 0.6));
                        }
                    }
                    case 1 -> {
                        // a coarse grid lands on exact distance ties between leaves
                        for (int d = 0; d < 6; d++) {
                            q[d] = (r.nextInt(9) - 4) * 2500L;
                        }
                    }
                    case 2 -> {
                        // a column walk, like the biome fill of one chunk
                        if (it % 1536 == 0) {
                            for (int d = 0; d < 6; d++) {
                                q[d] = (long) (r.nextGaussian() * 6000);
                            }
                        }
                        for (int d = 0; d < 6; d++) {
                            q[d] += (long) (r.nextGaussian() * 150);
                        }
                        q[4] = (it % 96 < 48) ? 0 : (long) (r.nextFloat() * 12000);
                    }
                    default -> {
                        for (int d = 0; d < 6; d++) {
                            q[d] = r.nextInt(5) == 0
                                ? (r.nextBoolean() ? Long.MAX_VALUE - r.nextInt(3) : Long.MIN_VALUE + r.nextInt(3))
                                : (r.nextInt(3) == 0 ? (long) (r.nextGaussian() * 4e9) : r.nextInt(80001) - 40000);
                        }
                    }
                }
                Climate.TargetPoint target = new Climate.TargetPoint(q[0], q[1], q[2], q[3], q[4], q[5]);
                if (it % 7 == 0) {
                    // restart both chains from the same random last result (or none)
                    Climate.RTree.Leaf<T> start = r.nextInt(5) == 0 ? null : leaves.get(r.nextInt(leaves.size()));
                    vanillaLast = start;
                    flatLast = start;
                }
                tree.lastResult.set(vanillaLast);
                T expected = ClimateSearch.vanilla(() -> list.findValue(target));
                vanillaLast = tree.lastResult.get();
                tree.lastResult.set(flatLast);
                T actual = list.findValue(target);
                flatLast = tree.lastResult.get();
                assertSame(vanillaLast, flatLast, "leaf for mode " + mode + " query " + it);
                assertSame(expected, actual, "value for mode " + mode + " query " + it);
                checked++;
            }
        }
        assertEquals(4 * perMode, checked);
    }

    private static <T> void collect(Climate.RTree.Node<T> node, List<Climate.RTree.Leaf<T>> out) {
        if (node instanceof Climate.RTree.Leaf<T> leaf) {
            out.add(leaf);
        } else if (node instanceof Climate.RTree.SubTree<T> sub) {
            for (Climate.RTree.Node<T> child : sub.children) {
                collect(child, out);
            }
        }
    }
}
