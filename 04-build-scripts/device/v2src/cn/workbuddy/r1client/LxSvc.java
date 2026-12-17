package cn.workbuddy.r1client;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * 洛雪音乐服务端（lxserver）直连模块。
 *
 * <p>直接对接局域网自建 lxserver（如 http://192.168.123.28:9527），无需经过 NAS MediaServer：
 * <ul>
 *   <li>搜索：GET {base}/api/music/search?source={wy|kw|tx|mg|kg}&amp;name={q}&amp;limit={n}&amp;page=1</li>
 *   <li>取链：POST {base}/api/music/url  (JSON: songInfo + quality + enableAutoSwitchApiSource)</li>
 * </ul>
 * 仅在配置了 lx_api 与 lx_token 时才向小智注册 self.lx.search / self.lx.play，
 * 未配置时对语音模型零侵入。</p>
 */
public final class LxSvc {

    private static final String TAG = "R1LX";
    private static final String FILE_BASE = "lx_api";
    private static final String FILE_TOKEN = "lx_token";
    private static final String FILE_SOURCE = "lx_source";
    private static final String FILE_QUALITY = "lx_quality";
    private static final int MAX_RESP_BYTES = 1024 * 1024;

    private static Context app;
    private static volatile JSONArray lastSearch = new JSONArray();

    private LxSvc() {
    }

    public static void init(Context ctx) {
        if (ctx != null) {
            app = ctx.getApplicationContext();
        }
    }

    public static String rawConfig() {
        return readFile(FILE_BASE);
    }

    public static String base() {
        String s = rawConfig();
        if (s.length() == 0 || "off".equalsIgnoreCase(s)) {
            return "";
        }
        return normalizeBase(s);
    }

    public static String token() {
        return readFile(FILE_TOKEN);
    }

    public static String source() {
        String s = readFile(FILE_SOURCE).toLowerCase();
        if ("all".equals(s) || "wy".equals(s) || "kw".equals(s) || "tx".equals(s)
                || "mg".equals(s) || "kg".equals(s)) {
            return s;
        }
        return "wy";
    }

    public static String quality() {
        String q = readFile(FILE_QUALITY).toLowerCase();
        if ("128k".equals(q) || "192k".equals(q) || "320k".equals(q) || "flac".equals(q)) {
            return q;
        }
        return "320k";
    }

    public static boolean configured() {
        return base().length() > 0 && token().length() > 0;
    }

    public static String saveConfig(String api, String tok, String src, String qual) {
        StringBuilder sb = new StringBuilder();
        if (api != null) {
            String trimmed = api.trim();
            if (trimmed.length() == 0 || "off".equalsIgnoreCase(trimmed)) {
                writeOrDelete(FILE_BASE, "");
                sb.append("洛雪已关闭 ");
            } else {
                String norm = normalizeBase(trimmed);
                if (norm.length() == 0) {
                    return "ERR 洛雪地址格式无效（请填 http://局域网IP:端口）";
                }
                writeOrDelete(FILE_BASE, norm);
                sb.append("lxApi=").append(norm).append(" ");
            }
        }
        if (tok != null) {
            String t = tok.trim();
            if ("__CLEAR__".equals(t)) {
                writeOrDelete(FILE_TOKEN, "");
                sb.append("lxToken=已清空 ");
            } else if (t.length() > 0) {
                writeOrDelete(FILE_TOKEN, t);
                sb.append("lxToken=已更新 ");
            }
        }
        if (src != null && src.trim().length() > 0) {
            String s = src.trim().toLowerCase();
            if ("all".equals(s) || "wy".equals(s) || "kw".equals(s) || "tx".equals(s)
                    || "mg".equals(s) || "kg".equals(s)) {
                writeOrDelete(FILE_SOURCE, s);
                sb.append("lxSource=").append(s).append(" ");
            }
        }
        if (qual != null && qual.trim().length() > 0) {
            String q = qual.trim().toLowerCase();
            if ("128k".equals(q) || "192k".equals(q) || "320k".equals(q) || "flac".equals(q)) {
                writeOrDelete(FILE_QUALITY, q);
                sb.append("lxQuality=").append(q).append(" ");
            }
        }
        return sb.toString().trim();
    }

