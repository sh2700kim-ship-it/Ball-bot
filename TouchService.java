package com.ballbot;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;

/** 접근성 서비스로 손가락 터치를 흉내냄.
 *  판을 놓치지 않으려면 '누른 채로 계속 끌기'가 필요 → 짧은 구간(20ms)을 이어 붙이는 continueStroke 사용 (안드로이드 8+) */
public class TouchService extends AccessibilityService {
    static volatile TouchService I;
    private static final long SEG = 20;           // 한 구간 길이 (ms)

    private final Handler h = new Handler(Looper.getMainLooper());
    // 봇이 원하는 상태 (아무 스레드에서나 바꿈)
    private volatile boolean wantDown = false;
    private volatile float wantX, wantY;
    private volatile int downSeq = 0;
    // 실제 상태 (메인 스레드에서만)
    private GestureDescription.StrokeDescription stroke = null;
    private boolean inFlight = false, ending = false;
    private int curSeq = -1;
    private float lx, ly;
    private boolean wiggle = false;
    private final Runnable pumpR = this::pump;

    @Override protected void onServiceConnected() { I = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) {}
    @Override public void onInterrupt() {}
    @Override public void onDestroy() { I = null; super.onDestroy(); }

    // ── 봇이 부르는 함수 (화면 픽셀 좌표)
    public void down(float x, float y) { wantX = x; wantY = y; wantDown = true; downSeq++; h.post(pumpR); }
    public void moveTo(float x) { wantX = x; h.post(pumpR); }
    public void up() { wantDown = false; h.post(pumpR); }

    private Path seg(float x0, float y0, float x1, float y1) {
        if (x0 == x1 && y0 == y1) {                // 제자리 유지: 길이 0 경로는 거부될 수 있어 0.01px 흔들기
            wiggle = !wiggle;
            x1 = x0 + (wiggle ? 0.01f : -0.01f);
        }
        Path p = new Path();
        p.moveTo(x0, y0);
        p.lineTo(x1, y1);
        lx = x1; ly = y1;
        return p;
    }

    private void pump() {
        if (inFlight) return;
        if (stroke == null) {
            if (!wantDown) return;
            float x = clampX(wantX), y = wantY;
            curSeq = downSeq;
            stroke = new GestureDescription.StrokeDescription(seg(x, y, x, y), 0, SEG, true);
            ending = false;
            dispatch();
            return;
        }
        // 떼기 요청이거나 새로 누르기(발사) 요청이면 지금 손가락을 뗌
        ending = !wantDown || downSeq != curSeq;
        float tx = ending ? lx : clampX(wantX);
        try {
            stroke = stroke.continueStroke(seg(lx, ly, tx, ly), 0, SEG, !ending);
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
                    h.postDelayed(pumpR, 50);          // 떼고 50ms 뒤에 다시 누름 (PC 봇과 같게)
                } else pump();
            }

            @Override public void onCancelled(GestureDescription gd) {
                inFlight = false; stroke = null; ending = false;
                wantDown = false;                      // 사람이 화면을 만졌거나 시스템이 취소 → 일단 손 뗀 상태로
            }
        }, h);
        if (!ok) { inFlight = false; stroke = null; }
    }

    public boolean isDownWanted() { return wantDown; }
}
