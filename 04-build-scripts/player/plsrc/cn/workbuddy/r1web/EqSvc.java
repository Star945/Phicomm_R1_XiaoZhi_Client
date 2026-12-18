package cn.workbuddy.r1web;

import android.content.Context;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.BassBoost;
import android.media.audiofx.Equalizer;
import android.media.audiofx.LoudnessEnhancer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Locale;

/**
 * R1 原生全局音效引擎（挂在 AudioFlinger Session 0，全局覆盖在线歌 / 本地库 / 蓝牙 / DLNA）。
 *
 * <p>基于 R1 Android 5.1 实机已验证的 3 套原生底层引擎：
 * <ul>
 *   <li>NXP LifeVibes {@link Equalizer}（5 段频响均衡）</li>
 *   <li>NXP {@link BassBoost}（动态低音增强 0~100%）</li>
 *   <li>AOSP {@link LoudnessEnhancer}（响度增强 0~10 dB，模拟杜比小音量饱满感）</li>
 * </ul>
 * 同时通过 {@link AudioEffect#queryEffects()} 回报本机已注册的全部系统音效引擎。</p>
 */
public final class EqSvc {
    private static final String CFG_FILE = "r1_eq_cfg.json";
    private static final int[] DEF_FREQS_HZ = new int[] { 60, 230, 910, 3600, 14000 };

    private static Context sApp;
    private static Equalizer sEq;
    private static BassBoost sBass;
    private static LoudnessEnhancer sLoud;

    private static boolean sHasEq = false;
    private static boolean sHasBass = false;
    private static boolean sHasLoud = false;

    private static int sBandCount = 5;
    private static int[] sBandFreqHz = new int[] { 60, 230, 910, 3600, 14000 };
    private static int sMinMb = -1500;
    private static int sMaxMb = 1500;

    private static boolean sEnabled = false;
    private static String sPreset = "off";
    private static double[] sBandsDb = new double[] { 0, 0, 0, 0, 0 };
    private static int sBassPct = 0;        // 0..100
    private static double sLoudnessDb = 0;  // 0..10.0 dB
    private static String sLastErr = "";

    private static final class PresetDef {
        final String id;
        final String name;
        final String desc;
        final boolean enabled;
        final double[] curve5; // 60, 230, 910, 3600, 14000 Hz (dB)
        final int bassPct;
        final double loudnessDb;

        PresetDef(String id, String name, String desc, boolean enabled,
                  double[] curve5, int bassPct, double loudnessDb) {
            this.id = id;
            this.name = name;
            this.desc = desc;
            this.enabled = enabled;
            this.curve5 = curve5;
            this.bassPct = bassPct;
            this.loudnessDb = loudnessDb;
        }
    }

    private static final PresetDef[] PRESETS = new PresetDef[] {
        new PresetDef("off", "原声直通", "关闭全部软件音效，仅保留 R1 硬件原厂调音",
                false, new double[] { 0.0, 0.0, 0.0, 0.0, 0.0 }, 0, 0.0),
        new PresetDef("dolby", "类杜比饱满", "削减箱体 230Hz 闷声，抬高低频弹性、高频通透与响度饱满感",
                true, new double[] { 3.0, -1.5, 1.5, 3.0, 3.5 }, 35, 3.0),
        new PresetDef("vocal", "清澈人声", "突出中高频人声与齿音细节，适合流行、民谣与现场版",
                true, new double[] { -1.0, -2.0, 2.5, 4.0, 2.0 }, 10, 2.0),
        new PresetDef("bass", "浑厚低音", "强化低频下潜与 NXP 动态低音，适合电音、摇滚与舞曲",
                true, new double[] { 5.0, 1.5, 0.0, 1.5, 2.5 }, 65, 2.0),
        new PresetDef("book", "听书 / 播客", "压低嗡嗡低频底噪，强力拉清人声对白清晰度",
                true, new double[] { -3.0, -2.5, 2.0, 4.5, 1.0 }, 0, 3.5),
        new PresetDef("night", "夜间柔和", "削弱低频共振与刺耳高频，小音量舒缓助眠不扰民",
                true, new double[] { -3.5, -1.0, 0.5, 1.0, -2.0 }, 0, 1.5)
    };

