package dev.denismasterherobrine.generatoraccelerator2.fluid;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The blocks other than fluids in a chunk's post-processing ({@code LevelChunk.postProcessGeneration}), where vanilla does work
 * without effect.
 *
 * <p>For each such block vanilla asks the block's shape update towards its six neighbours ({@code Block.updateFromNeighbourShapes})
 * and writes the result back ({@code Level.setBlock}). {@code BlockBehaviour.updateShape} returns the state unchanged. A block whose
 * class keeps that method, along its classes up to {@code BlockBehaviour}, gets its own state back. Its six neighbour reads are
 * left out ({@link #isStatic}). A write of the state the chunk already holds changes nothing: {@code LevelChunk.setBlockState}
 * returns null, and so {@code Level.setBlock} returns false without any update. Such a write is left out too. Off when another
 * mod changes the calls or the methods behind them (hooks {@code fluids.postProcessShapes} and {@code fluids.postProcessWrites}),
 * or with {@code -Dgeneratoraccelerator2.fluids.postProcessShapes=false}.
 */
public final class PostProcessShapes {
    private PostProcessShapes() {}

    private static final boolean ENABLED = !"false".equals(System.getProperty("generatoraccelerator2.fluids.postProcessShapes"));
    private static final HookTargets.Hook SHAPES = HookTargets.hook(HookTargets.POST_PROCESS_SHAPES);
    private static final HookTargets.Hook WRITES = HookTargets.hook(HookTargets.POST_PROCESS_WRITES);
    /** The parameters of {@code BlockBehaviour.updateShape}, under any name the mappings give it. */
    private static final Class<?>[] UPDATE_SHAPE = { BlockState.class, Direction.class, BlockState.class, LevelAccessor.class, BlockPos.class, BlockPos.class };

    /** Blocks asked their shape update, updates left out, writes asked, writes left out. */
    public static final LongAdder SHAPES_ASKED = new LongAdder(), SHAPES_LEFT_OUT = new LongAdder(), WRITES_ASKED = new LongAdder(), WRITES_LEFT_OUT = new LongAdder();

    private static final ClassValue<Boolean> STATIC = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            for (Class<?> c = type; c != null && c != BlockBehaviour.class; c = c.getSuperclass()) {
                if (declaresUpdateShape(c)) {
                    return false;
                }
            }
            return true;
        }
    };

    public static boolean shapesOn() {
        return ENABLED && SHAPES.allowed();
    }

    public static boolean writesOn() {
        return ENABLED && WRITES.allowed();
    }

    /** True when {@code block}'s shape update returns its state unchanged, whatever the neighbours are. */
    public static boolean isStatic(Block block) {
        return STATIC.get(block.getClass());
    }

    /**
     * True when {@code type} declares a method with {@code updateShape}'s parameters and a state result. Any name counts, so an
     * override is found under every mapping. A class whose methods cannot be listed counts as declaring it.
     */
    private static boolean declaresUpdateShape(Class<?> type) {
        try {
            for (Method m : type.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers()) && m.getReturnType() == BlockState.class && m.getParameterCount() == UPDATE_SHAPE.length) {
                    Class<?>[] params = m.getParameterTypes();
                    boolean same = true;
                    for (int i = 0; i < params.length && same; i++) {
                        same = params[i] == UPDATE_SHAPE[i];
                    }
                    if (same) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Throwable t) {
            // a signature naming a class this side lacks. The update runs as vanilla's.
            return true;
        }
    }
}
