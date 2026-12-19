package dev.worldgen.lithostitched.api.worldgen.densityfunction.fastnoise;

/**
 * Stand-in for Lithostitched 1.8.1's {@code FNL}, for GA2's tests without the mod: the 3D simplex and Perlin noises with their
 * fractals. The code is the mod's, which is FastNoiseLite with double coordinates (Copyright (c) 2023 Jordan Peck and contributors,
 * MIT License). Other noise types are left out.
 */
public class FNL {
    public enum NoiseType { OpenSimplex2, OpenSimplex2S, Cellular, Perlin, ValueCubic, Value }

    public enum FractalType { None, FBm, Ridged, PingPong, DomainWarpProgressive, DomainWarpIndependent }

    public enum TransformType3D { None, ImproveXYPlanes, ImproveXZPlanes, DefaultOpenSimplex2 }

    private int mSeed = 1337;
    private float mFrequency = 0.01F;
    private NoiseType mNoiseType = NoiseType.OpenSimplex2;
    private TransformType3D mTransformType3D = TransformType3D.DefaultOpenSimplex2;
    private FractalType mFractalType = FractalType.None;
    private int mOctaves = 3;
    private float mLacunarity = 2.0F;
    private float mGain = 0.5F;
    private float mWeightedStrength = 0.0F;
    private float mPingPongStrength = 2.0F;
    private float mFractalBounding = 0.5714286F;
    private static final float[] Gradients3D = gradients();

    /** The twelve edge directions five times, then four of them again. */
    private static float[] gradients() {
        int[][] edges = { { 0, 1, 1 }, { 0, -1, 1 }, { 0, 1, -1 }, { 0, -1, -1 }, { 1, 0, 1 }, { -1, 0, 1 }, { 1, 0, -1 }, { -1, 0, -1 }, { 1, 1, 0 }, { -1, 1, 0 }, { 1, -1, 0 },
            { -1, -1, 0 } };
        int[][] last = { { 1, 1, 0 }, { 0, -1, 1 }, { -1, 1, 0 }, { 0, -1, -1 } };
        float[] g = new float[256];
        for (int i = 0; i < 64; i++) {
            int[] e = i < 60 ? edges[i % 12] : last[i - 60];
            for (int a = 0; a < 3; a++) {
                g[i * 4 + a] = e[a];
            }
        }
        return g;
    }

    public void SetNoiseType(NoiseType noiseType) {
        this.mNoiseType = noiseType;
        this.mTransformType3D = noiseType == NoiseType.OpenSimplex2 || noiseType == NoiseType.OpenSimplex2S ? TransformType3D.DefaultOpenSimplex2 : TransformType3D.None;
    }

    public float GetNoise(double x, double y, double z) {
        x *= this.mFrequency;
        y *= this.mFrequency;
        z *= this.mFrequency;
        if (this.mTransformType3D == TransformType3D.DefaultOpenSimplex2) {
            double r = (x + y + z) * 0.6666666666666666;
            x = r - x;
            y = r - y;
            z = r - z;
        }
        return switch (this.mFractalType) {
            case FBm -> this.GenFractalFBm(x, y, z);
            case Ridged -> this.GenFractalRidged(x, y, z);
            case PingPong -> this.GenFractalPingPong(x, y, z);
            default -> this.GenNoiseSingle(this.mSeed, x, y, z);
        };
    }

    private float GenNoiseSingle(int seed, double x, double y, double z) {
        return switch (this.mNoiseType) {
            case OpenSimplex2S -> this.SingleOpenSimplex2S(seed, x, y, z);
            case Perlin -> this.SinglePerlin(seed, x, y, z);
            default -> throw new UnsupportedOperationException(this.mNoiseType + " is not in the stand-in");
        };
    }

    private float GenFractalFBm(double x, double y, double z) {
        int seed = this.mSeed;
        float sum = 0.0F;
        float amp = this.mFractalBounding;

        for (int i = 0; i < this.mOctaves; i++) {
            float noise = this.GenNoiseSingle(seed++, x, y, z);
            sum += noise * amp;
            amp *= Lerp(1.0F, (noise + 1.0F) * 0.5F, this.mWeightedStrength);
            x *= this.mLacunarity;
            y *= this.mLacunarity;
            z *= this.mLacunarity;
            amp *= this.mGain;
        }

        return sum;
    }

