package dev.denismasterherobrine.generatoraccelerator2.compat;

import dev.denismasterherobrine.generatoraccelerator2.compat.structurify.StructurifyMixins;
import dev.denismasterherobrine.generatoraccelerator2.compat.terrablender.TerraBlenderMixins;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.helpers.MessageFormatter;

/**
 * What GA2's mixin plugins find in a class while Mixin transforms it, written down per class, so that a class cache in
 * the loader (Argentum) can keep the transformed class and repeat the findings on a later start instead of transforming
 * the class again.
 * <p>
 * The plugins look at a class twice: in {@code preApply} ({@link Coremods#inspect}, the class before any mixin) and once
 * every mixin is in place ({@link LateInspection}). Both only store what they find, in {@link Coremods},
 * {@link MixinTargets}, {@link HookTargets}, {@link FeatureTargets}, {@link CallbackReplay} and
 * {@link StructurifyMixins}, and log it. Changes they make to the class itself (GA2's late overwrites) are in the
 * transformed class. Each of those stores notes its arguments here while a class is being looked at, and
 * {@link #replay} calls the same stores with the same arguments in the same order. The stores add findings up
 * (lists merged without duplicates), so the order in which classes are replayed does not matter, as it does not when
 * they are transformed.
 * <p>
 * Nothing is written down until a cache asks for this journal ({@link #instance}): without one, GA2 works as before.
 * <p>
 * The protocol Argentum looks for (by name, without depending on GA2): a mixin config plugin with a public method
 * {@code Object argentumClassRecorder()} returning an object with public methods {@code long key()},
 * {@code byte[] record(String internalName)} and {@code boolean replay(String internalName, byte[] record)}.
 * <p>
 * Loaded by the mixin plugins, so it must not reference Minecraft types.
 */
public final class InspectionJournal {
    private static final InspectionJournal INSTANCE = new InspectionJournal();
    /** Changes whenever the format or the meaning of an operation changes. */
    private static final int FORMAT = 1;

    private static final byte OP_COREMODS = 1;
    private static final byte OP_GETTER_MISSING = 2;
    private static final byte OP_AQUIFER = 3;
    private static final byte OP_BEARDIFIER = 4;
    private static final byte OP_BEARD_CULLING = 5;
    private static final byte OP_SURFACE_LEVEL = 6;
    private static final byte OP_HOOK_CHANGES = 7;
    private static final byte OP_FEATURE_CHANGES = 8;
    private static final byte OP_CALLBACK = 9;
    private static final byte OP_STRUCTURIFY_SPREAD = 10;
    private static final byte OP_LOG = 11;
    private static final byte OP_TERRABLENDER_SEARCH = 12;

    /** Pushed while replaying: what the stores note then belongs to no class. */
    private static final String REPLAYING = "\0replay";

    private static volatile boolean enabled;
    private static final ThreadLocal<ArrayDeque<String>> CURRENT = ThreadLocal.withInitial(ArrayDeque::new);
    private static final Map<String, Journal> JOURNALS = new ConcurrentHashMap<>();
    /** Classes whose record was repeated on this start. */
    private static final Set<String> REPLAYED = ConcurrentHashMap.newKeySet();

    private static final class Journal {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream(256);
        final DataOutputStream out = new DataOutputStream(bytes);
        boolean broken;
    }

    private InspectionJournal() {}

    /** The journal, for a class cache. Asking for it starts writing down from then on. */
    public static InspectionJournal instance() {
        enabled = true;
        return INSTANCE;
    }

    // ------------------------------------------------------------------ the class cache's side

    /**
     * Key part of the findings besides the class: the format and every system property GA2 reads while looking at a
     * class (the {@code generatoraccelerator2.*.force} switches).
     */
    public long key() {
        long h = 0x47413249L ^ FORMAT;
        Map<String, String> props = new TreeMap<>();
        for (String name : System.getProperties().stringPropertyNames()) {
            if (name.startsWith("generatoraccelerator2.")) {
                props.put(name, System.getProperty(name));
            }
        }
        for (Map.Entry<String, String> e : props.entrySet()) {
            h = h * 0x100000001B3L ^ e.getKey().hashCode();
            h = h * 0x100000001B3L ^ String.valueOf(e.getValue()).hashCode();
        }
        return h == 0 ? 1 : h;
    }

    /**
     * What was found in the class so far on this start; empty when GA2's plugins looked at it and found nothing to store,
     * null when they did not look at it while the journal was on (the class must then be transformed again next time).
     */
    public byte[] record(String internalName) {
        Journal j = JOURNALS.get(internalName);
        if (j == null) {
            return null;
        }
        synchronized (j) {
            return j.broken ? null : j.bytes.toByteArray();
        }
    }

