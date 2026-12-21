package dev.denismasterherobrine.generatoraccelerator2.dfc.runtime;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.aquifer.CellAir;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.dfc.DfcConfig;
import dev.denismasterherobrine.generatoraccelerator2.dfc.analysis.CellBounds;
import dev.denismasterherobrine.generatoraccelerator2.dfc.analysis.SkyBounds;
import dev.denismasterherobrine.generatoraccelerator2.dfc.analysis.SparseCorners;
import dev.denismasterherobrine.generatoraccelerator2.dfc.codegen.CellProgram;
import dev.denismasterherobrine.generatoraccelerator2.dfc.codegen.CellTemplate;
import dev.denismasterherobrine.generatoraccelerator2.dfc.codegen.ColumnProgram;
import dev.denismasterherobrine.generatoraccelerator2.dfc.codegen.ColumnTemplate;
import dev.denismasterherobrine.generatoraccelerator2.dfc.codegen.FlatGrid;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.dfc.pipeline.Compiler;
import dev.denismasterherobrine.generatoraccelerator2.mixin.dfc.NoiseChunkAccessor;
import dev.denismasterherobrine.generatoraccelerator2.mixin.dfc.NoiseInterpolatorAccessor;
import dev.denismasterherobrine.generatoraccelerator2.platform.Names;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.OreVeinifier;
import net.minecraft.world.level.levelgen.blending.Blender;
import javax.annotation.Nullable;

/**
 * Per-{@link NoiseChunk} state of the compiled programs: the column program bound to this chunk's
 * cache wrappers, the cell programs bound to its cell caches, the interpolator-to-root mapping,
 * the beardifier culler and the scratch buffers. One chunk is only ever filled by one thread,
 * like vanilla's own interpolator state.
 */
public final class ChunkBinding {
    private static final AtomicInteger DIAG_LOGS = new AtomicInteger();
    private static final HookTargets.Hook FINAL_DENSITY = HookTargets.hook(HookTargets.NOISE_FINAL_DENSITY);

    private final NoiseChunk chunk;
    private final NoiseChunkAccessor acc;
    private final ColumnProgram column;
    private final Map<NoiseChunk.NoiseInterpolator, Integer> rootIndex = new IdentityHashMap<>();
    private final NoiseChunk.NoiseInterpolator[] interpolatorByRoot;
    private final double[] columnScratch;
    private final double[][] out;
    private final int cellCountY;
    private final int cellNoiseMinY;
    private final int cellHeight;
    private final int cellWidth;
    private int lastColumnX = Integer.MIN_VALUE;
    private int lastColumnZ = Integer.MIN_VALUE;
    private double[][] current;
    private BorderColumnCache borderCache;
    public long columnsFilled;

    private final Map<DensityFunction, Integer> cellIndex = new IdentityHashMap<>();
    private final CellProgram[] cells;
    /** What another mod puts over the final density, or null. Its cell program is {@link #overlayIndex}. */
    @Nullable private FinalDensityOverlay overlay;
    private int overlayIndex = -1;
    /** One scratch per cell program. A program keeps its column caches in its scratch from one cell to the next. */
    private final double[][] cellScratch;
    private final double[] corners;
    private final BeardCuller culler;
    /** The beardifier must be asked for every cell (it is not known to give exactly 0 away from vanilla pieces). */
    private final boolean beardEverywhere;
    public long cellsFilled;
    public long cellsWithBeard;

    /** Per cell program: bounds of its value over a cell from the corners, or null ({@link CellBounds}). */
    private final CellBounds[] bounds;
    private final boolean blenderEmpty;
    /** While the noise fill classifies cells: the final density cell cache's values, and the aquifer's whole-cell air test. */
    private double[] classifyValues;
    private CellSkipper skipper;
    /** The classified cell whose values were left unfilled, for {@link #fillCurrentCell}. */
    private CellProgram pendingProgram;
    private int pendingIndex;
    private double[] pendingValues;
    private int pendingX0;
    private int pendingY0;
    private int pendingZ0;
    public long cellsSky;
    public long cellsSolid;
    /**
     * The roots the column program leaves out, by the gate that decides where they are read ({@link SparseCorners}), and the program
     * of each gate's roots with its scratch and its output rows (one per root of the gate).
     */
    private SparseCorners.Gate[] gates = new SparseCorners.Gate[0];
    private ColumnProgram[] gatePrograms;
    private double[][] gateScratch;
    private double[][][] gateOut;
    /** Corners per column. */
    private final int stride;
    /** Whether the columns are values of the position alone, so that they may be computed in another order and in parts. */
    private boolean pureColumns;
    /** Gated roots computed only where a gate can open. Not final so the exactness test can compare both ways. */
    public static boolean SPARSE = !"false".equals(System.getProperty("generatoraccelerator2.dfc.sparseCorners"));
    public static final LongAdder SPARSE_PLANS = new LongAdder();
    public static final LongAdder SPARSE_COMPUTED = new LongAdder();
    public static final LongAdder SPARSE_LEFT_OUT = new LongAdder();

    /** Per cell program: its shorter program for cells where one operand wins ({@code CellVariants}), or null, and that program's scratch. */
    private CellProgram[] variants;
    private double[][] variantScratch;
    private double[] pendingScratch;
    /** Cells filled by a shorter program. Not final so the exactness test can compare both ways. */
    public static boolean CELL_VARIANTS = !"false".equals(System.getProperty("generatoraccelerator2.dfc.cellVariants"));
    public static final LongAdder CELLS_SHORTER = new LongAdder();

    /**
     * Sky corners ({@link SkyBounds}): the bounds over this chunk's corner columns, or null. With a plan ({@link #planSky}),
     * the first fill of a column computes its corners up to the highest one a cell that is not all air by the bounds touches.
     * The corners above are filled only if such a cell turns out to need them after all ({@link #completeCell}).
     */
    @Nullable private SkyBounds.Column sky;
    /** Corner columns per side while a plan is on, else 0. */
    private int skySide;
    private int skyMinX;
    private int skyMinZ;
    /** Per corner column ({@code x index * skySide + z index}): the highest corner index the first fill computes. */
    private int[] skyNeed;
    /** Per corner column: corners {@code [0, have)} are in this chunk's slices. */
    private int[] skyHave;
    /** Per cell column ({@code x index * cells + z index}): the lowest cell all air by the bounds, with all above. */
    private int[] skyFrom;
    /** The column program's output for part of a column. */
    private double[][] partOut;
    public static final LongAdder SKY_PLANS = new LongAdder();
    public static final LongAdder SKY_CORNERS_SKIPPED = new LongAdder();
    public static final LongAdder SKY_CORNERS_COMPLETED = new LongAdder();
    /** Tests: every N-th planned cell is filled block by block, with its corners filled later, as when the aquifer keeps fluid there. */
    public static int COMPLETE_EVERY;
    private int completeSeen;

    private ChunkBinding(NoiseChunk chunk, ColumnProgram column, int columnRoots, int columnScratch, CellProgram[] cells, int[] cellScratch, CellBounds[] bounds,
                         BeardCuller culler, boolean beardEverywhere) {
        this.chunk = chunk;
        this.acc = (NoiseChunkAccessor) chunk;
        this.column = column;
        this.cellCountY = acc.ga2$cellCountY();
        this.cellNoiseMinY = acc.ga2$cellNoiseMinY();
        this.cellHeight = acc.ga2$cellHeight();
        this.cellWidth = acc.ga2$cellWidth();
        this.stride = this.cellCountY + 1;
        this.interpolatorByRoot = new NoiseChunk.NoiseInterpolator[columnRoots];
        this.columnScratch = new double[Math.max(1, columnScratch)];
        this.out = new double[columnRoots][cellCountY + 1];
        this.cells = cells;
        this.cellScratch = new double[cells.length][];
        for (int i = 0; i < cells.length; i++) {
            this.cellScratch[i] = new double[Math.max(1, cellScratch[i])];
        }
        this.corners = new double[Math.max(8, columnRoots * 8)];
        this.bounds = bounds;
        this.blenderEmpty = chunk.getBlender() == Blender.empty();
        this.culler = culler;
        this.beardEverywhere = beardEverywhere;
    }

