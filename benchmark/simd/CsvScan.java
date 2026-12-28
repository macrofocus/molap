/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
import jdk.incubator.vector.*;
import java.util.*;

/** Finding the structural characters of CSV (, \n ") in 40 MB: scalar loop vs ByteVector compare + mask bits. */
public class CsvScan {
    static final VectorSpecies<Byte> B = ByteVector.SPECIES_PREFERRED;
    static byte[] buf; static int[] pos;
    static int scalar() { int j = 0; for (int i = 0; i < buf.length; i++) { byte c = buf[i]; if (c == ',' || c == '\n' || c == '"') pos[j++] = i; } return j; }
    static int vector() {
        int j = 0, i = 0, l = B.length();
        for (; i < B.loopBound(buf.length); i += l) {
            ByteVector v = ByteVector.fromArray(B, buf, i);
            long bits = v.compare(VectorOperators.EQ, (byte) ',').or(v.compare(VectorOperators.EQ, (byte) '\n')).or(v.compare(VectorOperators.EQ, (byte) '"')).toLong();
            while (bits != 0) { pos[j++] = i + Long.numberOfTrailingZeros(bits); bits &= bits - 1; }
        }
        for (; i < buf.length; i++) { byte c = buf[i]; if (c == ',' || c == '\n' || c == '"') pos[j++] = i; }
        return j;
    }
    // SWAR: 8 bytes per long, portable to every Kotlin target
    static long has(long w, long pat) { long x = w ^ pat; return (x - 0x0101010101010101L) & ~x & 0x8080808080808080L; }
    static int swar() {
        int j = 0, i = 0; java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(buf).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (; i + 8 <= buf.length; i += 8) {
            long w = bb.getLong(i);
            long m = has(w, 0x2C2C2C2C2C2C2C2CL) | has(w, 0x0A0A0A0A0A0A0A0AL) | has(w, 0x2222222222222222L);
            while (m != 0) { pos[j++] = i + (Long.numberOfTrailingZeros(m) >>> 3); m &= m - 1; }
        }
        for (; i < buf.length; i++) { byte c = buf[i]; if (c == ',' || c == '\n' || c == '"') pos[j++] = i; }
        return j;
    }
    interface T { int run(); }
    static void time(String n, T t) {
        for (int w = 0; w < 30; w++) t.run();
        double[] ms = new double[21];
        for (int r = 0; r < ms.length; r++) { long s = System.nanoTime(); t.run(); ms[r] = (System.nanoTime() - s) / 1e6; }
        Arrays.sort(ms); System.out.printf("%-22s %7.2f ms%n", n, ms[ms.length / 2]);
    }
    public static void main(String[] a) {
        Random r = new Random(1); StringBuilder sb = new StringBuilder();
        String[] cats = {"alpha", "beta", "gamma", "delta"};
        for (int i = 0; i < 1_000_000; i++) sb.append(i).append(',').append(cats[r.nextInt(4)]).append(',').append(r.nextDouble()).append(',').append(r.nextInt(100)).append('\n');
        buf = sb.toString().getBytes(); pos = new int[buf.length / 2];
        System.out.println(buf.length / 1e6 + " MB, " + B + ": " + scalar() + " " + vector() + " " + swar());
        time("scan, scalar", CsvScan::scalar); time("scan, Vector API", CsvScan::vector); time("scan, SWAR (portable)", CsvScan::swar);
    }
}