    /**
     * Stores what {@link #record} returned on an earlier start for the class, as looking at it would. False, with nothing
     * stored, when the record cannot be read. A second call for the same class does nothing.
     */
    public boolean replay(String internalName, byte[] record) {
        if (REPLAYED.contains(internalName)) {
            // The cache may hand the class out twice (a thread loading classes ahead got it, but could not define it):
            // the findings are stored once, as for a class transformed once
            return true;
        }
        List<Runnable> ops;
        try {
            ops = decode(record);
        } catch (IOException | RuntimeException e) {
            return false;
        }
        if (!REPLAYED.add(internalName)) {
            return true;
        }
        ArrayDeque<String> stack = CURRENT.get();
        stack.push(REPLAYING);
        try {
            ops.forEach(Runnable::run);
        } finally {
            stack.pop();
        }
        return true;
    }

    // ------------------------------------------------------------------ GA2's side

    /** The plugins start looking at a class (until {@link #end}). */
    public static void begin(String className) {
        String internal = className.replace('.', '/');
        CURRENT.get().push(internal);
        if (enabled) {
            JOURNALS.computeIfAbsent(internal, k -> new Journal());
        }
    }

    public static void end() {
        CURRENT.get().pop();
    }

    private static Journal current() {
        if (!enabled) {
            return null;
        }
        String internal = CURRENT.get().peek();
        return internal == null || internal == REPLAYING ? null : JOURNALS.get(internal);
    }

    @FunctionalInterface
    private interface Writer {
        void write(DataOutputStream out) throws IOException;
    }

    private static void note(byte op, Writer writer) {
        Journal j = current();
        if (j == null) {
            return;
        }
        synchronized (j) {
            if (j.broken) {
                return;
            }
            try {
                j.out.writeByte(op);
                writer.write(j.out);
            } catch (IOException | RuntimeException e) {
                j.broken = true;
            }
        }
    }

    static void coremods(String internal, Map<String, Coremods.Change> changed) {
        note(OP_COREMODS, out -> {
            out.writeUTF(internal);
            out.writeInt(changed.size());
            for (Map.Entry<String, Coremods.Change> e : new TreeMap<>(changed).entrySet()) {
                out.writeUTF(e.getKey());
                out.writeUTF(e.getValue().mixin());
                strings(out, e.getValue().merged());
            }
        });
    }

    static void getterMissing(String fieldKey) {
        note(OP_GETTER_MISSING, out -> out.writeUTF(fieldKey));
    }

    static void aquifer(List<String> foreign, List<String> orderKept, List<String> liquidRegions) {
        note(OP_AQUIFER, out -> {
            strings(out, foreign);
            strings(out, orderKept);
            strings(out, liquidRegions);
        });
    }

    static void beardifier(List<String> foreign) {
        note(OP_BEARDIFIER, out -> strings(out, foreign));
    }

    static void beardCulling(List<String> foreign) {
        note(OP_BEARD_CULLING, out -> strings(out, foreign));
    }

    static void surfaceLevel(List<String> foreign) {
        note(OP_SURFACE_LEVEL, out -> strings(out, foreign));
    }

    static void hookChanges(String key, List<MergedMethods.Change> changes) {
        note(OP_HOOK_CHANGES, out -> {
            out.writeUTF(key);
            changes(out, changes);
        });
    }

    static void featureChanges(String hook, List<MergedMethods.Change> changes) {
        note(OP_FEATURE_CHANGES, out -> {
            out.writeUTF(hook);
            changes(out, changes);
        });
    }

    static void callback(String recordKey, CallbackReplay.Callback cb) {
        note(OP_CALLBACK, out -> {
            out.writeUTF(recordKey);
            out.writeUTF(cb.mixin());
            out.writeUTF(cb.owner());
            out.writeUTF(cb.name());
            out.writeUTF(cb.desc());
            out.writeBoolean(cb.isStatic());
            out.writeByte(cb.point().ordinal());
            out.writeInt(cb.at());
        });
    }

    public static void structurifySpread(boolean accessors) {
        note(OP_STRUCTURIFY_SPREAD, out -> out.writeBoolean(accessors));
    }

    public static void terraBlenderSearch(boolean distanceSearch) {
        note(OP_TERRABLENDER_SEARCH, out -> out.writeBoolean(distanceSearch));
    }

    /** Logs at INFO, and writes the line down for a replay. */
    public static void info(Logger logger, String format, Object... args) {
        String message = MessageFormatter.arrayFormat(format, args).getMessage();
        logger.info(message);
        note(OP_LOG, out -> {
            out.writeUTF(logger.getName());
            out.writeBoolean(false);
            out.writeUTF(message);
        });
    }

    /** Logs at WARN, and writes the line down for a replay. */
    public static void warn(Logger logger, String format, Object... args) {
        String message = MessageFormatter.arrayFormat(format, args).getMessage();
        logger.warn(message);
        note(OP_LOG, out -> {
            out.writeUTF(logger.getName());
            out.writeBoolean(true);
            out.writeUTF(message);
        });
    }

