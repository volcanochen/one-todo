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
 *
 * 双端点自动切换（默认外网、在家自动切内网）：
 *  - 外网：WorkBuddy 隧道 https://smarthome-tunnel.app.workbuddy.host，
 *    平台门禁要求每个请求带 sharecode（这里自动拼到 query）。
 *    注意平台边缘会把 Authorization 头覆盖成平台会话令牌，外网请求
 *    带不带 HA 令牌都一样 —— 令牌注入由 NAS 上的 agent 1.0.4 完成。
 *  - 内网：http://192.168.50.2:8123 直连，需要 Bearer 令牌。
 *  - 选择逻辑（参考 client-access.html 方案）：默认外网；800ms 快速探测
 *    内网 /manifest.json，通了（在家）切内网直连；探测结果缓存 60 秒；
 *    请求发生网络层失败（IOException）时立即切换线路重试一次。
 */
public class HaClient {

    private final String intBase;   // 内网 HA 直连地址
    private final String extBase;   // 外网隧道地址（空串 = 停用外网）
    private final String sharecode; // WorkBuddy 平台门禁分享码
    private final String token;

    /** 当前选定的线路与选定时间（探测结果缓存，避免每次请求都探测） */
    private volatile String curBase;
    private volatile long curAt;
    private static final long REPROBE_MS = 60000;

    public HaClient(String internalUrl, String externalUrl, String sharecode, String token) {
        this.intBase = normalize(internalUrl);
        this.extBase = normalize(externalUrl);
        this.sharecode = sharecode == null ? "" : sharecode.trim();
        this.token = token == null ? "" : token.trim();
    }

    /** 兼容旧构造：只有内网地址 */
    public HaClient(String internalUrl, String token) {
        this(internalUrl, "", "", token);
    }

    private static String normalize(String s) {
        if (s == null) return "";
        s = s.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /* ---------- 线路选择 ---------- */

    /** 选定当前线路：缓存有效直接用；否则探测内网（通了=在家用内网），失败保持外网 */
    private String base() {
        long now = System.currentTimeMillis();
        String c = curBase;
        if (c != null && now - curAt < REPROBE_MS) return c;
        String chosen;
        if (probeInternal()) {
            chosen = intBase;
        } else {
            chosen = extBase.length() > 0 ? extBase : intBase;
        }
        curBase = chosen;
        curAt = now;
        android.util.Log.i("todo-ha", "endpoint -> " + chosen);
        return chosen;
    }

    /** 800ms 快速探测内网 HA：任何异常都当作不在家 */
    private boolean probeInternal() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(intBase + "/manifest.json").openConnection();
            conn.setConnectTimeout(800);
            conn.setReadTimeout(800);
            int code = conn.getResponseCode();
            return code >= 200 && code < 400;
        } catch (Throwable e) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 外网请求自动补 sharecode（平台门禁：每个请求都要带） */
    private String withGate(String base, String path) {
        String url = base + path;
        if (base.equals(extBase) && sharecode.length() > 0 && url.indexOf("sharecode=") < 0) {
            url += (url.indexOf('?') >= 0 ? "&" : "?") + "sharecode=" + sharecode;
        }
        return url;
    }

    /**
     * 统一执行入口：按当前线路请求；网络层失败（IOException，如内网不可达、
     * 外网超时）立即切到另一条线路重试一次。HTTP 4xx/5xx 属于服务端应答
     * （令牌错误、实体不存在等），换线路也没用，直接抛给调用方。
     */
    private String exec(String path, String method, byte[] body) throws Exception {
        String b = base();
        try {
            return doExec(withGate(b, path), method, body);
        } catch (IOException e) {
            String alt = b.equals(intBase) ? extBase : intBase;
            if (alt.length() == 0) throw e;
            // 切线并缓存，60 秒内不再探测（避免每次点击都要先等探测超时）
            curBase = alt;
            curAt = System.currentTimeMillis();
            android.util.Log.i("todo-ha", "line " + b + " failed(" + e + "), fallback -> " + alt);
            return doExec(withGate(alt, path), method, body);
        }
    }

    /* ---------- HA REST API ---------- */

