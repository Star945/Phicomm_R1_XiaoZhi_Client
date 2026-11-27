package cn.workbuddy.r1web;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;

import com.phicomm.speaker.player.helpers.SPHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * R1 进阶玩法引擎（跑在 player 主进程，不依赖手机保活）：
 *   1. 助眠渐弱定时 + 夜灯同步渐暗熄灭（熄灭后自动恢复原音量，次日不静音）
 *   2. 日出渐亮唤醒闹钟（闹铃前 N 分钟底环 RGB 从暗红→暖橙→金黄→柔白平滑渐亮 + 10 秒实机预览）
 *   3. 专辑封面主色提取（服务端无 CORS 限制 + LRU 缓存，驱动底环 15 颗 RGB 联动）
 *   4. 局域网扫码点歌台状态（实时顶歌投票 + 全屏弹幕留言板）
 */
public final class Extras {

    private static final String K_SR_ON   = "r1_sunrise_on";
    private static final String K_SR_MIN  = "r1_sunrise_min";
    private static final String K_SR_LUMA = "r1_sunrise_luma";

    private static volatile boolean sStarted = false;

    /* ---- 1. 助眠渐弱定时 ---- */
    private static final Object SLEEP_LK = new Object();
    private static volatile long sSleepEndMs = 0L;
    private static volatile long sSleepTotalMs = 0L;
    private static volatile long sSleepFadeMs = 180000L;
    private static volatile boolean sSleepDimNight = true;
    private static volatile int sSleepStartVol = -1;
    private static volatile int sSleepStartLuma = 30;
    private static volatile boolean sSleepNightWasOn = false;
    private static volatile int sSleepLastVol = -1;
    private static volatile int sSleepLastLuma = -1;

    /* ---- 2. 日出渐亮闹钟 ---- */
    private static final Object SR_LK = new Object();
    private static volatile boolean sSrLoaded = false;
    private static volatile boolean sSrOn = false;
    private static volatile int sSrMins = 10;
    private static volatile int sSrMaxLuma = 55;
    private static volatile boolean sSrActive = false;
    private static volatile boolean sSrPreviewing = false;
    private static volatile int sSrProg = 0;
    private static volatile String sSrTarget = "";
    private static volatile long sSrLastPollMs = 0L;
    private static volatile String sSrAlarmCache = null;
    private static volatile int sSrLastLuma = -1;
    private static volatile int sSrLastColor = -1;

