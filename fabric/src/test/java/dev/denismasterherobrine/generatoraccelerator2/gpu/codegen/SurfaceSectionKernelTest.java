package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static org.junit.jupiter.api.Assertions.*;
import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.frontend.asm.ClassSource;
import com.sixik.gpu.ir.interpreter.Interpreter;
import com.sixik.gpu.ir.interpreter.NdRange;
import com.sixik.gpu.ir.optimizer.Optimizer;
import com.sixik.gpu.ir.optimizer.OptimizeOptions;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.SurfaceSectionKernel;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Independent vanilla palette replay, including overflow beyond the parallel hash table. */
public class SurfaceSectionKernelTest {
    /** @param name entry name
     * @param desc JVM descriptor
     * @return shipped library compilation input
     */
    public static AsmJit.Unit unit(String name, String desc) {
        return new AsmJit.Unit(ClassSource.of(SurfaceSectionKernel.class.getClassLoader()), Map.of(),
            List.of(AsmJit.Entry.of(SurfaceSectionKernel.class.getName().replace('.', '/'), name, desc)));
    }

    /** Work-group execution must agree before and after optimization, including exact resize ordering. */
    @ParameterizedTest @ValueSource(ints = {1, 8, 17, 40, 80, 270})
    void pack_variedStateCounts_matchesVanillaReplay(int states) {
        var u = unit("pack", "([C[C[I[B[J[I[JII)V");
        var jit = AsmJit.compile(u, AsmJit.Options.DEFAULT.synthesizeLvt(true).withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        char[] before = new char[4096], after = new char[4096];
        int[] meta = new int[32]; meta[0] = 2; meta[1] = 1;
        Arrays.fill(before, (char) 1);
        Random random = new Random(4933);
        for (int i = 0; i < 4096; i++) after[i] = (char) (i % 7 == 0 ? 1 : 1 + random.nextInt(states));
        byte[] flags = new byte[65536];
        for (int i = 0; i < flags.length; i++) flags[i] = (byte) (i % 5 == 0 ? 7 : 3);
        var expected = expected(before, after, flags);
        for (var module : List.of(jit.module(), optimized.module())) for (int parallel = 0; parallel <= 1; parallel++) {
            long[] storage = new long[515], marks = new long[67]; int[] output = new int[517];
            Arrays.fill(storage, 999L); Arrays.fill(marks, 999L); Arrays.fill(output, 999);
            var result = Interpreter.run(module, NdRange.of1D(256, 256), before, after, meta, flags, storage, output, marks, 16, parallel);
            assertTrue(result.isOk(), result.diagnostics().toString());
            int size = expected.meta[0];
            assertEquals(size, output[0]);
            if (size > 0) {
                assertEquals(expected.meta[1], output[1]);
                for (int i = 0; i < size; i++) {
                    assertEquals(expected.meta[i + 2], output[i + 2], "palette " + i);
                    assertEquals(expected.meta[i + 258], output[i + 258], "histogram " + i);
                }
                assertArrayEquals(expected.words, Arrays.copyOf(storage, expected.words.length));
            }
            assertArrayEquals(expected.marks, Arrays.copyOf(marks, 64));
            assertEquals(999, output[514]); assertEquals(999L, storage[512]); assertEquals(999L, marks[64]);
        }
        var compiled = JavaToGpuCompiler.compile(u, JavaToGpuCompilerTest.TARGET);
        assertEquals(256, compiled.kernel("pack").reqdWorkGroup()[0]);
        assertTrue(compiled.kernel("pack").localMemoryBytes() >= 16384);
    }

    /** CPU expectation with independent state storage and vanilla onResize traversal. */
    public record Expected(int[] meta, long[] words, long[] marks) {}

    /** @param before column snapshot
     * @param after surface ids
     * @param flags fluid flags
     * @return independent palette/word/mark result
     */
    public static Expected expected(char[] before, char[] after, byte[] flags) {
        List<Integer> palette = new ArrayList<>(List.of(0, 1));
        char[] live = new char[4096];
        for (int i = 0; i < 4096; i++) live[i] = before[SurfaceSectionKernel.columnIndex(i)];
        int bits = 4; boolean fail = false;
        for (int x = 0; x < 16 && !fail; x++) for (int z = 0; z < 16 && !fail; z++) for (int y = 15; y >= 0; y--) {
            int e = (x * 16 + z) * 16 + y, id = after[e];
            if (id == before[e]) continue;
            if (!palette.contains(id)) {
                if (palette.size() == 1 << bits) {
                    if (bits == 8) { fail = true; break; }
                    bits++;
                    palette.clear();
                    for (char value : live) if (!palette.contains((int) value)) palette.add((int) value);
                }
                palette.add(id);
            }
            live[(y << 8) | (z << 4) | x] = (char) id;
        }
        long[] marks = new long[64];
        for (int i = 0; i < 4096; i++) {
            int e = SurfaceSectionKernel.columnIndex(i);
            if (before[e] != after[e] && (flags[after[e]] & 4) != 0) marks[i >> 6] |= 1L << (i & 63);
        }
        int[] meta = new int[514]; meta[0] = fail ? -1 : palette.size(); meta[1] = bits;
        if (Arrays.equals(before, after)) meta[0] = 0;
        if (fail) return new Expected(meta, new long[0], marks);
        int perWord = 64 / bits;
        long[] words = new long[(4096 + perWord - 1) / perWord];
        for (int i = 0; i < palette.size(); i++) meta[2 + i] = palette.get(i);
        for (int i = 0; i < 4096; i++) {
            int pi = palette.indexOf((int) after[SurfaceSectionKernel.columnIndex(i)]);
            words[i / perWord] |= (long) pi << ((i % perWord) * bits);
            meta[258 + pi]++;
        }
        return new Expected(meta, words, marks);
    }
}