    public static JSONObject statusJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("api", base());
            o.put("tokenSet", token().length() > 0);
            o.put("source", source());
            o.put("quality", quality());
            o.put("configured", configured());
        } catch (Throwable ignored) {
        }
        return o;
    }

    /** 规范化 URL，允许 http(s)://host[:port]，去掉末尾 / 和 /admin 尾巴 */
    static String normalizeBase(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if (s.length() == 0) {
            return "";
        }
        if (!s.startsWith("http://") && !s.startsWith("https://")) {
            s = "http://" + s;
        }
        try {
            URL u = new URL(s);
            String proto = u.getProtocol().toLowerCase();
            if (!"http".equals(proto) && !"https".equals(proto)) {
                return "";
            }
            String host = u.getHost();
            if (host == null || host.length() == 0) {
                return "";
            }
            int port = u.getPort();
            String path = u.getPath();
            if (path == null) {
                path = "";
            }
            // 用户常直接粘 http://IP:9527/admin/ —— 自动剥掉 /admin 方便即填即用
            while (path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            if (path.endsWith("/admin")) {
                path = path.substring(0, path.length() - 6);
            }
            StringBuilder out = new StringBuilder();
            out.append(proto).append("://").append(host);
            if (port > 0) {
                out.append(":").append(port);
            }
            if (path.length() > 0) {
                out.append(path);
            }
            return out.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static boolean isPrivateLanAddress(String host) {
        if (host == null) {
            return false;
        }
        String h = host.trim().toLowerCase();
        if (h.startsWith("[") && h.endsWith("]")) {
            h = h.substring(1, h.length() - 1);
        }
        if ("localhost".equals(h) || "127.0.0.1".equals(h) || "::1".equals(h)) {
            return true;
        }
        if (h.startsWith("10.") || h.startsWith("192.168.")) {
            return true;
        }
        if (h.startsWith("172.")) {
            String[] p = h.split("\\.");
            if (p.length == 4) {
                try {
                    int b = Integer.parseInt(p[1]);
                    return b >= 16 && b <= 31;
                } catch (Throwable ignored) {
                }
            }
        }
        return false;
    }

    private static final String[] ALL_SOURCES = { "wy", "kw", "tx", "kg", "mg" };

    /** 搜索洛雪音乐（支持单平台或 source=all 五平台并发聚合），返回规范化的 JSONArray */
    public static JSONArray search(String q, String srcOverride, int limit) throws Exception {
        String b = base();
        if (b.length() == 0) {
            throw new Exception("洛雪 API 未配置");
        }
        String tok = token();
        if (tok.length() == 0) {
            throw new Exception("洛雪 Token 未配置");
        }
        if (q == null || q.trim().length() == 0) {
            throw new Exception("请输入搜索关键词");
        }
        String src = (srcOverride != null && srcOverride.trim().length() > 0)
                ? srcOverride.trim().toLowerCase() : source();
        if (!("all".equals(src) || "wy".equals(src) || "kw".equals(src) || "tx".equals(src)
                || "mg".equals(src) || "kg".equals(src))) {
            src = source();
        }
        if (limit < 1) {
            limit = 10;
        }
        if (limit > 30) {
            limit = 30;
        }
        JSONArray out = "all".equals(src)
                ? searchAll(b, tok, q.trim(), limit)
                : searchSingle(b, tok, q.trim(), src, limit, 12000);
        lastSearch = out;
        return out;
    }

    private static JSONArray searchAll(final String b, final String tok, final String q, int limit) throws Exception {
        final int perSrc = Math.max(4, Math.min(8, (limit + 3) / 2));
        final JSONArray[] buckets = new JSONArray[ALL_SOURCES.length];
        final String[] errs = new String[ALL_SOURCES.length];
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(ALL_SOURCES.length);
        for (int i = 0; i < ALL_SOURCES.length; i++) {
            final int idx = i;
            final String p = ALL_SOURCES[i];
            Thread th = new Thread(new Runnable() {
                public void run() {
                    try {
                        buckets[idx] = searchSingle(b, tok, q, p, perSrc, 7500);
                    } catch (Throwable t) {
                        errs[idx] = t.getMessage();
                    } finally {
                        latch.countDown();
                    }
                }
            }, "lx-agg-" + p);
            th.setDaemon(true);
            th.start();
        }
        try {
            latch.await(9000, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        }

        // 轮询交错合并，使前排结果均匀覆盖 5 个平台，且仅对同平台同 rid 去重
        int cap = Math.min(Math.max(limit * 2, 20), 35);
        JSONArray out = new JSONArray();
        java.util.HashSet<String> seen = new java.util.HashSet<String>();
        for (int rank = 0; rank < perSrc && out.length() < cap; rank++) {
            for (int i = 0; i < buckets.length && out.length() < cap; i++) {
                JSONArray arr = buckets[i];
                if (arr == null || rank >= arr.length()) {
                    continue;
                }
                JSONObject row = arr.optJSONObject(rank);
                if (row == null) {
                    continue;
                }
                String k = row.optString("source", "") + "|" + row.optString("rid", "")
                        + "|" + row.optString("title", "");
                if (seen.contains(k)) {
                    continue;
                }
                seen.add(k);
                row.put("index", out.length() + 1);
                out.put(row);
            }
        }
        if (out.length() == 0) {
            for (int i = 0; i < errs.length; i++) {
                if (errs[i] != null && errs[i].length() > 0) {
                    throw new Exception(errs[i]);
                }
            }
        }
        return out;
    }

    private static JSONArray searchSingle(String b, String tok, String q, String src, int limit, int timeoutMs) throws Exception {
        String u = b + "/api/music/search?source=" + enc(src)
                + "&name=" + enc(q) + "&limit=" + limit + "&page=1";
        String body = httpRequest("GET", u, null, tok, timeoutMs);
        JSONArray rawList = extractList(body);
        JSONArray out = new JSONArray();
        for (int i = 0; i < rawList.length(); i++) {
            JSONObject it = rawList.optJSONObject(i);
            if (it == null) {
                continue;
            }
            String title = firstNonEmpty(it, "name", "songName", "title");
            String artist = firstNonEmpty(it, "singer", "artist", "author");
            String album = firstNonEmpty(it, "albumName", "album");
            String dur = firstNonEmpty(it, "interval", "duration");
            String itemSrc = firstNonEmpty(it, "source");
            if (itemSrc.length() == 0) {
                itemSrc = src;
            }
            String mid = firstNonEmpty(it, "songmid", "songMid", "hash", "id");
            if (title.length() == 0 && mid.length() == 0) {
                continue;
            }
            // 确保 songInfo 带齐 source 字段（lxserver /api/music/url 必需）
            JSONObject songInfo = new JSONObject(it.toString());
            if (songInfo.optString("source", "").length() == 0) {
                songInfo.put("source", itemSrc);
            }
            JSONObject row = new JSONObject();
            row.put("index", out.length() + 1);
            row.put("title", title);
            row.put("artist", artist);
            row.put("album", album);
            row.put("duration", dur);
            row.put("source", itemSrc);
            row.put("rid", mid);
            row.put("songInfo", songInfo);
            out.put(row);
        }
        return out;
    }

    public static JSONObject searchJson(String q, String srcOverride, int limit) {
        JSONObject r = new JSONObject();
        try {
            JSONArray list = search(q, srcOverride, limit);
            r.put("ok", true);
            r.put("status", "success");
            r.put("source", (srcOverride != null && srcOverride.trim().length() > 0)
                    ? srcOverride.trim().toLowerCase() : source());
            r.put("count", list.length());
            r.put("data", list);
        } catch (Throwable t) {
            try {
                r.put("ok", false);
                r.put("status", "error");
                r.put("msg", "洛雪搜索失败：" + t.getMessage());
                r.put("data", new JSONArray());
            } catch (Throwable ignored) {
            }
        }
        return r;
    }

    /** 调 lxserver /api/music/url 解析真实播放地址 */
    public static String resolve(JSONObject songInfo, String qualOverride) throws Exception {
        String b = base();
        if (b.length() == 0) {
            throw new Exception("洛雪 API 未配置");
        }
        String tok = token();
        if (tok.length() == 0) {
            throw new Exception("未配置洛雪 Token");
        }
        if (songInfo == null) {
            throw new Exception("缺少 songInfo");
        }
        String qual = (qualOverride != null && qualOverride.trim().length() > 0)
                ? qualOverride.trim().toLowerCase() : quality();
        JSONObject req = new JSONObject();
        req.put("songInfo", songInfo);
        req.put("quality", qual);
        req.put("enableAutoSwitchApiSource", true);

        String resp = httpRequest("POST", b + "/api/music/url", req.toString(), tok, 15000);
        JSONObject o = new JSONObject(resp);
        String url = o.optString("url", "");
        if (url.length() == 0) {
            JSONObject d = o.optJSONObject("data");
            if (d != null) {
                url = d.optString("url", "");
            } else {
                String ds = o.optString("data", "");
                if (ds.startsWith("http://") || ds.startsWith("https://")) {
                    url = ds;
                }
            }
        }
        url = url.trim();
        if (url.length() == 0) {
            String err = firstNonEmpty(o, "error", "message", "msg");
            throw new Exception(err.length() > 0 ? err : "返回里没有 url");
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw new Exception("取到的不是 http(s) 地址");
        }
        return url;
    }

    /** 供本机 8080 内容引擎兜底取链：按关键词搜第 1 条可播曲目并返回直链 */
    public static JSONObject resolveQuickJson(String q) {
        JSONObject r = new JSONObject();
        try {
            if (!configured()) {
                r.put("ok", false);
                r.put("url", "");
                r.put("msg", "洛雪未配置");
                return r;
            }
            JSONArray list = search(q, "all", 5);
            for (int i = 0; i < list.length(); i++) {
                JSONObject row = list.optJSONObject(i);
                JSONObject si = (row != null) ? row.optJSONObject("songInfo") : null;
                if (si == null) continue;
                try {
                    String u = resolve(si, null);
                    if (u != null && u.length() > 0) {
                        r.put("ok", true);
                        r.put("url", u);
                        r.put("title", row.optString("title", ""));
                        return r;
                    }
                } catch (Throwable ignored) {
                }
            }
            r.put("ok", false);
            r.put("url", "");
            r.put("msg", "未解析到可用直链");
        } catch (Throwable t) {
            try {
                r.put("ok", false);
                r.put("url", "");
                r.put("msg", t.getMessage());
            } catch (Throwable ignored) {
            }
        }
        return r;
    }

    /** 网页/语音统一播放入口 */
    public static JSONObject playJson(JSONObject args) {
        JSONObject out = new JSONObject();
        try {
            JSONObject chosen = null;
            if (args != null && args.optJSONObject("songInfo") != null) {
                chosen = new JSONObject();
                JSONObject si = args.optJSONObject("songInfo");
                chosen.put("songInfo", si);
                chosen.put("title", firstNonEmpty(args, "title").length() > 0
                        ? args.optString("title") : firstNonEmpty(si, "name", "songName", "title"));
                chosen.put("artist", firstNonEmpty(args, "artist").length() > 0
                        ? args.optString("artist") : firstNonEmpty(si, "singer", "artist", "author"));
                chosen.put("source", firstNonEmpty(args, "source").length() > 0
                        ? args.optString("source") : firstNonEmpty(si, "source"));
            } else {
                int idx = args == null ? 0 : args.optInt("index", 0);
                String q = args == null ? "" : firstNonEmpty(args, "q", "title", "keyword");
                String src = args == null ? "" : args.optString("source", "");
                if (idx > 0 && lastSearch != null && idx <= lastSearch.length() && q.length() == 0) {
                    chosen = lastSearch.optJSONObject(idx - 1);
                } else {
                    if (q.length() == 0) {
                        throw new Exception("请告诉我歌名或歌手");
                    }
                    JSONArray list = search(q, src, 8);
                    if (list.length() == 0) {
                        throw new Exception("洛雪没找到「" + q + "」");
                    }
                    int pick = (idx >= 1 && idx <= list.length()) ? (idx - 1) : 0;
                    chosen = list.optJSONObject(pick);
                }
            }
            if (chosen == null || chosen.optJSONObject("songInfo") == null) {
                throw new Exception("没有可播放结果");
            }
            String title = chosen.optString("title", "");
            String artist = chosen.optString("artist", "");
            String qual = args == null ? "" : args.optString("quality", "");
            String url = resolve(chosen.optJSONObject("songInfo"), qual);

            JSONObject pa = new JSONObject();
            pa.put("url", url);
            pa.put("title", title);
            pa.put("artist", artist);
            String res = PlayerBridge.dispatch("play_url", pa);
            boolean ok = res != null && !res.startsWith("ERR");
            out.put("ok", ok);
            out.put("title", title);
            out.put("artist", artist);
            out.put("url", url);
            out.put("msg", ok
                    ? ("正在通过洛雪播放《" + title + "》" + (artist.length() > 0 ? " - " + artist : ""))
                    : ("洛雪播放失败：" + res));
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("msg", "ERR " + t.getMessage());
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /** 测试洛雪服务连通性与取链 */
    public static JSONObject testJson() {
        JSONObject r = new JSONObject();
        long t0 = System.currentTimeMillis();
        try {
            if (base().length() == 0) {
                throw new Exception("洛雪 API 未配置");
            }
            if (token().length() == 0) {
                throw new Exception("洛雪 Token 未配置");
            }
            JSONArray list = search("晴天", source(), 3);
            if (list.length() == 0) {
                throw new Exception("洛雪搜索没有返回结果（检查音源/自定义源）");
            }
            JSONObject first = list.optJSONObject(0);
            String title = first.optString("title", "");
            String url = resolve(first.optJSONObject("songInfo"), quality());
            long ms = System.currentTimeMillis() - t0;
            r.put("ok", true);
            r.put("base", base());
            r.put("source", source());
            r.put("quality", quality());
            r.put("title", title);
            r.put("url_ok", url.length() > 0);
            r.put("ms", ms);
            r.put("msg", "OK 连通正常：" + title + "（" + source() + "/" + quality() + "，" + ms + "ms）");
        } catch (Throwable t) {
            try {
                r.put("ok", false);
                r.put("ms", System.currentTimeMillis() - t0);
                r.put("msg", "洛雪测试失败：" + t.getMessage());
            } catch (Throwable ignored) {
            }
        }
        return r;
    }

    /** MCP 语音工具入口：self.lx.search / self.lx.play */
    public static String mcp(String op, JSONObject args) {
        if ("search".equals(op)) {
            String q = args == null ? "" : firstNonEmpty(args, "keyword", "q", "title");
            String src = args == null ? "" : args.optString("source", "");
            JSONObject r = searchJson(q, src, 6);
            if (!r.optBoolean("ok", false)) {
                return "ERR " + r.optString("msg", "洛雪搜索失败");
            }
            JSONArray arr = r.optJSONArray("data");
            if (arr == null || arr.length() == 0) {
                return "洛雪没搜到「" + q + "」";
            }
            StringBuilder sb = new StringBuilder();
            sb.append("洛雪（").append(r.optString("source", "")).append("）找到 ")
                    .append(arr.length()).append(" 首：\n");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                sb.append(i + 1).append(". ").append(it.optString("title", ""))
                        .append(" - ").append(it.optString("artist", "")).append("\n");
            }
            return sb.toString().trim();
        }
        if ("play".equals(op)) {
            JSONObject r = playJson(args);
            return r.optString("msg", "ERR 洛雪播放失败");
        }
        return "ERR unknown lx tool: " + op;
    }

    private static JSONArray extractList(String body) throws Exception {
        if (body == null) {
            return new JSONArray();
        }
        String s = body.trim();
        if (s.startsWith("[")) {
            return new JSONArray(s);
        }
        if (s.startsWith("{")) {
            JSONObject o = new JSONObject(s);
            JSONArray a = o.optJSONArray("list");
            if (a != null) {
                return a;
            }
            Object d = o.opt("data");
            if (d instanceof JSONArray) {
                return (JSONArray) d;
            }
            if (d instanceof JSONObject) {
                JSONArray a2 = ((JSONObject) d).optJSONArray("list");
                if (a2 != null) {
                    return a2;
                }
            }
        }
        return new JSONArray();
    }

    private static String httpRequest(String method, String urlStr, String jsonBody,
                                      String tok, int timeoutMs) throws Exception {
        URL u = new URL(urlStr);
        if (!isPrivateLanAddress(u.getHost())) {
            throw new Exception("为保护 Token，洛雪地址仅允许局域网私有地址（如 192.168.x.x）");
        }
        HttpURLConnection conn = (HttpURLConnection) u.openConnection();
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestMethod(method);
            conn.setRequestProperty("User-Agent", "PhicommR1-Lx/2.0");
            if (tok != null && tok.length() > 0) {
                conn.setRequestProperty("x-user-token", tok);
            }
            if ("POST".equals(method) && jsonBody != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] b = jsonBody.getBytes("UTF-8");
                conn.setFixedLengthStreamingMode(b.length);
                OutputStream os = conn.getOutputStream();
                os.write(b);
                os.flush();
                os.close();
            }
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 307 || code == 308) {
                throw new Exception("洛雪返回重定向（HTTP " + code + "），已拒绝携带 Token 跟随");
            }
            InputStream in = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            String resp = readAll(in);
            if (code == 401 || code == 403) {
                throw new Exception("洛雪 Token 无效或未启用持久化 Token 认证（HTTP " + code + "）");
            }
            if (code < 200 || code >= 300) {
                throw new Exception("HTTP " + code + " " + shortText(resp, 120));
            }
            return resp;
        } finally {
            try {
                conn.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) {
            return "";
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0;
        int n;
        try {
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MAX_RESP_BYTES) {
                    throw new Exception("响应过大");
                }
                bos.write(buf, 0, n);
            }
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static String firstNonEmpty(JSONObject o, String... keys) {
        if (o == null || keys == null) {
            return "";
        }
        for (int i = 0; i < keys.length; i++) {
            String v = o.optString(keys[i], "");
            if (v != null && v.trim().length() > 0 && !"null".equalsIgnoreCase(v.trim())) {
                return v.trim();
            }
        }
        return "";
    }

    private static String shortText(String s, int max) {
        if (s == null) {
            return "";
        }
        String t = s.replace('\r', ' ').replace('\n', ' ').trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    private static String readFile(String name) {
        if (app == null) {
            return "";
        }
        try {
            File f = new File(app.getFilesDir(), name);
            if (!f.isFile() || f.length() == 0 || f.length() > 4096) {
                return "";
            }
            byte[] b = new byte[(int) f.length()];
            FileInputStream in = new FileInputStream(f);
            int n = 0;
            try {
                n = in.read(b);
            } finally {
                in.close();
            }
            return n > 0 ? new String(b, 0, n, "UTF-8").trim() : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private static void writeOrDelete(String name, String val) {
        if (app == null) {
            return;
        }
        try {
            File f = new File(app.getFilesDir(), name);
            if (val == null || val.trim().length() == 0) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            } else {
                FileOutputStream fos = new FileOutputStream(f, false);
                try {
                    fos.write(val.trim().getBytes("UTF-8"));
                } finally {
                    fos.close();
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "writeOrDelete " + name + ": " + t);
        }
    }
}
