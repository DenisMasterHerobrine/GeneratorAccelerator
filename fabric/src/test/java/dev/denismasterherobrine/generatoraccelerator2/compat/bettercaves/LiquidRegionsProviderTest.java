package dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import dev.denismasterherobrine.generatoraccelerator2.gpu.GpuAquifer;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

/** The method the mixin plugin adds to the GPU aquifer ({@link BetterCavesMixins#provideRegions}), with stand-ins for the mod's types. */
public class LiquidRegionsProviderTest {
    private static final String PROVIDER = "com/yungnickyoung/minecraft/bettercaves/duck/ILiquidRegionsProvider";
    private static final String REGIONS = "com/yungnickyoung/minecraft/bettercaves/worldgen/liquidregion/LiquidRegions";

    /** Stands in for the GPU aquifer. */
    public static class Sample {
        public Object regions;

        public Object liquidRegions() {
            return regions;
        }
    }

    @Test
    void answersThroughTheModsInterface() throws Exception {
        Map<String, byte[]> classes = new HashMap<>();
        ClassWriter provider = new ClassWriter(0);
        provider.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT, PROVIDER, null, "java/lang/Object", null);
        provider.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "bettercaves$getLiquidRegions", "()L" + REGIONS + ";", null, null).visitEnd();
        classes.put(PROVIDER.replace('/', '.'), provider.toByteArray());
        ClassNode regions = new ClassNode();
        regions.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, REGIONS, null, "java/lang/Object", null);
        MethodNode init = new MethodNode(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(1, 1);
        regions.methods.add(init);
        classes.put(REGIONS.replace('/', '.'), write(regions));
        ClassNode sample = read(Sample.class);
        BetterCavesMixins.provideRegions(sample);
        classes.put(Sample.class.getName(), write(sample));

        ClassLoader loader = new ClassLoader(getClass().getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                byte[] bytes = classes.get(name);
                if (bytes == null) {
                    return super.loadClass(name, resolve);
                }
                Class<?> loaded = findLoadedClass(name);
                return loaded != null ? loaded : defineClass(name, bytes, 0, bytes.length);
            }
        };
        Class<?> type = loader.loadClass(Sample.class.getName());
        Object aquifer = type.getConstructor().newInstance();
        Class<?> asked = loader.loadClass(PROVIDER.replace('/', '.'));
        assertSame(asked, type.getInterfaces()[0]);
        assertNull(asked.getMethod("bettercaves$getLiquidRegions").invoke(aquifer));
        Object made = loader.loadClass(REGIONS.replace('/', '.')).getConstructor().newInstance();
        type.getField("regions").set(aquifer, made);
        assertSame(made, asked.getMethod("bettercaves$getLiquidRegions").invoke(aquifer));
    }

    @Test
    void gpuAquiferHasTheAnswer() throws Exception {
        assertEquals(Object.class, GpuAquifer.class.getMethod("liquidRegions").getReturnType());
    }

    private static ClassNode read(Class<?> type) throws IOException {
        try (InputStream in = type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class")) {
            ClassNode node = new ClassNode();
            new ClassReader(in).accept(node, 0);
            return node;
        }
    }

    private static byte[] write(ClassNode node) {
        ClassWriter w = new ClassWriter(0);
        node.accept(w);
        return w.toByteArray();
    }
}
