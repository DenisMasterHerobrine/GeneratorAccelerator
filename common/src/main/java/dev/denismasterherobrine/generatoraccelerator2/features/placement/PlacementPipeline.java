package dev.denismasterherobrine.generatoraccelerator2.features.placement;

import dev.denismasterherobrine.generatoraccelerator2.logging.HolderNames;
import com.llamalad7.mixinextras.sugar.ref.LocalLongRef;
import dev.denismasterherobrine.generatoraccelerator2.chunkio.VerifyCounter;
import dev.denismasterherobrine.generatoraccelerator2.compat.FeatureTargets;
import dev.denismasterherobrine.generatoraccelerator2.features.FeatureCensus;
import dev.denismasterherobrine.generatoraccelerator2.features.FeatureStats;
import dev.denismasterherobrine.generatoraccelerator2.features.FeaturesCompat;
import dev.denismasterherobrine.generatoraccelerator2.features.predicate.PredicatePrograms;
import dev.denismasterherobrine.generatoraccelerator2.features.region.Ga2Region;
import dev.denismasterherobrine.generatoraccelerator2.features.region.RegionReads;
import dev.denismasterherobrine.generatoraccelerator2.mixin.features.PlacementFilterInvoker;
import dev.denismasterherobrine.generatoraccelerator2.mixin.features.RepeatingPlacementInvoker;
import dev.denismasterherobrine.generatoraccelerator2.surface.BiomeZoom;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import it.unimi.dsi.fastutil.HashCommon;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.BlockPredicateFilter;
import net.minecraft.world.level.levelgen.placement.CountOnEveryLayerPlacement;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.EnvironmentScanPlacement;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.HeightmapPlacement;
import net.minecraft.world.level.levelgen.placement.InSquarePlacement;
import net.minecraft.world.level.levelgen.placement.NoiseBasedCountPlacement;
import net.minecraft.world.level.levelgen.placement.NoiseThresholdCountPlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementFilter;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.RandomOffsetPlacement;
import net.minecraft.world.level.levelgen.placement.RarityFilter;
import net.minecraft.world.level.levelgen.placement.RepeatingPlacement;
import net.minecraft.world.level.levelgen.placement.SurfaceRelativeThresholdFilter;
import net.minecraft.world.level.levelgen.placement.SurfaceWaterDepthFilter;
import org.apache.commons.lang3.mutable.MutableBoolean;

/**
 * {@code PlacedFeature.placeWithContext} without the stream chain. Vanilla pushes every position
 * depth-first through the remaining modifiers and the feature before the previous modifier produces
 * its next position (JDK {@code flatMap} semantics). That is exactly a recursion. Vanilla modifier
 * classes are evaluated by transcriptions of their {@code getPositions} (same random calls, same
 * {@code BlockPos} objects where identity could matter). Any other filter is asked {@code shouldPlace}. A filter here is
 * a {@code PlacementFilter}, whose {@code getPositions} vanilla makes final. Any other {@code RepeatingPlacement} that
 * keeps vanilla's {@code getPositions} is asked {@code count} ({@link GenericModifiers}). Any other class runs its own
 * {@code getPositions}, and the returned stream is consumed in order. So modded modifiers keep their exact behaviour.
 */
public final class PlacementPipeline {
    private PlacementPipeline() {}

    /**
     * Another mod's wrapper of the {@code forEach} that places a placed feature at each of its positions. It is asked at each
     * position. {@code compat/<modid>} sets it before worldgen. For a handled mixin whose wrapper is not set, the pipeline
     * stays off. {@code place} is vanilla's consumer: it places the feature there and sets {@code success} when it does.
     */
    @FunctionalInterface
    public interface PositionWrap {
        void place(PlacedFeature placed, BlockPos pos, Consumer<BlockPos> place, PlacementContext ctx, RandomSource random,
                   MutableBoolean success);
    }

    public static volatile PositionWrap position;

    /**
     * Another mod's change of that consumer, asked once per placement before the first modifier runs, as vanilla's method makes the
     * consumer there. Every position of the placement goes to the consumer it returns.
     */
    @FunctionalInterface
    public interface ConsumerWrap {
        Consumer<BlockPos> wrap(PlacedFeature placed, Consumer<BlockPos> place, PlacementContext ctx, RandomSource random, MutableBoolean success);
    }

