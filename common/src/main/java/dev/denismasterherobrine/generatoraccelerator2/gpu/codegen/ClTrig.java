package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import java.util.Random;

/**
 * {@code Math.sin} and {@code Math.cos} as OpenCL C, bit for bit. On x86_64, HotSpot computes both with Intel's libm code. Its result
 * differs from {@code StrictMath}'s in the last bit for about 3% of arguments, and from any GPU's own function more often. This is that
 * algorithm, transcribed from Intel's release (see {@code THIRD_PARTY_NOTICES.txt}): the argument is reduced by multiples of pi/32,
 * a table gives sine and cosine of the multiple, and polynomials add the rest.
 *
 * <p>Another processor or a JVM flag can select another algorithm. So the Java form here is compared with the running JVM's
 * {@code Math} first ({@link #matchesJvm}), and the GPU's results with {@code Math} at the dimension's setup.
 */
public final class ClTrig {
    private ClTrig() {}

    /*
     * Copyright (c) 2014, Intel Corporation. All rights reserved. The tables, the constants and the steps of kernel and large come
     * from s_sin.S and s_cos.S of Intel's libm, under the BSD license in THIRD_PARTY_NOTICES.txt.
     */

    /** For k/64 of a turn: cosine minus sigma, sine (high part, low part), and sigma, a power of two near the cosine. */
    private static final long[] TABLE = {
        0L, 0L, 0L, 0x3FF0000000000000L,
        0xBF73B92E176D6D31L, 0x3FB917A6BC29B42CL, 0xBC3E2718E0000000L, 0x3FF0000000000000L,
        0xBF93AD06011469FBL, 0x3FC8F8B83C69A60BL, 0xBC626D19C0000000L, 0x3FF0000000000000L,
        0xBFA60BEA939D225AL, 0x3FD294062ED59F06L, 0xBC75D28DA0000000L, 0x3FF0000000000000L,
        0xBFB37CA1866B95CFL, 0x3FD87DE2A6AEA963L, 0xBC672CEDE0000000L, 0x3FF0000000000000L,
        0xBFBE3A6873FA1279L, 0x3FDE2B5D3806F63BL, 0x3C5E0D8920000000L, 0x3FF0000000000000L,
        0xBFC592675BC57974L, 0x3FE1C73B39AE68C8L, 0x3C8B25DD20000000L, 0x3FF0000000000000L,
        0xBFCD0DFE53ABA2FDL, 0x3FE44CF325091DD6L, 0x3C68076A20000000L, 0x3FF0000000000000L,
        0x3FCA827999FCEF32L, 0x3FE6A09E667F3BCDL, 0xBC8BDD3420000000L, 0x3FE0000000000000L,
        0x3FC133CC94247758L, 0x3FE8BC806B151741L, 0xBC82C5E120000000L, 0x3FE0000000000000L,
        0x3FAC73B39AE68C87L, 0x3FEA9B66290EA1A3L, 0x3C39F630E0000000L, 0x3FE0000000000000L,
        0xBF9D4A2C7F909C4EL, 0x3FEC38B2F180BDB1L, 0xBC76E0B180000000L, 0x3FE0000000000000L,
        0xBFBE087565455A75L, 0x3FED906BCF328D46L, 0x3C7457E620000000L, 0x3FE0000000000000L,
        0x3FA4A03176ACF82DL, 0x3FEE9F4156C62DDAL, 0x3C8760B1E0000000L, 0x3FD0000000000000L,
        0xBFAC1D1F0E5967D5L, 0x3FEF6297CFF75CB0L, 0x3C75621720000000L, 0x3FD0000000000000L,
        0xBF9BA1650F592F50L, 0x3FEFD88DA3D12526L, 0xBC887DF640000000L, 0x3FC0000000000000L,
        0L, 0x3FF0000000000000L, 0L, 0L,
        0x3F9BA1650F592F50L, 0x3FEFD88DA3D12526L, 0xBC887DF640000000L, 0xBFC0000000000000L,
        0x3FAC1D1F0E5967D5L, 0x3FEF6297CFF75CB0L, 0x3C75621720000000L, 0xBFD0000000000000L,
        0xBFA4A03176ACF82DL, 0x3FEE9F4156C62DDAL, 0x3C8760B1E0000000L, 0xBFD0000000000000L,
        0x3FBE087565455A75L, 0x3FED906BCF328D46L, 0x3C7457E620000000L, 0xBFE0000000000000L,
        0x3F9D4A2C7F909C4EL, 0x3FEC38B2F180BDB1L, 0xBC76E0B180000000L, 0xBFE0000000000000L,
        0xBFAC73B39AE68C87L, 0x3FEA9B66290EA1A3L, 0x3C39F630E0000000L, 0xBFE0000000000000L,
        0xBFC133CC94247758L, 0x3FE8BC806B151741L, 0xBC82C5E120000000L, 0xBFE0000000000000L,
        0xBFCA827999FCEF32L, 0x3FE6A09E667F3BCDL, 0xBC8BDD3420000000L, 0xBFE0000000000000L,
        0x3FCD0DFE53ABA2FDL, 0x3FE44CF325091DD6L, 0x3C68076A20000000L, 0xBFF0000000000000L,
        0x3FC592675BC57974L, 0x3FE1C73B39AE68C8L, 0x3C8B25DD20000000L, 0xBFF0000000000000L,
        0x3FBE3A6873FA1279L, 0x3FDE2B5D3806F63BL, 0x3C5E0D8920000000L, 0xBFF0000000000000L,
        0x3FB37CA1866B95CFL, 0x3FD87DE2A6AEA963L, 0xBC672CEDE0000000L, 0xBFF0000000000000L,
        0x3FA60BEA939D225AL, 0x3FD294062ED59F06L, 0xBC75D28DA0000000L, 0xBFF0000000000000L,
        0x3F93AD06011469FBL, 0x3FC8F8B83C69A60BL, 0xBC626D19C0000000L, 0xBFF0000000000000L,
        0x3F73B92E176D6D31L, 0x3FB917A6BC29B42CL, 0xBC3E2718E0000000L, 0xBFF0000000000000L,
        0L, 0L, 0L, 0xBFF0000000000000L,
        0x3F73B92E176D6D31L, 0xBFB917A6BC29B42CL, 0x3C3E2718E0000000L, 0xBFF0000000000000L,
        0x3F93AD06011469FBL, 0xBFC8F8B83C69A60BL, 0x3C626D19C0000000L, 0xBFF0000000000000L,
        0x3FA60BEA939D225AL, 0xBFD294062ED59F06L, 0x3C75D28DA0000000L, 0xBFF0000000000000L,
        0x3FB37CA1866B95CFL, 0xBFD87DE2A6AEA963L, 0x3C672CEDE0000000L, 0xBFF0000000000000L,
        0x3FBE3A6873FA1279L, 0xBFDE2B5D3806F63BL, 0xBC5E0D8920000000L, 0xBFF0000000000000L,
        0x3FC592675BC57974L, 0xBFE1C73B39AE68C8L, 0xBC8B25DD20000000L, 0xBFF0000000000000L,
        0x3FCD0DFE53ABA2FDL, 0xBFE44CF325091DD6L, 0xBC68076A20000000L, 0xBFF0000000000000L,
        0xBFCA827999FCEF32L, 0xBFE6A09E667F3BCDL, 0x3C8BDD3420000000L, 0xBFE0000000000000L,
        0xBFC133CC94247758L, 0xBFE8BC806B151741L, 0x3C82C5E120000000L, 0xBFE0000000000000L,
        0xBFAC73B39AE68C87L, 0xBFEA9B66290EA1A3L, 0xBC39F630E0000000L, 0xBFE0000000000000L,
        0x3F9D4A2C7F909C4EL, 0xBFEC38B2F180BDB1L, 0x3C76E0B180000000L, 0xBFE0000000000000L,
        0x3FBE087565455A75L, 0xBFED906BCF328D46L, 0xBC7457E620000000L, 0xBFE0000000000000L,
        0xBFA4A03176ACF82DL, 0xBFEE9F4156C62DDAL, 0xBC8760B1E0000000L, 0xBFD0000000000000L,
        0x3FAC1D1F0E5967D5L, 0xBFEF6297CFF75CB0L, 0xBC75621720000000L, 0xBFD0000000000000L,
        0x3F9BA1650F592F50L, 0xBFEFD88DA3D12526L, 0x3C887DF640000000L, 0xBFC0000000000000L,
        0L, 0xBFF0000000000000L, 0L, 0L,
        0xBF9BA1650F592F50L, 0xBFEFD88DA3D12526L, 0x3C887DF640000000L, 0x3FC0000000000000L,
        0xBFAC1D1F0E5967D5L, 0xBFEF6297CFF75CB0L, 0xBC75621720000000L, 0x3FD0000000000000L,
        0x3FA4A03176ACF82DL, 0xBFEE9F4156C62DDAL, 0xBC8760B1E0000000L, 0x3FD0000000000000L,
        0xBFBE087565455A75L, 0xBFED906BCF328D46L, 0xBC7457E620000000L, 0x3FE0000000000000L,
        0xBF9D4A2C7F909C4EL, 0xBFEC38B2F180BDB1L, 0x3C76E0B180000000L, 0x3FE0000000000000L,
        0x3FAC73B39AE68C87L, 0xBFEA9B66290EA1A3L, 0xBC39F630E0000000L, 0x3FE0000000000000L,
        0x3FC133CC94247758L, 0xBFE8BC806B151741L, 0x3C82C5E120000000L, 0x3FE0000000000000L,
        0x3FCA827999FCEF32L, 0xBFE6A09E667F3BCDL, 0x3C8BDD3420000000L, 0x3FE0000000000000L,
        0xBFCD0DFE53ABA2FDL, 0xBFE44CF325091DD6L, 0xBC68076A20000000L, 0x3FF0000000000000L,
        0xBFC592675BC57974L, 0xBFE1C73B39AE68C8L, 0xBC8B25DD20000000L, 0x3FF0000000000000L,
        0xBFBE3A6873FA1279L, 0xBFDE2B5D3806F63BL, 0xBC5E0D8920000000L, 0x3FF0000000000000L,
        0xBFB37CA1866B95CFL, 0xBFD87DE2A6AEA963L, 0x3C672CEDE0000000L, 0x3FF0000000000000L,
        0xBFA60BEA939D225AL, 0xBFD294062ED59F06L, 0x3C75D28DA0000000L, 0x3FF0000000000000L,
        0xBF93AD06011469FBL, 0xBFC8F8B83C69A60BL, 0x3C626D19C0000000L, 0x3FF0000000000000L,
        0xBF73B92E176D6D31L, 0xBFB917A6BC29B42CL, 0x3C3E2718E0000000L, 0x3FF0000000000000L
    };
    /** The digits of 2/pi in base 2^32, for arguments of any size. */
    private static final int[] TWO_OVER_PI = {
        0x0, 0x0, 0xA2F9836E, 0x4E441529, 0xFC2757D1, 0xF534DDC0, 0xDB629599, 0x3C439041,
        0xFE5163AB, 0xDEBBC561, 0xB7246E3A, 0x424DD2E0, 0x6492EEA, 0x9D1921C, 0xFE1DEB1C, 0xB129A73E,
        0xE88235F5, 0x2EBB4484, 0xE99C7026, 0xB45F7E41, 0x3991D639, 0x835339F4, 0x9C845F8B, 0xBDF9283B,
        0x1FF897FF, 0xDE05980F, 0xEF2F118B, 0x5A0A6D1F, 0x6D367ECF, 0x27CB09B7, 0x4F463F66, 0x9E5FEA2D,
        0x7527BAC7, 0xEBE5F17B, 0x3D0739F7, 0x8A5292EA, 0x6BFB5FB1, 0x1F8D5D08, 0x56033046, 0xFC7B6BAB,
        0xF0CFBC21
    };
    private static final double PI32INV = word(1841940611, 1076125488), P1 = word(1413480448, 1069097467), P2 = word(442499072, 1032893537),
        P3 = word(771977331, 996350346);
    private static final double SC4A = word(0xA556C734, 1053236707), SC4B = word(436314138, 1056571808), SC2A = word(286331153, 1065423121),
        SC2B = word(1431655765, 1067799893), SC3A = word(436314138, 0xBF2A01A0), SC3B = word(381774871, 0xBF56C16C),
        SC1A = word(1431655765, 0xBFC55555), SC1B = word(0, 0xBFE00000);
    private static final double PI4A = word(1073741824, 1072243195), PI4B = word(407279769, 1046758445);
    /** The largest double below 1. */
    private static final double BELOW_ONE = word(-1, 1072693247);
    private static final double TWO55 = 0x1p55, TWOM55 = 0x1p-55;

