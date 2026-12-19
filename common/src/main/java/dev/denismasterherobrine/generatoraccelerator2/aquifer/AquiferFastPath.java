package dev.denismasterherobrine.generatoraccelerator2.aquifer;

import com.google.common.collect.MapMaker;
import com.google.common.collect.ObjectArrays;
import dev.denismasterherobrine.generatoraccelerator2.compat.MixinTargets;
import dev.denismasterherobrine.generatoraccelerator2.dfc.DfcConfig;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.DfcHooks;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.SurfaceLevels;
import java.util.Map;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;

/**
 * Decides, once per {@code NoiseBasedAquifer}, whether the exact fast path runs for it. The work
 * itself is in {@code NoiseBasedAquiferMixin}. This class is independent of the density function
 * compiler. It therefore also works when the compiler's NoiseChunk hooks are off for compatibility.
 */
public final class AquiferFastPath {
    private AquiferFastPath() {}

    /** The instance runs vanilla code. */
    public static final int OFF = 0;
    /** Optimised nearest-cell search only. Computes exactly the aquifer statuses vanilla computes. */
    public static final int SEARCH = 1;
    /** Search plus per-neighbourhood classification, which may compute a few statuses ahead of vanilla. */
    public static final int CLASSIFY = 2;
    /**
     * Search, plus classification ahead. A neighbourhood is classified ahead once every status it still lacks would read
     * only preliminary surface levels the chunk already holds. Only the surface level function reads order-sensitive
     * state.
     */
    public static final int COLUMNS = 3;

    /** Returned by the hook when the original method must run. */
    public static final Object FALLBACK = new Object();
    /** The answer of a block asked without its density ({@code Ga2Aquifer.ga2$substanceBelowZero}) when the aquifer needs the density's value. */
    public static final Object NEEDS_DENSITY = new Object();

    /** The status fields a status computation evaluates itself, without the surface levels it reads through the chunk's memo. */
    public static final String[] POINT_FIELDS = { "erosion", "depth", "fluid_level_floodedness", "fluid_level_spread", "lava" };

    /** Router roots a status computation evaluates: the point fields and, through NoiseChunk.preliminarySurfaceLevel, the surface level. */
    public static String[] statusFields(Map<String, Node> roots) {
        return ObjectArrays.concat(POINT_FIELDS, SurfaceLevels.fields(roots), String.class);
    }

    /**
     * {@code -Dgeneratoraccelerator2.aquifer.airBoxes=false} turns off whole-cell air from known statuses in neighbourhoods
     * that are not classified. Tests toggle it.
     */
    public static boolean AIR_BOXES = !"false".equals(System.getProperty("generatoraccelerator2.aquifer.airBoxes"));

    /**
     * {@code -Dgeneratoraccelerator2.aquifer.sitePairs=false} turns off the second pass of a box's decision, which compares the
     * neighbourhood's cells pair by pair. Tests toggle it.
     */
    public static boolean SITE_PAIRS = !"false".equals(System.getProperty("generatoraccelerator2.aquifer.sitePairs"));
    /** Boxes the first pass sent to the search and the second pass decided again, and those it then answered. */
    public static final LongAdder PAIR_TRIED = new LongAdder();
    public static final LongAdder PAIR_WON = new LongAdder();
    public static final PairGate PAIR_GATE = new PairGate();

    /**
     * Whether the second pass pays for itself. It costs about as much as searching a few blocks, and it helps only where the cells
     * it leaves out were the ones in the way. After 2048 tries with under 5% answered it pauses for 65536 boxes. The counts are
     * shared by every aquifer and updated without a lock. A lost update only shifts a window.
     */
    public static final class PairGate {
        private static final int WINDOW = 2048;
        private static final int PAUSE = 65536;
        private int tried;
        private int won;
        private int paused;
        private volatile boolean off;

