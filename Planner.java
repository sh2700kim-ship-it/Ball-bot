package com.ballbot.core;

import java.util.ArrayList;
import java.util.List;

/** 공 하나에 집중하는 조준 계획 (PC 봇 Planner 와 동일)
 *  - 직접: 이번 반사로 바로 구멍에
 *  - 세팅: 벽에 튕겨 다시 내려올 때 '다음에 바로 넣을 수 있는 자리'에 떨어지게
 *  - 받기: 둘 다 안 되면 떨어뜨리지 않기만
 *  - 공이 닿기 직전에는 판을 고정(HOLD) */
public final class Planner {
    public static final class Result {
        public final Double target;   // null = 명령 없음
        public final boolean hold;
        public final String kind;
        Result(Double target, boolean hold, String kind) { this.target = target; this.hold = hold; this.kind = kind; }
    }

    private Integer tid = null;
    private Double target = null;
    private String kind = "";
    private double lastSeen = 0;

    private static final int N = 61;

    public Result plan(List<Tracker.Pred> preds, double now, double curX, double half, double wl, double wr,
                       List<double[]> holes, double paddleY, double wallY, double w, double spd) {
        double lat = Cfg.latency, lock = Cfg.LOCK_TIME;
        double lim = Math.min(half, (wr - wl) / 2);
        Double hc = null;
        for (double[] h : holes) {
            double c = (h[0] + h[1]) / 2;
            if (hc == null || Math.abs(c - curX) < Math.abs(hc - curX)) hc = c;
        }
        double D = Math.max(paddleY - wallY, 1.0);
        double[] hcs = new double[holes.size()];
        for (int i = 0; i < hcs.length; i++) hcs[i] = (holes.get(i)[0] + holes.get(i)[1]) / 2;

        // 공이 여러 개 거의 같이 떨어질 때(멀티볼): 겨냥보다 '최대한 많이 받기'
        //  다음 0.5초 안에 떨어지는 공이 2개 이상이면, 판 폭 안에 가장 많이(빨리 떨어지는 공일수록 중요하게) 들어오는 자리로
        {
            double tmin = Double.MAX_VALUE;
            for (Tracker.Pred p : preds) if (p.t >= lat) tmin = Math.min(tmin, p.t);
            int soon = 0;
            for (Tracker.Pred p : preds) if (p.t >= lat && p.t <= tmin + 0.5) soon++;
            if (soon >= 2) {
                double bestC = curX, bestW = -1;
                int bestN = 0;
                double cover = half * 0.85;
                Double prevT = "여러공".equals(kind) ? target : null;
                for (Tracker.Pred c : preds) {
                    if (c.t < lat) continue;
                    // 후보 자리: 공 하나 위치, 또는 두 공 사이 가운데
                    for (Tracker.Pred c2 : preds) {
                        if (c2.t < lat) continue;
                        double cx = (c.tid == c2.tid) ? c.x : (c.x + c2.x) / 2;
                        if (Math.abs(c.x - c2.x) > 2 * cover) continue;
                        cx = clip(cx, wl, wr, lim);
                        double wsum = 0;
                        int ncov = 0;
                        for (Tracker.Pred p : preds) {
                            if (p.t < lat || p.t > tmin + 1.0) continue;
                            if (Math.abs(p.x - cx) > cover) continue;
                            if (Math.abs(cx - curX) > spd * (p.t - lat) * 0.9 + half * 0.3) continue;   // 그 공이 올 때까지 못 가면 제외
                            wsum += 1.0 / (0.25 + p.t);
                            ncov++;
                        }
                        wsum -= 0.0005 * Math.abs(cx - curX);
                        if (prevT != null && Math.abs(cx - prevT) < half * 0.5) wsum += 0.6;   // 정한 자리를 자주 바꾸지 않게 (판이 왔다갔다 하며 둘 다 놓치는 것 방지)
                        if (wsum > bestW) { bestW = wsum; bestC = cx; bestN = ncov; }
                    }
                }
                // 한 자리에서 2개 이상 받을 수 있을 때만 '여러공' (서로 멀리 떨어진 공 2개면 원래 방식: 먼저 오는 공 하나)
                //  (이미 '여러공'으로 정한 자리 근처면 1개만 남아도 그대로 유지 → 방식이 오락가락하지 않게)
                boolean keep = prevT != null && bestN >= 1 && Math.abs(bestC - prevT) < half * 0.85;
                if (bestW > 0 && (bestN >= 2 || keep)) {
                    tid = null;
                    target = bestC;
                    kind = "여러공";
                    lastSeen = now;
                    return new Result(target, false, kind);
                }
            }
        }
        for (Tracker.Pred p : preds)
            if (tid != null && p.tid == tid && p.t < lock) {
                lastSeen = now;
                return new Result(null, true, kind);
            }

        List<Object[]> cands = new ArrayList<>();   // {score, -t, tid, c, kind}
        for (Tracker.Pred p : preds) {
            if (p.t < lat) continue;
            Object[] r = planBall(p.t, p.x, p.sIn, curX, half, wl, wr, lim, hcs, D, spd, lat);
            if (r != null)
                cands.add(new Object[]{(double) r[1] + (tid != null && p.tid == tid ? 0.3 : 0), -p.t, p.tid, r[0], r[2]});
        }
        if (!cands.isEmpty()) {
            List<Object[]> pool = cands;
            if (cands.size() > 1) {
                // 공을 잃지 않는 게 우선: 가장 먼저 떨어지는 공 (0.15초 이내 차이면 확률 높은 쪽)
                double tmin = Double.MAX_VALUE;
                for (Object[] c : cands) tmin = Math.min(tmin, -(double) c[1]);
                pool = new ArrayList<>();
                for (Object[] c : cands) if (-(double) c[1] <= tmin + 0.15) pool.add(c);
            }
            Object[] best = null;
            for (Object[] c : pool) if (best == null || cmp(c, best) > 0) best = c;
            tid = (Integer) best[2];
            target = (Double) best[3];
            kind = (String) best[4];
            lastSeen = now;
            return new Result(target, false, kind);
        }
        if (target != null && now - lastSeen < Cfg.HOLD_AFTER_LOST) return new Result(target, false, kind);
        tid = null;
        if (hc != null) {
            target = clip(hc, wl, wr, lim);
            kind = "대기";
            return new Result(target, false, kind);
        }
        return new Result(null, false, "");
    }

