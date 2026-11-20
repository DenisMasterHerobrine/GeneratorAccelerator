package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.INode;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.ExternSamplers;
import java.util.*;

/** Packs checked extern GPU forms into the existing global float table, preserving raw int bits and shared-vector identity. */
public final class GpuExternTables {
    /** Primitive offsets for one extern; offsets count floats in the complete bound buffer. */
    public record Entry(int kind, int ints, int floats, int vectors) {}
    /** Destination float records, shared with the graph's spline builder during cold preparation only. */
    private final List<Float> values;
    /** Prefix size, such as certified noise records, in floats. */
    private final int base;
    /** Sampler slots mapped to primitive descriptors; no sampler/key objects are retained. */
    private final Map<Integer, Entry> entries = new LinkedHashMap<>();
    /** Deduplicated shared vector tables during packing, by identity like the legacy backend. */
    private final IdentityHashMap<float[], Integer> vectors = new IdentityHashMap<>();

    /** @param values primitive records to append to
     * @param base float count preceding this destination
     */
    public GpuExternTables(List<Float> values, int base) { this.values = values; this.base = base; }

    /** @param call candidate DFC call
     * @return constant sampler slot, or -1 for a different call
     */
    public static int index(Node.StaticCall call) {
        if (!call.owner().equals(ExternSamplers.OWNER) || !call.name().equals(ExternSamplers.NAME)
            || !call.desc().equals(ExternSamplers.DESC) || call.args().size() != 4
            || !(call.args().getFirst() instanceof INode.IntConst id) || id.value() < 0) return -1;
        for (int i = 1; i < 4; i++) if (!(call.args().get(i) instanceof Node)) return -1;
        return id.value();
    }

    /** @param index sampler slot
     * @return immutable descriptor for the packed data
     * @throws IllegalArgumentException for an unsupported/unregistered/malformed GPU form
     */
    public Entry collect(int index) {
        Entry old = entries.get(index); if (old != null) return old;
        var form = ExternSamplers.gpu(index);
        validate(form);
        int ints = base + values.size();
        for (int value : form.ints()) values.add(Float.intBitsToFloat(value));
        int floats = base + values.size();
        for (float value : form.floats()) values.add(value);
        Integer table = vectors.get(form.table());
        if (table == null) {
            table = base + values.size(); for (float value : form.table()) values.add(value);
            vectors.put(form.table(), table);
        }
        var entry = new Entry(form.kind(), ints, floats, table); entries.put(index, entry); return entry;
    }

    /** @param index registered sampler slot
     * @return previously packed descriptor
     * @throws IllegalArgumentException if not collected
     */
    public Entry entry(int index) {
        Entry value = entries.get(index);
        if (value == null) throw new IllegalArgumentException("Extern sampler was not collected: " + index);
        return value;
    }

    /** @param offset preceding block graph records added before the vein records */
    public void shift(int offset) {
        entries.replaceAll((id, e) -> new Entry(e.kind(), e.ints() + offset, e.floats() + offset, e.vectors() + offset));
    }

    /** @param form CPU-checked descriptor
     * @throws IllegalArgumentException if there is no supported complete primitive form
     */
    public static void validate(ExternSamplers.GpuForm form) {
        if (form == null || form.ints() == null || form.floats() == null || form.table() == null)
            throw new IllegalArgumentException("Extern sampler has no complete GPU form");
        int[] p = form.ints();
        if (form.kind() == ExternSamplers.GpuForm.FNL_CELLULAR) {
            if (p.length != 4 || form.floats().length != 2 || form.table().length != 1024
                || p[1] < 0 || p[1] > 3 || p[2] < 0 || p[2] > 3 || p[3] < 0 || p[3] > 6)
                throw new IllegalArgumentException("Invalid FastNoiseLite cellular GPU form");
        } else if (form.kind() == ExternSamplers.GpuForm.LITHO_CELLULAR) {
            if (p.length != 8 || p[0] <= 0 || p[1] < 0 || p[2] < 0 || p[2] == Integer.MAX_VALUE || p[3] < 0 || p[3] == Integer.MAX_VALUE
                || p[4] < 0 || p[4] > 6 || form.floats().length != 0 || form.table().length != 0)
                throw new IllegalArgumentException("Invalid Lithostitched cellular GPU form");
        } else throw new IllegalArgumentException("Unsupported extern GPU kind " + form.kind());
    }
}
