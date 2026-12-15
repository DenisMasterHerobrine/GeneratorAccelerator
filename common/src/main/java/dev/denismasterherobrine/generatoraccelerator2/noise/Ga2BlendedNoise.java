package dev.denismasterherobrine.generatoraccelerator2.noise;

/**
 * Duck interface added to {@code BlendedNoise} by mixin, for the approximation that leaves out the noise's weakest limit octaves
 * ({@code dfc.runtime.TerrainDetail}). Index 0 is the finest octave, as in {@code BlendedNoise.compute}'s loop.
 */
public interface Ga2BlendedNoise {
    /** GA2's copy of {@code compute} leaves out the limit octaves below {@code count}. A smaller count brings them back. */
    void ga2$setLimitSkip(int count);

    /**
     * Makes the current count final. The octaves below it are removed from the noise's own levels, so vanilla's method and any other
     * reader of the levels skip them the way they skip a level vanilla never made.
     */
    void ga2$fixLimitSkip();

    /** The current count, 0 for the exact noise. */
    int ga2$limitOctavesSkipped();

    /** {@code compute} runs {@code pending} before it reads the octaves, until this is called with null. */
    void ga2$setPending(Runnable pending);
}
