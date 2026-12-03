package com.ballbot.core;

import java.util.ArrayList;
import java.util.List;

/** 화면 인식 (PC 봇과 같은 규칙: 공 = 흰/주황 원, 판 = 밝은 윗변+몸통, 벽 = 구조물 맨 아래 줄과 구멍) */
public final class Vision {
    private Vision() {}

    /** 한 픽셀의 OpenCV 방식 HSV (H 0~180, S/V 0~255) */
    static int v(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return Math.max(r, Math.max(g, b));
    }

    static int s(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        int mx = Math.max(r, Math.max(g, b)), mn = Math.min(r, Math.min(g, b));
        return mx == 0 ? 0 : (int) Math.round(255.0 * (mx - mn) / mx);
    }

    static int hue(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        int mx = Math.max(r, Math.max(g, b)), mn = Math.min(r, Math.min(g, b));
        int d = mx - mn;
        if (d == 0) return 0;
        double hh;
        if (mx == r) hh = 60.0 * (g - b) / d;
        else if (mx == g) hh = 120.0 + 60.0 * (b - r) / d;
        else hh = 240.0 + 60.0 * (r - g) / d;
        if (hh < 0) hh += 360;
        return (int) Math.round(hh / 2);
    }

    static boolean white(int c) { return v(c) >= 225 && s(c) <= 45; }

    static boolean orange(int c) {
        int vv = v(c);
        if (vv < 230) return false;
        int ss = s(c);
        if (ss < 60 || ss > 150) return false;
        int hh = hue(c);
        return hh >= 10 && hh <= 35;
    }

    /** 공 목록: {x, y, r} — 같은 결과를 내면서 빠르게 (폰이 느려져도 프레임 유지) */
    public static List<double[]> balls(int[] px, int w, int h) {
        int y0 = (int) (h * Cfg.DETECT_TOP), y1 = (int) (h * Cfg.DETECT_BOTTOM);
        int bh = y1 - y0;
        double rmin = Cfg.BALL_R_MIN * w, rmax = Cfg.BALL_R_MAX * w;
        int k = w < 700 ? 2 : 3;
        int n = bh * w;
        if (mW == null || mW.length < n) { mW = new boolean[n]; mO = new boolean[n]; tmpE = new boolean[n]; tmpD = new boolean[n]; }
        boolean anyW = false, anyO = false;
        for (int y = 0; y < bh; y++) {
            int o = (y + y0) * w, q = y * w;
            for (int x = 0; x < w; x++) {
                int c = px[o + x];
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                int mx = r > g ? (r > b ? r : b) : (g > b ? g : b);
                boolean wv = false, ov = false;
                if (mx >= 225) {
                    int mn = r < g ? (r < b ? r : b) : (g < b ? g : b);
                    int ss = (int) Math.round(255.0 * (mx - mn) / mx);
                    if (ss <= 45) wv = true;
                    else if (mx >= 230 && ss >= 60 && ss <= 150) { int hh = hue(c); ov = hh >= 10 && hh <= 35; }
                }
                mW[q + x] = wv; mO[q + x] = ov;
                anyW |= wv; anyO |= ov;
            }
        }
        List<double[]> out = new ArrayList<>();
        if (anyW) components(openFast(mW, w, bh, k), w, bh, y0, rmin, rmax, out);
        if (anyO) components(openFast(mO, w, bh, k), w, bh, y0, rmin, rmax, out);
        return out;
    }

    private static boolean[] mW, mO, tmpE, tmpD;

    /** open() 과 같은 결과 (k=2 일 때 빠른 길) */
    static boolean[] openFast(boolean[] m, int w, int h, int k) {
        if (k != 2) {
            boolean[] mm = new boolean[w * h];
            System.arraycopy(m, 0, mm, 0, w * h);
            return open(mm, w, h, k);
        }
        // k=2, 앵커 1: 침식 e(y,x) = m 의 (y-1..y, x-1..x) 중 화면 안 칸이 모두 참
        boolean[] e = tmpE, d = tmpD;
        for (int y = 0; y < h; y++) {
            int q = y * w, p = (y - 1) * w;
            for (int x = 0; x < w; x++) {
                boolean v = m[q + x];
                if (v && x > 0) v = m[q + x - 1];
                if (v && y > 0) { v = m[p + x]; if (v && x > 0) v = m[p + x - 1]; }
                e[q + x] = v;
            }
        }
        // 팽창 d(y,x) = e 의 (y-1..y, x-1..x) 중 하나라도 참 (open() 과 같은 앵커)
        for (int y = 0; y < h; y++) {
            int q = y * w, p = (y - 1) * w;
            for (int x = 0; x < w; x++) {
                boolean v = e[q + x] || (x > 0 && e[q + x - 1]);
                if (!v && y > 0) v = e[p + x] || (x > 0 && e[p + x - 1]);
                d[q + x] = v;
            }
        }
        return d;      // 다음 openFast 호출 전에 바로 쓰고 버림 (매 프레임 큰 배열 새로 만들지 않게)
    }

