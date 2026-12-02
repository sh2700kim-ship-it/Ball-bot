package com.ballbot;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;

/** 접근성 서비스로 손가락 터치를 흉내냄.
 *  - 누른 채 끌기: 짧은 구간(20ms)을 이어 붙이는 continueStroke (안드로이드 8+)
 *  - 흔들기(금맥 씻기): 누른 채 좌/우 끝을 20ms 마다 번갈아 이동
 *  - 탭 / 문지르기(한 붓 경로): 한 번짜리 동작. 누르고 있던 손은 먼저 뗌 */
public class TouchService extends AccessibilityService {
    static volatile TouchService I;
    private static final long SEG = 20;           // 한 구간 길이 (ms)
    private static final long SHAKE_SEG = 12;     // 흔들기 반왕복 시간 (ms)

    private final Handler h = new Handler(Looper.getMainLooper());
    // 봇이 원하는 상태 (아무 스레드에서나 바꿈)
    private volatile boolean wantDown = false;
    private volatile float wantX, wantY;
    private volatile int downSeq = 0;
    private volatile boolean shaking = false;
    private volatile float shCx, shCy, shAmp;
    private volatile Path[] oneShot = null;        // 탭/문지르기 경로 (손가락 여러 개 가능)
    private volatile long[] oneShotMs = null;
    private volatile boolean oneShotBusy = false;
    // 실제 상태 (메인 스레드에서만)
    private GestureDescription.StrokeDescription stroke = null;
    private boolean inFlight = false, ending = false;
    private int curSeq = -1;
    private float lx, ly;
    private boolean wiggle = false, side = false;
    private final Runnable pumpR = this::pump;

    @Override protected void onServiceConnected() { I = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) {}
    @Override public void onInterrupt() {}
    @Override public void onDestroy() { I = null; super.onDestroy(); }

    // ── 공 모드 (화면 픽셀 좌표)
    public void down(float x, float y) { shaking = false; wantX = x; wantY = y; wantDown = true; downSeq++; h.post(pumpR); }
    public void moveTo(float x) { wantX = x; h.post(pumpR); }
    public void moveTo(float x, float y) { wantX = x; wantY = y; h.post(pumpR); }
    public void up() { shaking = false; wantDown = false; h.post(pumpR); }
    public boolean isDownWanted() { return wantDown; }

    // ── 금맥 모드
    /** 누른 채 (cx±amp, cy) 를 빠르게 왕복. 흔드는 중이면 중심/폭만 바꿈 */
    public void shake(float cx, float cy, float amp) {
        shCx = cx; shCy = cy; shAmp = amp;
        if (!shaking || !wantDown) { wantX = cx; wantY = cy; wantDown = true; downSeq++; }
        shaking = true;
        h.post(pumpR);
    }
    public void stopShake() { if (shaking) { shaking = false; wantDown = false; h.post(pumpR); } }
    /** 손을 뗐다가 다시 누름 */
    public void repress() { if (wantDown) { downSeq++; h.post(pumpR); } }
    public void tap(float x, float y) {
        Path p = new Path();
        p.moveTo(x, y);
        p.lineTo(x + 0.5f, y);
        queueOneShot(new Path[]{p}, new long[]{40});
    }
    /** 여러 손가락으로 동시에 문지르기 (손가락 i: xs[i], ys[i] 점들을 ms[i] 동안) */
    public void drag(float[][] xs, float[][] ys, long[] ms) {
        int n = Math.min(xs.length, Math.min(10, GestureDescription.getMaxStrokeCount()));
        if (n <= 0) return;
        Path[] ps = new Path[n];
        long[] ds = new long[n];
        float W = getResources().getDisplayMetrics().widthPixels, H = getResources().getDisplayMetrics().heightPixels;
        for (int i = 0; i < n; i++) {
            Path p = new Path();
            float x0 = clamp(xs[i][0], W), y0 = clamp(ys[i][0], H);
            p.moveTo(x0, y0);
            if (xs[i].length == 1) p.lineTo(x0 + 0.5f, y0);
            for (int j = 1; j < xs[i].length; j++) p.lineTo(clamp(xs[i][j], W), clamp(ys[i][j], H));
            ps[i] = p;
            ds[i] = Math.max(40, Math.min(ms[i], 59000));
        }
        queueOneShot(ps, ds);
    }
    private static float clamp(float v, float lim) { return Math.max(1, Math.min(lim - 1, v)); }
    public boolean busy() { return oneShotBusy; }

