const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('hotspot', {
  enter: () => ipcRenderer.send('hotspot-dragenter')
});
