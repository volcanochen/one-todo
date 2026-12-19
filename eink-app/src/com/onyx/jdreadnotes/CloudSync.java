package com.onyx.jdreadnotes;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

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

/** 云端轮询：定时从云数据库拉取任务（含完成/垃圾状态），变化时回调刷新；同时提供写操作 */
public class CloudSync {
    private static final String BASE = "https://eink-notes.app.workbuddy.host/.cloud/database/rest/notes";
    private static final String KEY = "wbpk_JTSiVwViLeQIy7z7Ctz5W9_bkMsOIQi6ZO5joWhXpWJOz0mvE51e4p8";
    // 亮屏 3 秒近实时；息屏后 30 秒（且系统挂起后线程冻结实际不跑，不耗电）
    private static final long INTERVAL_ON = 3000;
    private static final long INTERVAL_OFF = 30000;

    private NotesStore store;
    private Runnable onChanged;
    private Handler ui = new Handler(Looper.getMainLooper());
    private Thread worker;
    private volatile boolean running = false;
    private android.os.PowerManager pm;

    public CloudSync(Context c, Runnable cb) {
        store = new NotesStore(c);
        onChanged = cb;
        try { pm = (android.os.PowerManager) c.getSystemService(Context.POWER_SERVICE); } catch (Throwable e) {}
    }

    public void start() {
        if (running) return;
        running = true;
        worker = new Thread(new Runnable() {
            public void run() {
                while (running) {
                    try {
                        JSONArray arr = fetch();
                        JSONArray cur = store.all();
                        if (!arr.toString().equals(cur.toString())) {
                            store.save(arr);
                            ui.post(onChanged);
                        }
                    } catch (Throwable e) {
                        Log.e("CloudSync", "poll error: " + e, e);
                    }
                    try {
                        // Android 4.4 (API 19) 没有 isInteractive()（API 20 才加入），用 isScreenOn()
                        boolean on = true;
                        try { on = pm == null || pm.isScreenOn(); } catch (Throwable e) {}
                        Thread.sleep(on ? INTERVAL_ON : INTERVAL_OFF);
                    } catch (InterruptedException e) { break; }
                }
            }
        }, "cloud-sync");
        worker.setDaemon(true);
        worker.start();
    }

    public void stop() {
        running = false;
        if (worker != null) worker.interrupt();
    }

    /** 立即同步一次（不关心完成时机） */
    public void syncOnce() { syncOnce(null); }

    /** 立即同步一次，完成后在 UI 线程回调（无论成功失败）——用于息屏前强制刷新最新数据 */
    public void syncOnce(final Runnable onDone) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONArray arr = fetch();
                    store.save(arr);
                    ui.post(onChanged);
                    Log.d("CloudSync", "once ok, count=" + arr.length());
                } catch (Throwable e) {
                    Log.e("CloudSync", "once error: " + e, e);
                }
                if (onDone != null) ui.post(onDone);
            }
        }, "cloud-sync-once").start();
    }

    /* ---------- 写操作：由设备端点击触发，完成后立即同步 ---------- */
    public void setDone(long id, boolean done, Runnable cb) { write("PATCH", "?id=eq." + id, kv("done", done), cb); }
    public void setTrashed(long id, boolean trashed, Runnable cb) {
        JSONObject o = new JSONObject();
        try { o.put("trashed", trashed); if (!trashed) o.put("done", false); } catch (Exception e) {}
        write("PATCH", "?id=eq." + id, o, cb);
    }
    public void remove(long id, Runnable cb) { write("DELETE", "?id=eq." + id, null, cb); }

    /** 语音/本地新增一条待办 */
    public void addText(String text) {
        JSONObject o = new JSONObject();
        try { o.put("text", text); o.put("device", "jdread1"); } catch (Exception e) {}
        write("POST", "", o, null);
    }

    /** 编辑待办文字 */
    public void updateText(long id, String text) {
        JSONObject o = new JSONObject();
        try { o.put("text", text); } catch (Exception e) {}
        write("PATCH", "?id=eq." + id, o, null);
    }

    private JSONObject kv(String k, boolean v) {
        JSONObject o = new JSONObject();
        try { o.put(k, v); } catch (Exception e) {}
        return o;
    }
    private void write(final String method, final String path, final JSONObject body, final Runnable cb) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    String payload = body == null ? null : body.toString();
                    if ("PATCH".equals(method)) {
                        rawPatch(path, payload);   // Android 4.4 的 HttpURLConnection 不支持 PATCH
                    } else {
                        request(method, BASE + path, payload);
                    }
                    syncOnce();
                    if (cb != null) ui.post(cb);
                } catch (Throwable e) {
                    Log.e("CloudSync", "write error: " + e, e);
                }
            }
        }, "cloud-write").start();
    }

    /** 用原生 TLS socket 发 PATCH（兼容 Android 4.4 缺失 PATCH 的限制） */
    private static void rawPatch(String path, String body) throws Exception {
        String host = "eink-notes.app.workbuddy.host";
        java.net.Socket raw = tls12Factory().createSocket();
        javax.net.ssl.SSLSocket sock = (javax.net.ssl.SSLSocket) raw;
        try {
            sock.connect(new java.net.InetSocketAddress(host, 443), 15000);
            sock.startHandshake();
            sock.setSoTimeout(15000);
            byte[] payload = (body == null ? "" : body).getBytes("UTF-8");
            StringBuilder req = new StringBuilder();
            req.append("PATCH /.cloud/database/rest/notes").append(path).append(" HTTP/1.1\r\n");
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
            try { String[] parts = status.split(" "); code = Integer.parseInt(parts[1]); } catch (Exception e) {}
            if (code < 200 || code >= 300) throw new IOException("PATCH " + status + " :: " + resp);
            Log.d("CloudSync", "patch ok " + status);
        } finally {
            try { sock.close(); } catch (Exception e) {}
        }
    }

    private JSONArray fetch() throws Exception {
        String json = request("GET", BASE + "?select=id,text,created_at,done,trashed&order=id.desc&limit=200", null);
        JSONArray raw = new JSONArray(json);
        JSONArray out = new JSONArray();
        for (int i = 0; i < raw.length(); i++) {
            JSONObject r = raw.getJSONObject(i);
            JSONObject o = new JSONObject();
            o.put("id", r.optLong("id"));
            o.put("text", r.optString("text"));
            o.put("done", r.optBoolean("done"));
            o.put("trashed", r.optBoolean("trashed"));
            String ts = r.optString("created_at");
            String time = ts.length() >= 16 ? ts.substring(5, 16).replace('T', ' ') : "";
            o.put("time", time);
            o.put("created_at", ts);
            out.put(o);
        }
        return out;
    }

    private static String request(String method, String urlStr, String body) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        if (conn instanceof javax.net.ssl.HttpsURLConnection) {
            javax.net.ssl.HttpsURLConnection hs = (javax.net.ssl.HttpsURLConnection) conn;
            hs.setSSLSocketFactory(tls12Factory());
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

    private static SSLSocketFactory tls12Factory() {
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
            return new Tls12Factory(ctx.getSocketFactory());
        } catch (Exception e) {
            return (SSLSocketFactory) SSLSocketFactory.getDefault();
        }
    }

    private static class Tls12Factory extends SSLSocketFactory {
        private SSLSocketFactory d;
        Tls12Factory(SSLSocketFactory del) { d = del; }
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