    private static double word(int lo, int hi) {
        return Double.longBitsToDouble((long) hi << 32 | lo & 0xFFFFFFFFL);
    }

    public static double sin(double x) {
        return trig(x, 0);
    }

    public static double cos(double x) {
        return trig(x, 16);
    }

    /** The sine of {@code x} plus {@code offset}/64 of a turn. */
    private static double trig(double x, int offset) {
        long bits = Double.doubleToRawLongBits(x);
        int e = ((int) (bits >>> 32) & 0x7FFF0000) - 0x30300000;
        if (Integer.compareUnsigned(e, 0x10C50000) <= 0) {
            return kernel(x, 0.0, offset);
        }
        if (e < 0) {
            // below 2^-252
            if (offset != 0) {
                return 1.0 - Math.abs(x);
            }
            return e >>> 20 == 3325 ? x * BELOW_ONE : (x * TWO55 - x) * TWOM55;
        }
        if (((int) (bits >>> 48) & 0x7FF0) == 0x7FF0) {
            return x * -0.0; // infinite or NaN
        }
        return large(bits, offset);
    }

    /** {@code x + tail}, at most a few turns, and {@code offset}/64 of a turn. */
    private static double kernel(double x, double tail, int offset) {
        int n = (int) (x * PI32INV + Math.copySign(0.5, x));
        double dn = n;
        int t = (n + offset & 63) << 2;
        double chl = Double.longBitsToDouble(TABLE[t]), shi = Double.longBitsToDouble(TABLE[t + 1]);
        double slo = Double.longBitsToDouble(TABLE[t + 2]), sigma = Double.longBitsToDouble(TABLE[t + 3]);
        double m1 = P1 * dn, m2 = P2 * dn, m3 = P3 * dn;
        double r1 = x - m1, r = r1 - m2;
        double c2 = r1 - r - m2;
        double nc = m3 - c2 - tail;
        double cs = chl + sigma;
        double nd = shi * r - cs;
        double r2 = r * r, r4 = r2 * r2;
        double pa = (SC4A * r1 * r + SC3A) * r4 + (SC2A * r2 + SC1A);
        double pb = (SC4B * r1 * r + SC3B) * r4 + (SC2B * r2 + SC1B);
        double polA = pa * (cs * r * r2), polB = pb * (shi * r2);
        double rs = sigma * r, med = chl * r;
        double mid = rs + shi, hi = med + mid;
        double k2 = shi - mid + rs, k3 = mid - hi + med;
        double corr = nc * nd + slo;
        return hi + (corr + k2 + k3 + polA + polB);
    }

