const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('oneTodo', {
  isElectron: true,
  getConfig: () => ipcRenderer.invoke('get-config'),
  setConfig: (patch) => ipcRenderer.invoke('set-config', patch),
  sendNote: (text, device) => ipcRenderer.invoke('send-note', { text, device }),
  resizeStrip: (w) => ipcRenderer.send('strip-resize', w),
  minimizeMain: () => ipcRenderer.send('minimize-main'),
  onDropped: (cb) => ipcRenderer.on('note-dropped', (e, d) => cb(d)),
  onCfgChanged: (cb) => ipcRenderer.on('cfg-changed', (e, c) => cb(c)),
});
