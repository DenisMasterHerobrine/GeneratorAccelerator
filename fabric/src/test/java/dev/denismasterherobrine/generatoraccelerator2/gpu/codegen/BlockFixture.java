package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static org.junit.jupiter.api.Assertions.*;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.beardifier.EnhancedBeard;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.BeardKernel;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.minecraft.util.Mth;

/** Independent FP64 block oracle over distinct flat, hoist and corner inputs, with intentionally unsupported producer children. */
public final class BlockFixture {
    /** Dimension and square region geometry in blocks/chunks/corner elements. */
    public static final int HEIGHT = 16, MIN_Y = -16, CW = 4, CH = 8, SIDE = 2, BX = -48, BZ = -32, NQ = SIDE * 4 + 1, NCZ = SIDE * 4 + 1, NCY = HEIGHT / CH + 1;

    /** Prevents construction of a static fixture. */
    private BlockFixture() {}

    /**
     * Holds graph settings, independent producers and expected outputs.
     * @param plan immutable block plan
     * @param listed shuffled active region chunk indices
     * @param flat flat input plane
     * @param corners shared or per-chunk corner plane
     * @param hoist interleaved block-column values
     * @param expected expected decided bytes
     * @param density region-indexed density output with untouched sentinel positions
     * @param pieces packed structure pieces
     * @param index per-listed-chunk structure metadata
     * @param kernel vanilla Gaussian table
     * @param enhanced packed enhanced adaptation table
     */
    public record Data(GpuBlockPlan plan, int[] listed, double[] flat, double[] corners, double[] hoist, byte[] expected, double[] density,
                       int[] pieces, int[] index, float[] kernel, int[] enhanced) {}

