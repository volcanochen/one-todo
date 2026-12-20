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
import android.content.Context;
import android.content.IntentFilter;
import android.content.BroadcastReceiver;
import android.view.inputmethod.InputMethodManager;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/** 主界面：全屏 WebView 展示云端任务板，点击完成/编辑/扔垃圾桶，定时轮询 */
public class MainActivity extends Activity {
    private WebView web;
    private NotesStore store;
    private CloudSync sync;
    private Handler ui = new Handler(Looper.getMainLooper());
    private String htmlTemplate;
    private String haTemplate;
    /** 设备页竞态防护：页面加载完成前，HA 回调消息先缓冲在 pendingHaJs */
    private boolean haPageReady = false;
    private String pendingHaJs = null;
    /** 设备页代次：每次 showDevices 自增，旧的重试链据此作废 */
    private int haGen = 0;
    private String haSettingsTemplate;
    private String tab = "todo";
    private String lastData = null;
    private BroadcastReceiver screenReceiver;
    private BroadcastReceiver batReceiver;
    private int batteryPct = -1;
    /** 智能设备页（Home Assistant）：正在显示设备页时 todo 页保持不动，息屏截图也跳过 */
    private boolean showingDevices = false;
    private HaClient haClient;
    private java.util.List<HaEntity> lastDevices = new java.util.ArrayList<HaEntity>();
    /** 数据变化后置位，onPageFinished（页面真正渲染完成）时立即截图写待机图 */
    private boolean pendingCapture = false;
    /** Java 侧权威电源状态：息屏/亮屏瞬间下发的 setPwr JS 若赶上页面重载会被丢弃，
     *  导致待机图徽章错误。页面每次加载完成后按这里的真实状态补发徽章 */
    private boolean screenIsOn = true;
    private String sleepTime = "";
    /** 仅息屏瞬间短暂持有的锁（6 秒自动超时释放）：保证"先同步→再截图"能跑完。平时休眠零锁零功耗 */
    private android.os.PowerManager.WakeLock cpuLock;
    private android.net.wifi.WifiManager.WifiLock wifiLock;

    /** 公网发送页地址 */
    private static final String SEND_URL = "https://eink-notes.app.workbuddy.host/?sharecode=SSHASOXWMY";

    /** Home Assistant 双端点：默认外网隧道，探测到在家自动切内网直连。
     *  外网走 WorkBuddy 隧道（平台门禁要求每个请求带 sharecode，由 HaClient
     *  自动拼接；HA 令牌由 NAS agent 在内网侧注入）。app 端零令牌配置：
     *  内网/外网线路的 HA 令牌都由 agent 发放（内网 :8125/token、
     *  外网 /__agent__/ha-token），HaClient 惰性获取并缓存。 */
    private static final String HA_URL = "http://192.168.50.2:8123";
    private static final String HA_EXT_URL = "https://smarthome-tunnel.app.workbuddy.host";
    private static final String HA_SHARECODE = "7UGRDUHFEP";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new NotesStore(this);
        htmlTemplate = readAsset("notes.html");
        haTemplate = readAsset("ha.html");
        haSettingsTemplate = readAsset("ha_settings.html");
        haClient = new HaClient(haUrl(), haExtUrl(), haSharecode(), haAgentPort());

