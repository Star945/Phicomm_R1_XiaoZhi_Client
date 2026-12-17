package cn.workbuddy.r1web;

import android.content.Context;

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
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 音箱常驻智能家居服务（Home Assistant 统一中枢，兼容米家 Xiaomi Home / Miot / 全生态设备）。
 *
 * <p>设计原则：
 * <ul>
 *   <li>配置统一落盘到音箱本地 {@code r1_home_cfg.json}，PC 控制台（/）、移动端（/m）、
 *       DeskView 桌搭小组件与小智语音 MCP（8088 {@code self.r1home.*}）共用同一份配置。</li>
 *   <li>仅依赖 JDK 标准 {@link HttpURLConnection} + {@code org.json}，兼容 Android 5.1 (API 22)。</li>
 *   <li>内置语音安全保护词（默认排除路由器/光猫/NAS/冰箱/总闸），防止误关关键设备断网。</li>
 * </ul>
 * </p>
 */
public final class HomeSvc {

    private static final String CFG_FILE = "r1_home_cfg.json";
    private static final String DEFAULT_DENY = "路由器,光猫,NAS,服务器,冰箱,总闸,router,modem";
    private static final long CACHE_TTL_MS = 10000L;

    private static final Set<String> CTRL_DOMAINS = new HashSet<String>();
    private static final Set<String> SENSOR_DOMAINS = new HashSet<String>();

    static {
        String[] cd = {
            "light", "switch", "climate", "fan", "cover",
            "scene", "script", "input_boolean", "humidifier",
            "vacuum", "lock", "media_player", "button"
        };
        for (int i = 0; i < cd.length; i++) CTRL_DOMAINS.add(cd[i]);
        SENSOR_DOMAINS.add("sensor");
        SENSOR_DOMAINS.add("binary_sensor");
    }

    private static Context sCtx;
    private static final Object LOCK = new Object();

    private static String sHaBase = "";
    private static String sHaToken = "";
    private static String sDenyWords = DEFAULT_DENY;

    private static JSONArray sCachedStates = null;
    private static long sCacheTs = 0L;

    private HomeSvc() {
    }

    public static void init(Context ctx) {
        if (ctx != null) sCtx = ctx.getApplicationContext();
        loadConfig();
    }

