package cn.workbuddy.r1web;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.phicomm.speaker.player.helpers.SPHelper;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * ExoPlayer 2.18 倍速播放桥接（仅在 :NetPlayer 进程的 ExoPlayer 路径下生效）。
 *
 * <p>关键安全设计：
 * <ul>
 *   <li>只在 {@code new_NetPlayer} 与 {@code ExoMediaPlayer} 上插桩，老版 {@code NetPlayer4} /
 *       {@code MediaPlayer} 路径完全不触发（{@code AbsPlayer.setSpeed} 默认返回 -1）。</li>
 *   <li>所有 {@code ExoMediaPlayer.setPlaybackSpeed(float)} 调用一律通过其自身的
 *       {@code playerHandler} 投递到 ExoPlayer 所属 Looper 线程执行，绝不触发跨线程异常。</li>
 *   <li>通过弱引用列表追踪全部存活的 {@code ExoMediaPlayer} 实例，调速时立即生效，切歌/预缓冲实例
 *       创建与 prepare 时也会自动同步当前倍速。</li>
 * </ul>
 * </p>
 */
public final class ExoSpeed {
    public static final String SP_KEY = "r1_speed_pct";
    private static final int MIN_PCT = 50;
    private static final int MAX_PCT = 200;

    private static volatile int sSpeedPct = 100;
    private static volatile boolean sLoadedFromSp = false;
    private static final List<WeakReference<Object>> INSTANCES = new ArrayList<WeakReference<Object>>();

    private ExoSpeed() {}

    public static int clampPct(int pct) {
        if (pct < MIN_PCT) return MIN_PCT;
        if (pct > MAX_PCT) return MAX_PCT;
        return pct;
    }

