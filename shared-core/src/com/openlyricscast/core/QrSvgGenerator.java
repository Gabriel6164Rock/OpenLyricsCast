package com.openlyricscast.core;

import java.nio.charset.StandardCharsets;

/**
 * Pure-Java ISO/IEC 18004 QR Code SVG generator (Byte mode, ECC Level L, Versions 1-5).
 * Generates crisp inline SVG cards for Wi-Fi pairing without external libraries.
 */
public final class QrSvgGenerator {

    private static final int[] BYTE_CAP_L = {0, 17, 32, 53, 78, 106};
    private static final int[] DATA_CW_L  = {0, 19, 34, 55, 80, 108};
    private static final int[] ECC_CW_L   = {0, 7, 10, 15, 20, 26};
    private static final int[] ALIGN_POS  = {0, 0, 18, 22, 26, 30};

    private QrSvgGenerator() {}

    public static String generateSvg(String text, String darkColor, String lightColor) {
        boolean[][] matrix = encode(text == null ? "" : text);
        int n = matrix.length;
        int quiet = 2;
        int total = n + quiet * 2;
        StringBuilder sb = new StringBuilder(total * 32);
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ")
          .append(total).append(' ').append(total)
          .append("\" shape-rendering=\"crispEdges\">");
        sb.append("<rect width=\"").append(total).append("\" height=\"").append(total)
          .append("\" fill=\"").append(lightColor).append("\" rx=\"1.5\"/>");
        sb.append("<path fill=\"").append(darkColor).append("\" d=\"");
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                if (matrix[y][x]) {
                    sb.append('M').append(x + quiet).append(',').append(y + quiet).append("h1v1h-1z");
                }
            }
        }
        sb.append("\"/></svg>");
        return sb.toString();
    }

    public static boolean[][] encode(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        int ver = 1;
        while (ver <= 5 && bytes.length > BYTE_CAP_L[ver]) {
            ver++;
        }
        if (ver > 5) {
            throw new IllegalArgumentException("QR payload exceeds 106 bytes: " + bytes.length);
        }

        int dataCw = DATA_CW_L[ver];
        int eccCw = ECC_CW_L[ver];

        // 1. Build data bit stream: Mode 0100 (Byte), 8-bit length, UTF-8 bytes, terminator, pad bytes
        byte[] data = new byte[dataCw];
        BitBuffer bb = new BitBuffer(data);
        bb.appendBits(0b0100, 4);
        bb.appendBits(bytes.length, 8);
        for (byte b : bytes) {
            bb.appendBits(b & 0xFF, 8);
        }
        int remBits = dataCw * 8 - bb.bitLen;
        int term = Math.min(4, remBits);
        bb.appendBits(0, term);
        int align = (8 - (bb.bitLen % 8)) % 8;
        bb.appendBits(0, align);
        int padIdx = 0;
        while (bb.bitLen < dataCw * 8) {
            bb.appendBits((padIdx++ % 2 == 0) ? 0xEC : 0x11, 8);
        }

        // 2. Compute Reed-Solomon ECC bytes
        byte[] ecc = computeReedSolomon(data, eccCw);
        byte[] allCodewords = new byte[dataCw + eccCw];
        System.arraycopy(data, 0, allCodewords, 0, dataCw);
        System.arraycopy(ecc, 0, allCodewords, dataCw, eccCw);

        // 3. Draw function patterns
        int size = ver * 4 + 17;
        boolean[][] modules = new boolean[size][size];
        boolean[][] isFunction = new boolean[size][size];

        drawFinderPattern(modules, isFunction, 3, 3);
        drawFinderPattern(modules, isFunction, size - 4, 3);
        drawFinderPattern(modules, isFunction, 3, size - 4);

        // Timing patterns
        for (int i = 0; i < size; i++) {
            boolean dark = (i % 2 == 0);
            setFunction(modules, isFunction, 6, i, dark);
            setFunction(modules, isFunction, i, 6, dark);
        }

        // Alignment pattern (Versions 2..5 have 1 alignment pattern at (ap, ap))
        if (ver >= 2) {
            int ap = ALIGN_POS[ver];
            drawAlignmentPattern(modules, isFunction, ap, ap);
        }

        // Dark module
        setFunction(modules, isFunction, 8, 4 * ver + 9, true);

        // Reserve format info modules
        for (int i = 0; i <= 8; i++) {
            if (i != 6) {
                isFunction[8][i] = true;
                isFunction[i][8] = true;
            }
        }
        for (int i = size - 8; i < size; i++) {
            isFunction[8][i] = true;
            isFunction[i][8] = true;
        }

        // 4. Place codewords zigzag right-to-left
        placeCodewords(modules, isFunction, allCodewords);

        // 5. Try all 8 masks and choose lowest ISO penalty
        int bestMask = 0;
        int minPenalty = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] cand = copyMatrix(modules);
            applyMask(cand, isFunction, mask);
            drawFormatBits(cand, mask);
            int p = calcPenalty(cand);
            if (p < minPenalty) {
                minPenalty = p;
                bestMask = mask;
            }
        }

        applyMask(modules, isFunction, bestMask);
        drawFormatBits(modules, bestMask);
        return modules;
    }

    private static void setFunction(boolean[][] m, boolean[][] fn, int x, int y, boolean dark) {
        m[y][x] = dark;
        fn[y][x] = true;
    }

    private static void drawFinderPattern(boolean[][] m, boolean[][] fn, int cx, int cy) {
        int size = m.length;
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int x = cx + dx;
                int y = cy + dy;
                if (x < 0 || x >= size || y < 0 || y >= size) continue;
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                boolean dark = (dist != 2 && dist != 4);
                setFunction(m, fn, x, y, dark);
            }
        }
    }

    private static void drawAlignmentPattern(boolean[][] m, boolean[][] fn, int cx, int cy) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                setFunction(m, fn, cx + dx, cy + dy, dist != 1);
            }
        }
    }

    private static void placeCodewords(boolean[][] m, boolean[][] fn, byte[] codewords) {
        int size = m.length;
        int bitIdx = 0;
        int totalBits = codewords.length * 8;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = (((right + 1) & 2) == 0);
                    int y = upward ? (size - 1 - vert) : vert;
                    if (!fn[y][x] && bitIdx < totalBits) {
                        int cw = codewords[bitIdx >>> 3] & 0xFF;
                        int bit = (cw >>> (7 - (bitIdx & 7))) & 1;
                        m[y][x] = (bit == 1);
                        bitIdx++;
                    }
                }
            }
        }
    }

    private static void applyMask(boolean[][] m, boolean[][] fn, int mask) {
        int size = m.length;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (fn[y][x]) continue;
                boolean invert;
                switch (mask) {
                    case 0: invert = (x + y) % 2 == 0; break;
                    case 1: invert = y % 2 == 0; break;
                    case 2: invert = x % 3 == 0; break;
                    case 3: invert = (x + y) % 3 == 0; break;
                    case 4: invert = (x / 3 + y / 2) % 2 == 0; break;
                    case 5: invert = ((x * y) % 2) + ((x * y) % 3) == 0; break;
                    case 6: invert = (((x * y) % 2) + ((x * y) % 3)) % 2 == 0; break;
                    case 7: invert = (((x + y) % 2) + ((x * y) % 3)) % 2 == 0; break;
                    default: invert = false;
                }
                if (invert) m[y][x] = !m[y][x];
            }
        }
    }

    private static void drawFormatBits(boolean[][] m, int mask) {
        // ECC Level L format bits = 01
        int data = (0b01 << 3) | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) {
            rem = (rem << 1) ^ (((rem >>> 9) & 1) * 0x537);
        }
        int bits = ((data << 10) | rem) ^ 0x5412;

        int size = m.length;
        for (int i = 0; i <= 5; i++) m[8][i] = ((bits >>> i) & 1) != 0;
        m[8][7] = ((bits >>> 6) & 1) != 0;
        m[8][8] = ((bits >>> 7) & 1) != 0;
        m[7][8] = ((bits >>> 8) & 1) != 0;
        for (int i = 9; i < 15; i++) m[14 - i][8] = ((bits >>> i) & 1) != 0;

        for (int i = 0; i < 8; i++) m[size - 1 - i][8] = ((bits >>> i) & 1) != 0;
        for (int i = 8; i < 15; i++) m[8][size - 15 + i] = ((bits >>> i) & 1) != 0;
    }

    private static int calcPenalty(boolean[][] m) {
        int size = m.length;
        int penalty = 0;
        for (int y = 0; y < size; y++) {
            int run = 1;
            for (int x = 1; x < size; x++) {
                if (m[y][x] == m[y][x - 1]) {
                    run++;
                } else {
                    if (run >= 5) penalty += 3 + (run - 5);
                    run = 1;
                }
            }
            if (run >= 5) penalty += 3 + (run - 5);
        }
        for (int x = 0; x < size; x++) {
            int run = 1;
            for (int y = 1; y < size; y++) {
                if (m[y][x] == m[y - 1][x]) {
                    run++;
                } else {
                    if (run >= 5) penalty += 3 + (run - 5);
                    run = 1;
                }
            }
            if (run >= 5) penalty += 3 + (run - 5);
        }
        for (int y = 0; y < size - 1; y++) {
            for (int x = 0; x < size - 1; x++) {
                boolean c = m[y][x];
                if (c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1]) {
                    penalty += 3;
                }
            }
        }
        return penalty;
    }

    private static boolean[][] copyMatrix(boolean[][] src) {
        boolean[][] out = new boolean[src.length][src.length];
        for (int i = 0; i < src.length; i++) {
            System.arraycopy(src[i], 0, out[i], 0, src.length);
        }
        return out;
    }

    private static byte[] computeReedSolomon(byte[] data, int degree) {
        byte[] gen = rsGenerator(degree);
        byte[] rem = new byte[degree];
        for (byte b : data) {
            int factor = (b ^ rem[0]) & 0xFF;
            System.arraycopy(rem, 1, rem, 0, degree - 1);
            rem[degree - 1] = 0;
            for (int j = 0; j < degree; j++) {
                rem[j] ^= (byte) gfMultiply(gen[j] & 0xFF, factor);
            }
        }
        return rem;
    }

    private static byte[] rsGenerator(int degree) {
        byte[] res = new byte[degree];
        res[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) {
                res[j] = (byte) gfMultiply(res[j] & 0xFF, root);
                if (j + 1 < degree) {
                    res[j] ^= res[j + 1];
                }
            }
            root = gfMultiply(root, 0x02);
        }
        return res;
    }

    private static int gfMultiply(int x, int y) {
        int z = 0;
        for (int bit = 7; bit >= 0; bit--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            if (((y >>> bit) & 1) != 0) {
                z ^= x;
            }
        }
        return z;
    }

    private static final class BitBuffer {
        final byte[] buf;
        int bitLen = 0;

        BitBuffer(byte[] buf) {
            this.buf = buf;
        }

        void appendBits(int val, int len) {
            for (int i = len - 1; i >= 0; i--) {
                int bit = (val >>> i) & 1;
                if (bit == 1) {
                    buf[bitLen >>> 3] |= (byte) (1 << (7 - (bitLen & 7)));
                }
                bitLen++;
            }
        }
    }
}
