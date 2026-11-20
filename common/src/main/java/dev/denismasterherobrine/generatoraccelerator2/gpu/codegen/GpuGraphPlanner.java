package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import dev.denismasterherobrine.generatoraccelerator2.dfc.analysis.CoordDeps;
import dev.denismasterherobrine.generatoraccelerator2.dfc.analysis.RefCount;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import java.util.*;

/** Plans GPU producer layouts and marker policies without emitting code, packing noises or allocating native resources. */
public final class GpuGraphPlanner {
    /** Point roots in the previous producer traversal order; this order determines flat-cache plane numbering. */
    public static final List<String> POINT_FIELDS = List.of("initial_density_without_jaggedness", "erosion", "depth",
        "fluid_level_floodedness", "fluid_level_spread", "lava", "temperature", "vegetation", "continents", "ridges");
    /** Point fields that only the biome stage evaluates. */
    private static final Set<String> CLIMATE_ONLY = Set.of("temperature", "vegetation", "continents", "ridges");
    /** Fields evaluated only inside a chunk's flat-cache range. Their flat fills hide Y-dependent descendants. */
    private static final Set<String> INSIDE_ONLY = Set.of("final_density", "vein_toggle", "vein_ridged", "vein_gap", "barrier");
    /** Vanilla climate parameter order. */
    private static final List<String> CLIMATE_FIELDS = List.of("temperature", "vegetation", "continents", "erosion", "depth", "ridges");

    /** Prevents construction of the planning entry point. */
    private GpuGraphPlanner() {}

    /**
     * Immutable preparation settings; all mutable tables are copied on entry and access.
     * @param hoist enable maximal X/Z hoisting
     * @param biomes include biome-only point roots
     * @param perChunkCorners force chunk-local corners in addition to beardifier detection
     * @param surfacePerChunk force chunk-local preliminary surfaces in addition to Y-dependent flat detection
     * @param aquifers evaluate aquifer decisions
     * @param veins evaluate ore veins
     * @param fluidLava the default fluid is lava
     * @param liquidRegions apply per-chunk liquid regions
     * @param biomeRegions search biome region trees
     * @param biomeTargets write quantized climate targets
     * @param biomeHand write answers for handed CPU biome lookups
     * @param pickerIntervals optional fluid-picker triples in increasing Y order
     * @param canonicalIds optional canonical state ids, indexed by output id
     */
    public record Options(boolean hoist, boolean biomes, boolean perChunkCorners, boolean surfacePerChunk,
                          boolean aquifers, boolean veins, boolean fluidLava, boolean liquidRegions,
                          boolean biomeRegions, boolean biomeTargets, boolean biomeHand,
                          List<int[]> pickerIntervals, int[] canonicalIds) {
        /** Copies the optional mutable tables before retaining settings. */
        public Options {
            pickerIntervals = copyIntervals(pickerIntervals);
            canonicalIds = canonicalIds == null ? null : canonicalIds.clone();
        }
        /** @return independent interval triples, or null for the vanilla picker */
        @Override public List<int[]> pickerIntervals() { return copyIntervals(pickerIntervals); }
        /** @return independent canonical ids, or null for the identity map */
        @Override public int[] canonicalIds() { return canonicalIds == null ? null : canonicalIds.clone(); }
        /**
         * Packs the dimension picker in consumer order.
         * @param seaLevel dimension sea level in blocks
         * @return packed triples of inclusive start Y, fluid level and state id
         */
        public int[] picker(int seaLevel) {
            if (pickerIntervals == null) return new int[]{Integer.MIN_VALUE, -54, 3, Math.min(-54, seaLevel), seaLevel, 2};
            int[] packed = new int[Math.multiplyExact(pickerIntervals.size(), 3)];
            for (int i = 0; i < pickerIntervals.size(); i++) System.arraycopy(pickerIntervals.get(i), 0, packed, i * 3, 3);
            return packed;
        }
        /** @return independent canonical ids, using the previous sixteen-id identity default */
        public int[] canonical() {
            if (canonicalIds != null) return canonicalIds.clone();
            int[] ids = new int[16]; for (int i = 0; i < ids.length; i++) ids[i] = i; return ids;
        }
    }

