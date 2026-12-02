package com.ballbot.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * 금맥찾기 미니게임 자동 플레이 — PC 금맥 봇(gold_bot.py v21) 그대로 옮김.
 *  1) 씻기: 접시를 누른 채 점선 원에 닿지 않는 최대 폭으로 빠르게 흔들기 (점선 원의 크기·중심을 추적)
 *  2) 결정금: 크림색 동그라미가 뜨면 그 중심을 바로 탭
 *  3) 강 지도: 가장 최근 ▲ 칸에서 갈라지는 길(깊이 우선), 빛나는 점선 길 우선, ✕ 위쪽 제외
 *  4) 지하: 금색 점줄을 한 붓으로 빠르게 문지르기
 *  5) '바로 받기' 버튼 자동 탭
 * 좌표: 처리용 화면 px (폭 432). 화면 배치는 폭(w) 비율.
 */
public final class GoldBot {

    /** 손가락 조작 (처리 화면 px 기준) */
    public interface Touch {
        void tap(double x, double y);
        /** 누른 채로 (cx±amp, cy) 를 아주 빠르게 왕복 (이미 흔드는 중이면 중심/폭만 바꿈) */
        void shake(double cx, double cy, double amp);
        void stopShake();
        /** 손을 뗐다가 다시 누름 (접시가 안 움직일 때) */
        void repress();
        /** 여러 손가락으로 동시에 문지르기: 손가락 i 가 (xs[i], ys[i]) 점들을 ms[i] 동안 따라감 */
        void drag(double[][] xs, double[][] ys, long[] ms);
        boolean busy();
    }

    // ── 설정 (PC CFG 와 같음)
    static final double PAN_CX = 0.500, PAN_CY = 1.500, PAN_IN = 0.30;
    static final double SHAKE_AMP = 0.090, SHAKE_MIN = 0.020;
    static final double EDGE_USE = 0.78, RING_MAX = 0.455, HAND_MAX = 0.095, EDGE_MARGIN = 0.012;
    static final double MARKER_WAIT = 0.25, SCRUB_CELL = 0.022;
    static final double SCRUB_SPEED = 25.0;     // 지하 문지르기 속도 (화면 폭/초)

    public enum Scene { MENU, RIVER, UNDER }

    // ── 픽셀
    static int R(int c) { return (c >> 16) & 255; }
    static int G(int c) { return (c >> 8) & 255; }
    static int B(int c) { return c & 255; }

    // =====================================================================
    // 화면 인식
    // =====================================================================
    static boolean panPx(int c) {
        int r = R(c), g = G(c), b = B(c);
        return b > r + 35 && b > 110 && g > r && b > g + 10;
    }

    static boolean dirtPx(int c) {
        int r = R(c), g = G(c), b = B(c);
        return r > 95 && r < 200 && r - b > 28 && r >= g && r - g < 40 && g - b > 12;
    }

    static boolean goldPx(int c) {
        int r = R(c), g = G(c), b = B(c);
        return r > 200 && g > 140 && b < 130 && r - b > 100;
    }

    static boolean dashRingPx(int c) {   // 점선 원 색 (흰/주황/빨강)
        int r = R(c), g = G(c), b = B(c);
        return (r > 195 && g > 195 && b > 185 && Math.abs(r - b) < 45)
                || (r > 228 && g > 150 && g < 210 && b < 110 && r - b > 120)
                || (r > 190 && g < 130 && b < 130 && r - g > 80);
    }

    static boolean redPx(int c) {
        int r = R(c), g = G(c), b = B(c);
        return r > 190 && g < 120 && b < 120 && r - g > 90;
    }

    static int panRim(int[] px, int w, int h) {
        double cx = PAN_CX * w, cy = PAN_CY * w;
        int n = 0;
        for (int i = 0; i < 36; i++) {
            double a = i * Math.PI / 18, ca = Math.cos(a), sa = Math.sin(a);
            int hit = 0;
            for (double rf = 0.30; rf < 0.435; rf += 0.006) {
                int x = (int) (cx + ca * rf * w), y = (int) (cy + sa * rf * w);
                if (x < 0 || x >= w || y < 0 || y >= h) continue;
                if (panPx(px[y * w + x])) hit++;
            }
            if (hit >= 2) n++;
        }
        return n;
    }

    static Scene scene(int[] px, int w, int h) {
        if (panRim(px, w, h) >= 18) return Scene.RIVER;
        int y0 = (int) (0.35 * w), y1 = (int) Math.min(h, 0.85 * w);
        int gn = 0, tot = 0;
        for (int y = y0; y < y1; y += 3)
            for (int x = 0; x < w; x += 3) {
                int c = px[y * w + x];
                int r = R(c), g = G(c), b = B(c);
                if (g > r + 3 && g > b && g > 40) gn++;
                tot++;
            }
        double green = tot > 0 ? gn / (double) tot : 0;
        int a = (int) (0.2 * h), bb = (int) (0.85 * h), dark = 0, red = 0, n = 0;
        for (int y = a; y < bb; y += 3)
            for (int x = 0; x < w; x += 3) {
                int c = px[y * w + x];
                int r = R(c), g = G(c), b = B(c);
                int mx = Math.max(r, Math.max(g, b));
                if (mx < 32) dark++;
                if (r > b + 6 && r >= g) red++;
                n++;
            }
        if (n > 0 && dark / (double) n < 0.1 && red / (double) n > 0.85 && green < 0.05) return Scene.UNDER;
        return Scene.MENU;
    }

