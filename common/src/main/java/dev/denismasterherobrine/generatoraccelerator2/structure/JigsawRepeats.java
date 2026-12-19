package dev.denismasterherobrine.generatoraccelerator2.structure;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.pools.FeaturePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.LegacySinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

/**
 * Repeated candidates in jigsaw assembly ({@code JigsawPlacement.Placer.tryPlacingChildren}).
 *
 * <p>For each jigsaw block of a piece, vanilla tries the candidates of the block's pool in a shuffled list. The list holds every pool
 * element once per weight, so most elements come up several times. A candidate that places a piece ends the search for that jigsaw
 * block. So when an element comes up again for the same jigsaw block, its earlier try placed nothing. Nothing the try reads has
 * changed since: the free space changes only when a piece is placed, and the heights it asks the generator are the same. The try
 * fails again. Its only effect is on the assembly's random: the rotation shuffle, then for each rotation the shuffle of the
 * element's jigsaw blocks. GA2 makes those draws and leaves out the rest of the try. The pieces and the random's state are vanilla's.
 *
 * <p>Only for the element types whose jigsaw blocks and bounding boxes depend on the template and the rotation alone: single,
 * legacy single and feature elements. Their draws are recorded once per assembly and element with a random that notes the bounds
 * asked. They must be the shuffle of the returned list ({@code nextInt(n)} down to {@code nextInt(2)}). Other mods' element types
 * are tried again as in vanilla.
 *
 * <p>{@code -Dgeneratoraccelerator2.jigsawRepeats=false} tries every repeat. The repeats are still counted, so the report shows what
 * the skip would leave out. {@code -Dgeneratoraccelerator2.verify.jigsawRepeats=N} tries every N-th repeat for real and checks that
 * it places nothing.
 */
public final class JigsawRepeats {
    private JigsawRepeats() {}

    public static final boolean ENABLED = !"false".equals(System.getProperty("generatoraccelerator2.jigsawRepeats"));
    private static final int VERIFY_EVERY = Integer.getInteger("generatoraccelerator2.verify.jigsawRepeats", 0);
    private static final HookTargets.Hook HOOK = HookTargets.hook(HookTargets.STRUCTURE_JIGSAW_REPEATS);
    /** Draws of an element type that is not handled, or whose draws are not a shuffle. */
    private static final int[][] UNUSABLE = new int[0][];

    /** Set when a verified repeat placed a piece. The skip stays off for the rest of the run. */
    private static volatile boolean broken;

    /** Calls of {@code tryPlacingChildren} and the time spent in them. */
    public static final LongAdder EXPANSIONS = new LongAdder(), NANOS = new LongAdder();
    /** Candidates tried, repeats of a candidate that failed, repeats left out, repeats of other element types. */
    public static final LongAdder CANDIDATES = new LongAdder(), REPEATS = new LongAdder(), SKIPPED = new LongAdder(), OTHER_TYPES = new LongAdder();
    /** Repeats tried for real to verify the rule, and those that placed a piece. */
    public static final LongAdder VERIFIED = new LongAdder(), DIFFERING = new LongAdder();
    private static final AtomicLong VERIFY_COUNTER = new AtomicLong();

    public static boolean on() {
        return ENABLED && !broken && HOOK.allowed();
    }

    /** One assembly's state. A placer works on one thread. */
    public static final class Tracker {
        /** The jigsaw block whose candidates are being tried. */
        private Object parent;
        /** The elements tried for it, by identity. */
        private Object[] tried = new Object[16];
        private int count;
        private Reference2ObjectOpenHashMap<StructurePoolElement, int[][]> draws;
        /** A repeat tried for real to verify it, and the piece count before its try. */
        private StructurePoolElement checking;
        private int piecesBefore;
        private long started;

        /** At the start of {@code tryPlacingChildren}. */
        public void expansionStart() {
            this.started = System.nanoTime();
        }

        /** At the end of {@code tryPlacingChildren}. */
        public void expansionEnd(List<?> pieces) {
            NANOS.add(System.nanoTime() - this.started);
            EXPANSIONS.increment();
            check(pieces);
        }

        /**
         * At the rotation shuffle of {@code element}'s try for {@code jigsaw}. Returns the draws to replay when the try is a repeat
         * that is left out, else null.
         */
        public int[][] repeat(Object jigsaw, StructurePoolElement element, StructureTemplateManager manager, List<?> pieces) {
            check(pieces);
            CANDIDATES.increment();
            if (jigsaw != this.parent) {
                this.parent = jigsaw;
                Arrays.fill(this.tried, 0, this.count, null);
                this.count = 0;
            }
            if (firstTry(element)) {
                return null;
            }
            REPEATS.increment();
            if (!on()) {
                return null;
            }
            int[][] d = drawsOf(element, manager);
            if (d == UNUSABLE) {
                OTHER_TYPES.increment();
                return null;
            }
            if (VERIFY_EVERY > 0 && VERIFY_COUNTER.incrementAndGet() % VERIFY_EVERY == 0) {
                this.checking = element;
                this.piecesBefore = pieces.size();
                return null;
            }
            SKIPPED.increment();
            return d;
        }

        private boolean firstTry(Object element) {
            for (int i = 0; i < this.count; i++) {
                if (this.tried[i] == element) {
                    return false;
                }
            }
            if (this.count == this.tried.length) {
                this.tried = Arrays.copyOf(this.tried, this.count * 2);
            }
            this.tried[this.count++] = element;
            return true;
        }

