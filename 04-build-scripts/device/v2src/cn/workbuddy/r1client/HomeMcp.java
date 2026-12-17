package cn.workbuddy.r1client;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 小智语音 MCP → 本机 EchoService(8080) Home Assistant 智能家居桥接：
 *   self.r1home.query    → POST http://127.0.0.1:8080/api/ha/query
 *   self.r1home.control  → POST http://127.0.0.1:8080/api/ha/call
 *   self.r1home.scene    → POST http://127.0.0.1:8080/api/ha/scene
 *
 * 所有 HA 地址、长期令牌与安全保护词统一保存在 8080 HomeSvc，语音 / PC / 移动端完全同源。
 */
public final class HomeMcp {

    private static final String BASE = "http://127.0.0.1:8080";

    private HomeMcp() {
    }

    public static String mcp(String tool, JSONObject args) {
        if (args == null) args = new JSONObject();
        try {
            JSONObject body = new JSONObject();
            String path;
            if ("query".equals(tool)) {
                path = "/api/ha/query";
                body.put("q", args.optString("keyword", args.optString("q", args.optString("name", ""))));
                body.put("domain", args.optString("domain", ""));
            } else if ("control".equals(tool)) {
                path = "/api/ha/call";
                body.put("entity_id", args.optString("entity_id", ""));
                body.put("name", args.optString("name", args.optString("device", "")));
                body.put("domain", args.optString("domain", ""));
                body.put("action", args.optString("action", "turn_on"));
                if (args.has("value") && !args.isNull("value")) {
                    body.put("value", String.valueOf(args.opt("value")));
                }
                body.put("mode", args.optString("mode", ""));
                body.put("all", args.optBoolean("all", false));
                body.put("voice", true);
            } else if ("scene".equals(tool)) {
                path = "/api/ha/scene";
                body.put("entity_id", args.optString("entity_id", ""));
                body.put("name", args.optString("name", args.optString("scene", "")));
            } else {
                return "ERR 未知智能家居工具：" + tool;
            }

            String raw = postJson(BASE + path, body.toString(), 15000);
            JSONObject res = new JSONObject(raw);
            String msg = res.optString("msg", "");
            if (res.optBoolean("ok", false)) {
                return msg.length() > 0 ? msg : "已执行";
            }
            return "ERR " + (msg.length() > 0 ? msg : "执行失败");
        } catch (Throwable t) {
            return "ERR 智能家居服务调用失败：" + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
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