    /** Arguments from 90112 up: times 2/pi in integers, then the fraction of a turn back as {@code x + tail}. */
    private static double large(long bits, int offset) {
        int top16 = (int) (bits >>> 48);
        int i = ((top16 & 0x7FF0) - 16224 >>> 7 & 0xFFFC) >> 2;
        long lo = bits & 0xFFFFFFFFL, hi = bits >>> 32 & 0xFFFFF | 0x100000;
        long a = digit(i + 5) * lo, c = digit(i + 5) * hi + (a >>> 32);
        long w = (a & 0xFFFFFFFFL) + digit(i + 6) * hi;
        long r8 = w & 0xFFFFFFFFL;
        c += w >>> 32;
        a = digit(i + 4) * lo;
        c += a & 0xFFFFFFFFL;
        r8 |= c << 32;
        long g = digit(i + 4) * hi + (a >>> 32) + (c >>> 32);
        a = digit(i + 3) * lo;
        g += a & 0xFFFFFFFFL;
        long r10 = g & 0xFFFFFFFFL;
        c = digit(i + 3) * hi + (a >>> 32) + (g >>> 32);
        a = digit(i + 2) * lo;
        c += a & 0xFFFFFFFFL;
        r10 |= c << 32;
        g = digit(i + 2) * hi + (a >>> 32) + (c >>> 32);
        a = digit(i + 1) * lo;
        g += a & 0xFFFFFFFFL;
        long r11 = g & 0xFFFFFFFFL;
        long r9 = digit(i + 1) * hi + (a >>> 32) + (g >>> 32) + digit(i) * lo;
        int sign = top16 & 0x8000;
        int s = i * 32 + 19 - ((top16 >> 4 & 2047) - 1023);
        int scale = s + 32, oct;
        boolean neg;
        long whole;
        if (s >= 1) {
            int cl = 29 - s, t = (int) r9 << cl;
            oct = t;
            t &= 0x1FFFFFFF;
            neg = (t & 0x10000000) != 0;
            r9 = (long) (t >>> cl) << 32 | r11;
            whole = (long) (0x20000000 >>> cl) << 32;
        } else {
            int cl = -s;
            r9 = (r9 << 32 | r11) << cl;
            oct = (int) (r9 >>> 3);
            neg = (r9 & 0x80000000L) != 0;
            r9 = (r9 & 0xFFFFFFFFL) >>> cl;
            whole = 0x100000000L >>> cl;
        }
        if (neg) {
            // past the middle of the octant: what is left to the next one, negative
            oct += 0x20000000;
            long borrow = r8 != 0 ? 1 : 0, n10 = -r10 - borrow;
            borrow |= r10 != 0 ? 1 : 0;
            r9 = whole - r9 - borrow;
            r8 = -r8;
            r10 = n10;
        }
        if (r9 == 0) {
            scale += 64;
            r9 = r10;
            r10 = r8;
            r8 = 0;
        }
        if (r9 == 0) {
            scale += 64;
            r9 = r10;
            r10 = r8;
        }
        double x = 0.0, tail = 0.0;
        if (r9 != 0) {
            int shift = 29 - (63 - Long.numberOfLeadingZeros(r9));
            if (shift > 0) {
                r9 = r9 << shift | r10 >>> 64 - shift;
                r10 = r10 << shift | r8 >>> 64 - shift;
            } else if (shift < 0) {
                r10 = r10 >>> -shift | r9 << 64 + shift;
                r9 >>>= -shift;
            }
            scale += shift;
            int ex = (16368 - (scale << 4) | sign) ^ (neg ? 0x8000 : 0);
            double va = (double) r9 * Double.longBitsToDouble((long) (ex & 0xFFFF) << 48);
            double vb = (double) (r10 >>> 1) * Double.longBitsToDouble((long) (ex - 1008 & 0xFFFF) << 48);
            double ha = va * PI4A, hb = vb * PI4A;
            tail = PI4B * (va + vb) + hb;
            x = ha + tail;
            tail += ha - x;
        }
        int flip = sign != 0 ? -1 : 0, q = (oct >>> 29) + flip ^ flip;
        return kernel(x, tail, offset + (q << 3));
    }

