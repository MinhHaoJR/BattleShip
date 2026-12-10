package battleship.ui;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Pure-Java ISO/IEC 18004 QR Code encoder (Versions 1–4, Byte mode, ECC Level M)
 * and screen/image QR finder + grid decoder with zero external dependencies.
 */
public final class QrCodeUtil {

    // ECC Level M specification for Versions 1..4
    // {totalCodewords, dataCodewordsPerBlock, eccCodewordsPerBlock, numBlocks}
    private static final int[][] V_SPEC_M = {
            null,
            { 26, 16, 10, 1 }, // V1 (21x21)
            { 44, 28, 16, 1 }, // V2 (25x25)
            { 70, 44, 26, 1 }, // V3 (29x29)
            { 100, 32, 18, 2 } // V4 (33x33) -> 2 blocks of 32 data + 18 ecc = 64 data
    };

    private static final int[] ALIGNMENT_POS = { 0, 0, 18, 22, 26 };

    private QrCodeUtil() { }

    /** Encodes UTF-8 text into a boolean module matrix (true = dark module) using ECC Level M. */
    public static boolean[][] encodeMatrix(String text) {
        byte[] bytes = text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
        int version = -1;
        for (int v = 1; v <= 4; v++) {
            int dataCapBytes = V_SPEC_M[v][1] * V_SPEC_M[v][3];
            // 4 bits mode + 8 bits len + 8*N bits payload + up to 4 bits terminator
            int neededBytes = (4 + 8 + bytes.length * 8 + 7) / 8;
            if (neededBytes <= dataCapBytes) {
                version = v;
                break;
            }
        }
        if (version < 0) {
            throw new IllegalArgumentException("Dữ liệu quá dài cho QR v1–v4 (" + bytes.length + " bytes).");
        }

        int[] spec = V_SPEC_M[version];
        int dataPerBlock = spec[1];
        int eccPerBlock = spec[2];
        int numBlocks = spec[3];
        int totalDataBytes = dataPerBlock * numBlocks;

        // Build Byte-mode bit stream
        BitBuf bits = new BitBuf();
        bits.append(0b0100, 4);
        bits.append(bytes.length, 8);
        for (byte b : bytes) bits.append(b & 0xFF, 8);
        int capBits = totalDataBytes * 8;
        bits.append(0, Math.min(4, capBits - bits.len));
        while (bits.len % 8 != 0) bits.append(0, 1);
        int padToggle = 0;
        while (bits.len < capBits) {
            bits.append((padToggle++ & 1) == 0 ? 0xEC : 0x11, 8);
        }

        byte[] dataCw = bits.toBytes();
        byte[][] blocksData = new byte[numBlocks][dataPerBlock];
        byte[][] blocksEcc = new byte[numBlocks][eccPerBlock];
        byte[] rsDiv = rsDivisor(eccPerBlock);
        for (int b = 0; b < numBlocks; b++) {
            System.arraycopy(dataCw, b * dataPerBlock, blocksData[b], 0, dataPerBlock);
            blocksEcc[b] = rsComputeRemainder(blocksData[b], rsDiv);
        }

        // Interleave data then ECC codewords
        byte[] allCw = new byte[spec[0]];
        int idx = 0;
        for (int i = 0; i < dataPerBlock; i++) {
            for (int b = 0; b < numBlocks; b++) allCw[idx++] = blocksData[b][i];
        }
        for (int i = 0; i < eccPerBlock; i++) {
            for (int b = 0; b < numBlocks; b++) allCw[idx++] = blocksEcc[b][i];
        }

        int size = 17 + version * 4;
        boolean[][] best = null;
        int bestPenalty = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] m = new boolean[size][size];
            boolean[][] isFunc = new boolean[size][size];
            drawFunctionPatterns(m, isFunc, version, size);
            drawCodewords(m, isFunc, size, allCw, mask);
            drawFormatBits(m, isFunc, size, 0, mask); // ECC Level M = 00
            int pen = penaltyScore(m, size);
            if (pen < bestPenalty) {
                bestPenalty = pen;
                best = m;
            }
        }
        return best;
    }

    /** Renders text as a crisp QR BufferedImage with quiet zone. */
    public static BufferedImage encodeToImage(String text, int moduleSizePx, int quietModules) {
        boolean[][] matrix = encodeMatrix(text);
        int n = matrix.length;
        int mPx = Math.max(2, moduleSizePx);
        int q = Math.max(2, quietModules);
        int imgSize = (n + q * 2) * mPx;
        BufferedImage img = new BufferedImage(imgSize, imgSize, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, imgSize, imgSize);
        g.setColor(Color.BLACK);
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                if (matrix[r][c]) {
                    g.fillRect((c + q) * mPx, (r + q) * mPx, mPx, mPx);
                }
            }
        }
        g.dispose();
        return img;
    }

    /**
     * Decodes a QR Code (Versions 1–4, Byte mode, ECC Level M) from a BufferedImage
     * (saved PNG/JPG, clipboard image, or desktop screen capture containing a QR code).
     * Returns null if no valid QR code is found.
     */
    public static String decodeFromImage(BufferedImage img) {
        if (img == null || img.getWidth() < 21 || img.getHeight() < 21) return null;
        int w = img.getWidth();
        int h = img.getHeight();
        int[] lum = new int[w * h];
        int[] rgb = img.getRGB(0, 0, w, h, null, 0, w);
        for (int i = 0; i < rgb.length; i++) {
            int px = rgb[i];
            int r = (px >>> 16) & 0xFF;
            int g = (px >>> 8) & 0xFF;
            int b = px & 0xFF;
            lum[i] = (r * 77 + g * 150 + b * 29) >>> 8;
        }

        // Try local adaptive thresholding + global Otsu thresholding
        for (boolean adaptive : new boolean[] { true, false }) {
            boolean[] dark = adaptive ? binarizeAdaptive(lum, w, h) : binarizeOtsu(lum);
            List<FinderCandidate> finders = findFinderPatterns(dark, w, h);
            if (finders.size() < 3) continue;

            // Try top combinations of 3 finder centers
            int limit = Math.min(finders.size(), 9);
            for (int i = 0; i < limit; i++) {
                for (int j = i + 1; j < limit; j++) {
                    for (int k = j + 1; k < limit; k++) {
                        String decoded = tryDecodeTriple(dark, w, h, finders.get(i), finders.get(j), finders.get(k));
                        if (decoded != null) return decoded;
                    }
                }
            }
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // QR Encoder Helpers
    // -------------------------------------------------------------------------

    private static void drawFunctionPatterns(boolean[][] m, boolean[][] f, int version, int size) {
        drawFinder(m, f, size, 3, 3);
        drawFinder(m, f, size, 3, size - 4);
        drawFinder(m, f, size, size - 4, 3);
        for (int i = 8; i < size - 8; i++) {
            boolean dark = (i % 2 == 0);
            setFunc(m, f, 6, i, dark);
            setFunc(m, f, i, 6, dark);
        }
        if (version >= 2) {
            int pos = ALIGNMENT_POS[version];
            drawAlignment(m, f, pos, pos);
        }
        setFunc(m, f, size - 8, 8, true); // Dark module
        // Reserve format info cells so drawCodewords skips them
        for (int i = 0; i < 9; i++) {
            if (i != 6) {
                f[8][i] = true;
                f[i][8] = true;
            }
        }
        for (int i = size - 8; i < size; i++) f[8][i] = true;
        for (int i = size - 7; i < size; i++) f[i][8] = true;
    }

    private static void drawFinder(boolean[][] m, boolean[][] f, int size, int cr, int cc) {
        for (int dr = -4; dr <= 4; dr++) {
            for (int dc = -4; dc <= 4; dc++) {
                int r = cr + dr, c = cc + dc;
                if (r < 0 || r >= size || c < 0 || c >= size) continue;
                int dist = Math.max(Math.abs(dr), Math.abs(dc));
                boolean dark = dist != 2 && dist != 4;
                setFunc(m, f, r, c, dark);
            }
        }
    }

    private static void drawAlignment(boolean[][] m, boolean[][] f, int cr, int cc) {
        for (int dr = -2; dr <= 2; dr++) {
            for (int dc = -2; dc <= 2; dc++) {
                int dist = Math.max(Math.abs(dr), Math.abs(dc));
                setFunc(m, f, cr + dr, cc + dc, dist != 1);
            }
        }
    }

    private static void setFunc(boolean[][] m, boolean[][] f, int r, int c, boolean dark) {
        m[r][c] = dark;
        f[r][c] = true;
    }

    private static void drawCodewords(boolean[][] m, boolean[][] f, int size, byte[] data, int mask) {
        int bitIdx = 0;
        int totalBits = data.length * 8;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = ((right + 1) & 2) == 0;
                    int y = upward ? size - 1 - vert : vert;
                    if (!f[y][x] && bitIdx < totalBits) {
                        boolean bit = ((data[bitIdx >>> 3] >>> (7 - (bitIdx & 7))) & 1) != 0;
                        m[y][x] = bit ^ maskBit(mask, y, x);
                        bitIdx++;
                    }
                }
            }
        }
    }

    private static void drawFormatBits(boolean[][] m, boolean[][] f, int size, int eccBits2, int mask) {
        int data = (eccBits2 << 3) | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ (((rem >>> 9) & 1) * 0x537);
        int bits = ((data << 10) | rem) ^ 0x5412;
        for (int i = 0; i <= 5; i++) setFunc(m, f, 8, i, ((bits >>> i) & 1) != 0);
        setFunc(m, f, 8, 7, ((bits >>> 6) & 1) != 0);
        setFunc(m, f, 8, 8, ((bits >>> 7) & 1) != 0);
        setFunc(m, f, 7, 8, ((bits >>> 8) & 1) != 0);
        for (int i = 9; i < 15; i++) setFunc(m, f, 14 - i, 8, ((bits >>> i) & 1) != 0);

        for (int i = 0; i < 8; i++) setFunc(m, f, size - 1 - i, 8, ((bits >>> i) & 1) != 0);
        for (int i = 8; i < 15; i++) setFunc(m, f, 8, size - 15 + i, ((bits >>> i) & 1) != 0);
        setFunc(m, f, size - 8, 8, true);
    }

    private static boolean maskBit(int mask, int r, int c) {
        return switch (mask) {
            case 0 -> (r + c) % 2 == 0;
            case 1 -> r % 2 == 0;
            case 2 -> c % 3 == 0;
            case 3 -> (r + c) % 3 == 0;
            case 4 -> (r / 2 + c / 3) % 2 == 0;
            case 5 -> (r * c) % 2 + (r * c) % 3 == 0;
            case 6 -> ((r * c) % 2 + (r * c) % 3) % 2 == 0;
            case 7 -> ((r + c) % 2 + (r * c) % 3) % 2 == 0;
            default -> false;
        };
    }

    private static int penaltyScore(boolean[][] m, int size) {
        int score = 0;
        for (int r = 0; r < size; r++) {
            int run = 1;
            for (int c = 1; c < size; c++) {
                if (m[r][c] == m[r][c - 1]) run++;
                else {
                    if (run >= 5) score += 3 + (run - 5);
                    run = 1;
                }
            }
            if (run >= 5) score += 3 + (run - 5);
        }
        for (int c = 0; c < size; c++) {
            int run = 1;
            for (int r = 1; r < size; r++) {
                if (m[r][c] == m[r - 1][c]) run++;
                else {
                    if (run >= 5) score += 3 + (run - 5);
                    run = 1;
                }
            }
            if (run >= 5) score += 3 + (run - 5);
        }
        for (int r = 0; r < size - 1; r++) {
            for (int c = 0; c < size - 1; c++) {
                boolean b = m[r][c];
                if (b == m[r][c + 1] && b == m[r + 1][c] && b == m[r + 1][c + 1]) score += 3;
            }
        }
        return score;
    }

    private static byte[] rsDivisor(int degree) {
        byte[] result = new byte[degree];
        result[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) {
                int val = gfMul(result[j] & 0xFF, root);
                if (j + 1 < degree) val ^= (result[j + 1] & 0xFF);
                result[j] = (byte) val;
            }
            root = gfMul(root, 0x02);
        }
        return result;
    }

    private static byte[] rsComputeRemainder(byte[] data, byte[] divisor) {
        byte[] result = new byte[divisor.length];
        for (byte b : data) {
            int factor = (b ^ result[0]) & 0xFF;
            System.arraycopy(result, 1, result, 0, result.length - 1);
            result[result.length - 1] = 0;
            for (int i = 0; i < divisor.length; i++) {
                result[i] ^= (byte) gfMul(divisor[i] & 0xFF, factor);
            }
        }
        return result;
    }

    private static int gfMul(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z;
    }

    private static final class BitBuf {
        final List<Byte> bytes = new ArrayList<>();
        int cur;
        int bitPos;
        int len;

        void append(int val, int numBits) {
            for (int i = numBits - 1; i >= 0; i--) {
                cur = (cur << 1) | ((val >>> i) & 1);
                bitPos++;
                len++;
                if (bitPos == 8) {
                    bytes.add((byte) cur);
                    cur = 0;
                    bitPos = 0;
                }
            }
        }

        byte[] toBytes() {
            byte[] out = new byte[bytes.size()];
            for (int i = 0; i < bytes.size(); i++) out[i] = bytes.get(i);
            return out;
        }
    }

    // -------------------------------------------------------------------------
    // QR Decoder Helpers (Finder Detection -> Grid Sampling -> ECC Verify)
    // -------------------------------------------------------------------------

    private record FinderCandidate(double x, double y, double moduleSize, int votes) { }

    private static boolean[] binarizeOtsu(int[] lum) {
        int[] hist = new int[256];
        for (int v : lum) hist[v]++;
        int total = lum.length;
        long sum = 0;
        for (int i = 0; i < 256; i++) sum += (long) i * hist[i];
        long sumB = 0;
        int wB = 0;
        double maxVar = -1;
        int thresh = 128;
        for (int t = 0; t < 256; t++) {
            wB += hist[t];
            if (wB == 0) continue;
            int wF = total - wB;
            if (wF == 0) break;
            sumB += (long) t * hist[t];
            double mB = (double) sumB / wB;
            double mF = (double) (sum - sumB) / wF;
            double var = (double) wB * wF * (mB - mF) * (mB - mF);
            if (var > maxVar) {
                maxVar = var;
                thresh = t;
            }
        }
        boolean[] dark = new boolean[total];
        for (int i = 0; i < total; i++) dark[i] = lum[i] < thresh;
        return dark;
    }

    private static boolean[] binarizeAdaptive(int[] lum, int w, int h) {
        long[] integral = new long[(w + 1) * (h + 1)];
        int stride = w + 1;
        for (int y = 0; y < h; y++) {
            long rowSum = 0;
            for (int x = 0; x < w; x++) {
                rowSum += lum[y * w + x];
                integral[(y + 1) * stride + (x + 1)] = integral[y * stride + (x + 1)] + rowSum;
            }
        }
        int rad = Math.max(8, Math.min(28, Math.min(w, h) / 14));
        boolean[] dark = new boolean[w * h];
        for (int y = 0; y < h; y++) {
            int y0 = Math.max(0, y - rad);
            int y1 = Math.min(h - 1, y + rad);
            for (int x = 0; x < w; x++) {
                int x0 = Math.max(0, x - rad);
                int x1 = Math.min(w - 1, x + rad);
                long area = (long) (x1 - x0 + 1) * (y1 - y0 + 1);
                long sum = integral[(y1 + 1) * stride + (x1 + 1)]
                        - integral[y0 * stride + (x1 + 1)]
                        - integral[(y1 + 1) * stride + x0]
                        + integral[y0 * stride + x0];
                dark[y * w + x] = lum[y * w + x] * area < sum * 0.88;
            }
        }
        return dark;
    }

    private static List<FinderCandidate> findFinderPatterns(boolean[] dark, int w, int h) {
        List<FinderCandidate> raw = new ArrayList<>();
        int step = Math.max(1, Math.min(3, Math.min(w, h) / 280));
        int[] counts = new int[5];
        for (int y = 0; y < h; y += step) {
            Arrays.fill(counts, 0);
            int state = 0;
            int rowOff = y * w;
            for (int x = 0; x < w; x++) {
                boolean isDark = dark[rowOff + x];
                if (isDark) {
                    if ((state & 1) == 1) state++;
                    counts[state]++;
                } else {
                    if ((state & 1) == 0) {
                        if (state == 4) {
                            if (foundRatio(counts)) {
                                FinderCandidate cand = crossCheckFinder(dark, w, h, x, y, counts);
                                if (cand != null) raw.add(cand);
                            }
                            counts[0] = counts[2];
                            counts[1] = counts[3];
                            counts[2] = counts[4];
                            counts[3] = 1;
                            counts[4] = 0;
                            state = 3;
                        } else {
                            state++;
                            counts[state]++;
                        }
                    } else {
                        counts[state]++;
                    }
                }
            }
            if (state == 4 && foundRatio(counts)) {
                FinderCandidate cand = crossCheckFinder(dark, w, h, w, y, counts);
                if (cand != null) raw.add(cand);
            }
        }

        // Cluster nearby detections
        List<FinderCandidate> merged = new ArrayList<>();
        for (FinderCandidate c : raw) {
            boolean matched = false;
            for (int i = 0; i < merged.size(); i++) {
                FinderCandidate m = merged.get(i);
                double dist = Math.hypot(c.x - m.x, c.y - m.y);
                if (dist < Math.max(6.0, m.moduleSize * 2.5)
                        && Math.abs(c.moduleSize - m.moduleSize) <= Math.max(1.5, m.moduleSize * 0.4)) {
                    int n = m.votes + 1;
                    merged.set(i, new FinderCandidate(
                            (m.x * m.votes + c.x) / n,
                            (m.y * m.votes + c.y) / n,
                            (m.moduleSize * m.votes + c.moduleSize) / n,
                            n));
                    matched = true;
                    break;
                }
            }
            if (!matched) merged.add(c);
        }
        merged.sort((a, b) -> Integer.compare(b.votes, a.votes));
        return merged;
    }

    private static boolean foundRatio(int[] c) {
        int total = c[0] + c[1] + c[2] + c[3] + c[4];
        if (total < 7) return false;
        double mod = total / 7.0;
        double tol = mod * 0.55;
        return Math.abs(mod - c[0]) < tol
                && Math.abs(mod - c[1]) < tol
                && Math.abs(3 * mod - c[2]) < 3 * tol
                && Math.abs(mod - c[3]) < tol
                && Math.abs(mod - c[4]) < tol;
    }

    private static FinderCandidate crossCheckFinder(boolean[] dark, int w, int h, int endX, int y, int[] hCounts) {
        int totalH = hCounts[0] + hCounts[1] + hCounts[2] + hCounts[3] + hCounts[4];
        double cx = endX - hCounts[4] - hCounts[3] - hCounts[2] / 2.0;
        int ix = Math.max(0, Math.min(w - 1, (int) Math.round(cx)));
        int maxCount = Math.max(8, totalH);
        int[] vCounts = new int[5];
        int i = y;
        while (i >= 0 && dark[i * w + ix]) { vCounts[2]++; i--; }
        if (i < 0) return null;
        while (i >= 0 && !dark[i * w + ix] && vCounts[1] <= maxCount) { vCounts[1]++; i--; }
        if (i < 0 || vCounts[1] > maxCount) return null;
        while (i >= 0 && dark[i * w + ix] && vCounts[0] <= maxCount) { vCounts[0]++; i--; }
        if (vCounts[0] > maxCount) return null;

        i = y + 1;
        while (i < h && dark[i * w + ix]) { vCounts[2]++; i++; }
        if (i == h) return null;
        while (i < h && !dark[i * w + ix] && vCounts[3] <= maxCount) { vCounts[3]++; i++; }
        if (i == h || vCounts[3] > maxCount) return null;
        while (i < h && dark[i * w + ix] && vCounts[4] <= maxCount) { vCounts[4]++; i++; }
        if (vCounts[4] > maxCount) return null;

        int totalV = vCounts[0] + vCounts[1] + vCounts[2] + vCounts[3] + vCounts[4];
        if (5 * Math.abs(totalV - totalH) >= 2 * totalH) return null;
        if (!foundRatio(vCounts)) return null;
        double cy = i - vCounts[4] - vCounts[3] - vCounts[2] / 2.0;
        double modSize = (totalH + totalV) / 14.0;
        return new FinderCandidate(cx, cy, modSize, 1);
    }

    private static String tryDecodeTriple(
            boolean[] dark, int w, int h,
            FinderCandidate f0, FinderCandidate f1, FinderCandidate f2
    ) {
        // Identify Top-Left (right-angle vertex), Top-Right, and Bottom-Left via dot products
        FinderCandidate[] pts = { f0, f1, f2 };
        int tlIdx = -1;
        double bestDotAbs = Double.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            FinderCandidate a = pts[(i + 1) % 3];
            FinderCandidate b = pts[(i + 2) % 3];
            FinderCandidate p = pts[i];
            double vx1 = a.x - p.x, vy1 = a.y - p.y;
            double vx2 = b.x - p.x, vy2 = b.y - p.y;
            double len1 = Math.hypot(vx1, vy1);
            double len2 = Math.hypot(vx2, vy2);
            if (len1 < 12 || len2 < 12) continue;
            if (Math.abs(len1 - len2) / Math.max(len1, len2) > 0.25) continue;
            double cos = Math.abs((vx1 * vx2 + vy1 * vy2) / (len1 * len2));
            if (cos < 0.25 && cos < bestDotAbs) {
                bestDotAbs = cos;
                tlIdx = i;
            }
        }
        if (tlIdx < 0) return null;

        FinderCandidate tl = pts[tlIdx];
        FinderCandidate pA = pts[(tlIdx + 1) % 3];
        FinderCandidate pB = pts[(tlIdx + 2) % 3];
        // Cross product determines TR vs BL: (TR - TL) x (BL - TL) > 0 in screen coords (Y down)
        double cross = (pA.x - tl.x) * (pB.y - tl.y) - (pA.y - tl.y) * (pB.x - tl.x);
        FinderCandidate tr = cross > 0 ? pA : pB;
        FinderCandidate bl = cross > 0 ? pB : pA;

        double mod = (tl.moduleSize + tr.moduleSize + bl.moduleSize) / 3.0;
        if (mod < 1.5) return null;
        double spanX = Math.hypot(tr.x - tl.x, tr.y - tl.y);
        double spanY = Math.hypot(bl.x - tl.x, bl.y - tl.y);
        int estModules = (int) Math.round(((spanX + spanY) / (2.0 * mod)) + 7.0);
        int version = Math.max(1, Math.min(4, Math.round((estModules - 17) / 4.0f)));
        int size = 17 + version * 4;

        // Basis vectors from finder centers (3.5, 3.5) to (size-3.5, 3.5) and (3.5, size-3.5)
        double spanModules = size - 7.0;
        double ux = (tr.x - tl.x) / spanModules;
        double uy = (tr.y - tl.y) / spanModules;
        double vx = (bl.x - tl.x) / spanModules;
        double vy = (bl.y - tl.y) / spanModules;
        double originX = tl.x - 3.0 * ux - 3.0 * vx;
        double originY = tl.y - 3.0 * uy - 3.0 * vy;

        boolean[][] grid = new boolean[size][size];
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                int sx = (int) Math.round(originX + c * ux + r * vx);
                int sy = (int) Math.round(originY + c * uy + r * vy);
                if (sx < 0 || sx >= w || sy < 0 || sy >= h) return null;
                grid[r][c] = sampleModule(dark, w, h, originX + c * ux + r * vx, originY + c * uy + r * vy, mod);
            }
        }

        // Verify timing strip pattern sanity
        if (!grid[6][6] || !grid[size - 8][8]) return null;

        // Rebuild standard 15-bit format info MSB->LSB matching drawFormatBits
        int fmtA = 0;
        for (int i = 14; i >= 9; i--) fmtA = (fmtA << 1) | (grid[14 - i][8] ? 1 : 0);
        fmtA = (fmtA << 1) | (grid[7][8] ? 1 : 0);
        fmtA = (fmtA << 1) | (grid[8][8] ? 1 : 0);
        fmtA = (fmtA << 1) | (grid[8][7] ? 1 : 0);
        for (int i = 5; i >= 0; i--) fmtA = (fmtA << 1) | (grid[8][i] ? 1 : 0);

        int[] decodedFmt = decodeFormatInfo(fmtA);
        if (decodedFmt == null || decodedFmt[0] != 0) return null; // We encode Level M (0)
        int mask = decodedFmt[1];

        boolean[][] isFunc = new boolean[size][size];
        drawFunctionPatterns(new boolean[size][size], isFunc, version, size);
        int[] spec = V_SPEC_M[version];
        byte[] allCw = new byte[spec[0]];
        int bitIdx = 0;
        int totalBits = allCw.length * 8;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = ((right + 1) & 2) == 0;
                    int y = upward ? size - 1 - vert : vert;
                    if (!isFunc[y][x] && bitIdx < totalBits) {
                        boolean unmasked = grid[y][x] ^ maskBit(mask, y, x);
                        if (unmasked) allCw[bitIdx >>> 3] |= (byte) (1 << (7 - (bitIdx & 7)));
                        bitIdx++;
                    }
                }
            }
        }

        // De-interleave & verify RS remainder = 0 per block
        int dataPerBlock = spec[1];
        int eccPerBlock = spec[2];
        int numBlocks = spec[3];
        byte[][] blocksData = new byte[numBlocks][dataPerBlock];
        byte[][] blocksEcc = new byte[numBlocks][eccPerBlock];
        int pos = 0;
        for (int i = 0; i < dataPerBlock; i++) {
            for (int b = 0; b < numBlocks; b++) blocksData[b][i] = allCw[pos++];
        }
        for (int i = 0; i < eccPerBlock; i++) {
            for (int b = 0; b < numBlocks; b++) blocksEcc[b][i] = allCw[pos++];
        }
        byte[] div = rsDivisor(eccPerBlock);
        for (int b = 0; b < numBlocks; b++) {
            byte[] calc = rsComputeRemainder(blocksData[b], div);
            if (!Arrays.equals(calc, blocksEcc[b])) return null;
        }

        byte[] dataCw = new byte[dataPerBlock * numBlocks];
        for (int b = 0; b < numBlocks; b++) {
            System.arraycopy(blocksData[b], 0, dataCw, b * dataPerBlock, dataPerBlock);
        }
        return parseByteModePayload(dataCw);
    }

    private static boolean sampleModule(boolean[] dark, int w, int h, double cx, double cy, double mod) {
        if (mod < 3.0) {
            int ix = Math.max(0, Math.min(w - 1, (int) Math.round(cx)));
            int iy = Math.max(0, Math.min(h - 1, (int) Math.round(cy)));
            return dark[iy * w + ix];
        }
        int hits = 0;
        double d = mod * 0.2;
        double[][] offsets = { {0, 0}, {-d, 0}, {d, 0}, {0, -d}, {0, d} };
        for (double[] o : offsets) {
            int ix = Math.max(0, Math.min(w - 1, (int) Math.round(cx + o[0])));
            int iy = Math.max(0, Math.min(h - 1, (int) Math.round(cy + o[1])));
            if (dark[iy * w + ix]) hits++;
        }
        return hits >= 3;
    }

    private static int[] decodeFormatInfo(int rawBits15) {
        int bestData = -1;
        int bestDist = 4;
        for (int ecc = 0; ecc < 4; ecc++) {
            for (int mask = 0; mask < 8; mask++) {
                int data = (ecc << 3) | mask;
                int rem = data;
                for (int i = 0; i < 10; i++) rem = (rem << 1) ^ (((rem >>> 9) & 1) * 0x537);
                int candidate = ((data << 10) | rem) ^ 0x5412;
                int dist = Integer.bitCount(rawBits15 ^ candidate);
                if (dist < bestDist) {
                    bestDist = dist;
                    bestData = data;
                }
            }
        }
        if (bestData < 0) return null;
        return new int[] { (bestData >>> 3) & 3, bestData & 7 };
    }

    private static String parseByteModePayload(byte[] dataCw) {
        if (dataCw.length < 2) return null;
        int mode = (dataCw[0] >>> 4) & 0x0F;
        if (mode != 0b0100) return null;
        int len = ((dataCw[0] & 0x0F) << 4) | ((dataCw[1] >>> 4) & 0x0F);
        if (len < 0 || len > dataCw.length - 2) return null;
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            int b = ((dataCw[1 + i] & 0x0F) << 4) | ((dataCw[2 + i] >>> 4) & 0x0F);
            out[i] = (byte) b;
        }
        return new String(out, StandardCharsets.UTF_8);
    }
}
