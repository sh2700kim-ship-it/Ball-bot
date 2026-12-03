package com.ballbot.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** 한 프레임마다 호출: 화면을 보고 터치(누르기/이동/떼기)를 결정 (PC 봇 메인 루프와 같은 순서) */
public final class Bot {
    /** 터치 출력 (좌표 = 처리용 화면 px) */
    public interface Touch {
        boolean isDown();
        void down(double x, double y);
        void moveTo(double x, double y);
        void up();
    }

    private final PaddleDetector paddle = new PaddleDetector();
    private final Geo.HoleTracker holeTr = new Geo.HoleTracker();
    private final Planner planner = new Planner();
    private Tracker tracker = null;
    private Vision.Wall wall = null;
    private double curX = -1, half = -1;
    private double lastBallT = -1;
    private boolean idle = false, launched = false;
    private double lastTap = -10;
    private final ArrayDeque<double[]> restHist = new ArrayDeque<>();

    public String kind = "";
    public int nBalls = 0, nHoles = 0;
    public boolean paddleSeen = false;
    public int launches = 0;
    // 기록용 (BotService 가 매 프레임 파일에 씀)
    public String dbg = "";
    // 각도 학습: 판에 맞은 공의 (맞은 시각, x, y, 모델 각도, 트랙 id) — 올라가는 모습을 보고 실제 각도를 잼
    private final List<double[]> bounces = new ArrayList<>();
    public int calAdded = 0;

    public boolean isIdle() { return idle; }

    public void step(int[] px, int w, int h, double now, Touch touch) {
        if (tracker == null) {
            tracker = new Tracker(w * 0.12);
            curX = w / 2.0;
            half = w * Cfg.PADDLE_HALF;
            lastBallT = now;
        }
        double wl = 0, wr = w;
        List<double[]> balls = Vision.balls(px, w, h);
        nBalls = balls.size();

        // 게임 끝/메뉴: 공이 안 보이면 손 떼고 대기
        if (!balls.isEmpty()) {
            lastBallT = now;
            idle = false;
        } else if (now - lastBallT > 0.8) {
            if (!idle) {
                idle = true;
                launched = false;
                touch.up();
            }
            kind = "대기(공 없음)";
            return;
        }

        double[] pad = paddle.detect(px, w, h);
        paddleSeen = pad != null;
        double paddleY;
        if (pad != null) { curX = pad[0]; half = pad[1]; paddleY = pad[2]; }
        else paddleY = h * Cfg.PADDLE_Y;

        Vision.Wall wd = Vision.wall(px, w, h);
        if (wd != null && (!wd.holes.isEmpty() || wall == null)) wall = wd;
        List<double[]> st = holeTr.update(now, wd);
        if (wall != null && !st.isEmpty()) wall = new Vision.Wall(wall.y, st);
        double wallY = wall != null ? wall.y : h * 0.66;
        List<double[]> holes = wall != null ? wall.holes : new ArrayList<>();
        nHoles = holes.size();
        double ctrlY = h * Cfg.CONTROL_Y;

        tracker.update(now, balls);
        learnAngles(now, paddleY, wallY, h);
        List<Tracker.Pred> preds = tracker.predictions(now, paddleY, wl, wr);
        List<Tracker.Pred> predsB = new ArrayList<>();      // 구조물 안(벽 위) 공은 제외
        for (Tracker.Pred p : preds) {
            ArrayDeque<double[]> hist = tracker.tracks.get(p.tid);
            if (hist != null && hist.peekLast()[2] > wallY + h * 0.006) predsB.add(p);
        }
        // 공 중심은 벽 검출선보다 약 1.1% 아래에서 튕김 (녹화 실측)
        Planner.Result res = planner.plan(predsB, now, curX, half, wl, wr, holes, paddleY, wallY + 0.011 * h, w,
                Cfg.PADDLE_SPEED * w);
        kind = res.kind;
        Double target = res.hold ? null : res.target;
        {
            StringBuilder sb = new StringBuilder();
            sb.append(String.format(java.util.Locale.US, "%.1f,%.1f,%s,%.1f,%d,%d,", curX, paddleY, pad != null ? "1" : "0", wallY, holes.size(), predsB.size()));
            for (double[] hb : holes) sb.append(String.format(java.util.Locale.US, "%.0f-%.0f ", hb[0], hb[1]));
            sb.append(',');
            for (Tracker.Pred p : predsB) sb.append(String.format(java.util.Locale.US, "%d:%.2f:%.0f ", p.tid, p.t, p.x));
            sb.append(',');
            int nb = 0;
            for (double[] b : balls) if (b[1] > wallY && nb++ < 8) sb.append(String.format(java.util.Locale.US, "%.0f:%.0f ", b[0], b[1]));
            sb.append(',').append(res.hold ? "HOLD" : (res.target != null ? String.format(java.util.Locale.US, "%.1f", res.target) : ""));
            dbg = sb.toString();
        }

        // 발사: 바를 누르는 순간 판이 그 x 로 점프하며 발사 → 처음부터 구멍 정렬 위치를 누름
        if (pad != null)
            for (double[] b : balls) if (b[1] < pad[2] - 0.06 * h) { launched = true; break; }
        double[] rb = restingBall(balls, pad, h);
        if (rb != null) {
            restHist.addLast(new double[]{now, rb[0], rb[1]});
            while (!restHist.isEmpty() && now - restHist.peekFirst()[0] > 0.35) restHist.removeFirst();
        } else restHist.clear();
        boolean still = false;
        if (rb != null && restHist.size() >= 3 && now - restHist.peekFirst()[0] >= 0.25) {
            still = true;
            for (double[] q : restHist)
                if (Math.abs(q[1] - rb[0]) >= 2.5 || Math.abs(q[2] - rb[1]) >= 2.5) { still = false; break; }
        }
        boolean canLaunch = !launched || balls.size() == 1;
        if (still && canLaunch && !holes.isEmpty() && predsB.isEmpty()) {
            double hc = 0, bd = Double.MAX_VALUE;
            for (double[] hb : holes) {
                double c = (hb[0] + hb[1]) / 2;
                if (Math.abs(c - curX) < bd) { bd = Math.abs(c - curX); hc = c; }
            }
            double lim = Math.min(half, (wr - wl) / 2);
            double tx = Math.max(wl + lim, Math.min(wr - lim, hc - (rb[0] - curX)));
            if (now - lastTap > 0.8) {
                if (touch.isDown()) touch.up();
                touch.down(tx + Cfg.BAR_OFFSET * w / 430.0, ctrlY);
                lastTap = now;
                launched = true;
                launches++;
            }
            target = null;
        }

        // 새로 누르기는 발사를 일으킬 수 있음 → 판이 안 보이거나 공이 판 위에 있으면 누르지 않음
        if (!touch.isDown() && target != null) {
            boolean near = false;
            if (pad != null)
                for (double[] b : balls)
                    if (Math.abs(b[0] - curX) <= half && pad[2] - 0.035 * h <= b[1] && b[1] <= pad[2] + 0.01 * h) { near = true; break; }
            if (pad == null || near || !launched) target = null;
        }

        if (target != null && Math.abs(target - curX) > w * 0.005) {
            if (!touch.isDown()) touch.down(curX, ctrlY);
            touch.moveTo(target, ctrlY);
            if (pad == null) curX = target;
        }
    }