    private static long digit(int i) {
        return TWO_OVER_PI[i] & 0xFFFFFFFFL;
    }

    /** Arguments of every size, for the checks against {@code Math}: the paths above, their ends, and quarter turns. */
    public static double[] samples(int n, long seed) {
        Random r = new Random(seed);
        double[] special = { 0.0, -0.0, Double.MIN_VALUE, -Double.MIN_VALUE, 0x1p-1022, 0x1p-253, 0x1p-252, -0x1p-252, 0x1p-60, 1e-9, 90112.0, -90112.0, Math.nextDown(90112.0),
            0x1p40, 1e22, -1e22, 0x1p1023, Double.MAX_VALUE, -Double.MAX_VALUE, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN, Math.PI, -Math.PI, Math.PI / 2 };
        double[] out = new double[n];
        for (int i = 0; i < n; i++) {
            out[i] = i < special.length ? special[i] : switch (i & 7) {
                case 0, 1, 2 -> (r.nextDouble() * 2.0 - 1.0) * 10.0;
                case 3, 4 -> (r.nextDouble() * 2.0 - 1.0) * 90112.0;
                case 5 -> (r.nextInt(2_000_001) - 1_000_000) * (Math.PI / 2) * (1.0 + r.nextInt(5) * 0x1p-52);
                case 6 -> (r.nextDouble() * 2.0 - 1.0) * 1e12;
                default -> Double.longBitsToDouble(r.nextLong());
            };
        }
        return out;
    }

