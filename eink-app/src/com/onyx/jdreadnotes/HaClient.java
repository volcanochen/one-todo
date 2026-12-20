package com.onyx.jdreadnotes;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Home Assistant REST API 的最小客户端（移植自 jdread-ha 项目）。
 * 只依赖 Android 从 API 1 就有的 HttpURLConnection 与 org.json，
 * 因此可以在 Android 4.4 (API 19) 上运行。
 */
public class HaClient {

    private final String baseUrl;
    private final String token;

    public HaClient(String baseUrl, String token) {
        this.baseUrl = normalize(baseUrl);
        this.token = token == null ? "" : token.trim();
    }

    private static String normalize(String s) {
        if (s == null) return "";
        s = s.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** GET /api/states —— 拉取全部实体状态（内部过滤出可控实体）。 */
    public List<HaEntity> fetchStates() throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = open(baseUrl + "/api/states", "GET");
            check(conn);
            String body = readAll(conn.getInputStream());
            JSONArray arr = new JSONArray(body);
            List<HaEntity> out = new ArrayList<HaEntity>();
            for (int i = 0; i < arr.length(); i++) {
                try {
                    HaEntity e = HaEntity.fromJson(arr.getJSONObject(i));
                    if (e != null) out.add(e);
                } catch (Exception ignore) {
                    // 单个实体解析失败不影响整体
                }
            }
            return out;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 实体 id → 房间名（HA 里配置的区域）。
     *  新版 HA 已移除 /api/config/entity_registry / area_registry（404），
     *  首选 POST /api/template 用 Jinja 的 area_entities() 直接要映射；旧端点仅作回退。
     *  失败抛异常，调用方自行回退到按名称猜房间 */
    public java.util.HashMap<String, String> fetchRoomMap() throws Exception {
        // 方案一：/api/template 渲染 "§房间§实体1,实体2,§房间§…"，一次拿全。
        // 注意 HA 渲染模板会吞掉换行（trim_blocks），不能用 \n 分隔，必须显式分隔符
        try {
            String tpl = "{% for a in areas() %}§{{ area_name(a) }}§{% for e in area_entities(a) %}{{ e }},{% endfor %}{% endfor %}";
            JSONObject body = new JSONObject();
            body.put("template", tpl);
            String resp = postJson("/api/template", body.toString());
            java.util.HashMap<String, String> out = new java.util.HashMap<String, String>();
            String[] parts = resp.split("§");
            for (int i = 1; i + 1 < parts.length; i += 2) {
                String room = parts[i].trim();
                if (room.length() == 0) continue;
                for (String eid : parts[i + 1].split(",")) {
                    eid = eid.trim();
                    if (eid.length() > 0) out.put(eid, room);
                }
            }
            if (!out.isEmpty()) {
                android.util.Log.i("todo-ha", "roommap via /api/template, entries=" + out.size());
                return out;
            }
        } catch (Throwable e) {
            android.util.Log.i("todo-ha", "template roommap failed: " + e);
        }
        // 方案二（旧版 HA）：registry 两个端点
        JSONArray ents = new JSONArray(getJson("/api/config/entity_registry"));
        java.util.HashMap<String, String> areaOf = new java.util.HashMap<String, String>();
        for (int i = 0; i < ents.length(); i++) {
            JSONObject o = ents.getJSONObject(i);
            String eid = o.optString("entity_id", ""), a = o.optString("area_id", "");
            if (eid.length() > 0 && a.length() > 0) areaOf.put(eid, a);
        }
        JSONArray areas = new JSONArray(getJson("/api/config/area_registry"));
        java.util.HashMap<String, String> nameOf = new java.util.HashMap<String, String>();
        for (int i = 0; i < areas.length(); i++) {
            JSONObject o = areas.getJSONObject(i);
            nameOf.put(o.optString("area_id", ""), o.optString("name", ""));
        }
        java.util.HashMap<String, String> out = new java.util.HashMap<String, String>();
        for (java.util.Map.Entry<String, String> en : areaOf.entrySet()) {
            String n = nameOf.get(en.getValue());
            if (n != null && n.length() > 0) out.put(en.getKey(), n);
        }
        android.util.Log.i("todo-ha", "roommap via registry, entries=" + out.size());
        return out;
    }

    /** GET 任意路径返回 JSON 文本 */
    private String getJson(String path) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = open(baseUrl + path, "GET");
            check(conn);
            return readAll(conn.getInputStream());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** POST JSON body，返回响应文本（/api/template 用） */
    private String postJson(String path, String jsonBody) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = open(baseUrl + path, "POST");
            conn.setDoOutput(true);
            byte[] bytes = jsonBody.getBytes("UTF-8");
            OutputStream os = conn.getOutputStream();
            os.write(bytes);
            os.flush();
            os.close();
            check(conn);
            return readAll(conn.getInputStream());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** POST /api/services/&lt;domain&gt;/&lt;service&gt; —— 点击设备时调用。 */
    public void callService(HaEntity e) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = open(baseUrl + "/api/services/" + e.domain + "/" + e.action, "POST");
            conn.setDoOutput(true);
            JSONObject payload = new JSONObject();
            payload.put("entity_id", e.id);
            byte[] bytes = payload.toString().getBytes("UTF-8");
            OutputStream os = conn.getOutputStream();
            os.write(bytes);
            os.flush();
            os.close();
            check(conn);
            // 读完响应便于连接复用
            readAll(conn.getInputStream());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** GET /api/ —— 连接测试。 */
    public void test() throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = open(baseUrl + "/api/", "GET");
            check(conn);
            readAll(conn.getInputStream());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private HttpURLConnection open(String urlStr, String method) throws IOException {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(12000);
        conn.setUseCaches(false);
        conn.setRequestProperty("Authorization", "Bearer " + token);
        conn.setRequestProperty("Accept", "application/json");
        if ("POST".equals(method)) {
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        }
        return conn;
    }

    private void check(HttpURLConnection conn) throws Exception {
        int code = conn.getResponseCode();
        if (code >= 200 && code < 300) return;
        String detail = "";
        try {
            detail = readAll(conn.getErrorStream());
        } catch (Exception ignore) {
        }
        if (detail.length() > 120) detail = detail.substring(0, 120);
        if (code == 401 || code == 403) {
            throw new Exception("令牌无效 (HTTP " + code + ")");
        }
        throw new Exception("HTTP " + code + (detail.length() > 0 ? " " + detail : ""));
    }

    private static String readAll(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        if (in == null) return "";
        BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        String line;
        while ((line = br.readLine()) != null) sb.append(line);
        br.close();
        return sb.toString();
    }
}
