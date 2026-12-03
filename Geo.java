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

    /** 반사각(도): K×위치 + B×입사각 + C, 최소 AMIN — 보정 전 (모델 그대로) */
    public static double angleRaw(double off, double sIn) {
        double tin = Math.toDegrees(Math.atan(sIn));
        double a = Cfg.K * Math.max(-1, Math.min(1, off)) + Cfg.B * tin + Cfg.C;
        return (a >= 0 ? 1 : -1) * Math.max(Math.abs(a), Cfg.AMIN);
    }

    /** 반사각(도) — 게임 중 실측으로 배운 보정을 더한 값 */
    public static double angle(double off, double sIn) {
        return CAL.apply(angleRaw(off, sIn));
    }

    public static final AngleCal CAL = new AngleCal();

    /** 실측 각도 보정 (PC 공 봇 AngleCal 과 같은 방식)
     *  판에 맞은 공이 실제로 나간 각도와 모델 각도의 차이를 |각도| 구간별로 평균내어 더함.
     *  구간당 최근 150개 위주, 처음엔 0 쪽으로 당김(N0=5, 빨리 배우게). */
    public static final class AngleCal {
        static final double[] C = {9.0, 11.0, 13.0, 15.5, 19.0, 24.0, 32.0};
        static final double N0 = 5;
        final double[] sum = new double[C.length], n = new double[C.length];
        final double[] corr = new double[C.length];
        public int added = 0;

        public synchronized double apply(double A) {
            double a = Math.abs(A);
            return (A >= 0 ? 1 : -1) * Math.max(a + interp(a), 1.0);
        }

        double interp(double a) {
            if (a <= C[0]) return corr[0];
            for (int i = 1; i < C.length; i++)
                if (a <= C[i]) { double f = (a - C[i - 1]) / (C[i] - C[i - 1]); return corr[i - 1] + f * (corr[i] - corr[i - 1]); }
            return corr[C.length - 1];
        }

        public synchronized void add(double aRaw, double aAct) {
            aRaw = Math.abs(aRaw); aAct = Math.abs(aAct);
            if (!(8 <= aRaw && aRaw <= 45) || Math.abs(aAct - aRaw) > 12) return;
            int bi = 0;
            for (int i = 1; i < C.length; i++) if (Math.abs(C[i] - aRaw) < Math.abs(C[bi] - aRaw)) bi = i;
            if (n[bi] > 150) { sum[bi] *= 150 / n[bi]; n[bi] = 150; }
            sum[bi] += aAct - aRaw; n[bi] += 1;
            for (int i = 0; i < C.length; i++) corr[i] = sum[i] / (N0 + n[i]);
            added++;
        }

        public synchronized String save() {
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < C.length; i++) s.append(sum[i]).append(' ').append(n[i]).append(' ');
            return s.toString().trim();
        }

        public synchronized void load(String s) {
            try {
                String[] p = s.trim().split("\\s+");
                for (int i = 0; i < C.length && 2 * i + 1 < p.length; i++) { sum[i] = Double.parseDouble(p[2 * i]); n[i] = Double.parseDouble(p[2 * i + 1]); }
                for (int i = 0; i < C.length; i++) corr[i] = sum[i] / (N0 + n[i]);
            } catch (RuntimeException ignored) {}
        }

        public synchronized String summary() {
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < 5; i++) s.append(String.format(java.util.Locale.US, "%.0f°%+.1f ", C[i], corr[i]));
            return s.toString().trim();
        }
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