    /** Equal bits, or both NaN. */
    public static boolean same(double a, double b) {
        return Double.doubleToLongBits(a) == Double.doubleToLongBits(b);
    }

    private static volatile Boolean matches;

    /** Whether the running JVM's {@code Math.sin} and {@code Math.cos} are the ones transcribed here. Decided once, on a few thousand arguments. */
    static boolean matchesJvm() {
        Boolean m = matches;
        if (m == null) {
            m = true;
            for (double x : samples(1 << 15, 0x73696EL)) {
                m &= same(Math.sin(x), sin(x)) && same(Math.cos(x), cos(x));
            }
            matches = m;
        }
        return m;
    }

    /** The OpenCL form. {@code k_trig_test} is the setup's check. The program is built with fp64 and without contraction. */
    static String source() {
        StringBuilder t = new StringBuilder("__constant const double TRIG_T[256] = { ");
        for (int i = 0; i < TABLE.length; i++) {
            t.append(i == 0 ? "" : ", ").append(ClEmitter.dlit(Double.longBitsToDouble(TABLE[i])));
        }
        t.append(" };\n__constant const uint TRIG_PI[41] = { ");
        for (int i = 0; i < TWO_OVER_PI.length; i++) {
            t.append(i == 0 ? "" : ", ").append(Integer.toUnsignedString(TWO_OVER_PI[i])).append('u');
        }
        t.append(" };\n");
        String[] names = { "PI32INV", "P1", "P2", "P3", "SC4A", "SC4B", "SC2A", "SC2B", "SC3A", "SC3B", "SC1A", "SC1B", "PI4A", "PI4B", "BELOW_ONE" };
        double[] values = { PI32INV, P1, P2, P3, SC4A, SC4B, SC2A, SC2B, SC3A, SC3B, SC1A, SC1B, PI4A, PI4B, BELOW_ONE };
        for (int i = 0; i < names.length; i++) {
            t.append("#define TRIG_").append(names[i]).append(' ').append(ClEmitter.dlit(values[i])).append('\n');
        }
        return t.append(CL).toString();
    }

