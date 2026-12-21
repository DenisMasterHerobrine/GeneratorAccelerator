package dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.chunkio.VerifyCounter;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.Reflect;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Aquifer;
import org.slf4j.Logger;

/**
 * Better Caves' cave and cavern layers carved by GA2 ({@link ColumnCarver}). The mod makes about 9 MB of arrays and maps per chunk and asks
 * its noises for all of a layer's carvers in every column. GA2 digs the same blocks in the same order through the mod's own
 * {@code carveBlock}, so liquids, the carving mask and other mods' changes to that method stay as they are. The mod's debug view keeps the
 * mod's own code. Active only while the methods it stands in for have the code it was written against
 * ({@link BetterCavesMixins#carvingKnown}) and no other mod changes them (hook {@code bettercaves.carving}).
 *
 * <p>{@code -Dgeneratoraccelerator2.verify.bettercaves=N}: every N-th layer of a chunk also runs the mod's own code, which then only notes
 * the blocks it would dig. Both lists have to be the same.
 */
public final class CaveCarving {
    private static final Logger LOGGER = Ga2Log.get("Compat");
    private static final HookTargets.Hook HOOK = HookTargets.hook(HookTargets.BETTER_CAVES_CARVING);
    private static final VerifyCounter VERIFY = new VerifyCounter("bettercaves");

    /** Layers of chunks carved here. */
    public static final LongAdder LAYERS = new LongAdder();
    /** Carvers asked for a part of a chunk, and those the mod would have asked. */
    public static final LongAdder CUBES = new LongAdder(), CUBES_OF_THE_MOD = new LongAdder();

    /** {@code INoiseLibrary.GetNoise(x, y, z)}. */
    private static final MethodHandle LIBRARY_NOISE;
    /** {@code FastNoise.GetNoise(x, z)}. */
    private static final MethodHandle REGION_NOISE;
    /** {@code AbstractCarver.carveBlock(config, chunk, pos, liquid, mask, aquifer)}. */
    private static final MethodHandle CARVE_BLOCK;
    private static final boolean READY;