    /**
     * Binds the RandomState's compiled programs to a freshly constructed NoiseChunk.
     *
     * @param baseRouter    the RandomState-level router
     * @param wrappedRouter the same router after {@code NoiseChunk.wrap} (memoised, so no new wrappers are created)
     */
    public static ChunkBinding bind(NoiseChunk chunk, ProgramSet set, NoiseRouter baseRouter, NoiseRouter wrappedRouter) {
        return bind(chunk, set, MarkerPairing.of(baseRouter, wrappedRouter));
    }

    /**
     * {@link #bind(NoiseChunk, ProgramSet, NoiseRouter, NoiseRouter)} with the chunk's router pairing already made
     * ({@link MarkerPairing#of}). The pairing gains the chunk's beardifier for the beardifier marker.
     */
    public static ChunkBinding bind(NoiseChunk chunk, ProgramSet set, MarkerPairing pairing) {
        NoiseChunkAccessor acc = (NoiseChunkAccessor) chunk;
        // The chunk's final-density cache is add(finalDensity, BeardifierMarker) built by the NoiseChunk constructor,
        // outside the router, so the marker never appears in the router walk. Wire the marker to this chunk's beardifier.
        pairing.put(DensityFunctions.BeardifierMarker.INSTANCE, acc.ga2$beardifier());
        FlatGrid grid = FlatGrid.of(chunk);

        ColumnTemplate columnTemplate = DfcConfig.columnPrograms() ? set.column() : null;
        ColumnProgram column = null;
        int columnRoots = 0;
        if (columnTemplate != null) {
            column = columnTemplate.instantiate(resolve(pairing, columnTemplate.externTemplates), grid);
            columnRoots = columnTemplate.rootCount();
        }
        // Even without a column program the cell programs need the interpolator order of the router's markers.
        List<Node.Marker> rootMarkers = set.column() != null ? set.column().rootMarkers : List.of();
        columnRoots = Math.max(columnRoots, rootMarkers.size());

        List<CellTemplate> cellTemplates = DfcConfig.cellPrograms() ? set.cells() : List.of();
        CellProgram[] cells = new CellProgram[cellTemplates.size()];
        int[] cellScratch = new int[cells.length];
        CellBounds[] bounds = new CellBounds[cells.length];
        for (int i = 0; i < cells.length; i++) {
            cells[i] = cellTemplates.get(i).instantiate(resolve(pairing, cellTemplates.get(i).externTemplates), grid);
            cellScratch[i] = cellTemplates.get(i).scratchSize();
            // the template's bounds object carries classification state. One per binding, as this binding is single-threaded
            bounds[i] = cellTemplates.get(i).bounds == null ? null : cellTemplates.get(i).bounds.fresh();
        }

        DensityFunction beardifier = acc.ga2$beardifier();
        // Cells may skip the beardifier only where it gives exactly 0: vanilla's marker everywhere, vanilla's compute away from
        // every piece. Another mod may change compute (YUNG's API adds its own pieces at the end of compute), and another kind
        // of beardifier is unknown. In those cases every cell asks the beardifier.
        BeardCuller culler = beardifier instanceof Beardifier b && b.getClass() == Beardifier.class && BeardCuller.mayCull(b) ? BeardCuller.of(b) : null;
        boolean beardEverywhere = culler == null && beardifier != DensityFunctions.BeardifierMarker.INSTANCE;

        ChunkBinding binding = new ChunkBinding(chunk, column, columnRoots, columnTemplate == null ? 0 : columnTemplate.scratchSize(), cells, cellScratch, bounds,
            culler, beardEverywhere);
        if (columnTemplate != null && !columnTemplate.gates.isEmpty()) {
            int n = columnTemplate.gates.size();
            binding.gates = new SparseCorners.Gate[n];
            binding.gatePrograms = new ColumnProgram[n];
            binding.gateScratch = new double[n][];
            binding.gateOut = new double[n][][];
            for (int g = 0; g < n; g++) {
                ColumnTemplate.Gated gated = columnTemplate.gates.get(g);
                binding.gates[g] = gated.gate();
                binding.gatePrograms[g] = gated.program().instantiate(resolve(pairing, gated.program().externTemplates), grid);
                binding.gateScratch[g] = new double[Math.max(1, gated.program().scratchSize())];
                binding.gateOut[g] = new double[gated.gate().roots().length][binding.stride];
            }
        }
        binding.gatedRoot = new boolean[columnRoots];
        for (SparseCorners.Gate gate : binding.gates) {
            for (int r : gate.roots()) {
                binding.gatedRoot[r] = true;
            }
        }
        binding.pureColumns = columnTemplate != null && chunk.getBlender() == Blender.empty() && columnTemplate.statefulMarkers.isEmpty() && !columnTemplate.readsBeardifier;
        binding.variants = new CellProgram[cells.length];
        binding.variantScratch = new double[cells.length][];
        for (int i = 0; i < cells.length; i++) {
            CellTemplate variant = CELL_VARIANTS ? cellTemplates.get(i).variant : null;
            if (variant != null && bounds[i] != null) {
                binding.variants[i] = variant.instantiate(resolve(pairing, variant.externTemplates), grid);
                binding.variantScratch[i] = new double[Math.max(1, variant.scratchSize())];
            }
        }
        // Column values are position-pure only without old-chunk blending, without order-sensitive markers and without the chunk's
        // structures inside them. A neighbour may see other pieces at the shared border, and vanilla keeps each chunk's own values.
        // A chunk filled to measure the terrain noise's cut computes its columns with a noise that may not stay (TerrainDetail).
        // A chunk whose flat-cache grid changes a value keeps its columns too (GridTests).
        if (columnTemplate != null && DfcConfig.borderColumnCache() && chunk.getBlender() == Blender.empty()
            && columnTemplate.statefulMarkers.isEmpty() && !columnTemplate.readsBeardifier && set.borderCache() != null && !TerrainDetail.measuringHere()
            && !set.columnSharing().own(grid, binding.cornerY(0), binding.cellCountY * binding.cellHeight)) {
            binding.borderCache = set.borderCache();
        }
        for (int r = 0; r < rootMarkers.size(); r++) {
            DensityFunction wrapper = pairing.lookup(rootMarkers.get(r).vanilla());
            if (wrapper instanceof NoiseChunk.NoiseInterpolator interpolator) {
                binding.rootIndex.put(interpolator, r);
                binding.interpolatorByRoot[r] = interpolator;
            }
        }
        List<NoiseChunk.NoiseInterpolator> chunkInterpolators = acc.ga2$interpolators();
        boolean complete = binding.rootIndex.size() == chunkInterpolators.size() && binding.rootIndex.keySet().containsAll(chunkInterpolators);
        if (!complete) {
            if (DIAG_LOGS.getAndIncrement() < 3) {
                StringBuilder sb = new StringBuilder();
                sb.append("column binding incomplete: chunk has ").append(chunkInterpolators.size())
                    .append(" interpolators, ").append(binding.rootIndex.size()).append(" paired of ").append(rootMarkers.size())
                    .append(" markers; blender empty=").append(chunk.getBlender() == Blender.empty())
                    .append("; walk divergences=").append(pairing.divergences());
                for (int r = 0; r < rootMarkers.size(); r++) {
                    DensityFunction w = pairing.lookup(rootMarkers.get(r).vanilla());
                    sb.append("\n  marker ").append(r).append(" -> ").append(w == null ? "null" : Names.mojangSimpleName(w.getClass()))
                        .append(w instanceof NoiseChunk.NoiseInterpolator ni && chunkInterpolators.contains(ni) ? " (in chunk list)" : " (NOT in chunk list)");
                }
                int idx = 0;
                for (NoiseChunk.NoiseInterpolator ni : chunkInterpolators) {
                    sb.append("\n  chunk interpolator ").append(idx++).append(" wrapped=").append(Names.mojangSimpleName(ni.wrapped().getClass()))
                        .append(binding.rootIndex.containsKey(ni) ? " paired" : " UNPAIRED");
                }
                Compiler.LOGGER.warn(sb.toString());
            }
        }
        // Cell caches: datapack cache_all_in_cell markers resolve through the pairing. The chunk's own
        // final-density cache is the one wrapper no marker maps to.
        List<DensityFunction> cellCaches = acc.ga2$cellCaches();
        Map<DensityFunction, Boolean> claimed = new IdentityHashMap<>();
        for (int i = 0; i < cellTemplates.size(); i++) {
            Node.Marker m = cellTemplates.get(i).marker;
            if (m != null) {
                DensityFunction wrapper = pairing.lookup(m.vanilla());
                if (wrapper instanceof DensityFunctions.MarkerOrMarked mm) {
                    binding.cellIndex.put(mm.wrapped(), i);
                    claimed.put(wrapper, Boolean.TRUE);
                }
            }
        }
        // another mod may build that cache from another final density. The cache then fills the vanilla way
        boolean finalDensityOwn = FINAL_DENSITY.allowed();
        for (int i = 0; i < cellTemplates.size(); i++) {
            if (cellTemplates.get(i).marker == null && finalDensityOwn) {
                for (DensityFunction cache : cellCaches) {
                    if (!claimed.containsKey(cache) && cache instanceof DensityFunctions.MarkerOrMarked mm) {
                        if (FinalDensityOverlay.used()) {
                            FinalDensityOverlay found = FinalDensityOverlay.of(mm.wrapped(), beardifier);
                            if (found == null) {
                                continue; // not the final density's, or its function is unknown. The cache fills the vanilla way
                            }
                            binding.overlay = found;
                            binding.overlayIndex = i;
                        }
                        binding.cellIndex.put(mm.wrapped(), i);
                        claimed.put(cache, Boolean.TRUE);
                        break;
                    }
                }
            }
        }
        if (finalDensityOwn && FinalDensityOverlay.used() && binding.overlay == null && DIAG_LOGS.getAndIncrement() < 3) {
            StringBuilder sb = new StringBuilder("no chunk final density known among the cell caches -> vanilla cells:");
            for (DensityFunction cache : cellCaches) {
                sb.append(' ').append(FinalDensityOverlay.describe(cache));
            }
            Compiler.LOGGER.warn(sb.toString());
        }
        if (!complete) {
            // the cell programs read every root's corners, and an unpaired root has none. So the cell caches fill the vanilla
            // way, from the chunk's own interpolators. The paired roots' columns stay compiled
            binding.cellIndex.clear();
        }
        // Sky corners need the final density to be the one cell program, classified without the beardifier everywhere, and
        // columns that are computed in parts with the same values (no blending: the set has no sky bounds otherwise)
        SkyBounds skyTemplate = set.sky();
        if (skyTemplate != null && SkyBounds.ENABLED && column != null && complete
            && binding.blenderEmpty && !beardEverywhere && cells.length == 1 && cellTemplates.get(0).marker == null && finalDensityOwn && !FinalDensityOverlay.used() && VERIFY_CELLS == 0) {
            binding.sky = skyTemplate.forChunk(resolve(pairing, skyTemplate.externTemplates()), grid);
        }
        return binding;
    }