    public static volatile ConsumerWrap consumer;

    /** {@code -Dgeneratoraccelerator2.biomeSet=false}: every biome check looks the biome up. */
    private static final boolean BIOME_SET = !"false".equals(System.getProperty("generatoraccelerator2.biomeSet"));
    /** {@code -Dgeneratoraccelerator2.verify.biomeSet=N}: every N-th check the biome set answers is looked up after all. */
    private static final VerifyCounter VERIFY_BIOME_SET =
        new VerifyCounter("biomeSet");

    /** Per modifier class: true for a vanilla class the pipeline transcribes that no other mod changes ({@code placement.<class>}). */
    private static final ClassValue<Boolean> TRANSCRIBED = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return type.getName().startsWith("net.minecraft.") && FeatureTargets.allowed(
                FeatureTargets.modifierKey(type.getName().replace('.', '/')));
        }
    };

    /** What {@link Run#walk} does at a modifier: one of the transcriptions, or the modifier's own methods ({@code OTHER}). */
    private static final byte OTHER = 0, COUNT = 1, IN_SQUARE = 2, HEIGHTMAP = 3, HEIGHT_RANGE = 4, BIOME = 5, RARITY = 6, PREDICATE = 7,
        WATER_DEPTH = 8, SURFACE_RELATIVE = 9, NOISE_THRESHOLD = 10, NOISE_COUNT = 11, RANDOM_OFFSET = 12, SCAN = 13;

    private static byte kind(PlacementModifier m) {
        Class<?> cls = m.getClass();
        // a vanilla class another mod changes goes through its own methods (the generic branches of walkOther)
        if (!TRANSCRIBED.get(cls)) {
            return OTHER;
        }
        if (cls == CountPlacement.class) {
            return COUNT;
        } else if (cls == InSquarePlacement.class) {
            return IN_SQUARE;
        } else if (cls == HeightmapPlacement.class) {
            return HEIGHTMAP;
        } else if (cls == HeightRangePlacement.class) {
            return HEIGHT_RANGE;
        } else if (cls == BiomeFilter.class) {
            return BIOME;
        } else if (cls == RarityFilter.class) {
            return RARITY;
        } else if (cls == BlockPredicateFilter.class) {
            return PREDICATE;
        } else if (cls == SurfaceWaterDepthFilter.class) {
            return WATER_DEPTH;
        } else if (cls == SurfaceRelativeThresholdFilter.class) {
            return SURFACE_RELATIVE;
        } else if (cls == NoiseThresholdCountPlacement.class) {
            return NOISE_THRESHOLD;
        } else if (cls == NoiseBasedCountPlacement.class) {
            return NOISE_COUNT;
        } else if (cls == RandomOffsetPlacement.class) {
            return RANDOM_OFFSET;
        } else if (cls == EnvironmentScanPlacement.class && m instanceof ScanPlacement) {
            return SCAN;
        }
        return OTHER;
    }

    /** Implemented by every placed feature ({@code PlacedFeatureMixin}): the kinds of its modifiers. */
    public interface Kinds {
        KindsOf ga2$kinds();

        void ga2$setKinds(KindsOf kinds);
    }

    /**
     * {@link #kind} of each modifier of {@code modifiers}. {@code readsOnly}: every modifier is a transcribed one that draws no
     * random number and only reads (heightmaps, noise, vanilla's block predicates). Such modifiers give the same positions at the
     * same position until a block changes ({@link PatchRepeats}).
     */
    public record KindsOf(List<PlacementModifier> modifiers, byte[] kinds, boolean readsOnly) {}

    private static boolean readsOnly(byte kind, PlacementModifier m) {
        return switch (kind) {
            case HEIGHTMAP, WATER_DEPTH, SURFACE_RELATIVE, NOISE_THRESHOLD, NOISE_COUNT -> true;
            case PREDICATE -> ((PredicatePrograms.FilterProgram) (Object) m).ga2$readsOnly();
            case SCAN -> ((ScanPlacement) m).ga2$readsOnly();
            default -> false;
        };
    }

    /**
     * {@link #kind} of each modifier, kept on the placed feature. A random patch places its inner feature thousands of times per
     * chunk, and each placement found every modifier's kind again. Kept with the list they were found for. A different list
     * (another mod's change to {@code placement()}) has them found again.
     */
    private static KindsOf kinds(PlacedFeature placed, List<PlacementModifier> modifiers) {
        Kinds holder = (Kinds) (Object) placed;
        KindsOf kept = holder.ga2$kinds();
        if (kept != null && kept.modifiers() == modifiers) {
            return kept;
        }
        byte[] kinds = new byte[modifiers.size()];
        boolean readsOnly = true;
        for (int k = 0; k < kinds.length; k++) {
            kinds[k] = kind(modifiers.get(k));
            readsOnly &= readsOnly(kinds[k], modifiers.get(k));
        }
        kept = new KindsOf(modifiers, kinds, readsOnly);
        holder.ga2$setKinds(kept);
        return kept;
    }

    /** True when the placed feature's modifiers only read and draw nothing ({@link KindsOf#readsOnly}). */
    static boolean readsOnly(PlacedFeature placed) {
        return kinds(placed, placed.placement()).readsOnly();
    }

    public static boolean place(PlacedFeature placed, PlacementContext ctx, RandomSource random, BlockPos origin) {
        // the decoration census counts top-level placements only. Nested ones run while an outer run is taken
        if (!FeatureCensus.on || RUNS.get().depth != 0) {
            return pipeline(placed, ctx, random, origin);
        }
        FeatureCensus.featureStart(placed);
        try {
            return pipeline(placed, ctx, random, origin);
        } finally {
            FeatureCensus.featureEnd();
        }
    }

    /**
     * Each thread's runs, one per nesting depth. A feature may place other placed features while its own placement runs. A run
     * is {@link Run#start}ed per placement instead of made anew.
     */
    private static final class Runs {
        Run[] runs = new Run[4];
        int depth;
        /** Placements since the last top-level one ended. Counted when it ends: a random patch makes thousands per chunk. */
        long placements;
        /** Random patch tries watched (patchTry), and those answered at once. Counted with the placements. */
        long patchTries, patchSkipped;

        // a random patch's try (patchTry): the placement under it, and how that placement went
        PlacedFeature watched;
        long watchedAt;
        int watchedDepth;
        boolean skip;
        /** {@link #GAVE_NONE}, {@link #GAVE_SOME}, or 0 when the watched placement did not reach the pipeline. */
        byte report;

        // tries that gave no position, by position, each with the stamp it was found under (PatchRepeats)
        final long[] noneAt = new long[REPEAT_SLOTS];
        final long[] noneStamp = new long[REPEAT_SLOTS];
        long stamps;

        Run take() {
            if (depth == runs.length) {
                runs = Arrays.copyOf(runs, depth * 2);
            }
            Run run = runs[depth];
            if (run == null) {
                run = runs[depth] = new Run();
            }
            depth++;
            return run;
        }
    }

    private static final ThreadLocal<Runs> RUNS = ThreadLocal.withInitial(Runs::new);

    /** The watched placement's modifiers gave no position and only read, or it reached its feature or other code. */
    private static final byte GAVE_NONE = 1, GAVE_SOME = 2;
    private static final int REPEAT_SLOTS = 1 << 10;

    /**
     * A random patch's try: {@code inner.place(level, generator, random, pos)} ({@link PatchRepeats}). Called while no other mod
     * changes the patch's method, so the wrapped call is that call: calling it directly boxes no arguments, where the wrapper's
     * operation made an array per try. {@code stamp} is the patch's stamp: tries that gave no position under it still hold. 0 before
     * its first try.
     */
    static boolean patchTry(PlacedFeature inner, WorldGenLevel level, ChunkGenerator generator,
                            RandomSource random, BlockPos pos, LocalLongRef stamp) {
        Runs runs = RUNS.get();
        long s = stamp.get();
        if (s == 0) {
            stamp.set(s = ++runs.stamps);
        }
        long key = pos.asLong();
        int slot = (int) HashCommon.mix(key) & (REPEAT_SLOTS - 1);
        boolean known = runs.noneStamp[slot] == s && runs.noneAt[slot] == key;
        runs.patchTries++;
        boolean verify = known && PatchRepeats.VERIFY.sample();
        runs.watched = inner;
        runs.watchedAt = key;
        runs.watchedDepth = runs.depth;
        runs.skip = known && !verify;
        runs.report = 0;
        boolean placed;
        try {
            placed = inner.place(level, generator, random, pos);
        } finally {
            runs.watched = null;
        }
        byte report = runs.report;
        if (verify) {
            PatchRepeats.VERIFY.result(report != GAVE_SOME, pos.immutable(), "no position, as before", "a position");
        }
        if (report == GAVE_NONE) {
            runs.noneAt[slot] = key;
            runs.noneStamp[slot] = s;
        } else {
            // a feature or code GA2 did not see may have changed blocks: what earlier tries found no longer holds
            stamp.set(++runs.stamps);
        }
        return placed;
    }

    /** The pipeline itself. */
    public static boolean pipeline(PlacedFeature placed, PlacementContext ctx, RandomSource random, BlockPos origin) {
        Runs runs = RUNS.get();
        // the placement directly under a random patch's try (patchTry)
        boolean watched = runs.watched == placed && runs.watchedDepth == runs.depth && runs.watchedAt == origin.asLong();
        if (watched) {
            runs.watched = null;
            if (runs.skip) {
                // the same try gave no position before, and nothing ran since
                runs.patchSkipped++;
                runs.report = GAVE_NONE;
                return false;
            }
        }
        Run run = runs.take();
        try {
            run.start(placed, placed.placement(), placed.feature().value(), ctx, random, position);
            ConsumerWrap change = consumer;
            if (change != null) {
                run.changeConsumer(change);
            }
            run.walk(0, origin);
            runs.placements++;
            if (watched) {
                runs.report = run.readsOnly && !run.fed ? GAVE_NONE : GAVE_SOME;
            }
            return run.placed || run.success != null && run.success.isTrue();
        } finally {
            run.end();
            if (--runs.depth == 0 && runs.placements > 0) {
                FeatureStats.PLACEMENTS_FAST.add(runs.placements);
                runs.placements = 0;
                if (runs.patchTries > 0) {
                    PatchRepeats.TRIED.add(runs.patchTries);
                    PatchRepeats.SKIPPED.add(runs.patchSkipped);
                    runs.patchTries = runs.patchSkipped = 0;
                }
            }
        }
    }

    private static final class Run {
        private PlacedFeature placedFeature;
        private PositionWrap wrap;
        /** Vanilla's {@code MutableBoolean} of the placement, when another mod's code takes part ({@link PositionWrap}, {@link ConsumerWrap}). */
        MutableBoolean success;
        private Consumer<BlockPos> consumer;
        /** The consumer another mod made from vanilla's ({@link ConsumerWrap}), or null where it kept vanilla's. */
        private Consumer<BlockPos> changed;
        private List<PlacementModifier> modifiers;
        /** {@link #kind} of each modifier ({@link #kinds}). Read only. */
        private byte[] kinds;
        /** The modifiers only read and draw nothing ({@link KindsOf#readsOnly}). */
        boolean readsOnly;
        /** The walk reached the end: the feature, or another mod's wrapper of it. */
        boolean fed;
        private int count;
        private ConfiguredFeature<?, ?> feature;
        private PlacementContext ctx;
        private RandomSource random;
        boolean placed;
        // hasFeature memo for the biome filter: biomes seen during this placement, by holder identity
        private Holder<Biome> memoBiome0;
        private Holder<Biome> memoBiome1;
        private boolean memoResult0;
        private boolean memoResult1;

        /** The walk from modifier {@code index} on, for a stream of positions. Stateless, so one per index stays with the run. */
        private final class Next implements Consumer<BlockPos> {
            final int index;

            Next(int index) {
                this.index = index;
            }

            @Override
            public void accept(BlockPos pos) {
                walk(this.index, pos);
            }
        }

        private Next[] nexts = new Next[8];

        /** This run's walk from modifier {@code i} on. A lambda here was one object per generic modifier call. */
        private Next next(int i) {
            if (i >= nexts.length) {
                nexts = Arrays.copyOf(nexts, Math.max(i + 1, nexts.length * 2));
            }
            Next n = nexts[i];
            if (n == null) {
                nexts[i] = n = new Next(i);
            }
            return n;
        }

        /** As a new run of this placement. */
        void start(PlacedFeature placed, List<PlacementModifier> modifiers, ConfiguredFeature<?, ?> feature, PlacementContext ctx, RandomSource random, PositionWrap wrap) {
            this.placedFeature = placed;
            this.wrap = wrap;
            this.modifiers = modifiers;
            this.count = modifiers.size();
            KindsOf of = kinds(placed, modifiers);
            this.kinds = of.kinds();
            this.readsOnly = of.readsOnly();
            this.fed = false;
            this.feature = feature;
            this.ctx = ctx;
            this.random = random;
            this.success = null;
            this.consumer = null;
            this.changed = null;
            this.placed = false;
            this.memoBiome0 = null;
            this.memoBiome1 = null;
            this.memoResult0 = false;
            this.memoResult1 = false;
            this.allBiomesHave = 0;
            this.zoom = null;
        }

        /** Lets go of the placement's objects (the run stays with the thread). */
        void end() {
            this.placedFeature = null;
            this.wrap = null;
            this.success = null;
            this.consumer = null;
            this.changed = null;
            this.modifiers = null;
            this.feature = null;
            this.ctx = null;
            this.random = null;
            this.memoBiome0 = null;
            this.memoBiome1 = null;
            this.zoom = null;
        }

        /** Vanilla's consumer for this placement. */
        private Consumer<BlockPos> consumer() {
            if (consumer == null) {
                success = new MutableBoolean();
                consumer = p -> {
                    if (feature.place(ctx.getLevel(), ctx.generator(), random, p)) {
                        success.setTrue();
                    }
                };
            }
            return consumer;
        }

        /** Hands vanilla's consumer to {@code change}. Where that returns it as it is, the features are placed directly. */
        void changeConsumer(ConsumerWrap change) {
            Consumer<BlockPos> place = consumer();
            Consumer<BlockPos> made = change.wrap(placedFeature, place, ctx, random, success);
            changed = made != place ? made : null;
        }

        /** The last step with another mod's wrapper: vanilla's consumer for this placement, handed to the wrapper at each position. */
        private void placeWrapped(BlockPos pos) {
            wrap.place(placedFeature, pos, consumer(), ctx, random, success);
        }

        void walk(int i, BlockPos pos) {
            walk(i, pos.getX(), pos.getY(), pos.getZ(), pos);
        }

        /**
         * The placement from modifier {@code i} on, at {@code x, y, z}. {@code pos} is that position when one was made, else null. A
         * made position is the origin, or a position a modifier gave or the walk had to make. The transcribed modifiers read the
         * coordinates. A position is made only for what takes one (a predicate, another mod's modifier, the feature). It is made
         * once for every walk that goes on from it.
         */
        void walk(int i, int x, int y, int z, BlockPos pos) {
            if (i == count) {
                fed = true;
                if (pos == null) {
                    pos = new BlockPos(x, y, z);
                }
                if (wrap != null) {
                    placeWrapped(pos);
                } else if (changed != null) {
                    changed.accept(pos);
                } else if (feature.place(ctx.getLevel(), ctx.generator(), random, pos)) {
                    placed = true;
                }
                return;
            }
            PlacementModifier m = modifiers.get(i);
            byte kind = kinds[i];
            if (kind == COUNT) {
                int n = ((CountPlacement) m).count.sample(random);
                if (n > 1 && pos == null) {
                    pos = new BlockPos(x, y, z);
                }
                for (int k = 0; k < n; k++) {
                    walk(i + 1, x, y, z, pos);
                }
            } else if (kind == IN_SQUARE) {
                int nx = random.nextInt(16) + x;
                int nz = random.nextInt(16) + z;
                walk(i + 1, nx, y, nz, null);
            } else if (kind == HEIGHTMAP) {
                int ny = ctx.getHeight(((HeightmapPlacement) m).heightmap, x, z);
                if (ny > ctx.getMinBuildHeight()) {
                    walk(i + 1, x, ny, z, null);
                }
            } else if (kind == HEIGHT_RANGE) {
                // pos.atY: the same position at the same height
                int ny = ((HeightRangePlacement) m).height.sample(random, ctx);
                walk(i + 1, x, ny, z, ny == y ? pos : null);
            } else if (kind == BIOME) {
                if (biomeHasFeature(x, y, z)) {
                    walk(i + 1, x, y, z, pos);
                }
            } else if (kind == RARITY) {
                if (random.nextFloat() < 1.0F / (float) ((RarityFilter) m).chance) {
                    walk(i + 1, x, y, z, pos);
                }
            } else if (kind == PREDICATE) {
                if (pos == null) {
                    pos = new BlockPos(x, y, z);
                }
                // the filter keeps its predicate's program (BlockPredicateFilterPredicateMixin)
                if (((PredicatePrograms.FilterProgram) (Object) m).ga2$test(ctx.getLevel(), pos)) {
                    walk(i + 1, x, y, z, pos);
                }
            } else if (kind == WATER_DEPTH) {
                int floor = ctx.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z);
                int surface = ctx.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                if (surface - floor <= ((SurfaceWaterDepthFilter) m).maxWaterDepth) {
                    walk(i + 1, x, y, z, pos);
                }
            } else if (kind == SURFACE_RELATIVE) {
                SurfaceRelativeThresholdFilter f = (SurfaceRelativeThresholdFilter) m;
                long h = (long) ctx.getHeight(f.heightmap, x, z);
                long lo = h + (long) f.minInclusive;
                long hi = h + (long) f.maxInclusive;
                if (lo <= (long) y && (long) y <= hi) {
                    walk(i + 1, x, y, z, pos);
                }
            } else if (kind == NOISE_THRESHOLD) {
                NoiseThresholdCountPlacement p = (NoiseThresholdCountPlacement) m;
                double d = Biome.BIOME_INFO_NOISE.getValue((double) x / 200.0, (double) z / 200.0, false);
                int n = d < p.noiseLevel ? p.belowNoise : p.aboveNoise;
                if (n > 1 && pos == null) {
                    pos = new BlockPos(x, y, z);
                }
                for (int k = 0; k < n; k++) {
                    walk(i + 1, x, y, z, pos);
                }
            } else if (kind == NOISE_COUNT) {
                NoiseBasedCountPlacement p = (NoiseBasedCountPlacement) m;
                double d = Biome.BIOME_INFO_NOISE.getValue((double) x / p.noiseFactor, (double) z / p.noiseFactor, false);
                int n = (int) Math.ceil((d + p.noiseOffset) * (double) p.noiseToCountRatio);
                if (n > 1 && pos == null) {
                    pos = new BlockPos(x, y, z);
                }
                for (int k = 0; k < n; k++) {
                    walk(i + 1, x, y, z, pos);
                }
            } else if (kind == RANDOM_OFFSET) {
                RandomOffsetPlacement p = (RandomOffsetPlacement) m;
                int nx = x + p.xzSpread.sample(random);
                int ny = y + p.ySpread.sample(random);
                int nz = z + p.xzSpread.sample(random);
                walk(i + 1, nx, ny, nz, null);
            } else if (kind == SCAN) {
                // vanilla's scan hands on its own mutable position (Stream.of(mutable)). Here without the stream
                BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos(x, y, z);
                if (((ScanPlacement) m).ga2$scan(ctx.getLevel(), at)) {
                    walk(i + 1, at.getX(), at.getY(), at.getZ(), at);
                }
            } else {
                if (pos == null) {
                    pos = new BlockPos(x, y, z);
                }
                walkOther(i, m, m.getClass(), pos);
            }
        }

        /** {@link #walk} through a modifier that takes a position: the layer search, and every modifier not transcribed. */
        private void walkOther(int i, PlacementModifier m, Class<?> cls, BlockPos pos) {
            RegionReads reads;
            if (cls == CountOnEveryLayerPlacement.class && (reads = layerReads()) != null) {
                List<BlockPos> found = EveryLayer.positions(((CountOnEveryLayerPlacement) m).count, ctx, random, pos, reads);
                for (int k = 0, n = found.size(); k < n; k++) {
                    walk(i + 1, found.get(k));
                }
            } else if (m instanceof PlacementFilter && GenericModifiers.filters()) {
                // any filter (vanilla's untranscribed ones, any mod's): getPositions is the final shouldPlace ? pos : nothing
                FeatureStats.PLACEMENTS_GENERIC_FILTERS.increment();
                if (((PlacementFilterInvoker) m).ga2$shouldPlace(ctx, random, pos)) {
                    walk(i + 1, pos);
                }
            } else if (m instanceof RepeatingPlacement && GenericModifiers.repeats(cls)) {
                // vanilla's getPositions repeats the same position count(...) times
                FeatureStats.PLACEMENTS_GENERIC_REPEATS.increment();
                int n = ((RepeatingPlacementInvoker) m).ga2$count(random, pos);
                for (int k = 0; k < n; k++) {
                    walk(i + 1, pos);
                }
            } else {
                FeatureStats.PLACEMENTS_GENERIC_MODIFIERS.increment();
                FeatureStats.genericModifier(cls);
                try (Stream<BlockPos> positions = m.getPositions(ctx, random, pos)) {
                    if (positions != null) {
                        positions.sequential().forEach(next(i + 1));
                    }
                }
            }
        }

        /** The region's in-place reads when the layer search may use them ({@link EveryLayer}), else null (vanilla's own search). */
        private RegionReads layerReads() {
            if (!FeaturesCompat.placementLayersAllowed() || !(ctx.getLevel() instanceof Ga2Region region)) {
                return null;
            }
            return region.ga2$reads();
        }

        /** 0 not known yet, 1 every biome of the region has the top feature, 2 not (or no zoom). */
        private int allBiomesHave;
        private BiomeZoom zoom;

        private boolean allRegionBiomesHave(PlacedFeature top) {
            if (!BIOME_SET || !(ctx.getLevel() instanceof Ga2Region region)) {
                return false;
            }
            zoom = region.ga2$zoom();
            Holder<Biome>[] biomes = zoom == null ? null : region.ga2$zoomBiomes();
            if (biomes == null || biomes.length == 0) {
                return false;
            }
            for (Holder<Biome> biome : biomes) {
                if (!ctx.generator().getBiomeGenerationSettings(biome).hasFeature(top)) {
                    return false;
                }
            }
            return true;
        }

        /** Where {@link #biomeHasFeature} asks the level for a biome (a lookup reads the position's coordinates only). */
        private final BlockPos.MutableBlockPos biomePos = new BlockPos.MutableBlockPos();

        /** Exact {@code BiomeFilter.shouldPlace}, with the biome's answer remembered by holder identity for this placement. */
        private boolean biomeHasFeature(int x, int y, int z) {
            PlacedFeature top = ctx.topFeature()
                .orElseThrow(() -> new IllegalStateException("Tried to biome check an unregistered feature, or a feature that should not restrict the biome"));
            if (allBiomesHave == 0) {
                allBiomesHave = allRegionBiomesHave(top) ? 1 : 2;
            }
            BlockPos pos = biomePos.set(x, y, z);
            if (allBiomesHave == 1 && zoom.owner() == ctx.getLevel() && zoom.covers(x, y, z)) {
                // every biome the lookup could answer has the feature
                if (FeatureStats.DETAILED) {
                    FeatureStats.BIOME_SET_HITS.increment();
                }
                if (VERIFY_BIOME_SET.sample()) {
                    Holder<Biome> real = ctx.getLevel().getBiome(pos);
                    VERIFY_BIOME_SET.result(ctx.generator().getBiomeGenerationSettings(real).hasFeature(top), pos.immutable(), "true for " + HolderNames.name(real), false);
                }
                return true;
            }
            Holder<Biome> biome = ctx.getLevel().getBiome(pos);
            if (biome == memoBiome0) {
                if (FeatureStats.DETAILED) {
                    FeatureStats.BIOME_MEMO_HITS.increment();
                }
                return memoResult0;
            }
            if (biome == memoBiome1) {
                if (FeatureStats.DETAILED) {
                    FeatureStats.BIOME_MEMO_HITS.increment();
                }
                return memoResult1;
            }
            boolean result = ctx.generator().getBiomeGenerationSettings(biome).hasFeature(top);
            memoBiome1 = memoBiome0;
            memoResult1 = memoResult0;
            memoBiome0 = biome;
            memoResult0 = result;
            return result;
        }
    }
}