    private void queueOneShot(Path[] p, long[] ms) {
        oneShotBusy = true;
        oneShotMs = ms;
        oneShot = p;
        shaking = false;
        wantDown = false;          // 누르고 있던 손은 뗌
        h.post(pumpR);
    }

    private Path seg(float x0, float y0, float x1, float y1) {
        if (x0 == x1 && y0 == y1) {                // 길이 0 경로는 거부될 수 있어 0.01px 흔들기
            wiggle = !wiggle;
            x1 = x0 + (wiggle ? 0.01f : -0.01f);
        }
        Path p = new Path();
        p.moveTo(x0, y0);
        p.lineTo(x1, y1);
        lx = x1; ly = y1;
        return p;
    }

    private float targetX() {
        if (shaking) { side = !side; return clampX(shCx + (side ? shAmp : -shAmp)); }
        return clampX(wantX);
    }
    private float targetY() { return shaking ? shCy : wantY; }

    private void pump() {
        if (inFlight) return;
        if (stroke == null) {
            Path[] os = oneShot;
            if (os != null) {                         // 탭/문지르기 실행 (손가락 여러 개 동시)
                oneShot = null;
                long[] ms = oneShotMs;
                GestureDescription.Builder b = new GestureDescription.Builder();
                for (int i = 0; i < os.length; i++) b.addStroke(new GestureDescription.StrokeDescription(os[i], 0, ms[i]));
                GestureDescription g = b.build();
                inFlight = true;
                boolean ok = dispatchGesture(g, new GestureResultCallback() {
                    @Override public void onCompleted(GestureDescription gd) { inFlight = false; oneShotBusy = oneShot != null; h.postDelayed(pumpR, 30); }
                    @Override public void onCancelled(GestureDescription gd) { inFlight = false; oneShotBusy = oneShot != null; h.postDelayed(pumpR, 30); }
                }, h);
                if (!ok) { inFlight = false; oneShotBusy = oneShot != null; }
                return;
            }
            if (!wantDown) return;
            float x = shaking ? clampX(shCx) : clampX(wantX), y = targetY();
            curSeq = downSeq;
            stroke = new GestureDescription.StrokeDescription(seg(x, y, x, y), 0, SEG, true);
            ending = false;
            dispatch();
            return;
        }
        // 떼기 요청 / 다시 누르기 요청 / 한 번짜리 동작 대기 → 지금 손가락을 뗌
        ending = !wantDown || downSeq != curSeq || oneShot != null;
        float tx = ending ? lx : targetX();
        float ty = ending ? ly : targetY();
        try {
            stroke = stroke.continueStroke(seg(lx, ly, tx, ty), 0, (shaking && !ending) ? SHAKE_SEG : SEG, !ending);
        } catch (RuntimeException ex) {
            stroke = null; ending = false;
            h.postDelayed(pumpR, 30);
            return;
        }
        dispatch();
    }

    private float clampX(float x) {
        float w = getResources().getDisplayMetrics().widthPixels;
        return Math.max(1, Math.min(Math.max(w, 2) - 1, x));
    }

    private void dispatch() {
        GestureDescription g = new GestureDescription.Builder().addStroke(stroke).build();
        inFlight = true;
        boolean ok = dispatchGesture(g, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription gd) {
                inFlight = false;
                if (ending) {
                    stroke = null; ending = false;
                    h.postDelayed(pumpR, oneShot != null ? 10 : 50);   // 떼고 50ms 뒤 다시 누름
                } else pump();
            }

            @Override public void onCancelled(GestureDescription gd) {
                inFlight = false; stroke = null; ending = false;
                if (oneShot != null) { h.postDelayed(pumpR, 30); return; }
                wantDown = false; shaking = false;        // 사람이 화면을 만졌거나 시스템이 취소
            }
        }, h);
        if (!ok) { inFlight = false; stroke = null; }
    }
}
