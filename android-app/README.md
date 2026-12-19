# android-app/ — Android 手机客户端

装在 N6 手机（Android 15 折叠屏，targetSdk 30+）上的 one-todo 客户端：**系统分享目标 + 任务板**。

## 文件结构

| 文件 | 说明 |
|---|---|
| `src/.../ShareActivity.java` | 系统分享入口：任意 App 里点「分享 → 发到 one-todo」把文字/网页直接写入云数据库 |
| `src/.../MainActivity.java` | 内置任务板（WebView），查看/完成/垃圾桶 |
| `src/.../CloudApi.java` | 云数据库 REST 客户端（含 Android 4.4 兼容的原生 TLS PATCH 通道） |
| `assets/board.html` | 任务板页面 |
| `build.sh` | 一键编译，产出 `bin/phone.apk` |

## 使用

安装后无需打开 App：在任何应用里选中内容 → 分享 → 「发到 one-todo」即完成添加；任务可在内置板或墨水屏/H5 上查看完成。

## 构建

```bash
bash build.sh                 # 产出 bin/phone.apk（targetSdk ≥30，Android 15 可直装）
adb install -r bin/phone.apk
```
