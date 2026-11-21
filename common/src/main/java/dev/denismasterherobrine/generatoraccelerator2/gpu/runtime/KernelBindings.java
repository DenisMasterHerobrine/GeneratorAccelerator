package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import com.sixik.gpu.codegen.opencl.ClProgram;
import com.sixik.gpu.ir.Types;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClApi;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClDeviceLimits;
import java.util.Arrays;

/** Prepared mapping of Java parameter indices to OpenCL argument indices, including mandatory array lengths. */
public final class KernelBindings {
    /** Binding implementation belonging to the selected GPU device. */
    private final ClApi cl;
    /** OpenCL kernel handle owned by the compiled program. */
    private final long handle;
    /** Argument index for each Java parameter, or -1 when absent. */
    private final int[] slots;
    /** Argument index for each array length, or -1 for a scalar. */
    private final int[] lengths;
    /** Scalar type IDs, or -1 for buffers. */
    private final int[] types;
    /** Required one-dimensional work-group size, or zero for driver-selected size. */
    private final int requiredLocal;
    /** Maximum work-item count in one dimension, or zero if the legacy constructor omitted device limits. */
    private final long maxWorkGroup;

    /**
     * Prepares an immutable ABI mapping; owns no native objects.
     * @param cl OpenCL binding
     * @param handle existing kernel handle
     * @param abi compiler ABI for that kernel
     * @throws IllegalArgumentException if the ABI is malformed or requires a multidimensional launch
     */
    public KernelBindings(ClApi cl, long handle, ClProgram.KernelAbi abi) {
        this(cl, handle, abi, null);
    }

    /**
     * Prepares an immutable ABI mapping and device-specific work-group limit; owns no native objects.
     * @param cl OpenCL binding
     * @param handle existing kernel handle
     * @param abi compiler ABI
     * @param limits device limits, or null if launch validation is performed elsewhere
     * @throws IllegalArgumentException if the ABI is malformed or exceeds the selected device
     */
    public KernelBindings(ClApi cl, long handle, ClProgram.KernelAbi abi, ClDeviceLimits limits) {
        this.cl = cl;
        this.handle = handle;
        int count = abi.params().stream().mapToInt(ClProgram.Param::param).max().orElse(-1) + 1;
        slots = new int[count];
        lengths = new int[count];
        types = new int[count];
        Arrays.fill(slots, -1);
        Arrays.fill(lengths, -1);
        Arrays.fill(types, -1);
        for (int i = 0; i < abi.params().size(); i++) {
            var param = abi.params().get(i);
            int p = param.param();
            if (p < 0) {
                throw new IllegalArgumentException("Negative JavaToGpu parameter index");
            }
            if (param.kind() == ClProgram.Param.LENGTH) {
                if (i == 0 || abi.params().get(i - 1).kind() != ClProgram.Param.BUFFER
                    || abi.params().get(i - 1).param() != p || lengths[p] >= 0
                    || param.type() != Types.I32 || param.size() != Integer.BYTES) {
                    throw new IllegalArgumentException("JavaToGpu LENGTH must immediately follow its BUFFER");
                }
                lengths[p] = i;
            } else {
                if (slots[p] >= 0) {
                    throw new IllegalArgumentException("Duplicate JavaToGpu parameter " + p);
                }
                slots[p] = i;
                if (param.kind() == ClProgram.Param.SCALAR) {
                    if (param.type() != Types.I32 && param.type() != Types.I64
                        && param.type() != Types.F32 && param.type() != Types.F64) {
                        throw new IllegalArgumentException("Unsupported GA2 scalar ABI type " + param.type());
                    }
                    types[p] = param.type();
                } else if (param.kind() != ClProgram.Param.BUFFER) {
                    throw new IllegalArgumentException("Unknown JavaToGpu ABI parameter kind " + param.kind());
                }
            }
        }
        for (int p = 0; p < count; p++) {
            if (slots[p] < 0 || (types[p] == -1 && lengths[p] < 0)) {
                throw new IllegalArgumentException("Incomplete JavaToGpu ABI parameter " + p);
            }
        }
        int[] group = abi.reqdWorkGroup();
        if (group[1] > 1 || group[2] > 1) {
            throw new IllegalArgumentException("GA2 ClApi only supports one-dimensional launches");
        }
        requiredLocal = group[0];
        maxWorkGroup = limits == null ? 0 : limits.maxWorkGroupSize();
        if (requiredLocal > 0 && maxWorkGroup > 0 && requiredLocal > maxWorkGroup) {
            throw new IllegalArgumentException("RT-L01: required local size exceeds device limit");
        }
    }

    /** @return handle owned by the compiled program; callers must not release it separately */
    public long handle() {
        return handle;
    }

    /**
     * Binds a buffer and its logical element count, including when the source does not read array.length.
     * @param parameter zero-based Java parameter index
     * @param memory OpenCL buffer handle, possibly shared with another parameter
     * @param length logical number of elements, not bytes or pooled capacity
     * @throws IllegalArgumentException if the parameter is not a buffer or the length is negative
     */
    public void buffer(int parameter, long memory, int length) {
        if (parameter < 0 || parameter >= lengths.length || lengths[parameter] < 0 || length < 0) {
            throw new IllegalArgumentException("Invalid buffer parameter or length: " + parameter);
        }
        cl.argMem(handle, slots[parameter], memory);
        cl.argInt(handle, lengths[parameter], length);
    }

