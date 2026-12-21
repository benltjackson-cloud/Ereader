const { app, BrowserWindow, protocol, net, shell, session, Menu } = require('electron');
const path = require('path');
const { pathToFileURL } = require('url');
const fs = require('fs');

protocol.registerSchemesAsPrivileged([
  { scheme: 'app', privileges: { standard: true, secure: true, supportFetchAPI: true, corsEnabled: true, stream: true } }
]);

const ROOT = path.join(__dirname, 'app');
let win = null;
const pending = [];

function createWindow() {
  win = new BrowserWindow({
    width: 1120, height: 880, minWidth: 420, minHeight: 520,
    title: 'Reader', backgroundColor: '#0c0c0c', show: false,
    webPreferences: { contextIsolation: true, sandbox: true, spellcheck: false }
  });
  win.once('ready-to-show', () => { win.maximize(); win.show(); });
  win.loadURL('app://reader/index.html');
  win.webContents.setWindowOpenHandler(({ url }) => { if (/^https?:/.test(url)) shell.openExternal(url); return { action: 'deny' }; });
  win.webContents.on('will-navigate', (e, url) => { if (!url.startsWith('app://')) { e.preventDefault(); if (/^https?:/.test(url)) shell.openExternal(url); } });
  win.webContents.on('did-finish-load', () => { while (pending.length) openPath(pending.shift()); });
  win.on('closed', () => { win = null; });
}

// Files opened from Finder ("Open with Reader") are handed to the page as a File.
function openPath(p) {
  if (!win) { pending.push(p); return; }
  const name = path.basename(p);
  const url = 'app://reader/__file/' + encodeURIComponent(p);
  win.webContents.executeJavaScript(`fetch(${JSON.stringify(url)}).then(r=>r.arrayBuffer()).then(b=>window.openFilesFromHost&&openFilesFromHost([new File([b],${JSON.stringify(name)})]))`).catch(() => {});
}
app.on('open-file', (e, p) => { e.preventDefault(); if (app.isReady() && win) openPath(p); else pending.push(p); });

app.whenReady().then(() => {
  protocol.handle('app', (req) => {
    const u = new URL(req.url);
    let p = decodeURIComponent(u.pathname);
    if (p.startsWith('/__file/')) {
      const real = decodeURIComponent(p.slice(8));
      if (!/\.(epub|cbz|cbr|cb7)$/i.test(real) || !fs.existsSync(real)) return new Response('Not found', { status: 404 });
      return net.fetch(pathToFileURL(real).toString());
    }
    if (p === '/' || !p) p = '/index.html';
    const file = path.normalize(path.join(ROOT, p));
    if (!file.startsWith(ROOT)) return new Response('Forbidden', { status: 403 });
    return net.fetch(pathToFileURL(file).toString());
  });
  session.defaultSession.setPermissionRequestHandler((wc, permission, cb) => cb(['fileSystem', 'clipboard-sanitized-write', 'fullscreen', 'notifications'].includes(permission)));
  session.defaultSession.setPermissionCheckHandler((wc, permission) => ['fileSystem', 'clipboard-sanitized-write', 'fullscreen'].includes(permission));

  const template = [
    { role: 'appMenu' },
    { label: 'File', submenu: [{ label: 'Add Books…', accelerator: 'CmdOrCtrl+O', click: () => win && win.webContents.executeJavaScript("document.getElementById('file').click()", true) }, { type: 'separator' }, { role: 'close' }] },
    { role: 'editMenu' },
    { label: 'View', submenu: [{ role: 'reload' }, { role: 'toggleDevTools' }, { type: 'separator' }, { role: 'resetZoom' }, { role: 'zoomIn' }, { role: 'zoomOut' }, { type: 'separator' }, { role: 'togglefullscreen' }] },
    { role: 'windowMenu' }
  ];
  Menu.setApplicationMenu(Menu.buildFromTemplate(template));
  createWindow();
  app.on('activate', () => { if (!BrowserWindow.getAllWindows().length) createWindow(); });
});
app.on('window-all-closed', () => { if (process.platform !== 'darwin') app.quit(); });