    private float GenFractalRidged(double x, double y, double z) {
        int seed = this.mSeed;
        float sum = 0.0F;
        float amp = this.mFractalBounding;

        for (int i = 0; i < this.mOctaves; i++) {
            float noise = FastAbs(this.GenNoiseSingle(seed++, x, y, z));
            sum += (noise * -2.0F + 1.0F) * amp;
            amp *= Lerp(1.0F, 1.0F - noise, this.mWeightedStrength);
            x *= this.mLacunarity;
            y *= this.mLacunarity;
            z *= this.mLacunarity;
            amp *= this.mGain;
        }

        return sum;
    }

    private float GenFractalPingPong(double x, double y, double z) {
        int seed = this.mSeed;
        float sum = 0.0F;
        float amp = this.mFractalBounding;

        for (int i = 0; i < this.mOctaves; i++) {
            float noise = PingPong((this.GenNoiseSingle(seed++, x, y, z) + 1.0F) * this.mPingPongStrength);
            sum += (noise - 0.5F) * 2.0F * amp;
            amp *= Lerp(1.0F, noise, this.mWeightedStrength);
            x *= this.mLacunarity;
            y *= this.mLacunarity;
            z *= this.mLacunarity;
            amp *= this.mGain;
        }

        return sum;
    }

    private float SingleOpenSimplex2S(int seed, double x, double y, double z) {
        int i = FastFloor(x);
        int j = FastFloor(y);
        int k = FastFloor(z);
        float xi = (float)(x - i);
        float yi = (float)(y - j);
        float zi = (float)(z - k);
        i *= 501125321;
        j *= 1136930381;
        k *= 1720413743;
        int seed2 = seed + 1293373;
        int xNMask = (int)(-0.5F - xi);
        int yNMask = (int)(-0.5F - yi);
        int zNMask = (int)(-0.5F - zi);
        float x0 = xi + xNMask;
        float y0 = yi + yNMask;
        float z0 = zi + zNMask;
        float a0 = 0.75F - x0 * x0 - y0 * y0 - z0 * z0;
        float value = a0 * a0 * (a0 * a0) * GradCoord(seed, i + (xNMask & 501125321), j + (yNMask & 1136930381), k + (zNMask & 1720413743), x0, y0, z0);
        float x1 = xi - 0.5F;
        float y1 = yi - 0.5F;
        float z1 = zi - 0.5F;
        float a1 = 0.75F - x1 * x1 - y1 * y1 - z1 * z1;
        value += a1 * a1 * (a1 * a1) * GradCoord(seed2, i + 501125321, j + 1136930381, k + 1720413743, x1, y1, z1);
        float xAFlipMask0 = ((xNMask | 1) << 1) * x1;
        float yAFlipMask0 = ((yNMask | 1) << 1) * y1;
        float zAFlipMask0 = ((zNMask | 1) << 1) * z1;
        float xAFlipMask1 = (-2 - (xNMask << 2)) * x1 - 1.0F;
        float yAFlipMask1 = (-2 - (yNMask << 2)) * y1 - 1.0F;
        float zAFlipMask1 = (-2 - (zNMask << 2)) * z1 - 1.0F;
        boolean skip5 = false;
        float a2 = xAFlipMask0 + a0;
        if (a2 > 0.0F) {
            float x2 = x0 - (xNMask | 1);
            float y2 = y0;
            float z2 = z0;
            value += a2 * a2 * (a2 * a2) * GradCoord(seed, i + (~xNMask & 501125321), j + (yNMask & 1136930381), k + (zNMask & 1720413743), x2, y2, z2);
        } else {
            float a3 = yAFlipMask0 + zAFlipMask0 + a0;
            if (a3 > 0.0F) {
                float x3 = x0;
                float y3 = y0 - (yNMask | 1);
                float z3 = z0 - (zNMask | 1);
                value += a3 * a3 * (a3 * a3) * GradCoord(seed, i + (xNMask & 501125321), j + (~yNMask & 1136930381), k + (~zNMask & 1720413743), x3, y3, z3);
            }

            float a4 = xAFlipMask1 + a1;
            if (a4 > 0.0F) {
                float x4 = (xNMask | 1) + x1;
                float y4 = y1;
                float z4 = z1;
                value += a4 * a4 * (a4 * a4) * GradCoord(seed2, i + (xNMask & 1002250642), j + 1136930381, k + 1720413743, x4, y4, z4);
                skip5 = true;
            }
        }

        boolean skip9 = false;
        float a6 = yAFlipMask0 + a0;
        if (a6 > 0.0F) {
            float x6 = x0;
            float y6 = y0 - (yNMask | 1);
            float z6 = z0;
            value += a6 * a6 * (a6 * a6) * GradCoord(seed, i + (xNMask & 501125321), j + (~yNMask & 1136930381), k + (zNMask & 1720413743), x6, y6, z6);
        } else {
            float a7 = xAFlipMask0 + zAFlipMask0 + a0;
            if (a7 > 0.0F) {
                float x7 = x0 - (xNMask | 1);
                float y7 = y0;
                float z7 = z0 - (zNMask | 1);
                value += a7 * a7 * (a7 * a7) * GradCoord(seed, i + (~xNMask & 501125321), j + (yNMask & 1136930381), k + (~zNMask & 1720413743), x7, y7, z7);
            }

            float a8 = yAFlipMask1 + a1;
            if (a8 > 0.0F) {
                float x8 = x1;
                float y8 = (yNMask | 1) + y1;
                float z8 = z1;
                value += a8 * a8 * (a8 * a8) * GradCoord(seed2, i + 501125321, j + (yNMask & -2021106534), k + 1720413743, x8, y8, z8);
                skip9 = true;
            }
        }

        boolean skipD = false;
        float aA = zAFlipMask0 + a0;
        if (aA > 0.0F) {
            float xA = x0;
            float yA = y0;
            float zA = z0 - (zNMask | 1);
            value += aA * aA * (aA * aA) * GradCoord(seed, i + (xNMask & 501125321), j + (yNMask & 1136930381), k + (~zNMask & 1720413743), xA, yA, zA);
        } else {
            float aB = xAFlipMask0 + yAFlipMask0 + a0;
            if (aB > 0.0F) {
                float xB = x0 - (xNMask | 1);
                float yB = y0 - (yNMask | 1);
                float zB = z0;
                value += aB * aB * (aB * aB) * GradCoord(seed, i + (~xNMask & 501125321), j + (~yNMask & 1136930381), k + (zNMask & 1720413743), xB, yB, zB);
            }

            float aC = zAFlipMask1 + a1;
            if (aC > 0.0F) {
                float xC = x1;
                float yC = y1;
                float zC = (zNMask | 1) + z1;
                value += aC * aC * (aC * aC) * GradCoord(seed2, i + 501125321, j + 1136930381, k + (zNMask & -854139810), xC, yC, zC);
                skipD = true;
            }
        }

        if (!skip5) {
            float a5 = yAFlipMask1 + zAFlipMask1 + a1;
            if (a5 > 0.0F) {
                float x5 = x1;
                float y5 = (yNMask | 1) + y1;
                float z5 = (zNMask | 1) + z1;
                value += a5 * a5 * (a5 * a5) * GradCoord(seed2, i + 501125321, j + (yNMask & -2021106534), k + (zNMask & -854139810), x5, y5, z5);
            }
        }

        if (!skip9) {
            float a9 = xAFlipMask1 + zAFlipMask1 + a1;
            if (a9 > 0.0F) {
                float x9 = (xNMask | 1) + x1;
                float y9 = y1;
                float z9 = (zNMask | 1) + z1;
                value += a9 * a9 * (a9 * a9) * GradCoord(seed2, i + (xNMask & 1002250642), j + 1136930381, k + (zNMask & -854139810), x9, y9, z9);
            }
        }

        if (!skipD) {
            float aD = xAFlipMask1 + yAFlipMask1 + a1;
            if (aD > 0.0F) {
                float xD = (xNMask | 1) + x1;
                float yD = (yNMask | 1) + y1;
                float zD = z1;
                value += aD * aD * (aD * aD) * GradCoord(seed2, i + (xNMask & 1002250642), j + (yNMask & -2021106534), k + 1720413743, xD, yD, zD);
            }
        }

        return value * 9.046026F;
    }