    /* ---- 3. 封面主色提取 LRU 缓存 ---- */
    private static final Object PIC_LK = new Object();
    private static final Map<String, String> sPicCache =
            new LinkedHashMap<String, String>(48, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > 40;
                }
            };

    /* ---- 4. 局域网派对点歌台（投票 + 弹幕） ---- */
    private static final Object PARTY_LK = new Object();
    private static final Map<String, Integer> sPartyVotes = new ConcurrentHashMap<String, Integer>();
    private static final List<JSONObject> sPartyMsgs = new ArrayList<JSONObject>();
    private static long sPartyMsgSeq = 1L;

    private Extras() {
    }

    public static synchronized void start(Context c) {
        if (sStarted) {
            return;
        }
        sStarted = true;
        loadSunrise();
        Thread t = new Thread(new Runnable() {
            public void run() {
                loop();
            }
        }, "r1web-extras");
        t.setDaemon(true);
        t.start();
    }

    private static void loop() {
        while (true) {
            try {
                boolean sleepOn = tickSleep();
                tickSunrise();
                Thread.sleep(sleepOn ? 1000L : 4000L);
            } catch (Throwable t) {
                try {
                    Thread.sleep(4000L);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /* =====================================================================
       1. 助眠渐弱定时 + 夜灯同步渐暗
       ===================================================================== */

    public static String sleepStart(int mins, boolean dimNight) {
        if (mins < 1) mins = 1;
        if (mins > 180) mins = 180;
        long now = System.currentTimeMillis();
        long totalMs = mins * 60000L;
        int curVol = PCtl.vol();
        if (curVol <= 0) curVol = 3;
        int[] ncfg = Amb.nightCfg();
        synchronized (SLEEP_LK) {
            sSleepStartVol = curVol;
            sSleepLastVol = curVol;
            sSleepNightWasOn = (ncfg[0] == 1);
            sSleepStartLuma = Math.max(5, ncfg[2]);
            sSleepLastLuma = sSleepStartLuma;
            sSleepDimNight = dimNight;
            sSleepTotalMs = totalMs;
            sSleepFadeMs = Math.min(totalMs, 180000L);
            sSleepEndMs = now + totalMs;
        }
        WebSrv.ssePush();
        return "助眠定时已设 " + mins + " 分钟"
                + (dimNight ? "（末尾渐弱音量并渐暗熄灭夜灯）" : "（末尾渐弱音量后暂停）");
    }

    public static String sleepCancel() {
        int restoreVol = -1;
        boolean hadFade = false;
        synchronized (SLEEP_LK) {
            if (sSleepEndMs <= 0L) {
                return "当前无助眠定时";
            }
            hadFade = (sSleepLastVol >= 0 && sSleepStartVol > 0 && sSleepLastVol < sSleepStartVol);
            restoreVol = sSleepStartVol;
            sSleepEndMs = 0L;
            sSleepTotalMs = 0L;
            sSleepLastVol = -1;
            sSleepLastLuma = -1;
        }
        if (hadFade && restoreVol > 0) {
            try {
                PCtl.setVol(restoreVol);
            } catch (Throwable ignored) {
            }
        }
        WebSrv.ssePush();
        return "已取消助眠定时";
    }

    private static boolean tickSleep() {
        long endMs, fadeMs;
        boolean dimNight, nightWasOn;
        int startVol, startLuma, lastVol, lastLuma;
        synchronized (SLEEP_LK) {
            endMs = sSleepEndMs;
            if (endMs <= 0L) {
                return false;
            }
            fadeMs = sSleepFadeMs;
            dimNight = sSleepDimNight;
            nightWasOn = sSleepNightWasOn;
            startVol = sSleepStartVol;
            startLuma = sSleepStartLuma;
            lastVol = sSleepLastVol;
            lastLuma = sSleepLastLuma;
        }
        long now = System.currentTimeMillis();
        long rem = endMs - now;
        if (rem <= 0L) {
            synchronized (SLEEP_LK) {
                sSleepEndMs = 0L;
                sSleepTotalMs = 0L;
                sSleepLastVol = -1;
                sSleepLastLuma = -1;
            }
            try {
                PCtl.pause();
                DevCtl.usrIntent(true);
            } catch (Throwable t) {
                Boot.log("sleep pause err: " + t);
            }
            if (dimNight) {
                try {
                    Amb.nightPower(false);
                    if (DevCtl.alive()) {
                        Proxy.post("/api/act", "op=night&v=off", 3000);
                    }
                } catch (Throwable ignored) {
                }
            }
            final int rv = startVol;
            if (rv > 0) {
                new Thread(new Runnable() {
                    public void run() {
                        try {
                            Thread.sleep(1500L);
                            PCtl.setVol(rv);
                        } catch (Throwable ignored) {
                        }
                    }
                }, "r1-sleep-vol").start();
            }
            WebSrv.ssePush();
            Boot.log("助眠定时到期：已暂停并恢复音量=" + rv);
            return false;
        }
        if (rem <= fadeMs && fadeMs > 0L) {
            float ratio = (float) rem / (float) fadeMs;
            int tv = Math.max(0, Math.round(startVol * ratio));
            if (tv != lastVol) {
                try {
                    PCtl.setVol(tv);
                    synchronized (SLEEP_LK) {
                        sSleepLastVol = tv;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (dimNight && nightWasOn && Amb.nightAmbOn()) {
                int tl = Math.max(2, Math.round(startLuma * ratio));
                if (tl != lastLuma) {
                    try {
                        Amb.nightLuma(tl);
                        synchronized (SLEEP_LK) {
                            sSleepLastLuma = tl;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return true;
    }

    public static JSONObject sleepJson() {
        JSONObject o = new JSONObject();
        try {
            long endMs, totalMs;
            boolean dimNight;
            synchronized (SLEEP_LK) {
                endMs = sSleepEndMs;
                totalMs = sSleepTotalMs;
                dimNight = sSleepDimNight;
            }
            long rem = endMs > 0L ? Math.max(0L, (endMs - System.currentTimeMillis() + 999L) / 1000L) : 0L;
            o.put("active", endMs > 0L && rem > 0L);
            o.put("remSec", rem);
            o.put("totalSec", totalMs / 1000L);
            o.put("dimNight", dimNight);
        } catch (Throwable ignored) {
        }
        return o;
    }

    /* =====================================================================
       2. 日出渐亮唤醒闹钟
       ===================================================================== */

    private static void loadSunrise() {
        if (sSrLoaded || Boot.app == null) {
            return;
        }
        synchronized (SR_LK) {
            if (sSrLoaded) return;
            try {
                sSrOn = SPHelper.getIntValue(Boot.app, K_SR_ON, 0) != 0;
                int m = SPHelper.getIntValue(Boot.app, K_SR_MIN, 10);
                sSrMins = (m >= 3 && m <= 30) ? m : 10;
                int l = SPHelper.getIntValue(Boot.app, K_SR_LUMA, 55);
                sSrMaxLuma = (l >= 15 && l <= 60) ? l : 55;
            } catch (Throwable ignored) {
            }
            sSrLoaded = true;
        }
    }

    private static void saveSunrise() {
        if (Boot.app == null) return;
        try {
            SPHelper.setIntValue(Boot.app, K_SR_ON, sSrOn ? 1 : 0);
            SPHelper.setIntValue(Boot.app, K_SR_MIN, sSrMins);
            SPHelper.setIntValue(Boot.app, K_SR_LUMA, sSrMaxLuma);
        } catch (Throwable ignored) {
        }
    }

    public static String sunriseCmd(String v) {
        loadSunrise();
        if (v == null) v = "state";
        v = v.trim();
        if ("on".equals(v) || "1".equals(v)) {
            sSrOn = true;
            sSrLastPollMs = 0L;
            saveSunrise();
            WebSrv.ssePush();
            return "日出渐亮闹钟已开启（提前 " + sSrMins + " 分钟渐亮至 " + sSrMaxLuma + "%）";
        }
        if ("off".equals(v) || "0".equals(v)) {
            sSrOn = false;
            sSrActive = false;
            sSrProg = 0;
            saveSunrise();
            WebSrv.ssePush();
            return "日出渐亮闹钟已关闭";
        }
        if (v.startsWith("mins:")) {
            int m = Integer.parseInt(v.substring(5).trim());
            sSrMins = Math.max(3, Math.min(30, m));
            saveSunrise();
            WebSrv.ssePush();
            return "日出提前时长已设 " + sSrMins + " 分钟";
        }
        if (v.startsWith("luma:")) {
            int l = Integer.parseInt(v.substring(5).trim());
            sSrMaxLuma = Math.max(15, Math.min(60, l));
            saveSunrise();
            WebSrv.ssePush();
            return "日出目标亮度已设 " + sSrMaxLuma + "%";
        }
        if ("preview".equals(v)) {
            return startSunrisePreview();
        }
        return "日出渐亮：" + (sSrOn ? "开" : "关") + " 提前 " + sSrMins + " 分钟 目标亮度 " + sSrMaxLuma + "%";
    }

    /** 4 段真实日出渐变曲线：深暮红 → 暖曦橙 → 晨曦金 → 柔日光白 */
    private static int sunriseRgb(float p) {
        if (p < 0f) p = 0f;
        if (p > 1f) p = 1f;
        int[][] stops = {
                {255, 46, 0},
                {255, 123, 20},
                {255, 196, 82},
                {255, 241, 204}
        };
        float[] pos = {0.0f, 0.35f, 0.70f, 1.0f};
        int seg = 0;
        while (seg < pos.length - 2 && p > pos[seg + 1]) {
            seg++;
        }
        float span = pos[seg + 1] - pos[seg];
        float t = span > 0f ? (p - pos[seg]) / span : 0f;
        int r = Math.round(stops[seg][0] + (stops[seg + 1][0] - stops[seg][0]) * t);
        int g = Math.round(stops[seg][1] + (stops[seg + 1][1] - stops[seg][1]) * t);
        int b = Math.round(stops[seg][2] + (stops[seg + 1][2] - stops[seg][2]) * t);
        return ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }

    private static String startSunrisePreview() {
        if (sSrPreviewing) {
            return "正在演示日出渐亮，请稍候…";
        }
        sSrPreviewing = true;
        final int[] prev = Amb.nightCfg();
        final int targetLuma = sSrMaxLuma;
        WebSrv.ssePush();
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    Amb.nightPart("amb");
                    for (int i = 0; i <= 20; i++) {
                        float p = i / 20.0f;
                        int rgb = sunriseRgb(p);
                        int luma = Math.max(4, Math.round(4 + (targetLuma - 4) * p));
                        sSrProg = Math.round(p * 100);
                        Amb.nightColor(rgb);
                        Amb.nightLuma(luma);
                        if (i == 0) {
                            Amb.nightAmb(true);
                        }
                        Thread.sleep(450L);
                    }
                    Thread.sleep(1000L);
                } catch (Throwable ignored) {
                } finally {
                    try {
                        Amb.nightColor(prev[1]);
                        Amb.nightLuma(prev[2]);
                        Amb.nightPart(prev[3] == 1 ? "top" : (prev[3] == 2 ? "amb" : "both"));
                        if (prev[0] == 0) {
                            Amb.nightAmb(false);
                        }
                    } catch (Throwable ignored) {
                    }
                    sSrPreviewing = false;
                    sSrProg = 0;
                    WebSrv.ssePush();
                }
            }
        }, "r1-sunrise-prev");
        t.setDaemon(true);
        t.start();
        return "正在底环演示 10 秒日出渐亮（暗红→暖橙→晨金→柔白）";
    }

    private static void tickSunrise() {
        loadSunrise();
        if (!sSrOn || sSrPreviewing) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - sSrLastPollMs >= 25000L) {
            sSrLastPollMs = now;
            if (DevCtl.alive()) {
                String av = Proxy.get("/api/alarm", 2500);
                if (av != null && av.length() > 0) {
                    sSrAlarmCache = av;
                }
            }
        }
        String raw = sSrAlarmCache;
        if (raw == null || raw.length() == 0) {
            return;
        }
        try {
            JSONObject obj = new JSONObject(raw);
            JSONArray list = obj.optJSONArray("list");
            if (list == null || list.length() == 0) {
                sSrActive = false;
                sSrProg = 0;
                return;
            }
            Calendar cal = Calendar.getInstance();
            int nowSec = cal.get(Calendar.HOUR_OF_DAY) * 3600
                    + cal.get(Calendar.MINUTE) * 60
                    + cal.get(Calendar.SECOND);
            int dow = cal.get(Calendar.DAY_OF_WEEK); // 1=Sun..7=Sat
            int isoDay = (dow == Calendar.SUNDAY) ? 7 : (dow - 1); // 1=Mon..7=Sun
            int winSec = sSrMins * 60;

            int bestRem = Integer.MAX_VALUE;
            String bestLabel = "";
            for (int i = 0; i < list.length(); i++) {
                JSONObject it = list.optJSONObject(i);
                if (it == null || !it.optBoolean("enabled", true)) continue;
                int h = it.optInt("hour", -1);
                int m = it.optInt("min", -1);
                if (h < 0 || m < 0) continue;
                int alSec = h * 3600 + m * 60;
                int rem = alSec - nowSec;
                boolean tomorrow = false;
                if (rem <= 0) {
                    rem += 86400;
                    tomorrow = true;
                }
                if (rem > winSec) continue;
                String rep = it.optString("repeat", "daily");
                if ("weekly".equals(rep)) {
                    int checkDay = tomorrow ? (isoDay == 7 ? 1 : isoDay + 1) : isoDay;
                    JSONArray days = it.optJSONArray("days");
                    boolean match = false;
                    if (days != null) {
                        for (int k = 0; k < days.length(); k++) {
                            if (days.optInt(k, -1) == checkDay) {
                                match = true;
                                break;
                            }
                        }
                    }
                    if (!match) continue;
                }
                if (rem < bestRem) {
                    bestRem = rem;
                    bestLabel = (h < 10 ? "0" : "") + h + ":" + (m < 10 ? "0" : "") + m;
                }
            }
            if (bestRem <= winSec) {
                float p = 1.0f - ((float) bestRem / (float) winSec);
                int rgb = sunriseRgb(p);
                int luma = Math.max(4, Math.round(4 + (sSrMaxLuma - 4) * p));
                boolean first = !sSrActive;
                sSrActive = true;
                sSrProg = Math.round(p * 100);
                sSrTarget = bestLabel;
                if (first || Math.abs(luma - sSrLastLuma) >= 2 || rgb != sSrLastColor) {
                    sSrLastLuma = luma;
                    sSrLastColor = rgb;
                    if (first) {
                        Amb.nightPart("amb");
                    }
                    Amb.nightColor(rgb);
                    Amb.nightLuma(luma);
                    if (first || !Amb.nightAmbOn()) {
                        Amb.nightAmb(true);
                    }
                }
            } else if (sSrActive) {
                sSrActive = false;
                sSrProg = 0;
                sSrTarget = "";
                sSrLastLuma = -1;
                sSrLastColor = -1;
            }
        } catch (Throwable ignored) {
        }
    }

    public static JSONObject sunriseJson() {
        loadSunrise();
        JSONObject o = new JSONObject();
        try {
            o.put("on", sSrOn);
            o.put("mins", sSrMins);
            o.put("maxLuma", sSrMaxLuma);
            o.put("active", sSrActive);
            o.put("previewing", sSrPreviewing);
            o.put("progress", sSrProg);
            o.put("target", sSrTarget);
        } catch (Throwable ignored) {
        }
        return o;
    }

    /* =====================================================================
       3. 专辑封面主色提取（服务端无 CORS 限制）
       ===================================================================== */

    public static String extractCoverHex(String url) {
        if (url == null) return null;
        url = url.trim();
        if (!(url.startsWith("http://") || url.startsWith("https://"))) {
            return null;
        }
        synchronized (PIC_LK) {
            String hit = sPicCache.get(url);
            if (hit != null) return hit;
        }
        HttpURLConnection conn = null;
        Bitmap raw = null;
        Bitmap small = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(3500);
            conn.setReadTimeout(3500);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            if (conn.getResponseCode() >= 400) return null;
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n, total = 0;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                total += n;
                if (total > 512 * 1024) break;
            }
            in.close();
            byte[] data = bos.toByteArray();
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, opt);
            int maxDim = Math.max(opt.outWidth, opt.outHeight);
            int sample = 1;
            while (maxDim / sample > 96) sample *= 2;
            opt.inJustDecodeBounds = false;
            opt.inSampleSize = sample;
            opt.inPreferredConfig = Bitmap.Config.RGB_565;
            raw = BitmapFactory.decodeByteArray(data, 0, data.length, opt);
            if (raw == null) return null;
            small = Bitmap.createScaledBitmap(raw, 24, 24, true);

            float[] bWeight = new float[18];
            float[] bR = new float[18], bG = new float[18], bB = new float[18];
            float[] hsv = new float[3];
            float allR = 0, allG = 0, allB = 0, allN = 0;
            for (int y = 0; y < 24; y++) {
                for (int x = 0; x < 24; x++) {
                    int px = small.getPixel(x, y);
                    int r = Color.red(px), g = Color.green(px), b = Color.blue(px);
                    allR += r; allG += g; allB += b; allN++;
                    Color.RGBToHSV(r, g, b, hsv);
                    if (hsv[1] < 0.22f || hsv[2] < 0.18f || hsv[2] > 0.96f) continue;
                    int bi = ((int) (hsv[0] / 20f)) % 18;
                    if (bi < 0) bi += 18;
                    float w = (hsv[1] * hsv[1]) * (0.4f + 0.6f * hsv[2]);
                    bWeight[bi] += w;
                    bR[bi] += r * w;
                    bG[bi] += g * w;
                    bB[bi] += b * w;
                }
            }
            int best = -1;
            float bestW = 0f;
            for (int i = 0; i < 18; i++) {
                if (bWeight[i] > bestW) {
                    bestW = bWeight[i];
                    best = i;
                }
            }
            int fr, fg, fb;
            if (best >= 0 && bestW > 0.2f) {
                fr = Math.round(bR[best] / bestW);
                fg = Math.round(bG[best] / bestW);
                fb = Math.round(bB[best] / bestW);
            } else if (allN > 0) {
                fr = Math.round(allR / allN);
                fg = Math.round(allG / allN);
                fb = Math.round(allB / allN);
            } else {
                return null;
            }
            Color.RGBToHSV(fr, fg, fb, hsv);
            if (hsv[1] > 0.12f) {
                hsv[1] = Math.max(0.68f, Math.min(0.95f, hsv[1] * 1.15f));
                hsv[2] = Math.max(0.74f, Math.min(0.94f, hsv[2] * 1.10f));
                int boosted = Color.HSVToColor(hsv);
                fr = Color.red(boosted);
                fg = Color.green(boosted);
                fb = Color.blue(boosted);
            }
            String hex = String.format("#%02X%02X%02X", fr & 0xFF, fg & 0xFF, fb & 0xFF);
            synchronized (PIC_LK) {
                sPicCache.put(url, hex);
            }
            return hex;
        } catch (Throwable t) {
            return null;
        } finally {
            if (small != null && small != raw) small.recycle();
            if (raw != null) raw.recycle();
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    /* =====================================================================
       4. 局域网派对扫码点歌台（投票 + 弹幕）
       ===================================================================== */

    public static int partyVote(String key) {
        if (key == null) return 0;
        key = key.trim();
        if (key.length() == 0) return 0;
        if (key.length() > 120) key = key.substring(0, 120);
        int next;
        synchronized (PARTY_LK) {
            Integer cur = sPartyVotes.get(key);
            next = (cur == null ? 0 : cur.intValue()) + 1;
            sPartyVotes.put(key, Integer.valueOf(next));
        }
        WebSrv.ssePush();
        return next;
    }

    public static String partySay(String nick, String text) {
        if (text == null) return "内容不能为空";
        text = text.trim();
        if (text.length() == 0) return "内容不能为空";
        if (text.length() > 60) text = text.substring(0, 60);
        if (nick == null || nick.trim().length() == 0) nick = "好友";
        nick = nick.trim();
        if (nick.length() > 12) nick = nick.substring(0, 12);
        try {
            JSONObject m = new JSONObject();
            synchronized (PARTY_LK) {
                m.put("id", sPartyMsgSeq++);
                m.put("nick", nick);
                m.put("text", text);
                m.put("ts", System.currentTimeMillis());
                sPartyMsgs.add(m);
                while (sPartyMsgs.size() > 20) {
                    sPartyMsgs.remove(0);
                }
            }
            WebSrv.ssePush();
            return "已发送弹幕：" + text;
        } catch (Throwable t) {
            return "发送失败";
        }
    }

    public static String partyClear() {
        synchronized (PARTY_LK) {
            sPartyVotes.clear();
            sPartyMsgs.clear();
        }
        WebSrv.ssePush();
        return "已清空派对顶歌与弹幕";
    }

    public static JSONObject partyJson() {
        JSONObject o = new JSONObject();
        try {
            JSONObject votes = new JSONObject();
            JSONArray msgs = new JSONArray();
            synchronized (PARTY_LK) {
                Iterator<Map.Entry<String, Integer>> it = sPartyVotes.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, Integer> e = it.next();
                    votes.put(e.getKey(), e.getValue().intValue());
                }
                for (int i = 0; i < sPartyMsgs.size(); i++) {
                    msgs.put(sPartyMsgs.get(i));
                }
            }
            o.put("votes", votes);
            o.put("msgs", msgs);
        } catch (Throwable ignored) {
        }
        return o;
    }
}
