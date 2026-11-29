package cn.workbuddy.r1web;

import android.content.Context;

import com.phicomm.speaker.player.model.PlaySong;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * R1 音箱端统一内容拓展引擎（常驻 player 进程，同时服务语音 MCP、PC 控制台 / 与移动端 /m）：
 *   1. 网易云深度发现（直连局域网 NeteaseCloudMusicApi :3000，支持 VIP 登录态 + 不可播时自动回落 lxserver）
 *      - 每日推荐 / 私人 FM / 官方榜单 / 精品歌单 / 搜歌 / 惰性取链代理 /r/ne
 *   2. 播客频道（Apple iTunes 官方搜索 + 标准 RSS 单集解析 + 音箱本地持久化订阅）
 *   3. 每日音频新闻简报（NHK 华语新闻 / BBC Global News / 中文财经科技新闻 RSS / 自定义 RSS）
 *   4. 助眠白噪音 & 自定义直播流（内置高可用 SomaFM 助眠/轻音乐/Lo-Fi 流 + 自定义增删 + 一键联动助眠渐弱）
 */
public final class ContentSvc {

    private static final String FILE_NAME = "r1_content_cfg.json";
    private static final Object CFG_LK = new Object();
    private static final int MAX_HTTP_BYTES = 1536 * 1024;

    private static volatile boolean sLoaded = false;
    private static String sNeBase = "";
    private static String sNeCookie = "";
    private static String sNeLevel = "exhigh";
    private static String sNewsSource = "nhk_zh";
    private static String sNewsCustom = "";
    private static JSONArray sSubs = new JSONArray();
    private static JSONArray sAmbients = new JSONArray();

    /* 内置精选高可用白噪音 / 氛围流（HTTPS 直连稳、24h 不掉线） */
    private static final String[][] BUILTIN_AMBIENTS = new String[][] {
            { "深空助眠 · Drone Zone", "https://ice2.somafm.com/dronezone-128-mp3", "助眠" },
            { "微光冥想 · Deep Space One", "https://ice2.somafm.com/deepspaceone-128-mp3", "助眠" },
            { "轻盈律动 · Groove Salad", "https://ice2.somafm.com/groovesalad-128-mp3", "专注" },
            { "经典氛围 · Groove Classic", "https://ice2.somafm.com/gsclassic-128-mp3", "专注" },
            { "雨夜爵士 · Sonic Universe", "https://ice2.somafm.com/sonicuniverse-128-mp3", "氛围" },
            { "Lo-Fi 节拍 · Beat Blender", "https://ice2.somafm.com/beatblender-128-mp3", "Lo-Fi" },
            { "星际专注 · Vaporwaves", "https://ice2.somafm.com/vaporwaves-128-mp3", "专注" },
            { "原声民谣 · Folk Forward", "https://ice2.somafm.com/folkfwd-128-mp3", "轻音乐" }
    };

    /* 内置每日音频新闻源（全部采用官方开放 RSS，免爬虫、长期可用） */
    private static final String[][] NEWS_SOURCES = new String[][] {
            { "nhk_zh", "NHK 华语新闻", "https://www3.nhk.or.jp/rj/podcast/rss/chinese.xml" },
            { "bbc", "BBC Global News", "https://podcasts.files.bbci.co.uk/p02nq0gn.rss" },
            { "nhk_en", "NHK English News", "https://www3.nhk.or.jp/rj/podcast/rss/english.xml" },
            { "npr", "NPR News Now", "https://feeds.npr.org/500005/podcast.xml" }
    };

