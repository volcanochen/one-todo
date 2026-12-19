# windows/ — Windows 轻量版（免安装）

不装 Electron、零依赖的 one-todo 桌面发送端：双击 bat 即用，把选中的文字/文件**拖进窗口**即发送到云端。

## 文件

| 文件 | 说明 |
|---|---|
| `发到one-todo.bat` | 启动器：双击打开发送窗口 |
| `index.html` | 发送窗口页面：拖拽文字/文件投放即 POST 入库，也支持手输；带任务列表 |
| `投放条.bat` | 启动贴边投放条（配合 `drop_bar.ps1`） |
| `drop_bar.ps1` | WPF 贴边投放条：Topmost 常驻屏幕右缘，DragEnter 展宽，Drop 取 UnicodeText/FileDrop 发送 |

## 使用

1. 双击 `发到one-todo.bat`（或 `投放条.bat` 开投放条）
2. 在任意应用里选中文本/文件，拖到窗口（或屏幕右缘投放条）上松手 → 入库 `device=pc-drop`
3. 所有端自动同步

> 需要 PowerShell 5.1；中文脚本已存为 UTF-8 BOM，勿改行尾。
