const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('ledger', {
  getConfig: () => ipcRenderer.invoke('config:get'),
  saveConfig: (config) => ipcRenderer.invoke('config:save', config),
  testServer: (url) => ipcRenderer.invoke('server:test', url),
  openSystem: (url) => ipcRenderer.invoke('app:open', url),
  openSettings: () => ipcRenderer.invoke('app:settings'),
  quit: () => ipcRenderer.invoke('app:quit'),
  onAbout: (callback) => ipcRenderer.on('show-about', callback)
});