    /** Corner index {@code j}'s block y. */
    private int cornerY(int j) {
        return (j + cellNoiseMinY) * cellHeight;
    }

    /**
     * Plans the sky corners of the chunk at block {@code minX, minZ} before its first slice is filled. Called by the noise fill
     * while it classifies cells ({@link #classifyCells}), with the aquifer's {@code CellAir.skyPicker}. A cell counts as all air
     * from the plan when the bounds of the final density over it, from the bounds of the roots over its four columns, are at most
     * 0, no structure piece reaches it, and the picker gives air and no lava there. Those are the tests the fill's classification
     * makes, in the same terms, except the aquifer's own: the fill still asks it at the cell, in its order.
     */
    public void planSky(int minX, int minZ, @Nullable Aquifer.FluidPicker picker) {
        this.skySide = 0;
        if (sky == null || picker == null || classifyValues == null || cellWidth <= 0 || 16 % cellWidth != 0) {
            return;
        }
        int cells = 16 / cellWidth;
        int side = cells + 1;
        int[] cellFrom = skyCells(minX, minZ, picker, cells);
        if (cellFrom == null) {
            return;
        }
        int[] need = new int[side * side];
        for (int i = 0; i < side; i++) {
            for (int k = 0; k < side; k++) {
                // a cell below its column's sky reads corners up to its own top: the lowest sky cell's bottom corner
                int n = 0;
                for (int a = Math.max(0, i - 1); a <= Math.min(cells - 1, i); a++) {
                    for (int b = Math.max(0, k - 1); b <= Math.min(cells - 1, k); b++) {
                        n = Math.max(n, cellFrom[a * cells + b]);
                    }
                }
                need[i * side + k] = Math.min(n, cellCountY);
            }
        }
        this.skyFrom = cellFrom;
        this.skyNeed = need;
        this.skyHave = new int[side * side];
        this.skyMinX = minX;
        this.skyMinZ = minZ;
        this.skySide = side;
        SKY_PLANS.increment();
    }

    /**
     * Per cell column of the square of {@code cells} a side from block {@code minX, minZ} ({@code x index * cells + z index}): the lowest
     * cell from which the bounds make every cell up to the top all air, {@link #cellCountY} for none. Null when no column has one.
     */
    @Nullable
    private int[] skyCells(int minX, int minZ, Aquifer.FluidPicker picker, int cells) {
        int side = cells + 1;
        // the picker's fluids depend on y alone. A cell below its air line, or with its lava, is never all air
        int pickFrom = cellCountY;
        for (int cy = cellCountY - 1; cy >= 0; cy--) {
            int y0 = cornerY(cy);
            if (!CellAir.noLava(picker, minX, y0, minZ, cellWidth, cellHeight)
                || !CellAir.allAir(picker, minX, y0, minZ, cellWidth, cellHeight)) {
                break;
            }
            pickFrom = cy;
        }
        if (pickFrom >= cellCountY) {
            return null;
        }
        int roots = interpolatorByRoot.length;
        int[] from = new int[side * side];
        double[][] lo = new double[side * side][roots];
        double[][] hi = new double[side * side][roots];
        int guess = pickFrom;
        for (int i = 0; i < side; i++) {
            for (int k = 0; k < side; k++) {
                int c = i * side + k;
                int x = minX + i * cellWidth;
                int z = minZ + k * cellWidth;
                sky.column(x, cornerY(0), z);
                from[c] = lowestSky(x, z, guess, pickFrom, lo[c], hi[c]);
                if (from[c] < cellCountY) {
                    guess = from[c];
                }
            }
        }
        int[] cellFrom = new int[cells * cells];
        double[] unionLo = new double[roots];
        double[] unionHi = new double[roots];
        int top = cornerY(cellCountY) - 1;
        boolean any = false;
        for (int a = 0; a < cells; a++) {
            for (int b = 0; b < cells; b++) {
                int c00 = a * side + b, c10 = (a + 1) * side + b, c01 = a * side + b + 1, c11 = (a + 1) * side + b + 1;
                int j0 = Math.max(Math.max(from[c00], from[c10]), Math.max(from[c01], from[c11]));
                int x0 = minX + a * cellWidth;
                int z0 = minZ + b * cellWidth;
                if (j0 < cellCountY) {
                    // each column's bounds hold from its own lowest sky corner up, so from j0 up too
                    for (int r = 0; r < roots; r++) {
                        unionLo[r] = Math.min(Math.min(lo[c00][r], lo[c10][r]), Math.min(lo[c01][r], lo[c11][r]));
                        unionHi[r] = Math.max(Math.max(hi[c00][r], hi[c10][r]), Math.max(hi[c01][r], hi[c11][r]));
                    }
                    if (!sky.sky(unionLo, unionHi, x0, cornerY(j0), z0, cellWidth, top)) {
                        j0 = cellCountY;
                    }
                }
                if (culler != null) {
                    for (int cy = cellCountY - 1; cy >= j0; cy--) {
                        int y0 = cornerY(cy);
                        if (culler.intersects(x0, y0, z0, x0 + cellWidth - 1, y0 + cellHeight - 1, z0 + cellWidth - 1)) {
                            j0 = cy + 1;
                            break;
                        }
                    }
                }
                cellFrom[a * cells + b] = j0;
                any |= j0 < cellCountY;
            }
        }
        return any ? cellFrom : null;
    }

