package com.onyx.einkphone;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;
import android.view.WindowManager;
import android.webkit.ValueCallback;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;

/** 手机端 one-todo 本体：直接输入/语音添加 + 分享接收，5 秒自动同步云端 */
public class MainActivity extends Activity {
    private WebView web;
    private String tpl;
    private JSONArray data = new JSONArray();
    private String tab = "todo";
    private String lastData = null;
    private Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean running = false;
    private Thread poller;
    private SpeechRecognizer recognizer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 无条件显示语音按钮：部分定制系统 isRecognitionAvailable 误报 false，实际可创建 SpeechRecognizer
        tpl = readAsset("board.html")
                .replace("/*__MIC__*/", "var __MIC__=true;");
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

    /** act://tab/x · act://add/文本 · act://voice · act://toggle/123 · act://trash/123 · act://restore/123 · act://delete/123 */
    private void handleAction(final String url) {
        final String[] p = url.substring("act://".length()).split("/");
        if (p.length < 1) return;
        final String action = p[0];
        if ("tab".equals(action)) {
            if (p.length >= 2) tab = p[1];
            lastData = null; // tab 切换必须重绘
            ui.post(new Runnable() { public void run() { render(); } });
            return;
        }
        if ("voice".equals(action)) {
            startVoice();
            return;
        }
        if ("add".equals(action)) {
            // encodeURIComponent 不会产出 '/'，取 act://add/ 之后的全部内容即原文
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
        if ("save".equals(action)) {
            // act://save/<id>/<encodeURIComponent(新文本)>
            if (p.length < 3) return;
            long sid;
            try { sid = Long.parseLong(p[1]); } catch (Exception e) { return; }
            String text = url.substring(("act://save/" + p[1] + "/").length());
            try { text = java.net.URLDecoder.decode(text, "UTF-8"); } catch (Exception e) {}
            final long fid = sid;
            final String ft = text.trim();
            if (ft.length() == 0) return;
            new Thread(new Runnable() {
                public void run() {
                    try {
                        CloudApi.updateText(fid, ft);
                        ui.post(new Runnable() { public void run() { syncNow(); } });
                    } catch (final Exception e) {
                        ui.post(new Runnable() {
                            public void run() { Toast.makeText(MainActivity.this, "保存失败：" + e.getMessage(), Toast.LENGTH_SHORT).show(); }
                        });
                    }
                }
            }, "act-save").start();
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

    /* ---------- 语音输入 ---------- */

    private void startVoice() {
        if (android.os.Build.VERSION.SDK_INT >= 23 &&
                checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 1001);
            return;
        }
        doVoice();
    }

    private void doVoice() {
        try {
            if (recognizer != null) { recognizer.destroy(); recognizer = null; }
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
            recognizer.setRecognitionListener(new RecognitionListener() {
                public void onResults(Bundle results) {
                    ArrayList<String> list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (list != null && list.size() > 0 && list.get(0) != null && list.get(0).trim().length() > 0) {
                        injectInput(list.get(0).trim());
                    } else {
                        Toast.makeText(MainActivity.this, "没听清，再试一次", Toast.LENGTH_SHORT).show();
                    }
                }
                public void onError(int err) {
                    String msg;
                    if (err == SpeechRecognizer.ERROR_NO_MATCH || err == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) msg = "没听清，再试一次";
                    else {
                        // 系统语音服务不可用（国内常见）→ 自动聚焦输入框并拉起键盘，引导用输入法自带的语音按钮
                        msg = "系统语音不可用，已拉起键盘：用输入法键盘上的 🎙 语音按钮";
                        ui.post(new Runnable() { public void run() { focusInputWithKeyboard(); } });
                    }
                    Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
                }
                public void onReadyForSpeech(Bundle params) { Toast.makeText(MainActivity.this, "请说话…", Toast.LENGTH_SHORT).show(); }
                public void onBeginningOfSpeech() {}
                public void onRmsChanged(float rmsdB) {}
                public void onBufferReceived(byte[] buffer) {}
                public void onEndOfSpeech() {}
                public void onPartialResults(Bundle partialResults) {}
                public void onEvent(int eventType, Bundle params) {}
            });
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN");
            recognizer.startListening(i);
        } catch (Exception e) {
            Toast.makeText(this, "语音识别启动失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void injectInput(String text) {
        final String js = "var el=document.getElementById('inp');if(el){el.value=" + jsStr(text) + ";el.focus();}";
        web.evaluateJavascript(js, null);
    }

    /** 聚焦输入框并弹出输入法（供系统语音不可用时降级到输入法语音按钮） */
    private void focusInputWithKeyboard() {
        web.evaluateJavascript("var el=document.getElementById('inp');if(el){el.focus();}", null);
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            imm.showSoftInput(web, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        } catch (Exception e) {}
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == 1001) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) doVoice();
            else Toast.makeText(this, "没有麦克风权限，无法语音输入", Toast.LENGTH_LONG).show();
        }
    }

    /* ---------- 数据轮询与渲染 ---------- */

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

    /** 数据没变就不重载页面；输入中或编辑浮层打开时不被 5 秒轮询清掉 */
    private void render() {
        final String d = data.toString();
        if (d.equals(lastData)) return;
        web.evaluateJavascript("(function(){var e=document.getElementById('edit');if(e&&e.style.display!=='none')return 'E';var i=document.getElementById('inp');return (i&&i.value)?i.value:'';})", new ValueCallback<String>() {
            public void onReceiveValue(String v) {
                // evaluateJavascript 返回 JSON 编码：编辑中 "E"、空串 ""、输入中 "\"xxx\""、页面未加载 "null"
                // "null" 说明页面还没渲染出来（或没有输入框），绝不能当成"输入中"，否则首帧永远画不出来（白屏）
                boolean busy = v != null && !"null".equals(v) && v.length() > 2;
                if (busy) { lastData = d; return; } // 正在输入/编辑：本轮不刷新，等下轮
                lastData = d;
                doRender();
            }
        });
    }

    private void doRender() {
        String page = tpl.replace("/*__DATA__*/", "var __DATA__=" + jsStr(data.toString()) + ";")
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
    protected void onDestroy() {
        running = false;
        if (poller != null) poller.interrupt();
        if (recognizer != null) { recognizer.destroy(); recognizer = null; }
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
            return "<html><body style='font-family:sans-serif;padding:20px'>加载失败：" + e.getMessage() + "</body></html>";
        }
    }
}
