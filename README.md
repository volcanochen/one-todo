# one-todo

跨设备的极简待办 / 速记系统：手机、电脑、墨水屏阅读器共用同一份云端任务表，点击完成即划线，可扔进垃圾桶并随时查看恢复。

## 组成

| 目录 | 说明 |
|---|---|
| `web/` | 公网 H5 任务板（手机/任意浏览器可访问，扫码即达） |
| `windows/` | Windows 桌面客户端：拖拽文字/文件到窗口即发送，双击 `发到one-todo.bat` 启动 |
| `android-app/` | Android 客户端：注册系统分享目标，任意 App 点「分享 → 发到 one-todo」即可添加；内置任务板 |
| `eink-app/` | JDRead 墨水屏阅读器客户端：屏幕常显任务板，点击可完成/扔垃圾桶 |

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

## 架构

```
手机(任意App分享) ─┐
电脑(拖拽/网页)   ─┼─→ 云数据库 notes ─← 5秒轮询 ─ JDRead 墨水屏常显
H5 网页(扫码)     ─┘
```

任一端点击完成 / 扔垃圾桶 / 恢复，其余端 5 秒内自动同步。
