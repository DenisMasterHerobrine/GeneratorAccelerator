package dev.denismasterherobrine.generatoraccelerator2.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * {@link RegionReadHeads} on the game's {@code WorldGenRegion}: the head read goes after another mod's head callback and before
 * vanilla's code, the class still writes with computed frames, and a replaced body keeps vanilla's reads.
 */
public class RegionReadHeadsTest {
    private static final String OWNER = "net/minecraft/server/level/WorldGenRegion";
    private static final String BLOCK = "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;";
    private static final String FLUID = "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/material/FluidState;";

    private static ClassNode region() throws Exception {
        try (InputStream in = RegionReadHeadsTest.class.getClassLoader().getResourceAsStream(OWNER + ".class")) {
            assertNotNull(in, OWNER);
            ClassNode node = new ClassNode();
            new ClassReader(in.readAllBytes()).accept(node, ClassReader.SKIP_FRAMES);
            return node;
        }
    }

    private static MethodNode method(ClassNode node, String name, String desc) {
        return node.methods.stream().filter(m -> m.name.equals(name) && m.desc.equals(desc)).findFirst().orElseThrow();
    }

    /** What the mixin merges: a private method answering null. */
    private static void addHead(ClassNode node, String name, String desc) {
        MethodNode m = new MethodNode(Opcodes.ACC_PRIVATE, name, desc, null, null);
        m.instructions.add(new InsnNode(Opcodes.ACONST_NULL));
        m.instructions.add(new InsnNode(Opcodes.ARETURN));
        m.maxStack = 1;
        m.maxLocals = 2;
        node.methods.add(m);
    }

    /** Another mod's head callback, as Mixin places one: before the method's current first instruction. */
    private static MethodInsnNode otherHead(MethodNode m) {
        MethodInsnNode call = new MethodInsnNode(Opcodes.INVOKESTATIC, "other/Mod", "head", "()V", false);
        m.instructions.insertBefore(m.instructions.getFirst(), call);
        return call;
    }

    private static AbstractInsnNode real(AbstractInsnNode insn) {
        while (insn instanceof LabelNode || insn instanceof LineNumberNode) {
            insn = insn.getNext();
        }
        return insn;
    }

    @Test
    void headReadSitsBetweenOtherCallbacksAndVanilla() throws Exception {
        ClassNode node = region();
        assertTrue(RegionReadHeads.target(node));
        RegionReadHeads.mark(node);
        MethodNode get = method(node, "getBlockState", BLOCK);
        AbstractInsnNode vanilla = get.instructions.getFirst();
        MethodInsnNode other = otherHead(get);
        addHead(node, "ga2$readBlockHead", BLOCK);
        addHead(node, "ga2$readFluidHead", FLUID);
        assertEquals(2, RegionReadHeads.install(node));

        AbstractInsnNode insn = get.instructions.getFirst();
        assertEquals(other, insn);
        insn = insn.getNext();
        assertEquals(Opcodes.ALOAD, insn.getOpcode());
        assertEquals(0, ((VarInsnNode) insn).var);
        insn = insn.getNext();
        assertEquals(1, ((VarInsnNode) insn).var);
        insn = insn.getNext();
        MethodInsnNode call = assertInstanceOf(MethodInsnNode.class, insn);
        assertEquals(Opcodes.INVOKESPECIAL, call.getOpcode());
        assertEquals(OWNER, call.owner);
        assertEquals("ga2$readBlockHead", call.name);
        assertEquals(Opcodes.DUP, (insn = insn.getNext()).getOpcode());
        JumpInsnNode jump = assertInstanceOf(JumpInsnNode.class, insn = insn.getNext());
        assertEquals(Opcodes.IFNULL, jump.getOpcode());
        assertEquals(Opcodes.ARETURN, (insn = insn.getNext()).getOpcode());
        assertEquals(jump.label, insn = insn.getNext());
        assertEquals(Opcodes.POP, (insn = insn.getNext()).getOpcode());
        assertEquals(vanilla, insn.getNext());

        MethodNode fluid = method(node, "getFluidState", FLUID);
        MethodInsnNode fluidCall = assertInstanceOf(MethodInsnNode.class, real(fluid.instructions.getFirst()).getNext().getNext());
        assertEquals("ga2$readFluidHead", fluidCall.name);

        // the class still writes: stack heights and frames agree with the inserted code
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES) {
            @Override
            protected String getCommonSuperClass(String a, String b) {
                return "java/lang/Object";
            }
        };
        node.accept(writer);
        assertTrue(writer.toByteArray().length > 0);
    }

    @Test
    void replacedBodyKeepsVanillaReads() throws Exception {
        ClassNode node = region();
        RegionReadHeads.mark(node);
        MethodNode get = method(node, "getBlockState", BLOCK);
        // another mod's overwrite: a new body
        InsnList body = new InsnList();
        body.add(new InsnNode(Opcodes.ACONST_NULL));
        body.add(new InsnNode(Opcodes.ARETURN));
        get.instructions = body;
        addHead(node, "ga2$readBlockHead", BLOCK);
        addHead(node, "ga2$readFluidHead", FLUID);
        assertEquals(1, RegionReadHeads.install(node));
        assertEquals(Opcodes.ACONST_NULL, get.instructions.getFirst().getOpcode());
    }

    @Test
    void unmarkedClassGetsNothing() throws Exception {
        ClassNode node = region();
        addHead(node, "ga2$readBlockHead", BLOCK);
        addHead(node, "ga2$readFluidHead", FLUID);
        assertEquals(0, RegionReadHeads.install(node));
    }
}