    /**
     * Captures producer order, identity maps and point policies after one deterministic graph analysis.
     * @param markers interpolated markers in the column program's existing order
     * @param cellRoot final per-block density including structures
     * @param router named router roots in diagnostic traversal order
     * @param cellWidth horizontal density-cell width in blocks, dividing sixteen
     * @param cellHeight positive vertical density-cell height in blocks
     * @param minY first density Y, aligned to cellHeight
     * @param height dimension height in blocks
     * @param seaLevel dimension sea level in blocks
     * @param options immutable producer and output settings
     * @return immutable graph analysis independent of any code generator
     * @throws IllegalArgumentException for missing required roots or invalid layouts
     */
    public static Plan analyze(List<Node.Marker> markers, Node cellRoot, Map<String, Node> router,
                               int cellWidth, int cellHeight, int minY, int height, int seaLevel, Options options) {
        return new Builder(markers, cellRoot, router, cellWidth, cellHeight, minY, height, seaLevel, options).build();
    }

    /** Immutable planning output; graph identities are retained only for cold compilation and producer lookup. */
    public static final class Plan {
        /** Flat, hoist, corner and block-hoist layouts in consumer buffer order. */
        public final GpuGraphPlan region;
        /** Ordered producer roots shared by the runtime's existing buffer and batch layout code. */
        public final List<Node> roots, hoisted, blockHoisted;
        /** Flat markers in the runtime's existing plane-major order. */
        public final List<Node.Marker> flats;
        /** Whether aquifer decisions and quantized biome targets are enabled. */
        public final boolean aquifers, biomeTargets;
        /** Cache policy under the runtime's established field name. */
        public final GpuGraphPlan.Cache2d c2dKind;
        /** Interpolator identities mapped to previously planned corner planes. */
        public final Map<Node.Marker, Integer> interpolators;
        /** Ordered immutable router roots. */
        public final Map<String, Node> router;
        /** Final per-block density tree. */
        public final Node cellRoot;
        /** Final density/barrier and toggle/ridged/gap callback roots. */
        public final List<Node> blockRoots, veinRoots;
        /** All enabled SinglePointContext root names and matching expressions. */
        public final List<String> pointNames;
        /** Point expressions in pointNames order. */
        public final List<Node> pointRoots;
        /** Dimension height and sea level, in blocks. */
        public final int height, seaLevel;
        /** Lowest aquifer row, row count and 3*rows*3 cell count. */
        public final int minGridY, cellsY, cellsPerChunk;
        /** Explicit settings copied before graph traversal. */
        public final Options options;
        /** Whether corners and preliminary surfaces require the chunk's own state. */
        public final boolean perChunkCorners, surfacePerChunk;
        /** Accepted order-sensitive point cache policy, or null for ordinary/uncovered cases. */
        public final GpuGraphPlan.Cache2d cache2d;
        /** Previous diagnostic field summary and first path per field, including truncated marker descriptions. */
        public final String cacheFields, cachePaths;
        /** Precomputed X/Z-only policies, safe for concurrent runtime readers. */
        private final boolean[] climateColumnPolicies;
        /** Whether every flat cache in each router field remains exact outside the chunk range. */
        private final Map<String, Boolean> flatCachePolicies;

        /** @param builder completed traversal whose mutable containers are copied */
        private Plan(Builder builder) {
            region = new GpuGraphPlan(builder.flats, builder.hoisted, builder.roots, builder.blockHoisted,
                builder.cellWidth, builder.cellHeight, builder.minY);
            roots = region.corners(); hoisted = region.hoisted(); blockHoisted = region.blockHoisted(); flats = region.flats();
            interpolators = Collections.unmodifiableMap(new IdentityHashMap<>(builder.interpolators));
            router = Collections.unmodifiableMap(new LinkedHashMap<>(builder.router)); cellRoot = builder.cellRoot;
            blockRoots = List.copyOf(builder.blockRoots); veinRoots = List.copyOf(builder.veinRoots);
            pointNames = List.copyOf(builder.pointNames); pointRoots = List.copyOf(builder.pointRoots);
            height = builder.height; seaLevel = builder.seaLevel; options = builder.options;
            minGridY = Math.floorDiv(builder.minY, 12) - 1;
            cellsY = Math.floorDiv(builder.minY + height, 12) + 2 - minGridY; cellsPerChunk = 9 * cellsY;
            perChunkCorners = builder.perChunkCorners; surfacePerChunk = builder.surfacePerChunk;
            cache2d = builder.cache2d; cacheFields = builder.cacheFields; cachePaths = builder.cachePaths;
            c2dKind = cache2d; aquifers = options.aquifers(); biomeTargets = options.biomeTargets();
            CoordDeps pointDependencies = builder.pointDependencies;
            climateColumnPolicies = new boolean[CLIMATE_FIELDS.size()];
            for (int i = 0; i < climateColumnPolicies.length; i++) {
                Node root = router.get(CLIMATE_FIELDS.get(i));
                climateColumnPolicies[i] = root != null && pointDependencies.of(root).isXzOrConst();
            }
            Map<String, Boolean> policies = new LinkedHashMap<>();
            for (var entry : router.entrySet()) policies.put(entry.getKey(), flatCachesXz(entry.getValue(), pointDependencies));
            flatCachePolicies = Collections.unmodifiableMap(policies);
        }

