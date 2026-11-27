package com.ballbot.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 바닥판 위치/크기 (PC 봇과 같은 규칙)
 *  판 윗변(밝은 줄, V≥90)과 그 아래 몸통(V≥50)이 같은 열에 모두 있는 구간 = 판
 *  여러 후보면 가장 넓은 것 중 직전 위치에 가까운 것, 화면 끝에 잘리면 원래 폭으로 보정 */
public final class PaddleDetector {
    private Double prev = null;
    private final ArrayDeque<Double> widths = new ArrayDeque<>();

    /** {중심 x, 반폭, 윗변 y} 또는 null */
    public double[] detect(int[] px, int w, int h) {
        int y0 = (int) (h * (Cfg.PADDLE_Y - 0.03)), y1 = (int) (h * (Cfg.PADDLE_Y + 0.03));
        int rows = y1 - y0;
        boolean[][] v = new boolean[rows][w], body = new boolean[rows][w];
        int[] cnt = new int[rows];
        for (int r = 0; r < rows; r++) {
            int o = (r + y0) * w;
            for (int x = 0; x < w; x++) {
                int vv = Vision.v(px[o + x]);
                v[r][x] = vv >= 90;
                body[r][x] = vv >= 50;
                if (v[r][x]) cnt[r]++;
            }
        }
        double minlen = w * 0.06, tol = Math.max(3, w * 0.008);
        List<int[]> cands = new ArrayList<>();
        for (int r1 = 0; r1 < rows; r1++) {
            if (cnt[r1] < minlen) continue;
            int r2a = (int) (r1 + h * 0.010), r2b = Math.min((int) (r1 + h * 0.025) + 1, rows);
            for (int r2 = r2a; r2 < r2b; r2++) {
                int[] both = new int[w];
                int nb = 0;
                for (int x = 0; x < w; x++) if (v[r1][x] && body[r2][x]) both[nb++] = x;
                if (nb < minlen) continue;
                int s = 0;
                for (int i = 1; i <= nb; i++) {
                    if (i == nb || both[i] - both[i - 1] > 4) {
                        if (both[i - 1] - both[s] >= minlen) cands.add(new int[]{both[s], both[i - 1], y0 + r1});
                        s = i;
                    }
                }
            }
        }
        if (cands.isEmpty()) return null;
        int wmax = 0;
        for (int[] c : cands) wmax = Math.max(wmax, c[1] - c[0]);
        List<int[]> wide = new ArrayList<>();
        for (int[] c : cands) if (c[1] - c[0] >= wmax * 0.85) wide.add(c);
        int[] best = wide.get(0);
        for (int[] c : wide) {
            if (prev != null) {
                if (Math.abs((c[0] + c[1]) / 2.0 - prev) < Math.abs((best[0] + best[1]) / 2.0 - prev)) best = c;
            } else if (c[1] - c[0] > best[1] - best[0]) best = c;
        }
        double a = best[0], b = best[1];
        int top = Integer.MAX_VALUE;
        for (int[] c : cands) if (Math.abs(c[0] - a) <= tol && Math.abs(c[1] - b) <= tol) top = Math.min(top, c[2]);
        double width = b - a;
        boolean cl = a <= 1, cr = b >= w - 2;
        if (!(cl || cr)) {
            widths.addLast(width);
            if (widths.size() > 30) widths.removeFirst();
        }
        double full = width;
        if (!widths.isEmpty()) {
            double[] ws = widths.stream().mapToDouble(Double::doubleValue).toArray();
            Arrays.sort(ws);
            int n = ws.length;
            full = n % 2 == 1 ? ws[n / 2] : (ws[n / 2 - 1] + ws[n / 2]) / 2;
        }
        if (cl && !cr && width < full) a = b - full;
        else if (cr && !cl && width < full) b = a + full;
        double cx = (a + b) / 2;
        prev = cx;
        return new double[]{cx, (b - a) / 2, top};
    }
}
