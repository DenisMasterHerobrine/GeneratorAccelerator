package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.sixik.gpu.codegen.opencl.ClProgram;
import com.sixik.gpu.ir.Types;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClApi;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClDeviceLimits;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Verifies actual OpenCL argument calls without depending on a native driver. */
public class KernelBindingsTest {
    /**
     * Records the observable binding calls.
     * @param calls destination list
     * @return fake CL binding returning event 77 for launches
     */
    private static ClApi recording(List<String> calls) {
        return (ClApi) Proxy.newProxyInstance(ClApi.class.getClassLoader(), new Class<?>[]{ClApi.class}, (proxy, method, args) -> {
            calls.add(method.getName() + java.util.Arrays.toString(args));
            return method.getReturnType() == long.class ? 77L : null;
        });
    }

    /**
     * Creates a minimal scalar or buffer ABI argument.
     * @param kind ABI argument kind
     * @param parameter Java parameter index
     * @param type scalar/element IR type
     * @return ABI argument with its actual scalar size
     */
    private static ClProgram.Param param(int kind, int parameter, int type) {
        return new ClProgram.Param(kind, parameter, "p" + parameter, type,
            type == Types.I64 || type == Types.F64 ? 8 : 4, 0, 0);
    }

    /** Arrays retain LENGTH arguments even when aliased and interspersed with scalar arguments. */
    @Test
    void binding_arraysAndScalars_setsAbiPositionsAndLogicalLengths() {
        List<String> calls = new ArrayList<>();
        var abi = new ClProgram.KernelAbi("k0", 0, "logical", new int[]{0, 0, 0}, List.of(
            param(ClProgram.Param.BUFFER, 0, Types.F64), param(ClProgram.Param.LENGTH, 0, Types.I32),
            param(ClProgram.Param.SCALAR, 1, Types.I32),
            param(ClProgram.Param.BUFFER, 2, Types.F64), param(ClProgram.Param.LENGTH, 2, Types.I32),
            param(ClProgram.Param.SCALAR, 3, Types.I64), param(ClProgram.Param.SCALAR, 4, Types.F32),
            param(ClProgram.Param.SCALAR, 5, Types.F64)));
        var binding = new KernelBindings(recording(calls), 10, abi);
        binding.buffer(0, 100, 7);
        binding.i32(1, 3);
        binding.buffer(2, 100, 5);
        binding.i64(3, 12345678901L);
        binding.f32(4, 0.5f);
        binding.f64(5, -0.0);
        assertEquals(List.of("argMem[10, 0, 100]", "argInt[10, 1, 7]", "argInt[10, 2, 3]",
            "argMem[10, 3, 100]", "argInt[10, 4, 5]", "argLong[10, 5, 12345678901]",
            "argFloat[10, 6, 0.5]", "argDouble[10, 7, -0.0]"), calls);
        int before = calls.size();
        assertThrows(IllegalArgumentException.class, () -> binding.buffer(0, 100, -1));
        assertThrows(IllegalArgumentException.class, () -> binding.i64(1, 1));
        assertThrows(IllegalArgumentException.class, () -> binding.i32(0, 1));
        assertEquals(before, calls.size(), "incompatible arguments must not reach the driver");
    }

    /** A required group size is selected automatically and incompatible launches fail before enqueue. */
    @Test
    void launch_fixedGroup_rejectsPartialOrDifferentGroups() {
        List<String> calls = new ArrayList<>();
        var abi = new ClProgram.KernelAbi("k0", 0, "logical", new int[]{16, 1, 1}, List.of());
        var binding = new KernelBindings(recording(calls), 10, abi);
        assertEquals(77, binding.launch(20, 32, 0));
        assertEquals(List.of("launch[20, 10, 32, 16]"), calls);
        assertThrows(IllegalArgumentException.class, () -> binding.launch(20, 17, 0));
        assertThrows(IllegalArgumentException.class, () -> binding.launch(20, 32, 8));
        assertThrows(IllegalArgumentException.class, () -> binding.launch(20, 0, 0));
        assertEquals(1, calls.size());
    }

    /** Device work-group limits are checked before submitting any OpenCL call. */
    @Test
    void launch_producerEvent_forwardsDependencyWithoutReleasingIt() {
        List<String> calls = new ArrayList<>();
        var abi = new ClProgram.KernelAbi("k0", 0, "logical", new int[]{0, 0, 0}, List.of());
        var binding = new KernelBindings(recording(calls), 10, abi);
        assertEquals(77, binding.launch(20, 23, 16, 1234));
        assertEquals(List.of("launch[20, 10, 23, 16, 1234]"), calls);
    }

    /** Slices cover the grid once in whole groups; only the first waits for the producer, the earlier events go to the caller. */
    @Test
    void launchSliced_partialLastGroup_coversGridInGroupAlignedSlices() {
        List<String> calls = new ArrayList<>();
        var abi = new ClProgram.KernelAbi("k0", 0, "logical", new int[]{0, 0, 0}, List.of());
        var binding = new KernelBindings(recording(calls), 10, abi);
        List<Long> earlier = new ArrayList<>();
        assertEquals(77, binding.launchSliced(20, 1000, 64, 1234, 3, earlier::add));
        assertEquals(List.of("launch[20, 10, 0, 384, 64, 1234]", "launch[20, 10, 384, 384, 64, 0]",
            "launch[20, 10, 768, 232, 64, 0]"), calls);
        assertEquals(List.of(77L, 77L), earlier);
        calls.clear();
        assertEquals(77, binding.launchSliced(20, 50, 64, 0, 8, e -> fail("one group is one launch")));
        assertEquals(List.of("launch[20, 10, 50, 64]"), calls);
    }

    /** Device work-group limits are checked before submitting any OpenCL call. */
    @Test
    void launch_groupBeyondDeviceLimit_rejectsBeforeDriver() {
        List<String> calls = new ArrayList<>();
        var required = new ClProgram.KernelAbi("k0", 0, "logical", new int[]{32, 1, 1}, List.of());
        assertThrows(IllegalArgumentException.class, () -> new KernelBindings(recording(calls), 10, required,
            new ClDeviceLimits(1024, 1024, -1, -1, 16, 1024)));
        var optional = new ClProgram.KernelAbi("k0", 0, "logical", new int[]{0, 0, 0}, List.of());
        var binding = new KernelBindings(recording(calls), 10, optional,
            new ClDeviceLimits(1024, 1024, -1, -1, 16, 1024));
        assertThrows(IllegalArgumentException.class, () -> binding.launch(20, 32, 32));
        assertEquals(0, calls.size());
    }

    /** A malformed ABI cannot silently shift subsequent driver argument positions. */
    @Test
    void binding_missingLength_rejectsMalformedAbi() {
        var abi = new ClProgram.KernelAbi("k0", 0, "logical", new int[]{0, 0, 0},
            List.of(param(ClProgram.Param.BUFFER, 0, Types.I32)));
        assertThrows(IllegalArgumentException.class, () -> new KernelBindings(recording(new ArrayList<>()), 10, abi));
    }
}
