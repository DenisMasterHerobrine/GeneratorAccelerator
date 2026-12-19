package dev.denismasterherobrine.generatoraccelerator2.structure;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * The free space of a jigsaw assembly ({@code JigsawPlacement.Placer.tryPlacingChildren}).
 *
 * <p>Vanilla keeps the space where pieces may still go as one {@code VoxelShape}. Each placed piece is cut out of it, which builds a new
 * shape with every edge of every piece placed so far as a grid line. The shape of a village grows to some hundred thousand cells, and
 * each further piece copies all of them. GA2 leaves the first shape as it is and keeps the placed boxes in a list. A candidate fits when
 * it overlaps none of the boxes and lies inside the first shape, which vanilla's own test still answers.
 *
 * <p>Exact: the free space is the first shape without the boxes, so a candidate lies inside it exactly when it lies inside the first
 * shape and meets no box. Every box has whole coordinates, and the candidate vanilla tests is the piece's box a quarter block smaller
 * on each side. No two edges come close enough for the shapes' rounding to matter.
 *
 * <p>Only for boxes made by the method itself. Anything else that asks gets the real shape, cut the way vanilla does.
 * {@code -Dgeneratoraccelerator2.jigsawSpace=false} turns it off. {@code -Dgeneratoraccelerator2.verify.jigsawSpace=true} keeps the real
 * shape as well and compares every answer.
 */
public final class JigsawSpace {
    private JigsawSpace() {}

    /** Not final so the exactness test can compare both ways. */
    public static boolean ENABLED = !"false".equals(System.getProperty("generatoraccelerator2.jigsawSpace"));
    private static final boolean VERIFY = Boolean.getBoolean("generatoraccelerator2.verify.jigsawSpace");
    private static final HookTargets.Hook HOOK = HookTargets.hook(HookTargets.STRUCTURE_JIGSAW_SPACE);

    /** Set when a verified answer differed. The real shapes are used for the rest of the run. */
    private static volatile boolean broken;

    /** Boxes cut out of a space without a new shape, candidates tested, those that met a box, and answers compared with the real shape's. */
    public static final LongAdder TAKEN = new LongAdder();
    public static final LongAdder TESTED = new LongAdder();
    public static final LongAdder MET = new LongAdder();
    public static final LongAdder VERIFIED = new LongAdder();
    public static final LongAdder DIFFERING = new LongAdder();

    public static boolean on() {
        return ENABLED && !broken && HOOK.allowed();
    }

    /** The boxes cut out of one first shape, six values each. */
    private static final class Cut {
        private double[] boxes = new double[6 * 16];
        private int size;
        /** The real shape, while answers are compared. */
        private VoxelShape real;

        private void add(AABB box) {
            if (this.size == this.boxes.length) {
                this.boxes = Arrays.copyOf(this.boxes, this.size * 2);
            }
            double[] b = this.boxes;
            int i = this.size;
            b[i] = box.minX;
            b[i + 1] = box.minY;
            b[i + 2] = box.minZ;
            b[i + 3] = box.maxX;
            b[i + 4] = box.maxY;
            b[i + 5] = box.maxZ;
            this.size = i + 6;
        }

        /** The newest boxes come first. A candidate mostly meets the pieces near the one it would join. */
        private boolean meets(AABB box) {
            double[] b = this.boxes;
            for (int i = this.size - 6; i >= 0; i -= 6) {
                if (box.minX < b[i + 3] && box.maxX > b[i] && box.minZ < b[i + 5] && box.maxZ > b[i + 2] && box.minY < b[i + 4] && box.maxY > b[i + 1]) {
                    return true;
                }
            }
            return false;
        }

        /** The space as vanilla would hold it. */
        private VoxelShape shape(VoxelShape first) {
            if (this.real != null) {
                return this.real;
            }
            VoxelShape shape = first;
            double[] b = this.boxes;
            for (int i = 0; i < this.size; i += 6) {
                shape = Shapes.joinUnoptimized(shape, Shapes.create(new AABB(b[i], b[i + 1], b[i + 2], b[i + 3], b[i + 4], b[i + 5])), BooleanOp.ONLY_FIRST);
            }
            return shape;
        }
    }

    /** The spaces of one assembly. A placer works on one thread. */
    public static final class Spaces {
        /** By first shape, by identity: the space around all pieces, and the inside of each piece that has children inside. */
        private final Reference2ObjectOpenHashMap<VoxelShape, Cut> cuts = new Reference2ObjectOpenHashMap<>();
        /** The last box the method made a shape of. */
        private AABB madeFrom;
        private VoxelShape made;
        /** The space of the last test. A box is cut out of the space it was tested in. */
        private VoxelShape testedIn;

        /** {@code Shapes.create(box)} gave {@code shape}. */
        public void made(AABB box, VoxelShape shape) {
            this.madeFrom = box;
            this.made = shape;
        }

        /** {@code Shapes.joinIsNotEmpty(free, piece, op)}. */
        public boolean test(VoxelShape free, VoxelShape piece, BooleanOp op, Operation<Boolean> original) {
            this.testedIn = free;
            Cut cut = this.cuts.get(free);
            if (cut == null) {
                return original.call(free, piece, op);
            }
            if (!on() || op != BooleanOp.ONLY_SECOND || piece != this.made || piece.isEmpty()) {
                return original.call(cut.shape(free), piece, op);
            }
            TESTED.increment();
            boolean sticksOut = cut.meets(this.madeFrom);
            if (sticksOut) {
                MET.increment();
            } else {
                sticksOut = original.call(free, piece, op);
            }
            if (cut.real != null) {
                VERIFIED.increment();
                boolean real = original.call(cut.real, piece, op);
                if (real != sticksOut) {
                    DIFFERING.increment();
                    broken = true;
                    Ga2Log.get("Verify").warn("jigsaw space mismatch for the box {}: free by boxes {}, by the real shape {} -> real shapes used", this.madeFrom, !sticksOut, !real);
                    return real;
                }
            }
            return sticksOut;
        }

        /** {@code Shapes.joinUnoptimized(free, piece, op)}: the space's next value. */
        public VoxelShape cut(VoxelShape free, VoxelShape piece, BooleanOp op, Operation<VoxelShape> original) {
            Cut cut = this.cuts.get(free);
            if (!on() || op != BooleanOp.ONLY_FIRST || piece != this.made || piece.isEmpty() || free != this.testedIn) {
                return original.call(cut == null ? free : cut.shape(free), piece, op);
            }
            if (cut == null) {
                cut = new Cut();
                cut.real = VERIFY ? free : null;
                this.cuts.put(free, cut);
            }
            if (cut.real != null) {
                cut.real = original.call(cut.real, piece, op);
            }
            cut.add(this.madeFrom);
            TAKEN.increment();
            return free;
        }
    }

    public static String stats() {
        String state = !ENABLED ? " (off by -Dgeneratoraccelerator2.jigsawSpace=false)"
            : broken ? " (off: a verified answer differed)"
            : HookTargets.inspected(HookTargets.STRUCTURE_JIGSAW_SPACE) && !HookTargets.allowed(HookTargets.STRUCTURE_JIGSAW_SPACE)
                ? " (off: " + HookTargets.foreign(HookTargets.STRUCTURE_JIGSAW_SPACE) + " change it)" : "";
        long verified = VERIFIED.sum();
        return String.format(Locale.ROOT, "jigsaw free space by boxes: pieces cut out %,d, candidates tested %,d, of them met a placed piece %,d",
            TAKEN.sum(), TESTED.sum(), MET.sum()) + state + (verified > 0 ? "; verified " + verified + ", differing " + DIFFERING.sum() : "");
    }
}