    private static final Pattern P_ITEM = Pattern.compile("<item\\b[^>]*>([\\s\\S]*?)</item>", Pattern.CASE_INSENSITIVE);
    private static final Pattern P_ENC_URL = Pattern.compile("<enclosure\\b[^>]*?\\burl\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern P_MEDIA_URL = Pattern.compile("<media:content\\b[^>]*?\\burl\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern P_ITUNES_IMG = Pattern.compile("<itunes:image\\b[^>]*?\\bhref\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern P_TAG_STRIP = Pattern.compile("<[^>]+>");

    private ContentSvc() {
    }

    public static void init(Context c) {
        ensureLoaded();
    }

    private static File cfgFile() {
        Context c = Boot.app;
        if (c == null) return null;
        return new File(c.getFilesDir(), FILE_NAME);
    }

    private static void ensureLoaded() {
        if (sLoaded) return;
        synchronized (CFG_LK) {
            if (sLoaded) return;
            sLoaded = true;
            try {
                File f = cfgFile();
                if (f != null && f.isFile()) {
                    String raw = readTextFile(f);
                    if (raw.length() > 0) {
                        JSONObject o = new JSONObject(raw);
                        sNeBase = normBase(o.optString("neBase", ""));
                        sNeCookie = normCookie(o.optString("neCookie", ""));
                        sNeLevel = normLevel(o.optString("neLevel", "exhigh"));
                        sNewsSource = normNewsSrc(o.optString("newsSource", "nhk_zh"));
                        sNewsCustom = o.optString("newsCustom", "").trim();
                        JSONArray subs = o.optJSONArray("subs");
                        if (subs != null) sSubs = subs;
                        JSONArray ambs = o.optJSONArray("ambients");
                        if (ambs != null) sAmbients = ambs;
                    }
                }
            } catch (Throwable t) {
                Boot.log("ContentSvc load: " + t);
            }
        }
    }

    private static void saveCfgLocked() {
        try {
            File f = cfgFile();
            if (f == null) return;
            JSONObject o = new JSONObject();
            o.put("neBase", sNeBase);
            o.put("neCookie", sNeCookie);
            o.put("neLevel", sNeLevel);
            o.put("newsSource", sNewsSource);
            o.put("newsCustom", sNewsCustom);
            o.put("subs", sSubs);
            o.put("ambients", sAmbients);
            File tmp = new File(f.getParentFile(), FILE_NAME + ".tmp");
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                fos.write(o.toString().getBytes("UTF-8"));
            } finally {
                fos.close();
            }
            tmp.renameTo(f);
        } catch (Throwable t) {
            Boot.log("ContentSvc save: " + t);
        }
    }

    private static String normBase(String s) {
        if (s == null) return "";
        s = s.trim();
        if (s.length() == 0 || "off".equalsIgnoreCase(s)) return "";
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://" + s;
        int h = s.indexOf('#');
        if (h >= 0) s = s.substring(0, h);
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        /* 若用户直接从浏览器粘贴了 /index.html 或 /qrlogin.html，自动裁回根地址 */
        int schemeEnd = s.indexOf("://");
        int firstSlash = (schemeEnd >= 0) ? s.indexOf('/', schemeEnd + 3) : -1;
        if (firstSlash >= 0) {
            String tail = s.substring(firstSlash).toLowerCase(Locale.US);
            if (tail.endsWith(".html") || tail.endsWith(".htm") || tail.equals("/login/status") || tail.equals("/toplist")) {
                s = s.substring(0, firstSlash);
            }
        }
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private static String normCookie(String s) {
        if (s == null) return "";
        s = s.replace('\r', ' ').replace('\n', ' ').trim();
        if (s.length() == 0) return "";
        if (s.toLowerCase(Locale.US).startsWith("cookie:")) {
            s = s.substring(7).trim();
        }
        if (s.length() >= 2 && ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'")))) {
            s = s.substring(1, s.length() - 1).trim();
        }
        if (s.length() > 0 && s.indexOf('=') < 0) {
            s = "MUSIC_U=" + s;
        }
        return s;
    }

    private static String normLevel(String s) {
        if (s == null) return "exhigh";
        s = s.trim().toLowerCase(Locale.US);
        if ("standard".equals(s) || "higher".equals(s) || "exhigh".equals(s)
                || "lossless".equals(s) || "hires".equals(s)) {
            return s;
        }
        return "exhigh";
    }

    private static String normNewsSrc(String s) {
        if (s == null || s.trim().length() == 0) return "nhk_zh";
        s = s.trim().toLowerCase(Locale.US);
        if ("custom".equals(s)) return "custom";
        for (int i = 0; i < NEWS_SOURCES.length; i++) {
            if (NEWS_SOURCES[i][0].equals(s)) return s;
        }
        return "nhk_zh";
    }

    /* =====================================================================
       0. 统一配置读取与保存（PC / 移动端共享）
       ===================================================================== */

    public static JSONObject configJson() {
        ensureLoaded();
        JSONObject o = new JSONObject();
        synchronized (CFG_LK) {
            try {
                o.put("ok", true);
                o.put("neBase", sNeBase);
                o.put("neHasCookie", sNeCookie.length() > 0);
                o.put("neLevel", sNeLevel);
                o.put("newsSource", sNewsSource);
                o.put("newsCustom", sNewsCustom);
                o.put("subs", new JSONArray(sSubs.toString()));
                o.put("ambients", listAmbientsLocked());
                JSONArray nsrcs = new JSONArray();
                for (int i = 0; i < NEWS_SOURCES.length; i++) {
                    JSONObject ns = new JSONObject();
                    ns.put("id", NEWS_SOURCES[i][0]);
                    ns.put("name", NEWS_SOURCES[i][1]);
                    nsrcs.put(ns);
                }
                o.put("newsSources", nsrcs);
            } catch (Throwable ignored) {
            }
        }
        return o;
    }

    public static JSONObject saveConfig(String neBase, String neCookie, String neLevel,
            String newsSource, String newsCustom, boolean clearCookie) {
        ensureLoaded();
        synchronized (CFG_LK) {
            if (neBase != null) sNeBase = normBase(neBase);
            if (clearCookie) {
                sNeCookie = "";
            } else if (neCookie != null && neCookie.trim().length() > 0) {
                sNeCookie = normCookie(neCookie);
            }
            if (neLevel != null && neLevel.trim().length() > 0) sNeLevel = normLevel(neLevel);
            if (newsSource != null && newsSource.trim().length() > 0) sNewsSource = normNewsSrc(newsSource);
            if (newsCustom != null) sNewsCustom = newsCustom.trim();
            saveCfgLocked();
        }
        JSONObject out = configJson();
        try {
            out.put("msg", "内容服务配置已保存");
        } catch (Throwable ignored) {
        }
        return out;
    }

    /* =====================================================================
       1. 网易云深度发现引擎（直连 N1 :3000 + 不可播自动回落 lxserver）
       ===================================================================== */

    private static JSONObject neGetJson(String pathAndQuery, int timeoutMs) throws Exception {
        ensureLoaded();
        String base;
        String ck;
        synchronized (CFG_LK) {
            base = sNeBase;
            ck = sNeCookie;
        }
        if (base.length() == 0) {
            throw new IllegalStateException("未配置网易云 API 地址（请先在设置中填写如 http://192.168.123.28:3000）");
        }
        String u = base + pathAndQuery;
        String raw = httpGet(u, timeoutMs, ck);
        return new JSONObject(raw);
    }

    public static JSONObject neTest() {
        JSONObject out = new JSONObject();
        ensureLoaded();
        String base;
        boolean hasCk;
        synchronized (CFG_LK) {
            base = sNeBase;
            hasCk = sNeCookie.length() > 0;
        }
        if (base.length() == 0) {
            try { out.put("ok", false); out.put("msg", "尚未填写网易云 API 地址"); } catch (Throwable ignored) {}
            return out;
        }
        String loginErr = "";
        try {
            JSONObject st = neGetJson("/login/status?timestamp=" + System.currentTimeMillis(), 8000);
            JSONObject data = st.optJSONObject("data");
            JSONObject prof = (data != null) ? data.optJSONObject("profile") : st.optJSONObject("profile");
            JSONObject acc = (data != null) ? data.optJSONObject("account") : st.optJSONObject("account");
            String nick = (prof != null) ? prof.optString("nickname", "") : "";
            int vip = (prof != null) ? prof.optInt("vipType", 0)
                    : ((acc != null) ? acc.optInt("vipType", 0) : 0);
            if (nick.length() > 0) {
                out.put("ok", true);
                out.put("nickname", nick);
                out.put("vipType", vip);
                out.put("msg", "已连通网易云 API · 账号：" + nick + (vip > 0 ? "（VIP）" : ""));
                return out;
            }
        } catch (Throwable t) {
            loginErr = errMsg(t);
        }
        /* 若 /login/status 未命中或无登录态，探测 /toplist 验证服务端本身连通性 */
        try {
            JSONObject tl = neGetJson("/toplist", 8000);
            JSONArray arr = tl.optJSONArray("list");
            if (arr != null && arr.length() > 0) {
                out.put("ok", true);
                out.put("nickname", "");
                out.put("vipType", 0);
                out.put("msg", "已连通 " + base + "（榜单共 " + arr.length() + " 个"
                        + (hasCk ? "；但当前 Cookie 未识别到 VIP 登录态，请检查 MUSIC_U"
                                 : "；api-enhanced 服务端不跨设备存 Cookie，请把浏览器的 MUSIC_U 填进上方 Cookie 框以解锁日推/FM/VIP")
                        + "）");
                return out;
            }
        } catch (Throwable t2) {
            try {
                out.put("ok", false);
                out.put("msg", "连接 " + base + " 失败（" + errMsg(t2) + (loginErr.length() > 0 ? "；login: " + loginErr : "") + "）");
            } catch (Throwable ignored) {
            }
            return out;
        }
        try {
            out.put("ok", false);
            out.put("msg", "连接 " + base + " 异常：" + loginErr);
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static JSONObject neDaily() {
        JSONObject out = new JSONObject();
        try {
            JSONObject r = neGetJson("/recommend/songs", 10000);
            JSONObject data = r.optJSONObject("data");
            JSONArray arr = (data != null) ? data.optJSONArray("dailySongs") : r.optJSONArray("recommend");
            JSONArray list = mapNeSongs(arr);
            out.put("ok", list.length() > 0);
            out.put("data", list);
            out.put("msg", list.length() > 0 ? ("共 " + list.length() + " 首每日推荐") : "未获取到每日推荐（请确认网易云 API 已登录 Cookie）");
        } catch (Throwable t) {
            fillErr(out, "拉取每日推荐失败：" + errMsg(t));
        }
        return out;
    }

    public static JSONObject neFm() {
        JSONObject out = new JSONObject();
        try {
            JSONObject r = neGetJson("/personal_fm?timestamp=" + System.currentTimeMillis(), 10000);
            JSONArray list = mapNeSongs(r.optJSONArray("data"));
            out.put("ok", list.length() > 0);
            out.put("data", list);
            out.put("msg", list.length() > 0 ? ("私人 FM " + list.length() + " 首") : "未获取到私人 FM（请确认网易云 API 已登录 Cookie）");
        } catch (Throwable t) {
            fillErr(out, "拉取私人 FM 失败：" + errMsg(t));
        }
        return out;
    }

    public static JSONObject neToplists() {
        JSONObject out = new JSONObject();
        try {
            JSONObject r = neGetJson("/toplist", 10000);
            JSONArray src = r.optJSONArray("list");
            JSONArray list = new JSONArray();
            if (src != null) {
                int n = Math.min(src.length(), 18);
                for (int i = 0; i < n; i++) {
                    JSONObject it = src.optJSONObject(i);
                    if (it == null) continue;
                    JSONObject x = new JSONObject();
                    x.put("id", String.valueOf(it.optLong("id", 0)));
                    x.put("name", it.optString("name", ""));
                    x.put("pic", httpsPic(it.optString("coverImgUrl", "")));
                    x.put("desc", it.optString("updateFrequency", ""));
                    list.put(x);
                }
            }
            out.put("ok", list.length() > 0);
            out.put("data", list);
            out.put("msg", "共 " + list.length() + " 个榜单");
        } catch (Throwable t) {
            fillErr(out, "拉取榜单失败：" + errMsg(t));
        }
        return out;
    }

    public static JSONObject nePlaylists(String q, String cat) {
        JSONObject out = new JSONObject();
        try {
            String path;
            if (q != null && q.trim().length() > 0) {
                path = "/cloudsearch?type=1000&limit=16&keywords=" + enc(q.trim());
            } else if (cat != null && cat.trim().length() > 0) {
                path = "/top/playlist?limit=16&cat=" + enc(cat.trim());
            } else {
                path = "/top/playlist/highquality?limit=16";
            }
            JSONObject r = neGetJson(path, 10000);
            JSONArray src = r.optJSONArray("playlists");
            if (src == null) {
                JSONObject res = r.optJSONObject("result");
                if (res != null) src = res.optJSONArray("playlists");
            }
            JSONArray list = new JSONArray();
            if (src != null) {
                int n = Math.min(src.length(), 20);
                for (int i = 0; i < n; i++) {
                    JSONObject it = src.optJSONObject(i);
                    if (it == null) continue;
                    JSONObject x = new JSONObject();
                    x.put("id", String.valueOf(it.optLong("id", 0)));
                    x.put("name", it.optString("name", ""));
                    x.put("pic", httpsPic(it.optString("coverImgUrl", "")));
                    x.put("count", it.optInt("trackCount", 0));
                    list.put(x);
                }
            }
            out.put("ok", true);
            out.put("data", list);
            out.put("msg", "找到 " + list.length() + " 个歌单");
        } catch (Throwable t) {
            fillErr(out, "拉取歌单失败：" + errMsg(t));
        }
        return out;
    }

    public static JSONObject nePlaylistTracks(String playlistId, int limit) {
        JSONObject out = new JSONObject();
        try {
            if (playlistId == null || playlistId.trim().length() == 0) {
                fillErr(out, "缺少歌单 ID");
                return out;
            }
            int lim = (limit > 0 && limit <= 100) ? limit : 50;
            JSONObject r = neGetJson("/playlist/track/all?id=" + enc(playlistId.trim()) + "&limit=" + lim, 12000);
            JSONArray list = mapNeSongs(r.optJSONArray("songs"));
            out.put("ok", list.length() > 0);
            out.put("data", list);
            out.put("msg", "歌单共 " + list.length() + " 首");
        } catch (Throwable t) {
            fillErr(out, "拉取歌单曲目失败：" + errMsg(t));
        }
        return out;
    }

    public static JSONObject neSearch(String q, int limit) {
        JSONObject out = new JSONObject();
        try {
            if (q == null || q.trim().length() == 0) {
                fillErr(out, "请输入搜索关键词");
                return out;
            }
            int lim = (limit > 0 && limit <= 50) ? limit : 20;
            JSONObject r = neGetJson("/cloudsearch?type=1&limit=" + lim + "&keywords=" + enc(q.trim()), 10000);
            JSONObject res = r.optJSONObject("result");
            JSONArray list = mapNeSongs(res != null ? res.optJSONArray("songs") : null);
            out.put("ok", true);
            out.put("data", list);
            out.put("msg", "搜到 " + list.length() + " 首");
        } catch (Throwable t) {
            fillErr(out, "网易云搜索失败：" + errMsg(t));
        }
        return out;
    }

    /**
     * 惰性取链（供 /r/ne?id=...&t=...&a=... 调用）：
     *   1) 先走 N1 :3000 /song/url/v1（已登录 VIP 时直接出完整高品直链）；
     *   2) 若无直链或仅返回 30s 试听（freeTrialInfo 非空），自动拿「歌名 歌手」向本机 8088 洛雪取链兜底。
     */
    public static String resolveNeAudioUrl(String id, String title, String artist) {
        String trialFallback = "";
        try {
            ensureLoaded();
            if (sNeBase.length() > 0 && id != null && id.trim().length() > 0) {
                String lv;
                synchronized (CFG_LK) {
                    lv = sNeLevel;
                }
                JSONObject r = neGetJson("/song/url/v1?id=" + enc(id.trim()) + "&level=" + enc(lv), 10000);
                JSONArray data = r.optJSONArray("data");
                if (data != null && data.length() > 0) {
                    JSONObject first = data.optJSONObject(0);
                    if (first != null) {
                        String u = first.optString("url", "").trim();
                        boolean isTrial = (first.optJSONObject("freeTrialInfo") != null);
                        if (u.length() > 0 && !isTrial) {
                            return u;
                        }
                        if (u.length() > 0) {
                            trialFallback = u;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Boot.log("ne resolve: " + t);
        }
        /* 自动回落本机 8088 洛雪直连取链（若用户配置了 lxserver） */
        String kw = ((title == null ? "" : title.trim()) + " " + (artist == null ? "" : artist.trim())).trim();
        if (kw.length() > 0) {
            try {
                String lx = Proxy.get("/api/lx/resolve?q=" + enc(kw), 12000);
                if (lx != null && lx.length() > 0) {
                    JSONObject o = new JSONObject(lx);
                    String lu = o.optString("url", "").trim();
                    if (lu.startsWith("http://") || lu.startsWith("https://")) {
                        Boot.log("ne->lx 兜底命中: " + kw);
                        return lu;
                    }
                }
            } catch (Throwable t) {
                Boot.log("ne->lx fallback: " + t);
            }
        }
        return trialFallback;
    }

    /** 网易云统一播放入口（支持日推 / 私人 FM / 榜单 / 歌单 / 搜索），直接推送到 ExoPlayer 队列。 */
    public static JSONObject nePlay(String mode, String id, String q, int index) {
        JSONObject out = new JSONObject();
        try {
            String m = (mode == null ? "" : mode.trim().toLowerCase(Locale.US));
            String label = "网易云";
            JSONArray tracks = null;
            if ("daily".equals(m) || "日推".equals(m)) {
                label = "网易云每日推荐";
                JSONObject r = neDaily();
                if (!r.optBoolean("ok", false)) return r;
                tracks = r.optJSONArray("data");
            } else if ("fm".equals(m) || "私人fm".equals(m)) {
                label = "网易云私人 FM";
                JSONObject r = neFm();
                if (!r.optBoolean("ok", false)) return r;
                tracks = r.optJSONArray("data");
            } else if ("toplist".equals(m) || "榜单".equals(m)) {
                String pid = (id == null ? "" : id.trim());
                if (pid.length() == 0) {
                    JSONObject tl = neToplists();
                    JSONArray arr = tl.optJSONArray("data");
                    if (arr != null && arr.length() > 0) {
                        String kw = (q == null ? "" : q.trim());
                        JSONObject pick = arr.optJSONObject(0);
                        if (kw.length() > 0) {
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject it = arr.optJSONObject(i);
                                if (it != null && it.optString("name", "").indexOf(kw) >= 0) {
                                    pick = it;
                                    break;
                                }
                            }
                        }
                        if (pick != null) {
                            pid = pick.optString("id", "");
                            label = pick.optString("name", "网易云榜单");
                        }
                    }
                } else {
                    label = (q != null && q.trim().length() > 0) ? q.trim() : "网易云榜单";
                }
                JSONObject tr = nePlaylistTracks(pid, 50);
                if (!tr.optBoolean("ok", false)) return tr;
                tracks = tr.optJSONArray("data");
            } else if ("playlist".equals(m) || "歌单".equals(m)) {
                String pid = (id == null ? "" : id.trim());
                if (pid.length() == 0) {
                    JSONObject pls = nePlaylists(q, "");
                    JSONArray arr = pls.optJSONArray("data");
                    if (arr == null || arr.length() == 0) {
                        fillErr(out, "没找到匹配的网易云歌单：" + nz(q));
                        return out;
                    }
                    JSONObject p0 = arr.optJSONObject(0);
                    pid = p0.optString("id", "");
                    label = p0.optString("name", "网易云歌单");
                } else {
                    label = (q != null && q.trim().length() > 0) ? q.trim() : "网易云歌单";
                }
                JSONObject tr = nePlaylistTracks(pid, 50);
                if (!tr.optBoolean("ok", false)) return tr;
                tracks = tr.optJSONArray("data");
            } else {
                label = "网易云搜索：" + nz(q);
                JSONObject sr = neSearch(q, 20);
                if (!sr.optBoolean("ok", false)) return sr;
                tracks = sr.optJSONArray("data");
            }
            if (tracks == null || tracks.length() == 0) {
                fillErr(out, label + " 曲目列表为空");
                return out;
            }
            List<PlaySong> ps = new ArrayList<PlaySong>();
            for (int i = 0; i < tracks.length(); i++) {
                JSONObject t = tracks.optJSONObject(i);
                if (t == null) continue;
                String tid = t.optString("id", "");
                String title = t.optString("title", "");
                String artist = t.optString("artist", "");
                String album = t.optString("album", "");
                String pic = t.optString("pic", "");
                String lazyUrl = "http://127.0.0.1:8080/r/ne?id=" + enc(tid)
                        + "&t=" + enc(title) + "&a=" + enc(artist);
                PlaySong s = PCtl.newSong("ne_" + tid, title, lazyUrl, artist, album, pic);
                if (s != null) ps.add(s);
            }
            int ix = Math.max(0, Math.min(index, ps.size() - 1));
            String res = PCtl.playList(ps, ix);
            boolean ok = res.startsWith("OK");
            out.put("ok", ok);
            out.put("count", ps.size());
            out.put("msg", ok ? ("已开始播放" + label + "（共 " + ps.size() + " 首，当前：" + ps.get(ix).getTitle() + "）") : res);
        } catch (Throwable t) {
            fillErr(out, "网易云播放失败：" + errMsg(t));
        }
        return out;
    }

    private static JSONArray mapNeSongs(JSONArray arr) {
        JSONArray out = new JSONArray();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject s = arr.optJSONObject(i);
            if (s == null) continue;
            try {
                JSONObject x = new JSONObject();
                x.put("id", String.valueOf(s.optLong("id", 0)));
                x.put("title", s.optString("name", ""));
                JSONArray ars = s.optJSONArray("ar");
                if (ars == null) ars = s.optJSONArray("artists");
                StringBuilder ab = new StringBuilder();
                if (ars != null) {
                    for (int j = 0; j < ars.length(); j++) {
                        JSONObject a = ars.optJSONObject(j);
                        if (a == null) continue;
                        String n = a.optString("name", "");
                        if (n.length() > 0) {
                            if (ab.length() > 0) ab.append(" / ");
                            ab.append(n);
                        }
                    }
                }
                x.put("artist", ab.toString());
                JSONObject al = s.optJSONObject("al");
                if (al == null) al = s.optJSONObject("album");
                x.put("album", al != null ? al.optString("name", "") : "");
                x.put("pic", httpsPic(al != null ? al.optString("picUrl", "") : ""));
                x.put("durMs", s.optLong("dt", s.optLong("duration", 0L)));
                out.put(x);
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /* =====================================================================
       2. 播客频道（Apple iTunes 搜索 + 标准 RSS 单集解析 + 订阅持久化）
       ===================================================================== */

    public static JSONObject podcastSearch(String q, int limit) {
        JSONObject out = new JSONObject();
        try {
            if (q == null || q.trim().length() == 0) {
                fillErr(out, "请输入播客关键词");
                return out;
            }
            int lim = (limit > 0 && limit <= 30) ? limit : 16;
            String kw = q.trim();
            boolean hasCjk = containsCjk(kw);
            String u = "https://itunes.apple.com/search?media=podcast&entity=podcast&limit=" + lim
                    + (hasCjk ? "&country=cn" : "") + "&term=" + enc(kw);
            String raw = httpGet(u, 10000);
            JSONObject r = new JSONObject(raw);
            JSONArray res = r.optJSONArray("results");
            JSONArray list = new JSONArray();
            if (res != null) {
                for (int i = 0; i < res.length(); i++) {
                    JSONObject it = res.optJSONObject(i);
                    if (it == null) continue;
                    String feed = it.optString("feedUrl", "").trim();
                    if (feed.length() == 0) continue;
                    JSONObject x = new JSONObject();
                    x.put("title", it.optString("collectionName", it.optString("trackName", "")));
                    x.put("author", it.optString("artistName", ""));
                    x.put("feedUrl", feed);
                    x.put("art", httpsPic(it.optString("artworkUrl600", it.optString("artworkUrl100", ""))));
                    x.put("count", it.optInt("trackCount", 0));
                    x.put("genre", it.optString("primaryGenreName", ""));
                    list.put(x);
                }
            }
            out.put("ok", true);
            out.put("data", list);
            out.put("msg", "搜到 " + list.length() + " 个播客节目");
        } catch (Throwable t) {
            fillErr(out, "播客搜索失败：" + errMsg(t));
        }
        return out;
    }

    public static JSONObject podcastEpisodes(String feedUrl, int limit) {
        JSONObject out = new JSONObject();
        try {
            if (feedUrl == null || feedUrl.trim().length() == 0) {
                fillErr(out, "缺少 RSS 订阅地址");
                return out;
            }
            int lim = (limit > 0 && limit <= 50) ? limit : 25;
            String xml = httpGet(feedUrl.trim(), 12000);
            String chanTitle = firstTagText(xml, "title");
            String chanImg = firstAttr(xml, P_ITUNES_IMG);
            JSONArray list = parseRssItems(xml, chanTitle, chanImg, lim);
            out.put("ok", list.length() > 0);
            out.put("channel", chanTitle);
            out.put("art", httpsPic(chanImg));
            out.put("data", list);
            out.put("msg", list.length() > 0 ? ("共 " + list.length() + " 期单集") : "未能从该 RSS 解析到音频单集");
        } catch (Throwable t) {
            fillErr(out, "读取播客单集失败：" + errMsg(t));
        }
        return out;
    }

    public static JSONObject podcastPlay(String feedUrl, String q, int index) {
        JSONObject out = new JSONObject();
        try {
            String feed = (feedUrl == null ? "" : feedUrl.trim());
            String showTitle = "";
            String showArt = "";
            if (feed.length() == 0) {
                if (q != null && q.trim().length() > 0) {
                    /* 先匹配已订阅节目 */
                    ensureLoaded();
                    String kwLow = q.trim().toLowerCase(Locale.US);
                    synchronized (CFG_LK) {
                        for (int i = 0; i < sSubs.length(); i++) {
                            JSONObject s = sSubs.optJSONObject(i);
                            if (s != null && s.optString("title", "").toLowerCase(Locale.US).indexOf(kwLow) >= 0) {
                                feed = s.optString("feedUrl", "");
                                showTitle = s.optString("title", "");
                                showArt = s.optString("art", "");
                                break;
                            }
                        }
                    }
                    if (feed.length() == 0) {
                        JSONObject sr = podcastSearch(q, 5);
                        JSONArray arr = sr.optJSONArray("data");
                        if (arr != null && arr.length() > 0) {
                            JSONObject p0 = arr.optJSONObject(0);
                            feed = p0.optString("feedUrl", "");
                            showTitle = p0.optString("title", "");
                            showArt = p0.optString("art", "");
                        }
                    }
                } else {
                    ensureLoaded();
                    synchronized (CFG_LK) {
                        if (sSubs.length() > 0) {
                            JSONObject s0 = sSubs.optJSONObject(0);
                            feed = s0.optString("feedUrl", "");
                            showTitle = s0.optString("title", "");
                            showArt = s0.optString("art", "");
                        }
                    }
                }
            }
            if (feed.length() == 0) {
                fillErr(out, "未找到播客节目：" + nz(q));
                return out;
            }
            JSONObject epRes = podcastEpisodes(feed, 25);
            JSONArray eps = epRes.optJSONArray("data");
            if (eps == null || eps.length() == 0) return epRes;
            if (showTitle.length() == 0) showTitle = epRes.optString("channel", "播客");
            if (showArt.length() == 0) showArt = epRes.optString("art", "");

            List<PlaySong> ps = new ArrayList<PlaySong>();
            for (int i = 0; i < eps.length(); i++) {
                JSONObject e = eps.optJSONObject(i);
                if (e == null) continue;
                String u = e.optString("url", "");
                if (u.length() == 0) continue;
                String epTitle = e.optString("title", "第 " + (i + 1) + " 期");
                String pic = e.optString("pic", showArt);
                PlaySong s = PCtl.newSong("pod_" + i, epTitle, u, showTitle, showTitle, pic);
                if (s != null) ps.add(s);
            }
            if (ps.isEmpty()) {
                fillErr(out, "播客无可播单集");
                return out;
            }
            int ix = Math.max(0, Math.min(index, ps.size() - 1));
            String res = PCtl.playList(ps, ix);
            boolean ok = res.startsWith("OK");
            out.put("ok", ok);
            out.put("msg", ok ? ("正在播放播客《" + showTitle + "》：" + ps.get(ix).getTitle()) : res);
        } catch (Throwable t) {
            fillErr(out, "播客播放失败：" + errMsg(t));
        }
        return out;
    }

    public static JSONObject podcastSubOp(String op, String title, String author, String feedUrl, String art) {
        ensureLoaded();
        JSONObject out = new JSONObject();
        synchronized (CFG_LK) {
            try {
                if ("add".equals(op) && feedUrl != null && feedUrl.trim().length() > 0) {
                    String f = feedUrl.trim();
                    boolean exists = false;
                    for (int i = 0; i < sSubs.length(); i++) {
                        JSONObject s = sSubs.optJSONObject(i);
                        if (s != null && f.equals(s.optString("feedUrl", ""))) {
                            exists = true;
                            break;
                        }
                    }
                    if (!exists) {
                        JSONObject item = new JSONObject();
                        item.put("title", nz(title).length() > 0 ? title.trim() : "未命名播客");
                        item.put("author", nz(author).trim());
                        item.put("feedUrl", f);
                        item.put("art", httpsPic(nz(art).trim()));
                        sSubs.put(item);
                        saveCfgLocked();
                    }
                    out.put("msg", exists ? "已在订阅列表中" : ("已订阅「" + nz(title) + "」"));
                } else if ("del".equals(op) && feedUrl != null) {
                    String f = feedUrl.trim();
                    JSONArray next = new JSONArray();
                    for (int i = 0; i < sSubs.length(); i++) {
                        JSONObject s = sSubs.optJSONObject(i);
                        if (s != null && !f.equals(s.optString("feedUrl", ""))) next.put(s);
                    }
                    sSubs = next;
                    saveCfgLocked();
                    out.put("msg", "已取消订阅");
                }
                out.put("ok", true);
                out.put("subs", new JSONArray(sSubs.toString()));
            } catch (Throwable t) {
                fillErr(out, "订阅操作失败：" + errMsg(t));
            }
        }
        return out;
    }

    /* =====================================================================
       3. 每日音频新闻简报（多源官方 RSS，免 Key 零爬虫）
       ===================================================================== */

    private static String newsFeedUrl(String srcId) {
        ensureLoaded();
        String id = (srcId != null && srcId.trim().length() > 0) ? normNewsSrc(srcId) : sNewsSource;
        if ("custom".equals(id) && sNewsCustom.length() > 0) return sNewsCustom;
        for (int i = 0; i < NEWS_SOURCES.length; i++) {
            if (NEWS_SOURCES[i][0].equals(id)) return NEWS_SOURCES[i][2];
        }
        return NEWS_SOURCES[0][2];
    }

    private static String newsSourceName(String srcId) {
        ensureLoaded();
        String id = (srcId != null && srcId.trim().length() > 0) ? normNewsSrc(srcId) : sNewsSource;
        if ("custom".equals(id)) return "自定义新闻源";
        for (int i = 0; i < NEWS_SOURCES.length; i++) {
            if (NEWS_SOURCES[i][0].equals(id)) return NEWS_SOURCES[i][1];
        }
        return NEWS_SOURCES[0][1];
    }

    public static JSONObject newsList(String srcId, String q) {
        JSONObject out = new JSONObject();
        try {
            String feed = newsFeedUrl(srcId);
            String sname = newsSourceName(srcId);
            JSONObject epRes = podcastEpisodes(feed, 20);
            JSONArray raw = epRes.optJSONArray("data");
            JSONArray list = new JSONArray();
            String kw = (q == null ? "" : q.trim().toLowerCase(Locale.US));
            if (raw != null) {
                for (int i = 0; i < raw.length(); i++) {
                    JSONObject it = raw.optJSONObject(i);
                    if (it == null) continue;
                    if (kw.length() > 0 && it.optString("title", "").toLowerCase(Locale.US).indexOf(kw) < 0) {
                        continue;
                    }
                    list.put(it);
                }
            }
            if (list.length() == 0 && kw.length() > 0 && raw != null && raw.length() > 0) {
                list = raw; // 关键词没命中时回退完整今日新闻，不让用户扑空
            }
            out.put("ok", list.length() > 0);
            out.put("source", sname);
            out.put("data", list);
            out.put("msg", list.length() > 0 ? (sname + " · 共 " + list.length() + " 条") : (sname + " 暂无可播音频"));
        } catch (Throwable t) {
            fillErr(out, "拉取新闻简报失败：" + errMsg(t));
        }
        return out;
    }

    public static JSONObject newsPlay(String srcId, String q, int index) {
        JSONObject out = new JSONObject();
        try {
            JSONObject nl = newsList(srcId, q);
            JSONArray arr = nl.optJSONArray("data");
            if (arr == null || arr.length() == 0) return nl;
            String sname = nl.optString("source", "每日新闻");
            List<PlaySong> ps = new ArrayList<PlaySong>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it == null) continue;
                String u = it.optString("url", "");
                if (u.length() == 0) continue;
                PlaySong s = PCtl.newSong("news_" + i, it.optString("title", "新闻"), u,
                        sname, sname, it.optString("pic", ""));
                if (s != null) ps.add(s);
            }
            if (ps.isEmpty()) {
                fillErr(out, "新闻列表为空");
                return out;
            }
            int ix = Math.max(0, Math.min(index, ps.size() - 1));
            String res = PCtl.playList(ps, ix);
            boolean ok = res.startsWith("OK");
            out.put("ok", ok);
            out.put("msg", ok ? ("正在播报" + sname + "：" + ps.get(ix).getTitle()) : res);
        } catch (Throwable t) {
            fillErr(out, "新闻播放失败：" + errMsg(t));
        }
        return out;
    }

    /* =====================================================================
       4. 助眠白噪音 & 自定义直播流（内置精选 + 音箱持久化 + 联动助眠渐弱）
       ===================================================================== */

    private static JSONArray listAmbientsLocked() {
        JSONArray all = new JSONArray();
        try {
            for (int i = 0; i < sAmbients.length(); i++) {
                JSONObject u = sAmbients.optJSONObject(i);
                if (u == null) continue;
                JSONObject cp = new JSONObject(u.toString());
                cp.put("custom", true);
                all.put(cp);
            }
            for (int i = 0; i < BUILTIN_AMBIENTS.length; i++) {
                JSONObject b = new JSONObject();
                b.put("name", BUILTIN_AMBIENTS[i][0]);
                b.put("url", BUILTIN_AMBIENTS[i][1]);
                b.put("tag", BUILTIN_AMBIENTS[i][2]);
                b.put("custom", false);
                all.put(b);
            }
        } catch (Throwable ignored) {
        }
        return all;
    }

    public static JSONObject ambientOp(String op, String name, String url, String tag) {
        ensureLoaded();
        JSONObject out = new JSONObject();
        synchronized (CFG_LK) {
            try {
                if ("add".equals(op)) {
                    String u = (url == null ? "" : url.trim());
                    String n = (name == null ? "" : name.trim());
                    if (!u.startsWith("http://") && !u.startsWith("https://")) {
                        fillErr(out, "请填写有效的 http(s) 音频流地址");
                        return out;
                    }
                    if (n.length() == 0) n = "自定义音流";
                    JSONObject it = new JSONObject();
                    it.put("name", n);
                    it.put("url", u);
                    it.put("tag", (tag == null || tag.trim().length() == 0) ? "自定义" : tag.trim());
                    sAmbients.put(it);
                    saveCfgLocked();
                    out.put("msg", "已收藏音流「" + n + "」");
                } else if ("del".equals(op) && url != null) {
                    String u = url.trim();
                    JSONArray next = new JSONArray();
                    for (int i = 0; i < sAmbients.length(); i++) {
                        JSONObject it = sAmbients.optJSONObject(i);
                        if (it != null && !u.equals(it.optString("url", ""))) next.put(it);
                    }
                    sAmbients = next;
                    saveCfgLocked();
                    out.put("msg", "已移除自定义音流");
                }
                out.put("ok", true);
                out.put("data", listAmbientsLocked());
            } catch (Throwable t) {
                fillErr(out, "白噪音操作失败：" + errMsg(t));
            }
        }
        return out;
    }

    public static JSONObject ambientPlay(String q, String url, int index, int sleepMins) {
        ensureLoaded();
        JSONObject out = new JSONObject();
        try {
            JSONArray all;
            synchronized (CFG_LK) {
                all = listAmbientsLocked();
            }
            int pickIdx = -1;
            if (url != null && url.trim().length() > 0) {
                String u = url.trim();
                for (int i = 0; i < all.length(); i++) {
                    JSONObject it = all.optJSONObject(i);
                    if (it != null && u.equals(it.optString("url", ""))) {
                        pickIdx = i;
                        break;
                    }
                }
            }
            if (pickIdx < 0 && q != null && q.trim().length() > 0) {
                String kw = q.trim().toLowerCase(Locale.US);
                for (int i = 0; i < all.length(); i++) {
                    JSONObject it = all.optJSONObject(i);
                    if (it == null) continue;
                    String hay = (it.optString("name", "") + " " + it.optString("tag", "")).toLowerCase(Locale.US);
                    if (hay.indexOf(kw) >= 0) {
                        pickIdx = i;
                        break;
                    }
                }
            }
            if (pickIdx < 0) {
                pickIdx = (index >= 0 && index < all.length()) ? index : 0;
            }
            List<PlaySong> ps = new ArrayList<PlaySong>();
            for (int i = 0; i < all.length(); i++) {
                JSONObject it = all.optJSONObject(i);
                if (it == null) continue;
                PlaySong s = PCtl.newSong("amb_" + i, it.optString("name", "白噪音"),
                        it.optString("url", ""), it.optString("tag", "氛围流"), "白噪音与电台", "");
                if (s != null) ps.add(s);
            }
            if (ps.isEmpty()) {
                fillErr(out, "没有可播放的白噪音音流");
                return out;
            }
            String res = PCtl.playList(ps, pickIdx);
            boolean ok = res.startsWith("OK");
            String sleepNote = "";
            if (ok && sleepMins > 0) {
                Extras.sleepStart(sleepMins, true);
                sleepNote = "，并已设 " + sleepMins + " 分钟助眠渐弱定时";
            }
            out.put("ok", ok);
            out.put("msg", ok ? ("正在播放「" + ps.get(pickIdx).getTitle() + "」" + sleepNote) : res);
        } catch (Throwable t) {
            fillErr(out, "播放白噪音失败：" + errMsg(t));
        }
        return out;
    }

    /* =====================================================================
       轻量 RSS 解析 + HTTP 工具（零外部依赖，Android 5.1 友好）
       ===================================================================== */

    private static JSONArray parseRssItems(String xml, String chanTitle, String chanImg, int limit) {
        JSONArray list = new JSONArray();
        if (xml == null || xml.length() == 0) return list;
        Matcher m = P_ITEM.matcher(xml);
        while (m.find() && list.length() < limit) {
            String block = m.group(1);
            String audioUrl = firstAttr(block, P_ENC_URL);
            if (audioUrl.length() == 0) audioUrl = firstAttr(block, P_MEDIA_URL);
            if (audioUrl.length() == 0) continue;
            String title = firstTagText(block, "title");
            String pub = firstTagText(block, "pubDate");
            String dur = firstTagText(block, "itunes:duration");
            String img = firstAttr(block, P_ITUNES_IMG);
            if (img.length() == 0) img = chanImg;
            try {
                JSONObject x = new JSONObject();
                x.put("title", title.length() > 0 ? title : "未命名单集");
                x.put("author", nz(chanTitle));
                x.put("url", unescXml(audioUrl));
                x.put("date", shortDate(pub));
                x.put("duration", dur);
                x.put("pic", httpsPic(img));
                list.put(x);
            } catch (Throwable ignored) {
            }
        }
        return list;
    }

    private static String firstTagText(String xml, String tag) {
        Pattern p = Pattern.compile("<" + Pattern.quote(tag) + "\\b[^>]*>([\\s\\S]*?)</" + Pattern.quote(tag) + ">",
                Pattern.CASE_INSENSITIVE);
        Matcher m = p.matcher(xml);
        if (!m.find()) return "";
        String v = m.group(1).trim();
        if (v.startsWith("<![CDATA[") && v.endsWith("]]>")) {
            v = v.substring(9, v.length() - 3);
        }
        v = P_TAG_STRIP.matcher(v).replaceAll("");
        return unescXml(v).trim();
    }

    private static String firstAttr(String xml, Pattern p) {
        Matcher m = p.matcher(xml);
        return m.find() ? m.group(1).trim() : "";
    }

    private static String unescXml(String s) {
        if (s == null || s.length() == 0) return "";
        return s.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'");
    }

    private static String shortDate(String pub) {
        if (pub == null) return "";
        pub = pub.trim();
        if (pub.length() > 16) {
            int c = pub.indexOf(',');
            if (c >= 0 && c + 12 < pub.length()) return pub.substring(c + 1, Math.min(pub.length(), c + 17)).trim();
            return pub.substring(0, 16);
        }
        return pub;
    }

    private static boolean containsCjk(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }

    private static String httpsPic(String u) {
        if (u == null) return "";
        u = u.trim();
        if (u.startsWith("http://")) return "https://" + u.substring(7);
        return u;
    }

    private static String httpGet(String urlStr, int timeoutMs) throws Exception {
        return httpGet(urlStr, timeoutMs, null);
    }

    private static String httpGet(String urlStr, int timeoutMs, String cookieHeader) throws Exception {
        String cur = urlStr;
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 R1XiaoZhi/2.0");
            c.setRequestProperty("Accept-Encoding", "gzip");
            if (cookieHeader != null && cookieHeader.length() > 0) {
                c.setRequestProperty("Cookie", cookieHeader);
            }
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null || loc.length() == 0) break;
                cur = new URL(new URL(cur), loc).toString();
                continue;
            }
            InputStream is = (code >= 200 && code < 300) ? c.getInputStream() : c.getErrorStream();
            if (is == null) {
                c.disconnect();
                throw new RuntimeException("HTTP " + code);
            }
            String ce = c.getContentEncoding();
            if (ce != null && ce.toLowerCase(Locale.US).indexOf("gzip") >= 0) {
                is = new GZIPInputStream(is);
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n, total = 0;
            try {
                while ((n = is.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_HTTP_BYTES) break;
                    bos.write(buf, 0, n);
                }
            } finally {
                try { is.close(); } catch (Throwable ignored) {}
                c.disconnect();
            }
            String text = new String(bos.toByteArray(), "UTF-8");
            if (code < 200 || code >= 300) {
                throw new RuntimeException("HTTP " + code + " " + (text.length() > 120 ? text.substring(0, 120) : text));
            }
            return text;
        }
        throw new RuntimeException("重定向次数过多");
    }

    private static String readTextFile(File f) throws Exception {
        FileInputStream fis = new FileInputStream(f);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        try {
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
        } finally {
            fis.close();
        }
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static void fillErr(JSONObject o, String msg) {
        try {
            o.put("ok", false);
            o.put("msg", msg);
            o.put("data", new JSONArray());
        } catch (Throwable ignored) {
        }
    }

    private static String errMsg(Throwable t) {
        if (t == null) return "未知错误";
        String m = t.getMessage();
        return (m != null && m.length() > 0) ? m : t.getClass().getSimpleName();
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