        web = new WebView(this);
        setContentView(web);
        // 不加 FLAG_KEEP_SCREEN_ON：墨水屏断电后画面保持，系统休眠时屏幕仍显示 todo 内容，
        // 系统挂起后整机功耗极低；休眠期间轮询线程自动冻结，唤醒后自动恢复同步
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
            @Override
            public void onPageFinished(WebView v, String url) {
                // 设备页：标记就绪并冲积压消息（修复竞态：HA 回调早于页面加载完成时
                // evaluateJavascript 落在旧页面上下文里被静默丢弃 → "正在加载"永不结束）
                if (showingDevices) {
                    haPageReady = true;
                    if (pendingHaJs != null) {
                        web.evaluateJavascript(pendingHaJs, null);
                        pendingHaJs = null;
                    }
                    return;
                }
                // 页面真正渲染完成后：推电量
                if (batteryPct >= 0) {
                    web.evaluateJavascript("window.setBattery&&window.setBattery(" + batteryPct + ")", null);
                }
                // 按 Java 侧记录的真实电源状态补发徽章：息屏/亮屏瞬间的 setPwr JS
                // 若赶上页面重载会被丢弃（徽章错成"运行中"/卡在"休眠中"），这里兜底纠正
                if (screenIsOn) {
                    web.evaluateJavascript("window.setPwr&&window.setPwr('run')", null);
                } else {
                    web.evaluateJavascript("window.setPwr&&window.setPwr('sleep'," + jsStr(sleepTime) + ")", null);
                }
                if ((pendingCapture || !screenIsOn) && !showingDevices) {
                    // 亮屏：仅数据变化预写；息屏：页面加载完必截图（重载后的新页面必须写成待机图）。
                    // 设备页不写待机图——待机图永远保持 todo 看板
                    pendingCapture = false;
                    if (!screenIsOn) holdSleepCaptureLocks(); // 截图期间别让 CPU 挂起
                    ui.removeCallbacks(captureRun);
                    ui.postDelayed(captureRun, 300);
                }
            }
        });
        renderPage();

        sync = new CloudSync(this, new Runnable() {
            public void run() { refreshUi(); }
        });
        sync.start();
        try { startService(new Intent(this, KeepAliveService.class)); } catch (Exception e) {}
        registerScreenReceiver();
        registerBattery();
        initSleepCaptureLocks();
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
        if ("home".equals(action)) {
            // act://home：打开 Android 原生系统设置（Settings）。one-todo 仍在后台
            // 常驻，息屏待机图照常更新；回应用电源键唤醒直达即可。
            try {
                Intent i = new Intent(android.provider.Settings.ACTION_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Throwable e1) {
                // 回退显式启动（防个别固件禁了隐式 settings intent）
                try {
                    Intent i = new Intent().setClassName("com.android.settings",
                            "com.android.settings.Settings");
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Throwable e) {
                    android.util.Log.w("todo-standby", "go settings failed: " + e);
                }
            }
            return;
        }
        if ("devices".equals(action)) {
            // 智能设备页（Home Assistant）：列表异步拉取，页面先显示"正在加载"
            ui.post(new Runnable() { public void run() { showDevices(); } });
            return;
        }
        if ("hasettings".equals(action)) {
            ui.post(new Runnable() { public void run() { showHaSettings(); } });
            return;
        }
        if ("hasave".equals(action)) {
            // act://hasave/<enc内网地址>/<enc外网地址>/<enc分享码>：用户在设置页保存，立即生效并回设备页测试
            final String rest = url.substring("act://hasave/".length());
            ui.post(new Runnable() { public void run() { saveHaSettings(rest); } });
            return;
        }
        if ("back".equals(action)) {
            // 设备页返回 todo：强制重绘（设备页期间轮询到的数据变化此时才应用）
            ui.post(new Runnable() { public void run() {
                showingDevices = false;
                lastData = null;
                renderPage();
            }});
            return;
        }
        if ("hatoggle".equals(action) && p.length >= 2) {
            // act://hatoggle/<entity_id>：调用 HA 服务，完成后自动刷新列表
            final String eid = url.substring("act://hatoggle/".length());
            toggleDevice(eid);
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
        if ("reader".equals(action)) {
            // 右上角「阅」按钮：回 JDRead 原来的阅读器主页
            ui.post(new Runnable() { public void run() {
                try { startActivity(getPackageManager().getLaunchIntentForPackage("com.onyx.jdread")); }
                catch (Throwable e) {}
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
        if (showingDevices) return; // 设备页期间轮询到的变化暂存，返回 todo 时统一重绘
        String data = store.all().toString();
        if (data.equals(lastData)) {
            pendingCapture = false; // 没有重载发生，之前挂起的截图任务作废（防止徽章错状态的旧截图）
            return;
        }
        lastData = data;
        String page = htmlTemplate
                .replace("/*__DATA__*/", "var __DATA__=" + jsStr(data) + ";")
                .replace("/*__URL__*/", "var __URL__=" + jsStr(SEND_URL) + ";")
                .replace("/*__TAB__*/", "var __TAB__=" + jsStr(tab) + ";");
        web.loadDataWithBaseURL("file:///android_asset/", page, "text/html", "UTF-8", null);
        // 数据变了就预写息屏图：固件在入睡瞬间加载图片文件。置位标记，
        // onPageFinished（页面真正渲染完）后 250ms 立即截图——既快又不截到半成品页面。
        // 仅亮屏时预写——息屏时整页重载会把徽章重置成"运行中"，反而污染息屏图
        boolean interactive = true;
        try {
            // API 19：isInteractive() 不存在，用 isScreenOn()
            interactive = ((android.os.PowerManager) getSystemService(POWER_SERVICE)).isScreenOn();
        } catch (Throwable e) {}
        if (interactive) pendingCapture = true;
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

    /* ---------- 智能设备（Home Assistant） ---------- */

    /** HA 地址/令牌：设置页保存的 SharedPreferences 优先；否则令牌回退
     *  /data/local/assets/ha_token.txt（adb 换令牌免重装），再回退内置常量 */
    private String haUrl() {
        return getSharedPreferences("ha", MODE_PRIVATE).getString("url", HA_URL);
    }

    /** 外网隧道地址（空串 = 停用外网，只走内网直连） */
    private String haExtUrl() {
        return getSharedPreferences("ha", MODE_PRIVATE).getString("ext_url", HA_EXT_URL);
    }

    /** 平台门禁分享码（外网每个请求都要带） */
    private String haSharecode() {
        return getSharedPreferences("ha", MODE_PRIVATE).getString("sharecode", HA_SHARECODE);
    }

    /** 内网 agent 令牌服务端口（设置页可配；agent 与 HA 同机时无需改动，默认 8125） */
    private int haAgentPort() {
        return getSharedPreferences("ha", MODE_PRIVATE).getInt("agent_port", 8125);
    }

    /** 设置页：预填当前地址/分享码（令牌由 agent 发放，不再配置），用户修改后 act://hasave 保存 */
    private void showHaSettings() {
        showingDevices = true; // 设置页属于设备流程：息屏截图同样跳过
        String page = haSettingsTemplate.replace("/*__HA_SET__*/",
                "var __HA_URL__=" + jsStr(haUrl()) + ";"
                + "var __HA_EXT__=" + jsStr(haExtUrl()) + ";var __HA_SC__=" + jsStr(haSharecode()) + ";"
                + "var __HA_AP__=" + haAgentPort() + ";");
        web.loadDataWithBaseURL("file:///android_asset/", page, "text/html", "UTF-8", null);
    }

    /** 保存设置页提交的地址/分享码/agent端口（URL 编码传输），立即重建客户端并回设备页测试连接。
     *  格式 act://hasave/<enc内网地址>/<enc外网地址>/<enc分享码>/<agent端口>；
     *  端口段可选（兼容旧 3 段），非法值忽略；令牌不再保存（历史遗留的 token 键一并清掉）。 */
    private void saveHaSettings(String rest) {
        try {
            String[] p = rest.split("/");
            String a = java.net.URLDecoder.decode(p[0], "UTF-8").trim();
            if (a.length() == 0) return;
            String x = p.length >= 2 ? java.net.URLDecoder.decode(p[1], "UTF-8").trim() : haExtUrl();
            String c = p.length >= 3 ? java.net.URLDecoder.decode(p[2], "UTF-8").trim() : haSharecode();
            android.content.SharedPreferences.Editor ed = getSharedPreferences("ha", MODE_PRIVATE).edit()
                    .putString("url", a).putString("ext_url", x)
                    .putString("sharecode", c).remove("token");
            if (p.length >= 4) {
                try {
                    int ap = Integer.parseInt(java.net.URLDecoder.decode(p[3], "UTF-8").trim());
                    if (ap >= 1 && ap <= 65535) ed.putInt("agent_port", ap);
                } catch (NumberFormatException ignore) {}
            }
            ed.commit();
            haClient = new HaClient(haUrl(), haExtUrl(), haSharecode(), haAgentPort());
        } catch (Throwable e) {
            android.util.Log.w("todo-standby", "ha save failed: " + e);
        }
        showDevices(); // 回设备页拉一次，连接失败页面会显示明确错误
    }

    /** 打开设备页：先加载静态骨架（含"正在加载"），再异步拉 HA 实体回推渲染 */
    private void showDevices() {
        showingDevices = true;
        haPageReady = false; // 新页面加载完成前，HA 回调一律先进缓冲
        haGen++;             // 作废旧的拉取/重试链
        String page = haTemplate.replace("/*__DEV__*/", "var __DEV__='[]';");
        web.loadDataWithBaseURL("file:///android_asset/", page, "text/html", "UTF-8", null);
        refreshDevices();
    }

    /** WiFi 是否已连接（API 19 用 NetworkInfo，无新 API 依赖） */
    private boolean isNetworkUp() {
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            android.net.NetworkInfo ni = cm == null ? null : cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Throwable e) { return true; } // 查不到就别拦，让正常流程去报错
    }

    /** 拉 HA 实体 → 按房间（HA 区域）分组（在线在前、离线在后）→ 房间数组回推给页面分页渲染。
     *  先等 WiFi 连上（解锁后重连要 10-40 秒，ENETUNREACH 秒失败，干重试没意义），再拉数据；
     *  拉取失败仍有 5×5s 重试兜底 */
    private void refreshDevices() {
        final int gen = haGen; // 代次防护：重进设备页后，旧的重试链作废
        new Thread(new Runnable() { public void run() {
            // 阶段一：等 WiFi 连接，最多 45 秒（15×3s）
            for (int i = 0; i < 15 && !isNetworkUp(); i++) {
                if (gen != haGen) return;
                pushDevicesJs("window.devWait&&window.devWait(" + jsStr("等待设备 WiFi 连接… (" + (i + 1) + "/15)") + ")");
                try { Thread.sleep(3000); } catch (InterruptedException ie) { return; }
            }
            if (gen != haGen) return;
            if (!isNetworkUp()) {
                pushDevicesJs("window.devError&&window.devError(" + jsStr("WiFi 一直没连上：请检查设备网络后，点右上角「返回」再进设备页") + ")");
                return;
            }
            Throwable lastErr = null;
            for (int attempt = 0; attempt < 5; attempt++) {
                try {
                    java.util.List<HaEntity> list = haClient.fetchStates();
                    synchronized (MainActivity.this) { lastDevices = list; }
                    java.util.Collections.sort(list, new java.util.Comparator<HaEntity>() {
                        public int compare(HaEntity a, HaEntity b) {
                            boolean na = a.isUnavailable(), nb = b.isUnavailable();
                            if (na != nb) return na ? 1 : -1; // 可用的在前
                            return 0; // 其余保持 HA 原序
                        }
                    });
                    // 房间归属：优先 HA 区域注册表，失败则按名称关键词猜，猜不出进"其他"
                    java.util.HashMap<String, String> roomOf = null;
                    try { roomOf = haClient.fetchRoomMap(); } catch (Throwable ignore) {}
                    java.util.LinkedHashMap<String, java.util.List<HaEntity>> rooms =
                            new java.util.LinkedHashMap<String, java.util.List<HaEntity>>();
                    java.util.List<HaEntity> other = new java.util.ArrayList<HaEntity>();
                    for (HaEntity e : list) {
                        String r = (roomOf != null) ? roomOf.get(e.id) : null;
                        if (r == null || r.length() == 0) r = roomFromName(e.name);
                        if (r.length() == 0) { other.add(e); continue; }
                        java.util.List<HaEntity> l = rooms.get(r);
                        if (l == null) { l = new java.util.ArrayList<HaEntity>(); rooms.put(r, l); }
                        l.add(e);
                    }
                    if (!other.isEmpty()) rooms.put("其他", other);
                    org.json.JSONArray arr = new org.json.JSONArray();
                    for (java.util.Map.Entry<String, java.util.List<HaEntity>> en : rooms.entrySet()) {
                        org.json.JSONObject pg = new org.json.JSONObject();
                        pg.put("name", en.getKey());
                        org.json.JSONArray ds = new org.json.JSONArray();
                        for (HaEntity e : en.getValue()) {
                            org.json.JSONObject o = new org.json.JSONObject();
                            o.put("id", e.id);
                            o.put("name", e.name);
                            o.put("label", e.stateLabel());
                            o.put("on", e.isOn());
                            o.put("na", e.isUnavailable());
                            ds.put(o);
                        }
                        pg.put("devs", ds);
                        arr.put(pg);
                    }
                    if (gen != haGen) return; // 用户已重进设备页，本轮结果作废（防旧数据覆盖新页面）
                    pushDevicesJs("window.setRooms&&window.setRooms(" + jsStr(arr.toString()) + ")");
                    return; // 成功即结束重试链
                } catch (Throwable e) {
                    lastErr = e;
                    if (gen != haGen) return; // 用户已重进设备页，本轮作废
                    if (attempt < 4) {
                        pushDevicesJs("window.devWait&&window.devWait(" + jsStr("网络未就绪，5 秒后自动重试 (" + (attempt + 2) + "/5)…") + ")");
                        try { Thread.sleep(5000); } catch (InterruptedException ie) { return; }
                        if (gen != haGen) return;
                    }
                }
            }
            pushDevicesJs("window.devError&&window.devError(" + jsStr(String.valueOf(lastErr == null ? "未知错误" : lastErr.getMessage())) + ")");
        }}, "ha-fetch").start();
    }

    /** 名称猜房间（HA 未配置区域时的兜底） */
    private static String roomFromName(String n) {
        if (n == null) return "";
        String[] ks = {"客厅", "次卧", "主卧", "卧室", "电脑房", "书房", "厨房", "卫生间",
                "阳台", "餐厅", "玄关", "走廊", "儿童房", "客房"};
        for (String k : ks) if (n.contains(k)) return k;
        if (n.contains("电脑")) return "电脑房";
        return "";
    }

    private void pushDevicesJs(final String js) {
        ui.post(new Runnable() { public void run() {
            if (!haPageReady) { pendingHaJs = js; return; } // 页面未就绪：缓冲，onPageFinished 统一注入
            web.evaluateJavascript(js, null);
        }});
    }

    /** 点击设备：调 HA 服务（cover/lock 的动作随状态在 HaEntity 里已定好），完成后刷新状态 */
    private void toggleDevice(final String id) {
        new Thread(new Runnable() { public void run() {
            if (!isNetworkUp()) {
                pushDevicesJs("window.devError&&window.devError(" + jsStr("WiFi 未连接，等设备联网后再点设备（点右上角「返回」再进即可刷新）") + ")");
                return;
            }
            HaEntity target = null;
            synchronized (MainActivity.this) {
                for (HaEntity e : lastDevices) { if (e.id.equals(id)) { target = e; break; } }
            }
            if (target == null || target.isUnavailable()) return;
            try {
                haClient.callService(target);
                refreshDevices(); // 重新拉状态，按钮状态以 HA 为准
            } catch (Throwable e) {
                String m = String.valueOf(e.getMessage());
                boolean offline = m.contains("ENETUNREACH") || m.contains("EHOSTUNREACH")
                        || m.contains("failed to connect") || m.contains("Network is unreachable");
                pushDevicesJs("window.devError&&window.devError(" + jsStr(offline
                        ? "WiFi 断了，等设备联网后点右上角「返回」再进设备页"
                        : "控制失败：" + m) + ")");
            }
        }}, "ha-toggle").start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (sync != null) sync.syncOnce();
        else refreshUi();
    }

    @Override
    protected void onPause() {
        super.onPause();
    }

    /** 息屏截图任务：captureStandby 开头会移除 pending 的本任务防重复 */
    private final Runnable captureRun = new Runnable() { public void run() { captureStandby(); } };

    /** 初始化息屏瞬间用的短时锁：CPU 挂起和 WiFi 睡眠都会打断"同步→截图"流程，
     *  所以 SCREEN_OFF 时短暂持锁（6 秒超时自动释放），截图完成后立即释放，平时休眠零锁 */
    private void initSleepCaptureLocks() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            cpuLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "todo:sleepcap");
            cpuLock.setReferenceCounted(false);
        } catch (Throwable e) {}
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) getSystemService(WIFI_SERVICE);
            wifiLock = wm.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "todo:sleepcap");
            wifiLock.setReferenceCounted(false);
        } catch (Throwable e) {}
    }

    private void holdSleepCaptureLocks() {
        try { if (cpuLock != null) cpuLock.acquire(6000); } catch (Throwable e) {} // CPU 锁自带超时
        try { if (wifiLock != null) wifiLock.acquire(); } catch (Throwable e) {}   // WifiLock 需手动释放（见 releaseSleepCaptureLocks）
    }

    private void releaseSleepCaptureLocks() {
        try { if (cpuLock != null && cpuLock.isHeld()) cpuLock.release(); } catch (Throwable e) {}
        try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (Throwable e) {}
    }

    /** 电量广播（sticky，注册即收到一次）：变化时推给页面右上角徽章 */
    private void registerBattery() {
        batReceiver = new BroadcastReceiver() {
            public void onReceive(Context context, Intent i) {
                int lv = i.getIntExtra("level", -1), sc = i.getIntExtra("scale", -1);
                if (lv >= 0 && sc > 0) {
                    batteryPct = lv * 100 / sc;
                    final String js = "window.setBattery&&window.setBattery(" + batteryPct + ")";
                    ui.post(new Runnable() { public void run() { web.evaluateJavascript(js, null); } });
                }
            }
        };
        registerReceiver(batReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
    }

    /** 息屏/亮屏广播 → 息屏瞬间把当前画面（todo+大时钟，标记"休眠中"）写成固件待机图，
     *  固件息屏时从 /data/local/assets/images/ 读取待机图刷到墨水屏面板。
     *  时序保证息屏画面不过期：入睡 → 立即强制拉一次云端 → 渲染完成后再截图；
     *  网络卡死时由 4 秒保底定时器兜底（用入睡瞬间的画面，绝不留过期旧图） */
    private void registerScreenReceiver() {
        screenReceiver = new BroadcastReceiver() {
            public void onReceive(Context context, Intent i) {
                final String act = i.getAction();
                ui.post(new Runnable() {
                    public void run() {
                        if (Intent.ACTION_SCREEN_OFF.equals(act)) {
                            screenIsOn = false; // Java 侧权威状态，页面重载完成后据此补发徽章
                            if (showingDevices) {
                                // 设备页入睡：待机图保持最后的 todo 看板，不截图不持锁不拉同步
                                return;
                            }
                            // 先短暂持锁（6 秒超时自动释放）：防止 CPU 挂起/WiFi 睡眠打断同步+截图
                            holdSleepCaptureLocks();
                            String t = new java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
                                    .format(new java.util.Date());
                            sleepTime = t;
                            // 徽章切"休眠中"并写入 localStorage（重载后不丢），大时钟跳到当前时间
                            // （若此刻页面恰好在重载，这条 JS 会丢，由 onPageFinished 按真实状态补发）
                            web.evaluateJavascript("window.setPwr&&window.setPwr('sleep'," + jsStr(t) + ")", null);
                            // 立刻保存（600ms，不等同步）：固件在入睡瞬间就加载息屏图，必须抢在它前面；
                            // 平时数据变化时已预写过最新画面，这里只需补上"休眠中"徽章
                            ui.removeCallbacks(captureRun);
                            ui.postDelayed(captureRun, 600);
                            // 同步完成后若数据有变化，重渲染完成再补一次截图（供下次息屏用）
                            if (sync != null) {
                                sync.syncOnce(new Runnable() {
                                    public void run() { pendingCapture = true; }
                                });
                            }
                        } else if (Intent.ACTION_SCREEN_ON.equals(act)) {
                            screenIsOn = true; // 同上，onPageFinished 据此补发徽章
                            web.evaluateJavascript("window.setPwr&&window.setPwr('run')", null);
                            releaseSleepCaptureLocks(); // 万一截图流程被异常中断，亮屏时兜底释放
                            // 唤醒立即拉一次云端，避免亮屏后最长 30 秒才看到新任务
                            if (sync != null) sync.syncOnce();
                            // 解锁后一律回 todo 页：若息屏前停在设备页，残影会被当成真页面点按，
                            // 而 WiFi 重连前点设备必然 ENETUNREACH 报错
                            if (showingDevices) {
                                showingDevices = false;
                                lastData = null; // 强制重绘
                                ui.post(new Runnable() { public void run() { renderPage(); } });
                            }
                            // 固件唤醒时会自动把 JDRead 主页（带密码的 ExternalActivity）拉到前台，
                            // 延迟 800ms 把 one-todo 拉回最前，盖过密码页 → 唤醒直接进 one-todo
                            ui.postDelayed(new Runnable() {
                                public void run() {
                                    try {
                                        Intent self = new Intent(MainActivity.this, MainActivity.class);
                                        self.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                                                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                                        startActivity(self);
                                    } catch (Throwable e) {
                                        android.util.Log.w("todo-standby", "wake-front failed: " + e);
                                    }
                                }
                            }, 800);
                        }
                    }
                });
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(screenReceiver, f);
    }

    /** 把当前 WebView 渲染内容写成 SurfaceFlinger 待机图（需要 /data/local/assets/images 可写，adb 里已 chmod 777）。
     *  固件息屏直接把图刷到面板原生横向缓冲（不经过系统 90° 旋转），所以要先逆时针旋转 90°；
     *  固件按屏保分组+轮播索引选文件（ret01-03/ani01-03/san01-03/standby-0~7），全部写满保证任何选择都命中 */
    private void captureStandby() {
        ui.removeCallbacks(captureRun); // 防止同步路径与保底定时器重复触发
        FileOutputStream fos = null;
        try {
            int w = web.getWidth(), h = web.getHeight();
            if (w <= 0 || h <= 0) { android.util.Log.w("todo-standby", "capture skip: web size " + w + "x" + h); return; }
            Bitmap src = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
            web.draw(new Canvas(src));
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.postRotate(-90); // 逆时针 90°，与固件面板原生方向对齐
            Bitmap bmp = Bitmap.createBitmap(src, 0, 0, w, h, m, true);
            src.recycle();
            byte[] png = grayPngBytes(bmp);
            bmp.recycle();
            String[] names = {"standby-0", "standby-1", "standby-2", "standby-3", "standby-4",
                    "standby-5", "standby-6", "standby-7",
                    "ret01", "ret02", "ret03", "ani01", "ani02", "ani03", "san01", "san02", "san03"};
            for (String n : names) {
                fos = new FileOutputStream("/data/local/assets/images/" + n + ".png");
                fos.write(png);
                fos.close();
                fos = null;
            }
            android.util.Log.d("todo-standby", "capture ok " + png.length + "B -> 17 files");
        } catch (Throwable e) {
            android.util.Log.w("todo-standby", "capture failed: " + e);
            if (fos != null) try { fos.close(); } catch (Exception ignore) {}
        } finally {
            releaseSleepCaptureLocks(); // 截图完成立即释放，剩余休眠时间零锁零功耗
        }
    }

    /** 固件 SurfaceFlinger 的待机图解码器只认 8 位灰度 PNG（colortype 0），
     *  Bitmap.compress 输出 RGB（colortype 2）会解码失败回退预置图，所以手写灰度 PNG 编码器 */
    private static byte[] grayPngBytes(Bitmap bmp) throws Exception {
        int w = bmp.getWidth(), h = bmp.getHeight();
        int[] px = new int[w];
        byte[] raw = new byte[h * (w + 1)];
        int o = 0;
        for (int y = 0; y < h; y++) {
            bmp.getPixels(px, 0, w, 0, y, w, 1);
            raw[o++] = 0; // 每行 filter type 0
            for (int x = 0; x < w; x++) {
                int p = px[x];
                int r = (p >> 16) & 255, g = (p >> 8) & 255, b = p & 255;
                raw[o++] = (byte) ((r * 299 + g * 587 + b * 114) / 1000);
            }
        }
        java.util.zip.Deflater def = new java.util.zip.Deflater(9);
        def.setInput(raw);
        def.finish();
        java.io.ByteArrayOutputStream idat = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = def.deflate(buf)) > 0) idat.write(buf, 0, n);
        def.end();
        java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
        png.write(new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
        writeChunk(png, 0x49484452, new byte[]{ // IHDR: w,h,8bit,灰度(0),压缩0,过滤0,隔行0
            (byte) ((w >>> 24) & 255), (byte) ((w >>> 16) & 255), (byte) ((w >>> 8) & 255), (byte) (w & 255),
            (byte) ((h >>> 24) & 255), (byte) ((h >>> 16) & 255), (byte) ((h >>> 8) & 255), (byte) (h & 255),
            8, 0, 0, 0, 0});
        writeChunk(png, 0x49444154, idat.toByteArray());
        writeChunk(png, 0x49454E44, new byte[0]);
        return png.toByteArray();
    }

    private static void writeChunk(java.io.OutputStream out, int type, byte[] data) throws Exception {
        out.write(new byte[]{(byte) ((data.length >>> 24) & 255), (byte) ((data.length >>> 16) & 255),
                (byte) ((data.length >>> 8) & 255), (byte) (data.length & 255)});
        byte[] td = new byte[4 + data.length];
        td[0] = (byte) ((type >>> 24) & 255);
        td[1] = (byte) ((type >>> 16) & 255);
        td[2] = (byte) ((type >>> 8) & 255);
        td[3] = (byte) (type & 255);
        System.arraycopy(data, 0, td, 4, data.length);
        out.write(td);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(td);
        long v = crc.getValue();
        out.write(new byte[]{(byte) ((v >>> 24) & 255), (byte) ((v >>> 16) & 255),
                (byte) ((v >>> 8) & 255), (byte) (v & 255)});
    }

    @Override
    protected void onDestroy() {
        if (sync != null) sync.stop();
        if (screenReceiver != null) { try { unregisterReceiver(screenReceiver); } catch (Exception e) {} }
        if (batReceiver != null) { try { unregisterReceiver(batReceiver); } catch (Exception e) {} }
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