        /** @return ints per chunk in the existing terrain snapshot format, {@code 2*cellsPerChunk+25+1} */
        public int terrainInts() { return 2 * cellsPerChunk + 26; }

        /** @return number of interleaved corner-column producer roots */
        public int hoistCount() { return hoisted.size(); }

        /** @return lowest aquifer grid row, in twelve-block units */
        public int minGridY() { return minGridY; }

        /** @return ordered registered extern slots reached by any enabled producer, without requiring legacy tables */
        public Set<Integer> externSamplers() {
            Set<Integer> slots = new LinkedHashSet<>();
            Set<Node> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            for (List<Node> group : List.of(roots, blockRoots, veinRoots, pointRoots))
                for (Node root : group) collectExterns(root, seen, slots);
            return Collections.unmodifiableSet(slots);
        }

        /** @param node source subtree @param seen visited identities @param slots discovered sampler slots */
        private static void collectExterns(Node node, Set<Node> seen, Set<Integer> slots) {
            if (!seen.add(node)) return;
            if (node instanceof Node.StaticCall call) { int slot = GpuExternTables.index(call); if (slot >= 0) slots.add(slot); }
            for (Node child : RefCount.children(node)) collectExterns(child, seen, slots);
        }

        /**
         * Copies the fixed column policy for temperature, vegetation, continents, erosion, depth and ridges.
         * @return six column flags in vanilla order
         * @throws IllegalArgumentException if a required climate root is missing
         */
        public boolean[] climateColumns() {
            for (String field : CLIMATE_FIELDS) required(router, field);
            return climateColumnPolicies.clone();
        }

        /**
         * Looks up the precomputed point-context policy of a router field.
         * @param field router field name
         * @return whether all its flat caches also give the exact value outside the chunk's range
         */
        public boolean flatCachesXz(String field) {
            return flatCachePolicies.getOrDefault(field, true);
        }

        /**
         * Checks all flat markers reachable from one router field during preparation.
         * @param root router field root
         * @param dependencies single-threaded cold coordinate analyzer
         * @return whether every flat child depends on X/Z alone in point context
         */
        private static boolean flatCachesXz(Node root, CoordDeps dependencies) {
            Set<Node> seen = Collections.newSetFromMap(new IdentityHashMap<>()); ArrayDeque<Node> stack = new ArrayDeque<>();
            stack.push(root); seen.add(root);
            while (!stack.isEmpty()) {
                Node node = stack.pop();
                if (node instanceof Node.Marker m && m.type() == Node.MarkerType.FLAT_CACHE && !dependencies.of(m.child()).isXzOrConst()) return false;
                for (Node child : RefCount.children(node)) if (seen.add(child)) stack.push(child);
            }
            return true;
        }
    }

    /** One-shot mutable traversal state; never retained by the resulting plan. */
    private static final class Builder {
        /** Chunk and point marker dependency policies. */
        private final CoordDeps dependencies = new CoordDeps(true), pointDependencies = new CoordDeps(false);
        /** Memoized expensive-subtree classification. */
        private final Map<Node, Boolean> expensive = new IdentityHashMap<>();
        /** Immutable graph inputs and geometry. */
        private final Node cellRoot;
        /** Router roots retaining the caller's iteration order. */
        private final Map<String, Node> router;
        /** Primitive dimension geometry in blocks. */
        private final int cellWidth, cellHeight, minY, height, seaLevel;
        /** Preparation settings independent of source generation. */
        private final Options options;
        /** Root groups in existing source traversal order. */
        private final List<Node> roots = new ArrayList<>(), blockRoots, veinRoots, pointRoots = new ArrayList<>();
        /** Names of enabled point roots. */
        private final List<String> pointNames = new ArrayList<>();
        /** Interpolator identities in input marker order. */
        private final Map<Node.Marker, Integer> interpolators = new IdentityHashMap<>();
        /** Flat-cache identities in children-before-parents order. */
        private final List<Node.Marker> flats = new ArrayList<>();
        /** Uniqueness of discovered flat markers. */
        private final Set<Node> flatSeen = Collections.newSetFromMap(new IdentityHashMap<>());
        /** Hoisted corner-column and block-column roots. */
        private final List<Node> hoisted = new ArrayList<>(), blockHoisted = new ArrayList<>();
        /** Computed chunk-local producer policies. */
        private boolean perChunkCorners, surfacePerChunk;
        /** Classified point cache policy and diagnostic strings. */
        private GpuGraphPlan.Cache2d cache2d;
        /** Diagnostic fields and paths in the previous format. */
        private String cacheFields, cachePaths;

