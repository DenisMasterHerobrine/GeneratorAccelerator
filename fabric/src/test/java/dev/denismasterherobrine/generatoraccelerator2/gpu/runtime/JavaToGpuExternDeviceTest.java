package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import static org.junit.jupiter.api.Assertions.*;
import dev.denismasterherobrine.generatoraccelerator2.compat.lithostitched.CellularReference;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.ExternSamplers;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.*;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.*;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Real-driver cellular sampler parity and ownership checks over the production preflight wrapper. */
@EnabledIfSystemProperty(named = "ga2.gpu", matches = "true")
class JavaToGpuExternDeviceTest {
    /** Borrowed context and queues used by each sampler program. */
    private static GpuDevice device;
    /** Handles observed at the native boundary. */
    private static final Set<Long> MEMORY = ConcurrentHashMap.newKeySet(), PROGRAMS = ConcurrentHashMap.newKeySet(), KERNELS = ConcurrentHashMap.newKeySet();
    /** Buffer allocation failure countdown, disabled at zero. */
    private static final AtomicInteger FAIL = new AtomicInteger();

    /** Opens the isolated native binding with allocation and release observation. */
    @BeforeAll static void open() throws Exception {
        var loaded = ClLoader.load(Path.of("build", "gpu-lib").toAbsolutePath());
        ClApi observed = (ClApi) Proxy.newProxyInstance(ClApi.class.getClassLoader(), new Class<?>[]{ClApi.class}, (proxy, method, args) -> {
            if (method.getName().equals("createBuffer") && FAIL.get() > 0 && FAIL.decrementAndGet() == 0)
                throw new IllegalStateException("Injected extern allocation failure");
            try {
                Object result = method.invoke(loaded.api(), args);
                switch (method.getName()) {
                    case "createBuffer" -> MEMORY.add((Long) result);
                    case "releaseMem" -> MEMORY.remove((Long) args[0]);
                    case "buildProgram", "buildProgramFromBinary" -> PROGRAMS.add((Long) result);
                    case "releaseProgram" -> PROGRAMS.remove((Long) args[0]);
                    case "createKernel" -> KERNELS.add((Long) result);
                    case "releaseKernel" -> KERNELS.remove((Long) args[0]);
                }
                return result;
            } catch (InvocationTargetException failure) { throw failure.getCause(); }
        });
        var info = observed.devices(false).stream().filter(ClDeviceInfo::hasFp64).findFirst().orElseThrow();
        device = GpuRuntime.open(new ClLoader.Loaded(observed, loaded.description()), info);
    }

    /** Requires every program to release its owned handles after success and rollback. */
    @AfterEach void noLeaks() { FAIL.set(0); assertEquals(Set.of(), MEMORY); assertEquals(Set.of(), KERNELS); assertEquals(Set.of(), PROGRAMS); }

