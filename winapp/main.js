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

function placeStrip() {
  if (!strip) return;
  const wa = screen.getPrimaryDisplay().workArea;
  const b = strip.getBounds();
  const x = cfg.side === 'left' ? wa.x + 2 : wa.x + wa.width - b.width - 2;
  strip.setPosition(Math.round(x), Math.round(wa.y + wa.height - b.height - 8));
}

function destroyStrip() { if (strip) { strip.destroy(); strip = null; } }

function createStrip() {
  destroyStrip();
  if (!cfg.strip) return;
  strip = new BrowserWindow({
    width: 74, height: 250, frame: false, transparent: true,
    alwaysOnTop: true, skipTaskbar: true, resizable: false, hasShadow: false,
    show: false, webPreferences: { preload: path.join(__dirname, 'preload.js') }
  });
  strip.setAlwaysOnTop(true, 'screen-saver');
  strip.webContents.on('did-fail-load', (e, ec, ed, url) => console.log('[strip] fail-load', ec, ed, url));
  strip.webContents.on('did-finish-load', () => console.log('[strip] loaded'));
  strip.webContents.on('console-message', (e, l, m) => console.log('[strip]', m));
  strip.on('ready-to-show', () => { placeStrip(); strip.showInactive(); console.log('[strip] shown at', JSON.stringify(strip.getBounds())); });
  strip.loadFile(path.join(__dirname, 'renderer', 'strip.html'));
  screen.on('display-metrics-changed', placeStrip);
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
  if (patch.strip !== undefined || patch.side !== undefined) createStrip();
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
ipcMain.on('strip-resize', (e, w) => {
  if (!strip || strip.webContents !== e.sender) return;
  const b = strip.getBounds();
  const wa = screen.getPrimaryDisplay().workArea;
  const x = cfg.side === 'left' ? wa.x + 2 : wa.x + wa.width - w - 2;
  strip.setBounds({ x: Math.round(x), y: b.y, width: Math.round(w), height: b.height });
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
    createStrip();
    createTray();
  });
  app.on('before-quit', () => { quitting = true; });
  app.on('window-all-closed', () => { /* tray keeps alive */ });
}
