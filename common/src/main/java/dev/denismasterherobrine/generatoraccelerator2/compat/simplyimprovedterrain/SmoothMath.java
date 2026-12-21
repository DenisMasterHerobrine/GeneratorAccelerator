package dev.denismasterherobrine.generatoraccelerator2.compat.simplyimprovedterrain;

/**
 * Simply Improved Terrain's smooth functions ({@code ModMath}, {@code ExtraMath} in its 1.20 builds), operation by operation.
 * Compiled density code calls them directly ({@link SimplyImprovedTerrainDensity}).
 */
public final class SmoothMath {
    private SmoothMath() {}

    /** {@code smoothMax(a, b, smoothing, 1 / smoothing)}. A negative {@code smoothing} gives the smooth minimum. */
    public static double smoothMax(double a, double b, double smoothing) {
        double t = fade((b - a) * (1 / smoothing));
        return mix(t, a + 0.25 * smoothing * t, b + 0.25 * smoothing * (1 - t));
    }

    private static double fade(double t) {
        if (t <= -1) {
            return 0;
        }
        if (t <= 1) {
            return 0.5 + t * (0.75 + t * t * -0.25);
        }
        return 1;
    }

    /** {@code SmoothRangeChoice}'s weight of its inner function, for an input near both borders of the range. */
    public static double rangeSlide(double v, double min, double max, double smoothing) {
        double slide = Math.min(v - min, smoothing) * Math.min(v - max, smoothing);
        slide *= 1.0 / (smoothing * smoothing);
        return slide * slide * (3 - 2 * slide);
    }

    /** {@code Mth.lerp}. */
    public static double mix(double t, double from, double to) {
        return from + t * (to - from);
    }
}
