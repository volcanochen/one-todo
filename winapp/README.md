# winapp/ — Windows 正式桌面版（Electron）

one-todo 的 Windows 桌面客户端：**任务板 + 托盘常驻 + 开机自启 + 贴边投放条**。NSIS 安装包分发。

## 文件结构

| 文件 | 说明 |
|---|---|
| `main.js` | Electron 主进程：窗口/托盘/自启/投放条窗口管理 |
| `preload.js` | 渲染进程桥接 |
| `renderer/index.html` | 任务板页面（查看/新增/完成/垃圾桶） |
| `renderer/strip.html` | **投放条**：平时完全隐藏，从任意应用选中文本拖向屏幕边缘感应带（右缘/左缘/顶部居中，设置可选）时自动弹出，松手即发送；koffi 全局钩子（GetAsyncKeyState/GetCursorPos 轮询）检测拖动 |
| `package.json` | electron-builder 配置（NSIS，`npm run dist` 出安装包） |
| `dragtext.html` / `dragtest.html` | 拖拽行为调试页 |

## 使用

- 安装包：`npm install && npm run dist`，产物在 `dist/`（构建产物与 node_modules 不入库）
- 托盘图标常驻，主窗口可关可藏；投放条松手 1.5s 无操作自动收回

## 与 windows/ 轻量版的关系

`windows/` 是免安装轻量版（bat + ps1，拖拽窗口即发送）；本目录是完整桌面版（任务板 + 投放条 + 托盘 + 自启）。二选一使用，写同一个云数据库。
