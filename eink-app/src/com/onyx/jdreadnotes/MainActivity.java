package com.onyx.jdreadnotes;

import android.app.Activity;
import android.view.WindowManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.content.Intent;
import android.view.inputmethod.InputMethodManager;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/** 主界面：全屏 WebView 展示云端任务板，点击完成/编辑/扔垃圾桶，定时轮询 */
public class MainActivity extends Activity {
    private WebView web;
    private NotesStore store;
    private CloudSync sync;
    private Handler ui = new Handler(Looper.getMainLooper());
    private String htmlTemplate;
    private String tab = "todo";
    private String lastData = null;

    /** 公网发送页地址 */
    private static final String SEND_URL = "https://eink-notes.app.workbuddy.host/?sharecode=SSHASOXWMY";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new NotesStore(this);
        htmlTemplate = readAsset("notes.html");

        web = new WebView(this);
        setContentView(web);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        s.setDomStorageEnabled(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                if (url != null && url.startsWith("act://")) { handleAction(url); return true; }
                return false;
            }
        });
        renderPage();

        sync = new CloudSync(this, new Runnable() {
            public void run() { refreshUi(); }
        });
        sync.start();
        try { startService(new Intent(this, KeepAliveService.class)); } catch (Exception e) {}
    }

    /** act://toggle/123 · act://trash/123 · act://restore/123 · act://delete/123 · act://edit/123
     *  · act://save/123/新文本 · act://tab/done · act://voice · act://imepicker */
    private void handleAction(String url) {
        String[] p = url.substring("act://".length()).split("/");
        if (p.length < 1) return;
        final String action = p[0];
        if ("tab".equals(action) && p.length >= 2) {
            tab = p[1];
            lastData = null; // tab 切换必须重绘
            ui.post(new Runnable() { public void run() { renderPage(); } });
            return;
        }
        if ("voice".equals(action)) {
            // 墨水屏语音：聚焦输入框 + 拉起输入法（推荐讯飞键盘，用键盘上的麦克风键说话）
            ui.post(new Runnable() { public void run() {
                web.evaluateJavascript("window.showVoice&&window.showVoice()", null);
                try {
                    InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                    imm.showSoftInput(web, InputMethodManager.SHOW_IMPLICIT);
                } catch (Exception e) {}
            }});
            return;
        }
        if ("imepicker".equals(action)) {
            ui.post(new Runnable() { public void run() {
                try {
                    InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                    imm.showInputMethodPicker();
                } catch (Exception e) {}
            }});
            return;
        }
        if ("edit".equals(action) && p.length >= 2) {
            long id;
            try { id = Long.parseLong(p[1]); } catch (Exception e) { return; }
            String text = "";
            org.json.JSONArray arr = store.all();
            for (int i = 0; i < arr.length(); i++) {
                if (arr.optJSONObject(i).optLong("id") == id) { text = arr.optJSONObject(i).optString("text"); break; }
            }
            final String js = "window.openEdit(" + id + "," + jsStr(text) + ")";
            ui.post(new Runnable() { public void run() { web.evaluateJavascript(js, null); } });
            return;
        }
        if ("save".equals(action) && p.length >= 3) {
            long id;
            try { id = Long.parseLong(p[1]); } catch (Exception e) { return; }
            String text = url.substring(("act://save/" + p[1] + "/").length());
            try { text = java.net.URLDecoder.decode(text, "UTF-8"); } catch (Exception e) {}
            final String t = text.trim();
            if (t.length() == 0) return;
            sync.updateText(id, t);
            return;
        }
        if (p.length < 2) return;
        final long id;
        try { id = Long.parseLong(p[1]); } catch (Exception e) { return; }
        if ("toggle".equals(action)) {
            boolean done = false;
            org.json.JSONArray arr = store.all();
            for (int i = 0; i < arr.length(); i++) {
                if (arr.optJSONObject(i).optLong("id") == id) { done = arr.optJSONObject(i).optBoolean("done"); break; }
            }
            sync.setDone(id, !done, null);
        } else if ("trash".equals(action)) {
            sync.setTrashed(id, true, null);
        } else if ("restore".equals(action)) {
            sync.setTrashed(id, false, null);
        } else if ("delete".equals(action)) {
            sync.remove(id, null);
        }
    }

    /* ---------- 渲染 ---------- */

    /** 数据没变就不重载页面，二维码展开状态不会被 5 秒轮询收起 */
    private void renderPage() {
        String data = store.all().toString();
        if (data.equals(lastData)) return;
        lastData = data;
        String page = htmlTemplate
                .replace("/*__DATA__*/", "var __DATA__=" + jsStr(data) + ";")
                .replace("/*__URL__*/", "var __URL__=" + jsStr(SEND_URL) + ";")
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
        b.append("\"");
        return b.toString();
    }

    private void refreshUi() {
        ui.post(new Runnable() {
            public void run() { renderPage(); }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (sync != null) sync.syncOnce();
        else refreshUi();
    }

    @Override
    protected void onDestroy() {
        if (sync != null) sync.stop();
        super.onDestroy();
    }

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
            return "<html><body>error</body></html>";
        }
    }
}
