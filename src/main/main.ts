import { BrowserWindow, Menu, app, clipboard, dialog, ipcMain, safeStorage, shell } from 'electron';
import { randomUUID } from 'node:crypto';
import * as fs from 'node:fs';
import * as path from 'node:path';
import { AppCore } from '../core/app';
import { CertError } from '../core/certs';
import type { CertExportResult, CertImportResult, NetworkConfig, Settings, UiEvent } from '../core/types';

let win: BrowserWindow | null = null;
let core: AppCore;

function createWindow(): void {
  win = new BrowserWindow({
    width: 1180,
    height: 760,
    minWidth: 640,
    minHeight: 420,
    title: 'Onda IRC',
    backgroundColor: '#ffffff',
    icon: path.join(__dirname, '..', 'icon.png'),
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
    },
  });
  Menu.setApplicationMenu(null);
  void win.loadFile(path.join(__dirname, '..', 'renderer', 'index.html'));
  // Los enlaces del chat se abren en el navegador del sistema, nunca dentro de la aplicación.
  win.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https?:\/\//i.test(url)) void shell.openExternal(url);
    return { action: 'deny' };
  });
  win.webContents.on('will-navigate', (e) => e.preventDefault());
  win.on('closed', () => (win = null));
}

// En pruebas, todo el estado (incluidas las preferencias de la ventana) va a la carpeta indicada.
if (process.env.ONDA_DATA_DIR) app.setPath('userData', process.env.ONDA_DATA_DIR);