    private static int cmp(Object[] a, Object[] b) {
        int c = Double.compare((double) a[0], (double) b[0]);
        if (c != 0) return c;
        c = Double.compare((double) a[1], (double) b[1]);
        if (c != 0) return c;
        return Integer.compare((Integer) a[2], (Integer) b[2]);
    }

    private static double clip(double c, double wl, double wr, double lim) {
        return Math.max(wl + lim, Math.min(wr - lim, c));
    }

    /** {판 위치, 성공확률, 종류} 또는 null */
    private static Object[] planBall(double t, double x, double sIn, double curX, double half, double wl, double wr,
                                     double lim, double[] hcs, double D, double spd, double lat) {
        if (hcs.length == 0) return new Object[]{clip(x, wl, wr, lim), 0.1, "받기"};
        double budget = spd * Math.max(t - lat, 0) * 0.85;
        double[] offs = new double[N], C = new double[N];
        boolean[] ok = new boolean[N];
        boolean any = false;
        for (int i = 0; i < N; i++) {
            offs[i] = -Cfg.AIM_MAX_OFF + 2 * Cfg.AIM_MAX_OFF * i / (N - 1);
            C[i] = x - offs[i] * half;
            ok[i] = Math.abs(clip(C[i], wl, wr, lim) - C[i]) <= 1 && Math.abs(C[i] - curX) <= budget;
            any |= ok[i];
        }
        if (!any) {
            if (Math.abs(x - curX) <= budget + half * 0.6) {
                double c = Math.abs(x - curX) <= budget ? x : curX + Math.signum(x - curX) * budget;
                return new Object[]{clip(c, wl, wr, lim), 0.05, "받기"};
            }
            return null;
        }
        double timeF = Math.min(1.0, (t - lat) / 0.25);
        double lo = D * Math.tan(Math.toRadians(Cfg.AMIN + 0.5)), hi = D * Math.tan(Math.toRadians(Cfg.ENTRY_MAX_DEG - 0.5));
        double bestScore = -Double.MAX_VALUE, bestP = 0;
        int bi = 0;
        String bk = "세팅";
        for (int i = 0; i < N; i++) {
            double A = Geo.angle(offs[i], sIn), tanA = Math.tan(Math.toRadians(A));
            double p = 0;
            String k = "세팅";
            for (double hc : hcs) {
                double Lw = x + D * tanA;
                double pd = Math.abs(A) <= Cfg.ENTRY_MAX_DEG ? 0.9 * Math.exp(-Math.pow((Lw - hc) / 3.0, 2)) : 0;
                double L2 = Geo.reflect(x + 2 * D * tanA, wl, wr);
                double dd = Math.abs(L2 - hc);
                double gap = dd < lo ? lo - dd : (dd > hi ? dd - hi : 0);
                double ps = 0.4 * Math.exp(-Math.pow(gap / 5.0, 2));
                if (pd > p && pd >= ps) k = "직접";
                else if (ps > p) k = "세팅";
                p = Math.max(p, Math.max(pd, ps));
            }
            p = ok[i] ? p * timeF : -1;
            double score = p - 0.02 * Math.abs(offs[i]);
            if (score > bestScore) { bestScore = score; bi = i; bestP = p; bk = k; }
        }
        if (bestP <= 0.01) return new Object[]{clip(x, wl, wr, lim), 0.05, "받기"};
        return new Object[]{C[bi], bestP, bk};
    }
}