    private EqSvc() {}

    public static synchronized void init(Context ctx) {
        if (ctx != null) {
            sApp = ctx.getApplicationContext();
        }
        probeHardwareLocked();
        loadConfigLocked();
        applyAllLocked();
        Boot.log("eq init: eq=" + sHasEq + "(" + sBandCount + "b) bass=" + sHasBass
                + " loud=" + sHasLoud + " on=" + sEnabled + " preset=" + sPreset);
    }

    private static void probeHardwareLocked() {
        StringBuilder errs = new StringBuilder();
        try {
            ensureEqLocked();
            if (sEq != null) {
                sHasEq = true;
                short n = sEq.getNumberOfBands();
                if (n > 0 && n <= 16) {
                    sBandCount = n;
                    sBandFreqHz = new int[n];
                    for (short i = 0; i < n; i++) {
                        int mhz = sEq.getCenterFreq(i);
                        sBandFreqHz[i] = Math.max(20, mhz / 1000);
                    }
                    if (sBandsDb == null || sBandsDb.length != n) {
                        sBandsDb = new double[n];
                    }
                }
                short[] rng = sEq.getBandLevelRange();
                if (rng != null && rng.length >= 2 && rng[1] > rng[0]) {
                    sMinMb = rng[0];
                    sMaxMb = rng[1];
                }
            }
        } catch (Throwable t) {
            sHasEq = false;
            errs.append("eq:").append(t.getMessage()).append("; ");
        }
        try {
            ensureBassLocked();
            sHasBass = (sBass != null);
        } catch (Throwable t) {
            sHasBass = false;
            errs.append("bass:").append(t.getMessage()).append("; ");
        }
        try {
            ensureLoudLocked();
            sHasLoud = (sLoud != null);
        } catch (Throwable t) {
            sHasLoud = false;
            errs.append("loud:").append(t.getMessage()).append("; ");
        }
        sLastErr = errs.toString().trim();
    }

    private static void ensureEqLocked() {
        if (sEq == null) {
            sEq = new Equalizer(0, 0);
        }
    }

    private static void ensureBassLocked() {
        if (sBass == null) {
            sBass = new BassBoost(0, 0);
        }
    }

    private static void ensureLoudLocked() {
        if (sLoud == null) {
            sLoud = new LoudnessEnhancer(0);
        }
    }

    private static void releaseAllLocked() {
        if (sEq != null) {
            try { sEq.release(); } catch (Throwable ignored) {}
            sEq = null;
        }
        if (sBass != null) {
            try { sBass.release(); } catch (Throwable ignored) {}
            sBass = null;
        }
        if (sLoud != null) {
            try { sLoud.release(); } catch (Throwable ignored) {}
            sLoud = null;
        }
    }