    private static File cfgFile() {
        File dir = (sCtx != null) ? sCtx.getFilesDir() : new File("/data/data/com.phicomm.speaker.player/files");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, CFG_FILE);
    }

    private static void loadConfig() {
        synchronized (LOCK) {
            try {
                File f = cfgFile();
                if (!f.exists()) return;
                String raw = readFileUtf8(f);
                if (raw == null || raw.trim().length() == 0) return;
                JSONObject o = new JSONObject(raw);
                sHaBase = normBase(o.optString("haBase", ""));
                sHaToken = o.optString("haToken", "").trim();
                if (o.has("denyWords")) {
                    sDenyWords = o.optString("denyWords", DEFAULT_DENY);
                }
            } catch (Throwable t) {
                Boot.log("HomeSvc loadConfig: " + t);
            }
        }
    }

    private static void saveConfigToDisk() {
        synchronized (LOCK) {
            try {
                JSONObject o = new JSONObject();
                o.put("haBase", sHaBase);
                o.put("haToken", sHaToken);
                o.put("denyWords", sDenyWords);
                writeFileUtf8(cfgFile(), o.toString());
            } catch (Throwable t) {
                Boot.log("HomeSvc saveConfig: " + t);
            }
        }
    }

    private static String normBase(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.length() == 0) return "";
        if (!s.startsWith("http://") && !s.startsWith("https://")) {
            s = "http://" + s;
        }
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    public static boolean isConfigured() {
        synchronized (LOCK) {
            return sHaBase.length() > 0 && sHaToken.length() > 0;
        }
    }

    public static JSONObject configJson() {
        JSONObject o = new JSONObject();
        synchronized (LOCK) {
            try {
                o.put("ok", true);
                o.put("configured", sHaBase.length() > 0 && sHaToken.length() > 0);
                o.put("haBase", sHaBase);
                o.put("hasToken", sHaToken.length() > 0);
                o.put("tokenMask", maskToken(sHaToken));
                o.put("denyWords", sDenyWords);
            } catch (Throwable ignored) {}
        }
        return o;
    }

    private static String maskToken(String tk) {
        if (tk == null || tk.length() == 0) return "";
        if (tk.length() <= 10) return "******";
        return tk.substring(0, 6) + "…" + tk.substring(tk.length() - 4);
    }

    public static JSONObject saveConfig(String haBase, String haToken, String denyWords, boolean clearToken) {
        synchronized (LOCK) {
            if (haBase != null) sHaBase = normBase(haBase);
            if (clearToken) {
                sHaToken = "";
            } else if (haToken != null && haToken.trim().length() > 0) {
                sHaToken = haToken.trim();
            }
            if (denyWords != null) sDenyWords = denyWords.trim();
            sCachedStates = null;
            sCacheTs = 0L;
        }
        saveConfigToDisk();
        JSONObject r = configJson();
        try {
            r.put("msg", isConfigured() ? "Home Assistant 配置已保存（全端同步生效）" : "已保存，请补全 HA 地址和长期令牌");
        } catch (Throwable ignored) {}
        return r;
    }

    /** 测试与 Home Assistant 的连通性与鉴权，同时统计可用设备数。 */
    public static JSONObject testConnection() {
        JSONObject out = new JSONObject();
        String base, token;
        synchronized (LOCK) {
            base = sHaBase;
            token = sHaToken;
        }
        if (base.length() == 0) return fail("请先填写 Home Assistant 地址（如 http://192.168.123.28:8123）");
        if (token.length() == 0) return fail("请先填写 Home Assistant 长期访问令牌（Long-Lived Access Token）");
        try {
            HttpRes hr = httpReq("GET", base + "/api/", token, null, 6000);
            if (hr.code == 401 || hr.code == 403) {
                return fail("HA 令牌无效或已过期（HTTP " + hr.code + "），请重新生成长期令牌");
            }
            if (hr.code < 200 || hr.code >= 300) {
                return fail("连接 HA 失败（HTTP " + hr.code + "）" + shortErr(hr.body));
            }
            JSONArray states = fetchRawStates(true);
            int ctrlCnt = 0, sensorCnt = 0, sceneCnt = 0;
            for (int i = 0; i < states.length(); i++) {
                JSONObject st = states.optJSONObject(i);
                if (st == null) continue;
                String d = domainOf(st.optString("entity_id", ""));
                if ("scene".equals(d) || "script".equals(d)) sceneCnt++;
                else if (CTRL_DOMAINS.contains(d)) ctrlCnt++;
                else if (SENSOR_DOMAINS.contains(d)) sensorCnt++;
            }
            out.put("ok", true);
            out.put("ctrlCount", ctrlCnt);
            out.put("sceneCount", sceneCnt);
            out.put("sensorCount", sensorCnt);
            out.put("msg", "已连通 HA！发现可控设备 " + ctrlCnt + " 个、场景/脚本 " + sceneCnt + " 个、传感器 " + sensorCnt + " 个");
            return out;
        } catch (Throwable t) {
            return fail("连接 " + base + " 失败：" + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
        }
    }

    /** 列出整理后的设备、场景与温湿度/关键传感器（供 PC / /m / DeskView 使用）。 */
    public static JSONObject listDevices(String query, String domainFilter, boolean refresh) {
        if (!isConfigured()) {
            JSONObject o = new JSONObject();
            try {
                o.put("ok", false);
                o.put("configured", false);
                o.put("msg", "尚未配置 Home Assistant，请先点「源配置」填写 HA 地址与令牌");
                o.put("devices", new JSONArray());
                o.put("scenes", new JSONArray());
                o.put("sensors", new JSONArray());
            } catch (Throwable ignored) {}
            return o;
        }
        try {
            JSONArray raw = fetchRawStates(refresh);
            String qn = normText(query);
            String df = (domainFilter == null) ? "" : domainFilter.trim().toLowerCase(Locale.ROOT);
            List<JSONObject> devices = new ArrayList<JSONObject>();
            List<JSONObject> scenes = new ArrayList<JSONObject>();
            List<JSONObject> sensors = new ArrayList<JSONObject>();

            for (int i = 0; i < raw.length(); i++) {
                JSONObject st = raw.optJSONObject(i);
                if (st == null) continue;
                String eid = st.optString("entity_id", "");
                String d = domainOf(eid);
                if (!CTRL_DOMAINS.contains(d) && !SENSOR_DOMAINS.contains(d)) continue;
                if (df.length() > 0 && !df.equals(d)) continue;

                JSONObject item = buildEntityItem(st);
                if (item == null) continue;
                if (qn.length() > 0) {
                    String nameN = normText(item.optString("name", ""));
                    String idN = normText(eid);
                    if (nameN.indexOf(qn) < 0 && idN.indexOf(qn) < 0 && scoreMatch(qn, item.optString("name", ""), eid) < 30) {
                        continue;
                    }
                }
                if ("scene".equals(d) || "script".equals(d)) {
                    scenes.add(item);
                } else if (SENSOR_DOMAINS.contains(d)) {
                    if (isUsefulSensor(item) || qn.length() > 0) {
                        sensors.add(item);
                    }
                } else {
                    devices.add(item);
                }
            }

            sortEntities(devices);
            sortEntities(scenes);
            sortEntities(sensors);

            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("configured", true);
            out.put("devices", toJsonArray(devices, 200));
            out.put("scenes", toJsonArray(scenes, 80));
            out.put("sensors", toJsonArray(sensors, 80));
            out.put("msg", "设备 " + devices.size() + " · 场景 " + scenes.size() + " · 传感器 " + sensors.size());
            return out;
        } catch (Throwable t) {
            return fail("拉取 HA 设备失败：" + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
        }
    }

    /** 语音 MCP 专用查询（返回自然中文摘要，控制长度以节省模型上下文）。 */
    public static JSONObject queryForVoice(String query, String domainFilter) {
        if (!isConfigured()) {
            return fail("尚未配置 Home Assistant，请先在音箱网页控制台的「源配置」里填写 HA 地址和长期令牌");
        }
        try {
            JSONArray raw = fetchRawStates(true);
            String q = (query == null) ? "" : query.trim();
            String df = (domainFilter == null) ? "" : domainFilter.trim().toLowerCase(Locale.ROOT);
            List<ScoredEntity> hits = new ArrayList<ScoredEntity>();
            List<JSONObject> fallbackCtrl = new ArrayList<JSONObject>();
            List<JSONObject> fallbackEnv = new ArrayList<JSONObject>();

            for (int i = 0; i < raw.length(); i++) {
                JSONObject st = raw.optJSONObject(i);
                if (st == null) continue;
                String eid = st.optString("entity_id", "");
                String d = domainOf(eid);
                if (!CTRL_DOMAINS.contains(d) && !SENSOR_DOMAINS.contains(d)) continue;
                if (df.length() > 0 && !df.equals(d)) continue;
                JSONObject item = buildEntityItem(st);
                if (item == null) continue;

                if (q.length() > 0) {
                    int sc = scoreMatch(q, item.optString("name", ""), eid);
                    if (isEnvQuery(q) && isUsefulSensor(item)) sc += 25;
                    if (sc >= 35) hits.add(new ScoredEntity(item, sc));
                } else {
                    if (CTRL_DOMAINS.contains(d)) fallbackCtrl.add(item);
                    else if (isUsefulSensor(item)) fallbackEnv.add(item);
                }
            }

            StringBuilder sb = new StringBuilder();
            if (q.length() > 0) {
                Collections.sort(hits, new Comparator<ScoredEntity>() {
                    public int compare(ScoredEntity a, ScoredEntity b) { return b.score - a.score; }
                });
                if (hits.isEmpty()) {
                    return okMsg("没有在 Home Assistant 里找到与「" + q + "」相关的设备或传感器");
                }
                int lim = Math.min(hits.size(), 12);
                sb.append("找到 ").append(hits.size()).append(" 项相关状态：");
                for (int i = 0; i < lim; i++) {
                    if (i > 0) sb.append("；");
                    sb.append(describeEntityBrief(hits.get(i).item));
                }
            } else {
                sortEntities(fallbackCtrl);
                sortEntities(fallbackEnv);
                int cLim = Math.min(fallbackCtrl.size(), 18);
                sb.append("共接入 ").append(fallbackCtrl.size()).append(" 个可控设备");
                if (cLim > 0) {
                    sb.append("：");
                    for (int i = 0; i < cLim; i++) {
                        if (i > 0) sb.append("、");
                        sb.append(describeEntityBrief(fallbackCtrl.get(i)));
                    }
                }
                int sLim = Math.min(fallbackEnv.size(), 6);
                if (sLim > 0) {
                    sb.append("。环境传感器：");
                    for (int i = 0; i < sLim; i++) {
                        if (i > 0) sb.append("、");
                        sb.append(describeEntityBrief(fallbackEnv.get(i)));
                    }
                }
            }
            return okMsg(sb.toString());
        } catch (Throwable t) {
            return fail("查询 HA 状态失败：" + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
        }
    }

    /** 统一设备控制入口（网页精准 entity_id 或语音中文名模糊匹配，支持批量控制某房间所有同类设备）。 */
    public static JSONObject control(String entityId, String name, String domainHint,
                                     String action, String value, String mode,
                                     boolean batchAll, boolean fromVoice) {
        if (!isConfigured()) {
            return fail("尚未配置 Home Assistant，请先在网页「源配置」填写 HA 地址和长期令牌");
        }
        String act = normalizeAction(action, mode, value);
        String dHint = (domainHint == null) ? "" : domainHint.trim().toLowerCase(Locale.ROOT);
        if (dHint.length() == 0) {
            if ("set_brightness".equals(act)) dHint = "light";
            else if ("set_temp".equals(act) || "set_hvac".equals(act)) dHint = "climate";
            else if ("set_position".equals(act)) dHint = "cover";
            else if ("set_speed".equals(act)) dHint = "fan";
            else if ("scene".equals(act)) dHint = "scene";
        }
        String rawName = (name == null) ? "" : name.trim();
        if (!batchAll && (rawName.indexOf("所有") >= 0 || rawName.indexOf("全部") >= 0 || rawName.indexOf("全屋") >= 0)) {
            batchAll = true;
        }

        try {
            JSONArray raw = fetchRawStates(false);
            List<JSONObject> targets = new ArrayList<JSONObject>();

            if (entityId != null && entityId.trim().length() > 0) {
                String want = entityId.trim();
                for (int i = 0; i < raw.length(); i++) {
                    JSONObject st = raw.optJSONObject(i);
                    if (st != null && want.equalsIgnoreCase(st.optString("entity_id", ""))) {
                        JSONObject item = buildEntityItem(st);
                        if (item != null) targets.add(item);
                        break;
                    }
                }
                if (targets.isEmpty()) {
                    JSONObject stub = new JSONObject();
                    stub.put("id", want);
                    stub.put("domain", domainOf(want));
                    stub.put("name", rawName.length() > 0 ? rawName : want);
                    targets.add(stub);
                }
            } else {
                if (rawName.length() == 0) {
                    return fail("请告诉我要控制哪个设备（例如「客厅灯」「卧室空调」）");
                }
                String cleanQ = stripBulkWords(rawName);
                String inferredDom = dHint.length() > 0 ? dHint : inferDomainFromName(rawName);
                List<ScoredEntity> scored = new ArrayList<ScoredEntity>();
                for (int i = 0; i < raw.length(); i++) {
                    JSONObject st = raw.optJSONObject(i);
                    if (st == null) continue;
                    String eid = st.optString("entity_id", "");
                    String d = domainOf(eid);
                    if (!CTRL_DOMAINS.contains(d)) continue;
                    if (dHint.length() > 0 && !dHint.equals(d) && !("scene".equals(dHint) && "script".equals(d))) {
                        continue;
                    }
                    JSONObject item = buildEntityItem(st);
                    if (item == null) continue;
                    int sc = scoreMatch(cleanQ.length() > 0 ? cleanQ : rawName, item.optString("name", ""), eid);
                    if (inferredDom.length() > 0 && inferredDom.equals(d)) sc += 25;
                    if (batchAll && cleanQ.length() == 0 && inferredDom.length() > 0 && inferredDom.equals(d)) {
                        sc = Math.max(sc, 60);
                    }
                    if (sc >= 40) scored.add(new ScoredEntity(item, sc));
                }
                Collections.sort(scored, new Comparator<ScoredEntity>() {
                    public int compare(ScoredEntity a, ScoredEntity b) { return b.score - a.score; }
                });
                if (scored.isEmpty()) {
                    return fail("在 Home Assistant 中找不到匹配「" + rawName + "」的设备");
                }
                if (batchAll) {
                    int top = scored.get(0).score;
                    int floor = Math.max(45, top - 35);
                    for (int i = 0; i < scored.size() && targets.size() < 12; i++) {
                        if (scored.get(i).score >= floor) targets.add(scored.get(i).item);
                    }
                } else {
                    targets.add(scored.get(0).item);
                }
            }

            List<String> doneNames = new ArrayList<String>();
            List<String> blocked = new ArrayList<String>();
            String lastErr = "";

            for (int i = 0; i < targets.size(); i++) {
                JSONObject t = targets.get(i);
                String eid = t.optString("id", "");
                String nm = t.optString("name", eid);
                String dom = t.optString("domain", domainOf(eid));

                if (fromVoice && ("turn_off".equals(act) || "toggle".equals(act)) && isDenied(nm, eid)) {
                    blocked.add(nm);
                    continue;
                }
                String stNow = t.optString("state", "");
                String err = dispatchHaService(dom, eid, act, value, mode, stNow);
                if (err == null) {
                    doneNames.add(nm);
                } else {
                    lastErr = err;
                }
            }

            invalidateCache();

            if (doneNames.isEmpty()) {
                if (!blocked.isEmpty()) {
                    return fail("出于安全保护，拒绝语音关闭「" + joinStrings(blocked, "、") + "」（可在网页源配置中调整保护词）");
                }
                return fail(lastErr.length() > 0 ? lastErr : "控制失败");
            }

            String summary = formatActionResult(doneNames, act, value, mode);
            if (!blocked.isEmpty()) {
                summary += "（已跳过受保护设备：" + joinStrings(blocked, "、") + "）";
            }
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("msg", summary);
            out.put("count", doneNames.size());
            if (targets.size() == 1) {
                out.put("entity_id", targets.get(0).optString("id", ""));
                out.put("name", targets.get(0).optString("name", ""));
            }
            return out;
        } catch (Throwable t) {
            return fail("控制 HA 设备失败：" + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
        }
    }

    public static JSONObject activateScene(String entityId, String name) {
        return control(entityId, name, "scene", "turn_on", "", "", false, false);
    }

    private static String dispatchHaService(String domain, String eid, String act, String value, String mode, String curState) {
        String base, token;
        synchronized (LOCK) {
            base = sHaBase;
            token = sHaToken;
        }
        try {
            String svcDomain = domain;
            String svc = "turn_on";
            JSONObject payload = new JSONObject();
            payload.put("entity_id", eid);

            if ("scene".equals(domain) || "script".equals(domain)) {
                svc = "turn_on";
            } else if ("button".equals(domain)) {
                svc = "press";
            } else if ("cover".equals(domain)) {
                if ("turn_off".equals(act) || "close".equals(act)) svc = "close_cover";
                else if ("stop".equals(act)) svc = "stop_cover";
                else if ("toggle".equals(act)) svc = "toggle";
                else if ("set_position".equals(act)) {
                    svc = "set_cover_position";
                    int pos = clampInt(parseNum(value, 50), 0, 100);
                    payload.put("position", pos);
                } else svc = "open_cover";
            } else if ("climate".equals(domain)) {
                if ("turn_off".equals(act)) {
                    svc = "turn_off";
                } else if ("set_temp".equals(act)) {
                    svc = "set_temperature";
                    double tv = parseDouble(value, 25.0);
                    if (tv < 16.0) tv = 16.0;
                    if (tv > 32.0) tv = 32.0;
                    payload.put("temperature", tv);
                    String hm = mapHvacMode(mode);
                    if (hm.length() > 0) payload.put("hvac_mode", hm);
                } else if ("set_hvac".equals(act)) {
                    String hm = mapHvacMode(mode.length() > 0 ? mode : value);
                    if (hm.length() == 0) hm = "auto";
                    if ("off".equals(hm)) {
                        svc = "turn_off";
                    } else {
                        svc = "set_hvac_mode";
                        payload.put("hvac_mode", hm);
                    }
                } else if ("toggle".equals(act)) {
                    svc = (curState != null && curState.length() > 0 && !"off".equals(curState) && !"unavailable".equals(curState))
                            ? "turn_off" : "turn_on";
                } else {
                    svc = "turn_on";
                }
            } else if ("light".equals(domain)) {
                if ("turn_off".equals(act)) svc = "turn_off";
                else if ("toggle".equals(act)) svc = "toggle";
                else if ("set_brightness".equals(act)) {
                    svc = "turn_on";
                    int pct = clampInt(parseNum(value, 80), 1, 100);
                    payload.put("brightness_pct", pct);
                } else {
                    svc = "turn_on";
                    if (value != null && value.trim().length() > 0) {
                        int pct = parseNum(value, -1);
                        if (pct >= 1 && pct <= 100) payload.put("brightness_pct", pct);
                    }
                }
            } else if ("fan".equals(domain)) {
                if ("turn_off".equals(act)) svc = "turn_off";
                else if ("toggle".equals(act)) svc = "toggle";
                else if ("set_speed".equals(act)) {
                    svc = "set_percentage";
                    int pct = clampInt(parseNum(value, 50), 0, 100);
                    payload.put("percentage", pct);
                } else svc = "turn_on";
            } else if ("vacuum".equals(domain)) {
                if ("turn_off".equals(act) || "stop".equals(act)) svc = "return_to_base";
                else if ("pause".equals(act)) svc = "pause";
                else svc = "start";
            } else if ("lock".equals(domain)) {
                if ("turn_off".equals(act)) svc = "unlock";
                else svc = "lock";
            } else {
                if ("turn_off".equals(act)) svc = "turn_off";
                else if ("toggle".equals(act)) svc = "toggle";
                else svc = "turn_on";
            }

            HttpRes hr = httpReq("POST", base + "/api/services/" + svcDomain + "/" + svc,
                    token, payload.toString(), 8000);
            if (hr.code >= 200 && hr.code < 300) return null;
            return "HA 执行失败（HTTP " + hr.code + "）" + shortErr(hr.body);
        } catch (Throwable t) {
            return "请求 HA 失败：" + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
        }
    }

    private static JSONArray fetchRawStates(boolean force) throws Exception {
        long now = System.currentTimeMillis();
        String base, token;
        synchronized (LOCK) {
            if (!force && sCachedStates != null && (now - sCacheTs) < CACHE_TTL_MS) {
                return sCachedStates;
            }
            base = sHaBase;
            token = sHaToken;
        }
        HttpRes hr = httpReq("GET", base + "/api/states", token, null, 9000);
        if (hr.code == 401 || hr.code == 403) {
            throw new RuntimeException("HA 令牌鉴权失败 (HTTP " + hr.code + ")");
        }
        if (hr.code < 200 || hr.code >= 300) {
            throw new RuntimeException("HTTP " + hr.code + shortErr(hr.body));
        }
        JSONArray arr = new JSONArray(hr.body);
        synchronized (LOCK) {
            sCachedStates = arr;
            sCacheTs = System.currentTimeMillis();
        }
        return arr;
    }

    private static void invalidateCache() {
        synchronized (LOCK) {
            sCacheTs = 0L;
        }
    }

    private static JSONObject buildEntityItem(JSONObject st) {
        try {
            String eid = st.optString("entity_id", "");
            if (eid.length() == 0) return null;
            String d = domainOf(eid);
            JSONObject attrs = st.optJSONObject("attributes");
            String name = (attrs != null) ? attrs.optString("friendly_name", "").trim() : "";
            if (name.length() == 0) name = eid;
            String state = st.optString("state", "");

            JSONObject item = new JSONObject();
            item.put("id", eid);
            item.put("domain", d);
            item.put("name", name);
            item.put("state", state);

            if (attrs != null) {
                String unit = attrs.optString("unit_of_measurement", "");
                String dc = attrs.optString("device_class", "");
                if (unit.length() > 0) item.put("unit", unit);
                if (dc.length() > 0) item.put("deviceClass", dc);

                if ("light".equals(d)) {
                    if (attrs.has("brightness") && !attrs.isNull("brightness")) {
                        int b = attrs.optInt("brightness", 0);
                        item.put("brightnessPct", Math.max(1, Math.min(100, Math.round(b * 100.0f / 255.0f))));
                    }
                } else if ("climate".equals(d)) {
                    if (attrs.has("current_temperature") && !attrs.isNull("current_temperature")) {
                        item.put("currentTemp", attrs.optDouble("current_temperature"));
                    }
                    if (attrs.has("temperature") && !attrs.isNull("temperature")) {
                        item.put("targetTemp", attrs.optDouble("temperature"));
                    }
                } else if ("cover".equals(d)) {
                    if (attrs.has("current_position") && !attrs.isNull("current_position")) {
                        item.put("position", attrs.optInt("current_position", 0));
                    }
                } else if ("fan".equals(d)) {
                    if (attrs.has("percentage") && !attrs.isNull("percentage")) {
                        item.put("pct", attrs.optInt("percentage", 0));
                    }
                }
            }
            return item;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isUsefulSensor(JSONObject item) {
        String st = item.optString("state", "");
        if ("unavailable".equals(st) || "unknown".equals(st) || st.length() == 0) return false;
        String dc = item.optString("deviceClass", "").toLowerCase(Locale.ROOT);
        String unit = item.optString("unit", "");
        if ("temperature".equals(dc) || "humidity".equals(dc) || "pm25".equals(dc)
                || "illuminance".equals(dc) || "power".equals(dc) || "battery".equals(dc)
                || "door".equals(dc) || "window".equals(dc) || "motion".equals(dc) || "occupancy".equals(dc)) {
            return true;
        }
        return "°C".equals(unit) || "℃".equals(unit) || "%".equals(unit) || "W".equals(unit) || "lx".equals(unit);
    }

    private static boolean isEnvQuery(String q) {
        return q.indexOf("温度") >= 0 || q.indexOf("多少度") >= 0 || q.indexOf("湿度") >= 0
                || q.indexOf("空气") >= 0 || q.indexOf("PM") >= 0 || q.indexOf("传感器") >= 0;
    }

    private static String describeEntityBrief(JSONObject item) {
        String nm = item.optString("name", "");
        String d = item.optString("domain", "");
        String st = item.optString("state", "");
        String unit = item.optString("unit", "");
        if ("climate".equals(d)) {
            StringBuilder b = new StringBuilder(nm).append("(").append(hvacZh(st));
            if (item.has("targetTemp")) b.append(" 设定").append(trimNum(item.optDouble("targetTemp"))).append("℃");
            if (item.has("currentTemp")) b.append(" 室温").append(trimNum(item.optDouble("currentTemp"))).append("℃");
            return b.append(")").toString();
        }
        if ("light".equals(d)) {
            String s = "on".equals(st) ? "开" : ("off".equals(st) ? "关" : st);
            if ("on".equals(st) && item.has("brightnessPct")) s += " " + item.optInt("brightnessPct") + "%";
            return nm + "(" + s + ")";
        }
        if ("cover".equals(d)) {
            String s = "open".equals(st) ? "已开" : ("closed".equals(st) ? "已关" : st);
            if (item.has("position")) s += " " + item.optInt("position") + "%";
            return nm + "(" + s + ")";
        }
        if ("scene".equals(d) || "script".equals(d)) {
            return nm + "(场景)";
        }
        String stZh = "on".equals(st) ? "开" : ("off".equals(st) ? "关" : ("unavailable".equals(st) ? "离线" : st));
        return nm + "(" + stZh + unit + ")";
    }

    private static String hvacZh(String s) {
        if ("cool".equals(s)) return "制冷";
        if ("heat".equals(s)) return "制热";
        if ("dry".equals(s)) return "除湿";
        if ("fan_only".equals(s)) return "送风";
        if ("auto".equals(s) || "heat_cool".equals(s)) return "自动";
        if ("off".equals(s)) return "关闭";
        return s;
    }

    private static String mapHvacMode(String raw) {
        if (raw == null) return "";
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.length() == 0) return "";
        if ("cool".equals(s) || s.indexOf("制冷") >= 0 || s.indexOf("冷风") >= 0) return "cool";
        if ("heat".equals(s) || s.indexOf("制热") >= 0 || s.indexOf("暖风") >= 0) return "heat";
        if ("dry".equals(s) || s.indexOf("除湿") >= 0 || s.indexOf("抽湿") >= 0) return "dry";
        if ("fan_only".equals(s) || "fan".equals(s) || s.indexOf("送风") >= 0) return "fan_only";
        if ("auto".equals(s) || s.indexOf("自动") >= 0) return "auto";
        if ("off".equals(s) || s.indexOf("关") >= 0) return "off";
        return "";
    }

    private static String normalizeAction(String action, String mode, String value) {
        String a = (action == null) ? "" : action.trim().toLowerCase(Locale.ROOT);
        if (a.length() == 0) {
            if (mode != null && mode.trim().length() > 0) return "set_hvac";
            if (value != null && value.trim().length() > 0) return "set_temp";
            return "turn_on";
        }
        if ("on".equals(a) || "open".equals(a) || "start".equals(a) || "开启".equals(a) || "打开".equals(a)) return "turn_on";
        if ("off".equals(a) || "close".equals(a) || "关闭".equals(a) || "关掉".equals(a)) return "turn_off";
        if ("brightness".equals(a) || "set_brightness".equals(a) || "调亮".equals(a)) return "set_brightness";
        if ("temp".equals(a) || "temperature".equals(a) || "set_temp".equals(a) || "set_temperature".equals(a)) return "set_temp";
        if ("hvac".equals(a) || "mode".equals(a) || "set_hvac".equals(a) || "set_mode".equals(a)) return "set_hvac";
        if ("position".equals(a) || "set_position".equals(a)) return "set_position";
        if ("speed".equals(a) || "percentage".equals(a) || "set_speed".equals(a)) return "set_speed";
        return a;
    }

    private static String formatActionResult(List<String> names, String act, String value, String mode) {
        String label = joinStrings(names, "、");
        if ("turn_on".equals(act)) return "已打开「" + label + "」";
        if ("turn_off".equals(act)) return "已关闭「" + label + "」";
        if ("toggle".equals(act)) return "已切换「" + label + "」状态";
        if ("stop".equals(act)) return "已停止「" + label + "」";
        if ("set_brightness".equals(act)) return "已将「" + label + "」亮度调至 " + clampInt(parseNum(value, 80), 1, 100) + "%";
        if ("set_temp".equals(act)) {
            String hm = mapHvacMode(mode);
            return "已将「" + label + "」设为 " + trimNum(parseDouble(value, 25)) + "℃" + (hm.length() > 0 ? ("（" + hvacZh(hm) + "）") : "");
        }
        if ("set_hvac".equals(act)) {
            String hm = mapHvacMode(mode.length() > 0 ? mode : value);
            return "已将「" + label + "」切换为" + hvacZh(hm.length() > 0 ? hm : "auto") + "模式";
        }
        if ("set_position".equals(act)) return "已将「" + label + "」位置调至 " + clampInt(parseNum(value, 50), 0, 100) + "%";
        if ("set_speed".equals(act)) return "已将「" + label + "」风速调至 " + clampInt(parseNum(value, 50), 0, 100) + "%";
        return "已执行「" + label + "」";
    }

    private static boolean isDenied(String name, String eid) {
        String dw;
        synchronized (LOCK) {
            dw = sDenyWords;
        }
        if (dw == null || dw.trim().length() == 0) return false;
        String ln = (name == null ? "" : name).toLowerCase(Locale.ROOT);
        String le = (eid == null ? "" : eid).toLowerCase(Locale.ROOT);
        String[] parts = dw.split("[,，;；\\n\\r]+");
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].trim().toLowerCase(Locale.ROOT);
            if (p.length() == 0) continue;
            if (ln.indexOf(p) >= 0 || le.indexOf(p) >= 0) return true;
        }
        return false;
    }

    private static String inferDomainFromName(String s) {
        if (s == null) return "";
        if (s.indexOf("空调") >= 0 || s.indexOf("冷气") >= 0 || s.indexOf("暖气") >= 0) return "climate";
        if (s.indexOf("窗帘") >= 0 || s.indexOf("卷帘") >= 0 || s.indexOf("纱帘") >= 0) return "cover";
        if (s.indexOf("风扇") >= 0 || s.indexOf("电扇") >= 0 || s.indexOf("循环扇") >= 0 || s.indexOf("净化器") >= 0) return "fan";
        if (s.indexOf("加湿") >= 0) return "humidifier";
        if (s.indexOf("扫地") >= 0 || s.indexOf("拖地") >= 0) return "vacuum";
        if (s.indexOf("场景") >= 0 || s.indexOf("模式") >= 0) return "scene";
        if (s.indexOf("灯") >= 0) return "light";
        if (s.indexOf("插座") >= 0 || s.indexOf("开关") >= 0) return "switch";
        return "";
    }

    private static String stripBulkWords(String s) {
        return s.replace("所有", "").replace("全部", "").replace("全屋", "")
                .replace("的", "").replace("一下", "").trim();
    }

    private static int scoreMatch(String query, String name, String eid) {
        String qn = normText(query);
        if (qn.length() == 0) return 0;
        String nn = normText(name);
        String en = normText(eid);
        if (qn.equals(en)) return 1000;
        if (qn.equals(nn)) return 900;
        if (nn.indexOf(qn) >= 0) return 720 - Math.min(200, (nn.length() - qn.length()) * 8);
        if (qn.indexOf(nn) >= 0 && nn.length() >= 2) return 620 + Math.min(80, nn.length() * 10);
        if (en.indexOf(qn) >= 0) return 540;

        int matched = 0;
        for (int i = 0; i < qn.length(); i++) {
            char c = qn.charAt(i);
            if (nn.indexOf(c) >= 0) matched++;
        }
        if (matched == 0) return 0;
        int ratio = (matched * 100) / qn.length();
        if (matched == qn.length()) return 480 + Math.min(100, matched * 15);
        if (ratio >= 60) return 30 + (ratio * 3);
        return 0;
    }

    private static String normText(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        String lo = s.toLowerCase(Locale.ROOT);
        for (int i = 0; i < lo.length(); i++) {
            char c = lo.charAt(i);
            if (Character.isLetterOrDigit(c) || (c >= 0x4E00 && c <= 0x9FFF)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static void sortEntities(List<JSONObject> list) {
        final Map<String, Integer> ord = new HashMap<String, Integer>();
        ord.put("light", 1);
        ord.put("climate", 2);
        ord.put("switch", 3);
        ord.put("fan", 4);
        ord.put("cover", 5);
        ord.put("humidifier", 6);
        ord.put("vacuum", 7);
        ord.put("scene", 8);
        ord.put("script", 9);
        Collections.sort(list, new Comparator<JSONObject>() {
            public int compare(JSONObject a, JSONObject b) {
                Integer oa = ord.get(a.optString("domain", ""));
                Integer ob = ord.get(b.optString("domain", ""));
                int da = (oa == null) ? 50 : oa.intValue();
                int db = (ob == null) ? 50 : ob.intValue();
                if (da != db) return da - db;
                return a.optString("name", "").compareTo(b.optString("name", ""));
            }
        });
    }

    private static JSONArray toJsonArray(List<JSONObject> list, int max) {
        JSONArray a = new JSONArray();
        int n = Math.min(list.size(), max);
        for (int i = 0; i < n; i++) a.put(list.get(i));
        return a;
    }

    private static String domainOf(String eid) {
        if (eid == null) return "";
        int k = eid.indexOf('.');
        return (k > 0) ? eid.substring(0, k).toLowerCase(Locale.ROOT) : "";
    }

    private static int parseNum(String s, int def) {
        if (s == null) return def;
        try {
            String t = s.replaceAll("[^0-9.-]", "");
            if (t.length() == 0) return def;
            return (int) Math.round(Double.parseDouble(t));
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static double parseDouble(String s, double def) {
        if (s == null) return def;
        try {
            String t = s.replaceAll("[^0-9.-]", "");
            if (t.length() == 0) return def;
            return Double.parseDouble(t);
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static String trimNum(double v) {
        long iv = Math.round(v);
        if (Math.abs(v - iv) < 0.05) return String.valueOf(iv);
        return String.format(Locale.ROOT, "%.1f", v);
    }

    private static String joinStrings(List<String> xs, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < xs.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(xs.get(i));
        }
        return sb.toString();
    }

    private static String shortErr(String body) {
        if (body == null) return "";
        String t = body.trim().replaceAll("\\s+", " ");
        if (t.length() == 0) return "";
        if (t.length() > 100) t = t.substring(0, 100) + "…";
        return " " + t;
    }

    private static JSONObject okMsg(String msg) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", true);
            o.put("msg", msg);
        } catch (Throwable ignored) {}
        return o;
    }

    private static JSONObject fail(String msg) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false);
            o.put("msg", msg);
        } catch (Throwable ignored) {}
        return o;
    }

    private static final class ScoredEntity {
        final JSONObject item;
        final int score;
        ScoredEntity(JSONObject item, int score) {
            this.item = item;
            this.score = score;
        }
    }

    private static final class HttpRes {
        final int code;
        final String body;
        HttpRes(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }

    private static HttpRes httpReq(String method, String urlStr, String token, String jsonBody, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        c.setRequestMethod(method);
        c.setRequestProperty("Authorization", "Bearer " + token);
        c.setRequestProperty("Accept", "application/json");
        if (jsonBody != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] b = jsonBody.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(b.length);
            OutputStream os = c.getOutputStream();
            try { os.write(b); } finally { os.close(); }
        }
        int code = c.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? c.getInputStream() : c.getErrorStream();
        String body = "";
        if (is != null) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            try {
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            } finally {
                try { is.close(); } catch (Throwable ignored) {}
            }
            body = new String(bos.toByteArray(), "UTF-8");
        }
        c.disconnect();
        return new HttpRes(code, body);
    }

    private static String readFileUtf8(File f) throws Exception {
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

    private static void writeFileUtf8(File f, String s) throws Exception {
        FileOutputStream fos = new FileOutputStream(f);
        try {
            fos.write(s.getBytes("UTF-8"));
        } finally {
            fos.close();
        }
    }
}
