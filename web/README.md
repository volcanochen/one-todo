# web/ — 公网 H5 任务板

one-todo 的网页端，部署在 WorkBuddy 云（https://eink-notes.app.workbuddy.host），手机/任意浏览器扫码即达。墨水屏、桌面版里的「发送页二维码」都指向这里。

## 文件

| 文件 | 说明 |
|---|---|
| `index.html` | 任务板页面：查看 / 新增 / 完成划线 / 扔垃圾桶 / 恢复，单文件无构建 |
| `sdk.js` | WorkBuddy Cloud SDK（打包产物），负责云数据库访问与鉴权 |

## 特点

- 纯静态页面，直接读写云数据库 `notes` 表（请求头 `x-wb-webapp-access-key` 鉴权）
- URL 带 `?sharecode=XXXX` 分享码即可访问，作为各端「发送到 one-todo」的公共入口
- 与其他端通过轮询自动同步，无需登录

## 发布

改动后需用户确认才发布到线上（协作规则：线上 H5 更新不自动发布）。