    private static void applyAllLocked() {
        StringBuilder errs = new StringBuilder();
        // 1. Equalizer
        try {
            if (sEq == null) ensureEqLocked();
            if (sEq != null) {
                sHasEq = true;
                for (short i = 0; i < sBandCount; i++) {
                    double db = (i < sBandsDb.length) ? sBandsDb[i] : 0.0;
                    int mb = (int) Math.round(db * 100.0);
                    if (mb < sMinMb) mb = sMinMb;
                    if (mb > sMaxMb) mb = sMaxMb;
                    sEq.setBandLevel(i, (short) mb);
                }
                sEq.setEnabled(sEnabled);
            }
        } catch (Throwable t) {
            // AudioFlinger 可能重启过，释放重建再试一次
            try {
                if (sEq != null) { try { sEq.release(); } catch (Throwable ignored) {} sEq = null; }
                ensureEqLocked();
                if (sEq != null) {
                    sHasEq = true;
                    for (short i = 0; i < sBandCount; i++) {
                        double db = (i < sBandsDb.length) ? sBandsDb[i] : 0.0;
                        int mb = (int) Math.round(db * 100.0);
                        if (mb < sMinMb) mb = sMinMb;
                        if (mb > sMaxMb) mb = sMaxMb;
                        sEq.setBandLevel(i, (short) mb);
                    }
                    sEq.setEnabled(sEnabled);
                }
            } catch (Throwable t2) {
                sHasEq = false;
                errs.append("eq:").append(t2.getMessage()).append("; ");
            }
        }

        // 2. Dynamic Bass Boost
        try {
            if (sBass == null) ensureBassLocked();
            if (sBass != null) {
                sHasBass = true;
                int str = clampInt(sBassPct * 10, 0, 1000);
                if (sBass.getStrengthSupported()) {
                    sBass.setStrength((short) str);
                }
                sBass.setEnabled(sEnabled && str > 0);
            }
        } catch (Throwable t) {
            try {
                if (sBass != null) { try { sBass.release(); } catch (Throwable ignored) {} sBass = null; }
                ensureBassLocked();
                if (sBass != null) {
                    sHasBass = true;
                    int str = clampInt(sBassPct * 10, 0, 1000);
                    if (sBass.getStrengthSupported()) {
                        sBass.setStrength((short) str);
                    }
                    sBass.setEnabled(sEnabled && str > 0);
                }
            } catch (Throwable t2) {
                sHasBass = false;
                errs.append("bass:").append(t2.getMessage()).append("; ");
            }
        }

        // 3. Loudness Enhancer
        try {
            if (sLoud == null) ensureLoudLocked();
            if (sLoud != null) {
                sHasLoud = true;
                int gainMb = clampInt((int) Math.round(sLoudnessDb * 100.0), 0, 1000);
                sLoud.setTargetGain(gainMb);
                sLoud.setEnabled(sEnabled && gainMb > 0);
            }
        } catch (Throwable t) {
            try {
                if (sLoud != null) { try { sLoud.release(); } catch (Throwable ignored) {} sLoud = null; }
                ensureLoudLocked();
                if (sLoud != null) {
                    sHasLoud = true;
                    int gainMb = clampInt((int) Math.round(sLoudnessDb * 100.0), 0, 1000);
                    sLoud.setTargetGain(gainMb);
                    sLoud.setEnabled(sEnabled && gainMb > 0);
                }
            } catch (Throwable t2) {
                sHasLoud = false;
                errs.append("loud:").append(t2.getMessage()).append("; ");
            }
        }
        sLastErr = errs.toString().trim();
    }

    private static PresetDef findPreset(String id) {
        if (id == null) return null;
        String k = id.trim().toLowerCase(Locale.US);
        for (int i = 0; i < PRESETS.length; i++) {
            if (PRESETS[i].id.equals(k)) return PRESETS[i];
        }
        return null;
    }

    private static void applyPresetCurveLocked(double[] curve5) {
        sBandsDb = new double[sBandCount];
        if (sBandCount == 5) {
            for (int i = 0; i < 5; i++) {
                sBandsDb[i] = clampDb(curve5[i]);
            }
            return;
        }
        // 非 5 段设备按中心频率做对数线性插值
        for (int i = 0; i < sBandCount; i++) {
            double f = sBandFreqHz[i];
            if (f <= DEF_FREQS_HZ[0]) {
                sBandsDb[i] = clampDb(curve5[0]);
            } else if (f >= DEF_FREQS_HZ[4]) {
                sBandsDb[i] = clampDb(curve5[4]);
            } else {
                for (int j = 0; j < 4; j++) {
                    if (f >= DEF_FREQS_HZ[j] && f <= DEF_FREQS_HZ[j + 1]) {
                        double r = (Math.log(f) - Math.log(DEF_FREQS_HZ[j]))
                                / (Math.log(DEF_FREQS_HZ[j + 1]) - Math.log(DEF_FREQS_HZ[j]));
                        double v = curve5[j] + (curve5[j + 1] - curve5[j]) * r;
                        sBandsDb[i] = clampDb(Math.round(v * 2.0) / 2.0);
                        break;
                    }
                }
            }
        }
    }