    private static void maybeLoadSp(Object exoMediaPlayer) {
        if (sLoadedFromSp || exoMediaPlayer == null) return;
        sLoadedFromSp = true;
        try {
            Field cf = findField(exoMediaPlayer.getClass(), "context");
            if (cf != null) {
                Object ctxObj = cf.get(exoMediaPlayer);
                if (ctxObj instanceof Context) {
                    Context ctx = (Context) ctxObj;
                    // 若当前配置为老版 MediaPlayer，不沿用旧倍速
                    if (SPHelper.getIntValue(ctx, "r1_engine_mp", 0) == 1) {
                        sSpeedPct = 100;
                        return;
                    }
                    R1Dsp.maybeLoadSp(ctx);
                    int saved = SPHelper.getIntValue(ctx, SP_KEY, 100);
                    if (saved >= MIN_PCT && saved <= MAX_PCT) {
                        sSpeedPct = saved;
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    /** 由 ExoMediaPlayer.<init> 末尾插桩调用。 */
    public static void onExoCreated(Object exoMediaPlayer) {
        if (exoMediaPlayer == null) return;
        try {
            maybeLoadSp(exoMediaPlayer);
            register(exoMediaPlayer);
            int pct = sSpeedPct;
            if (pct != 100) {
                applyToOne(exoMediaPlayer, pct / 100.0f);
            }
            if (R1Dsp.skipSilenceEnabled()) {
                applySkipSilenceToOne(exoMediaPlayer, true);
            }
        } catch (Throwable ignored) {}
    }

    /** 由 ExoMediaPlayer.prepare() 插桩调用（切歌/重准备兜底保持倍速）。 */
    public static void onExoPrepared(Object exoMediaPlayer) {
        if (exoMediaPlayer == null) return;
        try {
            register(exoMediaPlayer);
            int pct = sSpeedPct;
            if (pct != 100) {
                applyToOne(exoMediaPlayer, pct / 100.0f);
            }
            if (R1Dsp.skipSilenceEnabled()) {
                applySkipSilenceToOne(exoMediaPlayer, true);
            }
        } catch (Throwable ignored) {}
    }

    /**
     * 由 new_NetPlayer.setSpeed(I)I（AIDL 事务 0x16）调用。
     * @param multiExoPlayer new_NetPlayer.mPlayer (MultiExoPlayer)
     * @param speedPct       倍速百分比，如 125 = 1.25x，范围 50..200
     * @return               实际生效的 speedPct；失败返回 -1
     */
    public static int setSpeed(Object multiExoPlayer, int speedPct) {
        if (multiExoPlayer == null) return -1;
        int pct = clampPct(speedPct);
        sSpeedPct = pct;
        sLoadedFromSp = true;
        float speed = pct / 100.0f;

        // 1) 从 MultiExoPlayer 反射收集所有 PlayerInstance 里的 ExoMediaPlayer（含当前与预缓冲）
        try {
            collectFromMultiExo(multiExoPlayer);
        } catch (Throwable ignored) {}

        // 2) 向所有存活的 ExoMediaPlayer 投递倍速设置
        List<Object> targets = snapshotInstances();
        for (int i = 0; i < targets.size(); i++) {
            applyToOne(targets.get(i), speed);
        }
        return pct;
    }

    /** 向所有存活的 ExoMediaPlayer 线程安全地切换原生「跳过静音」。 */
    public static void applySkipSilence(Object multiExoPlayer, boolean enabled) {
        try {
            if (multiExoPlayer != null) {
                collectFromMultiExo(multiExoPlayer);
            }
        } catch (Throwable ignored) {}
        List<Object> targets = snapshotInstances();
        for (int i = 0; i < targets.size(); i++) {
            applySkipSilenceToOne(targets.get(i), enabled);
        }
    }

    private static void applySkipSilenceToOne(final Object exoMediaPlayer, final boolean enabled) {
        if (exoMediaPlayer == null) return;
        Runnable task = new Runnable() {
            public void run() {
                try {
                    Field pf = findField(exoMediaPlayer.getClass(), "player");
                    Object exo = (pf != null) ? pf.get(exoMediaPlayer) : null;
                    if (exo != null) {
                        Method m = exo.getClass().getMethod("setSkipSilenceEnabled", boolean.class);
                        m.invoke(exo, Boolean.valueOf(enabled));
                    }
                } catch (Throwable ignored) {}
            }
        };
        try {
            Field hf = findField(exoMediaPlayer.getClass(), "playerHandler");
            Object hObj = (hf != null) ? hf.get(exoMediaPlayer) : null;
            if (hObj instanceof Handler) {
                Handler h = (Handler) hObj;
                if (h.getLooper() == Looper.myLooper()) {
                    task.run();
                } else {
                    h.post(task);
                }
                return;
            }
        } catch (Throwable ignored) {}
        try {
            new Handler(Looper.getMainLooper()).post(task);
        } catch (Throwable ignored) {}
    }

    private static void collectFromMultiExo(Object multiExo) {
        try {
            Field fCur = findField(multiExo.getClass(), "currentPlayer");
            if (fCur != null) {
                extractExoFromInstance(fCur.get(multiExo));
            }
        } catch (Throwable ignored) {}
        try {
            Field fArr = findField(multiExo.getClass(), "players");
            if (fArr != null) {
                Object arr = fArr.get(multiExo);
                if (arr instanceof Object[]) {
                    Object[] list = (Object[]) arr;
                    for (int i = 0; i < list.length; i++) {
                        extractExoFromInstance(list[i]);
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void extractExoFromInstance(Object playerInst) {
        if (playerInst == null) return;
        try {
            Field f = findField(playerInst.getClass(), "player");
            if (f != null) {
                Object emp = f.get(playerInst);
                if (emp != null) {
                    register(emp);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void register(Object exoMediaPlayer) {
        synchronized (INSTANCES) {
            boolean found = false;
            Iterator<WeakReference<Object>> it = INSTANCES.iterator();
            while (it.hasNext()) {
                Object ref = it.next().get();
                if (ref == null) {
                    it.remove();
                } else if (ref == exoMediaPlayer) {
                    found = true;
                }
            }
            if (!found) {
                INSTANCES.add(new WeakReference<Object>(exoMediaPlayer));
            }
        }
    }

    private static List<Object> snapshotInstances() {
        List<Object> out = new ArrayList<Object>();
        synchronized (INSTANCES) {
            Iterator<WeakReference<Object>> it = INSTANCES.iterator();
            while (it.hasNext()) {
                Object ref = it.next().get();
                if (ref == null) {
                    it.remove();
                } else {
                    out.add(ref);
                }
            }
        }
        return out;
    }

    private static void applyToOne(final Object exoMediaPlayer, final float speed) {
        if (exoMediaPlayer == null) return;
        Runnable task = new Runnable() {
            public void run() {
                try {
                    Method m = exoMediaPlayer.getClass().getMethod("setPlaybackSpeed", float.class);
                    m.invoke(exoMediaPlayer, Float.valueOf(speed));
                } catch (Throwable ignored) {}
            }
        };
        try {
            Field hf = findField(exoMediaPlayer.getClass(), "playerHandler");
            Object hObj = (hf != null) ? hf.get(exoMediaPlayer) : null;
            if (hObj instanceof Handler) {
                Handler h = (Handler) hObj;
                if (h.getLooper() == Looper.myLooper()) {
                    task.run();
                } else {
                    h.post(task);
                }
                return;
            }
        } catch (Throwable ignored) {}
        // 兜底：若拿不到 playerHandler，退到主线程 Handler
        try {
            new Handler(Looper.getMainLooper()).post(task);
        } catch (Throwable ignored) {}
    }

    private static Field findField(Class<?> cls, String name) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            }
        }
        return null;
    }
}