        /**
         * Copies traversal inputs and selects enabled root groups.
         * @param markers ordered interpolators
         * @param cellRoot block density
         * @param router router roots in diagnostic order
         * @param cellWidth horizontal cell width in blocks
         * @param cellHeight vertical cell height in blocks
         * @param minY first corner Y in blocks
         * @param height dimension height in blocks
         * @param seaLevel sea level in blocks
         * @param options producer policies
         */
        private Builder(List<Node.Marker> markers, Node cellRoot, Map<String, Node> router,
                        int cellWidth, int cellHeight, int minY, int height, int seaLevel, Options options) {
            this.cellRoot = Objects.requireNonNull(cellRoot); this.router = new LinkedHashMap<>(router);
            this.cellWidth = cellWidth; this.cellHeight = cellHeight; this.minY = minY; this.height = height; this.seaLevel = seaLevel;
            this.options = Objects.requireNonNull(options); perChunkCorners = options.perChunkCorners(); surfacePerChunk = options.surfacePerChunk();
            for (Node.Marker marker : markers) { interpolators.put(marker, roots.size()); roots.add(marker.child()); }
            blockRoots = List.of(cellRoot, required(router, "barrier"));
            veinRoots = List.of(required(router, "vein_toggle"), required(router, "vein_ridged"), required(router, "vein_gap"));
            for (String name : POINT_FIELDS) if (options.biomes() || !CLIMATE_ONLY.contains(name)) {
                pointNames.add(name); pointRoots.add(required(router, name));
            }
        }

        /** @return completed immutable producer plan */
        private Plan build() {
            classifyCache2d();
            Map<Node, Boolean> seen = new IdentityHashMap<>();
            for (List<Node> group : List.of(roots, blockRoots, veinRoots, pointRoots)) for (Node root : group) collectFlats(root, seen);
            for (Node.Marker flat : flats) surfacePerChunk |= !dependencies.of(flat.child()).isXzOrConst();
            seen = new IdentityHashMap<>(); for (Node root : roots) perChunkCorners |= readsBeardifier(root, seen);
            if (options.hoist()) {
                seen = new IdentityHashMap<>(); for (Node root : roots) collectHoisted(root, seen, false, hoisted);
                collectHoisted(cellRoot, new IdentityHashMap<>(), true, blockHoisted);
            }
            return new Plan(this);
        }

        /**
         * Collects child flat planes before their parents, following the previous traversal order.
         * @param node subtree
         * @param seen visited identities
         */
        private void collectFlats(Node node, Map<Node, Boolean> seen) {
            if (seen.put(node, Boolean.TRUE) != null) return;
            if (node instanceof Node.Marker marker && marker.type() == Node.MarkerType.FLAT_CACHE) {
                collectFlats(marker.child(), seen); if (flatSeen.add(marker)) flats.add(marker); return;
            }
            for (Node child : RefCount.children(node)) collectFlats(child, seen);
        }

        /**
         * Tests the corner context, stopping at flat-cache reads.
         * @param node corner subtree
         * @param seen visited identities
         * @return whether corner evaluation reaches structures
         */
        private boolean readsBeardifier(Node node, Map<Node, Boolean> seen) {
            if (seen.put(node, Boolean.TRUE) != null) return false;
            if (node instanceof Node.Beardifier) return true;
            if (node instanceof Node.Marker marker && marker.type() == Node.MarkerType.FLAT_CACHE) return false;
            boolean any = false; for (Node child : RefCount.children(node)) any |= readsBeardifier(child, seen); return any;
        }

        /**
         * Selects maximal expensive X/Z-only subtrees in producer order.
         * @param node subtree
         * @param seen visited identities
         * @param block whether interpolator reads stop traversal
         * @param output ordered producer roots
         */
        private void collectHoisted(Node node, Map<Node, Boolean> seen, boolean block, List<Node> output) {
            if (seen.put(node, Boolean.TRUE) != null || node instanceof Node.Const) return;
            if (node instanceof Node.Marker marker && (marker.type() == Node.MarkerType.FLAT_CACHE || block && marker.type() == Node.MarkerType.INTERPOLATED)) return;
            if (dependencies.of(node) == CoordDeps.Dep.XZ && isExpensive(node)) { output.add(node); return; }
            for (Node child : RefCount.children(node)) collectHoisted(child, seen, block, output);
        }

