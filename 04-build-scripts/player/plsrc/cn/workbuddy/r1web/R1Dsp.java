package cn.workbuddy.r1web;

import android.content.Context;

import com.google.android.exoplayer2.audio.AudioProcessor;
import com.phicomm.speaker.player.helpers.SPHelper;

import org.json.JSONObject;

/**
 * ExoPlayer 智能动态音效控制器（与 R1AudioProcessor 及原生 SkipSilence 协同）。
 *
 * <p>单 32-bit 位掩码 {@code flags} 编码（跨进程 AIDL 事务 0x17 一次下发）：
 * <ul>
 *   <li>bits 0..1 ({@link #MASK_LEVELER})：动态响度拉平（0=关 / 1=轻度 / 2=标准类杜比）</li>
 *   <li>bit 2 ({@link #BIT_LIMITER})：防破音软限幅</li>
 *   <li>bit 3 ({@link #BIT_CLARITY})：人声/高频清晰空气感</li>
 *   <li>bit 4 ({@link #BIT_SKIP_SILENCE})：ExoPlayer 原生跳过静音（听书/播客加速）</li>
 * </ul>
 * 仅在 ExoPlayer 引擎下生效；切回老版 MediaPlayer 时三层自动禁用。</p>
 */
public final class R1Dsp {
    public static final String SP_KEY = "r1_dsp_flags";
    public static final int MASK_LEVELER = 0x03;
    public static final int BIT_LIMITER = 0x04;
    public static final int BIT_CLARITY = 0x08;
    public static final int BIT_SKIP_SILENCE = 0x10;
    public static final int VALID_MASK = 0x1F;

    private static volatile int sFlags = 0;
    private static volatile boolean sLoadedSp = false;

    private R1Dsp() {}

    public static int flags() {
        return sFlags;
    }

    public static boolean skipSilenceEnabled() {
        return (sFlags & BIT_SKIP_SILENCE) != 0;
    }

    /** 由 DefaultRenderersFactory.buildAudioSink 插桩调用，返回自定义处理器链。 */
    public static AudioProcessor[] createProcessors() {
        try {
            return new AudioProcessor[] { new R1AudioProcessor() };
        } catch (Throwable t) {
            return new AudioProcessor[0];
        }
    }

    /** :NetPlayer 进程内 ExoMediaPlayer 创建时同步一次 SP 里的持久化配置。 */
    public static void maybeLoadSp(Context ctx) {
        if (sLoadedSp || ctx == null) return;
        sLoadedSp = true;
        try {
            if (SPHelper.getIntValue(ctx, "r1_engine_mp", 0) == 1) {
                sFlags = 0;
                return;
            }
            int saved = SPHelper.getIntValue(ctx, SP_KEY, 0) & VALID_MASK;
            if ((saved & MASK_LEVELER) == 3) {
                saved = (saved & ~MASK_LEVELER) | 2;
            }
            sFlags = saved;
        } catch (Throwable ignored) {}
    }

    /**
     * 由 new_NetPlayer.setDsp(I)I（AIDL 事务 0x17）在 :NetPlayer 进程调用。
     * @return 生效后的 flags；失败返回 -1
     */
    public static int applyInNetPlayer(Object multiExoPlayer, int newFlags) {
        if (multiExoPlayer == null) return -1;
        int f = sanitizeFlags(newFlags);
        sFlags = f;
        sLoadedSp = true;
        try {
            ExoSpeed.applySkipSilence(multiExoPlayer, (f & BIT_SKIP_SILENCE) != 0);
        } catch (Throwable ignored) {}
        return f;
    }

    public static int sanitizeFlags(int raw) {
        int f = raw & VALID_MASK;
        if ((f & MASK_LEVELER) == 3) {
            f = (f & ~MASK_LEVELER) | 2;
        }
        return f;
    }

    public static int pack(int leveler, boolean limiter, boolean clarity, boolean skipSilence) {
        int lv = leveler < 0 ? 0 : (leveler > 2 ? 2 : leveler);
        int f = lv;
        if (limiter) f |= BIT_LIMITER;
        if (clarity) f |= BIT_CLARITY;
        if (skipSilence) f |= BIT_SKIP_SILENCE;
        return f;
    }

    public static JSONObject toJson(int flags, boolean supported, String msg) {
        JSONObject o = new JSONObject();
        try {
            int f = supported ? sanitizeFlags(flags) : 0;
            o.put("ok", true);
            o.put("supported", supported);
            o.put("flags", f);
            o.put("leveler", f & MASK_LEVELER);
            o.put("limiter", (f & BIT_LIMITER) != 0);
            o.put("clarity", (f & BIT_CLARITY) != 0);
            o.put("skipSilence", (f & BIT_SKIP_SILENCE) != 0);
            if (msg != null && msg.length() > 0) {
                o.put("msg", msg);
            }
        } catch (Throwable ignored) {}
        return o;
    }
}
