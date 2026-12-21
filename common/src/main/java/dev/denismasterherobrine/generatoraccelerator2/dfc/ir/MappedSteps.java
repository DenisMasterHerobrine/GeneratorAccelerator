package dev.denismasterherobrine.generatoraccelerator2.dfc.ir;

import dev.denismasterherobrine.generatoraccelerator2.dfc.program.Interpreter;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.ExternSamplers;
import dev.denismasterherobrine.generatoraccelerator2.noise.NoiseKernels;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.world.level.levelgen.DensityFunctions;

/**
 * Whether {@code DensityFunctions.Mapped.transform} still computes vanilla's formulas, per type. Programs and analyses carry the
 * formulas themselves. Another mod's formula (Simply Improved Terrain smooths {@code squeeze}) is called through the function instead.
 * Compared by value, as {@link NoiseKernels} compares the noise.
 */
final class MappedSteps {
    private MappedSteps() {}

    private static final Map<Node.MappedType, Boolean> VANILLA = new ConcurrentHashMap<>();

    static boolean vanilla(DensityFunctions.Mapped function, Node.MappedType type) {
        return VANILLA.computeIfAbsent(type, t -> matches(function, t));
    }

    private static boolean matches(DensityFunctions.Mapped function, Node.MappedType type) {
        for (int i = -100; i <= 100; i++) {
            double v = i * 0.0317;
            if (!NoiseKernels.same(function.transform(v), Interpreter.mapped(type, v))) {
                return false;
            }
        }
        return true;
    }

    /** A call of the game's own formula on {@code input}. */
    static Node call(DensityFunctions.Mapped function, Node input) {
        int index = ExternSamplers.register(function, (x, y, z) -> function.transform(x));
        Node zero = new Node.Const(0.0);
        return new Node.StaticCall(ExternSamplers.OWNER, ExternSamplers.NAME, ExternSamplers.DESC,
            List.of(new INode.IntConst(index), input, zero, zero));
    }
}
