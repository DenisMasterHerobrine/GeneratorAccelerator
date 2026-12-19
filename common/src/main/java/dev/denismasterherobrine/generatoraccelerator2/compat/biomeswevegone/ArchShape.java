package dev.denismasterherobrine.generatoraccelerator2.compat.biomeswevegone;

import dev.denismasterherobrine.generatoraccelerator2.chunkio.VerifyCounter;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.synth.ImprovedNoise;

/**
 * Oh The Biomes We've Gone's arches ({@code ArchStructure.generate}). An arch is a row of noisy balls of radius 10 to 30. The mod
 * has one piece per chunk the arch crosses, and every piece runs through every ball of the whole arch: each block of the ball's
 * cube is tested against the piece's box and the ball. Where arches are common that was 56% of the workers' time.
 *
 * <p>This class visits the same blocks in the same order, with the loops limited to the ball and the box. The noise only moves the
 * ball's surface between half the radius and the radius, so blocks within half the radius are taken without it. The noise's
 * table depends on the arch's seed alone and is kept for the thread's last arch.
 *
 * <p>Applies only to the code it was written against ({@link BiomesWeveGoneMixins#archShapeKnown}, by fingerprint), while no other
 * mod changes the method (hook {@code biomeswevegone.arches}). {@code -Dgeneratoraccelerator2.arches=false} turns it off.
 * {@code -Dgeneratoraccelerator2.verify.arches=N} compares every N-th ball with the mod's loop.
 */
public final class ArchShape {
    private static final boolean ENABLED = !"false".equals(System.getProperty("generatoraccelerator2.arches"));
    private static final HookTargets.Hook HOOK = HookTargets.hook(HookTargets.BWG_ARCHES);
    private static final VerifyCounter VERIFY = new VerifyCounter("arches");
    /** Larger balls are left to the mod, so the squares below stay far inside an int. */
    private static final int MAX_RADIUS = 1024;

    /** Balls done here, and those whose cube does not reach the piece's box. */
    public static final LongAdder BALLS = new LongAdder(), OUT_OF_REACH = new LongAdder();

    private ArchShape() {}

    private static final class LastNoise {
        long seed;
        ImprovedNoise noise;

        ImprovedNoise of(long seed) {
            if (this.noise == null || this.seed != seed) {
                this.noise = new ImprovedNoise(new XoroshiroRandomSource(seed));
                this.seed = seed;
            }
            return this.noise;
        }
    }

    private static final ThreadLocal<LastNoise> NOISE = ThreadLocal.withInitial(LastNoise::new);

    /** {@code ArchStructure.generate}. False when the mod's own loop is to run, with nothing done yet. */
    public static boolean generate(long seed, double thickness, double frequency, BlockPos center, BoundingBox area, Consumer<BlockPos> action) {
        if (!ENABLED || !HOOK.allowed() || !fits(thickness)) {
            return false;
        }
        if (VERIFY.sample()) {
            verify(seed, thickness, frequency, center, area);
        }
        ball(seed, (int) thickness, frequency, center, area, action);
        return true;
    }

    /** A whole radius. The mod steps by 1 from minus the radius and cuts the offsets to ints, so a fraction changes which blocks it visits. */
    static boolean fits(double thickness) {
        return thickness >= 0 && thickness <= MAX_RADIUS && thickness == (int) thickness;
    }

    static void ball(long seed, int radius, double frequency, BlockPos center, BoundingBox area, Consumer<BlockPos> action) {
        BALLS.increment();
        int cx = center.getX(), cy = center.getY(), cz = center.getZ();
        int x0 = -radius, x1 = radius, y0 = -radius, y1 = radius, z0 = -radius, z1 = radius;
        if (!area.equals(BoundingBox.infinite())) {
            if (!area.inflatedBy(radius + 1).isInside(center)) {
                OUT_OF_REACH.increment();
                return;
            }
            x0 = from(area.minX(), cx, radius);
            x1 = to(area.maxX(), cx, radius);
            y0 = from(area.minY(), cy, radius);
            y1 = to(area.maxY(), cy, radius);
            z0 = from(area.minZ(), cz, radius);
            z1 = to(area.maxZ(), cz, radius);
        }
        ImprovedNoise noise = null;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int outer = radius * radius;
        double inner = radius * 0.5;
        double core = Mth.square(inner);
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                int xy = x * x + y * y;
                if (xy >= outer) {
                    continue;
                }
                int reach = reach(outer - xy);
                int last = Math.min(z1, reach);
                for (int z = Math.max(z0, -reach); z <= last; z++) {
                    int distance = xy + z * z;
                    if (distance >= core) {
                        if (noise == null) {
                            noise = NOISE.get().of(seed);
                        }
                        double sample = (noise.noise((cx + x) * frequency, (cy + y) * frequency, (cz + z) * frequency) + 1.0) * 0.5;
                        if (distance >= Mth.square(Mth.clampedLerp(inner, radius, sample))) {
                            continue;
                        }
                    }
                    // the caller may have moved the position, as with the mod's
                    action.accept(pos.set(cx + x, cy + y, cz + z));
                }
            }
        }
    }

    private static int from(int min, int center, int radius) {
        return (int) Math.max(-radius, Math.min(radius + 1, (long) min - center));
    }

    private static int to(int max, int center, int radius) {
        return (int) Math.max(-radius - 1, Math.min(radius, (long) max - center));
    }

    /** The largest z with {@code z * z < limit}, for a positive limit. */
    static int reach(int limit) {
        int z = (int) Math.sqrt(limit - 1);
        while (z * z >= limit) {
            z--;
        }
        while ((z + 1) * (z + 1) < limit) {
            z++;
        }
        return z;
    }

    private static void verify(long seed, double thickness, double frequency, BlockPos center, BoundingBox area) {
        LongArrayList expected = new LongArrayList(), got = new LongArrayList();
        modsLoop(seed, thickness, frequency, center, area, p -> expected.add(p.asLong()));
        ball(seed, (int) thickness, frequency, center, area, p -> got.add(p.asLong()));
        VERIFY.result(expected.equals(got), center, expected.size() + " blocks", got.size() + " blocks or another order");
    }

    /** The mod's own loop (2.6.3), for the check and the test. */
    static void modsLoop(long seed, double thickness, double frequency, BlockPos center, BoundingBox area, Consumer<BlockPos> action) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        ImprovedNoise noise = new ImprovedNoise(new XoroshiroRandomSource(seed));
        boolean everywhere = area.equals(BoundingBox.infinite());
        if (!everywhere && !area.inflatedBy((int) thickness + 1).isInside(center)) {
            return;
        }
        for (double x = -thickness; x <= thickness; x++) {
            for (double y = -thickness; y <= thickness; y++) {
                for (double z = -thickness; z <= thickness; z++) {
                    pos.setWithOffset(center, (int) x, (int) y, (int) z);
                    if ((everywhere || area.isInside(pos)) && center.distSqr(pos) < Mth.square(thickness)) {
                        double sample = (noise.noise(pos.getX() * frequency, pos.getY() * frequency, pos.getZ() * frequency) + 1.0) * 0.5;
                        if (center.distSqr(pos) < Mth.square(Mth.clampedLerp(thickness * 0.5, thickness, sample))) {
                            action.accept(pos);
                        }
                    }
                }
            }
        }
    }
}
