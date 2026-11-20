package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import com.sixik.gpu.frontend.asm.*;
import dev.denismasterherobrine.generatoraccelerator2.compat.lithostitched.CellularReference;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.ExternSamplers;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.*;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.ExternKernel;
import java.util.*;

/** Primitive extern fixtures with shared vectors, signed int-bit parameters, random fractions and world-border coordinates. */
public final class ExternFixture {
    /** Shared random unit vectors; the fourth component is padding, like FNL's 256-entry vector table. */
    public static final float[] VECTORS = vectors();
    /** Prevents construction. */
    private ExternFixture() {}
    /** @return deterministic unit-vector table, shared by identity across sampler forms */
    private static float[] vectors() {
        float[] table = new float[1024]; Random r = new Random(938723);
        for (int i = 0; i < 256; i++) {
            double x = r.nextDouble() * 2 - 1, y = r.nextDouble() * 2 - 1, z = r.nextDouble() * 2 - 1, n = Math.sqrt(x*x+y*y+z*z);
            table[i*4] = (float) (x/n); table[i*4+1] = (float) (y/n); table[i*4+2] = (float) (z/n);
        }
        return table;
    }
    /** @param transform transform index @param distance distance index @param ret return type @return complete FNL form */
    public static ExternSamplers.GpuForm fastNoise(int transform, int distance, int ret) {
        return new ExternSamplers.GpuForm(1, new int[]{0xffc00001, transform, distance, ret},
            new float[]{0.01375f, ret % 3 == 0 ? 0.0f : ret % 3 == 1 ? 0.75f : 1.75f}, VECTORS);
    }
    /** @param vertical grid height, zero for 2D @param ret return type @param seed world seed @return complete Lithostitched form */
    public static ExternSamplers.GpuForm litho(int vertical, int ret, long seed) {
        return new ExternSamplers.GpuForm(2, new int[]{48, vertical, 36, vertical == 0 ? 0 : vertical, ret, -300, (int) seed, (int) (seed >>> 32)}, new float[0], new float[0]);
    }
    /** @return spread of fractions, negative points and world-border coordinates, three doubles per point */
    public static double[] points() {
        double[] xyz = new double[32 * 3];
        Random r = new Random(837);
        for (int i = 0; i < 32; i++) {
            double span = i < 16 ? 4096 : 30000000;
            xyz[i*3] = (r.nextDouble()*2-1)*span; xyz[i*3+1] = (r.nextDouble()*2-1)*512; xyz[i*3+2] = (r.nextDouble()*2-1)*span;
        }
        double[] special = {0, -0.0, 0.5, -0.5, -1, -1, 29999999, -64, -29999999, -16777217, 80, 16777217};
        System.arraycopy(special, 0, xyz, 0, special.length); return xyz;
    }
    /** @return entry for the shipped Java sampler probe */
    public static AsmJit.Unit probe() {
        return new AsmJit.Unit(ClassSource.of(ExternKernel.class.getClassLoader()), Map.of(),
            List.of(AsmJit.Entry.of(ExternKernel.class.getName().replace('.', '/'), "probe", "([F[D[DIIIII)V")));
    }
    /** @param form checked primitive form @return live registered sampler slot for graph lowering */
    public static int register(ExternSamplers.GpuForm form) {
        CellularReference.registerSources();
        int id = ExternSamplers.register(new Object(), (x,y,z) -> CellularReference.sample(form,x,y,z));
        ExternSamplers.registerGpu(id, form); return id;
    }
    /** @param id sampler slot @return graph call at raw integer block coordinates */
    public static Node.StaticCall call(int id) {
        return new Node.StaticCall(ExternSamplers.OWNER, ExternSamplers.NAME, ExternSamplers.DESC, List.of(new INode.IntConst(id),
            new Node.IntToDouble(new INode.IntCoord(0)), new Node.IntToDouble(new INode.IntCoord(1)), new Node.IntToDouble(new INode.IntCoord(2))));
    }
    /** @param form primitive form @return packed data, including nonzero prefix and a shared table descriptor */
    public static Packed pack(ExternSamplers.GpuForm form) {
        int id = register(form); List<Float> values = new ArrayList<>(List.of(93f, 97f, 103f));
        var builder = new GpuExternTables(values, 0); var entry = builder.collect(id);
        float[] packed = new float[values.size()]; for (int i = 0; i < packed.length; i++) packed[i] = values.get(i);
        return new Packed(packed, entry);
    }
    /** @param values combined records @param entry offsets in the records */
    public record Packed(float[] values, GpuExternTables.Entry entry) {}
}