app.whenReady().then(() => {
  const dataDir = process.env.ONDA_DATA_DIR || app.getPath('userData');
  core = new AppCore({
    dataDir,
    downloadsDir: process.env.ONDA_DATA_DIR ? path.join(dataDir, 'descargas') : path.join(app.getPath('downloads'), 'Onda IRC'),
    version: `Onda IRC ${app.getVersion()}`,
    // Las contraseñas guardadas se cifran con el almacén de claves del sistema cuando está disponible.
    secrets: safeStorage.isEncryptionAvailable()
      ? {
          encrypt: (plain) => safeStorage.encryptString(plain).toString('base64'),
          decrypt: (cipher) => safeStorage.decryptString(Buffer.from(cipher, 'base64')),
        }
      : undefined,
  });
  core.on('ui', (ev: UiEvent) => win?.webContents.send('ui', ev));

  const h = (channel: string, fn: (...args: any[]) => unknown) => ipcMain.handle(channel, (_e, ...args) => fn(...args));
  h('snapshot', () => core.snapshot());
  h('input', (sid: string, buffer: string, text: string) => core.input(String(sid), String(buffer), String(text)));
  h('setActive', (sid: string, buffer: string) => core.setActive(String(sid), String(buffer)));
  h('typing', (sid: string, buffer: string, state: 'active' | 'paused' | 'done') => core.typing(sid, buffer, state));
  h('closeBuffer', (sid: string, buffer: string) => core.closeBuffer(sid, buffer));
  h('chan:info', (sid: string, channel: string) => core.channelInfo(String(sid), String(channel)));
  h('chan:list', (sid: string, channel: string, mode: string) => core.requestModeList(String(sid), String(channel), String(mode)));
  h('nick:info', (sid: string, channel: string, nick: string) => core.nickInfo(String(sid), String(channel ?? ''), String(nick)));
  h('chan:apply', (sid: string, channel: string, change: { topic?: string; modes?: string; args?: string[] }) =>
    core.applyChannel(String(sid), String(channel), change && typeof change === 'object' ? change : {}));
  h('connect', (cfg: NetworkConfig, save: boolean) => {
    if (save) core.saveNetwork(cfg);
    return core.connect(cfg);
  });
  h('network:remove', (name: string) => core.removeNetwork(name));
  // Certificados de cliente. Las claves no salen de este proceso: la ventana solo recibe sus datos (huella, nombre…).
  let pendingImport: { token: string; files: string[] } | null = null;
  const importCert = (files: string[], passphrase?: string): CertImportResult => {
    try {
      return { cert: core.importCertFiles(files, passphrase) };
    } catch (err) {
      const code = err instanceof CertError ? err.code : '';
      if (code === 'protegida' || code === 'contrasena') {
        // La clave va protegida: la ventana pide la contraseña y repite con esta referencia a los archivos elegidos.
        pendingImport = { token: randomUUID(), files };
        return { needsPassphrase: true, wrong: code === 'contrasena', token: pendingImport.token };
      }
      return { error: err instanceof Error ? err.message : String(err) };
    }
  };
  h('cert:create', (name: string) => core.createCert(String(name ?? '')));
  h('cert:import', async (): Promise<CertImportResult> => {
    if (!win) return { canceled: true };
    const r = await dialog.showOpenDialog(win, {
      title: 'Importar un certificado (el archivo PEM con su clave, o los dos archivos si van separados)',
      properties: ['openFile', 'multiSelections'],
      filters: [{ name: 'Certificados y claves (PEM)', extensions: ['pem', 'crt', 'cer', 'key', 'txt'] }, { name: 'Todos los archivos', extensions: ['*'] }],
    });
    return r.canceled || !r.filePaths.length ? { canceled: true } : importCert(r.filePaths);
  });
  h('cert:import:pass', (token: string, passphrase: string): CertImportResult => {
    const p = pendingImport;
    pendingImport = null;
    if (!p || p.token !== token) return { error: 'Vuelve a elegir el archivo del certificado.' };
    return importCert(p.files, String(passphrase ?? ''));
  });
  h('cert:export', async (fp: string, passphrase?: string): Promise<CertExportResult> => {
    const info = core.listCerts().find((c) => c.fp === fp);
    if (!win || !info) return { canceled: true };
    const r = await dialog.showSaveDialog(win, {
      title: 'Exportar el certificado con su clave',
      defaultPath: `onda-${info.name.replace(/[^\p{L}\p{N}_.-]+/gu, '-').replace(/^-+|-+$/g, '') || 'certificado'}.pem`,
      filters: [{ name: 'Certificado y clave (PEM)', extensions: ['pem'] }],
    });
    if (r.canceled || !r.filePath) return { canceled: true };
    try {
      const text = core.exportCert(fp, passphrase ? String(passphrase) : undefined);
      // Lleva la clave privada: solo lo puede leer quien lo exporta.
      fs.rmSync(r.filePath, { force: true });
      fs.writeFileSync(r.filePath, text, { mode: 0o600 });
      return { path: r.filePath };
    } catch (err) {
      return { error: err instanceof Error ? err.message : String(err) };
    }
  });
  h('cert:remove', (fp: string) => core.removeCert(String(fp)));
  h('notify:add', (nick: string, note?: string) => core.addNotify(String(nick), String(note ?? '')));
  h('notify:remove', (nick: string) => core.removeNotify(String(nick)));
  h('notify:note', (nick: string, note: string) => core.setNotifyNote(String(nick), String(note ?? '')));
  h('settings:update', (patch: Partial<Settings>) => core.updateSettings(patch));
  h('scripts:list', () => core.listScripts());
  h('scripts:save', (name: string, source: string) => core.saveScript(String(name), String(source)));
  h('scripts:delete', (name: string) => core.deleteScript(String(name)));
  h('menu:get', (sid: string, buffer: string, nick?: string) => core.scriptMenu(String(sid), String(buffer), nick ? String(nick) : undefined));
  h('menu:run', (id: string, sid: string, buffer: string, nick?: string) =>
    core.runScriptMenu(String(id), String(sid), String(buffer), nick ? String(nick) : undefined));
  h('dialog:event', (name: string, event: string, id: number, value?: { text?: string; checked?: boolean; sel?: number }) =>
    core.dialogEvent(name, event, id, value));
  h('logs:search', (q: string) => core.searchLogs(String(q)));
  h('dcc:accept', (id: string) => core.dccAccept(id));
  h('dcc:reject', (id: string) => core.dccReject(id));
  h('dcc:chat', (sid: string, nick: string) => core.dccChat(sid, nick));
  h('dcc:send', async (sid: string, nick: string, passive?: boolean) => {
    if (!win) return;
    const r = await dialog.showOpenDialog(win, { title: `Enviar archivo a ${nick}`, properties: ['openFile'] });
    if (!r.canceled && r.filePaths[0]) await core.dccSend(sid, nick, r.filePaths[0], passive === true);
  });
  // Menú contextual: las acciones de edición las ejecuta la propia ventana sobre lo seleccionado.
  h('edit', (action: string) => {
    const wc = win?.webContents;
    if (!wc) return;
    if (action === 'copy') wc.copy();
    else if (action === 'cut') wc.cut();
    else if (action === 'paste') wc.paste();
    else if (action === 'selectAll') wc.selectAll();
  });
  // Zoom de la ventana (Ctrl++, Ctrl+-, Ctrl+0): sin menú nativo no hay aceleradores de Chromium.
  h('zoom', (factor?: number) => {
    const wc = win?.webContents;
    if (!wc) return 1;
    if (typeof factor === 'number' && Number.isFinite(factor)) wc.setZoomFactor(Math.min(3, Math.max(0.5, factor)));
    return wc.getZoomFactor();
  });
  h('clipboard:write', (text: string) => clipboard.writeText(String(text).slice(0, 2_000_000)));
  h('dcc:reveal', (id: string) => {
    const d = core.snapshot().dccs.find((x) => x.id === id);
    if (d?.path) shell.showItemInFolder(d.path);
  });

  createWindow();
  for (const n of core.networks) if (n.autoconnect) core.connect(n);
  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow();
  });
});

app.on('window-all-closed', () => {
  core?.shutdown();
  app.quit();
});
