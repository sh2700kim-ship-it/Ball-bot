package com.ballbot.core;

/** 설정값 (PC 봇 ball_bot.py 의 CFG 와 동일, 화면 비율 기준) */
public final class Cfg {
    private Cfg() {}

    public static final double DETECT_TOP = 0.12;      // 공 검출 영역 위 (점수 글자 제외)
    public static final double DETECT_BOTTOM = 0.86;   // 공 검출 영역 아래
    public static final double PADDLE_Y = 0.806;       // 바닥판 높이
    public static final double CONTROL_Y = 0.897;      // '좌우로 밀기' 바 높이 (여기를 눌러 판을 움직임)
    public static final double BAR_OFFSET = 1.0;       // 바를 누른 x 와 판 중심 차이 (430px 폭 기준 px)
    public static final double PADDLE_HALF = 0.085;
    public static final double BALL_R_MIN = 0.008, BALL_R_MAX = 0.020;
    public static final double REACT_TIME = 1.2;
    public static final double LOCK_TIME = 0.22;
    public static final double AIM_MAX_OFF = 0.75;
    public static double latency = 0.13;               // 터치→판 반영 지연 (폰에서는 앱 설정에서 바꿀 수 있음)
    public static final double ENTRY_MAX_DEG = 14.0;
    public static final double HOLD_AFTER_LOST = 0.35;
    public static final double PADDLE_SPEED = 10.0;    // 화면 폭/초

    // 반사 모델 (PC 봇이 학습한 값: 반사각 = K×맞은위치 + B×입사각 + C, 최소 AMIN)
    public static final double K = 55.4, B = -0.224, C = -0.42, AMIN = 8.8;

    /** 처리용 화면 폭 (PC 봇의 scrcpy 창 폭과 같게 맞춰 모든 px 상수를 그대로 사용) */
    public static final int PROC_W = 432;
}
