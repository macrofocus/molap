/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
import jdk.incubator.vector.*;
import java.util.*;

/** Scalar vs multi-accumulator scalar vs Vector API, on the kernels of MOLAP's hot loops. 1M rows. */
public class VecBench {
    static final VectorSpecies<Double> D = DoubleVector.SPECIES_PREFERRED;
    static final VectorSpecies<Integer> I = IntVector.SPECIES_PREFERRED;
    static final VectorSpecies<Long> L = LongVector.SPECIES_PREFERRED;
    static final int N = 1_000_000;
    static double[] x = new double[N], y = new double[N], out = new double[N];
    static long[] lx = new long[N];
    static int[] codes = new int[N], rows = new int[N];
    static double sink;

    // --- sum
    static double sumScalar(double[] a) { double s = 0; for (int i = 0; i < a.length; i++) s += a[i]; return s; }
    static double sum4(double[] a) {
        double s0 = 0, s1 = 0, s2 = 0, s3 = 0; int i = 0, n = a.length;
        for (; i + 3 < n; i += 4) { s0 += a[i]; s1 += a[i + 1]; s2 += a[i + 2]; s3 += a[i + 3]; }
        for (; i < n; i++) s0 += a[i];
        return (s0 + s1) + (s2 + s3);
    }
    static double sum8(double[] a) {
        double s0 = 0, s1 = 0, s2 = 0, s3 = 0, s4 = 0, s5 = 0, s6 = 0, s7 = 0; int i = 0, n = a.length;
        for (; i + 7 < n; i += 8) { s0 += a[i]; s1 += a[i + 1]; s2 += a[i + 2]; s3 += a[i + 3]; s4 += a[i + 4]; s5 += a[i + 5]; s6 += a[i + 6]; s7 += a[i + 7]; }
        for (; i < n; i++) s0 += a[i];
        return ((s0 + s1) + (s2 + s3)) + ((s4 + s5) + (s6 + s7));
    }
    static double sumVector(double[] a) {
        DoubleVector acc0 = DoubleVector.zero(D), acc1 = DoubleVector.zero(D), acc2 = DoubleVector.zero(D), acc3 = DoubleVector.zero(D);
        int l = D.length(), i = 0, bound = a.length - 4 * l + 1;
        for (; i < bound; i += 4 * l) {
            acc0 = acc0.add(DoubleVector.fromArray(D, a, i));
            acc1 = acc1.add(DoubleVector.fromArray(D, a, i + l));
            acc2 = acc2.add(DoubleVector.fromArray(D, a, i + 2 * l));
            acc3 = acc3.add(DoubleVector.fromArray(D, a, i + 3 * l));
        }
        double s = acc0.add(acc1).add(acc2.add(acc3)).reduceLanes(VectorOperators.ADD);
        for (; i < a.length; i++) s += a[i];
        return s;
    }
    // --- long sum (C2 vectorizes integer reductions itself)
    static long lsumScalar(long[] a) { long s = 0; for (long v : a) s += v; return s; }
    static long lsumVector(long[] a) {
        LongVector acc = LongVector.zero(L); int i = 0, l = L.length();
        for (; i < L.loopBound(a.length); i += l) acc = acc.add(LongVector.fromArray(L, a, i));
        long s = acc.reduceLanes(VectorOperators.ADD); for (; i < a.length; i++) s += a[i]; return s;
    }
    // --- min
    static double minScalar(double[] a) { double m = Double.POSITIVE_INFINITY; for (double v : a) m = Math.min(m, v); return m; }
    static double minVector(double[] a) {
        DoubleVector acc = DoubleVector.broadcast(D, Double.POSITIVE_INFINITY); int i = 0, l = D.length();
        for (; i < D.loopBound(a.length); i += l) acc = acc.min(DoubleVector.fromArray(D, a, i));
        double m = acc.reduceLanes(VectorOperators.MIN); for (; i < a.length; i++) m = Math.min(m, a[i]); return m;
    }
    // --- computed column x * y
    static void mulScalar() { for (int i = 0; i < N; i++) out[i] = x[i] * y[i]; }
    static void mulVector() {
        int i = 0, l = D.length();
        for (; i < D.loopBound(N); i += l) DoubleVector.fromArray(D, x, i).mul(DoubleVector.fromArray(D, y, i)).intoArray(out, i);
        for (; i < N; i++) out[i] = x[i] * y[i];
    }
    // --- filter x > 0.5 into row numbers
    static int filterCompareTo() { // as VectorizedExpression today: signs by Double.compareTo, then booleans, then rows
        int[] signs = new int[N]; boolean[] b = new boolean[N];
        for (int i = 0; i < N; i++) signs[i] = Double.compare(x[i], 0.5);
        for (int i = 0; i < N; i++) b[i] = signs[i] > 0;
        int count = 0; for (int i = 0; i < N; i++) if (b[i]) count++;
        int j = 0; for (int i = 0; i < N; i++) if (b[i]) rows[j++] = i;
        return j;
    }
    static int filterBranchy() { int j = 0; for (int i = 0; i < N; i++) if (x[i] > 0.5) rows[j++] = i; return j; }
    static int filterBranchless() { int j = 0; for (int i = 0; i < N; i++) { rows[j] = i; j += x[i] > 0.5 ? 1 : 0; } return j; }
    static int filterVector() {
        // doubles compared l at a time; the true lanes' row numbers compressed (ints of the same lane count)
        VectorSpecies<Integer> IS = VectorSpecies.of(int.class, VectorShape.forBitSize(D.vectorBitSize() / 2));
        int l = D.length(), j = 0, i = 0;
        IntVector iota = IntVector.zero(IS).addIndex(1);
        for (; i < D.loopBound(N); i += l) {
            VectorMask<Double> m = DoubleVector.fromArray(D, x, i).compare(VectorOperators.GT, 0.5);
            if (m.anyTrue()) {
                VectorMask<Integer> mi = m.cast(IS);
                iota.add(i).compress(mi).intoArray(rows, j);  // writes l lanes; rows has slack via j <= i
                j += mi.trueCount();
            }
        }
        for (; i < N; i++) if (x[i] > 0.5) rows[j++] = i;
        return j;
    }
    // --- group-by sum: scatter (not vectorizable), scalar only, for reference
    static double groupSum(double[] sums) { for (int i = 0; i < N; i++) sums[codes[i]] += x[i]; return sums[0]; }

