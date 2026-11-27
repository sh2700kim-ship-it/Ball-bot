package com.ballbot.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 공 추적 + 판 높이 도달 예측 (공은 등속 직선 운동 → 직선 맞춤) */
public final class Tracker {
    public static final class Pred {
        public final double t, x, sIn;
        public final int tid;
        Pred(double t, double x, double sIn, int tid) { this.t = t; this.x = x; this.sIn = sIn; this.tid = tid; }
    }

    public final Map<Integer, ArrayDeque<double[]>> tracks = new LinkedHashMap<>();   // id -> (t, x, y)
    private int nextId = 0;
    private final double maxDist;

    public Tracker(double maxDist) { this.maxDist = maxDist; }

    public void update(double t, List<double[]> balls) {
        Map<Integer, ArrayDeque<double[]>> nw = new LinkedHashMap<>();
        Set<Integer> used = new HashSet<>();
        for (Map.Entry<Integer, ArrayDeque<double[]>> e : tracks.entrySet()) {
            ArrayDeque<double[]> hist = e.getValue();
            double[] p = extrap(hist, t);
            int best = -1;
            double bd = maxDist;
            for (int i = 0; i < balls.size(); i++) {
                if (used.contains(i)) continue;
                double[] b = balls.get(i);
                double d = Math.hypot(b[0] - p[0], b[1] - p[1]);
                if (d < bd) { best = i; bd = d; }
            }
            if (best >= 0) {
                used.add(best);
                hist.addLast(new double[]{t, balls.get(best)[0], balls.get(best)[1]});
                if (hist.size() > 8) hist.removeFirst();
                nw.put(e.getKey(), hist);
            }
        }
        for (int i = 0; i < balls.size(); i++) {
            if (used.contains(i)) continue;
            ArrayDeque<double[]> d = new ArrayDeque<>();
            d.addLast(new double[]{t, balls.get(i)[0], balls.get(i)[1]});
            nw.put(nextId++, d);
        }
        tracks.clear();
        tracks.putAll(nw);
    }

    private static double[] extrap(ArrayDeque<double[]> hist, double t) {
        double[] l = hist.peekLast();
        if (hist.size() < 2) return new double[]{l[1], l[2]};
        double[] p0 = null;
        int i = 0;
        for (double[] q : hist) { if (i == hist.size() - 2) { p0 = q; break; } i++; }
        double dt = Math.max(l[0] - p0[0], 1e-3), k = (t - l[0]) / dt;
        return new double[]{l[1] + (l[1] - p0[1]) * k, l[2] + (l[2] - p0[2]) * k};
    }

    /** 직선 맞춤: 반환 {기울기, 절편} */
    private static double[] fit(double[] x, double[] y) {
        int n = x.length;
        double mx = 0, my = 0;
        for (int i = 0; i < n; i++) { mx += x[i]; my += y[i]; }
        mx /= n; my /= n;
        double sxx = 0, sxy = 0;
        for (int i = 0; i < n; i++) { sxx += (x[i] - mx) * (x[i] - mx); sxy += (x[i] - mx) * (y[i] - my); }
        double a = sxx > 1e-12 ? sxy / sxx : 0;
        return new double[]{a, my - a * mx};
    }

    public List<Pred> predictions(double now, double paddleY, double wl, double wr) {
        List<Pred> out = new ArrayList<>();
        for (Map.Entry<Integer, ArrayDeque<double[]>> e : tracks.entrySet()) {
            ArrayDeque<double[]> hist = e.getValue();
            if (hist.size() < 2) continue;
            int n = hist.size(), i = 0;
            double[] ts = new double[n], xs = new double[n], ys = new double[n];
            for (double[] q : hist) { ts[i] = q[0] - now; xs[i] = q[1]; ys[i] = q[2]; i++; }
            if (ys[n - 1] >= paddleY) continue;
            double[] fy = fit(ts, ys), fx = fit(ts, xs);
            double b = fy[0], c = fy[1], vx = fx[0], x0 = fx[1];
            if (b <= 0) continue;
            double tt = (paddleY - c) / b;
            if (tt > Cfg.REACT_TIME) continue;
            double sIn = b > 1e-6 ? vx / b : 0.0;
            double xh = x0 + vx * tt;
            if (!(wl <= xh && xh <= wr)) sIn = -sIn;
            out.add(new Pred(tt, Geo.reflect(xh, wl, wr), sIn, e.getKey()));
        }
        return out;
    }
}
