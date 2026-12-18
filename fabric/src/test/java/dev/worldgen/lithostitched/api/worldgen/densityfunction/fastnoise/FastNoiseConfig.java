package dev.worldgen.lithostitched.api.worldgen.densityfunction.fastnoise;

/** Stand-in for Lithostitched 1.8.1's noise configs (here one class with a name), for GA2's tests without the mod. */
public class FastNoiseConfig {
    protected final FNL fnl;
    private final String name;
    private final int salt;

    public FastNoiseConfig(String name, float frequency, int salt, FNL.NoiseType type, FNL.FractalType fractal, int octaves, float lacunarity, float gain) {
        this.name = name;
        this.salt = salt;
        this.fnl = new FNL();
        this.fnl.SetFrequency(frequency);
        this.fnl.SetNoiseType(type);
        this.fnl.SetFractalType(fractal);
        this.fnl.SetFractalOctaves(octaves);
        this.fnl.SetFractalLacunarity(lacunarity);
        this.fnl.SetFractalGain(gain);
    }

    /** The fractal settings that the mod's configs leave at their defaults. */
    public FastNoiseConfig strengths(float weighted, float pingPong) {
        this.fnl.SetFractalWeightedStrength(weighted);
        this.fnl.SetFractalPingPongStrength(pingPong);
        return this;
    }

    public FastNoiseConfig bind(long seed) {
        this.fnl.SetSeed((int) seed + this.salt);
        return this;
    }

    public double sample(double x, double y, double z) {
        return this.fnl.GetNoise(x, y, z);
    }

    @Override
    public String toString() {
        return this.name;
    }
}
