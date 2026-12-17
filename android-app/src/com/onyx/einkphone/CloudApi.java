package com.onyx.einkphone;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URL;
import java.security.SecureRandom;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** 云端任务表 REST 客户端（GET/POST/PATCH/DELETE），兼容老 TLS */
public class CloudApi {
    public static final String BASE = "https://eink-notes.app.workbuddy.host/.cloud/database/rest/notes";
    private static final String KEY = "wbpk_JTSiVwViLeQIy7z7Ctz5W9_bkMsOIQi6ZO5joWhXpWJOz0mvE51e4p8";

    /** 拉取全部（含完成/垃圾状态），按 id 倒序 */
    public static JSONArray list() throws Exception {
        String json = request("GET", BASE + "?select=id,text,created_at,done,trashed&order=id.desc&limit=300", null);
        return new JSONArray(json);
    }

    /** 新增一条，返回新行数组 */
    public static String add(String text) throws Exception {
        JSONObject body = new JSONObject();
        body.put("text", text);
        body.put("device", "phone");
        return request("POST", BASE, body.toString());
    }

    /** 标记完成/取消完成 */
    public static void setDone(long id, boolean done) throws Exception {
        JSONObject body = new JSONObject();
        body.put("done", done);
        request("PATCH", BASE + "?id=eq." + id, body.toString());
    }

    /** 扔进垃圾桶 / 恢复 */
    public static void setTrashed(long id, boolean trashed) throws Exception {
        JSONObject body = new JSONObject();
        body.put("trashed", trashed);
        if (!trashed) body.put("done", false);
        request("PATCH", BASE + "?id=eq." + id, body.toString());
    }

    /** 修改文字内容 */
    public static void updateText(long id, String text) throws Exception {
        JSONObject body = new JSONObject();
        body.put("text", text);
        request("PATCH", BASE + "?id=eq." + id, body.toString());
    }

    /** 彻底删除 */
    public static void remove(long id) throws Exception {
        request("DELETE", BASE + "?id=eq." + id, null);
    }

    private static String request(String method, String urlStr, String body) throws Exception {
        // Android 4.4 的 HttpURLConnection 不支持 PATCH，用原生 TLS socket 发
        if ("PATCH".equals(method)) {
            String path = urlStr.substring(urlStr.indexOf("/.cloud"));
            return rawPatch(path, body == null ? "" : body);
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        if (conn instanceof javax.net.ssl.HttpsURLConnection) {
            javax.net.ssl.HttpsURLConnection hs = (javax.net.ssl.HttpsURLConnection) conn;
            hs.setSSLSocketFactory(tlsFactory());
            hs.setHostnameVerifier(new javax.net.ssl.HostnameVerifier() {
                public boolean verify(String h, javax.net.ssl.SSLSession s) { return true; }
            });
        }
        conn.setRequestMethod(method);
        conn.setRequestProperty("x-wb-webapp-access-key", KEY);
        conn.setRequestProperty("Accept", "application/json");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(15000);
        if (body != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            OutputStream os = conn.getOutputStream();
            os.write(body.getBytes("UTF-8"));
            os.flush();
            os.close();
        }
        int code = conn.getResponseCode();
        InputStream in = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String result = "";
        if (in != null) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            result = new String(bos.toByteArray(), "UTF-8");
        }
        conn.disconnect();
        if (code < 200 || code >= 300) throw new IOException("HTTP " + code + " " + result);
        return result;
    }

    private static String rawPatch(String path, String body) throws Exception {
        String host = "eink-notes.app.workbuddy.host";
        java.net.Socket raw = tlsFactory().createSocket();
        javax.net.ssl.SSLSocket sock = (javax.net.ssl.SSLSocket) raw;
        try {
            sock.connect(new java.net.InetSocketAddress(host, 443), 15000);
            sock.startHandshake();
            sock.setSoTimeout(15000);
            byte[] payload = body.getBytes("UTF-8");
            StringBuilder req = new StringBuilder();
            req.append("PATCH ").append(path).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(host).append("\r\n");
            req.append("x-wb-webapp-access-key: ").append(KEY).append("\r\n");
            req.append("Content-Type: application/json\r\n");
            req.append("Accept: application/json\r\n");
            req.append("Content-Length: ").append(payload.length).append("\r\n");
            req.append("Connection: close\r\n\r\n");
            OutputStream os = sock.getOutputStream();
            os.write(req.toString().getBytes("UTF-8"));
            os.write(payload);
            os.flush();
            InputStream in = sock.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            String resp = new String(bos.toByteArray(), "UTF-8");
            String status = resp.split("\r\n")[0];
            int code = 0;
            try { code = Integer.parseInt(status.split(" ")[1]); } catch (Exception e) {}
            if (code < 200 || code >= 300) throw new IOException("PATCH " + status);
            return "[]";
        } finally {
            try { sock.close(); } catch (Exception e) {}
        }
    }

    private static SSLSocketFactory tlsFactory() {
        try {
            javax.net.ssl.TrustManager[] tm = new javax.net.ssl.TrustManager[]{
                new javax.net.ssl.X509TrustManager() {
                    public void checkClientTrusted(java.security.cert.X509Certificate[] c, String a) {}
                    public void checkServerTrusted(java.security.cert.X509Certificate[] c, String a) {}
                    public java.security.cert.X509Certificate[] getAcceptedIssuers() { return new java.security.cert.X509Certificate[0]; }
                }
            };
            javax.net.ssl.SSLContext ctx = javax.net.ssl.SSLContext.getInstance("TLS");
            ctx.init(null, tm, new SecureRandom());
            return new TlsFactory(ctx.getSocketFactory());
        } catch (Exception e) {
            return (SSLSocketFactory) SSLSocketFactory.getDefault();
        }
    }

    private static class TlsFactory extends SSLSocketFactory {
        private SSLSocketFactory d;
        TlsFactory(SSLSocketFactory del) { d = del; }
        public String[] getDefaultCipherSuites() { return d.getDefaultCipherSuites(); }
        public String[] getSupportedCipherSuites() { return d.getSupportedCipherSuites(); }
        private Socket fix(Socket s) {
            if (s instanceof SSLSocket) ((SSLSocket) s).setEnabledProtocols(new String[]{"TLSv1.2", "TLSv1.1", "TLSv1"});
            return s;
        }
        public Socket createSocket() throws IOException { return fix(d.createSocket()); }
        public Socket createSocket(Socket s, String h, int p, boolean a) throws IOException { return fix(d.createSocket(s, h, p, a)); }
        public Socket createSocket(String h, int p) throws IOException { return fix(d.createSocket(h, p)); }
        public Socket createSocket(String h, int p, InetAddress l, int lp) throws IOException { return fix(d.createSocket(h, p, l, lp)); }
        public Socket createSocket(InetAddress h, int p) throws IOException { return fix(d.createSocket(h, p)); }
        public Socket createSocket(InetAddress h, int p, InetAddress l, int lp) throws IOException { return fix(d.createSocket(h, p, l, lp)); }
    }
}
