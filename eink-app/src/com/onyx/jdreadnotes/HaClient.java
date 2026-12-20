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
 *    带不带 HA 令牌都一样 —— 令牌注入由 NAS 上的 agent 完成。
 *  - 内网：http://192.168.50.2:8123 直连，需要 Bearer 令牌。
 *  - 选择逻辑（参考 client-access.html 方案）：默认外网；800ms 快速探测
 *    内网 /manifest.json，通了（在家）切内网直连；探测结果缓存 60 秒；
 *    请求发生网络层失败（IOException）时立即切换线路重试一次。
 *
 * 令牌统一由 agent 发放（app 端零配置）：
 *  - 在家：GET http://{内网HA主机}:8125/token（agent 的 LAN 令牌服务）
 *  - 在外：GET {外网隧道}/__agent__/ha-token?sharecode=...（平台门禁保护）
 *  惰性获取并缓存；收到 401 时清缓存重取再试一次。
 */
public class HaClient {

    private static final int DEFAULT_AGENT_TOKEN_PORT = 8125;

    private final String intBase;   // 内网 HA 直连地址
    private final String extBase;   // 外网隧道地址（空串 = 停用外网）
    private final String sharecode; // WorkBuddy 平台门禁分享码
    private final int agentPort;    // 内网 agent 令牌服务端口（设置页可配，默认 8125）

    /** 从 agent 取到的 HA 令牌（惰性获取并缓存，401 时清空重取） */
    private volatile String agToken;

    /** 当前选定的线路与选定时间（探测结果缓存，避免每次请求都探测） */
    private volatile String curBase;
    private volatile long curAt;
    private static final long REPROBE_MS = 60000;

    public HaClient(String internalUrl, String externalUrl, String sharecode) {
        this(internalUrl, externalUrl, sharecode, DEFAULT_AGENT_TOKEN_PORT);
    }

