package cn.workbuddy.r1client;

import android.content.Context;
import android.os.Environment;
import android.util.Base64;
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
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * 配置备份与恢复模块（零外部依赖）。
 *
 * <p>功能：
 * <ul>
 *   <li>导出/导入 JSON：打包 device files/ 下的全部配置与收藏/闹钟，并自动汇总 player（:8080）灯光/引擎偏好</li>
 *   <li>本地自动/手动备份：落盘至 /sdcard/R1XiaoZhi/backups（卸载/重刷 APK 不丢），按保留份数自动清理</li>
 *   <li>导入前自动做 pre-import 安全备份，防误操作覆盖</li>
 * </ul></p>
 */
public final class ConfigBackup {

    private static final String TAG = "R1CONFIGBAK";
    private static final String DIR_REL = "R1XiaoZhi/backups";
    private static final String F_INTERVAL = "config_backup_interval";
    private static final String F_KEEP = "config_backup_keep";
    private static final String PLAYER_URL = "http://127.0.0.1:8080/api/config/player";
    private static final int DEFAULT_INTERVAL = 24;   // 小时（0 = 关闭自动备份）
    private static final int DEFAULT_KEEP = 10;       // 保留份数
    private static final long MAX_FILE = 512L * 1024L;
    private static final long MAX_TOTAL = 4L * 1024L * 1024L;
    private static final int MAX_FILES = 128;

    private static final Object LOCK = new Object();
    private static Context app;
    private static volatile boolean running = false;

    private ConfigBackup() {
    }