        public boolean allows() {
            if (!off) {
                return true;
            }
            if (++paused >= PAUSE) {
                paused = 0;
                tried = 0;
                won = 0;
                off = false;
                return true;
            }
            return false;
        }

        public void record(boolean win) {
            PAIR_TRIED.increment();
            if (win) {
                PAIR_WON.increment();
                won++;
            }
            if (++tried >= WINDOW) {
                if (won * 20 < tried) {
                    off = true;
                }
                tried = 0;
                won = 0;
            }
        }
    }

    /** {@code -Dgeneratoraccelerator2.aquifer.columns=false} keeps such routers in plain search mode. */
    private static final boolean COLUMNS_ENABLED = !"false".equals(System.getProperty("generatoraccelerator2.aquifer.columns"));

    /** Per-path counters for tests and benchmarks. Compiled out unless the property is set at startup. */
    public static final boolean STATS = Boolean.getBoolean("generatoraccelerator2.aquifer.stats");
    public static final LongAdder SOLID = new LongAdder();
    public static final LongAdder LAVA = new LongAdder();
    /** Blocks above the heights vanilla samples cells at ({@code skipSamplingAboveY}). */
    public static final LongAdder ABOVE_SAMPLING = new LongAdder();
    public static final LongAdder UNIFORM = new LongAdder();
    public static final LongAdder ABOVE_FLUIDS = new LongAdder();
    public static final LongAdder SEARCHED = new LongAdder();
    public static final LongAdder FALLBACKS = new LongAdder();
    public static final LongAdder LAZY_FLAGS = new LongAdder();
    /** Neighbourhoods classified in search mode once their searches had computed every status. */
    public static final LongAdder LATE_CLASSIFIED = new LongAdder();
    /** Neighbourhoods classified ahead in {@link #COLUMNS} mode. Always counted, with one increment per neighbourhood. */
    public static final LongAdder AHEAD_CLASSIFIED = new LongAdder();
    /**
     * Aquifers whose cells were checked against the floodedness caches of {@link #cellCachesFor}, always counted. The second
     * counter holds the aquifers that kept vanilla's order after the check.
     */
    public static final LongAdder CELLS_CHECKED = new LongAdder();
    public static final LongAdder CELLS_CONFLICT = new LongAdder();
    /** Parts of whole air cells in unclassified neighbourhoods, answered from the statuses of their nearest cells. */
    public static final LongAdder BOX_AIR = new LongAdder();
    /** Blocks of unclassified neighbourhoods answered the same way, per 4x4x4 box. */
    public static final LongAdder BOX_BLOCKS = new LongAdder();

    /** Test hook. Null follows the config. Otherwise it forces the path on or off for aquifers created afterwards. */
    public static volatile Boolean override;

    /**
     * Mode per {@code RandomState.aquiferRandom()}, which every aquifer of that state receives. The mode is:
     * {@link #CLASSIFY} when the status fields read no order-sensitive state, so evaluating them for a neighbourhood ahead
     * of vanilla cannot change any value. {@link #COLUMNS} when only the surface levels the fields read through the chunk's
     * memo are order-sensitive. {@link #SEARCH} otherwise.
     */
    private static final ConcurrentMap<PositionalRandomFactory, Integer> MODES = new MapMaker().weakKeys().concurrencyLevel(4).makeMap();
    /**
     * Entries for random states whose mode holds only once each aquifer has checked its cells. Each entry holds the vanilla
     * functions of the cache_2d markers below {@code fluid_level_floodedness} that read y
     * ({@code StateDependence.cellCentreCaches}). An aquifer may have two cells in one block column where such a function
     * differs between the two cell heights. That aquifer keeps vanilla's order ({@link #SEARCH}).
     */
    private static final ConcurrentMap<PositionalRandomFactory, DensityFunction[]> CELL_CACHES =
        new MapMaker().weakKeys().concurrencyLevel(4).makeMap();

