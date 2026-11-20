package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.frontend.asm.ClassSource;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.JavaToGpuCompiler;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.TerrainKernel;
import java.util.List;
import java.util.Map;

/** Owns the aquifer metadata reductions and CPU terrain export kernels, borrowing all region and batch buffers. */
public final class JavaToGpuTerrainProgram implements AutoCloseable {
    /** Owned native program and its three kernel handles. */
    private final JavaToGpuProgram program;
    /** Prepared ABI bindings, including mandatory array lengths. */
    private final KernelBindings levels, flags, terrain;
    /** Dimension height in blocks, aquifer grid cell count and lowest twelve-block grid row. */
    private final int height, cellsPerChunk, minGridY;
    /** Number of ints in a listed chunk's terrain snapshot. */
    private final int terrainInts;
    /** Whether preliminary surface heights use each chunk's own flat-cache view. */
    private final boolean perChunkSurface;

    /**
     * Compiles the integer-only metadata kernels and validates their geometry.
     * @param device existing OpenCL context, binding and queues
     * @param height positive dimension height in blocks
     * @param cellsPerChunk positive aquifer grid cell count, a multiple of nine
     * @param minGridY lowest aquifer grid Y, in twelve-block rows
     * @param perChunkSurface whether to read the per-chunk preliminary surface buffer
     * @throws IllegalArgumentException for invalid dimensions or unsupported device resources
     * @throws ArithmeticException when snapshot or cell indices cannot fit a signed int
     */
    public JavaToGpuTerrainProgram(GpuDevice device, int height, int cellsPerChunk, int minGridY, boolean perChunkSurface) {
        if (height <= 0 || cellsPerChunk <= 0 || cellsPerChunk % 9 != 0) {
            throw new IllegalArgumentException("Invalid JavaToGpu aquifer metadata geometry");
        }
        Math.multiplyExact(cellsPerChunk, 5);
        terrainInts = Math.addExact(Math.multiplyExact(cellsPerChunk, 2), 26);
        this.height = height; this.cellsPerChunk = cellsPerChunk; this.minGridY = minGridY; this.perChunkSurface = perChunkSurface;
        String owner = TerrainKernel.class.getName().replace('.', '/');
        var unit = new AsmJit.Unit(ClassSource.of(TerrainKernel.class.getClassLoader()), Map.of(), List.of(
            AsmJit.Entry.of(owner, "levels", "([I[III)V"), AsmJit.Entry.of(owner, "flags", "([I[III)V"),
            AsmJit.Entry.of(owner, "terrain", "([I[I[I[I[B[IIIIIIIIIIII)V")));
        var compiled = JavaToGpuCompiler.compileForDevice(unit, device.info, device.cl.limits(device.info.device()));
        program = new JavaToGpuProgram(device, compiled);
        levels = program.kernel("levels"); flags = program.kernel("flags"); terrain = program.kernel("terrain");
    }

    /** @return maximum-level kernel handle for profiling, valid before close */
    public long levelsHandle() { program.kernel("levels"); return levels.handle(); }

    /** @return CACHE_2D conflict-reduction kernel handle for profiling, valid before close */
    public long flagsHandle() { program.kernel("flags"); return flags.handle(); }

    /** @return terrain-export kernel handle for profiling, valid before close */
    public long terrainHandle() { program.kernel("terrain"); return terrain.handle(); }

    /**
     * Computes one maximum aquifer level per active region chunk after cell status production on the same queue.
     * @param queue producer queue
     * @param cells borrowed packed aquifer cells
     * @param output borrowed maximum levels
     * @param chunks positive active region chunk count
     * @return completion event owned by the caller
     * @throws IllegalArgumentException for an empty region
     * @throws ArithmeticException for index overflow
     * @throws IllegalStateException if closed
     */
    public long levels(long queue, long cells, long output, int chunks) {
        levelsHandle();
        levels.buffer(0, cells, Math.multiplyExact(cellCount(chunks), 5)); levels.buffer(1, output, chunks);
        levels.i32(2, chunks); levels.i32(3, cellsPerChunk);
        return levels.launch(queue, chunks, 64);
    }