    /** 모폴로지 열기 (k×k 침식 후 팽창, OpenCV 기본 앵커 = 커널 중심) */
    static boolean[] open(boolean[] m, int w, int h, int k) {
        int a = k / 2;  // 앵커
        boolean[] e = new boolean[m.length];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                boolean ok = true;
                for (int dy = 0; dy < k && ok; dy++)
                    for (int dx = 0; dx < k; dx++) {
                        int yy = y + dy - a, xx = x + dx - a;
                        if (yy < 0 || yy >= h || xx < 0 || xx >= w) continue;  // 경계 밖은 무시(OpenCV 기본)
                        if (!m[yy * w + xx]) { ok = false; break; }
                    }
                e[y * w + x] = ok;
            }
        boolean[] d = new boolean[m.length];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                if (!e[y * w + x]) continue;
                for (int dy = 0; dy < k; dy++)
                    for (int dx = 0; dx < k; dx++) {
                        int yy = y - dy + a, xx = x - dx + a;
                        if (yy >= 0 && yy < h && xx >= 0 && xx < w) d[yy * w + xx] = true;
                    }
            }
        return d;
    }

    private static boolean[] cSeen;
    private static int[] cQ;

    static void components(boolean[] mk, int w, int h, int y0, double rmin, double rmax, List<double[]> out) {
        int len = w * h;
        if (cSeen == null || cSeen.length < len) { cSeen = new boolean[len]; cQ = new int[len]; }
        boolean[] seen = cSeen;
        int[] q = cQ;
        java.util.Arrays.fill(seen, 0, len, false);
        for (int i = 0; i < len; i++) {
            if (!mk[i] || seen[i]) continue;
            int qh = 0, qt = 0;
            q[qt++] = i; seen[i] = true;
            double sx = 0, sy = 0;
            while (qh < qt) {
                int p = q[qh++];
                int x = p % w, y = p / w;
                sx += x; sy += y;
                for (int dy = -1; dy <= 1; dy++)
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx, yy = y + dy;
                        if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue;
                        int pp = yy * w + xx;
                        if (mk[pp] && !seen[pp]) { seen[pp] = true; q[qt++] = pp; }
                    }
            }
            int n = qt;
            if (n > 2000) continue;                       // 큰 흰 영역(글자 상자 등)
            double cx = sx / n, cy = sy / n, r2 = 0;
            for (int j = 0; j < n; j++) {
                int p = q[j];
                double ddx = p % w - cx, ddy = p / w - cy;
                r2 = Math.max(r2, ddx * ddx + ddy * ddy);
            }
            double r = Math.max(Math.sqrt(r2), 0.5);
            if (r < rmin || r > rmax) continue;
            // 원형만 (글자/아이콘 제외): 픽셀 수 / 외접원 넓이
            if (n / (Math.PI * (r + 0.5) * (r + 0.5)) < 0.7) continue;
            double by = cy + y0;
            boolean dup = false;
            for (double[] o : out)
                if (Math.hypot(cx - o[0], by - o[1]) <= r) { dup = true; break; }
            if (!dup) out.add(new double[]{cx, by, r});
        }
    }

    /** 구조물 아래 벽: {벽 아래 y, 구멍들...} → Wall */
    public static final class Wall {
        public final double y;
        public final List<double[]> holes;
        Wall(double y, List<double[]> holes) { this.y = y; this.holes = holes; }
    }

    public static Wall wall(int[] px, int w, int h) {
        int ya = (int) (h * 0.55), yb = (int) (h * 0.74);
        int last = -1;
        for (int y = ya; y < yb; y++) {
            int cnt = 0, o = y * w;
            for (int x = 0; x < w; x++) if (v(px[o + x]) > 45) cnt++;
            if (cnt > 0.5 * w) last = y - ya;
        }
        if (last < 0) return null;
        double wy = ya + last;
        boolean[] row = new boolean[w];
        for (int y = Math.max(0, last - 5); y < last - 2; y++) {
            int o = (y + ya) * w;
            for (int x = 0; x < w; x++) if (v(px[o + x]) > 45) row[x] = true;
        }
        List<double[]> holes = new ArrayList<>();
        int x = 0;
        while (x < w) {
            if (row[x]) { x++; continue; }
            int s = x;
            while (x < w && !row[x]) x++;
            if (x - s > 0.02 * w) holes.add(new double[]{s, x - 1});
        }
        return new Wall(wy, holes);
    }
}
