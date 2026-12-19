# eink-app/ — JDRead 墨水屏客户端

跑在 JDRead 阅读器（Android 4.4 / API 19 / 固件按包名白名单安装，本项目包名 `com.onyx.jdreadnotes` 符合放行规则）上的常驻应用：**屏幕常显任务板 + 息屏待机图 + 智能设备控制**。

## 文件结构

| 文件 | 说明 |
|---|---|
| `src/.../MainActivity.java` | 主界面：WebView 渲染、息屏/亮屏广播、待机图截图（`captureStandby()` 手写 8 位灰度 PNG 编码器）、HA 设备页 |
| `src/.../CloudSync.java` | 云数据库轮询（亮屏 3s / 息屏 30s）+ 增删改（4.4 无 PATCH，原生 TLS socket 绕过） |
| `src/.../HaClient.java` / `HaEntity.java` | Home Assistant REST API 最小客户端（移植自 jdread-ha 项目） |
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
todo 页底部时钟右侧「设备」大按钮 → 设备页：**按房间（HA 区域）分页**，三列统一尺寸卡片横纵对齐，底部「上一页/下一页」大按钮点击翻页（墨水屏不滑动）；点一下即调用 HA 服务控制米家设备，离线实体置灰不可点。房间归属取自 HA 区域注册表（未配置区域时按名称关键词兜底）。

**地址与令牌在设备上自行配置**：设备页右上角「设置」→ 填 HA 地址与长期访问令牌（浏览器登录 HA → 用户名 → 安全 → 长期访问令牌 → 创建）→「保存并测试」自动回设备页验证；配置存应用私有存储。内置常量仅作出厂默认值；adb 高级用法可用 `/data/local/assets/ha_token.txt` 覆盖令牌（重启应用生效）。设备页期间息屏截图跳过，待机图保持 todo 看板。

## 构建与安装

```bash
bash build.sh     # 产出 bin/notes.apk
adb push bin/notes.apk /data/local/tmp/notes.apk
adb shell pm install -r /data/local/tmp/notes.apk
```

> ⚠️ 这是常驻应用：更新安装会自动重启进程；如手动杀进程需重新 `am start`，否则息屏待机图与唤醒直达失效。
