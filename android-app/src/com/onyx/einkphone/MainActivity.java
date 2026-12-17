package com.onyx.einkphone;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.WindowManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/** 手机端任务板：显示 + 点击完成/扔垃圾桶/恢复/删除，5 秒自动同步云端 */
public class MainActivity extends Activity {
    private WebView web;
    private String tpl;
    private JSONArray data = new JSONArray();
    private String tab = "todo";
    private Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean running = false;
    private Thread poller;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        tpl = readAsset("board.html");
        web = new WebView(this);
        setContentView(web);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                if (url != null && url.startsWith("act://")) {
                    handleAction(url);
                    return true;
                }
                return false;
            }
        });
        render();
        startPoll();
    }

    /** act://tab/x · act://add/文本 · act://toggle/123 · act://trash/123 · act://restore/123 · act://delete/123 */
    private void handleAction(final String url) {
        final String[] p = url.substring("act://".length()).split("/");
        if (p.length < 1) return;
        final String action = p[0];
        if ("tab".equals(action)) {
            if (p.length >= 2) tab = p[1];
            ui.post(new Runnable() { public void run() { render(); } });
            return;
        }
        if ("add".equals(action)) {
            // p[1] 之后可能还有被 encode 后内容里不含 '/'，但 encodeURIComponent 不会产出 '/'，安全
            String text = url.substring(("act://add/").length());
            try { text = java.net.URLDecoder.decode(text, "UTF-8"); } catch (Exception e) {}
            final String t = text.trim();
            if (t.length() == 0) return;
            new Thread(new Runnable() {
                public void run() {
                    try {
                        CloudApi.add(t);
                        ui.post(new Runnable() { public void run() { syncNow(); } });
                    } catch (final Exception e) {
                        ui.post(new Runnable() {
                            public void run() { Toast.makeText(MainActivity.this, "添加失败：" + e.getMessage(), Toast.LENGTH_SHORT).show(); }
                        });
                    }
                }
            }, "act-add").start();
            return;
        }
        if (p.length < 2) return;
        final long id;
        try { id = Long.parseLong(p[1]); } catch (Exception e) { return; }
        new Thread(new Runnable() {
            public void run() {
                try {
                    if ("toggle".equals(action)) {
                        boolean done = false;
                        for (int i = 0; i < data.length(); i++) {
                            if (data.optJSONObject(i).optLong("id") == id) { done = data.optJSONObject(i).optBoolean("done"); break; }
                        }
                        CloudApi.setDone(id, !done);
                    } else if ("trash".equals(action)) {
                        CloudApi.setTrashed(id, true);
                    } else if ("restore".equals(action)) {
                        CloudApi.setTrashed(id, false);
                    } else if ("delete".equals(action)) {
                        CloudApi.remove(id);
                    }
                    ui.post(new Runnable() { public void run() { syncNow(); } });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        public void run() { Toast.makeText(MainActivity.this, "操作失败：" + e.getMessage(), Toast.LENGTH_SHORT).show(); }
                    });
                }
            }
        }, "act").start();
    }

    private void startPoll() {
        if (running) return;
        running = true;
        poller = new Thread(new Runnable() {
            public void run() {
                while (running) {
                    try { data = CloudApi.list(); ui.post(new Runnable() { public void run() { render(); } }); }
                    catch (Exception e) { Log.w("phone", "poll: " + e.getMessage()); }
                    try { Thread.sleep(5000); } catch (InterruptedException e) { break; }
                }
            }
        }, "phone-poll");
        poller.setDaemon(true);
        poller.start();
    }

    private void syncNow() {
        new Thread(new Runnable() {
            public void run() {
                try { data = CloudApi.list(); ui.post(new Runnable() { public void run() { render(); } }); }
                catch (Exception e) { Log.w("phone", "sync: " + e.getMessage()); }
            }
        }, "phone-sync").start();
    }

    private void render() {
        String page = tpl.replace("/*__DATA__*/", "var __DATA__=" + jsStr(data.toString()) + ";" )
                .replace("/*__TAB__*/", "var __TAB__=" + jsStr(tab) + ";");
        web.loadDataWithBaseURL("file:///android_asset/", page, "text/html", "UTF-8", null);
    }

    private String jsStr(String s) {
        if (s == null) s = "";
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') b.append("\\\\");
            else if (c == '"') b.append("\\\"");
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '<') b.append("\\u003c");
            else b.append(c);
        }
        return b.append("\"").toString();
    }

    @Override
    protected void onResume() { super.onResume(); syncNow(); }

    @Override
    protected void onDestroy() { running = false; if (poller != null) poller.interrupt(); super.onDestroy(); }

    private String readAsset(String name) {
        try {
            InputStream in = getAssets().open(name);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) bos.write(b, 0, n);
            in.close();
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "<html><body style='font-family:sans-serif;padding:20px'>加载失败：" + e.getMessage() + "</body></html>";
        }
    }
}