    /**
     * Reduces per-cell floodedness conflicts without changing the region's existing CPU fallback decision.
     * @param queue producer queue after cell status production
     * @param conflicts borrowed per-cell masks
     * @param output borrowed per-region-chunk masks
     * @param chunks positive active region chunk count
     * @return completion event owned by the caller
     * @throws IllegalArgumentException for an empty region
     * @throws ArithmeticException for index overflow
     * @throws IllegalStateException if closed
     */
    public long flags(long queue, long conflicts, long output, int chunks) {
        flagsHandle();
        flags.buffer(0, conflicts, cellCount(chunks)); flags.buffer(1, output, chunks);
        flags.i32(2, chunks); flags.i32(3, cellsPerChunk);
        return flags.launch(queue, chunks, 64);
    }

    /**
     * Exports aquifer and surface metadata in batch list order after the final block decision on the same queue.
     * Shared surface dimensions follow the region's existing quart halo: {@code 4*side+23} by {@code 4*side+15},
     * starting at {@code 4*chunkX-16,4*chunkZ-8}. Unused surface views receive a logical length of one.
     * @param queue batch or certified side queue
     * @param listed borrowed region chunk indices in batch order
     * @param chunks positive active listed chunk count
     * @param cells borrowed aquifer cells for the full region
     * @param surface borrowed shared surface heights, or the existing dummy buffer
     * @param surfaceIn borrowed per-chunk surface heights, or the existing dummy buffer
     * @param blocks borrowed decided block bytes in batch order
     * @param output borrowed terrain snapshot output
     * @param chunkX first region chunk X
     * @param chunkZ first region chunk Z
     * @param side positive region width and depth in chunks
     * @return completion event owned by the caller
     * @throws IllegalArgumentException for an empty region or batch, or more listed chunks than region chunks
     * @throws ArithmeticException for index overflow
     * @throws IllegalStateException if closed
     */
    public long terrain(long queue, long listed, int chunks, long cells, long surface, long surfaceIn, long blocks, long output,
                        int chunkX, int chunkZ, int side) {
        terrainHandle();
        if (side <= 0 || chunks <= 0) throw new IllegalArgumentException("Empty JavaToGpu terrain region or batch");
        int regionChunks = Math.multiplyExact(side, side);
        if (chunks > regionChunks) throw new IllegalArgumentException("JavaToGpu terrain batch exceeds region");
        int surfaceX = Math.addExact(Math.multiplyExact(side, 4), 23), surfaceZ = Math.addExact(Math.multiplyExact(side, 4), 15);
        int values = Math.multiplyExact(chunks, terrainInts);
        terrain.buffer(0, listed, chunks); terrain.buffer(1, cells, Math.multiplyExact(cellCount(regionChunks), 5));
        terrain.buffer(2, surface, perChunkSurface ? 1 : Math.multiplyExact(surfaceX, surfaceZ));
        terrain.buffer(3, surfaceIn, perChunkSurface ? Math.multiplyExact(regionChunks, 25) : 1);
        terrain.buffer(4, blocks, Math.multiplyExact(Math.multiplyExact(chunks, 256), height)); terrain.buffer(5, output, values);
        terrain.i32(6, chunks); terrain.i32(7, cellsPerChunk); terrain.i32(8, minGridY); terrain.i32(9, height);
        terrain.i32(10, chunkX); terrain.i32(11, chunkZ); terrain.i32(12, side);
        terrain.i32(13, chunkX * 4 - 16); terrain.i32(14, chunkZ * 4 - 8); terrain.i32(15, surfaceZ);
        terrain.i32(16, perChunkSurface ? 1 : 0);
        return terrain.launch(queue, values, 64);
    }

    /**
     * Checks the active region range shared by both reductions.
     * @param chunks positive active region chunk count
     * @return number of aquifer cells, fitting a signed int
     * @throws IllegalArgumentException for an empty region
     * @throws ArithmeticException for index overflow
     */
    private int cellCount(int chunks) {
        if (chunks <= 0) throw new IllegalArgumentException("Empty JavaToGpu aquifer metadata region");
        return Math.multiplyExact(chunks, cellsPerChunk);
    }

    /** Releases the three kernels and their program once after queued work has completed. */
    @Override
    public void close() { program.close(); }
}