    public static void init(Context ctx) {
        if (ctx == null) {
            return;
        }
        app = ctx.getApplicationContext();
        if (running) {
            return;
        }
        running = true;
        Thread worker = new Thread(new Runnable() {
            public void run() {
                try {
                    Thread.sleep(60000L);
                } catch (InterruptedException e) {
                    return;
                }
                while (running) {
                    try {
                        maybeAutoBackup();
                    } catch (Throwable t) {
                        Log.w(TAG, "auto backup tick: " + t);
                    }
                    try {
                        Thread.sleep(30 * 60 * 1000L);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }, "r1-config-backup");
        worker.setDaemon(true);
        worker.start();
    }

    public static int interval() {
        int v = readInt(F_INTERVAL, DEFAULT_INTERVAL);
        if (v < 0) {
            v = 0;
        }
        if (v > 720) {
            v = 720;
        }
        return v;
    }

    public static int keep() {
        int v = readInt(F_KEEP, DEFAULT_KEEP);
        if (v < 1) {
            v = 1;
        }
        if (v > 50) {
            v = 50;
        }
        return v;
    }

    public static String savePrefs(String intervalStr, String keepStr) {
        StringBuilder sb = new StringBuilder();
        if (intervalStr != null) {
            try {
                int v = Integer.parseInt(intervalStr.trim());
                if (v < 0) v = 0;
                if (v > 720) v = 720;
                writeText(new File(app.getFilesDir(), F_INTERVAL), String.valueOf(v));
                sb.append("backupInterval=").append(v).append("h ");
            } catch (Throwable ignored) {
            }
        }
        if (keepStr != null) {
            try {
                int v = Integer.parseInt(keepStr.trim());
                if (v < 1) v = 1;
                if (v > 50) v = 50;
                writeText(new File(app.getFilesDir(), F_KEEP), String.valueOf(v));
                sb.append("backupKeep=").append(v).append(" ");
            } catch (Throwable ignored) {
            }
        }
        return sb.toString().trim();
    }

    public static File dir() {
        try {
            File ext = Environment.getExternalStorageDirectory();
            if (ext != null) {
                File d = new File(ext, DIR_REL);
                if (d.isDirectory() || d.mkdirs()) {
                    return d;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            File sd = new File("/sdcard/" + DIR_REL);
            if (sd.isDirectory() || sd.mkdirs()) {
                return sd;
            }
        } catch (Throwable ignored) {
        }
        if (app != null) {
            File fb = new File(app.getFilesDir(), "backups");
            if (fb.isDirectory() || fb.mkdirs()) {
                return fb;
            }
        }
        return null;
    }

    public static String dirPath() {
        File d = dir();
        return d == null ? "" : d.getAbsolutePath();
    }

    public static JSONObject statusJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("interval", interval());
            o.put("keep", keep());
            o.put("dir", dirPath());
            List<File> fs = listFiles();
            o.put("count", fs.size());
            o.put("last", fs.isEmpty() ? "" : fs.get(0).getName());
        } catch (Throwable ignored) {
        }
        return o;
    }

    private static boolean eligible(File f) {
        if (f == null || !f.isFile()) {
            return false;
        }
        String n = f.getName();
        if (n.length() == 0 || n.startsWith(".")) {
            return false;
        }
        String nl = n.toLowerCase();
        if (nl.equals("r1client.log") || nl.endsWith(".log") || nl.endsWith(".tmp")
                || nl.endsWith(".part") || nl.endsWith(".so") || nl.endsWith(".dex")
                || nl.endsWith(".apk") || nl.equals("libr1opus.so") || nl.equals("libcuid.so")) {
            return false;
        }
        if (f.length() > MAX_FILE) {
            Log.w(TAG, "skip too large config file: " + n + " (" + f.length() + "B)");
            return false;
        }
        return true;
    }

    public static JSONObject exportJson(boolean includePlayer) {
        JSONObject root = new JSONObject();
        try {
            root.put("schema", 1);
            root.put("product", "R1XiaoZhi");
            root.put("version", XzBootstrap.VERSION);
            root.put("createdAt", nowIso());

            JSONObject dev = new JSONObject();
            JSONObject filesObj = new JSONObject();
            File[] fs = app == null ? null : app.getFilesDir().listFiles();
            long total = 0;
            int cnt = 0;
            if (fs != null) {
                for (int i = 0; i < fs.length; i++) {
                    File f = fs[i];
                    if (!eligible(f)) {
                        continue;
                    }
                    if (cnt >= MAX_FILES || total + f.length() > MAX_TOTAL) {
                        break;
                    }
                    try {
                        byte[] raw = readBytes(f);
                        JSONObject item = new JSONObject();
                        item.put("size", raw.length);
                        item.put("mtime", f.lastModified());
                        if (isUtf8Text(raw)) {
                            item.put("enc", "text");
                            item.put("data", new String(raw, "UTF-8"));
                        } else {
                            item.put("enc", "b64");
                            item.put("data", Base64.encodeToString(raw, Base64.NO_WRAP));
                        }
                        filesObj.put(f.getName(), item);
                        total += raw.length;
                        cnt++;
                    } catch (Throwable t) {
                        Log.w(TAG, "read config file " + f.getName() + ": " + t);
                    }
                }
            }
            dev.put("files", filesObj);
            root.put("device", dev);

            if (includePlayer) {
                JSONObject pl = fetchPlayer();
                if (pl != null) {
                    root.put("player", pl);
                }
            }
            root.put("ok", true);
        } catch (Throwable t) {
            try {
                root.put("ok", false);
                root.put("msg", "导出失败：" + t);
            } catch (Throwable ignored) {
            }
        }
        return root;
    }

    public static JSONObject backupNow(String prefix) {
        synchronized (LOCK) {
            JSONObject r = new JSONObject();
            try {
                File d = dir();
                if (d == null) {
                    r.put("ok", false);
                    r.put("msg", "无法创建备份目录");
                    return r;
                }
                String pf = "pre-import".equals(prefix) ? "pre-import-" : "r1-config-";
                String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
                String name = pf + ts + ".json";
                File tmp = new File(d, name + ".tmp");
                File out = new File(d, name);
                JSONObject data = exportJson(true);
                writeText(tmp, data.toString(2));
                if (!tmp.renameTo(out)) {
                    writeText(out, data.toString(2));
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
                prune();
                r.put("ok", true);
                r.put("name", name);
                r.put("path", out.getAbsolutePath());
                r.put("size", out.length());
                r.put("createdAt", data.optString("createdAt", ""));
                r.put("msg", "已备份到 " + name);
            } catch (Throwable t) {
                try {
                    r.put("ok", false);
                    r.put("msg", "写备份文件失败：" + t);
                } catch (Throwable ignored) {
                }
            }
            return r;
        }
    }

    public static JSONObject listBackupsJson() {
        JSONObject r = new JSONObject();
        try {
            List<File> fs = listFiles();
            JSONArray arr = new JSONArray();
            for (int i = 0; i < fs.size(); i++) {
                File f = fs.get(i);
                JSONObject it = new JSONObject();
                it.put("name", f.getName());
                it.put("size", f.length());
                it.put("mtime", f.lastModified());
                it.put("type", f.getName().startsWith("pre-import-") ? "pre-import" : "backup");
                arr.put(it);
            }
            r.put("ok", true);
            r.put("dir", dirPath());
            r.put("interval", interval());
            r.put("keep", keep());
            r.put("list", arr);
        } catch (Throwable t) {
            try {
                r.put("ok", false);
                r.put("msg", "读取备份列表失败：" + t);
                r.put("list", new JSONArray());
            } catch (Throwable ignored) {
            }
        }
        return r;
    }

    public static JSONObject restoreBackup(String name) {
        try {
            File f = resolveBackupFile(name);
            String raw = new String(readBytes(f), "UTF-8");
            return importJson(raw);
        } catch (Throwable t) {
            JSONObject r = new JSONObject();
            try {
                r.put("ok", false);
                r.put("msg", "恢复失败：" + t.getMessage());
            } catch (Throwable ignored) {
            }
            return r;
        }
    }

    public static JSONObject importJson(String rawJson) {
        synchronized (LOCK) {
            JSONObject r = new JSONObject();
            try {
                if (rawJson == null || rawJson.trim().length() == 0) {
                    throw new Exception("配置内容为空");
                }
                if (rawJson.length() > MAX_TOTAL) {
                    throw new Exception("配置总大小过大");
                }
                JSONObject root = new JSONObject(rawJson);
                JSONObject dev = root.optJSONObject("device");
                JSONObject files = dev == null ? null : dev.optJSONObject("files");
                if (files == null) {
                    throw new Exception("JSON 缺少 device.files 字段");
                }

                // 1) 预校验全部文件名与大小
                Iterator<String> it = files.keys();
                int count = 0;
                while (it.hasNext()) {
                    String fn = it.next();
                    if (!isSafeFilename(fn)) {
                        throw new Exception("配置包含非法文件名：" + fn);
                    }
                    count++;
                    if (count > MAX_FILES) {
                        throw new Exception("配置项数量超限");
                    }
                }

                // 2) 导入前自动做一次 pre-import 安全备份
                JSONObject safe = backupNow("pre-import");

                // 3) 写入 device 配置
                int written = 0;
                int failed = 0;
                File baseDir = app.getFilesDir();
                Iterator<String> it2 = files.keys();
                while (it2.hasNext()) {
                    String fn = it2.next();
                    JSONObject item = files.optJSONObject(fn);
                    if (item == null) {
                        continue;
                    }
                    try {
                        String enc = item.optString("enc", "text");
                        String data = item.optString("data", "");
                        byte[] bytes = "b64".equals(enc)
                                ? Base64.decode(data, Base64.DEFAULT)
                                : data.getBytes("UTF-8");
                        if (bytes.length > MAX_FILE) {
                            failed++;
                            continue;
                        }
                        File dst = new File(baseDir, fn);
                        FileOutputStream fos = new FileOutputStream(dst, false);
                        try {
                            fos.write(bytes);
                        } finally {
                            fos.close();
                        }
                        written++;
                    } catch (Throwable t) {
                        failed++;
                        Log.w(TAG, "import write " + fn + ": " + t);
                    }
                }

                // 4) 可选：回写 player 侧灯光/引擎偏好
                boolean playerOk = false;
                JSONObject pl = root.optJSONObject("player");
                if (pl != null) {
                    playerOk = pushPlayer(pl);
                }

                r.put("ok", true);
                r.put("written", written);
                r.put("failed", failed);
                r.put("playerOk", playerOk);
                r.put("safetyBackup", safe.optString("name", ""));
                r.put("msg", "已恢复 " + written + " 项设备配置"
                        + (playerOk ? " + 播放器偏好" : "")
                        + (safe.optBoolean("ok", false) ? "（导入前已备份 " + safe.optString("name", "") + "）" : "")
                        + "；建议重启小智使全部启动项生效");
            } catch (Throwable t) {
                try {
                    r.put("ok", false);
                    r.put("msg", "导入失败：" + t.getMessage());
                } catch (Throwable ignored) {
                }
            }
            return r;
        }
    }

    private static void maybeAutoBackup() {
        int h = interval();
        if (h <= 0) {
            return;
        }
        List<File> fs = listFiles();
        long latest = 0;
        for (int i = 0; i < fs.size(); i++) {
            File f = fs.get(i);
            if (!f.getName().startsWith("pre-import-")) {
                latest = f.lastModified();
                break;
            }
        }
        if (System.currentTimeMillis() - latest >= h * 3600L * 1000L) {
            backupNow("auto");
        }
    }

    private static List<File> listFiles() {
        List<File> out = new ArrayList<File>();
        File d = dir();
        if (d == null) {
            return out;
        }
        File[] fs = d.listFiles();
        if (fs == null) {
            return out;
        }
        for (int i = 0; i < fs.length; i++) {
            File f = fs[i];
            if (f.isFile() && f.getName().endsWith(".json")
                    && (f.getName().startsWith("r1-config-")
                        || f.getName().startsWith("pre-import-"))) {
                out.add(f);
            }
        }
        Collections.sort(out, new Comparator<File>() {
            public int compare(File a, File b) {
                long da = a.lastModified(), db = b.lastModified();
                return da == db ? b.getName().compareTo(a.getName()) : (db > da ? 1 : -1);
            }
        });
        return out;
    }

    private static void prune() {
        int maxKeep = keep();
        List<File> fs = listFiles();
        int keptNormal = 0;
        int keptPre = 0;
        for (int i = 0; i < fs.size(); i++) {
            File f = fs.get(i);
            if (f.getName().startsWith("pre-import-")) {
                keptPre++;
                if (keptPre > 5) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            } else {
                keptNormal++;
                if (keptNormal > maxKeep) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        }
    }

    private static File resolveBackupFile(String name) throws Exception {
        if (name == null || name.trim().length() == 0) {
            throw new Exception("缺少备份名");
        }
        String n = name.trim();
        if (n.contains("/") || n.contains("\\") || n.contains("..")
                || !n.endsWith(".json")
                || (!n.startsWith("r1-config-") && !n.startsWith("pre-import-"))) {
            throw new Exception("备份名不合法");
        }
        File d = dir();
        File f = d == null ? null : new File(d, n);
        if (f == null || !f.isFile()) {
            throw new Exception("备份不存在");
        }
        if (f.length() > MAX_TOTAL) {
            throw new Exception("备份文件过大");
        }
        return f;
    }

    private static boolean isSafeFilename(String n) {
        if (n == null || n.length() == 0 || n.length() > 80) {
            return false;
        }
        if (n.startsWith(".") || n.contains("/") || n.contains("\\") || n.contains("..")) {
            return false;
        }
        String nl = n.toLowerCase();
        return !(nl.endsWith(".so") || nl.endsWith(".dex") || nl.endsWith(".apk") || nl.endsWith(".log"));
    }

    private static JSONObject fetchPlayer() {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(PLAYER_URL).openConnection();
            c.setConnectTimeout(2000);
            c.setReadTimeout(2500);
            c.setRequestMethod("GET");
            if (c.getResponseCode() == 200) {
                String s = readStream(c.getInputStream());
                return new JSONObject(s);
            }
        } catch (Throwable t) {
            Log.i(TAG, "player config not available: " + t);
        } finally {
            if (c != null) {
                try { c.disconnect(); } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static boolean pushPlayer(JSONObject pl) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(PLAYER_URL).openConnection();
            c.setConnectTimeout(2000);
            c.setReadTimeout(2500);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] b = pl.toString().getBytes("UTF-8");
            c.setFixedLengthStreamingMode(b.length);
            OutputStream os = c.getOutputStream();
            os.write(b);
            os.flush();
            os.close();
            return c.getResponseCode() == 200;
        } catch (Throwable t) {
            Log.w(TAG, "push player config: " + t);
            return false;
        } finally {
            if (c != null) {
                try { c.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    private static boolean isUtf8Text(byte[] raw) {
        for (int i = 0; i < raw.length; i++) {
            int b = raw[i] & 0xff;
            if (b == 0) {
                return false;
            }
        }
        return true;
    }

    private static byte[] readBytes(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            in.close();
        }
    }

    private static String readStream(InputStream in) throws Exception {
        if (in == null) {
            return "";
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        try {
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
        } finally {
            in.close();
        }
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static int readInt(String name, int def) {
        if (app == null) {
            return def;
        }
        try {
            File f = new File(app.getFilesDir(), name);
            if (!f.isFile()) {
                return def;
            }
            String s = new String(readBytes(f), "UTF-8").trim();
            return Integer.parseInt(s);
        } catch (Throwable t) {
            return def;
        }
    }

    private static void writeText(File f, String s) throws Exception {
        FileOutputStream fos = new FileOutputStream(f, false);
        try {
            fos.write(s.getBytes("UTF-8"));
        } finally {
            fos.close();
        }
    }

    private static String nowIso() {
        return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(new Date());
    }
}