    interface Task { double run(); }
    static double time(String name, Task t) {
        for (int w = 0; w < 300; w++) sink += t.run();
        double[] ms = new double[41];
        for (int r = 0; r < ms.length; r++) { long s = System.nanoTime(); sink += t.run(); ms[r] = (System.nanoTime() - s) / 1e6; }
        Arrays.sort(ms);
        System.out.printf("%-26s %8.3f ms%n", name, ms[ms.length / 2]);
        return ms[ms.length / 2];
    }

    public static void main(String[] args) {
        Random r = new Random(42);
        for (int i = 0; i < N; i++) { x[i] = r.nextDouble(); y[i] = r.nextDouble() * 100; lx[i] = r.nextInt(1000); codes[i] = r.nextInt(100); }
        System.out.println("Preferred species: " + D + ", " + I);
        System.out.printf("sum: scalar %.6f, 4 acc %.6f, vector %.6f (exact order differs)%n", sumScalar(x), sum4(x), sumVector(x));
        System.out.println("filter counts: " + filterBranchy() + " " + filterVector() + " " + filterCompareTo());
        time("sum double, scalar", () -> sumScalar(x));
        time("sum double, 4 accumulators", () -> sum4(x));
        time("sum double, 8 accumulators", () -> sum8(x));
        time("sum double, Vector API", () -> sumVector(x));
        time("sum long, scalar", () -> lsumScalar(lx));
        time("sum long, Vector API", () -> lsumVector(lx));
        time("min double, scalar", () -> minScalar(x));
        time("min double, Vector API", () -> minVector(x));
        time("x * y, scalar", () -> { mulScalar(); return out[7]; });
        time("x * y, Vector API", () -> { mulVector(); return out[7]; });
        time("filter, as today", VecBench::filterCompareTo);
        time("filter, branchy", VecBench::filterBranchy);
        time("filter, branchless", VecBench::filterBranchless);
        time("filter, Vector API", VecBench::filterVector);
        double[] sums = new double[100];
        time("group sum (scatter)", () -> groupSum(sums));
        System.out.println(sink == 42 ? "" : "");
    }
}
