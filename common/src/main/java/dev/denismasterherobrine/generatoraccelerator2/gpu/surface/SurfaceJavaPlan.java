package dev.denismasterherobrine.generatoraccelerator2.gpu.surface;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuNoiseTables;
import dev.denismasterherobrine.generatoraccelerator2.surface.compile.Ir;
import dev.denismasterherobrine.generatoraccelerator2.surface.compile.SurfaceExtern;
import java.util.*;
import net.minecraft.world.level.block.state.BlockState;

/** Cold, dimension-specific JavaToGpu surface input. Seed-dependent values stay in uploaded tables. */
public final class SurfaceJavaPlan {
    /** Lowered rule tree, used only during bytecode generation. */
    public final Ir.Rule root;
    /** Stable GPU state ids, used only during bytecode generation. */
    public final Map<BlockState, Integer> states;
    /** Primitive state kinds and heightmap/fluid predicates, indexed by unsigned id. */
    public final byte[] kinds, flags;
    /**
     * Seed-dependent surface table and primitive descriptor layout.
     * Header indices: 0 height, 1 minY, 2 quart height, 3 biome-window entries, 4 default state,
     * 5 predicate offset, 6 predicate words/biome, 7 biome-info offset, 8 bands offset, 9 band count,
     * 10 seeds offset, 11 snow-offset slot, 12 extern offsets, 13/14/15 surface/secondary/bands noise ids,
     * 16 condition-noise slots, 17 biome count, 18 biome-use hint, 19 simplex headers,
     * 20 packed noise descriptors, 21 condition-noise indices, 22 simplex-factor offset,
     * 23/24 secondary/bands-use hints. Each noise descriptor has permutation offset, octave offset and two octave counts.
     */
    public final int[] table, config;
    /** Normalization and simplex factors. */
    public final double[] factors;
    /** Dimension-local noise tables. */
    public final GpuNoiseTables noises;
    /** Resolved gradient endpoints and vertical anchors, in block Y. */
    public final int[] gradLo, gradHi, anchors;
    /** Primitive extern operands in compiled rule/condition order. */
    public final SurfaceExtern.JavaForm[] rules, conditions;
    /** Whether parallel palette resizing is enabled. */
    public final boolean parallel;

    /**
     * Copies resolved dimension data into primitive device descriptors.
     * @param root rule tree
     * @param states GPU state ids
     * @param kinds state kinds
     * @param flags state heightmap/fluid flags
     * @param table seed-dependent surface data
     * @param specs dimension-local noises
     * @param header sixteen layout constants
     * @param slots condition-noise spec indices
     * @param gradLo gradient lower endpoints
     * @param gradHi gradient upper endpoints
     * @param anchors resolved anchors
     * @param simplex per-temperature-noise permutation offsets
     * @param simplexBase first permutation int in the surface table
     * @param inputs initial simplex input factors
     * @param values initial simplex value factors
     * @param rules extern rule operations
     * @param conditions extern condition operations
     * @param parallel parallel palette resize policy
     * @param biomes number of GPU biome ids
     */
    SurfaceJavaPlan(Ir.Rule root, Map<BlockState, Integer> states, byte[] kinds, byte[] flags, int[] table, List<NoiseSpec> specs,
                    int[] header, int[] slots, int[] gradLo, int[] gradHi, int[] anchors, int[][] simplex, int simplexBase,
                    double[] inputs, double[] values, SurfaceExtern.JavaForm[] rules, SurfaceExtern.JavaForm[] conditions, boolean parallel,
                    int biomes) {
        this.root = root; this.states = Map.copyOf(states); this.kinds = kinds.clone(); this.flags = flags.clone();
        this.table = table.clone(); this.gradLo = gradLo.clone(); this.gradHi = gradHi.clone(); this.anchors = anchors.clone();
        this.rules = rules.clone(); this.conditions = conditions.clone(); this.parallel = parallel;
        noises = GpuNoiseTables.pack(specs, List.of());
        int levels = 0; for (int[] offsets : simplex) levels += offsets.length;
        config = new int[32 + 6 + levels + specs.size() * 4 + slots.length];
        System.arraycopy(header, 0, config, 0, 16);
        config[16] = slots.length; config[17] = biomes;
        config[18] = biome(root) ? 1 : 0;
        config[19] = 32; config[20] = 38 + levels; config[21] = config[20] + specs.size() * 4; config[22] = specs.size();
        config[23] = secondary(root) ? 1 : 0; config[24] = bands(root) ? 1 : 0;
        factors = new double[specs.size() + 6];
        for (int t = 0, at = 38; t < 3; t++) {
            config[32 + t * 2] = simplex[t].length; config[33 + t * 2] = at;
            for (int offset : simplex[t]) config[at++] = offset < 0 ? -1 : simplexBase + offset;
            factors[specs.size() + t * 2] = inputs[t]; factors[specs.size() + t * 2 + 1] = values[t];
        }
        for (int i = 0; i < specs.size(); i++) {
            var noise = noises.specs().get(i); int at = config[20] + i * 4;
            config[at] = noise.permutationOffset(); config[at + 1] = noise.octaveOffset();
            config[at + 2] = noise.firstCount(); config[at + 3] = noise.octaveCount(); factors[i] = noise.valueFactor();
        }
        System.arraycopy(slots, 0, config, config[21], slots.length);
    }

    /** @param r rule subtree
     * @return whether block-biome lookup is needed
     */
    private static boolean biome(Ir.Rule r) {
        return r instanceof Ir.Test t ? biome(t.cond()) || biome(t.then()) : r instanceof Ir.Seq s && s.rules().stream().anyMatch(SurfaceJavaPlan::biome);
    }
    /** @param c condition subtree
     * @return whether it reads the block biome
     */
    private static boolean biome(Ir.Cond c) {
        return c instanceof Ir.Biome || c instanceof Ir.Temperature || c instanceof Ir.Not n && biome(n.target())
            || c instanceof Ir.All a && a.conds().stream().anyMatch(SurfaceJavaPlan::biome)
            || c instanceof Ir.Any a && a.conds().stream().anyMatch(SurfaceJavaPlan::biome);
    }
    /** @param r rule subtree
     * @return whether secondary stone-depth noise is needed
     */
    private static boolean secondary(Ir.Rule r) {
        return r instanceof Ir.Test t ? secondary(t.cond()) || secondary(t.then())
            : r instanceof Ir.Seq s && s.rules().stream().anyMatch(SurfaceJavaPlan::secondary);
    }
    /** @param c condition subtree
     * @return whether it reads secondary depth
     */
    private static boolean secondary(Ir.Cond c) {
        return c instanceof Ir.StoneDepth s && s.secondaryRange() != 0 || c instanceof Ir.Not n && secondary(n.target())
            || c instanceof Ir.All a && a.conds().stream().anyMatch(SurfaceJavaPlan::secondary)
            || c instanceof Ir.Any a && a.conds().stream().anyMatch(SurfaceJavaPlan::secondary);
    }
    /** @param r rule subtree
     * @return whether vanilla bands noise is needed
     */
    private static boolean bands(Ir.Rule r) {
        return r instanceof Ir.Bands || r instanceof Ir.Test t && bands(t.then())
            || r instanceof Ir.Seq s && s.rules().stream().anyMatch(SurfaceJavaPlan::bands);
    }
}