    static {
        MethodHandle library = null, region = null, carve = null;
        try {
            Class<?> noise = type(BetterCavesMixins.NOISE_LIBRARY);
            library = MethodHandles.publicLookup().unreflect(noise.getMethod("GetNoise", float.class, float.class, float.class))
                .asType(MethodType.methodType(float.class, Object.class, float.class, float.class, float.class));
            region = MethodHandles.publicLookup().unreflect(type(BetterCavesMixins.FAST_NOISE).getMethod("GetNoise", float.class, float.class))
                .asType(MethodType.methodType(float.class, Object.class, float.class, float.class));
            Method block = type(BetterCavesMixins.ABSTRACT_CARVER).getDeclaredMethod("carveBlock", type(BetterCavesMixins.CONFIG), ChunkAccess.class,
                BlockPos.class, BlockState.class, CarvingMask.class, Aquifer.class);
            block.setAccessible(true);
            carve = MethodHandles.lookup().unreflect(block).asType(MethodType.methodType(void.class, Object.class, Object.class, ChunkAccess.class,
                BlockPos.class, BlockState.class, CarvingMask.class, Aquifer.class));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.warn("Better Caves' carvers not readable ({}) -> its caves use its own code", e.toString());
        }
        LIBRARY_NOISE = library;
        REGION_NOISE = region;
        CARVE_BLOCK = carve;
        READY = carve != null;
    }

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, CaveCarving.class.getClassLoader());
    }

    /** {@code CarverNoiseRange}: the region noise a carver works at. */
    private record Range(float bottom, float top, float smoothBottom, float smoothTop, Object carver, int topY, ColumnCarver columns) {
        boolean contains(float noise) {
            return this.bottom <= noise && noise < this.top;
        }

        /** {@code getSmoothAmp}. */
        float smoothAmp(float noise) {
            if (this.bottom <= noise && noise <= this.smoothBottom) {
                return (noise - this.bottom) / (this.smoothBottom - this.bottom);
            }
            return this.smoothTop <= noise && noise < this.top ? (noise - this.top) / (this.smoothTop - this.top) : 1.0F;
        }
    }

    /** One thread's arrays. Per carver of the layer: its corners, whether they are asked, and the highest top a column has. */
    private static final class Work {
        final ColumnCarver.Buffers buffers = new ColumnCarver.Buffers();
        ColumnCarver.Corners[] corners = new ColumnCarver.Corners[0];
        boolean[] asked = new boolean[0];
        int[] highest = new int[0];
        /** Per column of the 4x4: its carver (-1 for none), its top and its region noise. */
        final int[] range = new int[16];
        final int[] top = new int[16];
        final float[] noise = new float[16];

        void size(int ranges) {
            if (this.corners.length < ranges) {
                int had = this.corners.length;
                this.corners = Arrays.copyOf(this.corners, ranges);
                for (int r = had; r < ranges; r++) {
                    this.corners[r] = new ColumnCarver.Corners();
                }
                this.asked = new boolean[ranges];
                this.highest = new int[ranges];
            }
        }
    }

    private static final ThreadLocal<Work> WORK = ThreadLocal.withInitial(Work::new);
    /** The blocks a carver of the mod would dig, while its own code runs for a comparison. */
    private static final ThreadLocal<LongArrayList> NOTED = new ThreadLocal<>();

    /** Whether the {@code verify} option is on, which adds the mixin that notes the mod's blocks. */
    public static boolean verifies() {
        return VERIFY.enabled();
    }

    /**
     * For the mod's {@code carveBlock} during a comparison: notes the block.
     *
     * @return true when the block is only noted
     */
    public static boolean note(BlockPos pos) {
        LongArrayList noted = NOTED.get();
        if (noted == null) {
            return false;
        }
        noted.add(pos.asLong());
        return true;
    }

    private final boolean caverns;
    /** The setting that lets a carver work up to its own top wherever the surface is. */
    private final boolean ownTop;
    private final Object config;
    private final Object region;
    /** The layer's carvers, or null when the mod's code carves this layer. */
    @Nullable
    private final Range[] ranges;
    private final MethodHandle own;

    private CaveCarving(boolean caverns, boolean ownTop, @Nullable Object config, @Nullable Object region, @Nullable Range[] ranges, @Nullable MethodHandle own) {
        this.caverns = caverns;
        this.ownTop = ownTop;
        this.config = config;
        this.region = region;
        this.ranges = ranges;
        this.own = own;
    }

    /** Reads a {@code CaveLayer} or {@code CavernLayer}. The mod does not change it after its constructor. */
    public static CaveCarving of(Object layer) {
        if (READY) {
            try {
                CaveCarving read = read(layer);
                if (read != null) {
                    return read;
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                LOGGER.warn("{} not readable ({}) -> the layer uses its own code", layer.getClass().getName(), e.toString());
            }
        }
        return new CaveCarving(false, false, null, null, null, null);
    }

    @Nullable
    private static CaveCarving read(Object layer) throws ReflectiveOperationException {
        Class<?> type = layer.getClass();
        boolean caverns = type.getName().equals(BetterCavesMixins.CAVERN_LAYER);
        if ((boolean) field(type, layer, "isDebugViewEnabled")) {
            return null;
        }
        List<?> list = (List<?>) field(type, layer, "noiseRanges");
        Range[] ranges = new Range[list.size()];
        Class<?> rangeType = type(BetterCavesMixins.NOISE_RANGE);
        for (int r = 0; r < ranges.length; r++) {
            Object range = list.get(r);
            Object carver = field(rangeType, range, "carver");
            ColumnCarver columns = columns(carver, caverns);
            if (columns == null) {
                return null;
            }
            ranges[r] = new Range((float) field(rangeType, range, "bottom"), (float) field(rangeType, range, "top"),
                (float) field(rangeType, range, "smoothBottomCutoff"), (float) field(rangeType, range, "smoothTopCutoff"), carver,
                (int) field(carver.getClass(), carver, "topY"), columns);
        }
        MethodHandle own = null;
        if (VERIFY.enabled()) {
            for (Method m : type.getDeclaredMethods()) {
                if (m.getName().equals("carveChunk")) {
                    own = MethodHandles.publicLookup().unreflect(m);
                }
            }
        }
        return new CaveCarving(caverns, (boolean) field(type, layer, "isOverrideSurfaceDetectionEnabled"), field(type, layer, "config"),
            field(type, layer, caverns ? "cavernRegionSampler" : "caveRegionSampler"), ranges, own);
    }

    @Nullable
    private static ColumnCarver columns(Object carver, boolean caverns) throws ReflectiveOperationException {
        Class<?> type = carver.getClass();
        if (!type.getName().equals(caverns ? BetterCavesMixins.CAVERN_CARVER : BetterCavesMixins.CAVE_CARVER)) {
            return null;
        }
        Object settings = field(type(BetterCavesMixins.ABSTRACT_CARVER), carver, "settings");
        Class<?> settingsType = settings.getClass();
        ColumnNoise[] noises = noises(field(type, carver, "noiseGen"));
        int liquidAltitude = (int) field(settingsType, settings, "liquidAltitude");
        float threshold = (float) field(settingsType, settings, "noiseThreshold");
        int bottomY = (int) field(type, carver, "bottomY");
        if (noises.length == 0 || (boolean) field(settingsType, settings, "enableDebugVisualizer")) {
            return null;
        }
        if (caverns) {
            return new ColumnCarver.Caverns(noises, bottomY, liquidAltitude, threshold, (boolean) field(type, carver, "isFloored"));
        }
        return new ColumnCarver.Caves(noises, bottomY, liquidAltitude, threshold, (int) field(type, carver, "surfaceCutoff"),
            (boolean) field(type, carver, "enableYAdjust"), (float) field(type, carver, "yAdjustF1"), (float) field(type, carver, "yAdjustF2"));
    }

    /** The noises of a {@code NoiseGen}. A kind of noise GA2 has no code for is asked block by block. */
    private static ColumnNoise[] noises(Object gen) throws ReflectiveOperationException {
        Class<?> type = gen.getClass();
        List<?> list = (List<?>) field(type, gen, "listNoiseGens");
        float xz = (float) field(type, gen, "xzCompression");
        float y = (float) field(type, gen, "yCompression");
        ColumnNoise[] noises = new ColumnNoise[list.size()];
        for (int n = 0; n < noises.length; n++) {
            noises[n] = noise(list.get(n), xz, y);
        }
        return noises;
    }

    private static ColumnNoise noise(Object noise, float xz, float y) throws ReflectiveOperationException {
        Class<?> type = noise.getClass();
        if (type.getName().equals(BetterCavesMixins.FAST_NOISE) && BetterCavesMixins.noiseKnown()
            && ((Enum<?>) field(type, noise, "m_fractalType")).name().equals("RigidMulti")) {
            ColumnNoise.Settings settings = new ColumnNoise.Settings((int) field(type, noise, "m_seed"), (float) field(type, noise, "m_frequency"),
                (int) field(type, noise, "m_octaves"), (float) field(type, noise, "m_lacunarity"), (float) field(type, noise, "m_gain"), xz, y);
            switch (((Enum<?>) field(type, noise, "m_noiseType")).name()) {
                case "SimplexFractal" -> {
                    return ColumnNoise.simplex(settings);
                }
                case "CubicFractal" -> {
                    return ColumnNoise.cubic(settings);
                }
                default -> {
                }
            }
        }
        return (x, z, bottomY, at, count, out, buffers) -> {
            try {
                for (int n = 0; n < count; n++) {
                    out[at[n]] = (float) LIBRARY_NOISE.invokeExact(noise, (float) x * xz, (float) (bottomY + at[n]) * y, (float) z * xz);
                }
            } catch (Throwable t) {
                throw Reflect.unchecked(t);
            }
        };
    }

    private static Object field(Class<?> owner, Object value, String name) throws ReflectiveOperationException {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(value);
    }

    /**
     * {@code carveChunk} of the layer.
     *
     * @return false when the mod's code has to run
     */
    public boolean carve(Object layer, ChunkAccess chunk, int[][] surface, BlockState[][] liquids, Object biomes, CarvingMask mask, Aquifer aquifer) {
        if (this.ranges == null || !HOOK.allowed() || NOTED.get() != null) {
            return false;
        }
        if (this.ranges.length == 0) {
            return true;
        }
        try {
            if (VERIFY.sample()) {
                this.compare(layer, chunk, surface, liquids, biomes, mask, aquifer);
            }
            this.run(chunk, surface, liquids, mask, aquifer, null);
        } catch (Throwable t) {
            throw Reflect.unchecked(t);
        }
        LAYERS.increment();
        return true;
    }

    /** The mod's own code, noting blocks instead of digging them, against {@link #run}. */
    private void compare(Object layer, ChunkAccess chunk, int[][] surface, BlockState[][] liquids, Object biomes, CarvingMask mask, Aquifer aquifer)
        throws Throwable {
        LongArrayList mods = new LongArrayList(), ours = new LongArrayList();
        NOTED.set(mods);
        try {
            this.own.invoke(layer, chunk, surface, liquids, biomes, mask, aquifer);
        } finally {
            NOTED.remove();
        }
        this.run(chunk, surface, liquids, mask, aquifer, ours);
        int n = 0;
        while (n < mods.size() && n < ours.size() && mods.getLong(n) == ours.getLong(n)) {
            n++;
        }
        boolean same = n == mods.size() && n == ours.size();
        VERIFY.result(same, (this.caverns ? "caverns of " : "caves of ") + chunk.getPos() + ", block " + n + " of " + mods.size(),
            n < mods.size() ? BlockPos.of(mods.getLong(n)) : "end", n < ours.size() ? BlockPos.of(ours.getLong(n)) : "end");
    }

    private void run(ChunkAccess chunk, int[][] surface, BlockState[][] liquids, CarvingMask mask, Aquifer aquifer, @Nullable LongArrayList noted)
        throws Throwable {
        Range[] ranges = this.ranges;
        Work w = WORK.get();
        w.size(ranges.length);
        ChunkPos chunkPos = chunk.getPos();
        int chunkX = chunkPos.x() * 16, chunkZ = chunkPos.z() * 16;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int size = ColumnCarver.SIZE;
        int asked = 0;
        for (int subX = 0; subX < 16; subX += size) {
            for (int subZ = 0; subZ < 16; subZ += size) {
                if (!this.regions(w, surface, subX, subZ, chunkX + subX, chunkZ + subZ)) {
                    continue;
                }
                for (int column = 0; column < size * size; column++) {
                    int r = w.range[column];
                    if (r < 0) {
                        continue;
                    }
                    Range range = ranges[r];
                    if (!w.asked[r]) {
                        w.asked[r] = true;
                        range.columns.prepare(w.corners[r], chunkX + subX, chunkZ + subZ, w.highest[r], w.buffers);
                        asked++;
                    }
                    int dx = column / size, dz = column % size;
                    BlockState liquid = liquids[subX + dx][subZ + dz];
                    int count = range.columns.column(w.corners[r], dx, dz, w.top[column], this.caverns ? range.smoothAmp(w.noise[column]) : 1.0F,
                        liquid != null, w.buffers);
                    for (int n = 0; n < count; n++) {
                        pos.set(chunkX + subX + dx, w.buffers.dug[n], chunkZ + subZ + dz);
                        if (noted != null) {
                            noted.add(pos.asLong());
                        } else {
                            CARVE_BLOCK.invokeExact(range.carver, this.config, chunk, (BlockPos) pos, liquid, mask, aquifer);
                        }
                    }
                }
            }
        }
        if (noted == null) {
            CUBES.add(asked);
            CUBES_OF_THE_MOD.add(16L * ranges.length);
        }
    }

    /** Finds the carver and the top of each of 4x4 columns. False when no column has one. */
    private boolean regions(Work w, int[][] surface, int subX, int subZ, int x, int z) throws Throwable {
        Range[] ranges = this.ranges;
        for (int r = 0; r < ranges.length; r++) {
            w.asked[r] = false;
            w.highest[r] = Integer.MIN_VALUE;
        }
        boolean any = false;
        int size = ColumnCarver.SIZE;
        for (int dx = 0; dx < size; dx++) {
            for (int dz = 0; dz < size; dz++) {
                float noise = (float) REGION_NOISE.invokeExact(this.region, (float) (x + dx), (float) (z + dz));
                int column = dx * size + dz;
                w.range[column] = -1;
                w.noise[column] = noise;
                for (int r = 0; r < ranges.length; r++) {
                    if (ranges[r].contains(noise)) {
                        int top = this.ownTop ? ranges[r].topY : Math.min(surface[subX + dx][subZ + dz], ranges[r].topY);
                        w.range[column] = r;
                        w.top[column] = top;
                        w.highest[r] = Math.max(w.highest[r], top);
                        any = true;
                        break;
                    }
                }
            }
        }
        return any;
    }

    /** For {@code /ga2 steps stats}. */
    public static String stats() {
        return "Better Caves' layers carved by GA2: " + LAYERS.sum() + "; noise cubes made " + CUBES.sum() + " of the mod's " + CUBES_OF_THE_MOD.sum();
    }
}