    private float SinglePerlin(int seed, double x, double y, double z) {
        int x0 = FastFloor(x);
        int y0 = FastFloor(y);
        int z0 = FastFloor(z);
        float xd0 = (float)(x - x0);
        float yd0 = (float)(y - y0);
        float zd0 = (float)(z - z0);
        float xd1 = xd0 - 1.0F;
        float yd1 = yd0 - 1.0F;
        float zd1 = zd0 - 1.0F;
        float xs = InterpQuintic(xd0);
        float ys = InterpQuintic(yd0);
        float zs = InterpQuintic(zd0);
        x0 *= 501125321;
        y0 *= 1136930381;
        z0 *= 1720413743;
        int x1 = x0 + 501125321;
        int y1 = y0 + 1136930381;
        int z1 = z0 + 1720413743;
        float xf00 = Lerp(GradCoord(seed, x0, y0, z0, xd0, yd0, zd0), GradCoord(seed, x1, y0, z0, xd1, yd0, zd0), xs);
        float xf10 = Lerp(GradCoord(seed, x0, y1, z0, xd0, yd1, zd0), GradCoord(seed, x1, y1, z0, xd1, yd1, zd0), xs);
        float xf01 = Lerp(GradCoord(seed, x0, y0, z1, xd0, yd0, zd1), GradCoord(seed, x1, y0, z1, xd1, yd0, zd1), xs);
        float xf11 = Lerp(GradCoord(seed, x0, y1, z1, xd0, yd1, zd1), GradCoord(seed, x1, y1, z1, xd1, yd1, zd1), xs);
        float yf0 = Lerp(xf00, xf10, ys);
        float yf1 = Lerp(xf01, xf11, ys);
        return Lerp(yf0, yf1, zs) * 0.9649214F;
    }

