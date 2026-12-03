package com.ballbot;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.ballbot.core.Bot;
import com.ballbot.core.Cfg;
import com.ballbot.core.Geo;
import com.ballbot.core.GoldBot;

import java.nio.ByteBuffer;

/** 화면 캡처 → 봇 판단 → 접근성 터치. 다른 앱 위에 ▶/■ 버튼 표시 */
public class BotService extends Service {
    static volatile boolean alive = false;

    private MediaProjection projection;
    private VirtualDisplay vd;
    private ImageReader reader;
    private HandlerThread worker;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private LinearLayout overlay;
    private TextView status;
    private Button toggle;

    private volatile boolean running = false;
    private volatile Bot bot = new Bot();
    private volatile GoldBot gold = new GoldBot();
    private volatile boolean goldMode = false;   // 금맥찾기 모드
    private int pw, ph;
    private float scale;
    private int[] px;
    private byte[] buf;
    private int frames = 0;
    private long statT = 0;
    private double boostChk = -9, boostT = -9;
    private java.io.Writer logW = null;
    private int logLines = 0;
    private long logFlushT = 0;
    private int boostN = 0;
    private double fps = 0;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || projection != null) return START_NOT_STICKY;
        startForegroundNow();
        int code = intent.getIntExtra("code", 0);
        Intent data = intent.getParcelableExtra("data");
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(code, data);
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        worker = new HandlerThread("bot");
        worker.start();
        Handler wh = new Handler(worker.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(BotService.this::stopSelf); }
        }, main);

        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        // PC 봇과 같은 해상도(폭 432)로 받아서 모든 설정값을 그대로 사용
        pw = Cfg.PROC_W;
        ph = Math.round(dm.heightPixels * (float) pw / dm.widthPixels);
        scale = dm.widthPixels / (float) pw;
        px = new int[pw * ph];
        reader = ImageReader.newInstance(pw, ph, PixelFormat.RGBA_8888, 3);
        vd = projection.createVirtualDisplay("ballbot", pw, ph, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, wh);
        reader.setOnImageAvailableListener(r -> onFrame(), wh);
        showOverlay();
        alive = true;
        loadCal();
        return START_NOT_STICKY;
    }

    private void startForegroundNow() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel("bot", "공/금맥 봇", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "bot")
                .setContentTitle("공/금맥 봇 실행 중")
                .setContentText("화면 왼쪽 위 ▶ 버튼으로 시작/정지")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(1, n);
    }

    private long calSaveT = 0;

    /** 각도 학습 결과 저장/불러오기 (앱을 다시 켜도 이어서 학습) */
    private void loadCal() {
        try {
            java.io.File f = new java.io.File(getExternalFilesDir(null), "angle_cal.txt");
            if (!f.exists()) return;
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f));
            String s = r.readLine();
            r.close();
            if (s != null) Geo.CAL.load(s);
        } catch (Exception ignored) {}
    }

    private void saveCal() {
        try {
            java.io.File dir = getExternalFilesDir(null);
            if (dir == null) return;
            java.io.FileWriter w = new java.io.FileWriter(new java.io.File(dir, "angle_cal.txt"));
            w.write(Geo.CAL.save() + "\n" + Geo.CAL.summary() + "\n");
            w.close();
        } catch (Exception ignored) {}
    }

    /** 공 모드 기록: 폰의 Android/data/com.ballbot/files/botlog_*.csv (PC의 pull_log.bat 로 가져감) */
    private void writeLog(double now, boolean down) {
        try {
            if (logW == null || logLines > 150000) {
                if (logW != null) logW.close();
                java.io.File dir = getExternalFilesDir(null);
                if (dir == null) return;
                String name = new java.text.SimpleDateFormat("MMdd_HHmmss", java.util.Locale.US).format(new java.util.Date());
                logW = new java.io.BufferedWriter(new java.io.FileWriter(new java.io.File(dir, "botlog_" + name + ".csv")), 1 << 16);
                logW.write("t,fps,nBalls,kind,curX,paddleY,padSeen,wallY,nHoles,nPreds,holes,preds(id:t:x),balls(x:y),target,down\n");
                logLines = 0;
            }
            logW.write(String.format(java.util.Locale.US, "%.3f,%.0f,%d,%s,%s,%d\n", now, fps, bot.nBalls, bot.kind, bot.dbg, down ? 1 : 0));
            logLines++;
            long t = SystemClock.elapsedRealtime();
            if (t - logFlushT > 1000) { logW.flush(); logFlushT = t; }
        } catch (java.io.IOException e) {
            logW = null;
        }
    }

    // ── 매 프레임
    private void onFrame() {
        Image img;
        try { img = reader.acquireLatestImage(); } catch (RuntimeException e) { return; }
        if (img == null) return;
        try {
            Image.Plane p = img.getPlanes()[0];
            ByteBuffer bb = p.getBuffer();
            int rs = p.getRowStride(), ps = p.getPixelStride();
            int need = bb.remaining();
            if (buf == null || buf.length < need) buf = new byte[need];
            bb.get(buf, 0, need);
            for (int y = 0; y < ph; y++) {
                int o = y * rs, q = y * pw;
                for (int x = 0; x < pw; x++, o += ps)
                    px[q + x] = ((buf[o] & 255) << 16) | ((buf[o + 1] & 255) << 8) | (buf[o + 2] & 255);
            }
        } finally {
            img.close();
        }
        TouchService ts = TouchService.I;
        if (!running || ts == null) {
            if (ts != null && ts.isDownWanted()) ts.up();
            updateStatus(ts == null ? "접근성 권한 필요" : "정지됨 (▶ 눌러 시작)");
            return;
        }
        double now = SystemClock.elapsedRealtimeNanos() / 1e9;
        if (goldMode) {
            gold.step(px, pw, ph, now, new GoldBot.Touch() {
                @Override public void tap(double x, double y) { ts.tap((float) (x * scale), (float) (y * scale)); }
                @Override public void shake(double cx, double cy, double amp) { ts.shake((float) (cx * scale), (float) (cy * scale), (float) (amp * scale)); }
                @Override public void stopShake() { ts.stopShake(); }
                @Override public void repress() { ts.repress(); }
                @Override public void drag(double[][] xs, double[][] ys, long[] ms) {
                    float[][] fx = new float[xs.length][], fy = new float[ys.length][];
                    for (int i = 0; i < xs.length; i++) {
                        fx[i] = new float[xs[i].length]; fy[i] = new float[ys[i].length];
                        for (int j = 0; j < xs[i].length; j++) { fx[i][j] = (float) (xs[i][j] * scale); fy[i][j] = (float) (ys[i][j] * scale); }
                    }
                    ts.drag(fx, fy, ms);
                }
                @Override public boolean busy() { return ts.busy(); }
            });
        } else {
            // '바로 받기' 버튼이 보이면 자동으로 누르기 (PC 공 봇과 같음: 0.3초마다 확인, 누른 뒤 3초 쉼)
            if (now - boostChk > 0.3) {
                boostChk = now;
                if (now - boostT > 3.0) {
                    double[] bp = GoldBot.findBoost(px, pw, ph);
                    if (bp != null) {
                        boostT = now;
                        ts.up();
                        ts.tap((float) (bp[0] * scale), (float) (bp[1] * scale));
                        boostN++;
                        updateStatus("'바로 받기' 눌렀음 (" + boostN + "번)");
                        return;
                    }
                }
            }
            if (ts.busy()) return;
            bot.dbg = "";
            bot.step(px, pw, ph, now, new Bot.Touch() {
                @Override public boolean isDown() { return ts.isDownWanted(); }
                @Override public void down(double x, double y) { ts.down((float) (x * scale), (float) (y * scale)); }
                @Override public void moveTo(double x, double y) { ts.moveTo((float) (x * scale)); }
                @Override public void up() { ts.up(); }
            });
            writeLog(now, ts.isDownWanted());
        }
        frames++;
        long t = SystemClock.elapsedRealtime();
        if (t - statT > 700) {
            fps = frames * 1000.0 / Math.max(1, t - statT);
            frames = 0; statT = t;
            if (goldMode) updateStatus(String.format("%.0ffps 금맥 %s | %s", fps, gold.kind, gold.lastLog));
            else updateStatus(String.format("%.0ffps 공%d 구멍%d %s%s 학습%d", fps, bot.nBalls, bot.nHoles,
                    bot.paddleSeen ? "" : "판? ", bot.kind, Geo.CAL.added));
            if (t - calSaveT > 30000) { calSaveT = t; saveCal(); }
        }
    }

    private void updateStatus(String s) {
        main.post(() -> { if (status != null) status.setText(s); });
    }

    // ── 다른 앱 위 버튼 (화면 맨 위: 공/판 인식 영역 밖)
    private void showOverlay() {
        overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.HORIZONTAL);
        overlay.setBackgroundColor(0x99000000);
        overlay.setPadding(8, 4, 8, 4);
        toggle = new Button(this);
        toggle.setText("▶");
        toggle.setOnClickListener(v -> {
            running = !running;
            toggle.setText(running ? "■" : "▶");
            if (running) { bot = new Bot(); gold = new GoldBot(); }   // 새로 시작
        });
        Button mode = new Button(this);
        mode.setText("공");
        mode.setOnClickListener(v -> {
            goldMode = !goldMode;
            mode.setText(goldMode ? "금" : "공");
            TouchService t2 = TouchService.I;
            if (t2 != null) t2.up();
            bot = new Bot(); gold = new GoldBot();
        });
        Button close = new Button(this);
        close.setText("✕");
        close.setOnClickListener(v -> stopSelf());
        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(12);
        status.setPadding(12, 0, 12, 0);
        status.setText("정지됨 (▶ 눌러 시작)");
        overlay.addView(toggle);
        overlay.addView(mode);
        overlay.addView(status);
        overlay.addView(close);

        final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 20;
        lp.y = 60;
        // 글자 부분을 끌어서 위치 옮기기 (화면 위쪽 12% 안에 두세요)
        status.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy; int ox, oy;
            @Override public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) { sx = e.getRawX(); sy = e.getRawY(); ox = lp.x; oy = lp.y; return true; }
                if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    lp.x = ox + (int) (e.getRawX() - sx); lp.y = oy + (int) (e.getRawY() - sy);
                    wm.updateViewLayout(overlay, lp);
                    return true;
                }
                return false;
            }
        });
        wm.addView(overlay, lp);
    }

    @Override
    public void onDestroy() {
        alive = false;
        running = false;
        TouchService ts = TouchService.I;
        if (ts != null) ts.up();
        try { if (logW != null) logW.close(); } catch (java.io.IOException ignored) {}
        saveCal();
        try { if (overlay != null) wm.removeView(overlay); } catch (RuntimeException ignored) {}
        if (vd != null) vd.release();
        if (reader != null) reader.close();
        if (projection != null) projection.stop();
        if (worker != null) worker.quitSafely();
        super.onDestroy();
    }
}