    /** {접시 밀림 dx, 접시 반지름} 또는 null */
    static double[] panOffset(int[] px, int w, int h) {
        double cx = PAN_CX * w, cy = PAN_CY * w;
        int x0 = (int) Math.max(0, cx - 0.48 * w), x1 = (int) Math.min(w, cx + 0.48 * w);
        List<Double> L = new ArrayList<>(), Rr = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            double dy = (-0.04 + 0.01 * i) * w;
            int y = (int) (cy + dy);
            if (y < 0 || y >= h) continue;
            int first = -1, last = -1, cnt = 0;
            for (int x = x0; x < x1; x++)
                if (panPx(px[y * w + x])) { if (first < 0) first = x; last = x; cnt++; }
            if (cnt < 10) continue;
            L.add((double) first);
            Rr.add((double) last);
        }
        if (L.size() < 3) return null;
        double l = median(L), r = median(Rr);
        return new double[]{(l + r) / 2 - cx, (r - l) / 2};
    }

    static double median(List<Double> v) {
        List<Double> s = new ArrayList<>(v);
        Collections.sort(s);
        int n = s.size();
        return n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2;
    }

    static double dirtFrac(int[] px, int w, int h) {
        double cx = PAN_CX * w, cy = PAN_CY * w, r0 = PAN_IN * w;
        int n = 0, d = 0;
        int ya = (int) Math.max(0, cy - r0), yb = (int) Math.min(h - 1, cy + r0);
        for (int y = ya; y <= yb; y++) {
            double dy = y - cy;
            double half = Math.sqrt(Math.max(0, r0 * r0 - dy * dy));
            int xa = (int) Math.max(0, Math.ceil(cx - half)), xb = (int) Math.min(w - 1, Math.floor(cx + half));
            for (int x = xa; x <= xb; x++) {
                n++;
                if (dirtPx(px[y * w + x])) d++;
            }
        }
        return n == 0 ? 0 : d / (double) n;
    }

    /** 접시 가운데(반지름 0.28w)의 맑음 = 파랑 평균 - 빨강 평균 */
    static double clearness(int[] px, int w, int h) {
        double cx = PAN_CX * w, cy = PAN_CY * w, r0 = 0.28 * w;
        long sb = 0, sr = 0;
        int n = 0;
        int ya = (int) Math.max(0, cy - r0), yb = (int) Math.min(h - 1, cy + r0);
        for (int y = ya; y <= yb; y++) {
            double dy = y - cy;
            double half = Math.sqrt(Math.max(0, r0 * r0 - dy * dy));
            int xa = (int) Math.max(0, Math.ceil(cx - half)), xb = (int) Math.min(w - 1, Math.floor(cx + half));
            for (int x = xa; x <= xb; x++) {
                int c = px[y * w + x];
                sb += B(c);
                sr += R(c);
                n++;
            }
        }
        return n == 0 ? 0 : (sb - sr) / (double) n;
    }

    /** 점선 원 색: "red" / "orange" / null */
    static String ringState(int[] px, int w, int h, double[] po) {
        double cx = PAN_CX * w, cy = PAN_CY * w;
        double dx = po != null ? po[0] : 0, pr = po != null ? po[1] : 0.35 * w;
        int red = 0, org = 0, redRim = 0;
        double rOut = 0.52 * w, rIn = pr + 0.012 * w;
        double rimA = pr - 0.02 * w, rimB = pr + 0.01 * w;
        int ya = (int) Math.max(0, cy - rOut), yb = (int) Math.min(h - 1, cy + rOut);
        for (int y = ya; y <= yb; y++) {
            for (int x = 0; x < w; x++) {
                double dFix = Math.hypot(x - cx, y - cy);
                double dPan = Math.hypot(x - (cx + dx), y - cy);
                int c = px[y * w + x];
                if (dPan > rIn && dFix < rOut) {
                    int r = R(c), g = G(c), b = B(c);
                    if (r > 190 && g < 120 && b < 120 && r - g > 90) red++;
                    if (r > 228 && g > 155 && g < 205 && b < 95 && r - b > 150) org++;
                }
                if (dPan >= rimA && dPan <= rimB && redPx(c)) redRim++;
            }
        }
        if (red > 0.10 * w || redRim > 0.10 * w) return "red";
        if (org > 0.12 * w) return "orange";
        return null;
    }

    private final Random rng = new Random(0);

    /** 점선 원의 {중심x, 중심y, 반지름} (RANSAC) 또는 null */
    double[] ringCircle(int[] px, int w, int h, double[] po) {
        double cx = PAN_CX * w, cy = PAN_CY * w;
        double dx = po != null ? po[0] : 0, pr = po != null ? po[1] : 0.35 * w;
        double start = pr + Math.abs(dx) + 0.012 * w;
        List<double[]> P = new ArrayList<>();
        for (int i = 0; i < 90; i++) {
            double a = i * 2 * Math.PI / 90, ca = Math.cos(a), sa = Math.sin(a);
            for (double rr = start; rr < 0.56 * w; rr += 1.0) {
                int x = (int) (cx + ca * rr), y = (int) (cy + sa * rr);
                if (x < 0 || x >= w || y < 0 || y >= h) continue;
                if (dashRingPx(px[y * w + x])) { P.add(new double[]{x, y}); break; }
            }
        }
        if (P.size() < 12) return null;
        double[] best = null;
        int bn = 0;
        int n = P.size();
        for (int it = 0; it < 80; it++) {
            int i = rng.nextInt(n), j = rng.nextInt(n), k = rng.nextInt(n);
            if (i == j || j == k || i == k) continue;
            double x1 = P.get(i)[0], y1 = P.get(i)[1], x2 = P.get(j)[0], y2 = P.get(j)[1], x3 = P.get(k)[0], y3 = P.get(k)[1];
            double d = 2 * (x1 * (y2 - y3) + x2 * (y3 - y1) + x3 * (y1 - y2));
            if (Math.abs(d) < 1e-6) continue;
            double s1 = x1 * x1 + y1 * y1, s2 = x2 * x2 + y2 * y2, s3 = x3 * x3 + y3 * y3;
            double ux = (s1 * (y2 - y3) + s2 * (y3 - y1) + s3 * (y1 - y2)) / d;
            double uy = (s1 * (x3 - x2) + s2 * (x1 - x3) + s3 * (x2 - x1)) / d;
            double R = Math.hypot(x1 - ux, y1 - uy);
            if (!(0.38 * w < R && R < 0.52 * w) || Math.hypot(ux - cx, uy - cy) > 0.10 * w) continue;
            int cnt = 0;
            for (double[] p : P) if (Math.abs(Math.hypot(p[0] - ux, p[1] - uy) - R) < 3) cnt++;
            if (cnt > bn) { bn = cnt; best = new double[]{ux, uy, R}; }
        }
        if (best == null || bn < 10) return null;
        // 최소제곱으로 다듬기: 2ux*x + 2uy*y + c = x²+y²
        double ux = best[0], uy = best[1], R = best[2];
        double[][] A = new double[3][3];
        double[] bv = new double[3];
        int m = 0;
        for (double[] p : P) {
            if (Math.abs(Math.hypot(p[0] - ux, p[1] - uy) - R) >= 3) continue;
            double[] row = {2 * p[0], 2 * p[1], 1};
            double rhs = p[0] * p[0] + p[1] * p[1];
            for (int a = 0; a < 3; a++) {
                for (int b = 0; b < 3; b++) A[a][b] += row[a] * row[b];
                bv[a] += row[a] * rhs;
            }
            m++;
        }
        double[] sol = solve3(A, bv);
        if (m >= 3 && sol != null) {
            double r2 = sol[2] + sol[0] * sol[0] + sol[1] * sol[1];
            if (r2 > 0) return new double[]{sol[0], sol[1], Math.sqrt(r2)};
        }
        return best;
    }

    static double[] solve3(double[][] A, double[] b) {
        double[][] M = new double[3][4];
        for (int i = 0; i < 3; i++) { System.arraycopy(A[i], 0, M[i], 0, 3); M[i][3] = b[i]; }
        for (int c = 0; c < 3; c++) {
            int p = c;
            for (int r = c + 1; r < 3; r++) if (Math.abs(M[r][c]) > Math.abs(M[p][c])) p = r;
            if (Math.abs(M[p][c]) < 1e-9) return null;
            double[] t = M[c]; M[c] = M[p]; M[p] = t;
            for (int r = 0; r < 3; r++) {
                if (r == c) continue;
                double f = M[r][c] / M[c][c];
                for (int k = c; k < 4; k++) M[r][k] -= f * M[c][k];
            }
        }
        return new double[]{M[0][3] / M[0][0], M[1][3] / M[1][1], M[2][3] / M[2][2]};
    }

    /** 4방향 연결 덩어리: {넓이, x, y, 폭, 높이, 중심x, 중심y} */
    static List<double[]> comps(boolean[] m, int w, int h, int minN) {
        List<double[]> out = new ArrayList<>();
        boolean[] seen = new boolean[m.length];
        int[] q = new int[m.length];
        for (int i = 0; i < m.length; i++) {
            if (!m[i] || seen[i]) continue;
            int qh = 0, qt = 0;
            q[qt++] = i; seen[i] = true;
            int xa = w, xb = -1, ya = h, yb = -1;
            double sx = 0, sy = 0;
            while (qh < qt) {
                int p = q[qh++];
                int x = p % w, y = p / w;
                sx += x; sy += y;
                if (x < xa) xa = x; if (x > xb) xb = x; if (y < ya) ya = y; if (y > yb) yb = y;
                if (x > 0 && m[p - 1] && !seen[p - 1]) { seen[p - 1] = true; q[qt++] = p - 1; }
                if (x < w - 1 && m[p + 1] && !seen[p + 1]) { seen[p + 1] = true; q[qt++] = p + 1; }
                if (y > 0 && m[p - w] && !seen[p - w]) { seen[p - w] = true; q[qt++] = p - w; }
                if (y < h - 1 && m[p + w] && !seen[p + w]) { seen[p + w] = true; q[qt++] = p + w; }
            }
            if (qt >= minN) out.add(new double[]{qt, xa, ya, xb - xa + 1, yb - ya + 1, sx / qt, sy / qt});
        }
        return out;
    }

    /** 결정금이 모이면 게임이 그리는 크림색 동그라미의 중심 {x, y, 넓이} 또는 null */
    static double[] crystalRing(int[] px, int w, int h) {
        double cx = PAN_CX * w, cy = PAN_CY * w;
        int R0 = (int) (0.40 * w);
        int x0 = (int) Math.max(0, cx - R0), y0 = (int) Math.max(0, cy - R0);
        int x1 = (int) Math.min(w, cx + R0), y1 = (int) Math.min(h, cy + R0);
        int sw = x1 - x0, sh = y1 - y0;
        if (sw <= 0 || sh <= 0) return null;
        boolean[] m = new boolean[sw * sh];
        for (int y = 0; y < sh; y++)
            for (int x = 0; x < sw; x++) {
                int c = px[(y + y0) * w + x + x0];
                int r = R(c), g = G(c), b = B(c);
                m[y * sw + x] = r > 225 && g > 200 && b > 140 && b < 220 && r - b > 38;
            }
        double[] best = null;
        for (double[] cp : comps(m, sw, sh, 15)) {
            double a = cp[0], bw = cp[3], bh = cp[4];
            if (!(0.15 * w <= bw && bw <= 0.32 * w && 0.15 * w <= bh && bh <= 0.32 * w)) continue;
            if (Math.abs(bw - bh) > 0.2 * Math.max(bw, bh) || a > 0.30 * bw * bh) continue;
            double ccx = x0 + cp[1] + bw / 2.0, ccy = y0 + cp[2] + bh / 2.0;
            if (Math.hypot(ccx - cx, ccy - cy) > 0.28 * w) continue;
            if (best == null || a > best[2]) best = new double[]{ccx, ccy, a};
        }
        return best;
    }

    /** 접시 안 금이 가장 많이 모인 곳 {x, y, 밀도} 또는 null */
    static double[] goldBlob(int[] px, int w, int h) {
        double cx = PAN_CX * w, cy = PAN_CY * w, r0 = 0.34 * w;
        int[] ii = new int[(w + 1) * (h + 1)];   // 적분 영상
        int cnt = 0;
        for (int y = 0; y < h; y++) {
            int row = 0;
            for (int x = 0; x < w; x++) {
                int v = 0;
                double dd = Math.hypot(x - cx, y - cy);
                if (dd <= r0 && goldPx(px[y * w + x])) { v = 1; cnt++; }
                row += v;
                ii[(y + 1) * (w + 1) + x + 1] = ii[y * (w + 1) + x + 1] + row;
            }
        }
        if (cnt < 3) return null;
        int k = Math.max(3, (int) (w * 0.06)) | 1, hk = k / 2;
        double bv = -1, bx = 0, by = 0;
        int ya = (int) Math.max(0, cy - r0), yb = (int) Math.min(h - 1, cy + r0);
        for (int y = ya; y <= yb; y++)
            for (int x = (int) Math.max(0, cx - r0); x <= Math.min(w - 1, cx + r0); x++) {
                int xa = Math.max(0, x - hk), xb2 = Math.min(w, x + hk + 1), yA = Math.max(0, y - hk), yB = Math.min(h, y + hk + 1);
                int s = ii[yB * (w + 1) + xb2] - ii[yA * (w + 1) + xb2] - ii[yB * (w + 1) + xa] + ii[yA * (w + 1) + xa];
                if (s > bv) { bv = s; bx = x; by = y; }
            }
        return new double[]{bx, by, bv};
    }

    // ── 강 지도
    public static final class Node {
        public double x, y, r;
        public boolean visited, current;
        public int up, cross, depth = -1;
        public double lit = 0;
        Node parent;
        Node(double x, double y, double r, boolean v) { this.x = x; this.y = y; this.r = r; this.visited = v; }
        boolean good() { return up > cross; }
        boolean bad() { return cross > up; }
        @Override public String toString() {
            return (current ? "C" : visited ? "V" : "U") + "(" + Math.round(x) + "," + Math.round(y) + (good() ? " ▲" : "") + (bad() ? " ✕" : "") + ")";
        }
    }

    static boolean upPx(int c) { int r = R(c), g = G(c), b = B(c); return g > 180 && r < 170 && b < 170 && g - r > 50 && g - b > 40; }
    static boolean crossPx(int c) { int r = R(c), g = G(c), b = B(c); return r > 200 && g > 85 && g < 165 && b > 70 && b < 155 && r - g > 70 && Math.abs(g - b) < 35; }
    static boolean dashPx(int c) { int r = R(c), g = G(c), b = B(c); return r > 180 && g > 160 && b < 175 && r - b > 50 && g - b > 35; }
    static boolean tealPx(int c) { int r = R(c), g = G(c), b = B(c); return g > r + 35 && b > r + 35; }

    static List<Node> mapNodes(int[] px, int w, int h) {
        double u = w / 720.0;
        int y0 = (int) (0.20 * w), y1 = (int) Math.min(h, 0.98 * w);
        int mh = y1 - y0;
        List<Node> nodes = new ArrayList<>();
        if (mh <= 0) return nodes;
        boolean[] white = new boolean[w * mh], unv = new boolean[w * mh], vis = new boolean[w * mh], dark = new boolean[w * mh];
        for (int y = 0; y < mh; y++)
            for (int x = 0; x < w; x++) {
                int c = px[(y + y0) * w + x];
                int r = R(c), g = G(c), b = B(c);
                int i = y * w + x;
                white[i] = r > 200 && g > 200 && b > 190 && Math.abs(r - b) < 40;
                unv[i] = r > 120 && r < 220 && g > 150 && b > 150 && b >= r - 5 && g >= r && Math.abs(g - b) < 35;
                vis[i] = r > 150 && g > 95 && g < 210 && b < 105 && r - b > 110 && r - g > 25;
                dark[i] = r > 85 && r < 150 && g > 65 && g < 125 && b > 20 && b < 75 && r - b > 45 && r - g > 8 && r - g < 30;
            }
        boolean[][] ms = {unv, vis, dark};
        boolean[] visited = {false, true, true};
        for (int mi = 0; mi < 3; mi++) {
            for (double[] cp : comps(ms[mi], w, mh, 4)) {
                double a = cp[0], bw = cp[3], bh = cp[4], cx = cp[5], cy = cp[6];
                double rad = Math.max(bw, bh) / 2;
                boolean v = visited[mi];
                if (!v && !(4.5 * u <= rad && rad <= 15 * u)) continue;
                if (v && !(12 * u <= rad && rad <= 30 * u)) continue;
                if (Math.abs(bw - bh) > Math.max(bw, bh) * 0.45 || a < 0.35 * Math.PI * rad * rad) continue;
                if (v) {
                    if (Math.abs(bw - bh) > Math.max(bw, bh) * 0.25 || a < 0.55 * Math.PI * rad * rad) continue;
                    int ix = (int) cx, iy = (int) cy, rr = Math.max(2, (int) (rad * 0.6));
                    int txt = 0;
                    for (int y = Math.max(0, iy - rr); y < Math.min(mh, iy + rr); y++)
                        for (int x = Math.max(0, ix - rr); x < Math.min(w, ix + rr); x++) {
                            int c = px[(y + y0) * w + x];
                            if (R(c) > 215 && G(c) > 215 && B(c) > 200) txt++;
                        }
                    int ro = (int) (rad + 9 * u), teal = 0;
                    for (int y = Math.max(0, iy - ro); y < Math.min(mh, iy + ro); y++)
                        for (int x = Math.max(0, ix - ro); x < Math.min(w, ix + ro); x++) {
                            int c = px[(y + y0) * w + x];
                            if (G(c) > R(c) + 50 && B(c) > R(c) + 50) teal++;
                        }
                    if (txt < 2 || teal < 3) continue;
                }
                nodes.add(new Node(cx, cy + y0, rad, v));
            }
        }
        for (double[] cp : comps(white, w, mh, 4)) {        // 흰 고리 = 지금 칸
            double a = cp[0], bw = cp[3], bh = cp[4];
            if (!(30 * u <= bw && bw <= 70 * u && 30 * u <= bh && bh <= 70 * u) || a > 0.6 * bw * bh) continue;
            double mx = cp[1] + bw / 2, my = cp[2] + bh / 2 + y0;
            Node near = null;
            for (Node n : nodes) if (Math.hypot(n.x - mx, n.y - my) < 20 * u) { near = n; break; }
            if (near == null) { near = new Node(mx, my, bw / 2, true); nodes.add(near); }
            near.visited = near.current = true;
        }
        return nodes;
    }

    static int[] markerCounts(int[] px, int w, int h, double x, double y) {
        double u = w / 720.0;
        int ya = (int) Math.max(0, y - 25 * u), yb = (int) Math.min(h, y + 40 * u);
        int xa = (int) Math.max(0, x + 5 * u), xb = (int) Math.min(w, x + 50 * u);
        int up = 0, cr = 0;
        for (int yy = ya; yy < yb; yy++)
            for (int xx = xa; xx < xb; xx++) {
                int c = px[yy * w + xx];
                if (upPx(c)) up++;
                if (crossPx(c)) cr++;
            }
        return new int[]{up, cr};
    }

    /** 두 칸 사이 (t0~t1 구간) 에 마스크가 깔린 비율 */
    static double lineFrac(int[] px, int w, int h, Node a, Node b, double t0, double t1, int steps, int band, boolean river) {
        int hits = 0;
        for (int i = 0; i < steps; i++) {
            double t = t0 + (t1 - t0) * i / (steps - 1);
            int x = (int) (a.x + (b.x - a.x) * t), y = (int) (a.y + (b.y - a.y) * t);
            boolean hit = false;
            for (int yy = Math.max(0, y - band); yy <= Math.min(h - 1, y + band) && !hit; yy++)
                for (int xx = Math.max(0, x - band); xx <= Math.min(w - 1, x + band); xx++) {
                    int c = px[yy * w + xx];
                    if (dashPx(c) || (river && tealPx(c))) { hit = true; break; }
                }
            if (hit) hits++;
        }
        return hits / (double) steps;
    }

    static double dashed(int[] px, int w, int h, Node a, Node b) {
        return lineFrac(px, w, h, a, b, 0.35, 0.85, 20, Math.max(2, (int) (w / 720.0 * 5)), false);
    }

    static double riverLink(int[] px, int w, int h, Node a, Node b) {
        return lineFrac(px, w, h, a, b, 0.15, 0.85, 16, Math.max(2, (int) (w / 720.0 * 6)), true);
    }

    static double dashScore(int[] px, int w, int h, Node n, List<Node> nodes) {
        double sc = n.parent != null ? dashed(px, w, h, n.parent, n) : 0;
        List<Node> ups = new ArrayList<>();
        for (Node m : nodes)
            if (m != n && m.y < n.y - 3 && Math.hypot(m.x - n.x, m.y - n.y) < 0.25 * w) ups.add(m);
        ups.sort((p, q) -> Double.compare(Math.hypot(p.x - n.x, p.y - n.y), Math.hypot(q.x - n.x, q.y - n.y)));
        for (int i = 0; i < Math.min(3, ups.size()); i++) sc = Math.max(sc, dashed(px, w, h, n, ups.get(i)));
        return sc;
    }

    static Node choose(int[] px, int w, int h, List<Node> nodes, List<double[]> banned) {
        double u = w / 720.0;
        for (Node n : nodes) {
            Node best = null;
            double bs = -1e9;
            for (Node m : nodes) {
                if (m == n || m.y <= n.y + 3 * u) continue;
                double d = Math.hypot(m.x - n.x, m.y - n.y);
                if (d > 330 * u) continue;
                double link = riverLink(px, w, h, n, m);
                double sc = link * 2.0 - d / w;
                if (link >= 0.75 && sc > bs) { best = m; bs = sc; }
            }
            if (best == null) {
                double bd = 1e9;
                for (Node m : nodes) {
                    if (m == n || m.y <= n.y + 3 * u) continue;
                    double d = Math.hypot(m.x - n.x, m.y - n.y);
                    if (d < bd) { best = m; bd = d; }
                }
                if (bd >= 330 * u) best = null;
            }
            n.parent = best;
        }
        Node pick = null;
        double ps = -1e9;
        for (Node n : nodes) {
            if (n.visited) continue;
            boolean ban = false;
            for (double[] bb : banned) if (Math.hypot(n.x - bb[0], n.y - bb[1]) < 0.03 * w) ban = true;
            if (ban) continue;
            Node p = n.parent;
            if (p == null || !p.visited) continue;
            boolean dead = false;
            for (Node a = p; a != null; a = a.parent) if (a.bad()) { dead = true; break; }
            if (dead) continue;
            n.lit = dashScore(px, w, h, n, nodes);
            double s = 100.0 * p.depth;
            s += p.current ? 5 : 0;
            s += p.good() ? 3 : 0;
            s += n.lit >= 0.5 ? 4 : 0;
            s -= p.y / w + 2.0 * Math.hypot(n.x - p.x, n.y - p.y) / w;
            s -= n.x / w * 0.01;
            if (s > ps) { pick = n; ps = s; }
        }
        return pick;
    }

    // ── 지하
    static List<double[]> underPoints(int[] px, int w, int h) {
        int c = Math.max(4, (int) (SCRUB_CELL * w));
        int gh = h / c, gw = w / c;
        int[][] cnt = new int[gh][gw];
        for (int y = (int) (0.15 * h); y < Math.min(gh * c, (int) (0.94 * h)); y++)
            for (int x = 0; x < gw * c; x++) {
                int p = px[y * w + x];
                int r = R(p), g = G(p), b = B(p);
                if (r > 215 && g > 160 && b < 140 && r - b > 90) cnt[y / c][x / c]++;
            }
        List<double[]> out = new ArrayList<>();
        for (int y = 0; y < gh; y++)
            for (int x = 0; x < gw; x++) {
                if (cnt[y][x] < 2) continue;
                int nb = 0;
                for (int dy = -1; dy <= 1; dy++)
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dy == 0) continue;
                        int yy = y + dy, xx = x + dx;
                        if (yy >= 0 && yy < gh && xx >= 0 && xx < gw && cnt[yy][xx] >= 2) nb++;
                    }
                if (nb >= 1) out.add(new double[]{(x + 0.5) * c, (y + 0.5) * c});
            }
        return out;
    }

    static List<double[]> orderPath(List<double[]> pts, double sx, double sy) {
        List<double[]> out = new ArrayList<>();
        boolean[] used = new boolean[pts.size()];
        double cx = sx, cy = sy;
        for (int k = 0; k < pts.size(); k++) {
            int bi = -1;
            double bd = 1e18;
            for (int i = 0; i < pts.size(); i++) {
                if (used[i]) continue;
                double d = Math.hypot(pts.get(i)[0] - cx, pts.get(i)[1] - cy);
                if (d < bd) { bd = d; bi = i; }
            }
            used[bi] = true;
            cx = pts.get(bi)[0]; cy = pts.get(bi)[1];
            out.add(new double[]{cx, cy});
        }
        return out;
    }

    // ── '바로 받기' 버튼 (보라→주황)
    public static double[] findBoost(int[] px, int w, int h) {
        int W = w;
        List<Integer> rows = new ArrayList<>();
        for (int y = 0; y < h; y++) {
            int lp = 0, ro = 0;
            for (int x = (int) (0.05 * W); x < (int) (0.45 * W); x++) {
                int c = px[y * w + x];
                int r = R(c), g = G(c), b = B(c);
                if (b > 215 && g < 115 && r > 95 && r < 205 && b - g > 110) lp++;
            }
            if (lp <= 0.25 * W) continue;
            for (int x = (int) (0.65 * W); x < (int) (0.97 * W); x++) {
                int c = px[y * w + x];
                int r = R(c), g = G(c), b = B(c);
                if (r > 210 && g > 120 && g < 195 && b > 80 && b < 190 && r - b > 55) ro++;
            }
            if (ro > 0.12 * W) rows.add(y);
        }
        if (rows.size() < 0.04 * W) return null;
        int bs = 0, bl = 0, s = rows.get(0), l = 1;
        for (int i = 1; i <= rows.size(); i++) {
            if (i < rows.size() && rows.get(i) == rows.get(i - 1) + 1) { l++; continue; }
            if (l > bl) { bl = l; bs = s; }
            if (i < rows.size()) { s = rows.get(i); l = 1; }
        }
        if (bl < 0.04 * W) return null;
        return new double[]{w / 2.0, bs + bl / 2.0};
    }

    // =====================================================================
    // 봇 상태
    // =====================================================================
    enum Phase { WASH, COLLECT, CHOOSE, WAIT }

    private Phase phase = Phase.WASH;
    private double tPhase = 0, sceneT = 0, boostChk = -9, boostT = -9;
    private Scene lastScene = null;
    private final List<Scene> sceneHist = new ArrayList<>();
    private double amp = SHAKE_AMP;
    private Double panR = null, ringEst = null;
    private final List<double[]> ringHist = new ArrayList<>();
    private double ringDx = 0, ringDy = 0, spillT = -9, repressT = -9;
    private Double emptySince = null;
    private boolean sawDirt = false;
    private int crystalN = 0, taps = 0, tries = 0;
    private final List<double[]> moveHist = new ArrayList<>();
    private final List<double[]> path = new ArrayList<>();
    private final List<double[]> banned = new ArrayList<>();
    private double[] pending = null;
    private Double chooseT0 = null;
    private boolean played = false;
    public boolean gameOver = false;
    public String kind = "";
    public Scene scene = Scene.MENU;
    public String lastLog = "";

    private void log(String s) { lastLog = s; }

    private void setPhase(Phase p, double now) { phase = p; tPhase = now; }

    public void step(int[] px, int w, int h, double now, Touch t) {
        // '바로 받기' 버튼
        if (now - boostChk > 0.3) {
            boostChk = now;
            if (now - boostT > 3.0) {
                double[] bp = findBoost(px, w, h);
                if (bp != null) {
                    boostT = now;
                    t.stopShake();
                    t.tap(bp[0], bp[1]);
                    log("'바로 받기' 눌렀음");
                    return;
                }
            }
        }
        if (t.busy()) return;                 // 문지르기 등 진행 중
        Scene raw = scene(px, w, h);
        sceneHist.add(raw);
        if (sceneHist.size() > 3) sceneHist.remove(0);
        int same = 0;
        for (Scene s : sceneHist) if (s == raw) same++;
        Scene sc = (same == 3 || lastScene == null) ? raw : lastScene;
        if (sc != lastScene) {
            lastScene = sc;
            sceneT = now;
            t.stopShake();
            setPhase(Phase.WASH, now);
            log("장면 → " + sc);
        }
        scene = sc;
        if (sc == Scene.MENU) {
            kind = "대기";
            if (now - sceneT > 1.0) { path.clear(); banned.clear(); chooseT0 = null; }
            if (played && now - sceneT > 6.0 && now - boostT > 2.5) gameOver = true;
            return;
        }
        played = true;
        if (sc == Scene.UNDER) { under(px, w, h, now, t); return; }
        river(px, w, h, now, t);
    }

    private void resetPan() {
        amp = SHAKE_AMP;
        ringEst = null;
        ringHist.clear();
        ringDx = ringDy = 0;
        sawDirt = false;
    }

    private void river(int[] px, int w, int h, double now, Touch t) {
        double dirt = dirtFrac(px, w, h);
        double cx = PAN_CX * w, cy = PAN_CY * w;
        if (phase == Phase.WASH) {
            double[] gb = goldBlob(px, w, h);
            double clear = clearness(px, w, h);
            double[] ring = crystalRing(px, w, h);
            if (ring != null) {                          // 결정금 동그라미 → 바로 탭
                t.stopShake();
                t.tap(ring[0], ring[1]);
                taps = 1;
                log("결정금 탭");
                setPhase(Phase.COLLECT, now);
                return;
            }
            double[] po = panOffset(px, w, h);
            double pdx = po != null ? po[0] : 0;
            boolean okC = gb != null && gb[2] >= 110 && dirt < 0.03 && clear > 35 && Math.hypot(gb[0] - (cx + pdx), gb[1] - cy) < 0.22 * w;
            crystalN = okC ? crystalN + 1 : 0;
            if (okC && crystalN >= 3) {
                t.stopShake();
                t.tap(gb[0], gb[1]);
                taps = 1;
                log("결정금(밀도) 탭");
                setPhase(Phase.COLLECT, now);
                return;
            }
            if (dirt > 0.5) sawDirt = true;
            boolean empty = sawDirt && dirt < 0.03 && clear > 45 && (gb == null || gb[2] < 15);
            if (empty) {
                if (emptySince == null) emptySince = now;
                if (now - emptySince > 0.8) {
                    t.stopShake();
                    emptySince = null;
                    log("접시가 비었음 → 다음 칸");
                    setPhase(Phase.CHOOSE, now);
                    return;
                }
            } else emptySince = null;
            String st = ringState(px, w, h, po);
            double[] rc = ringCircle(px, w, h, po);
            if (rc != null) {
                double rr = Math.min(rc[2], RING_MAX * w);
                ringHist.add(new double[]{rc[0] - cx, rc[1] - cy, rr});
                if (ringHist.size() > 5) ringHist.remove(0);
                double[] a = new double[ringHist.size()], b = new double[ringHist.size()], c = new double[ringHist.size()];
                for (int i = 0; i < ringHist.size(); i++) { a[i] = ringHist.get(i)[0]; b[i] = ringHist.get(i)[1]; c[i] = ringHist.get(i)[2]; }
                ringDx = med(a); ringDy = med(b); ringEst = med(c);
            }
            if (po != null && 0.32 * w < po[1] && po[1] < 0.37 * w)
                panR = panR == null ? po[1] : 0.9 * panR + 0.1 * po[1];
            double pr = panR != null ? panR : 0.347 * w;
            double allowed = ringEst != null ? ringEst - pr - Math.abs(ringDy) - EDGE_MARGIN * w : SHAKE_AMP * w * 0.7;
            if ("red".equals(st) && now - spillT > 0.3) { spillT = now; log("점선 닿음"); }
            double hand = Math.max(0, allowed) * EDGE_USE / w;
            if (now - spillT < 0.4) hand *= 0.7;
            amp = Math.min(HAND_MAX, Math.max(SHAKE_MIN, hand));
            if (po != null) moveHist.add(new double[]{now, po[0]});
            while (!moveHist.isEmpty() && now - moveHist.get(0)[0] > 0.8) moveHist.remove(0);
            if (moveHist.size() >= 8 && now - repressT > 1.0 && now - moveHist.get(0)[0] > 0.6) {
                double lo = 1e9, hi = -1e9;
                for (double[] m : moveHist) { lo = Math.min(lo, m[1]); hi = Math.max(hi, m[1]); }
                if ((hi - lo) / w * 720 < 10) { repressT = now; t.repress(); log("접시가 안 움직임 → 다시 누름"); }
            }
            // 흔들기 중심 = 점선 원 중심 (가로)
            t.shake(cx + ringDx, cy, amp * w);
            kind = String.format("씻기 흙%.0f%% 손폭%.0f 점선%.0f", dirt * 100, amp * 720, (ringEst != null ? ringEst : 0) / w * 720);
            return;
        }
        if (phase == Phase.COLLECT) {
            double[] ring = crystalRing(px, w, h);
            if (ring != null && taps < 2 && now - tPhase > 0.3) { t.tap(ring[0], ring[1]); taps++; return; }
            if (now - tPhase > 0.12 && (ring == null || taps >= 2)) setPhase(Phase.CHOOSE, now);
            else if (now - tPhase > 0.6) setPhase(Phase.CHOOSE, now);
            return;
        }
        if (phase == Phase.CHOOSE) {
            List<Node> det = mapNodes(px, w, h);
            Node rg = null;
            for (Node n : det) if (n.current) { rg = n; break; }
            if (rg != null) {      // 흰 고리로 지금 칸 기록 바로잡기
                int nearI = -1;
                for (int i = 0; i < path.size(); i++) if (Math.hypot(rg.x - path.get(i)[0], rg.y - path.get(i)[1]) < 0.04 * w) nearI = i;
                if (nearI >= 0) { while (path.size() > nearI + 1) path.remove(path.size() - 1); }
                else if (!path.isEmpty() || rg.y > 0.6 * w) {
                    if (!path.isEmpty()) path.remove(path.size() - 1);
                    path.add(new double[]{rg.x, rg.y});
                }
            }
            List<Node> unv = new ArrayList<>();
            for (Node n : det) {
                if (n.visited) continue;
                boolean far = true;
                for (double[] p : path) if (Math.hypot(n.x - p[0], n.y - p[1]) <= 0.03 * w) far = false;
                if (far) unv.add(n);
            }
            if (path.isEmpty()) {
                if (unv.isEmpty()) { kind = "지도 칸 못 찾음"; return; }
                Node n = unv.get(0);
                for (Node q : unv) if (q.y > n.y) n = q;
                t.tap(n.x, n.y);
                pending = new double[]{n.x, n.y};
                log("첫 이동 → " + n);
                setPhase(Phase.WAIT, now);
                return;
            }
            List<Node> mem = new ArrayList<>();
            for (int i = 0; i < path.size(); i++) {
                Node q = new Node(path.get(i)[0], path.get(i)[1], 0.03 * w, true);
                q.depth = i;
                int[] mc = markerCounts(px, w, h, q.x, q.y);
                q.up = mc[0]; q.cross = mc[1];
                mem.add(q);
            }
            Node cur = mem.get(mem.size() - 1);
            cur.current = true;
            List<Node> nodes = new ArrayList<>(unv);
            nodes.addAll(mem);
            if (chooseT0 == null) chooseT0 = now;
            if (cur.up == 0 && cur.cross == 0 && now - chooseT0 < MARKER_WAIT) { kind = "결과 대기"; return; }
            Node n = choose(px, w, h, nodes, banned);
            if (n == null) {
                List<Node> goods = new ArrayList<>();
                for (Node q : mem) if (q.good()) goods.add(q);
                if (goods.isEmpty()) goods = mem;
                double bd = 1e18;
                for (Node q : unv) {
                    boolean ban = false;
                    for (double[] bb : banned) if (Math.hypot(q.x - bb[0], q.y - bb[1]) <= 0.03 * w) ban = true;
                    if (ban) continue;
                    for (Node m : goods) {
                        double d = Math.hypot(q.x - m.x, q.y - m.y);
                        if (d < bd) { bd = d; n = q; }
                    }
                }
            }
            if (n == null) { kind = "갈 곳 없음"; return; }
            t.tap(n.x, n.y);
            pending = new double[]{n.x, n.y};
            log("이동 → " + n + " (지금 " + cur + ")");
            setPhase(Phase.WAIT, now);
            return;
        }
        if (phase == Phase.WAIT) {
            if (dirt > 0.25) {                          // 새 흙 = 이동 성공
                if (pending != null) path.add(pending);
                tries = 0;
                chooseT0 = null;
                resetPan();
                setPhase(Phase.WASH, now);
            } else if (now - tPhase > 0.8 && !panEmpty(px, w, h)) {
                log("이동 안 됨, 접시 덜 끝남 → 다시 씻기");
                taps = 0;
                crystalN = 0;
                setPhase(Phase.WASH, now);
            } else if (now - tPhase > 1.5) {
                tries++;
                if (tries >= 3 && pending != null) { banned.add(pending); log("이동 안 됨 → 그 칸 제외"); tries = 0; }
                setPhase(Phase.CHOOSE, now);
            }
        }
    }

    private static double med(double[] v) {
        double[] s = v.clone();
        Arrays.sort(s);
        int n = s.length;
        return n % 2 == 1 ? s[n / 2] : (s[n / 2 - 1] + s[n / 2]) / 2;
    }

    private boolean panEmpty(int[] px, int w, int h) {
        double clear = clearness(px, w, h);
        double[] gb = goldBlob(px, w, h);
        return clear > 30 && (gb == null || gb[2] < 15);
    }

    /** 금 칸들을 '줄'끼리 묶음 (가까운 칸끼리 연결, 점선 틈도 이어지게 칸 2.5개 거리까지) */
    static List<List<double[]>> lines(List<double[]> pts, double link) {
        int n = pts.size();
        int[] lab = new int[n];
        Arrays.fill(lab, -1);
        List<List<double[]>> out = new ArrayList<>();
        int[] q = new int[n];
        for (int i = 0; i < n; i++) {
            if (lab[i] >= 0) continue;
            List<double[]> g = new ArrayList<>();
            int qh = 0, qt = 0;
            q[qt++] = i; lab[i] = out.size();
            while (qh < qt) {
                int p = q[qh++];
                g.add(pts.get(p));
                for (int j = 0; j < n; j++) {
                    if (lab[j] >= 0) continue;
                    if (Math.abs(pts.get(j)[0] - pts.get(p)[0]) <= link && Math.abs(pts.get(j)[1] - pts.get(p)[1]) <= link) {
                        lab[j] = out.size(); q[qt++] = j;
                    }
                }
            }
            out.add(g);
        }
        out.sort((x, y) -> y.size() - x.size());
        return out;
    }

    /** 한 줄을 한 붓으로: 한쪽 끝(아무 점에서 가장 먼 점)에서 출발해 가까운 점 순서로 */
    static List<double[]> strokeOf(List<double[]> g) {
        double[] p0 = g.get(0), far = p0;
        double bd = -1;
        for (double[] p : g) { double d = Math.hypot(p[0] - p0[0], p[1] - p0[1]); if (d > bd) { bd = d; far = p; } }
        return orderPath(g, far[0], far[1]);
    }

    static final int MAX_FINGERS = 10;

    private void under(int[] px, int w, int h, double now, Touch t) {
        if (now - sceneT < 0.4) return;
        List<double[]> pts = underPoints(px, w, h);
        if (pts.size() < 2) { kind = "지하: 금 없음"; return; }
        int c = Math.max(4, (int) (SCRUB_CELL * w));
        List<List<double[]>> gs = lines(pts, 2.5 * c);
        // 손가락은 최대 10개: 큰 줄 9개는 손가락 하나씩, 나머지 작은 줄들은 마지막 손가락이 이어서
        if (gs.size() > MAX_FINGERS) {
            List<double[]> rest = new ArrayList<>();
            for (int i = MAX_FINGERS - 1; i < gs.size(); i++) rest.addAll(gs.get(i));
            gs = new ArrayList<>(gs.subList(0, MAX_FINGERS - 1));
            gs.add(rest);
        }
        int k = gs.size();
        double[][] xs = new double[k][], ys = new double[k][];
        long[] ms = new long[k];
        for (int i = 0; i < k; i++) {
            List<double[]> p = strokeOf(gs.get(i));
            xs[i] = new double[p.size()]; ys[i] = new double[p.size()];
            double len = 0;
            for (int j = 0; j < p.size(); j++) {
                xs[i][j] = p.get(j)[0]; ys[i][j] = p.get(j)[1];
                if (j > 0) len += Math.hypot(xs[i][j] - xs[i][j - 1], ys[i][j] - ys[i][j - 1]);
            }
            ms[i] = Math.max(60, Math.round(len / (SCRUB_SPEED * w) * 1000));
        }
        t.drag(xs, ys, ms);
        kind = "지하 문지르기 " + pts.size() + "칸, 손가락 " + k + "개 동시";
    }
}