    private static final String CL = """
        double trig_kernel(double x, double tail, int offset) {
          int n = (int) (x * TRIG_PI32INV + copysign(0.5, x));
          double dn = (double) n;
          int t = ((n + offset) & 63) << 2;
          double chl = TRIG_T[t], shi = TRIG_T[t + 1], slo = TRIG_T[t + 2], sigma = TRIG_T[t + 3];
          double m1 = TRIG_P1 * dn, m2 = TRIG_P2 * dn, m3 = TRIG_P3 * dn;
          double r1 = x - m1, r = r1 - m2;
          double c2 = (r1 - r) - m2;
          double nc = (m3 - c2) - tail;
          double cs = chl + sigma;
          double nd = shi * r - cs;
          double r2 = r * r, r4 = r2 * r2;
          double pa = (TRIG_SC4A * r1 * r + TRIG_SC3A) * r4 + (TRIG_SC2A * r2 + TRIG_SC1A);
          double pb = (TRIG_SC4B * r1 * r + TRIG_SC3B) * r4 + (TRIG_SC2B * r2 + TRIG_SC1B);
          double polA = pa * (cs * r * r2), polB = pb * (shi * r2);
          double rs = sigma * r, med = chl * r;
          double mid = rs + shi, hi = med + mid;
          double k2 = (shi - mid) + rs, k3 = (mid - hi) + med;
          double corr = nc * nd + slo;
          return hi + ((((corr + k2) + k3) + polA) + polB);
        }
        NI double trig_large(ulong bits, int offset) {
          int top16 = (int) (bits >> 48);
          int i = (((uint) ((top16 & 0x7FF0) - 16224) >> 7) & 0xFFFCu) >> 2;
          ulong lo = bits & 0xFFFFFFFFUL, hi = ((bits >> 32) & 0xFFFFFUL) | 0x100000UL;
          ulong a = TRIG_PI[i + 5] * lo, c = TRIG_PI[i + 5] * hi + (a >> 32);
          ulong w = (a & 0xFFFFFFFFUL) + TRIG_PI[i + 6] * hi;
          ulong r8 = w & 0xFFFFFFFFUL;
          c += w >> 32;
          a = TRIG_PI[i + 4] * lo; c += a & 0xFFFFFFFFUL;
          r8 |= c << 32;
          ulong g = TRIG_PI[i + 4] * hi + (a >> 32) + (c >> 32);
          a = TRIG_PI[i + 3] * lo; g += a & 0xFFFFFFFFUL;
          ulong r10 = g & 0xFFFFFFFFUL;
          c = TRIG_PI[i + 3] * hi + (a >> 32) + (g >> 32);
          a = TRIG_PI[i + 2] * lo; c += a & 0xFFFFFFFFUL;
          r10 |= c << 32;
          g = TRIG_PI[i + 2] * hi + (a >> 32) + (c >> 32);
          a = TRIG_PI[i + 1] * lo; g += a & 0xFFFFFFFFUL;
          ulong r11 = g & 0xFFFFFFFFUL;
          ulong r9 = TRIG_PI[i + 1] * hi + (a >> 32) + (g >> 32) + TRIG_PI[i] * lo;
          int sign = top16 & 0x8000;
          int s = i * 32 + 19 - (((top16 >> 4) & 2047) - 1023);
          int scale = s + 32;
          uint oct; int neg; ulong whole;
          if (s >= 1) {
            int cl = (29 - s) & 31;
            uint t = (uint) r9 << cl;
            oct = t;
            t &= 0x1FFFFFFFu;
            neg = (t & 0x10000000u) != 0u;
            r9 = ((ulong) (t >> cl) << 32) | r11;
            whole = (ulong) (0x20000000u >> cl) << 32;
          } else {
            int cl = -s;
            r9 = ((r9 << 32) | r11) << cl;
            oct = (uint) (r9 >> 3);
            neg = (r9 & 0x80000000UL) != 0UL;
            r9 = (r9 & 0xFFFFFFFFUL) >> cl;
            whole = 0x100000000UL >> cl;
          }
          if (neg) {
            oct += 0x20000000u;
            ulong borrow = r8 != 0UL ? 1UL : 0UL, n10 = 0UL - r10 - borrow;
            borrow |= r10 != 0UL ? 1UL : 0UL;
            r9 = whole - r9 - borrow;
            r8 = 0UL - r8;
            r10 = n10;
          }
          if (r9 == 0UL) { scale += 64; r9 = r10; r10 = r8; r8 = 0UL; }
          if (r9 == 0UL) { scale += 64; r9 = r10; r10 = r8; }
          double x = 0.0, tail = 0.0;
          if (r9 != 0UL) {
            int shift = 29 - (63 - (int) clz(r9));
            if (shift > 0) {
              r9 = (r9 << shift) | (r10 >> (64 - shift));
              r10 = (r10 << shift) | (r8 >> (64 - shift));
            } else if (shift < 0) {
              r10 = (r10 >> -shift) | (r9 << (64 + shift));
              r9 >>= -shift;
            }
            scale += shift;
            int ex = ((16368 - (scale << 4)) | sign) ^ (neg ? 0x8000 : 0);
            double va = (double) (long) r9 * as_double((ulong) (ex & 0xFFFF) << 48);
            double vb = (double) (long) (r10 >> 1) * as_double((ulong) ((ex - 1008) & 0xFFFF) << 48);
            double ha = va * TRIG_PI4A, hb = vb * TRIG_PI4A;
            tail = TRIG_PI4B * (va + vb) + hb;
            x = ha + tail;
            tail += ha - x;
          }
          int flip = sign != 0 ? -1 : 0, q = ((int) (oct >> 29) + flip) ^ flip;
          return trig_kernel(x, tail, offset + (q << 3));
        }
        NI double java_trig(double x, int offset) {
          ulong bits = as_ulong(x);
          int e = ((int) (bits >> 32) & 0x7FFF0000) - 0x30300000;
          if ((uint) e <= 0x10C50000u) return trig_kernel(x, 0.0, offset);
          if (e < 0) {
            if (offset != 0) return 1.0 - fabs(x);
            return (uint) e >> 20 == 3325u ? x * TRIG_BELOW_ONE : (x * 0x1p55 - x) * 0x1p-55;
          }
          if (((int) (bits >> 48) & 0x7FF0) == 0x7FF0) return x * -0.0;
          return trig_large(bits, offset);
        }
        #define java_sin(x) java_trig(x, 0)
        #define java_cos(x) java_trig(x, 16)
        __kernel void k_trig_test(__global const double* x, int n, __global double* out) {
          int g = get_global_id(0);
          if (g >= n) return;
          out[g * 2] = java_sin(x[g]);
          out[g * 2 + 1] = java_cos(x[g]);
        }
        """;
}