    public static synchronized JSONObject update(JSONObject req) {
        try {
            if (req != null) {
                if (req.optBoolean("reset", false)) {
                    PresetDef off = PRESETS[0];
                    sEnabled = false;
                    sPreset = off.id;
                    applyPresetCurveLocked(off.curve5);
                    sBassPct = 0;
                    sLoudnessDb = 0.0;
                } else {
                    boolean presetApplied = false;
                    if (req.has("preset")) {
                        String pid = req.optString("preset", "").trim();
                        PresetDef pd = findPreset(pid);
                        if (pd != null) {
                            sPreset = pd.id;
                            sEnabled = req.has("enabled") ? req.optBoolean("enabled", pd.enabled) : pd.enabled;
                            applyPresetCurveLocked(pd.curve5);
                            sBassPct = pd.bassPct;
                            sLoudnessDb = pd.loudnessDb;
                            presetApplied = true;
                        }
                    }
                    if (!presetApplied && req.has("enabled")) {
                        sEnabled = req.optBoolean("enabled", sEnabled);
                        if (!sEnabled) {
                            // 保留当前曲线，但总开关关闭
                        } else if ("off".equals(sPreset)) {
                            // 从原声直通打开总开关时，如果曲线全 0 且低音/响度为 0，自动切到「类杜比饱满」让用户立刻听出效果
                            boolean allZero = (sBassPct == 0 && sLoudnessDb <= 0.05);
                            if (allZero) {
                                for (int i = 0; i < sBandsDb.length; i++) {
                                    if (Math.abs(sBandsDb[i]) > 0.05) { allZero = false; break; }
                                }
                            }
                            if (allZero) {
                                PresetDef dp = PRESETS[1];
                                sPreset = dp.id;
                                applyPresetCurveLocked(dp.curve5);
                                sBassPct = dp.bassPct;
                                sLoudnessDb = dp.loudnessDb;
                            } else {
                                sPreset = "custom";
                            }
                        }
                    }
                    boolean manualEdit = false;
                    if (req.has("bands")) {
                        JSONArray arr = req.optJSONArray("bands");
                        if (arr != null && arr.length() > 0) {
                            int n = Math.min(arr.length(), sBandCount);
                            for (int i = 0; i < n; i++) {
                                sBandsDb[i] = clampDb(arr.optDouble(i, sBandsDb[i]));
                            }
                            manualEdit = true;
                        }
                    }
                    if (req.has("bandIdx") && req.has("bandDb")) {
                        int idx = req.optInt("bandIdx", -1);
                        if (idx >= 0 && idx < sBandCount) {
                            sBandsDb[idx] = clampDb(req.optDouble("bandDb", 0.0));
                            manualEdit = true;
                        }
                    }
                    if (req.has("bassPct")) {
                        sBassPct = clampInt(req.optInt("bassPct", sBassPct), 0, 100);
                        manualEdit = true;
                    }
                    if (req.has("loudnessDb")) {
                        sLoudnessDb = clampDouble(req.optDouble("loudnessDb", sLoudnessDb), 0.0, 10.0);
                        manualEdit = true;
                    }
                    if (manualEdit && !presetApplied) {
                        sPreset = "custom";
                        if (!req.has("enabled")) {
                            sEnabled = true;
                        }
                    }
                }
                applyAllLocked();
                saveConfigLocked();
            }
        } catch (Throwable t) {
            sLastErr = String.valueOf(t.getMessage());
        }
        return stateJson();
    }

    public static synchronized JSONObject stateJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", true);
            o.put("enabled", sEnabled);
            o.put("preset", sPreset);
            o.put("minDb", Math.max(-12.0, sMinMb / 100.0));
            o.put("maxDb", Math.min(12.0, sMaxMb / 100.0));
            o.put("hwMinDb", sMinMb / 100.0);
            o.put("hwMaxDb", sMaxMb / 100.0);
            o.put("bassPct", sBassPct);
            o.put("loudnessDb", Math.round(sLoudnessDb * 10.0) / 10.0);

            JSONArray bands = new JSONArray();
            for (int i = 0; i < sBandCount; i++) {
                JSONObject b = new JSONObject();
                b.put("idx", i);
                b.put("freqHz", sBandFreqHz[i]);
                b.put("label", fmtFreq(sBandFreqHz[i]));
                b.put("db", Math.round(sBandsDb[i] * 10.0) / 10.0);
                bands.put(b);
            }
            o.put("bands", bands);