    /**
     * Sets a Java int scalar.
     * @param parameter Java parameter index
     * @param value signed 32-bit value
     * @throws IllegalArgumentException if the ABI type differs
     */
    public void i32(int parameter, int value) {
        cl.argInt(handle, scalar(parameter, Types.I32), value);
    }

    /**
     * Sets a Java long scalar.
     * @param parameter Java parameter index
     * @param value signed 64-bit value
     * @throws IllegalArgumentException if the ABI type differs
     */
    public void i64(int parameter, long value) {
        cl.argLong(handle, scalar(parameter, Types.I64), value);
    }

    /**
     * Sets a Java float scalar.
     * @param parameter Java parameter index
     * @param value IEEE 754 binary32 value
     * @throws IllegalArgumentException if the ABI type differs
     */
    public void f32(int parameter, float value) {
        cl.argFloat(handle, scalar(parameter, Types.F32), value);
    }

    /**
     * Sets a Java double scalar.
     * @param parameter Java parameter index
     * @param value IEEE 754 binary64 value
     * @throws IllegalArgumentException if the ABI type differs
     */
    public void f64(int parameter, double value) {
        cl.argDouble(handle, scalar(parameter, Types.F64), value);
    }

    /**
     * Resolves and checks a scalar argument without boxing values or searching the ABI on each launch.
     * @param parameter Java parameter index
     * @param type expected scalar type ID
     * @return OpenCL argument index
     * @throws IllegalArgumentException if the index or type is incompatible
     */
    private int scalar(int parameter, int type) {
        if (parameter < 0 || parameter >= types.length || types[parameter] != type) {
            throw new IllegalArgumentException("Incompatible JavaToGpu scalar parameter " + parameter);
        }
        return slots[parameter];
    }

    /**
     * Enqueues a one-dimensional kernel. The kernel must guard padded work-items when no fixed group size is specified.
     * @param queue command queue from the program's context
     * @param global positive number of work-items; divisible by a required group size
     * @param preferredLocal preferred local size, or zero to select the required/driver size
     * @return event owned by the caller
     * @throws IllegalArgumentException for an incompatible global/local size
     */
    public long launch(long queue, long global, long preferredLocal) {
        return launch(queue, global, preferredLocal, 0);
    }

    /**
     * Enqueues a kernel after a producer event, preserving dependencies between the region and batch queues.
     * @param queue consumer command queue
     * @param global positive work-item count, divisible by any required group size
     * @param preferredLocal preferred local size or zero
     * @param dependency producer event, or zero when queue order is sufficient; ownership remains with the caller
     * @return event owned by the caller
     * @throws IllegalArgumentException for incompatible launch dimensions
     */
    public long launch(long queue, long global, long preferredLocal, long dependency) {
        long selectedLocal = requiredLocal > 0 ? requiredLocal : preferredLocal;
        if (global <= 0 || (selectedLocal > 0 && maxWorkGroup > 0 && selectedLocal > maxWorkGroup)
            || (requiredLocal > 0 && (global % requiredLocal != 0
                || preferredLocal > 0 && preferredLocal != requiredLocal))) {
            throw new IllegalArgumentException("RT-L01: incompatible JavaToGpu launch size");
        }
        return dependency == 0 ? cl.launch(queue, handle, global, selectedLocal) : cl.launch(queue, handle, global, selectedLocal, dependency);
    }

    /**
     * {@link #launch(long, long, long, long)} in up to {@code slices} launches of consecutive work-items, for a kernel that reads
     * its item only from {@code get_global_id} and checks it against its own total. A grid holds the GPU until its last groups
     * have started, so a short batch of another queue waited for the whole of a long region grid; between two slices it starts.
     * @param queue consumer command queue
     * @param global positive work-item count, divisible by any required group size
     * @param preferredLocal preferred local size or zero
     * @param dependency producer event for the first slice, or zero; ownership remains with the caller
     * @param slices at most this many launches (1 launches once)
     * @param earlier receives the events of every slice but the last, now owned by it
     * @return the last slice's event, owned by the caller
     * @throws IllegalArgumentException for incompatible launch dimensions
     */
    public long launchSliced(long queue, long global, long preferredLocal, long dependency, int slices, java.util.function.LongConsumer earlier) {
        long selectedLocal = requiredLocal > 0 ? requiredLocal : preferredLocal;
        long group = Math.max(1, selectedLocal);
        long groups = (global + group - 1) / group;
        if (slices <= 1 || groups < 2) {
            return launch(queue, global, preferredLocal, dependency);
        }
        if ((selectedLocal > 0 && maxWorkGroup > 0 && selectedLocal > maxWorkGroup)
            || (requiredLocal > 0 && (global % requiredLocal != 0 || preferredLocal > 0 && preferredLocal != requiredLocal))) {
            throw new IllegalArgumentException("RT-L01: incompatible JavaToGpu launch size");
        }
        int n = (int) Math.min(slices, groups);
        // whole groups per slice, so every slice's offset is a multiple of the local size; the last slice takes the rest
        long per = (groups + n - 1) / n * group;
        long event = 0;
        for (long offset = 0; offset < global; offset += per) {
            if (event != 0) {
                earlier.accept(event);
            }
            event = cl.launch(queue, handle, offset, Math.min(per, global - offset), selectedLocal, offset == 0 ? dependency : 0L);
        }
        return event;
    }
}
