package dev.denismasterherobrine.generatoraccelerator2.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/** Code of an inspected method that sits in another method of the class: the body a {@code @WrapMethod} moved, and lambdas. */
class MergedMethodsTest {
    private static final String OWN = "dev.denismasterherobrine.generatoraccelerator2.";
    private static final String OTHER = "com.example.other.mixin.OtherMixin";
    private static final String TARGET = "test/Target";
    private static final Handle METAFACTORY = new Handle(Opcodes.H_INVOKESTATIC, "java/lang/invoke/LambdaMetafactory", "metafactory",
        "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;",
        false);

    @Test
    void changesInsideAWrappedBodyCount() {
        MethodNode handler = merged("handler$zza000$other$onSearch");
        MethodNode body = calling(Opcodes.ACC_PRIVATE, "search$mixinextras$wrapped$0", handler);
        assertEquals(List.of(OTHER), changes(new MethodNode(Opcodes.ACC_PUBLIC, "search", "()V", null, null), body, handler));
        // the copy of a method nobody asked about does not count
        assertEquals(List.of(), changes(calling(Opcodes.ACC_PRIVATE, "other$mixinextras$wrapped$0", handler), handler));
    }

    @Test
    void changesInsideALambdaCountUnderEveryName() {
        MethodNode handler = merged("handler$zza000$other$inLambda");
        for (String name : List.of("lambda$search$0", "method_12345", "m_12345_")) {
            MethodNode lambda = calling(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, name, handler);
            assertEquals(List.of(OTHER), changes(creating("search", lambda), lambda, handler), name);
            // a method reference names a method of its own, which is not the inspected method's code
            MethodNode referenced = calling(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC, name, handler);
            assertEquals(List.of(), changes(creating("search", referenced), referenced, handler), name);
        }
    }

    private static List<String> changes(MethodNode... methods) {
        ClassNode target = new ClassNode();
        target.name = TARGET;
        target.methods = new ArrayList<>(List.of(methods));
        return MergedMethods.foreignChanges(target, List.of("search"), List.of(), MergedMethods.Mode.BYPASS, OWN);
    }

    private static MethodNode calling(int access, String name, MethodNode callee) {
        MethodNode m = new MethodNode(access, name, "()V", null, null);
        m.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, TARGET, callee.name, callee.desc, false));
        m.instructions.add(new InsnNode(Opcodes.RETURN));
        return m;
    }

    /** A method that makes a {@code Runnable} of {@code body}. */
    private static MethodNode creating(String name, MethodNode body) {
        MethodNode m = new MethodNode(Opcodes.ACC_PUBLIC, name, "()V", null, null);
        m.instructions.add(new InvokeDynamicInsnNode("run", "()Ljava/lang/Runnable;", METAFACTORY, Type.getType("()V"),
            new Handle(Opcodes.H_INVOKESTATIC, TARGET, body.name, body.desc, false), Type.getType("()V")));
        m.instructions.add(new InsnNode(Opcodes.POP));
        m.instructions.add(new InsnNode(Opcodes.RETURN));
        return m;
    }

    private static MethodNode merged(String name) {
        MethodNode m = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC, name, "()V", null, null);
        AnnotationNode a = new AnnotationNode("Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;");
        a.values = new ArrayList<>(List.of("mixin", OTHER));
        m.visibleAnnotations = new ArrayList<>(List.of(a));
        m.instructions.add(new InsnNode(Opcodes.RETURN));
        return m;
    }
}