    /** GET /api/states —— 拉取全部实体状态（内部过滤出可控实体）。 */
    public List<HaEntity> fetchStates() throws Exception {
        String body = exec("/api/states", "GET", null);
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
            String resp = exec("/api/template", "POST", body.toString().getBytes("UTF-8"));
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
        JSONArray ents = new JSONArray(exec("/api/config/entity_registry", "GET", null));
        java.util.HashMap<String, String> areaOf = new java.util.HashMap<String, String>();
        for (int i = 0; i < ents.length(); i++) {
            JSONObject o = ents.getJSONObject(i);
            String eid = o.optString("entity_id", ""), a = o.optString("area_id", "");
            if (eid.length() > 0 && a.length() > 0) areaOf.put(eid, a);
        }
        JSONArray areas = new JSONArray(exec("/api/config/area_registry", "GET", null));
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

    /** POST /api/services/&lt;domain&gt;/&lt;service&gt; —— 点击设备时调用。 */
    public void callService(HaEntity e) throws Exception {
        JSONObject payload = new JSONObject();
        payload.put("entity_id", e.id);
        exec("/api/services/" + e.domain + "/" + e.action, "POST", payload.toString().getBytes("UTF-8"));
    }

    /** GET /api/ —— 连接测试。 */
    public void test() throws Exception {
        exec("/api/", "GET", null);
    }

    /* ---------- 底层 HTTP ---------- */

    private String doExec(String urlStr, String method, byte[] body) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = open(urlStr, method);
            if (body != null) {
                conn.setDoOutput(true);
                OutputStream os = conn.getOutputStream();
                os.write(body);
                os.flush();
                os.close();
            }
            check(conn);
            return readAll(conn.getInputStream());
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
        // Android 4.4 (API 19) 的 HttpsURLConnection 默认不启用 TLSv1.2，
        // 对现代 https 站点（如 WorkBuddy 托管隧道）会握手失败，必须显式打开
        if (conn instanceof javax.net.ssl.HttpsURLConnection) {
            ((javax.net.ssl.HttpsURLConnection) conn).setSSLSocketFactory(Tls12.FACTORY);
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

    /** 强制启用 TLSv1.2 的 SSLSocketFactory（API 19 兼容） */
    private static final class Tls12 {
        static final javax.net.ssl.SSLSocketFactory FACTORY = create();

        static javax.net.ssl.SSLSocketFactory create() {
            try {
                javax.net.ssl.SSLContext ctx = javax.net.ssl.SSLContext.getInstance("TLSv1.2");
                ctx.init(null, null, null);
                final javax.net.ssl.SSLSocketFactory del = ctx.getSocketFactory();
                return new javax.net.ssl.SSLSocketFactory() {
                    private javax.net.ssl.SSLSocket tune(javax.net.ssl.SSLSocket s) {
                        try { s.setEnabledProtocols(new String[]{"TLSv1.2"}); } catch (Throwable ignore) {}
                        return s;
                    }
                    public java.net.Socket createSocket(java.net.Socket s, String host, int port, boolean autoClose) throws IOException {
                        return tune((javax.net.ssl.SSLSocket) del.createSocket(s, host, port, autoClose));
                    }
                    public java.net.Socket createSocket(String host, int port) throws IOException {
                        return tune((javax.net.ssl.SSLSocket) del.createSocket(host, port));
                    }
                    public java.net.Socket createSocket(String host, int port, java.net.InetAddress localHost, int localPort) throws IOException {
                        return tune((javax.net.ssl.SSLSocket) del.createSocket(host, port, localHost, localPort));
                    }
                    public java.net.Socket createSocket(java.net.InetAddress host, int port) throws IOException {
                        return tune((javax.net.ssl.SSLSocket) del.createSocket(host, port));
                    }
                    public java.net.Socket createSocket(java.net.InetAddress address, int port, java.net.InetAddress localAddress, int localPort) throws IOException {
                        return tune((javax.net.ssl.SSLSocket) del.createSocket(address, port, localAddress, localPort));
                    }
                    public String[] getDefaultCipherSuites() { return del.getDefaultCipherSuites(); }
                    public String[] getSupportedCipherSuites() { return del.getSupportedCipherSuites(); }
                };
            } catch (Throwable e) {
                // 实在造不出来就退回默认工厂（内网 http 场景不受影响）
                return (javax.net.ssl.SSLSocketFactory) javax.net.ssl.SSLSocketFactory.getDefault();
            }
        }
    }
}
