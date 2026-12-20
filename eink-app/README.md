# eink-app/ — JDRead 墨水屏客户端

跑在 JDRead 阅读器（Android 4.4 / API 19 / 固件按包名白名单安装，本项目包名 `com.onyx.jdreadnotes` 符合放行规则）上的常驻应用：**屏幕常显任务板 + 息屏待机图 + 智能设备控制**。

## 文件结构

| 文件 | 说明 |
|---|---|
| `src/.../MainActivity.java` | 主界面：WebView 渲染、息屏/亮屏广播、待机图截图（`captureStandby()` 手写 8 位灰度 PNG 编码器）、HA 设备页 |
| `src/.../CloudSync.java` | 云数据库轮询（亮屏 3s / 息屏 30s）+ 增删改（4.4 无 PATCH，原生 TLS socket 绕过） |
| `src/.../HaClient.java` / `HaEntity.java` | Home Assistant 双端点客户端（外网隧道默认 + 在家自动切内网；TLSv1.2 强制、令牌由 NAS agent 发放） |
| `src/.../NotesStore.java` / `NoteServer.java` / `KeepAliveService.java` / `BootReceiver.java` | 本地缓存 / 分享接收 / 保活（不持锁）/ 开机自启 |
| `assets/notes.html` | 任务板页面（双击文字编辑、时钟三方案点击切换、状态/电量徽章） |
| `assets/ha.html` | 智能设备页（HA 实体大按钮，开=黑底、离线=虚线置灰） |
| `build.sh` | 一键编译（aapt + javac + dx + apksigner），产出 `bin/notes.apk` |

## 核心特性

### 屏幕常显（低功耗）
不加 `FLAG_KEEP_SCREEN_ON`、不加常驻唤醒锁——墨水屏断电保持画面，系统正常休眠，功耗极低；触摸唤醒自动恢复同步。

### 息屏待机图
息屏瞬间把当前画面写成固件待机图（`/data/local/assets/images/`，17 个文件名写全、8 位灰度、逆时针预旋转 90°），息屏面板显示最新 todo + 「休眠中 HH:mm」徽章 + 大时钟，兼做桌面时钟。数据变化即预写 + 息屏 600ms 快照双保险；Java 侧记录权威电源状态，页面加载完按真实状态补发徽章（防竞态）。详见根 README「墨水屏息屏待机」章节。

### 唤醒直达
固件唤醒会自动弹带密码的阅读主页，应用在 `SCREEN_ON` 后 800ms 把自己拉回前台盖过它——唤醒直接进 one-todo。

### 智能设备控制（Home Assistant）
todo 页底部时钟右侧「房子」图标 → 设备页：**按房间（HA 区域）分页的 3×3 九宫格**，三列卡片横纵对齐、按实体类型线性 SVG 图标，底部房间 tab 一点即跳（超 9 个设备自动分段，墨水屏不滑动）；点一下即调用 HA 服务控制米家设备，离线实体置灰不可点。todo 页底部时钟左侧「齿轮」图标可直达 Android 系统设置。

**双端点自动切换**：默认外网隧道（请求自动拼 sharecode 过平台门禁）；进设备页 800ms 探测内网 HA，通了切内网直连，请求失败自动换线重试。

**令牌零配置**：HA 令牌由 NAS agent 发放（内网 `http://{NAS}:{agent端口}/token`、外网 `{隧道}/__agent__/ha-token?sharecode=…`），app 惰性获取并缓存，401 自动重取；外网请求不带凭据（agent 在内网侧注入）。设备页右上角「设置」可配：内网 HA 地址 / 外网地址 / 分享码 / agent 端口（默认 8125），保存即回设备页测试。设备页期间息屏截图跳过，待机图保持 todo 看板。

兼容性：Android 4.4 默认不开 TLSv1.2（`HaClient.Tls12` 强制启用）；系统信任库不认现代 CA，外网 https 放宽证书校验（外网不带凭据，风险可控）。

## 构建与安装

```bash
bash build.sh     # 产出 bin/notes.apk
adb push bin/notes.apk /data/local/tmp/notes.apk
adb shell pm install -r /data/local/tmp/notes.apk
```

> ⚠️ 这是常驻应用：更新安装会自动重启进程；如手动杀进程需重新 `am start`，否则息屏待机图与唤醒直达失效。