        private int[][] drawsOf(StructurePoolElement element, StructureTemplateManager manager) {
            if (this.draws == null) {
                this.draws = new Reference2ObjectOpenHashMap<>();
            }
            int[][] d = this.draws.get(element);
            if (d == null) {
                d = record(element, manager);
                this.draws.put(element, d);
            }
            return d;
        }

        /** A repeat tried for real must not have placed a piece. Checked at the next shuffle or at the end of the expansion. */
        private void check(List<?> pieces) {
            StructurePoolElement element = this.checking;
            if (element == null) {
                return;
            }
            this.checking = null;
            VERIFIED.increment();
            if (pieces.size() > this.piecesBefore && pieces.get(this.piecesBefore) instanceof PoolElementStructurePiece piece && piece.getElement() == element) {
                DIFFERING.increment();
                broken = true;
                Ga2Log.get("Verify").warn("jigsaw repeat mismatch at {}: a repeat of {} placed a piece -> repeats off", piece.getPosition(), element);
            }
        }
    }

    /**
     * The draws of {@code element}'s jigsaw block shuffle per rotation, or {@link #UNUSABLE}. Recorded at {@code BlockPos.ZERO}, where
     * the assembly asks.
     */
    static int[][] record(StructurePoolElement element, StructureTemplateManager manager) {
        Class<?> type = element.getClass();
        if (type != SinglePoolElement.class && type != LegacySinglePoolElement.class && type != FeaturePoolElement.class) {
            return UNUSABLE;
        }
        int[][] out = new int[Rotation.values().length][];
        try {
            for (Rotation rotation : Rotation.values()) {
                Recorder recorder = new Recorder();
                List<?> blocks = element.getShuffledJigsawBlocks(manager, BlockPos.ZERO, rotation, recorder);
                if (!recorder.isShuffleOf(blocks.size())) {
                    return UNUSABLE;
                }
                out[rotation.ordinal()] = recorder.bounds();
            }
        } catch (RuntimeException e) {
            // the real try runs and fails or throws as in vanilla
            return UNUSABLE;
        }
        return out;
    }

    /** The draws of a left-out try after its rotation shuffle: each rotation's jigsaw block shuffle, in the shuffled order. */
    public static void replay(RandomSource random, List<Rotation> rotations, int[][] draws) {
        for (Rotation rotation : rotations) {
            for (int bound : draws[rotation.ordinal()]) {
                random.nextInt(bound);
            }
        }
    }

    public static String stats() {
        long candidates = CANDIDATES.sum();
        long repeats = REPEATS.sum();
        long skipped = SKIPPED.sum();
        long expansions = EXPANSIONS.sum();
        String state = !ENABLED ? " (off by -Dgeneratoraccelerator2.jigsawRepeats=false)"
            : broken ? " (off: a verified repeat placed a piece)"
            : HookTargets.inspected(HookTargets.STRUCTURE_JIGSAW_REPEATS) && !HookTargets.allowed(HookTargets.STRUCTURE_JIGSAW_REPEATS)
                ? " (off: " + HookTargets.foreign(HookTargets.STRUCTURE_JIGSAW_REPEATS) + " change it)" : "";
        long verified = VERIFIED.sum();
        return String.format(Locale.ROOT, "jigsaw assembly: pieces expanded %,d in %.1f ms (%.1f us each); candidates tried %,d, repeats of a failed "
                + "candidate %,d (%.1f%%), left out %,d, other mods' element types tried again %,d",
            expansions, NANOS.sum() / 1e6, expansions == 0 ? 0.0 : NANOS.sum() / 1e3 / expansions, candidates, repeats,
            candidates == 0 ? 0.0 : 100.0 * repeats / candidates, skipped, OTHER_TYPES.sum())
            + state + (verified > 0 ? "; verified " + verified + ", differing " + DIFFERING.sum() : "");
    }

    /** A random that notes the bound of each {@code nextInt(bound)} and returns 0. Any other draw makes the record unusable. */
    static final class Recorder implements RandomSource {
        private int[] bounds = new int[8];
        private int size;
        private boolean other;

        int[] bounds() {
            return Arrays.copyOf(this.bounds, this.size);
        }

        /** True when the draws were {@code Util.shuffle}'s for a list of {@code n}: {@code nextInt(n)}, {@code nextInt(n - 1)}, down to {@code nextInt(2)}. */
        boolean isShuffleOf(int n) {
            if (this.other || this.size != Math.max(0, n - 1)) {
                return false;
            }
            for (int i = 0; i < this.size; i++) {
                if (this.bounds[i] != n - i) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public int nextInt(int bound) {
            if (bound <= 0) {
                this.other = true;
                return 0;
            }
            if (this.size == this.bounds.length) {
                this.bounds = Arrays.copyOf(this.bounds, this.size * 2);
            }
            this.bounds[this.size++] = bound;
            return 0;
        }

        @Override
        public RandomSource fork() {
            this.other = true;
            return this;
        }

        @Override
        public PositionalRandomFactory forkPositional() {
            this.other = true;
            throw new UnsupportedOperationException("recording a jigsaw block shuffle");
        }

        @Override
        public void setSeed(long seed) {
            this.other = true;
        }

        @Override
        public int nextInt() {
            this.other = true;
            return 0;
        }

        @Override
        public long nextLong() {
            this.other = true;
            return 0L;
        }

        @Override
        public boolean nextBoolean() {
            this.other = true;
            return false;
        }

        @Override
        public float nextFloat() {
            this.other = true;
            return 0.0F;
        }

        @Override
        public double nextDouble() {
            this.other = true;
            return 0.0D;
        }

        @Override
        public double nextGaussian() {
            this.other = true;
            return 0.0D;
        }
    }
}