    /**
     * Builds a deterministic producer-buffer oracle whose density evaluation uses vanilla nested lerps.
     * @param perChunk whether each listed chunk has its own corner plane
     * @return plan, input buffers and independently evaluated output
     */
    public static Data create(boolean perChunk) {
        Node unsupported = new Node.StaticCall("unavailable/Producer", "only", "()D", List.of());
        Node.Marker interpolator = new Node.Marker(Node.MarkerType.INTERPOLATED, unsupported, null, -1, 1);
        Node.Marker flat = new Node.Marker(Node.MarkerType.FLAT_CACHE, unsupported, null, -1, 1);
        Node hoisted = new Node.Noise(-1, 1.0, 0.0, 1.0);
        Node root = new Node.Ap2(Node.Ap2Type.ADD, new Node.Ap2(Node.Ap2Type.ADD, interpolator, flat, -100, 100), hoisted, -100, 100);
        var emitter = new ClEmitter(ClEmitter.Prec.F64, true, List.of(), List.of(), List.of(interpolator), root, Map.of(), CW, CH, MIN_Y, HEIGHT, 4);
        emitter.aquifers = false; emitter.veins = false; emitter.perChunkCorners = perChunk;
        var region = new GpuGraphPlan(List.of(flat), List.of(), List.of(unsupported), List.of(hoisted), CW, CH, MIN_Y);
        var plan = new GpuBlockPlan(region, emitter);
        int[] listed = {3, 0};
        double[] flats = new double[NQ * NQ], hoists = new double[SIDE * 16 * SIDE * 16];
        for (int i = 0; i < flats.length; i++) flats[i] = (i % 7 - 3) * 0.125;
        for (int i = 0; i < hoists.length; i++) hoists[i] = (i % 11 - 5) * 0.0625;
        int width = 16 / CW + 1;
        double[] corners = new double[(perChunk ? listed.length * width * width : NCZ * NCZ) * NCY];
        for (int i = 0; i < corners.length; i++) corners[i] = ((i * 17) % 31 - 15) * 0.0625;
        byte[] expected = new byte[listed.length * 256 * HEIGHT];
        double[] density = new double[SIDE * SIDE * 256 * HEIGHT + 3]; Arrays.fill(density, 999);
        for (int li = 0; li < listed.length; li++) for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) for (int y = 0; y < HEIGHT; y++) {
            int rx = listed[li] / SIDE * 16 + x, rz = listed[li] % SIDE * 16 + z;
            int sx = (perChunk ? width : NCZ) * NCY, sz = NCY;
            int at = perChunk ? li * width * width * NCY + ((x / CW) * width + z / CW) * NCY + y / CH
                : ((rx / CW) * NCZ + rz / CW) * NCY + y / CH;
            double dx = (double) (x % CW) / CW, dy = (double) (y % CH) / CH, dz = (double) (z % CW) / CW;
            double d = Mth.lerp(dz, Mth.lerp(dy, Mth.lerp(dx, corners[at], corners[at + sx]), Mth.lerp(dx, corners[at + 1], corners[at + sx + 1])),
                Mth.lerp(dy, Mth.lerp(dx, corners[at + sz], corners[at + sx + sz]), Mth.lerp(dx, corners[at + sz + 1], corners[at + sx + sz + 1])));
            d = (d + flats[(rx >> 2) * NQ + (rz >> 2)]) + hoists[rx * SIDE * 16 + rz];
            expected[li * 256 * HEIGHT + (x * 16 + z) * HEIGHT + y] = (byte) (d > 0.0 ? 1 : 2);
            density[listed[li] * 256 * HEIGHT + (x * 16 + z) * HEIGHT + y] = d;
        }
        return new Data(plan, listed, flats, corners, hoists, expected, density, new int[1], new int[listed.length * 8], new float[24 * 24 * 24], new int[1]);
    }

    /**
     * Builds a YUNG override fixture whose final density is -1 whether or not the lazy graph branch reaches the beardifier.
     * The independent object oracle determines the mask; the generated helper must record actual evaluation, not mere reachability.
     * @param reached whether the selected branch evaluates the beardifier
     * @return complete block fixture with synthetic enhanced data and independently expected replacement ids
     */
    public static Data createOverride(boolean reached) {
        Data base = create(true);
        Node beard = new Node.Beardifier(null, -100, 100);
        Node called = new Node.RangeChoice(beard, -1000, 1000, new Node.Const(-1), new Node.Const(-1), -1, -1);
        Node root = new Node.RangeChoice(new Node.Const(reached ? 0 : 1), 0, 0.5, called, new Node.Const(-1), -1, -1);
        var emitter = new ClEmitter(ClEmitter.Prec.F64, true, List.of(), List.of(), List.of(), root, Map.of(), CW, CH, MIN_Y, HEIGHT, 4);
        emitter.aquifers = false; emitter.veins = false; emitter.perChunkCorners = true;
        var plan = new GpuBlockPlan(base.plan().region, emitter);
        float[] gaussian = new float[8]; Arrays.fill(gaussian, 1.0f);
        var adaptation = new EnhancedBeard.Adaptation(EnhancedBeard.Kind.YUNG, 2, gaussian, 1, 1, false, false, false,
            EnhancedBeard.OVERRIDE_REPLACE, net.minecraft.world.level.block.Blocks.TUFF.defaultBlockState());
        var piece = new EnhancedBeard.Piece(BX, MIN_Y, BZ, BX + SIDE * 16, MIN_Y + HEIGHT, BZ + SIDE * 16, adaptation);
        var object = new EnhancedBeard.Chunk(EnhancedBeard.Kind.YUNG, List.of(piece), List.of(), adaptation);
        var table = new EnhancedBeard.Table(); int[] entry = EnhancedBeard.entries(object, table), enhanced = table.pack(a -> 9);
        int[] pieces = new int[base.listed().length * 8], index = new int[base.listed().length * 8];
        for (int li = 0; li < base.listed().length; li++) {
            System.arraycopy(entry, 0, pieces, li * 8, 8); index[li * 8] = li; index[li * 8 + 4] = 1; index[li * 8 + 5] = 9;
        }
        byte[] expected = new byte[base.expected().length];
        double[] density = new double[base.density().length]; Arrays.fill(density, 999);
        for (int li = 0; li < base.listed().length; li++) for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) for (int y = 0; y < HEIGHT; y++) {
            int bx = BX + base.listed()[li] / SIDE * 16 + x, bz = BZ + base.listed()[li] % SIDE * 16 + z;
            boolean[] marked = new boolean[1]; EnhancedBeard.density(object, bx, MIN_Y + y, bz, marked);
            assertTrue(marked[0], "Fixture piece must cover every output block");
            assertEquals(1, BeardKernel.overrides(pieces, index, enhanced, li, bx, MIN_Y + y, bz));
            expected[li * 256 * HEIGHT + (x * 16 + z) * HEIGHT + y] = (byte) (reached && marked[0] ? 9 : 2);
            density[base.listed()[li] * 256 * HEIGHT + (x * 16 + z) * HEIGHT + y] = -1;
        }
        assertEquals(0, BeardKernel.overrides(pieces, index, enhanced, 0, BX - 100, MIN_Y, BZ));
        return new Data(plan, base.listed(), base.flat(), base.corners(), base.hoist(), expected, density, pieces, index, base.kernel(), enhanced);
    }

    /**
     * Checks bit-exact decided bytes, densities, unlisted chunks and padded output tails.
     * @param data independent oracle
     * @param actual decided bytes followed by sentinel 99
     * @param density complete region-indexed density probe, including sentinel tails
     */
    public static void verify(Data data, byte[] actual, double[] density) {
        assertArrayEquals(data.expected(), Arrays.copyOf(actual, data.expected().length));
        for (int i = data.expected().length; i < actual.length; i++) assertEquals(99, actual[i]);
        assertEquals(data.density().length, density.length);
        for (int i = 0; i < density.length; i++) assertEquals(Double.doubleToRawLongBits(data.density()[i]), Double.doubleToRawLongBits(density[i]), "density " + i);
    }

    /**
     * Creates a shuffled capacity-sized cell list; every valid cell occurs exactly once.
     * @return all 64 cells of this fixture, in a nontrivial permutation
     */
    public static int[] recheckCells() {
        int count = 2 * (16 / CW) * (16 / CW) * (HEIGHT / CH);
        int[] cells = new int[count];
        for (int i = 0; i < count; i++) cells[i] = (i * 13 + count - 1) % count;
        return cells;
    }

    /**
     * Checks that only blocks belonging to active listed cells changed, including when the reported count exceeds capacity.
     * @param data complete block oracle
     * @param actual decided bytes followed by sentinel 99
     * @param cells sparse cell permutation
     * @param active reported active count
     */
    public static void verifySparse(Data data, byte[] actual, int[] cells, int active) {
        boolean[] selected = new boolean[cells.length];
        for (int k = 0; k < Math.min(active, cells.length); k++) selected[cells[k]] = true;
        for (int li = 0; li < data.listed().length; li++) for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) for (int y = 0; y < HEIGHT; y++) {
            int cell = ((li * (16 / CW) + x / CW) * (16 / CW) + z / CW) * (HEIGHT / CH) + y / CH;
            int index = li * 256 * HEIGHT + (x * 16 + z) * HEIGHT + y;
            assertEquals(selected[cell] ? data.expected()[index] : 99, actual[index], "sparse block " + index);
        }
        for (int i = data.expected().length; i < actual.length; i++) assertEquals(99, actual[i]);
    }
}