    public static void registerRandomState(PositionalRandomFactory aquiferRandom, boolean classifySafe) {
        registerMode(aquiferRandom, classifySafe ? CLASSIFY : SEARCH);
    }

    public static void registerMode(PositionalRandomFactory aquiferRandom, int mode) {
        registerMode(aquiferRandom, mode, null);
    }

    /**
     * {@link #registerMode(PositionalRandomFactory, int)}, where the mode holds for an aquifer only after its cells are checked
     * against {@code cellCaches}. Null means no check.
     */
    public static void registerMode(PositionalRandomFactory aquiferRandom, int mode, DensityFunction[] cellCaches) {
        MODES.put(aquiferRandom, mode);
        if (cellCaches != null && cellCaches.length > 0) {
            CELL_CACHES.put(aquiferRandom, cellCaches);
        } else {
            CELL_CACHES.remove(aquiferRandom);
        }
    }

    /** The functions an aquifer's cells must agree on for its mode to hold, or null ({@link #CELL_CACHES}). */
    public static DensityFunction[] cellCachesFor(PositionalRandomFactory random) {
        return CELL_CACHES.get(random);
    }

    public static int modeFor(Object aquifer, PositionalRandomFactory random) {
        if (aquifer.getClass() != Aquifer.NoiseBasedAquifer.class || !DfcHooks.enabled()) {
            return OFF;
        }
        if (MixinTargets.aquiferLiquidRegions() && !LiquidRegions.usable()) {
            return OFF; // Better Caves' liquid regions cannot be read, so the step they add cannot be applied here
        }
        Boolean forced = override;
        if (forced != null ? !forced : !DfcConfig.aquiferFastPath()) {
            return OFF;
        }
        if (!MixinTargets.aquiferAllowed()) {
            return OFF;
        }
        if (MixinTargets.aquiferSearchOnly()) {
            // Another mod's change reads state that depends on the order of status computation (YUNG's Cave Biomes).
            return SEARCH;
        }
        Integer mode = MODES.get(random);
        if (mode == null) {
            return SEARCH;
        }
        // The memo the classification reads must be vanilla's own map, filled only by vanilla's surface level methods.
        if (mode == COLUMNS && (!COLUMNS_ENABLED || !MixinTargets.surfaceLevelAllowed())) {
            return SEARCH;
        }
        return mode;
    }

    public static void resetStats() {
        SOLID.reset();
        LAVA.reset();
        ABOVE_SAMPLING.reset();
        UNIFORM.reset();
        ABOVE_FLUIDS.reset();
        SEARCHED.reset();
        FALLBACKS.reset();
        LAZY_FLAGS.reset();
        LATE_CLASSIFIED.reset();
        AHEAD_CLASSIFIED.reset();
        CELLS_CHECKED.reset();
        CELLS_CONFLICT.reset();
        BOX_AIR.reset();
        BOX_BLOCKS.reset();
        PAIR_TRIED.reset();
        PAIR_WON.reset();
    }

    public static String statsLine() {
        return "solid " + SOLID.sum() + ", lava " + LAVA.sum() + ", above sampling " + ABOVE_SAMPLING.sum() + ", uniform " + UNIFORM.sum() + ", above fluids " + ABOVE_FLUIDS.sum()
            + ", searched " + SEARCHED.sum() + ", fallback " + FALLBACKS.sum() + ", lazy flags resolved " + LAZY_FLAGS.sum()
            + ", late classified " + LATE_CLASSIFIED.sum() + ", classified ahead " + AHEAD_CLASSIFIED.sum()
            + ", aquifers checked for column caches " + CELLS_CHECKED.sum() + " (" + CELLS_CONFLICT.sum() + " kept vanilla's order)" + ", air cell parts from known statuses " + BOX_AIR.sum() + ", blocks from known statuses " + BOX_BLOCKS.sum()
            + ", boxes compared cell by cell " + PAIR_TRIED.sum() + " (" + PAIR_WON.sum() + " answered)";
    }
}