            JSONObject sup = new JSONObject();
            sup.put("eq", sHasEq);
            sup.put("bass", sHasBass);
            sup.put("loudness", sHasLoud);
            o.put("supported", sup);

            JSONArray presets = new JSONArray();
            for (int i = 0; i < PRESETS.length; i++) {
                PresetDef pd = PRESETS[i];
                JSONObject po = new JSONObject();
                po.put("id", pd.id);
                po.put("name", pd.name);
                po.put("desc", pd.desc);
                presets.put(po);
            }
            o.put("presets", presets);

            JSONArray engs = new JSONArray();
            try {
                AudioEffect.Descriptor[] ds = AudioEffect.queryEffects();
                if (ds != null) {
                    for (int i = 0; i < ds.length; i++) {
                        AudioEffect.Descriptor d = ds[i];
                        if (d == null) continue;
                        JSONObject e = new JSONObject();
                        e.put("name", d.name != null ? d.name : "");
                        e.put("impl", d.implementor != null ? d.implementor : "");
                        e.put("mode", d.connectMode != null ? d.connectMode : "");
                        engs.put(e);
                    }
                }
            } catch (Throwable ignored) {}
            o.put("engines", engs);
            if (sLastErr != null && sLastErr.length() > 0) {
                o.put("err", sLastErr);
            }
        } catch (Throwable ignored) {}
        return o;
    }

    private static String fmtFreq(int hz) {
        if (hz >= 1000) {
            if (hz % 1000 == 0) return (hz / 1000) + "k";
            return String.format(Locale.US, "%.1fk", hz / 1000.0);
        }
        return hz + "Hz";
    }

    private static double clampDb(double db) {
        double lo = Math.max(-12.0, sMinMb / 100.0);
        double hi = Math.min(12.0, sMaxMb / 100.0);
        if (db < lo) db = lo;
        if (db > hi) db = hi;
        return Math.round(db * 2.0) / 2.0; // 0.5 dB 步进
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static double clampDouble(double v, double lo, double hi) {
        if (Double.isNaN(v)) return lo;
        if (v < lo) return lo;
        if (v > hi) return hi;
        return Math.round(v * 2.0) / 2.0;
    }

    private static File cfgFile() {
        if (sApp == null) return null;
        return new File(sApp.getFilesDir(), CFG_FILE);
    }

    private static void loadConfigLocked() {
        File f = cfgFile();
        if (f == null || !f.isFile()) return;
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            JSONObject j = new JSONObject(new String(bos.toByteArray(), "UTF-8"));
            sEnabled = j.optBoolean("enabled", false);
            sPreset = j.optString("preset", sEnabled ? "custom" : "off");
            sBassPct = clampInt(j.optInt("bassPct", 0), 0, 100);
            sLoudnessDb = clampDouble(j.optDouble("loudnessDb", 0.0), 0.0, 10.0);
            JSONArray arr = j.optJSONArray("bandsDb");
            if (arr != null && arr.length() > 0) {
                int cnt = Math.min(arr.length(), sBandCount);
                for (int i = 0; i < cnt; i++) {
                    sBandsDb[i] = clampDb(arr.optDouble(i, 0.0));
                }
            }
        } catch (Throwable t) {
            Boot.log("eq load cfg 失败: " + t);
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static void saveConfigLocked() {
        File f = cfgFile();
        if (f == null) return;
        FileOutputStream out = null;
        try {
            JSONObject j = new JSONObject();
            j.put("enabled", sEnabled);
            j.put("preset", sPreset);
            j.put("bassPct", sBassPct);
            j.put("loudnessDb", sLoudnessDb);
            JSONArray arr = new JSONArray();
            for (int i = 0; i < sBandCount; i++) {
                arr.put(sBandsDb[i]);
            }
            j.put("bandsDb", arr);
            out = new FileOutputStream(f);
            out.write(j.toString().getBytes("UTF-8"));
            out.flush();
        } catch (Throwable t) {
            Boot.log("eq save cfg 失败: " + t);
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) {}
        }
    }
}
