package dev.denismasterherobrine.generatoraccelerator2.compat.lithostitched;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.ExternSamplers;
import java.lang.reflect.Field;
import java.util.Random;

/**
 * GPU computation of Lithostitched's FastNoiseLite noises ({@code FNL}, FastNoiseLite by Jordan Peck, MIT). The settings are read
 * off the live noise object. Lithostitched binds the object's seed per world before routers compile. This transcription of the 3D
 * path is then checked against the live object on a spread of points. Only a noise that matches on every point gets a GPU form.
 * Any other noise stays a call into Lithostitched's own code, and the dimension's noise stays on the CPU.
 *
 * <p>Covered: every noise type that Lithostitched's configs offer. These are simplex ({@code OpenSimplex2S}) and Perlin, alone or
 * with any fractal, and cellular without one (every distance function and return type, any jitter). Every 3D transform is covered.
 * The configs use doubles for coordinates ({@code FNLfloat = double}) and floats inside.
 */
final class FastNoiseGpu {
    private FastNoiseGpu() {}

    static final String FNL = "dev.worldgen.lithostitched.api.worldgen.densityfunction.fastnoise.FNL";
    private static final int PRIME_X = 501125321, PRIME_Y = 1136930381, PRIME_Z = 1720413743;
    /** Transforms as {@code FNL.TransformType3D} orders them. */
    static final int T_NONE = 0, T_XY = 1, T_XZ = 2, T_OS2 = 3;
    static final int D_EUCLIDEAN = 0, D_EUCLIDEAN_SQ = 1, D_MANHATTAN = 2, D_HYBRID = 3;
    static final int R_CELL_VALUE = 0, R_DISTANCE = 1, R_DISTANCE2 = 2, R_ADD = 3, R_SUB = 4, R_MUL = 5, R_DIV = 6;
    static final int N_SIMPLEX = 0, N_PERLIN = 1;
    static final int F_NONE = 0, F_FBM = 1, F_RIDGED = 2, F_PING_PONG = 3;
    /** Octaves cost GPU time without a limit of their own. No config is near this. */
    private static final int MAX_OCTAVES = 64;

    /** The GPU form of a {@code FastNoiseConfig}. Null when the GPU does not compute it exactly. The reason is then logged once. */
    static ExternSamplers.GpuForm describe(Object config, ExternSamplers.Sampler sampler) {
        try {
            Field f = field(config.getClass(), "fnl");
            Object fnl = f.get(config);
            Class<?> c = fnl.getClass();
            if (!c.getName().equals(FNL)) {
                return null;
            }
            String noise = name(c, fnl, "mNoiseType");
            int transform = switch (name(c, fnl, "mTransformType3D")) {
                case "None" -> T_NONE;
                case "ImproveXYPlanes" -> T_XY;
                case "ImproveXZPlanes" -> T_XZ;
                case "DefaultOpenSimplex2" -> T_OS2;
                default -> -1;
            };
            // the domain warps are no fractals to GetNoise
            int fractal = switch (name(c, fnl, "mFractalType")) {
                case "None", "DomainWarpProgressive", "DomainWarpIndependent" -> F_NONE;
                case "FBm" -> F_FBM;
                case "Ridged" -> F_RIDGED;
                case "PingPong" -> F_PING_PONG;
                default -> -1;
            };
            if (transform < 0 || fractal < 0) {
                return refuse(config, "settings");
            }
            ExternSamplers.GpuForm form = switch (noise) {
                case "OpenSimplex2S" -> gradientForm(c, fnl, transform, N_SIMPLEX, fractal);
                case "Perlin" -> gradientForm(c, fnl, transform, N_PERLIN, fractal);
                case "Cellular" -> fractal == F_NONE ? cellularForm(c, fnl, transform) : null;
                default -> null;
            };
            if (form == null) {
                return refuse(config, "noise " + noise + ", fractal " + name(c, fnl, "mFractalType") + " and its settings");
            }
            // Checked against the live object on a spread of points: block-scale coordinates, fractions, far out, negative.
            Random r = new Random(0x6E6F697365L);
            for (int i = 0; i < 1024; i++) {
                double span = i < 512 ? 4096.0 : 3.0e7;
                double x = (r.nextDouble() * 2.0 - 1.0) * span, y = (r.nextDouble() * 2.0 - 1.0) * 512.0, z = (r.nextDouble() * 2.0 - 1.0) * span;
                if ((i & 3) == 0) {
                    x = Math.floor(x);
                    y = Math.floor(y);
                    z = Math.floor(z);
                }
                float want = (float) sampler.sample(x, y, z);
                float got = sample(form, x, y, z);
                if (Float.floatToRawIntBits(want) != Float.floatToRawIntBits(got)) {
                    return refuse(config, "the transcription differs at " + x + ", " + y + ", " + z + " (" + want + " vs " + got + ")");
                }
            }
            return form;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return refuse(config, e.toString());
        }
    }

