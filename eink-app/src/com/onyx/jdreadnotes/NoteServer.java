package com.onyx.jdreadnotes;

import android.content.Context;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Map;

/** 极简 HTTP 服务：手机/电脑浏览器访问设备地址即可发送、查看、管理备忘录 */
public class NoteServer {
    public static final int PORT = 8765;
    public interface Listener { void onChanged(); }

    private NotesStore store;
    private Listener listener;
    private ServerSocket server;
    private volatile boolean running = false;
    private String sendPage;

    public NoteServer(Context c, NotesStore store, Listener listener) {
        this.store = store;
        this.listener = listener;
        this.sendPage = readAsset(c, "send.html");
    }

    private String readAsset(Context c, String name) {
        try {
            InputStream in = c.getAssets().open(name);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) bos.write(b, 0, n);
            in.close();
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "<html><body style='font-size:24px'>send.html missing</body></html>";
        }
    }

    public void start() {
        try {
            server = new ServerSocket();
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(PORT));
            running = true;
            new Thread(new AcceptLoop()).start();
        } catch (IOException e) {
            running = false;
        }
    }

    public void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception e) {}
    }

    private class AcceptLoop implements Runnable {
        public void run() {
            while (running) {
                try {
                    final Socket s = server.accept();
                    new Thread(new Runnable() {
                        public void run() { handle(s); }
                    }).start();
                } catch (Exception e) {
                    if (!running) break;
                }
            }
        }
    }

    private void handle(Socket s) {
        try {
            s.setSoTimeout(8000);
            InputStream in = s.getInputStream();
            BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            String line = br.readLine();
            if (line == null) { s.close(); return; }
            String[] parts = line.split(" ");
            String method = parts[0].toUpperCase();
            String path = parts.length > 1 ? parts[1] : "/";

            long contentLen = 0;
            String header;
            while ((header = br.readLine()) != null && header.length() > 0) {
                if (header.toLowerCase().startsWith("content-length:"))
                    contentLen = Long.parseLong(header.substring(header.indexOf(':') + 1).trim());
            }

            StringBuilder body = new StringBuilder();
            if (contentLen > 0) {
                char[] buf = new char[(int) contentLen];
                int read = 0;
                while (read < contentLen) {
                    int r = br.read(buf, read, (int) contentLen - read);
                    if (r < 0) break;
                    read += r;
                }
                body.append(buf, 0, read);
            }

            int q = path.indexOf('?');
            String route = q >= 0 ? path.substring(0, q) : path;
            String query = q >= 0 ? path.substring(q + 1) : "";
            Map<String, String> params = parseQuery(query);

            String resp;
            String type = "text/html; charset=UTF-8";
            if ("/add".equals(route)) {
                String text = params.get("text");
                if (text == null) text = parseForm(body.toString()).get("text");
                if (text == null) text = extractJsonString(body.toString(), "text");
                store.add(text == null ? "" : decode(text));
                resp = "{\"ok\":true}";
                type = "application/json; charset=UTF-8";
                notifyChanged();
            } else if ("/clear".equals(route)) {
                store.clear();
                resp = "{\"ok\":true}";
                type = "application/json; charset=UTF-8";
                notifyChanged();
            } else if ("/remove".equals(route)) {
                String id = params.get("id");
                if (id != null) store.remove(decode(id));
                resp = "{\"ok\":true}";
                type = "application/json; charset=UTF-8";
                notifyChanged();
            } else if ("/notes".equals(route)) {
                resp = store.all().toString();
                type = "application/json; charset=UTF-8";
            } else {
                resp = sendPage;
            }
            send(s, resp, type);
        } catch (Exception e) {
            try { send(s, "{\"ok\":false}", "application/json; charset=UTF-8"); } catch (Exception ignored) {}
        } finally {
            try { s.close(); } catch (Exception e) {}
        }
    }

    private void notifyChanged() {
        if (listener != null) listener.onChanged();
    }

    private void send(Socket s, String body, String type) throws IOException {
        byte[] data = body.getBytes("UTF-8");
        OutputStream os = s.getOutputStream();
        String head = "HTTP/1.0 200 OK\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: close\r\n\r\n";
        os.write(head.getBytes("ASCII"));
        os.write(data);
        os.flush();
    }

    private Map<String, String> parseQuery(String q) {
        Map<String, String> m = new HashMap<String, String>();
        if (q == null || q.length() == 0) return m;
        for (String kv : q.split("&")) {
            int i = kv.indexOf('=');
            if (i > 0) m.put(kv.substring(0, i), kv.substring(i + 1));
        }
        return m;
    }

    private Map<String, String> parseForm(String body) {
        return parseQuery(body);
    }

    private String extractJsonString(String body, String key) {
        try {
            String marker = "\"" + key + "\"";
            int i = body.indexOf(marker);
            if (i < 0) return null;
            i = body.indexOf(':', i + marker.length());
            if (i < 0) return null;
            i = body.indexOf('"', i + 1);
            if (i < 0) return null;
            int j = i + 1;
            StringBuilder sb = new StringBuilder();
            while (j < body.length()) {
                char ch = body.charAt(j);
                if (ch == '\\' && j + 1 < body.length()) {
                    char nx = body.charAt(j + 1);
                    if (nx == 'n') sb.append('\n');
                    else if (nx == 'r') sb.append('\r');
                    else sb.append(nx);
                    j += 2;
                    continue;
                }
                if (ch == '"') break;
                sb.append(ch);
                j++;
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private String decode(String s) {
        try { return URLDecoder.decode(s, "UTF-8"); }
        catch (Exception e) { return s; }
    }
}