        /**
         * Classifies work which is worth hoisting under the existing policy.
         * @param node expression
         * @return whether a subtree contains sampling or spline work outside flat reads
         */
        private boolean isExpensive(Node node) {
            Boolean old = expensive.get(node); if (old != null) return old;
            boolean result = switch (node) {
                case Node.Noise n -> true; case Node.ShiftedNoise n -> true; case Node.ShiftA n -> true;
                case Node.ShiftB n -> true; case Node.Shift n -> true; case Node.Weird n -> true;
                case Node.Spline n -> true; case Node.Blended n -> true; case Node.NoiseAt n -> true; case Node.EndIslands n -> true;
                case Node.Marker m when m.type() == Node.MarkerType.FLAT_CACHE -> false;
                default -> { boolean any = false; for (Node child : RefCount.children(node)) any |= isExpensive(child); yield any; }
            };
            expensive.put(node, result); return result;
        }

        /** Classifies the exact legacy WALK/FLOODED cases and preserves diagnostic traversal/marker equality semantics. */
        private void classifyCache2d() {
            Set<String> fields = new TreeSet<>(); Set<Object> markers = new HashSet<>(); StringBuilder paths = new StringBuilder();
            for (var entry : router.entrySet()) {
                boolean inside = INSIDE_ONLY.contains(entry.getKey()), shown = false;
                Map<Node, Node> parent = new IdentityHashMap<>(); ArrayDeque<Node> stack = new ArrayDeque<>();
                stack.push(entry.getValue()); parent.put(entry.getValue(), entry.getValue());
                while (!stack.isEmpty()) {
                    Node node = stack.pop();
                    if (node instanceof Node.Marker marker && marker.type() == Node.MarkerType.CACHE_2D
                        && !(inside ? dependencies : pointDependencies).of(marker.child()).isXzOrConst()) {
                        fields.add(entry.getKey()); markers.add(marker.vanilla() != null ? marker.vanilla() : marker);
                        if (!shown) {
                            shown = true; List<String> chain = new ArrayList<>();
                            for (Node p = node; p != entry.getValue(); p = parent.get(p))
                                chain.addFirst(p instanceof Node.Marker m ? m.type().name().toLowerCase(Locale.ROOT) : p.getClass().getSimpleName());
                            String description = String.valueOf(marker.vanilla());
                            paths.append("; ").append(entry.getKey()).append(": ").append(String.join(" > ", chain)).append(" (")
                                .append(description.length() > 160 ? description.substring(0, 160) + "..." : description).append(')');
                        }
                    }
                    if (inside && node instanceof Node.Marker marker && marker.type() == Node.MarkerType.FLAT_CACHE) continue;
                    for (Node child : RefCount.children(node)) if (!parent.containsKey(child)) { parent.put(child, node); stack.push(child); }
                }
            }
            if (fields.equals(Set.of("initial_density_without_jaggedness"))) cache2d = GpuGraphPlan.Cache2d.WALK;
            else if (fields.equals(Set.of("fluid_level_floodedness")) && markers.size() == 1) cache2d = GpuGraphPlan.Cache2d.FLOODED;
            cacheFields = fields + (markers.size() > 1 ? " (" + markers.size() + " of them)" : ""); cachePaths = paths.toString();
        }
    }

    /**
     * Resolves a required router field before planning its consumers.
     * @param router router roots
     * @param field required field name
     * @return the root
     * @throws IllegalArgumentException if absent
     */
    private static Node required(Map<String, Node> router, String field) {
        Node root = router.get(field); if (root == null) throw new IllegalArgumentException("router has no " + field); return root;
    }

    /**
     * Detaches fluid-picker settings from the caller's mutable arrays.
     * @param intervals optional mutable triples
     * @return immutable list of copied triples, or null
     * @throws IllegalArgumentException if an entry does not contain three ints
     */
    private static List<int[]> copyIntervals(List<int[]> intervals) {
        if (intervals == null) return null;
        List<int[]> copied = new ArrayList<>(intervals.size());
        for (int[] interval : intervals) {
            if (interval.length != 3) throw new IllegalArgumentException("GPU fluid-picker entries need three ints");
            copied.add(interval.clone());
        }
        return List.copyOf(copied);
    }
}