    /** The settings and the gradients of a simplex or Perlin noise. Null when they are not what {@link #gradient} expects. */
    private static ExternSamplers.GpuForm gradientForm(Class<?> c, Object fnl, int transform, int type, int fractal) throws ReflectiveOperationException {
        float[] table = (float[]) field(c, "Gradients3D").get(null);
        int octaves = field(c, "mOctaves").getInt(fnl);
        if (table == null || table.length != 256 || fractal != F_NONE && octaves > MAX_OCTAVES) {
            return null;
        }
        int[] ints = { field(c, "mSeed").getInt(fnl), transform, type, fractal, octaves };
        float[] floats = { field(c, "mFrequency").getFloat(fnl), field(c, "mLacunarity").getFloat(fnl), field(c, "mGain").getFloat(fnl),
            field(c, "mWeightedStrength").getFloat(fnl), field(c, "mPingPongStrength").getFloat(fnl), field(c, "mFractalBounding").getFloat(fnl) };
        return new ExternSamplers.GpuForm(ExternSamplers.GpuForm.FNL_GRADIENT, ints, floats, table);
    }

    /** The settings and the random vectors of a cellular noise. Null when they are not what {@link #cellular} expects. */
    private static ExternSamplers.GpuForm cellularForm(Class<?> c, Object fnl, int transform) throws ReflectiveOperationException {
        int dist = switch (name(c, fnl, "mCellularDistanceFunction")) {
            case "Euclidean" -> D_EUCLIDEAN;
            case "EuclideanSq" -> D_EUCLIDEAN_SQ;
            case "Manhattan" -> D_MANHATTAN;
            case "Hybrid" -> D_HYBRID;
            default -> -1;
        };
        int ret = switch (name(c, fnl, "mCellularReturnType")) {
            case "CellValue" -> R_CELL_VALUE;
            case "Distance" -> R_DISTANCE;
            case "Distance2" -> R_DISTANCE2;
            case "Distance2Add" -> R_ADD;
            case "Distance2Sub" -> R_SUB;
            case "Distance2Mul" -> R_MUL;
            case "Distance2Div" -> R_DIV;
            default -> -1;
        };
        float[] table = (float[]) field(c, "RandVecs3D").get(null);
        if (dist < 0 || ret < 0 || table == null || table.length != 1024) {
            return null;
        }
        int[] ints = { field(c, "mSeed").getInt(fnl), transform, dist, ret };
        float[] floats = { field(c, "mFrequency").getFloat(fnl), field(c, "mCellularJitterModifier").getFloat(fnl) };
        return new ExternSamplers.GpuForm(ExternSamplers.GpuForm.FNL_CELLULAR, ints, floats, table);
    }

    private static ExternSamplers.GpuForm refuse(Object config, String why) {
        Ga2Log.get("Compat").info("Lithostitched fast noise {} -> CPU on GPU path: {}", config, why);
        return null;
    }

