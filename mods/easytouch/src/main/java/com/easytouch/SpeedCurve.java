package com.easytouch;

/**
 * 长按合成的速度曲线（纯函数，便于单测/自查）。
 *
 * <p>按住 300ms 后开始第一次 QUICK_MOVE；两次 QUICK_MOVE 的间隔从 400ms 起，
 * 在按住的前 2 秒内线性降到 100ms，之后保持 100ms：
 * <pre>
 * interval(0)    = 400ms
 * interval(1000) = 250ms
 * interval(2000) = 100ms
 * interval(5000) = 100ms
 * </pre>
 */
public final class SpeedCurve {
    /** 按下后多久开始执行第一次 QUICK_MOVE；在这之前松开算普通点击。 */
    public static final long HOLD_DELAY_MS = 300L;
    /** 刚开始按住时的点击间隔。 */
    public static final long START_INTERVAL_MS = 400L;
    /** 加速到的最短点击间隔。 */
    public static final long MIN_INTERVAL_MS = 100L;
    /** 从 400ms 线性降到 100ms 所需的按住时长。 */
    public static final long RAMP_MS = 2000L;

    private SpeedCurve() {
    }

    /**
     * 根据已经按住的时长（毫秒）返回下一次 QUICK_MOVE 的间隔（毫秒）。
     * 超过 {@link #RAMP_MS} 后保持 {@link #MIN_INTERVAL_MS}。
     */
    public static long intervalMs(long heldMs) {
        long clamped = Math.max(0L, Math.min(heldMs, RAMP_MS));
        double progress = (double) clamped / (double) RAMP_MS;
        long interval = Math.round(START_INTERVAL_MS + (MIN_INTERVAL_MS - START_INTERVAL_MS) * progress);
        return Math.max(MIN_INTERVAL_MS, Math.min(START_INTERVAL_MS, interval));
    }
}