    private static float GradCoord(int seed, int xPrimed, int yPrimed, int zPrimed, float xd, float yd, float zd) {
        int hash = Hash(seed, xPrimed, yPrimed, zPrimed);
        hash ^= hash >> 15;
        hash &= 252;
        float xg = Gradients3D[hash];
        float yg = Gradients3D[hash | 1];
        float zg = Gradients3D[hash | 2];
        return xd * xg + yd * yg + zd * zg;
    }

    private static int Hash(int seed, int xPrimed, int yPrimed, int zPrimed) {
        int hash = seed ^ xPrimed ^ yPrimed ^ zPrimed;
        return hash * 668265261;
    }

    private void CalculateFractalBounding() {
        float gain = FastAbs(this.mGain);
        float amp = gain;
        float ampFractal = 1.0F;

        for (int i = 1; i < this.mOctaves; i++) {
            ampFractal += amp;
            amp *= gain;
        }

        this.mFractalBounding = 1.0F / ampFractal;
    }

    private static float PingPong(float t) {
        t -= (int)(t * 0.5F) * 2;
        return t < 1.0F ? t : 2.0F - t;
    }

    private static float InterpQuintic(float t) {
        return t * t * t * (t * (t * 6.0F - 15.0F) + 10.0F);
    }

    private static float Lerp(float a, float b, float t) {
        return a + t * (b - a);
    }

    private static int FastFloor(double f) {
        return f >= 0.0 ? (int)f : (int)f - 1;
    }

    private static float FastAbs(float f) {
        return f < 0.0F ? -f : f;
    }

    public void SetSeed(int seed) {
        this.mSeed = seed;
    }

    public void SetFrequency(float frequency) {
        this.mFrequency = frequency;
    }

    public void SetFractalType(FNL.FractalType fractalType) {
        this.mFractalType = fractalType;
    }

    public void SetFractalOctaves(int octaves) {
        this.mOctaves = octaves;
        this.CalculateFractalBounding();
    }

    public void SetFractalLacunarity(float lacunarity) {
        this.mLacunarity = lacunarity;
    }

    public void SetFractalGain(float gain) {
        this.mGain = gain;
        this.CalculateFractalBounding();
    }

    public void SetFractalWeightedStrength(float weightedStrength) {
        this.mWeightedStrength = weightedStrength;
    }

    public void SetFractalPingPongStrength(float pingPongStrength) {
        this.mPingPongStrength = pingPongStrength;
    }
}
