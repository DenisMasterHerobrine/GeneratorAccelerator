package dev.denismasterherobrine.generatoraccelerator2.carver;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.features.modded.FeatureSafetyScan;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import javax.annotation.Nullable;
import net.minecraft.world.level.levelgen.carver.WorldCarver;
import org.slf4j.Logger;

/**
 * Carves one at a time with modded carvers that keep state between carves. A carver is one registered object for every
 * chunk. Vanilla carves one chunk at a time, and GA2 runs the CARVERS step on several threads. Twilight Forest 4.3 for
 * 1.20.1 keeps a random source in its cave carver and draws from it for the blocks it carves. Two chunks carved at once
 * then stop the game ({@code Accessing LegacyRandomSource from multiple threads}). The class's code is scanned once
 * ({@link FeatureSafetyScan}). The carves of flagged classes run under one lock shared by all of them, so each carve sees
 * the state a single thread would leave it. The start check stays outside the lock. It decides from the random the caller
 * seeds for it. Every other carver keeps carving in parallel.
 *
 * <p>The lock is taken around one carve of one source chunk. A carve only writes the chunk it is given and waits for no
 * other chunk, so a thread that holds this lock never waits for a thread that wants it.
 */
public final class ModdedCarvers {
    private ModdedCarvers() {}

    private static final Logger LOGGER = Ga2Log.get("Carvers");
    /** How many methods of a carver to look through. A carver with more code carves one at a time. */
    private static final int MAX_METHODS = 4000;
    private static final Object SHARED_LOCK = new Object();
    private static final Object NONE = new Object();
    /**
     * Static fields reviewed as no state between carves, which the scan does not count. YUNG's Better Caves 3.1.5: its holder of the
     * liquid region settings per dimension, made when first asked for. A carve only reads it. BetterEnd 21.0.34: the end tunnels'
     * noises for the world's seed. A carve takes them from the field once and makes the same ones when they are for another seed.
     */
    private static final Set<String> REVIEWED = Set.of(
        "com/yungnickyoung/minecraft/bettercaves/worldgen/liquidregion/LiquidRegionsController.INSTANCE",
        "org/betterx/betterend/world/carvers/EndTunnelCarver.cached");
    /** Classes already logged. Several threads may compute a class value at once. */
    private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();

    /** Carves that ran under the lock. */
    public static final LongAdder SERIALIZED = new LongAdder();

    private static final ClassValue<Object> LOCKS = new ClassValue<>() {
        @Override
        protected Object computeValue(Class<?> type) {
            if (type.getName().startsWith("net.minecraft.")) {
                return NONE;
            }
            String shared;
            try {
                shared = FeatureSafetyScan.sharedState(type, true, MAX_METHODS, true, REVIEWED);
            } catch (Throwable t) {
                shared = "its code could not be checked (" + t + ")";
            }
            if (shared == null) {
                return NONE;
            }
            if (LOGGED.add(type.getName())) {
                LOGGER.info("carver {}: {} -> carves serialized", type.getName(), shared);
            }
            return SHARED_LOCK;
        }
    };

    /** The lock to carve with {@code carver} under, or null when its carves may run concurrently. */
    @Nullable
    public static Object lock(WorldCarver<?> carver) {
        Object lock = LOCKS.get(carver.getClass());
        return lock == NONE ? null : lock;
    }
}
