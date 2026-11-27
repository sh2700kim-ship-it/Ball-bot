package com.ballbot.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class Geo {
    private Geo() {}

    /** 벽 반사 접기 */
    public static double reflect(double x, double lo, double hi) {
        double span = hi - lo;
        if (span <= 0) return x;
        double m = (x - lo) % (2 * span);
        if (m < 0) m += 2 * span;
        return lo + (m <= span ? m : 2 * span - m);
    }

    /** 반사각(도): K×위치 + B×입사각 + C, 최소 AMIN */
    public static double angle(double off, double sIn) {
        double tin = Math.toDegrees(Math.atan(sIn));
        double a = Cfg.K * Math.max(-1, Math.min(1, off)) + Cfg.B * tin + Cfg.C;
        return (a >= 0 ? 1 : -1) * Math.max(Math.abs(a), Cfg.AMIN);
    }

    static double median(double[] v) {
        double[] s = v.clone();
        Arrays.sort(s);
        int n = s.length;
        return n % 2 == 1 ? s[n / 2] : (s[n / 2 - 1] + s[n / 2]) / 2;
    }

    /** numpy 기본(선형 보간) 백분위수 */
    static double percentile(double[] v, double p) {
        double[] s = v.clone();
        Arrays.sort(s);
        double r = p / 100.0 * (s.length - 1);
        int lo = (int) Math.floor(r), hi = (int) Math.ceil(r);
        return s[lo] + (s[hi] - s[lo]) * (r - lo);
    }

    /** 구멍 위치 안정화 (최근 2초 동안 자주 보인 구멍만, 중심=중앙값, 폭=75%) */
    public static final class HoleTracker {
        private final ArrayDeque<Object[]> obs = new ArrayDeque<>();   // {t, List<double[]>}
        private List<double[]> stable = new ArrayList<>();

        @SuppressWarnings("unchecked")
        public List<double[]> update(double now, Vision.Wall wall) {
            if (wall != null && !wall.holes.isEmpty()) obs.addLast(new Object[]{now, wall.holes});
            while (!obs.isEmpty() && now - (double) obs.peekFirst()[0] > 2.0) obs.removeFirst();
            int n = obs.size();
            if (n == 0) return stable;
            List<double[]> pts = new ArrayList<>();
            for (Object[] o : obs)
                for (double[] hb : (List<double[]>) o[1]) pts.add(new double[]{(hb[0] + hb[1]) / 2, hb[1] - hb[0]});
            pts.sort((p, q) -> p[0] != q[0] ? Double.compare(p[0], q[0]) : Double.compare(p[1], q[1]));
            List<List<double[]>> cl = new ArrayList<>();
            for (double[] p : pts) {
                if (!cl.isEmpty()) {
                    List<double[]> last = cl.get(cl.size() - 1);
                    if (p[0] - last.get(last.size() - 1)[0] <= 4) { last.add(p); continue; }
                }
                List<double[]> nl = new ArrayList<>();
                nl.add(p);
                cl.add(nl);
            }
            List<double[]> out = new ArrayList<>();
            for (List<double[]> c : cl) {
                if (c.size() >= Math.max(3, 0.4 * n)) {
                    double[] cs = new double[c.size()], ws = new double[c.size()];
                    for (int i = 0; i < c.size(); i++) { cs[i] = c.get(i)[0]; ws[i] = c.get(i)[1]; }
                    double cc = median(cs), wd = percentile(ws, 75);
                    out.add(new double[]{cc - wd / 2, cc + wd / 2});
                }
            }
            if (!out.isEmpty()) stable = out;
            return stable;
        }
    }
}
