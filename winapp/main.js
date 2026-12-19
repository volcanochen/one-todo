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
let narrowT = null, hideT = null;

function workArea() { return screen.getPrimaryDisplay().workArea; }

/* 投放条几何：idle=展开提示 / hot=拖拽悬停高亮。窗口平时隐藏，
   全局拖动检测发现「按住左键拖动且光标靠近屏幕边缘」时才弹出 */
function stripBounds(state) {
  const wa = workArea();
  if (cfg.side === 'top') {
    const w = 340;
    const h = state === 'hot' ? 170 : 78;
    return { x: Math.round(wa.x + (wa.width - w) / 2), y: wa.y + 4, width: w, height: h };
  }
  const h = 250;
  const w = state === 'hot' ? 240 : 74;
  const x = cfg.side === 'left' ? wa.x + 2 : wa.x + wa.width - w - 2;
  return { x: Math.round(x), y: Math.round(wa.y + (wa.height - h) / 2), width: w, height: h };
}

function createMain() {
  win = new BrowserWindow({
    width: 980, height: 760, minWidth: 760, minHeight: 560,
    title: 'One Todo 桌面版',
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
  clearTimeout(narrowT); clearTimeout(hideT);
  if (!cfg.strip) return;
  strip = new BrowserWindow(Object.assign({}, stripBounds('idle'), {
    frame: false, transparent: true, alwaysOnTop: true, skipTaskbar: true,
    resizable: false, hasShadow: false, show: false,
    webPreferences: { preload: path.join(__dirname, 'preload.js') }
  }));
  strip.setAlwaysOnTop(true, 'screen-saver');
  strip.webContents.on('console-message', (e, l, m) => console.log('[strip]', m));
  strip.loadFile(path.join(__dirname, 'renderer', 'strip.html'),
    { search: 'mode=' + (cfg.side === 'top' ? 'top' : 'edge') });
}

/* 展开/收回投放条。同状态且已可见时跳过 setBounds——拖拽过程中
   反复重排窗口会打断系统的 OLE 拖拽循环 */
let lastState = null;
function setStripState(state) {
  if (!strip) return;
  clearTimeout(narrowT); clearTimeout(hideT);
  if (state === lastState && strip.isVisible()) return;
  lastState = state;
  strip.setBounds(stripBounds(state));
  if (!strip.isVisible()) strip.showInactive();
  strip.webContents.send('strip-state', state);
  /* 无交互 8 秒后自动收回 */
  narrowT = setTimeout(hideStrip, 8000);
}
function hideStrip() {
  clearTimeout(narrowT); clearTimeout(hideT);
  lastState = null;
  if (strip && strip.isVisible()) strip.hide();
}
function hideStrip() {
  clearTimeout(narrowT); clearTimeout(hideT);
  if (strip && strip.isVisible()) strip.hide();
}

/* ---------- 全局拖动检测 ----------
   轮询 GetAsyncKeyState/GetCursorPos：按住左键且位移>12px 判定为拖动，
   拖动光标进入屏幕边缘感应带时弹出投放条；松开后延时收回。 */
function inEdgeZone(x, y) {
  const wa = screen.getPrimaryDisplay().workArea;
  if (cfg.side === 'top') {
    return y >= wa.y && y <= wa.y + 220 &&
           x >= wa.x + wa.width / 2 - 280 && x <= wa.x + wa.width / 2 + 280;
  }
  const edgeX = cfg.side === 'left' ? wa.x : wa.x + wa.width;
  return Math.abs(x - edgeX) <= 220 && y >= wa.y + 80 && y <= wa.y + wa.height - 80;
}

function startDragDetect() {
  let koffi;
  try { koffi = require('koffi'); } catch (e) { console.log('[dragdetect] koffi unavailable: ' + e.message); return; }
  try {
    const POINT = koffi.struct('POINT_dd', { x: 'long', y: 'long' });
    const user32 = koffi.load('user32.dll');
    const GetAsyncKeyState = user32.func('short __stdcall GetAsyncKeyState(int nVirtKey)');
    const GetCursorPos = user32.func('bool __stdcall GetCursorPos(_Out_ POINT_dd *lpPoint)');
    let downSeen = false, downPos = null, dragging = false;
    console.log('[dragdetect] started');
    setInterval(() => {
      try {
        if (!cfg.strip || !strip || !win) return;
        const ldown = !!(GetAsyncKeyState(0x01) & 0x8000);
        const p = { x: 0, y: 0 };
        GetCursorPos(p);
        if (ldown && !downSeen) {
          downSeen = true; downPos = { x: p.x, y: p.y }; return;
        }
        if (ldown && downSeen) {
          if (!dragging && Math.abs(p.x - downPos.x) + Math.abs(p.y - downPos.y) > 12) {
            dragging = true;
            console.log('[dragdetect] drag started', p.x, p.y);
          }
          if (dragging && strip && !strip.isVisible() && inEdgeZone(p.x, p.y)) {
            console.log('[dragdetect] near edge -> show strip');
            setStripState('idle');
          }
          return;
        }
        if (!ldown && downSeen) {
          downSeen = false;
          if (dragging) {
            dragging = false;
            console.log('[dragdetect] drag ended -> hide in 1.5s');
            clearTimeout(hideT);
            hideT = setTimeout(hideStrip, 1500);
          }
          downPos = null;
        }
      } catch (e) {}
    }, 40);
  } catch (e) {
    console.log('[dragdetect] init failed: ' + e.message);
  }
}

function createTray() {
  const ic = nativeImage.createFromPath(path.join(__dirname, 'build', 'tray.png'));
  tray = new Tray(ic);
  tray.setToolTip('One Todo 桌面版');
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: '显示主窗口', click: () => { if (win) { win.show(); win.focus(); } } },
    { label: '拖动感应投放条：开', type: 'checkbox', checked: cfg.strip, click: (mi) => { setCfg({ strip: mi.checked }); if (win) win.webContents.send('cfg-changed', cfg); } },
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
  console.log('[send-note] request from', e.sender === (strip && strip.webContents) ? 'strip' : 'main');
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
  if (state === 'hot') setStripState('hot');
  else if (state === 'idle') setStripState('idle');
  else hideStrip();
});
ipcMain.on('strip-alive', () => {
  if (!strip) return;
  clearTimeout(narrowT);
  narrowT = setTimeout(hideStrip, 8000);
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
    startDragDetect();
  });
  app.on('before-quit', () => { quitting = true; });
  app.on('window-all-closed', () => { /* tray keeps alive */ });
}