    /** 판에 맞고 올라가는 공의 실제 각도를 재서 Geo.CAL 에 더함 */
    private void learnAngles(double now, double paddleY, double wallY, int h) {
        // 1) 새로 튄 공 찾기: 내려오다(3점 이상) 판 높이 근처에서 올라가기 시작한 트랙
        for (java.util.Map.Entry<Integer, ArrayDeque<double[]>> e : tracker.tracks.entrySet()) {
            ArrayDeque<double[]> hs = e.getValue();
            if (hs.size() < 5) continue;
            double[][] q = hs.toArray(new double[0][]);
            int n = q.length;
            double[] last = q[n - 1], prev = q[n - 2];
            if (!(last[2] < prev[2] - 1)) continue;                    // 지금 올라가는 중
            int lo = n - 2;                                             // 가장 낮은 점(맞은 점)
            if (q[lo][2] < paddleY - 0.03 * h) continue;               // 판 근처에서 튄 것만
            boolean down = q[lo - 1][2] > q[lo - 2][2] + 1 && q[lo][2] >= q[lo - 1][2];
            if (!down) continue;
            boolean dup = false;
            for (double[] bb : bounces) if (bb[4] == e.getKey() || now - bb[0] < 0.05 && Math.abs(bb[1] - q[lo][1]) < 10) dup = true;
            if (dup) continue;
            // 들어온 기울기(dx/dy): 맞기 전 3점
            double dyIn = q[lo][2] - q[lo - 3 >= 0 ? lo - 3 : 0][2];
            if (dyIn < 6) continue;
            double sIn = (q[lo][1] - q[Math.max(0, lo - 3)][1]) / dyIn;
            double off = (q[lo][1] - curX) / Math.max(half, 1);
            if (Math.abs(off) > 1.05) continue;
            double aRaw = Geo.angleRaw(off, sIn);
            bounces.add(new double[]{now, q[lo][1], q[lo][2], aRaw, e.getKey()});
        }
        // 2) 충분히 올라간 공의 실제 각도 = 맞은 점에서 지금 점까지의 기울기
        for (int i = bounces.size() - 1; i >= 0; i--) {
            double[] bb = bounces.get(i);
            ArrayDeque<double[]> hs = tracker.tracks.get((int) bb[4]);
            if (now - bb[0] > 1.0 || hs == null) { bounces.remove(i); continue; }
            double[] last = hs.peekLast();
            double rise = bb[2] - last[2];
            if (rise >= 0.06 * h && last[2] > wallY + 0.02 * h) {
                double aAct = Math.toDegrees(Math.atan((last[1] - bb[1]) / rise));
                // 벽(화면 가장자리)에 부딪혀 꺾였으면 제외: 같은 방향이어야 함
                if (Math.signum(aAct) == Math.signum(bb[3]) || Math.abs(bb[3]) < 1) {
                    Geo.CAL.add(bb[3], aAct);
                    calAdded++;
                }
                bounces.remove(i);
            } else if (last[2] <= wallY + 0.02 * h) bounces.remove(i);
        }
    }

    static double[] restingBall(List<double[]> balls, double[] pad, int h) {
        if (pad == null) return null;
        for (double[] b : balls)
            if (pad[2] - 0.013 * h <= b[1] && b[1] <= pad[2] + 0.003 * h && Math.abs(b[0] - pad[0]) <= pad[1])
                return new double[]{b[0], b[1]};
        return null;
    }
}
