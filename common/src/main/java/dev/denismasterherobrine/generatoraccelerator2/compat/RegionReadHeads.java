package dev.denismasterherobrine.generatoraccelerator2.compat;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.platform.Names;

import java.util.Map;
import java.util.WeakHashMap;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.slf4j.Logger;

/**
 * Puts the region's block and fluid reads ({@code WorldGenRegionReadsMixin}) at the head of {@code WorldGenRegion.getBlockState}
 * and {@code getFluidState} as plain bytecode. An {@code @Inject} there built a {@code CallbackInfoReturnable} on every block read
 * of every feature. The inserted code is
 * <pre>{@code
 *   BlockState s = this.ga2$readBlockHead(pos);
 *   if (s != null) return s;
 * }</pre>
 * The call goes to the mixin's own merged method, so {@link MergedMethods} still reads it as GA2's handler: other mods' code before
 * it runs, code after it is skipped, and the hook reads as changed then. {@link #mark} records each method's first instruction
 * before any mixin is applied ({@code preApply}). {@link #install} inserts right before it once the mixins are applied
 * ({@code postApply}), which is where an {@code @Inject} at {@code HEAD} of a late mixin sat: after the other mods' head callbacks,
 * before vanilla's code. Mixin writes the class with computed frames and stack sizes, so the code adds no frames.
 */
public final class RegionReadHeads {
    private static final Logger LOGGER = Ga2Log.get("Compat");
    private static final String OWNER = "net/minecraft/server/level/WorldGenRegion";
    /**
     * Vanilla method, its descriptor, and the mixin's head method that answers it.
     */
    private static final String[][] METHODS = {
            {"getBlockState", "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;", "ga2$readBlockHead"},
            {"getFluidState", "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/material/FluidState;", "ga2$readFluidHead"}};

    /**
     * First instruction of each method of {@link #METHODS}, by class node, as {@link #mark} found it.
     */
    private static final Map<ClassNode, AbstractInsnNode[]> FIRST = new WeakHashMap<>();

    private RegionReadHeads() {
    }

    /**
     * Whether {@code targetClass} is {@code WorldGenRegion} in the running game.
     */
    public static boolean target(ClassNode targetClass) {
        return targetClass.name.equals(Names.runtimeClass(OWNER));
    }

    /**
     * Records the first instruction of each read method, before any mixin changes the class.
     */
    public static synchronized void mark(ClassNode targetClass) {
        AbstractInsnNode[] first = new AbstractInsnNode[METHODS.length];
        for (int i = 0; i < METHODS.length; i++) {
            MethodNode m = method(targetClass, Names.runtimeMethod(OWNER, METHODS[i][0], METHODS[i][1]), Names.runtimeDesc(METHODS[i][1]));
            first[i] = m != null ? m.instructions.getFirst() : null;
        }
        FIRST.put(targetClass, first);
    }

    /**
     * Inserts the head reads. A method whose recorded first instruction is gone (another mod replaced its body) keeps vanilla's
     * reads, and so does a class {@link #mark} never saw.
     *
     * @return how many methods got the head read
     */
    public static synchronized int install(ClassNode targetClass) {
        AbstractInsnNode[] first = FIRST.remove(targetClass);
        int installed = 0;
        for (int i = 0; i < METHODS.length; i++) {
            String name = Names.runtimeMethod(OWNER, METHODS[i][0], METHODS[i][1]);
            String desc = Names.runtimeDesc(METHODS[i][1]);
            MethodNode m = method(targetClass, name, desc);
            MethodNode head = head(targetClass, METHODS[i][2], desc);
            AbstractInsnNode before = first != null ? first[i] : null;
            if (m == null || head == null || before == null || !m.instructions.contains(before)) {
                LOGGER.warn("{}.{}: region reads left out (method body replaced, or the head read missing)", Names.mojangClass(targetClass.name),
                        METHODS[i][0]);
                continue;
            }
            insert(targetClass, m, head, before);
            installed++;
        }
        return installed;
    }

    /**
     * Inserts {@code r = this.head(arg1); if (r != null) return r;} before {@code before}.
     */
    static void insert(ClassNode owner, MethodNode m, MethodNode head, AbstractInsnNode before) {
        InsnList code = new InsnList();
        LabelNode miss = new LabelNode();
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(new VarInsnNode(Opcodes.ALOAD, 1));
        code.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, owner.name, head.name, head.desc, false));
        code.add(new InsnNode(Opcodes.DUP));
        code.add(new JumpInsnNode(Opcodes.IFNULL, miss));
        code.add(new InsnNode(Opcodes.ARETURN));
        code.add(miss);
        code.add(new InsnNode(Opcodes.POP));
        m.instructions.insertBefore(before, code);
        m.maxStack = Math.max(m.maxStack, 2);
    }

    private static MethodNode method(ClassNode c, String name, String desc) {
        for (MethodNode m : c.methods) {
            if (m.name.equals(name) && m.desc.equals(desc)) {
                return m;
            }
        }
        return null;
    }

    /**
     * The merged head method; Mixin renames a unique method only when its name is taken, keeping the name inside.
     */
    private static MethodNode head(ClassNode c, String name, String desc) {
        for (MethodNode m : c.methods) {
            if (m.name.contains(name) && m.desc.equals(desc) && (m.access & Opcodes.ACC_STATIC) == 0) {
                return m;
            }
        }
        return null;
    }
}
