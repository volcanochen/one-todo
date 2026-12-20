# one-todo

跨设备的极简待办 / 速记系统：手机、电脑、墨水屏阅读器共用同一份云端任务表，点击完成即划线，可扔进垃圾桶并随时查看恢复。

## 界面预览

| JDRead 墨水屏（息屏待机=桌面时钟） | N6 手机端 | Windows 桌面版 | H5 网页 |
|---|---|---|---|
| ![JDRead 墨水屏](docs/eink-standby.png) | ![手机端](docs/phone.png) | ![Windows](docs/windows.png) | ![H5](docs/h5.png) |

## 组成

| 目录 | 说明 |
|---|---|
| `web/` | 公网 H5 任务板（手机/任意浏览器可访问，扫码即达） |
| `windows/` | Windows 轻量版：拖拽文字/文件到窗口即发送，双击 `发到one-todo.bat` 启动 |
| `winapp/` | Windows 正式桌面版（Electron，NSIS 安装包）：任务板 + 托盘 + 开机自启；**投放条**平时隐藏，从任意应用选中文本拖向屏幕边缘（右缘/左缘/顶部居中，可在设置里选）时自动出现，松手即发送 |
| `android-app/` | Android 客户端：注册系统分享目标，任意 App 点「分享 → 发到 one-todo」即可添加；内置任务板 |
| `eink-app/` | JDRead 墨水屏阅读器客户端：屏幕常显任务板，点击可完成/扔垃圾桶；息屏后显示待机快照+桌面时钟；**智能设备控制**：Home Assistant 双端点（外网隧道默认 + 在家自动切内网），点按即控米家设备 |
| `docs/` | 各端界面截图（README 预览图） |

> 每个子目录有自己的 README.md，介绍该端的文件结构、构建与使用细节。

## 数据模型

云端 WorkBuddy Cloud 数据库 `notes` 表：

```sql
id BIGINT PK · text TEXT · device TEXT
created_at TIMESTAMPTZ · updated_at TIMESTAMPTZ
done BOOLEAN    -- 完成（前端划线）
trashed BOOLEAN -- 在垃圾桶中
```

状态语义：待办 = `trashed=false, done=false`；已完成 = `trashed=false, done=true`；垃圾桶 = `trashed=true`。

## REST 接口

所有客户端共用同一个 REST 端点（请求头 `x-wb-webapp-access-key`）：

- `GET  .../notes?select=id,text,created_at,done,trashed&order=id.desc&limit=300`
- `POST .../notes` body `{"text":"...","device":"phone"}` — 新增
- `PATCH .../notes?id=eq.N` body `{"done":true}` / `{"trashed":true}` — 完成 / 扔垃圾桶 / 恢复
- `DELETE .../notes?id=eq.N` — 彻底删除

> 兼容性说明：Android 4.4 的 `HttpURLConnection` 不支持 PATCH，`CloudSync.java` / `CloudApi.java` 中用原生 TLS socket 手工构造 PATCH 请求绕过。

## 构建 Android APK

需要 JDK 8、Android build-tools 30.0.3、platform android-30。修改 `build.sh` 顶部路径后：

```bash
cd android-app && bash build.sh   # 产出 bin/phone.apk（分享目标）
cd eink-app   && bash build.sh    # 产出 bin/notes.apk（墨水屏常显）
```

安装到手机：`adb install -r android-app/bin/phone.apk`，之后在任意 App 里「分享」即可看到「发到 one-todo」。

安装到 JDRead：固件有按包名的安装白名单，`adb install` 会被拦，需 push 后安装且包名须为 `com.onyx.*` 前缀（本项目包名已符合）：

```bash
adb push eink-app/bin/notes.apk /data/local/tmp/notes.apk
adb shell pm install -r /data/local/tmp/notes.apk
adb shell am start -n com.onyx.jdreadnotes/.MainActivity
```

## 墨水屏息屏待机（eink-app 特性）

JDRead 息屏后不黑屏——应用把当前画面写成固件待机图，息屏面板显示最新 todo + 「休眠中 HH:mm」徽章 + 大时钟，兼做桌面时钟。低功耗：不加任何唤醒锁（`FLAG_KEEP_SCREEN_ON`/WakeLock 全无），面板断电保持画面，系统正常休眠，触摸唤醒自动恢复同步（轮询 30s）。

固件息屏图接管三个硬性格式要求（`MainActivity.captureStandby()` 已处理）：

1. **8 位灰度 PNG（colortype 0）** —— RGB PNG 固件解码失败，静默回退预置图（手写 `grayPngBytes()` 编码器）
2. **逆时针预旋转 90°** —— 息屏图直通面板原生横向缓冲（1448×1072），不经过系统旋转
3. **写全 17 个文件名**（`standby-0~7` + `ret01-03` + `ani01-03` + `san01-03`）—— 固件按屏保分组+轮播索引选文件

依赖：`/data/local/assets/images/` 目录可写（需 `chmod 777`，原目录已备份为 `images_bak`）。

## 智能设备控制（eink-app 特性）

todo 页底部时钟右侧「房子」图标进入设备页：**按房间（HA 区域）分页的 3×3 九宫格**，三列卡片横纵对齐，底部房间 tab 一点即跳（超 9 个设备自动分段，墨水屏不滑动）；拉取家庭 Home Assistant（Docker 本机部署 + Xiaomi Miot Auto 集成）的全部可控实体（light / switch / fan / cover / lock / climate…），**点一下即控制真实米家设备**，完成后自动刷新状态；离线实体置灰不可点。设备页期间息屏截图跳过，待机图保持 todo 看板。

**双端点自动切换**：默认走外网隧道 `https://smarthome-tunnel.app.workbuddy.host`（自建 TCP-over-WS 反向隧道，agent 跑在 NAS；每个请求自动拼 sharecode 过平台门禁）；进入设备页时 800ms 快速探测内网 HA 地址，通了（在家）自动切内网直连，请求失败也会自动换线重试。

**令牌零配置**：app 里不配置任何 HA 令牌，统一由 NAS 上的 agent 发放——在家走 `http://{NAS}:{agent端口}/token`（agent 的 LAN 令牌服务），在外经隧道 `/__agent__/ha-token?sharecode=…`；令牌获取后缓存，收到 401 自动重取（agent 换令牌/换 HA 实例免重装）。外网请求不带凭据（agent 在内网侧注入令牌，平台边缘会覆盖客户端 Authorization 头）。

**设备页右上角「设置」可配 4 项**：内网 HA 地址 / 外网隧道地址 / 分享码 / agent 令牌端口（默认 8125），保存即回设备页测试。

兼容性要点：Android 4.4 默认不开 TLSv1.2（需显式启用），且系统信任库太老不认现代 CA（外网 https 需放宽证书校验——外网请求不带凭据，风险可控）。

## 架构

```
手机(任意App分享) ─┐
电脑(拖拽/网页)   ─┼─→ 云数据库 notes ─← 30秒轮询 ─ JDRead 墨水屏常显
H5 网页(扫码)     ─┘
```

任一端点击完成 / 扔垃圾桶 / 恢复，其余端自动同步（亮屏时最多 30 秒）。