    // ---- one cell column for a structure's height probe (structure.HeightWalk) -------------------------------------------------

    /** {@link #planProbe}: the columns cannot be computed in parts. */
    public static final int NO_PROBE = -1;
    /** While a probe walks down this NoiseChunk: its slices stay unfilled, except for the corner rows {@link #probeRows} computed. */
    private boolean probing;
    /** The lowest corner row computed so far. The rows from there up to the walk's first are in the slices. */
    private int probeLow;
    /** How many rows below the cell in work the next part computes with it. */
    private int probeAhead;

    /**
     * Prepares a height probe in a NoiseChunk of one cell a side at block {@code minX, minZ}, before its first slice is filled. Returns
     * the lowest cell from which the bounds prove that no block is solid, {@link #cellCountY} for none (also without a picker), or
     * {@link #NO_PROBE}. The bounds are those of {@link #planSky}, with the aquifer's {@code CellAir.skyPicker}.
     */
    public int planProbe(int minX, int minZ, @Nullable Aquifer.FluidPicker picker) {
        // sky bounds exist only when every interpolator is a root of the column program
        if (sky == null || !pureColumns || culler != null) {
            return NO_PROBE;
        }
        this.probing = true;
        this.probeLow = Integer.MAX_VALUE;
        this.probeAhead = 1;
        int[] from = picker == null ? null : skyCells(minX, minZ, picker, 1);
        return from == null ? cellCountY : from[0];
    }

    /**
     * Computes the corners of cell {@code cy} that are not there yet, before the cell is selected. The walk goes down. Without
     * {@code besideX} the probed column lies on the cell's first x plane. The corners of the other plane then count with the weight 0, so
     * they take the first plane's values. {@code besideZ} is the same for z.
     */
    public void probeRows(int minX, int minZ, int cy, boolean besideX, boolean besideZ) {
        if (cy >= probeLow) {
            return;
        }
        int to = Math.min(cy + 1, probeLow - 1);
        int from = Math.max(0, cy - probeAhead);
        // a column's fixed costs are paid per part. A walk that goes on takes more rows at once
        probeAhead = Math.min(8, probeAhead * 2);
        for (int di = 0; di <= (besideX ? 1 : 0); di++) {
            for (int dk = 0; dk <= (besideZ ? 1 : 0); dk++) {
                int cx = minX + di * cellWidth;
                int cz = minZ + dk * cellWidth;
                int startX = acc.ga2$cellStartBlockX();
                int startZ = acc.ga2$cellStartBlockZ();
                long before = ((Ga2NoiseChunk) chunk).ga2$enterColumn(cx, cz);
                try {
                    computePart(cx, cz, from, to);
                } finally {
                    ((Ga2NoiseChunk) chunk).ga2$leaveColumn(before, startX, startZ);
                }
                for (int r = 0; r < interpolatorByRoot.length; r++) {
                    if (interpolatorByRoot[r] != null) {
                        NoiseInterpolatorAccessor it = (NoiseInterpolatorAccessor) interpolatorByRoot[r];
                        probePut(it, di, dk, partOut[r], from, to);
                        if (!besideX) {
                            probePut(it, 1, dk, partOut[r], from, to);
                        }
                        if (!besideZ) {
                            probePut(it, di, 1, partOut[r], from, to);
                            if (!besideX) {
                                probePut(it, 1, 1, partOut[r], from, to);
                            }
                        }
                    }
                }
            }
        }
        PROBE_CORNERS.add((to - from + 1) * (besideX ? 2 : 1) * (besideZ ? 2 : 1));
        probeLow = from;
    }

    private static void probePut(NoiseInterpolatorAccessor it, int di, int dk, double[] part, int from, int to) {
        System.arraycopy(part, 0, (di == 0 ? it.ga2$slice0() : it.ga2$slice1())[dk], from, to - from + 1);
    }

    /** Corners height probes computed. */
    public static final LongAdder PROBE_CORNERS = new LongAdder();