    private static Field field(Class<?> c, String name) throws NoSuchFieldException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException e) {
                // the superclass may declare it
            } catch (LinkageError e) {
                throw new NoSuchFieldException(name + " (" + k.getName() + " names a class this side does not have)");
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static String name(Class<?> c, Object o, String field) throws ReflectiveOperationException {
        Object v = field(c, field).get(o);
        return v instanceof Enum<?> e ? e.name() : String.valueOf(v);
    }

    private static float max(float a, float b) {
        return a > b ? a : b;
    }

    private static float min(float a, float b) {
        return a < b ? a : b;
    }

    private static float abs(float f) {
        return f < 0 ? -f : f;
    }

    private static int round(double f) {
        return f >= 0.0 ? (int) (f + 0.5) : (int) (f - 0.5);
    }

    private static int floor(double f) {
        return f >= 0.0 ? (int) f : (int) f - 1;
    }

    private static float lerp(float a, float b, float t) {
        return a + t * (b - a);
    }

    /** {@code FNL.GetNoise(x, y, z)} as the GPU computes it: the frequency, the transform, then the noise. */
    static float sample(ExternSamplers.GpuForm form, double x, double y, double z) {
        float freq = form.floats()[0];
        x *= freq;
        y *= freq;
        z *= freq;
        int transform = form.ints()[1];
        if (transform == T_XY) {
            double xy = x + y;
            double s2 = xy * -0.211324865405187;
            z *= 0.577350269189626;
            x += s2 - z;
            y = y + s2 - z;
            z += xy * 0.577350269189626;
        } else if (transform == T_XZ) {
            double xz = x + z;
            double s2 = xz * -0.211324865405187;
            y *= 0.577350269189626;
            x += s2 - y;
            z += s2 - y;
            y += xz * 0.577350269189626;
        } else if (transform == T_OS2) {
            double r3 = 2.0 / 3.0;
            double r = (x + y + z) * r3;
            x = r - x;
            y = r - y;
            z = r - z;
        }
        return form.kind() == ExternSamplers.GpuForm.FNL_CELLULAR ? cellular(form.ints(), form.floats(), form.table(), x, y, z)
            : gradient(form.ints(), form.floats(), form.table(), x, y, z);
    }

    /** {@code GenFractalFBm}, {@code GenFractalRidged}, {@code GenFractalPingPong}, or one noise. */
    private static float gradient(int[] p, float[] fp, float[] gr, double x, double y, double z) {
        int seed = p[0], type = p[2], fractal = p[3], octaves = p[4];
        if (fractal == F_NONE) {
            return type == N_SIMPLEX ? simplex(gr, seed, x, y, z) : perlin(gr, seed, x, y, z);
        }
        float lacunarity = fp[1], gain = fp[2], weighted = fp[3], pingPong = fp[4];
        float sum = 0.0f, amp = fp[5];
        for (int i = 0; i < octaves; i++) {
            float n = type == N_SIMPLEX ? simplex(gr, seed, x, y, z) : perlin(gr, seed, x, y, z);
            seed++;
            float w;
            if (fractal == F_FBM) {
                sum += n * amp;
                w = (n + 1.0f) * 0.5f;
            } else if (fractal == F_RIDGED) {
                n = abs(n);
                sum += (n * -2.0f + 1.0f) * amp;
                w = 1.0f - n;
            } else {
                float t = (n + 1.0f) * pingPong;
                t -= (int) (t * 0.5f) * 2;
                w = t < 1.0f ? t : 2.0f - t;
                sum += (w - 0.5f) * 2.0f * amp;
            }
            amp *= lerp(1.0f, w, weighted);
            x *= lacunarity;
            y *= lacunarity;
            z *= lacunarity;
            amp *= gain;
        }
        return sum;
    }

    /** {@code GradCoord}. */
    private static float grad(float[] gr, int seed, int x, int y, int z, float dx, float dy, float dz) {
        int hash = (seed ^ x ^ y ^ z) * 668265261;
        hash ^= hash >> 15;
        hash &= 252;
        return dx * gr[hash] + dy * gr[hash | 1] + dz * gr[hash | 2];
    }

    /** What one lattice point adds to a simplex noise: its falloff to the fourth power times its gradient. */
    private static float lobe(float[] gr, int seed, int x, int y, int z, float a, float dx, float dy, float dz) {
        return a * a * (a * a) * grad(gr, seed, x, y, z, dx, dy, dz);
    }

    /**
     * {@code SingleOpenSimplex2S}. Two cubic lattices, the second one offset by half a cell and with its own seed. From each, the
     * nearest point and those of its neighbours that reach the position.
     */
    private static float simplex(float[] gr, int seed, double x, double y, double z) {
        int i = floor(x), j = floor(y), k = floor(z);
        float xi = (float) (x - i), yi = (float) (y - j), zi = (float) (z - k);
        i *= PRIME_X;
        j *= PRIME_Y;
        k *= PRIME_Z;
        int seed2 = seed + 1293373;
        // -1 where the nearest point is the next one, else 0
        int xm = (int) (-0.5f - xi), ym = (int) (-0.5f - yi), zm = (int) (-0.5f - zi);
        float x0 = xi + xm, y0 = yi + ym, z0 = zi + zm;
        float a0 = 0.75f - x0 * x0 - y0 * y0 - z0 * z0;
        float x1 = xi - 0.5f, y1 = yi - 0.5f, z1 = zi - 0.5f;
        float a1 = 0.75f - x1 * x1 - y1 * y1 - z1 * z1;
        // the first lattice: the nearest point's coordinate and its neighbour's
        int xn = i + (xm & PRIME_X), yn = j + (ym & PRIME_Y), zn = k + (zm & PRIME_Z);
        int xo = i + (~xm & PRIME_X), yo = j + (~ym & PRIME_Y), zo = k + (~zm & PRIME_Z);
        // the second lattice: the same
        int xp = i + PRIME_X, yp = j + PRIME_Y, zp = k + PRIME_Z;
        int xq = i + (xm & PRIME_X * 2), yq = j + (ym & PRIME_Y * 2), zq = k + (zm & PRIME_Z * 2);
        float sx = xm | 1, sy = ym | 1, sz = zm | 1;
        float xf0 = ((xm | 1) << 1) * x1, yf0 = ((ym | 1) << 1) * y1, zf0 = ((zm | 1) << 1) * z1;
        float xf1 = (-2 - (xm << 2)) * x1 - 1.0f, yf1 = (-2 - (ym << 2)) * y1 - 1.0f, zf1 = (-2 - (zm << 2)) * z1 - 1.0f;
        float value = lobe(gr, seed, xn, yn, zn, a0, x0, y0, z0);
        value += lobe(gr, seed2, xp, yp, zp, a1, x1, y1, z1);
        boolean skipX = false, skipY = false, skipZ = false;
        float a = xf0 + a0;
        if (a > 0.0f) {
            value += lobe(gr, seed, xo, yn, zn, a, x0 - sx, y0, z0);
        } else {
            a = yf0 + zf0 + a0;
            if (a > 0.0f) {
                value += lobe(gr, seed, xn, yo, zo, a, x0, y0 - sy, z0 - sz);
            }
            a = xf1 + a1;
            if (a > 0.0f) {
                value += lobe(gr, seed2, xq, yp, zp, a, sx + x1, y1, z1);
                skipX = true;
            }
        }
        a = yf0 + a0;
        if (a > 0.0f) {
            value += lobe(gr, seed, xn, yo, zn, a, x0, y0 - sy, z0);
        } else {
            a = xf0 + zf0 + a0;
            if (a > 0.0f) {
                value += lobe(gr, seed, xo, yn, zo, a, x0 - sx, y0, z0 - sz);
            }
            a = yf1 + a1;
            if (a > 0.0f) {
                value += lobe(gr, seed2, xp, yq, zp, a, x1, sy + y1, z1);
                skipY = true;
            }
        }
        a = zf0 + a0;
        if (a > 0.0f) {
            value += lobe(gr, seed, xn, yn, zo, a, x0, y0, z0 - sz);
        } else {
            a = xf0 + yf0 + a0;
            if (a > 0.0f) {
                value += lobe(gr, seed, xo, yo, zn, a, x0 - sx, y0 - sy, z0);
            }
            a = zf1 + a1;
            if (a > 0.0f) {
                value += lobe(gr, seed2, xp, yp, zq, a, x1, y1, sz + z1);
                skipZ = true;
            }
        }
        a = yf1 + zf1 + a1;
        if (!skipX && a > 0.0f) {
            value += lobe(gr, seed2, xp, yq, zq, a, x1, sy + y1, sz + z1);
        }
        a = xf1 + zf1 + a1;
        if (!skipY && a > 0.0f) {
            value += lobe(gr, seed2, xq, yp, zq, a, sx + x1, y1, sz + z1);
        }
        a = xf1 + yf1 + a1;
        if (!skipZ && a > 0.0f) {
            value += lobe(gr, seed2, xq, yq, zp, a, sx + x1, sy + y1, z1);
        }
        return value * 9.046026f;
    }

    /** {@code InterpQuintic}. */
    private static float quintic(float t) {
        return t * t * t * (t * (t * 6.0f - 15.0f) + 10.0f);
    }

    /** {@code SinglePerlin}. */
    private static float perlin(float[] gr, int seed, double x, double y, double z) {
        int i = floor(x), j = floor(y), k = floor(z);
        float xa = (float) (x - i), ya = (float) (y - j), za = (float) (z - k);
        float xb = xa - 1.0f, yb = ya - 1.0f, zb = za - 1.0f;
        float u = quintic(xa), v = quintic(ya), w = quintic(za);
        i *= PRIME_X;
        j *= PRIME_Y;
        k *= PRIME_Z;
        int i1 = i + PRIME_X, j1 = j + PRIME_Y, k1 = k + PRIME_Z;
        float f00 = lerp(grad(gr, seed, i, j, k, xa, ya, za), grad(gr, seed, i1, j, k, xb, ya, za), u);
        float f10 = lerp(grad(gr, seed, i, j1, k, xa, yb, za), grad(gr, seed, i1, j1, k, xb, yb, za), u);
        float f01 = lerp(grad(gr, seed, i, j, k1, xa, ya, zb), grad(gr, seed, i1, j, k1, xb, ya, zb), u);
        float f11 = lerp(grad(gr, seed, i, j1, k1, xa, yb, zb), grad(gr, seed, i1, j1, k1, xb, yb, zb), u);
        return lerp(lerp(f00, f10, v), lerp(f01, f11, v), w) * 0.9649214f;
    }

    /** {@code SingleCellular}. */
    private static float cellular(int[] p, float[] fp, float[] rv, double x, double y, double z) {
        int seed = p[0], dist = p[2], ret = p[3];
        int xr = round(x), yr = round(y), zr = round(z);
        float distance0 = Float.MAX_VALUE, distance1 = Float.MAX_VALUE;
        int closestHash = 0;
        float jitter = 0.39614353f * fp[1];
        int xPrimed = (xr - 1) * PRIME_X;
        int yPrimedBase = (yr - 1) * PRIME_Y;
        int zPrimedBase = (zr - 1) * PRIME_Z;
        for (int xi = xr - 1; xi <= xr + 1; xi++) {
            int yPrimed = yPrimedBase;
            for (int yi = yr - 1; yi <= yr + 1; yi++) {
                int zPrimed = zPrimedBase;
                for (int zi = zr - 1; zi <= zr + 1; zi++) {
                    int hash = (seed ^ xPrimed ^ yPrimed ^ zPrimed) * 668265261;
                    int idx = hash & (255 << 2);
                    float vx = (float) (xi - x) + rv[idx] * jitter;
                    float vy = (float) (yi - y) + rv[idx | 1] * jitter;
                    float vz = (float) (zi - z) + rv[idx | 2] * jitter;
                    float d = switch (dist) {
                        case D_MANHATTAN -> abs(vx) + abs(vy) + abs(vz);
                        case D_HYBRID -> (abs(vx) + abs(vy) + abs(vz)) + (vx * vx + vy * vy + vz * vz);
                        default -> vx * vx + vy * vy + vz * vz;
                    };
                    distance1 = max(min(distance1, d), distance0);
                    if (d < distance0) {
                        distance0 = d;
                        closestHash = hash;
                    }
                    zPrimed += PRIME_Z;
                }
                yPrimed += PRIME_Y;
            }
            xPrimed += PRIME_X;
        }
        if (dist == D_EUCLIDEAN && ret != R_CELL_VALUE) {
            distance0 = (float) Math.sqrt(distance0);
            if (ret != R_DISTANCE) {
                distance1 = (float) Math.sqrt(distance1);
            }
        }
        return switch (ret) {
            case R_CELL_VALUE -> closestHash * (1 / 2147483648.0f);
            case R_DISTANCE -> distance0 - 1;
            case R_DISTANCE2 -> distance1 - 1;
            case R_ADD -> (distance1 + distance0) * 0.5f - 1;
            case R_SUB -> distance1 - distance0 - 1;
            case R_MUL -> distance1 * distance0 * 0.5f - 1;
            default -> distance0 / distance1 - 1;
        };
    }

    /** {@link #sample} in OpenCL. It goes into the GPU program's prelude, with fp64 and no contraction. */
    static final String CL = """
        /* FastAbs: keeps -0.0 as Java's does */
        float fnl_abs(float f) { return f < 0.0f ? -f : f; }
        /* the frequency and the transform */
        double3 fnl_position(int transform, double freq, double x, double y, double z) {
          x *= freq; y *= freq; z *= freq;
          if (transform == 1) {
            double xy = x + y, s2 = xy * -0.211324865405187;
            z *= 0.577350269189626; x += s2 - z; y = y + s2 - z; z += xy * 0.577350269189626;
          } else if (transform == 2) {
            double xz = x + z, s2 = xz * -0.211324865405187;
            y *= 0.577350269189626; x += s2 - y; z += s2 - y; y += xz * 0.577350269189626;
          } else if (transform == 3) {
            double r = (x + y + z) * (2.0 / 3.0);
            x = r - x; y = r - y; z = r - z;
          }
          return (double3) (x, y, z);
        }
        int fnl_floor(double f) { int i = convert_int_sat_rtz(f); return f >= 0.0 ? i : (int) ((uint) i - 1u); }
        float fnl_lerp(float a, float b, float t) { return a + t * (b - a); }
        float fnl_grad(__global const float* gr, int seed, uint x, uint y, uint z, float dx, float dy, float dz) {
          int h = (int) (((uint) seed ^ x ^ y ^ z) * 668265261u);
          h ^= h >> 15;
          h &= 252;
          return dx * gr[h] + dy * gr[h | 1] + dz * gr[h | 2];
        }
        float fnl_lobe(__global const float* gr, int seed, uint x, uint y, uint z, float a, float dx, float dy, float dz) {
          return a * a * (a * a) * fnl_grad(gr, seed, x, y, z, dx, dy, dz);
        }
        NI float fnl_simplex(__global const float* gr, int seed, double x, double y, double z) {
          int fi = fnl_floor(x), fj = fnl_floor(y), fk = fnl_floor(z);
          float xi = (float) (x - (double) fi), yi = (float) (y - (double) fj), zi = (float) (z - (double) fk);
          uint i = (uint) fi * 501125321u, j = (uint) fj * 1136930381u, k = (uint) fk * 1720413743u;
          int seed2 = (int) ((uint) seed + 1293373u);
          int xm = convert_int_sat_rtz(-0.5f - xi), ym = convert_int_sat_rtz(-0.5f - yi), zm = convert_int_sat_rtz(-0.5f - zi);
          float x0 = xi + (float) xm, y0 = yi + (float) ym, z0 = zi + (float) zm;
          float a0 = 0.75f - x0 * x0 - y0 * y0 - z0 * z0;
          float x1 = xi - 0.5f, y1 = yi - 0.5f, z1 = zi - 0.5f;
          float a1 = 0.75f - x1 * x1 - y1 * y1 - z1 * z1;
          uint xn = i + ((uint) xm & 501125321u), yn = j + ((uint) ym & 1136930381u), zn = k + ((uint) zm & 1720413743u);
          uint xo = i + (~(uint) xm & 501125321u), yo = j + (~(uint) ym & 1136930381u), zo = k + (~(uint) zm & 1720413743u);
          uint xp = i + 501125321u, yp = j + 1136930381u, zp = k + 1720413743u;
          uint xq = i + ((uint) xm & 1002250642u), yq = j + ((uint) ym & 2273860762u), zq = k + ((uint) zm & 3440827486u);
          float sx = (float) (xm | 1), sy = (float) (ym | 1), sz = (float) (zm | 1);
          float xf0 = (float) (int) ((uint) (xm | 1) << 1) * x1, yf0 = (float) (int) ((uint) (ym | 1) << 1) * y1, zf0 = (float) (int) ((uint) (zm | 1) << 1) * z1;
          float xf1 = (float) (int) (0xFFFFFFFEu - ((uint) xm << 2)) * x1 - 1.0f, yf1 = (float) (int) (0xFFFFFFFEu - ((uint) ym << 2)) * y1 - 1.0f,
            zf1 = (float) (int) (0xFFFFFFFEu - ((uint) zm << 2)) * z1 - 1.0f;
          float value = fnl_lobe(gr, seed, xn, yn, zn, a0, x0, y0, z0);
          value += fnl_lobe(gr, seed2, xp, yp, zp, a1, x1, y1, z1);
          bool skipX = false, skipY = false, skipZ = false;
          float a = xf0 + a0;
          if (a > 0.0f) {
            value += fnl_lobe(gr, seed, xo, yn, zn, a, x0 - sx, y0, z0);
          } else {
            a = yf0 + zf0 + a0;
            if (a > 0.0f) value += fnl_lobe(gr, seed, xn, yo, zo, a, x0, y0 - sy, z0 - sz);
            a = xf1 + a1;
            if (a > 0.0f) { value += fnl_lobe(gr, seed2, xq, yp, zp, a, sx + x1, y1, z1); skipX = true; }
          }
          a = yf0 + a0;
          if (a > 0.0f) {
            value += fnl_lobe(gr, seed, xn, yo, zn, a, x0, y0 - sy, z0);
          } else {
            a = xf0 + zf0 + a0;
            if (a > 0.0f) value += fnl_lobe(gr, seed, xo, yn, zo, a, x0 - sx, y0, z0 - sz);
            a = yf1 + a1;
            if (a > 0.0f) { value += fnl_lobe(gr, seed2, xp, yq, zp, a, x1, sy + y1, z1); skipY = true; }
          }
          a = zf0 + a0;
          if (a > 0.0f) {
            value += fnl_lobe(gr, seed, xn, yn, zo, a, x0, y0, z0 - sz);
          } else {
            a = xf0 + yf0 + a0;
            if (a > 0.0f) value += fnl_lobe(gr, seed, xo, yo, zn, a, x0 - sx, y0 - sy, z0);
            a = zf1 + a1;
            if (a > 0.0f) { value += fnl_lobe(gr, seed2, xp, yp, zq, a, x1, y1, sz + z1); skipZ = true; }
          }
          a = yf1 + zf1 + a1;
          if (!skipX && a > 0.0f) value += fnl_lobe(gr, seed2, xp, yq, zq, a, x1, sy + y1, sz + z1);
          a = xf1 + zf1 + a1;
          if (!skipY && a > 0.0f) value += fnl_lobe(gr, seed2, xq, yp, zq, a, sx + x1, y1, sz + z1);
          a = xf1 + yf1 + a1;
          if (!skipZ && a > 0.0f) value += fnl_lobe(gr, seed2, xq, yq, zp, a, sx + x1, sy + y1, z1);
          return value * 9.046026f;
        }
        float fnl_quintic(float t) { return t * t * t * (t * (t * 6.0f - 15.0f) + 10.0f); }
        NI float fnl_perlin(__global const float* gr, int seed, double x, double y, double z) {
          int fi = fnl_floor(x), fj = fnl_floor(y), fk = fnl_floor(z);
          float xa = (float) (x - (double) fi), ya = (float) (y - (double) fj), za = (float) (z - (double) fk);
          float xb = xa - 1.0f, yb = ya - 1.0f, zb = za - 1.0f;
          float u = fnl_quintic(xa), v = fnl_quintic(ya), w = fnl_quintic(za);
          uint i = (uint) fi * 501125321u, j = (uint) fj * 1136930381u, k = (uint) fk * 1720413743u;
          uint i1 = i + 501125321u, j1 = j + 1136930381u, k1 = k + 1720413743u;
          float f00 = fnl_lerp(fnl_grad(gr, seed, i, j, k, xa, ya, za), fnl_grad(gr, seed, i1, j, k, xb, ya, za), u);
          float f10 = fnl_lerp(fnl_grad(gr, seed, i, j1, k, xa, yb, za), fnl_grad(gr, seed, i1, j1, k, xb, yb, za), u);
          float f01 = fnl_lerp(fnl_grad(gr, seed, i, j, k1, xa, ya, zb), fnl_grad(gr, seed, i1, j, k1, xb, ya, zb), u);
          float f11 = fnl_lerp(fnl_grad(gr, seed, i, j1, k1, xa, yb, zb), fnl_grad(gr, seed, i1, j1, k1, xb, yb, zb), u);
          return fnl_lerp(fnl_lerp(f00, f10, v), fnl_lerp(f01, f11, v), w) * 0.9649214f;
        }
        NI float fnl_gradient(__global const int* p, __global const float* fp, __global const float* gr, double x, double y, double z) {
          int seed = p[0], type = p[2], fractal = p[3];
          double3 at = fnl_position(p[1], (double) fp[0], x, y, z);
          int octaves = fractal == 0 ? 1 : p[4];
          double lacunarity = (double) fp[1];
          float sum = 0.0f, amp = fp[5];
          for (int i = 0; i < octaves; i++) {
            float n = type == 0 ? fnl_simplex(gr, seed, at.x, at.y, at.z) : fnl_perlin(gr, seed, at.x, at.y, at.z);
            if (fractal == 0) return n;
            seed = (int) ((uint) seed + 1u);
            float w;
            if (fractal == 1) {
              sum += n * amp;
              w = (n + 1.0f) * 0.5f;
            } else if (fractal == 2) {
              n = fnl_abs(n);
              sum += (n * -2.0f + 1.0f) * amp;
              w = 1.0f - n;
            } else {
              float t = (n + 1.0f) * fp[4];
              t -= (float) (int) ((uint) convert_int_sat_rtz(t * 0.5f) * 2u);
              w = t < 1.0f ? t : 2.0f - t;
              sum += (w - 0.5f) * 2.0f * amp;
            }
            amp *= fnl_lerp(1.0f, w, fp[3]);
            at.x *= lacunarity; at.y *= lacunarity; at.z *= lacunarity;
            amp *= fp[2];
          }
          return sum;
        }
        float fnl_cellular(__global const int* p, __global const float* fp, __global const float* rv, double x, double y, double z) {
          int seed = p[0], dist = p[2], ret = p[3];
          double3 at = fnl_position(p[1], (double) fp[0], x, y, z);
          x = at.x; y = at.y; z = at.z;
          int xr = convert_int_sat_rtz(x >= 0.0 ? x + 0.5 : x - 0.5);
          int yr = convert_int_sat_rtz(y >= 0.0 ? y + 0.5 : y - 0.5);
          int zr = convert_int_sat_rtz(z >= 0.0 ? z + 0.5 : z - 0.5);
          float d0 = FLT_MAX, d1 = FLT_MAX;
          int closest = 0;
          float jitter = 0.39614353f * fp[1];
          uint xp = (uint) (xr - 1) * 501125321u, ypb = (uint) (yr - 1) * 1136930381u, zpb = (uint) (zr - 1) * 1720413743u;
          for (int xi = xr - 1; xi <= xr + 1; xi++) {
            uint yp = ypb;
            for (int yi = yr - 1; yi <= yr + 1; yi++) {
              uint zp = zpb;
              for (int zi = zr - 1; zi <= zr + 1; zi++) {
                int hash = (int) (((uint) seed ^ xp ^ yp ^ zp) * 668265261u);
                int idx = hash & (255 << 2);
                float vx = (float) ((double) xi - x) + rv[idx] * jitter;
                float vy = (float) ((double) yi - y) + rv[idx | 1] * jitter;
                float vz = (float) ((double) zi - z) + rv[idx | 2] * jitter;
                float d = dist == 2 ? fnl_abs(vx) + fnl_abs(vy) + fnl_abs(vz)
                  : dist == 3 ? (fnl_abs(vx) + fnl_abs(vy) + fnl_abs(vz)) + (vx * vx + vy * vy + vz * vz)
                  : vx * vx + vy * vy + vz * vz;
                float m = d1 < d ? d1 : d;
                d1 = m > d0 ? m : d0;
                if (d < d0) { d0 = d; closest = hash; }
                zp += 1720413743u;
              }
              yp += 1136930381u;
            }
            xp += 501125321u;
          }
          if (dist == 0 && ret != 0) {
            d0 = (float) sqrt((double) d0);
            if (ret != 1) d1 = (float) sqrt((double) d1);
          }
          switch (ret) {
            case 0: return (float) closest * 0x1p-31f;
            case 1: return d0 - 1.0f;
            case 2: return d1 - 1.0f;
            case 3: return (d1 + d0) * 0.5f - 1.0f;
            case 4: return d1 - d0 - 1.0f;
            case 5: return d1 * d0 * 0.5f - 1.0f;
            default: return d0 / d1 - 1.0f;
          }
        }
        /* the setup's checks: each function at given points */
        __kernel void k_fnl_gradient_test(__global const int* oi, __global const float* of, int io, int fo, int to, __global const double* xyz, int n,
                                          __global float* out) {
          int g = get_global_id(0);
          if (g >= n) return;
          out[g] = fnl_gradient(oi + io, of + fo, of + to, xyz[g * 3], xyz[g * 3 + 1], xyz[g * 3 + 2]);
        }
        __kernel void k_fnl_cellular_test(__global const int* oi, __global const float* of, int io, int fo, int to, __global const double* xyz, int n,
                                          __global float* out) {
          int g = get_global_id(0);
          if (g >= n) return;
          out[g] = fnl_cellular(oi + io, of + fo, of + to, xyz[g * 3], xyz[g * 3 + 1], xyz[g * 3 + 2]);
        }
        """;
}
