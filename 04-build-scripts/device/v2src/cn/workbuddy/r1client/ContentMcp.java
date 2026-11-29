package cn.workbuddy.r1client;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 小智语音 MCP → 本机 EchoService(8080) 内容拓展桥接：
 *   self.r1content.netease_play  → POST http://127.0.0.1:8080/api/content/ne/play
 *   self.r1content.podcast_play  → POST http://127.0.0.1:8080/api/content/podcast/play
 *   self.r1content.news_play     → POST http://127.0.0.1:8080/api/content/news/play
 *   self.r1content.ambient_play  → POST http://127.0.0.1:8080/api/content/ambient/play
 *
 * 所有内容配置与播放编排统一收敛在 8080 ContentSvc，语音 / PC / 移动端完全同源。
 */
public final class ContentMcp {

    private static final String BASE = "http://127.0.0.1:8080";

    private ContentMcp() {
    }

    public static String mcp(String tool, JSONObject args) {
        if (args == null) args = new JSONObject();
        try {
            JSONObject body = new JSONObject();
            String path;
            if ("netease_play".equals(tool)) {
                path = "/api/content/ne/play";
                body.put("mode", args.optString("mode", "daily"));
                body.put("q", args.optString("keyword", args.optString("q", "")));
                body.put("id", args.optString("id", ""));
                int idx = args.optInt("index", 1);
                body.put("index", idx > 0 ? (idx - 1) : 0);
            } else if ("podcast_play".equals(tool)) {
                path = "/api/content/podcast/play";
                body.put("q", args.optString("keyword", args.optString("q", "")));
                body.put("feed", args.optString("feed", ""));
                int idx = args.optInt("index", 1);
                body.put("index", idx > 0 ? (idx - 1) : 0);
            } else if ("news_play".equals(tool)) {
                path = "/api/content/news/play";
                body.put("src", args.optString("source", args.optString("src", "")));
                body.put("q", args.optString("keyword", args.optString("q", "")));
                int idx = args.optInt("index", 1);
                body.put("index", idx > 0 ? (idx - 1) : 0);
            } else if ("ambient_play".equals(tool)) {
                path = "/api/content/ambient/play";
                body.put("q", args.optString("keyword", args.optString("q", "")));
                body.put("sleep", args.optInt("sleep_mins", args.optInt("sleep", 0)));
            } else {
                return "ERR 未知内容工具：" + tool;
            }

            String raw = postJson(BASE + path, body.toString(), 22000);
            JSONObject res = new JSONObject(raw);
            String msg = res.optString("msg", "");
            if (res.optBoolean("ok", false)) {
                return msg.length() > 0 ? msg : "已开始播放";
            }
            return "ERR " + (msg.length() > 0 ? msg : "播放失败");
        } catch (Throwable t) {
            return "ERR 音箱内容服务调用失败：" + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
        }
    }

    private static String postJson(String urlStr, String jsonBody, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        byte[] outBytes = jsonBody.getBytes("UTF-8");
        c.setFixedLengthStreamingMode(outBytes.length);
        OutputStream os = c.getOutputStream();
        try {
            os.write(outBytes);
        } finally {
            os.close();
        }
        int code = c.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? c.getInputStream() : c.getErrorStream();
        if (is == null) {
            c.disconnect();
            throw new RuntimeException("HTTP " + code);
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        try {
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        } finally {
            try { is.close(); } catch (Throwable ignored) {}
            c.disconnect();
        }
        return new String(bos.toByteArray(), "UTF-8");
    }
}