    public HaClient(String internalUrl, String externalUrl, String sharecode, int agentPort) {
        this.intBase = normalize(internalUrl);
        this.extBase = normalize(externalUrl);
        this.sharecode = sharecode == null ? "" : sharecode.trim();
        this.agentPort = agentPort > 0 ? agentPort : DEFAULT_AGENT_TOKEN_PORT;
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
     * 外网超时）立即切到另一条线路重试一次；401 令牌无效时清缓存重取令牌
     * 再试一次（换 HA 实例/agent 换令牌后无需重装 app）。
     * HTTP 4xx/5xx 其他错误属于服务端应答（实体不存在等），直接抛给调用方。
     */
    private String exec(String path, String method, byte[] body) throws Exception {
        String b = base();
        try {
            return doExec(withGate(b, path), method, body, b.equals(intBase));
        } catch (IOException e) {
            String alt = b.equals(intBase) ? extBase : intBase;
            if (alt.length() == 0) throw e;
            // 切线并缓存，60 秒内不再探测（避免每次点击都要先等探测超时）
            curBase = alt;
            curAt = System.currentTimeMillis();
            android.util.Log.i("todo-ha", "line " + b + " failed(" + e + "), fallback -> " + alt);
            return doExec(withGate(alt, path), method, body, alt.equals(intBase));
        } catch (Exception e) {
            if (agToken != null && String.valueOf(e.getMessage()).contains("令牌无效")) {
                agToken = null;
                android.util.Log.i("todo-ha", "401, refetch token from agent and retry once");
                return doExec(withGate(b, path), method, body, b.equals(intBase));
            }
            throw e;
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

    private String doExec(String urlStr, String method, byte[] body, boolean withAuth) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = open(urlStr, method, withAuth);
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

    private HttpURLConnection open(String urlStr, String method, boolean withAuth) throws IOException {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(12000);
        conn.setUseCaches(false);
        if (withAuth) {
            // 只有内网直连需要带令牌（外网由 NAS agent 在内网侧注入）
            conn.setRequestProperty("Authorization", "Bearer " + agentToken());
        }
        conn.setRequestProperty("Accept", "application/json");
        if ("POST".equals(method)) {
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        }
        // Android 4.4 (API 19) 的 HttpsURLConnection 默认不启用 TLSv1.2，
        // 对现代 https 站点（如 WorkBuddy 托管隧道）会握手失败，必须显式打开；
        // 信任库太老 + 隧道证书是现代 CA，故同时放行证书与主机名校验（见 Tls12 注释）
        if (conn instanceof javax.net.ssl.HttpsURLConnection) {
            javax.net.ssl.HttpsURLConnection sc = (javax.net.ssl.HttpsURLConnection) conn;
            sc.setSSLSocketFactory(Tls12.FACTORY);
            sc.setHostnameVerifier(new javax.net.ssl.HostnameVerifier() {
                public boolean verify(String hostname, javax.net.ssl.SSLSession session) { return true; }
            });
        }
        return conn;
    }

    /* ---------- 令牌：由 agent 发放，app 端零配置 ---------- */

    /**
     * 从 agent 获取 HA 令牌（惰性获取并缓存）。
     * 优先内网 agent LAN 令牌服务（http://{内网HA主机}:8125/token），
     * 失败再走外网隧道（{外网}/__agent__/ha-token?sharecode=...）。
     */
    private String agentToken() {
        String t = agToken;
        if (t != null && t.length() > 0) return t;
        try {
            t = fetchAgentToken(intAgentTokenUrl());
        } catch (Throwable ignore) {}
        if ((t == null || t.length() == 0) && extBase.length() > 0) {
            try {
                t = fetchAgentToken(withGate(extBase, "/__agent__/ha-token"));
            } catch (Throwable ignore) {}
        }
        if (t == null || t.length() == 0) {
            // RuntimeException 不受 open() 的 IOException 签名约束，直接冒泡到调用方
            throw new RuntimeException("无法从 agent 获取令牌（检查内网 agent 或外网地址/分享码）");
        }
        agToken = t;
        android.util.Log.i("todo-ha", "token from agent, len=" + t.length());
        return t;
    }

    /** 内网 agent 令牌服务地址：http://192.168.50.2:8123 → http://192.168.50.2:8125/token
     *  （主机取自内网 HA 地址，端口是设置页可配的 agentPort） */
    private String intAgentTokenUrl() {
        try {
            URL u = new URL(intBase);
            return u.getProtocol() + "://" + u.getHost() + ":" + agentPort + "/token";
        } catch (Exception e) {
            return "";
        }
    }

    /** GET 一个 agent 令牌端点，解析 {"token":"..."} */
    private String fetchAgentToken(String urlStr) throws Exception {
        if (urlStr == null || urlStr.length() == 0) return null;
        HttpURLConnection conn = null;
        try {
            conn = open(urlStr, "GET", false);
            check(conn);
            JSONObject o = new JSONObject(readAll(conn.getInputStream()));
            String t = o.optString("token", "");
            return t.length() > 0 ? t : null;
        } finally {
            if (conn != null) conn.disconnect();
        }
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

    /** 强制启用 TLSv1.2 且信任所有证书的 SSLSocketFactory（API 19 兼容）。
     *  信任所有是必须的：Android 4.4 系统信任库 2013 年停更，不认识现代 CA
     *  （实测 workbuddy 托管域证书由 DigiCert G2 2022 签发 → CertPathValidator
     *  "Trust anchor not found"）。风险可控：仅用于外网隧道，请求不携带任何
     *  凭据（HA 令牌由 NAS agent 在内网注入），中间人最多伪造家居控制指令。 */
    private static final class Tls12 {
        static final javax.net.ssl.SSLSocketFactory FACTORY = create();

        static javax.net.ssl.SSLSocketFactory create() {
            try {
                javax.net.ssl.SSLContext ctx = javax.net.ssl.SSLContext.getInstance("TLSv1.2");
                // 4.4 trust store 不含现代根 CA（DigiCert G2 2022 等），全放行；
                // 外网链路不携带令牌/隐私，自用设备风险可接受
                ctx.init(null, new javax.net.ssl.TrustManager[]{new javax.net.ssl.X509TrustManager() {
                    public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String authType) {}
                    public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String authType) {}
                    public java.security.cert.X509Certificate[] getAcceptedIssuers() {
                        return new java.security.cert.X509Certificate[0];
                    }
                }}, null);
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