    /**
     * The lowest cell index from which the column's own bounds make every cell up to the top all air, at least {@code min}, or
     * {@link #cellCountY} for none. The roots' bounds at that cell go into {@code lo} and {@code hi}. Taller stretches have wider
     * bounds, so the answer is searched outward from {@code guess} (the neighbouring column's), then halved.
     */
    private int lowestSky(int x, int z, int guess, int min, double[] lo, double[] hi) {
        int top = cellCountY - 1;
        int g = Math.max(min, Math.min(top, guess));
        int low;
        int high;
        if (skyAt(x, z, g)) {
            high = g;
            low = min;
            int step = 1;
            while (high - step >= min) {
                int t = high - step;
                if (skyAt(x, z, t)) {
                    high = t;
                    step <<= 1;
                } else {
                    low = t + 1;
                    break;
                }
            }
        } else {
            low = g + 1;
            high = cellCountY;
            int step = 1;
            while (low + step - 1 <= top) {
                int t = low + step - 1;
                if (skyAt(x, z, t)) {
                    high = t;
                    break;
                }
                low = t + 1;
                step <<= 1;
            }
        }
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (skyAt(x, z, mid)) {
                high = mid;
            } else {
                low = mid + 1;
            }
        }
        if (low < cellCountY) {
            sky.roots(cornerY(low), cornerY(cellCountY), lo, hi);
        }
        return low;
    }

    /** Whether the column's own bounds over its corners from cell {@code cy} up make every cell from {@code cy} up all air. */
    private boolean skyAt(int x, int z, int cy) {
        double[] lo = skyLo;
        double[] hi = skyHi;
        if (lo == null) {
            lo = skyLo = new double[interpolatorByRoot.length];
            hi = skyHi = new double[interpolatorByRoot.length];
        }
        sky.roots(cornerY(cy), cornerY(cellCountY), lo, hi);
        return sky.sky(lo, hi, x, cornerY(cy), z, cellWidth, cornerY(cellCountY) - 1);
    }

    private double[] skyLo;
    private double[] skyHi;

    /** Corners {@code [from, to]} of the column at block {@code x, z} into {@link #partOut}, root after root from index 0. */
    private void computePart(int x, int z, int from, int to) {
        double[][] part = partOut;
        if (part == null) {
            part = partOut = new double[out.length][cellCountY + 1];
        }
        // the program computes the corners at (index + cellNoiseMinY) * cellHeight, so a shifted minimum computes a later part
        column.fillColumn(chunk, columnScratch, part, x, z, cellNoiseMinY + from, cellHeight, to - from);
        fillGates(x, z, from, to, part, 0);
    }

    /** The gates' roots at corners {@code [from, to]} of the column at block {@code x, z}, into {@code rows[root]} from index {@code at}. */
    private void fillGates(int x, int z, int from, int to, double[][] rows, int at) {
        for (int g = 0; g < gates.length; g++) {
            double[][] o = gateOut[g];
            gatePrograms[g].fillColumn(chunk, gateScratch[g], o, x, z, cellNoiseMinY + from, cellHeight, to - from);
            int[] roots = gates[g].roots();
            for (int k = 0; k < roots.length; k++) {
                System.arraycopy(o[k], 0, rows[roots[k]], at, to - from + 1);
            }
        }
    }

    /** The highest corner index the plan computes for the column at block {@code x, z}, or {@link #cellCountY} for all. */
    private int plannedNeed(int x, int z) {
        if (skySide == 0) {
            return cellCountY;
        }
        int dx = x - skyMinX;
        int dz = z - skyMinZ;
        int i = dx / cellWidth;
        int k = dz / cellWidth;
        if (dx < 0 || dz < 0 || dx != i * cellWidth || dz != k * cellWidth || i >= skySide || k >= skySide) {
            return cellCountY;
        }
        return skyNeed[i * skySide + k];
    }

    private void setHave(int x, int z, int have) {
        if (skySide != 0) {
            int dx = x - skyMinX;
            int dz = z - skyMinZ;
            int i = dx / cellWidth;
            int k = dz / cellWidth;
            if (dx >= 0 && dz >= 0 && dx == i * cellWidth && dz == k * cellWidth && i < skySide && k < skySide) {
                skyHave[i * skySide + k] = have;
            }
        }
    }

    // ---- gated roots at the corners that can be read (SparseCorners) ------------------------------------------------------------

    /** The vein rule is GA2's transcription of vanilla's: the ridges are read where the toggle passes its threshold. */
    public static final int VEINS_BY_TOGGLE = 0;
    /** No vein rule runs. Nothing reads the ridges. */
    public static final int VEINS_NEVER = 1;
    /** Another rule reads the ridges. They are computed at every corner. */
    public static final int VEINS_ALWAYS = 2;

    /** One corner column of a slice while a sparse plan is on. */
    private static final class Col {
        /** Every root's corners, root after root, then a snapshot's trailer. A neighbour's snapshot, or this column's own array. */
        double[] data;
        /** Whether {@link #data} is a neighbour's snapshot, which is never written. */
        boolean shared;
        /** Whether something was computed for the column, so that a border column is published. */
        boolean dirty;
        /** Corners {@code [0, have)} of the dense roots are in {@link #data}. */
        int have;
        /** An array to reuse for a column no neighbour shares. */
        double[] own;
        long key;
        BorderColumnCache cache;
        /** Per gate: the corners of the gate's roots in {@link #data}, and the gate root's two bit planes. */
        long[] valid;
        long[] planeA;
        long[] planeB;
    }

    private boolean sparseOn;
    private int spMinX;
    private int spMinZ;
    private int spSide;
    private int spVeins;
    /** The two slices in work, by the slice index's parity, and the slice index each holds. */
    private Col[][] spCols;
    private final int[] spHolds = { Integer.MIN_VALUE, Integer.MIN_VALUE };
    /** The slice whose columns are complete. */
    private int spReady = Integer.MIN_VALUE;
    /** Per gate and cell column: the corners the cells between two slices need. For the last cell row done and the one in work. */
    private long[] spNeedPrev;
    private long[] spNeedCur;
    private int spPrevRow = Integer.MIN_VALUE;
    /** Per corner: the best vein edge term among the two cells at the corner, for copper and for iron. */
    private double[][] spVeinEdge;

    /**
     * Lets the noise fill compute the gated roots only where they can be read, for the chunk at block {@code minX, minZ}. Called
     * before the chunk's first slice, after {@link #planSky}. The slices are then computed whole and one ahead: a column's gated
     * corners depend on the gate roots of the columns around it.
     *
     * <p>A cell reads a gate's roots only when the gate can open at one of its blocks. The gate root is interpolated, so over a cell
     * it lies within its eight corners. For a range choice the gate can open when the corners reach the arm's side of the range. For
     * the vein rule it can open when some corner's toggle, with the best edge term of the cell's heights, reaches the threshold:
     * a block that passes has a corner whose toggle is at least as far from zero on the same side, and floating point sums are
     * monotone. A gated root is computed at the eight corners of every such cell, so every block that reads it interpolates
     * computed corners. Other corners hold NaN.
     */
    public void planSparse(int minX, int minZ, int veins) {
        this.sparseOn = false;
        if (!SPARSE || gates.length == 0 || !pureColumns || stride > 52 || cellWidth <= 0 || 16 % cellWidth != 0 || cellIndex.isEmpty() || column == null) {
            return;
        }
        int side = 16 / cellWidth + 1;
        if (spCols == null || spSide != side) {
            spCols = new Col[2][side];
            for (int p = 0; p < 2; p++) {
                for (int k = 0; k < side; k++) {
                    Col c = new Col();
                    c.valid = new long[gates.length];
                    c.planeA = new long[gates.length];
                    c.planeB = new long[gates.length];
                    spCols[p][k] = c;
                }
            }
            spNeedPrev = new long[gates.length * (side - 1)];
            spNeedCur = new long[gates.length * (side - 1)];
        }
        this.spMinX = minX;
        this.spMinZ = minZ;
        this.spSide = side;
        this.spVeins = veins;
        this.spHolds[0] = Integer.MIN_VALUE;
        this.spHolds[1] = Integer.MIN_VALUE;
        this.spReady = Integer.MIN_VALUE;
        this.spPrevRow = Integer.MIN_VALUE;
        if (spVeinEdge == null) {
            spVeinEdge = veinEdges();
        }
        this.sparseOn = true;
        SPARSE_PLANS.increment();
    }

    /** {@code (double) 0.4F}: vanilla's vein rule compares a double sum against its float threshold. */
    private static final double VEIN_THRESHOLD = 0.4F;

    /**
     * Per vein type and corner: the largest edge term ({@code clampedMap(distance to the type's nearer y end, 0, 20, -0.2, 0)}) among
     * the block heights of the two cells at the corner that lie in the type's range. Negative infinity for none.
     */
    private double[][] veinEdges() {
        // the rule takes copper for a positive toggle and iron otherwise
        OreVeinifier.VeinType[] types = { OreVeinifier.VeinType.COPPER, OreVeinifier.VeinType.IRON };
        double[][] best = new double[types.length][stride];
        for (int t = 0; t < types.length; t++) {
            for (int j = 0; j < stride; j++) {
                double b = Double.NEGATIVE_INFINITY;
                for (int y = cornerY(j - 1); y < cornerY(j + 1); y++) {
                    int up = types[t].maxY - y;
                    int down = y - types[t].minY;
                    if (up >= 0 && down >= 0) {
                        b = Math.max(b, Mth.clampedMap((double) Math.min(up, down), 0.0, 20.0, -0.2, 0.0));
                    }
                }
                best[t][j] = b;
            }
        }
        return best;
    }

    /** Serves the column at block {@code x, z} from the sparse plan. False when the column is not one of the planned chunk's. */
    private boolean sparseColumn(int x, int z) {
        int dx = x - spMinX;
        int dz = z - spMinZ;
        int s = dx / cellWidth;
        int k = dz / cellWidth;
        if (dx < 0 || dz < 0 || dx != s * cellWidth || dz != k * cellWidth || s >= spSide || k >= spSide) {
            return false;
        }
        if (spReady != s) {
            completeSlice(s);
            spReady = s;
        }
        Col c = spCols[s & 1][k];
        currentShared = c.data;
        current = null;
        return true;
    }

    /** Computes slice {@code s} whole: its dense roots, the next slice's dense roots, then its gated roots where they can be read. */
    private void completeSlice(int s) {
        int cells = spSide - 1;
        denseSlice(s);
        boolean next = s + 1 < spSide;
        if (next) {
            denseSlice(s + 1);
        }
        long[] prev = spPrevRow == s - 1 ? spNeedPrev : null;
        long[] cur = null;
        if (next) {
            // the cells between this slice and the next
            cur = spNeedCur;
            Col[] c0 = spCols[s & 1];
            Col[] c1 = spCols[(s + 1) & 1];
            for (int g = 0; g < gates.length; g++) {
                for (int b = 0; b < cells; b++) {
                    long a = c0[b].planeA[g] | c0[b + 1].planeA[g] | c1[b].planeA[g] | c1[b + 1].planeA[g];
                    long bb = c0[b].planeB[g] | c0[b + 1].planeB[g] | c1[b].planeB[g] | c1[b + 1].planeB[g];
                    // a cell has the corners at its own index and one above. Its gate can open when both planes have one of them
                    long open = (a | a >>> 1) & (bb | bb >>> 1);
                    cur[g * cells + b] = open | open << 1;
                }
            }
        }
        Col[] cols = spCols[s & 1];
        for (int k = 0; k < spSide; k++) {
            Col c = cols[k];
            int x = spMinX + s * cellWidth;
            int z = spMinZ + k * cellWidth;
            long held = below(c.have);
            for (int g = 0; g < gates.length; g++) {
                SparseCorners.Gate gate = gates[g];
                long need;
                if (gate.kind() == SparseCorners.VEIN && spVeins != VEINS_BY_TOGGLE) {
                    need = spVeins == VEINS_NEVER ? 0L : held;
                } else {
                    need = 0L;
                    for (int b = Math.max(0, k - 1); b <= Math.min(cells - 1, k); b++) {
                        if (prev != null) {
                            need |= prev[g * cells + b];
                        }
                        if (cur != null) {
                            need |= cur[g * cells + b];
                        }
                    }
                    need &= held;
                }
                int roots = gate.roots().length;
                long missing = need & ~c.valid[g];
                if (missing != 0L) {
                    if (c.shared) {
                        // a neighbour's snapshot is never written: this column gets its own copy
                        double[] own = ownArray(c);
                        System.arraycopy(c.data, 0, own, 0, countAt());
                        c.data = own;
                        c.shared = false;
                    }
                    ColumnProgram program = gatePrograms[g];
                    double[][] o = gateOut[g];
                    boolean first = true;
                    long m = missing;
                    while (m != 0L) {
                        int from = Long.numberOfTrailingZeros(m);
                        int length = Long.numberOfTrailingZeros(~(m >>> from));
                        if (first) {
                            program.fillColumn(chunk, gateScratch[g], o, x, z, cellNoiseMinY + from, cellHeight, length - 1);
                            first = false;
                        } else {
                            program.fillMore(chunk, gateScratch[g], o, x, z, cellNoiseMinY + from, cellHeight, length - 1);
                        }
                        for (int i = 0; i < roots; i++) {
                            System.arraycopy(o[i], 0, c.data, gate.roots()[i] * stride + from, length);
                        }
                        m &= ~(below(length) << from);
                    }
                    c.valid[g] |= missing;
                    c.dirty = true;
                    SPARSE_COMPUTED.add((long) Long.bitCount(missing) * roots);
                }
                SPARSE_LEFT_OUT.add((long) (c.have - Long.bitCount(c.valid[g] & held)) * roots);
            }
            if (c.cache != null && c.dirty && !c.shared) {
                // the column as it is now, for the neighbours. Its array is not written again
                int countAt = countAt();
                c.data[countAt] = c.have;
                for (int g = 0; g < gates.length; g++) {
                    c.data[countAt + 1 + g] = (double) c.valid[g];
                }
                c.cache.put(c.key, c.data);
            }
        }
        if (next) {
            spNeedCur = spNeedPrev;
            spNeedPrev = cur;
            spPrevRow = s;
        }
    }

    /** An array for a column's own values: a new one for a border column, which is published, else the column's reused one. */
    private double[] ownArray(Col c) {
        int length = countAt() + 1 + gates.length + BorderColumnCache.KEY;
        if (c.cache != null) {
            return new double[length];
        }
        if (c.own == null) {
            c.own = new double[length];
        }
        return c.own;
    }

    /** The dense roots of every column of slice {@code s}, from a neighbour's snapshot or computed, and the gate roots' bit planes. */
    private void denseSlice(int s) {
        if (spHolds[s & 1] == s) {
            return;
        }
        spHolds[s & 1] = s;
        int countAt = countAt();
        Ga2NoiseChunk duck = (Ga2NoiseChunk) chunk;
        int startX = acc.ga2$cellStartBlockX();
        int startZ = acc.ga2$cellStartBlockZ();
        for (int k = 0; k < spSide; k++) {
            Col c = spCols[s & 1][k];
            int x = spMinX + s * cellWidth;
            int z = spMinZ + k * cellWidth;
            int need = plannedNeed(x, z);
            c.cache = BorderColumnCache.border(x, z) ? borderCache : null;
            c.key = c.cache == null ? 0L : BorderColumnCache.key(Math.floorDiv(x, cellWidth), Math.floorDiv(z, cellWidth), cellNoiseMinY, cellCountY);
            c.dirty = false;
            double[] cached = c.cache == null ? null : c.cache.get(c.key);
            int cachedCount = cached == null ? 0 : (int) cached[countAt];
            if (cached != null && cachedCount > need) {
                c.data = cached;
                c.shared = true;
                c.have = cachedCount;
                for (int g = 0; g < gates.length; g++) {
                    c.valid[g] = validOf(cached, g);
                }
            } else {
                double[] own = ownArray(c);
                int have = 0;
                if (cached != null) {
                    // a neighbour computed the lower part of the column
                    have = cachedCount;
                    System.arraycopy(cached, 0, own, 0, countAt);
                    for (int g = 0; g < gates.length; g++) {
                        c.valid[g] = validOf(cached, g);
                    }
                } else {
                    for (int g = 0; g < gates.length; g++) {
                        c.valid[g] = 0L;
                        // a gated corner that is not computed reads as NaN
                        for (int r : gates[g].roots()) {
                            Arrays.fill(own, r * stride, (r + 1) * stride, Double.NaN);
                        }
                    }
                }
                if (have <= need) {
                    // a wrapper the column program asks (a flat cache) reads the chunk's position
                    long before = duck.ga2$enterColumn(x, z);
                    try {
                        double[][] part = partOut;
                        if (part == null) {
                            part = partOut = new double[out.length][stride];
                        }
                        column.fillColumn(chunk, columnScratch, part, x, z, cellNoiseMinY + have, cellHeight, need - have);
                    } finally {
                        duck.ga2$leaveColumn(before, startX, startZ);
                    }
                    for (int r = 0; r < out.length; r++) {
                        if (!gatedRoot[r]) {
                            System.arraycopy(partOut[r], 0, own, r * stride + have, need - have + 1);
                        }
                    }
                    if (have == 0) {
                        SKY_CORNERS_SKIPPED.add(cellCountY - need);
                    }
                }
                int top = Math.max(need, have - 1);
                for (int r = 0; r < out.length; r++) {
                    if (!gatedRoot[r]) {
                        Arrays.fill(own, r * stride + top + 1, (r + 1) * stride, Double.NaN);
                    }
                }
                c.data = own;
                c.shared = false;
                c.have = top + 1;
                c.dirty = true;
            }
            setHave(x, z, c.have);
            // the gate roots' planes over the corners the column holds
            for (int g = 0; g < gates.length; g++) {
                SparseCorners.Gate gate = gates[g];
                int base = gate.gateRoot() * stride;
                long a = 0L;
                long b = -1L;
                if (gate.kind() == SparseCorners.VEIN) {
                    if (spVeins == VEINS_BY_TOGGLE) {
                        double[] copper = spVeinEdge[0];
                        double[] iron = spVeinEdge[1];
                        for (int j = 0; j < c.have; j++) {
                            double v = c.data[base + j];
                            if (v + copper[j] >= VEIN_THRESHOLD || -v + iron[j] >= VEIN_THRESHOLD) {
                                a |= 1L << j;
                            }
                        }
                    }
                } else if (gate.kind() == SparseCorners.OUT_OF_RANGE) {
                    for (int j = 0; j < c.have; j++) {
                        double v = c.data[base + j];
                        if (v < gate.min() || v >= gate.max()) {
                            a |= 1L << j;
                        }
                    }
                } else {
                    b = 0L;
                    for (int j = 0; j < c.have; j++) {
                        double v = c.data[base + j];
                        if (v >= gate.min()) {
                            a |= 1L << j;
                        }
                        if (v < gate.max()) {
                            b |= 1L << j;
                        }
                    }
                }
                c.planeA[g] = a;
                c.planeB[g] = b;
            }
        }
    }

    /** Per column root: whether a gate's program computes it. */
    private boolean[] gatedRoot = new boolean[0];

    private static DensityFunction[] resolve(MarkerPairing pairing, DensityFunction[] templates) {
        DensityFunction[] externs = new DensityFunction[templates.length];
        for (int i = 0; i < externs.length; i++) {
            externs[i] = pairing.resolve(templates[i]);
        }
        return externs;
    }

    public boolean handles(NoiseChunk.NoiseInterpolator interpolator) {
        return column != null && rootIndex.containsKey(interpolator);
    }

    public boolean handlesCell(DensityFunction filler) {
        return cellIndex.containsKey(filler);
    }

    /** A column another chunk computed ({@link BorderColumnCache}): every root's corners, root after root ({@code cellCountY + 1} each). */
    private double[] currentShared;

    /** Replacement for {@code NoiseInterpolator.fillArray(slice, sliceFillingContextProvider)} during {@code fillSlice}. */
    public void fillSliceColumn(NoiseChunk.NoiseInterpolator interpolator, double[] target) {
        if (probing) {
            // a height probe computes the corners its walk reaches (probeRows)
            ((Ga2NoiseChunk) chunk).ga2$advanceInterpolationCounter(stride);
            return;
        }
        int x = acc.ga2$cellStartBlockX();
        int z = acc.ga2$cellStartBlockZ();
        int stride = this.stride;
        if (x != lastColumnX || z != lastColumnZ) {
            if (!sparseOn || !sparseColumn(x, z)) {
                denseColumn(x, z);
            }
            lastColumnX = x;
            lastColumnZ = z;
            columnsFilled++;
        }
        int root = rootIndex.get(interpolator);
        double[] shared = currentShared;
        if (shared != null) {
            System.arraycopy(shared, root * stride, target, 0, stride);
        } else {
            System.arraycopy(current[root], 0, target, 0, stride);
        }
        // Vanilla bumps interpolationCounter once per corner for every interpolator it fills.
        ((Ga2NoiseChunk) chunk).ga2$advanceInterpolationCounter(stride);
    }

    /** Where a snapshot holds how many corners of each root it holds from the bottom. One value per gate follows, then the key. */
    private int countAt() {
        return out.length * stride;
    }

    /** A gate's value in a snapshot that holds every corner of the gate's roots below the snapshot's count. */
    private static final double EVERY_CORNER = -1.0;

    /** The corners of gate {@code g}'s roots a snapshot holds, as bits. */
    private long validOf(double[] snapshot, int g) {
        double v = snapshot[countAt() + 1 + g];
        return v < 0.0 ? below((int) snapshot[countAt()]) : (long) v;
    }

    /** Bits {@code [0, count)}. */
    private static long below(int count) {
        return count >= 64 ? -1L : (1L << count) - 1L;
    }

    /** Whether a snapshot holds every gate's roots at every corner below {@code count}. */
    private boolean gatesWhole(double[] snapshot, int count) {
        long bits = below(count);
        for (int g = 0; g < gates.length; g++) {
            if (snapshot[countAt() + 1 + g] >= 0.0 && (validOf(snapshot, g) & bits) != bits) {
                return false;
            }
        }
        return true;
    }

    /** The column at block {@code x, z} with every root at every corner the plan asks for, from a neighbour's snapshot or computed. */
    private void denseColumn(int x, int z) {
        int need = plannedNeed(x, z);
        int countAt = countAt();
        BorderColumnCache cache = BorderColumnCache.border(x, z) ? borderCache : null;
        long key = cache == null ? 0L : BorderColumnCache.key(Math.floorDiv(x, cellWidth), Math.floorDiv(z, cellWidth), cellNoiseMinY, cellCountY);
        double[] cached = cache == null ? null : cache.get(key);
        int cachedCount = cached == null ? 0 : (int) cached[countAt];
        if (cached != null && cachedCount > need && gatesWhole(cached, cachedCount)) {
            currentShared = cached;
            current = null;
            setHave(x, z, cachedCount);
            return;
        }
        int have = 0;
        if (cached != null) {
            // a neighbour computed the lower part of the column
            have = cachedCount;
            for (int r = 0; r < out.length; r++) {
                System.arraycopy(cached, r * stride, out[r], 0, stride);
            }
        }
        int top = Math.max(need, have - 1);
        fillCorners(x, z, have, need, top);
        if (cached != null && have > 0 && !gatesWhole(cached, have)) {
            // a neighbour left gated roots out below
            fillGates(x, z, 0, have - 1, out, 0);
        }
        current = out;
        currentShared = null;
        setHave(x, z, top + 1);
        if (cache != null) {
            // one array per column for the neighbours, with the key at its end. A row per root took one array per root
            double[] snapshot = new double[countAt + 1 + gates.length + BorderColumnCache.KEY];
            for (int r = 0; r < out.length; r++) {
                System.arraycopy(out[r], 0, snapshot, r * stride, stride);
            }
            snapshot[countAt] = top + 1;
            for (int g = 0; g < gates.length; g++) {
                snapshot[countAt + 1 + g] = EVERY_CORNER;
            }
            cache.put(key, snapshot);
        }
    }

    /** Corners {@code [from, to]} of the column at block {@code x, z} into {@link #out}, and no values above {@code top}. */
    private void fillCorners(int x, int z, int from, int to, int top) {
        if (from == 0) {
            column.fillColumn(chunk, columnScratch, out, x, z, cellNoiseMinY, cellHeight, to);
            fillGates(x, z, 0, to, out, 0);
        } else if (from <= to) {
            computePart(x, z, from, to);
            for (int r = 0; r < out.length; r++) {
                System.arraycopy(partOut[r], 0, out[r], from, to - from + 1);
            }
        }
        if (top < cellCountY) {
            for (int r = 0; r < out.length; r++) {
                Arrays.fill(out[r], top + 1, stride, Double.NaN);
            }
            if (from == 0) {
                SKY_CORNERS_SKIPPED.add(cellCountY - top);
            }
        }
    }

    /** Whether the plan made the cell starting at block {@code x0, y0, z0} all air by the bounds. */
    private boolean plannedSky(int x0, int y0, int z0) {
        int cells = skySide - 1;
        int dx = x0 - skyMinX;
        int dz = z0 - skyMinZ;
        int a = dx / cellWidth;
        int b = dz / cellWidth;
        if (dx < 0 || dz < 0 || a >= cells || b >= cells) {
            return false;
        }
        return Math.floorDiv(y0, cellHeight) - cellNoiseMinY >= skyFrom[a * cells + b];
    }

    /**
     * Fills the corners a planned cell needs after all, because the aquifer keeps fluid in it: the missing corners of its four
     * columns up to its top, into the interpolators' slices (the current x step's two). Corners are values of their position
     * alone, so computed now they are the values the first fill would have computed. Then the cell's corners are loaded again,
     * as {@code selectCellYZ} loads them.
     */
    private void completeCell(int x0, int y0, int z0) {
        int a = (x0 - skyMinX) / cellWidth;
        int b = (z0 - skyMinZ) / cellWidth;
        int cy = Math.floorDiv(y0, cellHeight) - cellNoiseMinY;
        int to = cy + 1;
        for (int di = 0; di <= 1; di++) {
            for (int dk = 0; dk <= 1; dk++) {
                int c = (a + di) * skySide + b + dk;
                int have = skyHave[c];
                if (have > to) {
                    continue;
                }
                // a wrapper the column program asks (a flat cache) reads the chunk's position, which is this cell's, not that column's
                int cx = skyMinX + (a + di) * cellWidth;
                int cz = skyMinZ + (b + dk) * cellWidth;
                int startX = acc.ga2$cellStartBlockX();
                int startZ = acc.ga2$cellStartBlockZ();
                long before = ((Ga2NoiseChunk) chunk).ga2$enterColumn(cx, cz);
                try {
                    computePart(cx, cz, have, to);
                } finally {
                    ((Ga2NoiseChunk) chunk).ga2$leaveColumn(before, startX, startZ);
                }
                for (int r = 0; r < interpolatorByRoot.length; r++) {
                    NoiseChunk.NoiseInterpolator it = interpolatorByRoot[r];
                    if (it != null) {
                        NoiseInterpolatorAccessor ia = (NoiseInterpolatorAccessor) it;
                        double[] row = (di == 0 ? ia.ga2$slice0() : ia.ga2$slice1())[b + dk];
                        System.arraycopy(partOut[r], 0, row, have, to - have + 1);
                    }
                }
                skyHave[c] = to + 1;
                SKY_CORNERS_COMPLETED.add(to - have + 1);
            }
        }
        for (NoiseChunk.NoiseInterpolator it : interpolatorByRoot) {
            if (it != null) {
                ((NoiseInterpolatorAccessor) it).ga2$selectCellYZ(cy, b);
            }
        }
        loadCorners();
    }

    /** The current cell's corners of every root, from the interpolators, into {@link #corners}. */
    private void loadCorners() {
        for (int r = 0; r < interpolatorByRoot.length; r++) {
            NoiseInterpolatorAccessor it = (NoiseInterpolatorAccessor) interpolatorByRoot[r];
            if (it == null) {
                continue;
            }
            int b = r * 8;
            corners[b] = it.ga2$noise000();
            corners[b + 1] = it.ga2$noise100();
            corners[b + 2] = it.ga2$noise010();
            corners[b + 3] = it.ga2$noise110();
            corners[b + 4] = it.ga2$noise001();
            corners[b + 5] = it.ga2$noise101();
            corners[b + 6] = it.ga2$noise011();
            corners[b + 7] = it.ga2$noise111();
        }
    }

    /** Replacement for {@code cache.noiseFiller.fillArray(cache.values, this)} during {@code selectCellYZ}. */
    public void fillCell(DensityFunction filler, double[] values) {
        int index = cellIndex.get(filler);
        CellProgram program = cells[index];
        loadCorners();
        int x0 = acc.ga2$cellStartBlockX();
        int y0 = acc.ga2$cellStartBlockY();
        int z0 = acc.ga2$cellStartBlockZ();
        boolean beard = beardEverywhere || culler != null && culler.intersects(x0, y0, z0, x0 + cellWidth - 1, y0 + cellHeight - 1, z0 + cellWidth - 1);
        if (beard) {
            cellsWithBeard++;
        }
        cellsFilled++;
        double[] scratch = cellScratch[index];
        boolean overlaid = index == overlayIndex;
        if (values == classifyValues && !beard && !overlaid) {
            // a planned cell's corners may not be computed. Its bounds from the roots' bounds already say all air, and the
            // corners lie within those bounds, so the classification from the corners would say all air too
            boolean planned = skySide != 0 && plannedSky(x0, y0, z0);
            CellBounds b = bounds[index];
            int cls = planned ? CellBounds.SKY : b == null ? CellBounds.MIXED : b.classify(corners, x0, y0, z0, cellWidth, cellHeight, blenderEmpty);
            if (!planned && b != null && variants[index] != null && b.firstOperandWins()) {
                // the bounds just proved that the shorter program computes this cell's values
                program = variants[index];
                scratch = variantScratch[index];
            }
            if (cls == CellBounds.SKY && (!skipper.cellAir(x0, y0, z0, cellWidth, cellHeight) || planned && COMPLETE_EVERY > 0 && ++completeSeen % COMPLETE_EVERY == 0)) {
                // The aquifer's pressure terms can still make blocks solid here, and they read the density. Where the fill can ask
                // the aquifer without it, the densities wait until a block's pressure terms need them.
                cls = deferDensity ? CellBounds.NONPOSITIVE : CellBounds.MIXED;
                if (planned) {
                    completeCell(x0, y0, z0);
                }
            }
            if (cls != CellBounds.MIXED) {
                if (cls == CellBounds.SKY) {
                    cellsSky++;
                } else if (cls == CellBounds.SOLID) {
                    cellsSolid++;
                }
                pendingProgram = program;
                pendingScratch = scratch;
                pendingIndex = index;
                pendingValues = values;
                pendingX0 = x0;
                pendingY0 = y0;
                pendingZ0 = z0;
                ((Ga2NoiseChunk) chunk).ga2$setCellClass(cls);
                return;
            }
        }
        if (program != cells[index]) {
            CELLS_SHORTER.increment();
        }
        program.fillCell(chunk, scratch, values, corners, x0, y0, z0, cellWidth, cellHeight, beard && !overlaid ? 1 : 0);
        if (overlaid) {
            overlay.apply(values, x0, y0, z0, cellWidth, cellHeight, beard);
        }
        if (VERIFY_CELLS > 0 && VERIFY_SEEN.incrementAndGet() % VERIFY_CELLS == 0) {
            verifyCell(filler, values, x0, y0, z0);
        }
    }

    /**
     * {@code -Dgeneratoraccelerator2.verify.cells=N}: every N-th cell a program fills is filled again by vanilla's own fill
     * (the cell cache's density function over the NoiseChunk, as {@code selectCellYZ} does) and compared bit for bit. A
     * development aid. The second fill moves the memo of a {@code cache_once} on vanilla's array path. That matters only
     * where something reads the memo later in the same cell.
     */
    private static final int VERIFY_CELLS = Integer.getInteger("generatoraccelerator2.verify.cells", 0);
    private static final AtomicLong VERIFY_SEEN = new AtomicLong();
    public static final AtomicLong CELLS_VERIFIED = new AtomicLong();
    public static final AtomicLong CELLS_DIFFERING = new AtomicLong();

    private void verifyCell(DensityFunction filler, double[] values, int x0, int y0, int z0) {
        double[] expected = new double[values.length];
        filler.fillArray(expected, chunk);
        CELLS_VERIFIED.incrementAndGet();
        for (int i = 0; i < expected.length; i++) {
            if (Double.doubleToLongBits(expected[i]) != Double.doubleToLongBits(values[i])) {
                if (CELLS_DIFFERING.incrementAndGet() <= 10) {
                    Ga2Log.get("Verify").warn(
                        "cell at {},{},{} value {}: expected {}, got {}", x0, y0, z0, i, expected[i], values[i]);
                }
                return;
            }
        }
    }

    /**
     * Lets {@link #fillCell} classify the cells of the cell cache holding {@code values} (the final density) with
     * {@link CellBounds}. The values of an all-air or all-solid cell are left unfilled. The noise fill then computes
     * those cells' blocks without the values. Off again with {@link #stopClassifying}.
     */
    public void classifyCells(double[] values, CellSkipper skipper) {
        classifyCells(values, skipper, false);
    }

    /**
     * {@link #classifyCells(double[], CellSkipper)}. With {@code deferDensity}, a cell without solid blocks that the aquifer keeps
     * fluid in is left unfilled too, as {@link CellBounds#NONPOSITIVE}: the fill asks the aquifer without the densities first.
     */
    public void classifyCells(double[] values, CellSkipper skipper, boolean deferDensity) {
        this.classifyValues = values;
        this.skipper = skipper;
        this.deferDensity = deferDensity;
    }

    private boolean deferDensity;

    public void stopClassifying() {
        this.classifyValues = null;
        this.skipper = null;
        this.pendingProgram = null;
        // any later slice of this NoiseChunk is filled whole
        this.skySide = 0;
        this.sparseOn = false;
    }

    /** Diagnostics: the corners of every root of the last cell and the bounds of its classification. */
    public String debugLastCell() {
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < interpolatorByRoot.length; r++) {
            if (interpolatorByRoot[r] == null) {
                continue;
            }
            sb.append(" root ").append(r).append(" [");
            for (int i = 0; i < 8; i++) {
                sb.append(i == 0 ? "" : ", ").append(corners[r * 8 + i]);
            }
            sb.append("]");
        }
        for (CellBounds b : bounds) {
            if (b != null) {
                sb.append(" bounds ").append(b.lastLo).append("..").append(b.lastHi);
            }
        }
        return sb.toString();
    }

    /** Fills the values of the cell {@link #fillCell} classified last, if they are still unfilled (the corners are still that cell's). */
    public void fillCurrentCell() {
        CellProgram program = pendingProgram;
        if (program != null) {
            pendingProgram = null;
            program.fillCell(chunk, pendingScratch, pendingValues, corners, pendingX0, pendingY0, pendingZ0, cellWidth, cellHeight, 0);
        }
    }
}
