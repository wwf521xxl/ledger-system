const { app, BrowserWindow, ipcMain, Menu, shell } = require('electron');
const path = require('path');
const fs = require('fs');

app.disableHardwareAcceleration();
process.on('uncaughtException', (err) => {
  try {
    fs.appendFileSync(path.join(process.cwd(), 'client-error.log'),
      new Date().toISOString() + ' ' + (err.stack || err.message) + '\n');
  } catch (_) {}
});

const CONFIG_FILE = () => path.join(app.getPath('userData'), 'config.json');
let mainWindow = null;
const gotLock = app.requestSingleInstanceLock();
if (!gotLock) app.quit();

function readConfig() {
  try {
    return JSON.parse(fs.readFileSync(CONFIG_FILE(), 'utf8'));
  } catch {
    return {};
  }
}

function saveConfig(config) {
  fs.mkdirSync(app.getPath('userData'), { recursive: true });
  fs.writeFileSync(CONFIG_FILE(), JSON.stringify(config, null, 2), 'utf8');
}

function normalizeUrl(raw) {
  let url = String(raw || '').trim();
  if (!url) throw new Error('请输入服务器地址');
  if (!/^https?:\/\//i.test(url)) url = 'http://' + url;
  url = url.replace(/\/+$/, '');
  const parsed = new URL(url);
  if (!parsed.hostname) throw new Error('服务器地址格式不正确');
  return url;
}

async function checkServer(raw) {
  const url = normalizeUrl(raw);
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 6000);
  try {
    const resp = await fetch(url + '/login', {
      method: 'GET',
      redirect: 'manual',
      signal: controller.signal,
      headers: { 'User-Agent': 'LedgerAssistantDesktop/0.1' }
    });
    const status = resp.status;
    if (status === 200) return { ok: true, status, url, message: '连接成功' };
    if (status === 302 || status === 303) return { ok: true, status, url, message: '连接成功（跳转登录）' };
    if (status === 401 || status === 403) return { ok: false, status, url, message: '服务器可达，但登录页返回 ' + status };
    return { ok: false, status, url, message: '服务器返回 HTTP ' + status };
  } catch (e) {
    return { ok: false, status: 0, url, message: e.name === 'AbortError' ? '连接超时' : ('连接失败：' + e.message) };
  } finally {
    clearTimeout(timer);
  }
}

function settingsPage() {
  if (!mainWindow) return;
  mainWindow.loadFile(path.join(__dirname, 'renderer', 'index.html'));
}

function errorPage(url, code, desc) {
  if (!mainWindow) return;
  mainWindow.loadFile(path.join(__dirname, 'renderer', 'error.html'), {
    query: { url: url || '', code: String(code || ''), desc: desc || '' }
  });
}

async function openSystem(rawUrl) {
  const url = normalizeUrl(rawUrl);
  saveConfig({ serverUrl: url, updatedAt: new Date().toISOString() });
  await mainWindow.loadURL(url);
  mainWindow.setTitle('统计店铺账务助手');
}

function createMenu() {
  const template = [
    {
      label: '系统',
      submenu: [
        { label: '重新加载', accelerator: 'CmdOrCtrl+R', click: () => mainWindow && mainWindow.reload() },
        { label: '服务器设置', accelerator: 'CmdOrCtrl+,', click: settingsPage },
        { type: 'separator' },
        { role: 'quit', label: '退出' }
      ]
    },
    {
      label: '查看',
      submenu: [
        { role: 'togglefullscreen', label: '全屏' },
        { role: 'zoomIn', label: '放大' },
        { role: 'zoomOut', label: '缩小' },
        { role: 'resetZoom', label: '重置缩放' }
      ]
    },
    {
      label: '帮助',
      submenu: [
        { label: '打开日志目录', click: () => shell.openPath(app.getPath('userData')) },
        { label: '关于', click: () => mainWindow && mainWindow.webContents.send('show-about') }
      ]
    }
  ];
  Menu.setApplicationMenu(Menu.buildFromTemplate(template));
}

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 1280,
    height: 860,
    minWidth: 980,
    minHeight: 640,
    title: '统计店铺账务助手',
    icon: path.join(__dirname, 'build', 'icon.ico'),
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: false
    }
  });

  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https?:/i.test(url)) shell.openExternal(url);
    return { action: 'deny' };
  });

  mainWindow.webContents.on('did-fail-load', (event, code, desc, validatedURL, isMainFrame) => {
    if (!isMainFrame) return;
    if (validatedURL.startsWith('file://')) return;
    errorPage(validatedURL, code, desc);
  });

  const cfg = readConfig();
  if (cfg.serverUrl) {
    mainWindow.loadURL(cfg.serverUrl).catch(() => errorPage(cfg.serverUrl, 0, '无法打开服务器'));
  } else {
    settingsPage();
  }
}

ipcMain.handle('config:get', () => readConfig());
ipcMain.handle('config:save', (event, config) => {
  const url = normalizeUrl(config.serverUrl);
  saveConfig({ serverUrl: url, updatedAt: new Date().toISOString() });
  return { ok: true, serverUrl: url };
});
ipcMain.handle('server:test', async (event, url) => checkServer(url));
ipcMain.handle('app:open', async (event, url) => {
  try {
    await openSystem(url);
    return { ok: true };
  } catch (e) {
    return { ok: false, message: e.message };
  }
});
ipcMain.handle('app:settings', () => { settingsPage(); return { ok: true }; });
ipcMain.handle('app:quit', () => app.quit());

app.on('second-instance', () => {
  if (mainWindow) {
    if (mainWindow.isMinimized()) mainWindow.restore();
    mainWindow.focus();
  }
});

app.whenReady().then(() => {
  createMenu();
  createWindow();
  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow();
  });
});

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') app.quit();
});
