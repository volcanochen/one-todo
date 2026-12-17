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
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;

/** 主界面：全屏 WebView 展示云端任务板，点击完成/扔垃圾桶，定时轮询 */
public class MainActivity extends Activity {
    private WebView web;
    private NotesStore store;
    private CloudSync sync;
    private Handler ui = new Handler(Looper.getMainLooper());
    private String htmlTemplate;
    private String tab = "todo";
    private String lastData = null;
    private SpeechRecognizer recognizer;

    /** 公网发送页地址 */
    private static final String SEND_URL = "https://eink-notes.app.workbuddy.host/?sharecode=SSHASOXWMY";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new NotesStore(this);
        boolean mic = SpeechRecognizer.isRecognitionAvailable(this);
        htmlTemplate = readAsset("notes.html")
                .replace("/*__MIC__*/", "var __MIC__=" + mic + ";");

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

    /** act://toggle/123 · act://trash/123 · act://restore/123 · act://delete/123 · act://tab/done · act://voice */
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
            startVoice();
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

    /* ---------- 语音添加（设备无语音识别服务时按钮自动隐藏） ---------- */

    private void startVoice() {
        if (SpeechRecognizer.isRecognitionAvailable(this)) {
            doVoice();
        } else {
            Toast.makeText(this, "本机没有语音识别服务", Toast.LENGTH_LONG).show();
        }
    }

    private void doVoice() {
        try {
            if (recognizer != null) { recognizer.destroy(); recognizer = null; }
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
            recognizer.setRecognitionListener(new RecognitionListener() {
                public void onResults(Bundle results) {
                    ArrayList<String> list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (list != null && list.size() > 0 && list.get(0) != null && list.get(0).trim().length() > 0) {
                        sync.addText(list.get(0).trim());
                        Toast.makeText(MainActivity.this, "已添加 ✓", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(MainActivity.this, "没听清，再试一次", Toast.LENGTH_SHORT).show();
                    }
                }
                public void onError(int err) {
                    String msg;
                    if (err == SpeechRecognizer.ERROR_NO_MATCH || err == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) msg = "没听清，再试一次";
                    else msg = "语音识别不可用（错误码 " + err + "）";
                    Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
                }
                public void onReadyForSpeech(Bundle params) {}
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
            return "<html><body>error</body></html>";
        }
    }
}