    /** Waits until asynchronous context teardown completes before ending the test JVM. */
    @AfterAll static void close() throws Exception {
        if (device != null) {
            device.close();
            var done = new java.util.concurrent.CompletableFuture<Void>();
            device.submit(() -> done.complete(null));
            done.get(30, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    /** All 112 FNL modes, 14 Lithostitched modes and RNG edge cases match CPU and unchanged manual OpenCL bit for bit. */
    @Test void allModes_matchCpuAndLegacy() {
        Map<Integer, ExternSamplers.GpuForm> forms = new LinkedHashMap<>();
        for (int transform = 0; transform < 4; transform++) for (int distance = 0; distance < 4; distance++) for (int ret = 0; ret < 7; ret++) {
            var form = ExternFixture.fastNoise(transform, distance, ret);
            forms.put(ExternFixture.register(form), form);
        }
        for (int vertical : new int[]{0, 7}) for (int ret = 0; ret < 7; ret++) {
            var form = ExternFixture.litho(vertical, ret, 0xffc00001deadbeefL);
            forms.put(ExternFixture.register(form), form);
        }
        // Bound 1, a large power of two, and a bound with about 50% rejection exercise every RNG branch on the driver.
        for (int jitter : new int[]{0, 1073741823, 1073741824}) {
            var form = new ExternSamplers.GpuForm(2, new int[]{48, 7, jitter, jitter, 3, -300, -1, Integer.MIN_VALUE}, new float[0], new float[0]);
            forms.put(ExternFixture.register(form), form);
        }
        double[] xyz = ExternFixture.points();
        var cl = device.cl;
        long manual = cl.buildProgram(device.context, device.info.device(), CellularReference.source(),
            "-cl-std=CL1.2 -cl-fp32-correctly-rounded-divide-sqrt", new StringBuilder());
        long fnl = 0, litho = 0;
        try (var java = new JavaToGpuExternProgram(device, forms.keySet())) {
            fnl = cl.createKernel(manual, "k_fnl_cellular_test"); litho = cl.createKernel(manual, "k_litho_cellular_test");
            for (var item : forms.entrySet()) {
                var form = item.getValue();
                double[] result = java.sample(item.getKey(), xyz), legacy = manual(form.kind() == 1 ? fnl : litho, form, xyz);
                for (int i = 0; i < result.length; i++) {
                    double cpu = CellularReference.sample(form, xyz[i * 3], xyz[i * 3 + 1], xyz[i * 3 + 2]);
                    String label = "kind=" + form.kind() + " params=" + Arrays.toString(form.ints()) + " point=" + i;
                    assertEquals(Double.doubleToRawLongBits(cpu), Double.doubleToRawLongBits(result[i]), label + " CPU");
                    assertEquals(Double.doubleToRawLongBits(legacy[i]), Double.doubleToRawLongBits(result[i]), label + " legacy");
                }
            }
        } finally {
            if (fnl != 0) cl.releaseKernel(fnl); if (litho != 0) cl.releaseKernel(litho); cl.releaseProgram(manual);
        }
    }

    /** @param kernel original probe entry @param form primitive sampler @param xyz input triples @return original GPU values */
    private static double[] manual(long kernel, ExternSamplers.GpuForm form, double[] xyz) {
        var cl = device.cl; List<Long> memory = new ArrayList<>();
        try {
            float[] floats = Arrays.copyOf(form.floats(), Math.max(1, form.floats().length + form.table().length));
            System.arraycopy(form.table(), 0, floats, form.floats().length, form.table().length);
            memory.add(cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(form.ints())));
            memory.add(cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.floats(floats)));
            memory.add(cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.doubles(xyz)));
            int n = xyz.length / 3, bytes = n * (form.kind() == 1 ? 4 : 8);
            memory.add(cl.createBuffer(device.context, ClApi.MEM_WRITE_ONLY, bytes));
            cl.argMem(kernel, 0, memory.get(0)); cl.argMem(kernel, 1, memory.get(1));
            cl.argInt(kernel, 2, 0); cl.argInt(kernel, 3, 0); cl.argInt(kernel, 4, form.floats().length);
            cl.argMem(kernel, 5, memory.get(2)); cl.argInt(kernel, 6, n); cl.argMem(kernel, 7, memory.get(3));
            cl.releaseEvent(cl.launch(device.queue, kernel, 64, 64));
            ByteBuffer data = GpuWorldgen.direct(bytes); cl.releaseEvent(cl.read(device.queue, memory.get(3), true, 0, data));
            double[] result = new double[n];
            for (int i = 0; i < n; i++) result[i] = form.kind() == 1 ? data.getFloat(i * 4) : data.getDouble(i * 8);
            return result;
        } finally { for (long buffer : memory) cl.releaseMem(buffer); }
    }

    /** Table/input/output failures release just owned resources and leave the context usable for a retry. */
    @Test void rollbackAndClose_preserveBorrowedContext() {
        int slot = ExternFixture.register(ExternFixture.litho(7, 3, 735L));
        FAIL.set(1);
        assertThrows(IllegalStateException.class, () -> new JavaToGpuExternProgram(device, List.of(slot)));
        noLeaks();
        var program = new JavaToGpuExternProgram(device, List.of(slot));
        try {
            for (int allocation = 1; allocation <= 2; allocation++) {
                FAIL.set(allocation);
                assertThrows(IllegalStateException.class, () -> program.sample(slot, ExternFixture.points()));
                assertEquals(1, MEMORY.size());
            }
            assertThrows(IllegalArgumentException.class, () -> program.sample(slot, new double[0]));
            assertThrows(IllegalArgumentException.class, () -> program.sample(-1, new double[3]));
            assertEquals(32, program.sample(slot, ExternFixture.points()).length);
        } finally { program.close(); program.close(); }
        assertThrows(IllegalStateException.class, () -> program.sample(slot, new double[3]));
        clFinish();
    }

    /** A stale or incompatible GPU form must reject the world before its kernels are published. */
    @Test void preflight_comparesTheLiveCpuSampler() {
        int good = ExternFixture.register(ExternFixture.fastNoise(0, 0, 3));
        int bad = ExternSamplers.register(new Object(), (x, y, z) -> 123456.0);
        ExternSamplers.registerGpu(bad, ExternFixture.litho(0, 1, 745L));
        try (var program = new JavaToGpuExternProgram(device, List.of(good, bad))) {
            program.verify(good, ExternFixture.points());
            var failure = assertThrows(ClEmitter.Unsupported.class, () -> program.verify(bad, ExternFixture.points()));
            assertTrue(failure.getMessage().contains("differs through JavaToGpu"));
        }
    }

    /** Confirms the borrowed queue remains alive after closing the sampler wrapper. */
    private static void clFinish() { device.cl.finish(device.queue); }
}