    private static void strings(DataOutputStream out, List<String> list) throws IOException {
        out.writeInt(list.size());
        for (String s : list) {
            out.writeUTF(s);
        }
    }

    private static List<String> strings(DataInputStream in) throws IOException {
        int n = in.readInt();
        List<String> list = new ArrayList<>(Math.min(n, 64));
        for (int i = 0; i < n; i++) {
            list.add(in.readUTF());
        }
        return List.copyOf(list);
    }

    private static void changes(DataOutputStream out, List<MergedMethods.Change> changes) throws IOException {
        out.writeInt(changes.size());
        for (MergedMethods.Change c : changes) {
            out.writeUTF(c.mixin());
            out.writeUTF(c.inspected());
            out.writeUTF(c.method());
            out.writeInt(c.at());
        }
    }

    private static List<MergedMethods.Change> changes(DataInputStream in) throws IOException {
        int n = in.readInt();
        List<MergedMethods.Change> list = new ArrayList<>(Math.min(n, 64));
        for (int i = 0; i < n; i++) {
            list.add(new MergedMethods.Change(in.readUTF(), in.readUTF(), in.readUTF(), in.readInt()));
        }
        return List.copyOf(list);
    }

    /** All operations of a record, read completely before any of them runs. */
    private static List<Runnable> decode(byte[] record) throws IOException {
        List<Runnable> ops = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(record))) {
            while (in.available() > 0) {
                byte op = in.readByte();
                switch (op) {
                    case OP_COREMODS -> {
                        String internal = in.readUTF();
                        int n = in.readInt();
                        Map<String, Coremods.Change> changed = new TreeMap<>();
                        for (int i = 0; i < n; i++) {
                            String method = in.readUTF();
                            changed.put(method, new Coremods.Change(in.readUTF(), strings(in)));
                        }
                        ops.add(() -> Coremods.put(internal, changed));
                    }
                    case OP_GETTER_MISSING -> {
                        String key = in.readUTF();
                        ops.add(() -> Coremods.getterMissing(key));
                    }
                    case OP_AQUIFER -> {
                        List<String> foreign = strings(in);
                        List<String> orderKept = strings(in);
                        List<String> liquid = strings(in);
                        ops.add(() -> MixinTargets.recordAquifer(foreign, orderKept, liquid));
                    }
                    case OP_BEARDIFIER -> {
                        List<String> foreign = strings(in);
                        ops.add(() -> MixinTargets.recordBeardifier(foreign));
                    }
                    case OP_BEARD_CULLING -> {
                        List<String> foreign = strings(in);
                        ops.add(() -> MixinTargets.recordBeardCulling(foreign));
                    }
                    case OP_SURFACE_LEVEL -> {
                        List<String> foreign = strings(in);
                        ops.add(() -> MixinTargets.recordSurfaceLevel(foreign));
                    }
                    case OP_HOOK_CHANGES -> {
                        String key = in.readUTF();
                        List<MergedMethods.Change> changes = changes(in);
                        ops.add(() -> HookTargets.recordChanges(key, changes));
                    }
                    case OP_FEATURE_CHANGES -> {
                        String hook = in.readUTF();
                        List<MergedMethods.Change> changes = changes(in);
                        ops.add(() -> FeatureTargets.recordChanges(hook, changes));
                    }
                    case OP_CALLBACK -> {
                        String key = in.readUTF();
                        String mixin = in.readUTF();
                        String owner = in.readUTF();
                        String name = in.readUTF();
                        String desc = in.readUTF();
                        boolean isStatic = in.readBoolean();
                        CallbackReplay.Point point = CallbackReplay.Point.values()[in.readUnsignedByte()];
                        int at = in.readInt();
                        CallbackReplay.Callback cb = new CallbackReplay.Callback(mixin, owner, name, desc, isStatic, point, at);
                        ops.add(() -> CallbackReplay.put(key, cb));
                    }
                    case OP_STRUCTURIFY_SPREAD -> {
                        boolean accessors = in.readBoolean();
                        ops.add(() -> StructurifyMixins.spreadAccessors = accessors);
                    }
                    case OP_TERRABLENDER_SEARCH -> {
                        boolean distanceSearch = in.readBoolean();
                        ops.add(() -> TerraBlenderMixins.checked(distanceSearch));
                    }
                    case OP_LOG -> {
                        String logger = in.readUTF();
                        boolean warn = in.readBoolean();
                        String message = in.readUTF();
                        ops.add(() -> {
                            Logger l = LoggerFactory.getLogger(logger);
                            if (warn) {
                                l.warn(message);
                            } else {
                                l.info(message);
                            }
                        });
                    }
                    default -> throw new IOException("unknown operation " + op);
                }
            }
        }
        return ops;
    }
}
