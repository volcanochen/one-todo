const { app, BrowserWindow, ipcMain, Tray, Menu, nativeImage, screen } = require('electron');
const path = require('path');
const fs = require('fs');

const EP = 'https://eink-notes.app.workbuddy.host/.cloud/database/rest/notes';
const KEY = 'wbpk_JTSiVwViLeQIy7z7Ctz5W9_bkMsOIQi6ZO5joWhXpWJOz0mvE51e4p8';

const cfgPath = () => path.join(app.getPath('userData'), 'config.json');
const DEFAULT_CFG = { strip: true, side: 'right', autostart: false };
let cfg = Object.assign({}, DEFAULT_CFG);

function loadCfg() {
  try { cfg = Object.assign({}, DEFAULT_CFG, JSON.parse(fs.readFileSync(cfgPath(), 'utf8'))); }
  catch (e) { cfg = Object.assign({}, DEFAULT_CFG); }
}
function saveCfg() {
  try { fs.writeFileSync(cfgPath(), JSON.stringify(cfg, null, 2)); } catch (e) {}
  try { app.setLoginItemSettings({ openAtLogin: !!cfg.autostart }); } catch (e) {}
}

let win = null, strip = null, tray = null, quitting = false;
let narrowT = null;

function workArea() { return screen.getPrimaryDisplay().workArea; }

/* 投放条三态几何：narrow=6px 细线感应态 / idle=展开提示 / hot=拖拽悬停高亮
   常驻可见细线是刻意的：Windows 对透明窗口的拖放命中要求像素实际可见，
   隐形热区（低 alpha/纯黑）拖放会穿透，常驻可见方案才可靠（旧版实测可命中） */
function stripBounds(state) {
  const wa = workArea();
  if (cfg.side === 'top') {
    const w = 340;
    const h = state === 'hot' ? 170 : (state === 'narrow' ? 6 : 78);
    return { x: Math.round(wa.x + (wa.width - w) / 2), y: wa.y + (state === 'narrow' ? 2 : 4), width: w, height: h };
  }
  const h = 250;
  const w = state === 'hot' ? 240 : (state === 'narrow' ? 6 : 74);
  const x = cfg.side === 'left' ? wa.x + 2 : wa.x + wa.width - w - 2;
  return { x: Math.round(x), y: Math.round(wa.y + (wa.height - h) / 2), width: w, height: h };
}

function createMain() {
  win = new BrowserWindow({
    width: 980, height: 760, minWidth: 760, minHeight: 560,
    autoHideMenuBar: true, backgroundColor: '#f3f4f6',
    icon: path.join(__dirname, 'build', 'icon.png'),
    webPreferences: { preload: path.join(__dirname, 'preload.js') }
  });
  win.loadFile(path.join(__dirname, 'renderer', 'index.html'));
  win.on('close', (e) => { if (!quitting) { e.preventDefault(); win.hide(); } });
  win.on('page-title-updated', (e) => e.preventDefault());
}

function destroyStrip() { if (strip) { strip.destroy(); strip = null; } }

function createDropUI() {
  destroyStrip();
  clearTimeout(narrowT);
  if (!cfg.strip) return;
  strip = new BrowserWindow(Object.assign({}, stripBounds('narrow'), {
    frame: false, transparent: true, alwaysOnTop: true, skipTaskbar: true,
    resizable: false, hasShadow: false,
    webPreferences: { preload: path.join(__dirname, 'preload.js') }
  }));
  strip.setAlwaysOnTop(true, 'screen-saver');
  strip.webContents.on('console-message', (e, l, m) => console.log('[strip]', m));
  strip.loadFile(path.join(__dirname, 'renderer', 'strip.html'),
    { search: 'mode=' + (cfg.side === 'top' ? 'top' : 'edge') });
}

/* 展开/收回投放条 */
function setStripState(state) {
  if (!strip) return;
  clearTimeout(narrowT);
  strip.setBounds(stripBounds(state));
  if (!strip.isVisible()) strip.showInactive();
  strip.webContents.send('strip-state', state);
  if (state !== 'narrow') {
    /* 无交互 8 秒后收回细线 */
    narrowT = setTimeout(() => setStripState('narrow'), 8000);
  }
}

function createTray() {
  const ic = nativeImage.createFromPath(path.join(__dirname, 'build', 'tray.png'));
  tray = new Tray(ic);
  tray.setToolTip('one-todo');
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: '显示主窗口', click: () => { if (win) { win.show(); win.focus(); } } },
    { label: '投放条：开', type: 'checkbox', checked: cfg.strip, click: (mi) => { setCfg({ strip: mi.checked }); if (win) win.webContents.send('cfg-changed', cfg); } },
    { type: 'separator' },
    { label: '退出', click: () => { quitting = true; app.quit(); } }
  ]));
  tray.on('click', () => { if (win) { win.show(); win.focus(); } });
}

function setCfg(patch) {
  cfg = Object.assign({}, cfg, patch);
  saveCfg();
  if (patch.strip !== undefined || patch.side !== undefined) createDropUI();
  return cfg;
}

/* ---------- IPC ---------- */
ipcMain.handle('get-config', () => cfg);
ipcMain.handle('set-config', (e, patch) => {
  const c = setCfg(patch);
  if (win) win.webContents.send('cfg-changed', c);
  return c;
});
ipcMain.handle('send-note', async (e, arg) => {
  const text = String((arg && arg.text) || '').trim();
  if (!text) throw new Error('empty');
  const body = { text: text.length > 2000 ? text.slice(0, 2000) + '…' : text, device: (arg && arg.device) || 'pc' };
  const r = await fetch(EP, {
    method: 'POST',
    headers: { 'x-wb-webapp-access-key': KEY, 'Content-Type': 'application/json; charset=utf-8' },
    body: JSON.stringify(body)
  });
  if (!r.ok) throw new Error('HTTP ' + r.status);
  if (win) win.webContents.send('note-dropped', { ok: true, text: body.text, from: e.sender === (strip && strip.webContents) ? 'strip' : 'main' });
  return true;
});
ipcMain.on('strip-resize', (e, state) => {
  if (!strip || strip.webContents !== e.sender) return;
  setStripState(state === 'hot' ? 'hot' : (state === 'idle' ? 'idle' : 'narrow'));
});
ipcMain.on('strip-alive', () => {
  if (!strip) return;
  clearTimeout(narrowT);
  narrowT = setTimeout(() => setStripState('narrow'), 8000);
});
ipcMain.on('minimize-main', () => { if (win) win.minimize(); });

/* ---------- lifecycle ---------- */
const gotLock = app.requestSingleInstanceLock();
if (!gotLock) { app.quit(); } else {
  app.on('second-instance', () => { if (win) { win.show(); win.focus(); } });
  app.whenReady().then(() => {
    loadCfg();
    try { app.setLoginItemSettings({ openAtLogin: !!cfg.autostart }); } catch (e) {}
    createMain();
    createDropUI();
    createTray();
    screen.on('display-metrics-changed', () => {
      if (strip && strip.isVisible()) strip.setBounds(stripBounds('narrow'));
    });
  });
  app.on('before-quit', () => { quitting = true; });
  app.on('window-all-closed', () => { /* tray keeps alive */ });
}
