package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import com.sixik.gpu.codegen.opencl.ClProgram;
import com.sixik.gpu.ir.Types;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClApi;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClDeviceInfo;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClDeviceLimits;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/** Measures host argument dispatch only; native-driver and GPU execution time require the production GPU harness. */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class KernelBindingsBenchmark {
    /** Observable primitive sink; no proxy, reflection, boxing or native-driver cost is included. */
    private Sink cl;
    /** Prepared ABI reused across all benchmark iterations. */
    private KernelBindings binding;

    /** Builds the same two-buffer-plus-scalar layout used by generated point kernels. */
    @Setup
    public void setup() {
        cl = new Sink();
        var abi = new ClProgram.KernelAbi("k0", 0, "point", new int[]{0, 0, 0}, List.of(
            new ClProgram.Param(ClProgram.Param.BUFFER, 0, "out", Types.F64, 8, 0, 0),
            new ClProgram.Param(ClProgram.Param.LENGTH, 0, "outLen", Types.I32, 4, -1, 0),
            new ClProgram.Param(ClProgram.Param.BUFFER, 1, "in", Types.F64, 8, 0, 0),
            new ClProgram.Param(ClProgram.Param.LENGTH, 1, "inLen", Types.I32, 4, -1, 0),
            new ClProgram.Param(ClProgram.Param.SCALAR, 2, "n", Types.I32, 4, -1, 0)));
        binding = new KernelBindings(cl, 1, abi);
    }

    /** @return observable checksum after ABI-driven calls, preventing dead-code elimination */
    @Benchmark
    public long preparedAbi() {
        binding.buffer(0, 100, 1024);
        binding.buffer(1, 200, 1024);
        binding.i32(2, 1024);
        return cl.checksum;
    }

    /** @return observable checksum after the equivalent calls with hard-coded OpenCL positions */
    @Benchmark
    public long directClApi() {
        cl.argMem(1, 0, 100); cl.argInt(1, 1, 1024);
        cl.argMem(1, 2, 200); cl.argInt(1, 3, 1024);
        cl.argInt(1, 4, 1024);
        return cl.checksum;
    }

    /** Concrete binding sink, so the benchmark does not measure proxy argument allocation. */
    static final class Sink implements ClApi {
        /** Running primitive checksum, dimensionless and intentionally wrapping on overflow. */
        long checksum;
        /** Records a buffer binding without allocation. */
        public void argMem(long kernel, int index, long value) { checksum += value + kernel + index; }
        /** Records a scalar binding without allocation. */
        public void argInt(long kernel, int index, int value) { checksum += value + kernel + index; }
        /** Records a scalar binding without allocation. */
        public void argLong(long kernel, int index, long value) { checksum += value + kernel + index; }
        /** Records a scalar binding without allocation. */
        public void argFloat(long kernel, int index, float value) { checksum += Float.floatToRawIntBits(value); }
        /** Records a scalar binding without allocation. */
        public void argDouble(long kernel, int index, double value) { checksum += Double.doubleToRawLongBits(value); }
        /** Unused by argument-dispatch benchmarks. */
        public List<ClDeviceInfo> devices(boolean all) { return List.of(); }
        /** Unused by argument-dispatch benchmarks. */
        public ClDeviceLimits limits(long device) { return null; }
        /** Unused by argument-dispatch benchmarks. */
        public long createContext(long platform, long device) { return 0; }
        /** Unused by argument-dispatch benchmarks. */
        public long createQueue(long context, long device, boolean profiling) { return 0; }
        /** Unused by argument-dispatch benchmarks. */
        public long buildProgram(long context, long device, String source, String options, StringBuilder log) { return 0; }
        /** Unused by argument-dispatch benchmarks. */
        public long buildProgramFromBinary(long context, long device, byte[] binary, String options, StringBuilder log) { return 0; }
        /** Unused by argument-dispatch benchmarks. */
        public byte[] programBinary(long program) { return null; }
        /** Unused by argument-dispatch benchmarks. */
        public long createKernel(long program, String name) { return 0; }
        /** Unused by argument-dispatch benchmarks. */
        public long createBuffer(long context, long flags, long bytes) { return 0; }
        /** Unused by argument-dispatch benchmarks. */
        public long createBuffer(long context, long flags, ByteBuffer data) { return 0; }
        /** Unused by argument-dispatch benchmarks. */
        public ByteBuffer pinned(long context, long queue, long bytes, long[] memOut) { return null; }
        /** Unused by argument-dispatch benchmarks. */
        public void unpin(long queue, long mem, ByteBuffer mapped) {}
        /** Unused by argument-dispatch benchmarks. */
        public long write(long queue, long mem, boolean blocking, long offset, ByteBuffer data) { return 0; }
        /** Unused by argument-dispatch benchmarks. */
        public long read(long queue, long mem, boolean blocking, long offset, ByteBuffer into) { return 0; }
        /** Unused by argument-dispatch benchmarks. */
        public long copy(long queue, long src, long dst, long srcOffset, long dstOffset, long bytes) { return 0; }
        /** Unused by argument-dispatch benchmarks. */
        public long launch(long queue, long kernel, long global, long local) { return 0; }
        /** Unused by argument-dispatch benchmarks. */
        public long launch(long queue, long kernel, long global, long local, long after) { return 0; }
        /** Unused by argument-dispatch benchmarks. */
        public long barrier(long queue, long after) { return 0; }
        /** Unused by argument-dispatch benchmarks. */
        public int eventStatus(long event) { return 0; }
        /** Unused by argument-dispatch benchmarks. */
        public void waitFor(long event) {}
        /** Unused by argument-dispatch benchmarks. */
        public void setWaker(Runnable waker) {}
        /** Unused by argument-dispatch benchmarks. */
        public void wakeOnComplete(long event) {}
        /** Unused by argument-dispatch benchmarks. */
        public long eventNanos(long event) { return 0; }
        /** Unused by argument-dispatch benchmarks. */
        public long eventTime(long event, int what) { return 0; }
        /** Unused by argument-dispatch benchmarks. */
        public void flush(long queue) {}
        /** Unused by argument-dispatch benchmarks. */
        public void finish(long queue) {}
        /** Unused by argument-dispatch benchmarks. */
        public void releaseEvent(long event) {}
        /** Unused by argument-dispatch benchmarks. */
        public void releaseMem(long mem) {}
        /** Unused by argument-dispatch benchmarks. */
        public void releaseKernel(long kernel) {}
        /** Unused by argument-dispatch benchmarks. */
        public void releaseProgram(long program) {}
        /** Unused by argument-dispatch benchmarks. */
        public void releaseQueue(long queue) {}
        /** Unused by argument-dispatch benchmarks. */
        public void releaseContext(long context) {}
        /** Unused by argument-dispatch benchmarks. */
        public String lwjglVersion() { return "benchmark"; }
    }
}
