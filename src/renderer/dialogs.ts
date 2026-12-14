/** Diálogos de la aplicación: conexión, ajustes (con su portada), scripts, transferencias, teclas de función, canales y registros. */
import { COMMAND_HELP } from '../core/help';
import { stripFormatting } from '../core/irc/formatting';
import type { CertExportResult, CertImportResult, CertInfo, ChannelListEntry, DccInfo, NetworkConfig, ScriptInfo, Settings } from '../core/types';
import { $, el } from './dom';
import { fmtSize } from './format';
import { FKEY_BLOCKED, FKEY_MODS, FKEY_NUMBERS, FKEY_WARN, OPERATOR_TEMPLATE, cleanFkeys, fkeyLabel, fkeyWarnings } from './fkeys';
import { ChanSort, ChanSortKey, certLabel, certMeta, nextSort, normalizeChannels, pushRecent, visibleChannels } from './logic';
import { MenuOptions, showMenu } from './menu';
import { LOCAL, STATUS, dccs, getBuffer, send, sessions, st } from './state';

export function dialog(id: string): HTMLDialogElement {
  return $<HTMLDialogElement>(id);
}
// Cancelar/Cerrar no es nunca el botón por defecto (son type=button): Enter acepta y Esc o Cancelar cierran sin hacer nada.
document.querySelectorAll<HTMLButtonElement>('dialog .close').forEach((b) =>
  b.addEventListener('click', (e) => {
    e.preventDefault();
    b.closest('dialog')!.close('cancel');
  }),
);

/**
 * El foco no se pierde dentro de un diálogo: un clic en una zona que no se puede enfocar (título, texto, fondo)
 * o el segundo clic de un doble clic que abrió el diálogo no se lo quitan al campo, así que Intro sigue aceptando.
 * Si aun así el foco cae en el propio <dialog>, vuelve al último control que lo tuvo (o al primero).
 */
const CONTROLS = 'input, textarea, select, button, a[href], label, summary, [tabindex], [contenteditable]';
const lastInDialog = new WeakMap<HTMLDialogElement, HTMLElement>();
function firstControl(d: HTMLDialogElement): HTMLElement | null {
  return [...d.querySelectorAll<HTMLElement>('input, textarea, select, button, [tabindex]:not([tabindex="-1"])')]
    .find((x) => !(x as HTMLInputElement).disabled && x.getClientRects().length > 0) ?? null;
}
document.querySelectorAll('dialog').forEach((d) => {
  d.addEventListener('focusin', (e) => {
    const t = e.target as HTMLElement;
    if (t !== d) lastInDialog.set(d, t);
  });
  d.addEventListener('mousedown', (e) => {
    const t = e.target as HTMLElement;
    if (t !== d && t.closest(CONTROLS)) return;
    // La barra de desplazamiento de una lista sigue funcionando.
    if (t !== d && t.scrollHeight > t.clientHeight && e.offsetX >= t.clientWidth) return;
    e.preventDefault();
  });
});
document.addEventListener('focusin', (e) => {
  const d = e.target;
  if (!(d instanceof HTMLDialogElement) || !d.open) return;
  const last = lastInDialog.get(d);
  const to = last && last.isConnected && d.contains(last) && !(last as HTMLInputElement).disabled && last.getClientRects().length ? last : firstControl(d);
  to?.focus();
});

/** Momento en que se cerró el último diálogo: evita que el final de un doble clic caiga en lo que hay debajo. */
let lastDialogClose = -Infinity;
document.querySelectorAll('dialog').forEach((d) => d.addEventListener('close', () => (lastDialogClose = performance.now())));
export const msSinceDialogClose = () => performance.now() - lastDialogClose;

// Conectar
function fillConnect(n: Partial<NetworkConfig>): void {
  const f = $<HTMLFormElement>('connect-form');
  const set = (name: string, v: string | boolean) => {
    const i = f.elements.namedItem(name) as HTMLInputElement;
    if (i.type === 'checkbox') i.checked = !!v;
    else i.value = String(v ?? '');
  };
  set('name', n.name ?? '');
  set('host', n.host ?? '');
  set('port', String(n.port ?? 6697));
  set('tls', n.tls ?? true);
  set('nick', n.nick || st.settings.nick);
  set('autojoin', (n.autojoin ?? []).join(', '));
  set('saslAccount', n.saslAccount ?? '');
  set('saslPassword', n.saslPassword ?? '');
  set('password', n.password ?? '');
  set('allowInvalidCert', n.allowInvalidCert ?? false);
  set('autoconnect', n.autoconnect ?? false);
  (f.elements.namedItem('perform') as HTMLTextAreaElement).value = (n.perform ?? []).join('\n');
  set('saslExternal', n.saslExternal ?? false);
  set('operName', n.operName ?? '');
  set('operPassword', n.operPassword ?? '');
  set('operAuto', n.operAuto ?? true);
  certNote = null;
  netCert = n.cert ?? '';
  renderCerts(netCert);
  // La sección solo se abre sola en las redes que la usan: en las demás no estorba.
  $<HTMLDetailsElement>('connect-oper').open = !!(n.cert || n.operName);
}

// Certificado de la red (dentro de Conectar). Las claves viven en el proceso principal: aquí solo hay huellas y nombres.
const certSelect = () => $<HTMLSelectElement>('connect-cert');
const certPicked = (): CertInfo | undefined => st.certs.find((c) => c.fp === certSelect().value);
const connectField = (name: string) => $<HTMLFormElement>('connect-form').elements.namedItem(name) as HTMLInputElement;

/** Rellena la lista de certificados guardados y deja elegido `selected` (o «Ninguno»). */
function renderCerts(selected: string): void {
  const sel = certSelect();
  sel.replaceChildren(new Option('Ninguno', ''), ...st.certs.map((c) => new Option(certLabel(c), c.fp)));
  sel.value = st.certs.some((c) => c.fp === selected) ? selected : '';
  renderCertInfo();
}

/** Aviso sobre el certificado elegido (recién creado, importado, guardado en un archivo…): dura mientras siga elegido. */
let certNote: { fp: string; text: string } | null = null;
/** El certificado que tenía la red al abrir el diálogo: al borrar otro desde aquí, se vuelve a él. */
let netCert = '';

function noteCert(fp: string, text: string): void {
  certNote = { fp, text };
  renderCertInfo();
}

/** Lo que se ve del certificado elegido: su huella, sus datos y qué se puede hacer con él. */
function renderCertInfo(): void {
  const c = certPicked();
  if (certNote?.fp !== c?.fp) certNote = null;
  $('cert-info').hidden = !c;
  const ext = connectField('saslExternal');
  const tls = connectField('tls').checked;
  ext.disabled = !c || !!c.locked || !tls;
  if (ext.disabled) ext.checked = false;
  if (!c) return;
  $('cert-fp').textContent = c.fp;
  $<HTMLButtonElement>('cert-export').disabled = !!c.locked;
  $('cert-meta').textContent = c.locked
    ? 'Su clave se guardó cifrada en otro equipo o sesión y aquí no se puede abrir: no se puede usar. Impórtalo de nuevo o elimínalo.'
    : !tls ? 'Solo se presenta en conexiones cifradas: activa «Conexión cifrada (TLS)».' : certMeta(c);
  $('cert-note').textContent = certNote?.text ?? '';
  $('cert-note').hidden = !certNote;
}

/** Llamado cuando cambia la lista de certificados guardados (otra ventana de diálogo abierta, borrado…). */
export function certsChanged(): void {
  if (dialog('dlg-connect').open) renderCerts(certSelect().value);
}

certSelect().addEventListener('change', () => renderCertInfo());
connectField('tls').addEventListener('change', () => renderCertInfo());

$('cert-create').addEventListener('click', async () => {
  const name = connectField('name').value.trim() || connectField('host').value.trim() || 'Certificado';
  const c = await window.onda.invoke<CertInfo>('cert:create', name);
  st.certs = [...st.certs.filter((x) => x.fp !== c.fp), c];
  renderCerts(c.fp);
  noteCert(c.fp, 'Certificado creado. Copia la huella y dásela a quien administra la red; después pulsa Conectar para guardarlo en esta red.');
  $('cert-copy').focus();
});

$('cert-import').addEventListener('click', async () => {
  let r = await window.onda.invoke<CertImportResult>('cert:import');
  // La clave puede venir protegida con contraseña: se pide (las veces que haga falta) y se repite.
  while ('needsPassphrase' in r) {
    const v = await askFields('Contraseña del certificado', [{ label: 'Contraseña', password: true, required: true, raw: true }], {
      ok: 'Importar', hint: r.wrong ? 'Esa contraseña no abre la clave. Prueba otra vez.' : 'La clave de este certificado está protegida con contraseña.',
    });
    if (!v) return;
    r = await window.onda.invoke<CertImportResult>('cert:import:pass', r.token, v[0]);
  }
  if ('canceled' in r) return;
  if ('error' in r) {
    await confirmAsk('No se ha podido importar', r.error, 'Entendido');
    return;
  }
  st.certs = [...st.certs.filter((x) => x.fp !== r.cert.fp), r.cert];
  renderCerts(r.cert.fp);
  noteCert(r.cert.fp, 'Certificado importado. Pulsa Conectar para guardarlo en esta red.');
});

/** Copia un texto y lo confirma un momento en el propio botón. */
async function copyFrom(button: HTMLElement, text: string): Promise<void> {
  await window.onda.invoke('clipboard:write', text);
  const label = button.textContent;
  button.textContent = 'Copiada';
  window.setTimeout(() => (button.textContent = label), 1500);
}
$('cert-copy').addEventListener('click', (e) => {
  const c = certPicked();
  if (c) void copyFrom(e.currentTarget as HTMLElement, c.fp);
});
$('cert-spki').addEventListener('click', (e) => {
  const c = certPicked();
  if (c) void copyFrom(e.currentTarget as HTMLElement, c.spki);
});

$('cert-export').addEventListener('click', async () => {
  const c = certPicked();
  if (!c) return;
  // El archivo lleva la clave privada: quien lo tenga puede hacerse pasar por ti, así que se ofrece protegerlo.
  let pass = '';
  for (;;) {
    const v = await askFields('Exportar el certificado', [
      { label: 'Contraseña para proteger el archivo', password: true, raw: true },
      { label: 'Repite la contraseña', password: true, raw: true },
    ], { ok: 'Elegir dónde guardarlo…', hint: 'El archivo lleva tu clave privada. Con contraseña, quien lo encuentre no podrá usarlo; déjala en blanco solo si lo vas a guardar en un sitio seguro.' });
    if (!v) return;
    if (v[0] === v[1]) {
      pass = v[0];
      break;
    }
    if (!(await confirmAsk('Las contraseñas no coinciden', 'Escríbelas otra vez.', 'Repetir'))) return;
  }
  const r = await window.onda.invoke<CertExportResult>('cert:export', c.fp, pass);
  if ('error' in r) await confirmAsk('No se ha podido exportar', r.error, 'Entendido');
  else if ('path' in r) noteCert(c.fp, `Guardado en ${r.path}${pass ? '' : ' (sin contraseña: guárdalo en un sitio seguro)'}.`);
});

$('cert-remove').addEventListener('click', async () => {
  const c = certPicked();
  if (!c) return;
  const used = st.networks.filter((n) => n.cert === c.fp).map((n) => n.name);
  const where = used.length ? ` Lo ${used.length === 1 ? 'usa la red' : 'usan las redes'} ${used.join(', ')}, que se ${used.length === 1 ? 'quedará' : 'quedarán'} sin certificado.` : '';
  if (!(await confirmAsk('Eliminar el certificado', `Se borrará «${c.name}» con su clave y no se podrá recuperar: donde tengan dada de alta su huella dejarán de reconocerte.${where}`, 'Eliminar'))) return;
  await window.onda.invoke('cert:remove', c.fp);
  st.certs = st.certs.filter((x) => x.fp !== c.fp);
  st.networks = st.networks.map((n) => (n.cert === c.fp ? { ...n, cert: undefined, saslExternal: undefined } : n));
  // Borrar otro certificado no debe dejar sin el suyo a la red que se está editando.
  renderCerts(netCert === c.fp ? '' : netCert);
});

function renderSaved(): void {
  const box = $('saved-networks');
  box.replaceChildren();
  for (const n of st.networks) {
    const chip = el('span', 'chip');
    const pick = el('button', '', n.name);
    pick.type = 'button';
    pick.title = `${n.host}:${n.port}`;
    pick.addEventListener('click', () => fillConnect(n));
    const x = el('button', 'x', '×');
    x.type = 'button';
    x.setAttribute('aria-label', `Olvidar ${n.name}`);
    x.addEventListener('click', async () => {
      await window.onda.invoke('network:remove', n.name);
      st.networks = st.networks.filter((k) => k.name !== n.name);
      renderSaved();
    });
    chip.append(pick, x);
    box.append(chip);
  }
}

/** Abre el formulario de conexión con los datos de una red, para conectar, añadirla o editarla. */
export function editNetwork(n: Partial<NetworkConfig>): void {
  fillConnect(n);
  renderSaved();
  dialog('dlg-connect').showModal();
}
($<HTMLFormElement>('connect-form').elements.namedItem('tls') as HTMLInputElement).addEventListener('change', (e) => {
  const port = $<HTMLFormElement>('connect-form').elements.namedItem('port') as HTMLInputElement;
  const on = (e.target as HTMLInputElement).checked;
  if (on && port.value === '6667') port.value = '6697';
  if (!on && port.value === '6697') port.value = '6667';
});
$('connect-form').addEventListener('submit', async () => {
  const f = new FormData($<HTMLFormElement>('connect-form'));
  const str = (k: string) => String(f.get(k) ?? '').trim();
  const cfg: NetworkConfig = {
    name: str('name') || str('host'),
    host: str('host'),
    port: Number(str('port')) || 6697,
    tls: f.has('tls'),
    nick: str('nick'),
    autojoin: str('autojoin').split(/[\s,]+/).filter(Boolean).map((c) => (/^[#&]/.test(c) ? c : '#' + c)),
    saslAccount: str('saslAccount') || undefined,
    saslPassword: String(f.get('saslPassword') ?? '') || undefined,
    password: String(f.get('password') ?? '') || undefined,
    allowInvalidCert: f.has('allowInvalidCert'),
    autoconnect: f.has('autoconnect'),
    perform: String(f.get('perform') ?? '').split('\n').map((l) => l.trim()).filter(Boolean),
    cert: str('cert') || undefined,
    saslExternal: (!!str('cert') && f.has('saslExternal')) || undefined,
    operName: str('operName') || undefined,
    operPassword: (str('operName') && String(f.get('operPassword') ?? '')) || undefined,
    // Solo se apunta cuando se desmarca: lo normal en una red con datos de operador es pedirlo al entrar.
    operAuto: str('operName') && !f.has('operAuto') ? false : undefined,
  };
  if (f.has('save')) st.networks = [...st.networks.filter((n) => n.name !== cfg.name), cfg];
  await window.onda.invoke('connect', cfg, f.has('save'));
});

// Ajustes
/** Ajustes: arriba, la portada con lo que tiene diálogo propio (ausencia, teclas, ignorados…); debajo, los ajustes generales. */
export function openSettings(): void {
  const f = $<HTMLFormElement>('settings-form');
  for (const [k, v] of Object.entries(st.settings)) {
    const i = f.elements.namedItem(k) as HTMLInputElement | null;
    if (!i) continue;
    if (i.type === 'checkbox') i.checked = !!v;
    else i.value = String(v);
  }
  dialog('dlg-settings').showModal();
}
$('btn-settings').addEventListener('click', () => openSettings());
$('settings-form').addEventListener('submit', async () => {
  const f = new FormData($<HTMLFormElement>('settings-form'));
  const wantsNotif = f.has('notifications');
  if (wantsNotif && typeof Notification !== 'undefined' && Notification.permission === 'default') await Notification.requestPermission();
  await window.onda.invoke('settings:update', {
    nick: String(f.get('nick')).trim() || st.settings.nick,
    realname: String(f.get('realname')),
    quitMessage: String(f.get('quitMessage')),
    kickReason: String(f.get('kickReason') ?? '').trim(),
    theme: String(f.get('theme')) as Settings['theme'],
    layout: String(f.get('layout')) === 'modern' ? 'modern' : 'classic',
    fontSize: Math.min(24, Math.max(10, Number(f.get('fontSize')) || 14)),
    showTimestamps: f.has('showTimestamps'),
    joinParts: (['all', 'talkers', 'none'] as const).find((m) => m === f.get('joinParts')) ?? 'all',
    logging: f.has('logging'),
    notifications: wantsNotif,
    sendTyping: f.has('sendTyping'),
    floodProtect: f.has('floodProtect'),
    nickSuffix: String(f.get('nickSuffix') ?? '').trim().slice(0, 4) || ':',
  } satisfies Partial<Settings>);
});

// Scripts
let scripts: ScriptInfo[] = [];
let currentScript = '';
const EXAMPLE = `; Ejemplo: responde a "!hola" en cualquier canal
on *:TEXT:!hola*:#:{
  msg $chan ¡Hola, $nick $+ !
}

; Alias: escribe /saluda nick
alias saluda {
  me saluda a $1
}
`;

function showScript(s: { name: string; source: string; warnings: string[] } | null): void {
  currentScript = s?.name ?? '';
  $<HTMLInputElement>('script-name').value = s?.name ?? 'nuevo.mrc';
  $<HTMLTextAreaElement>('script-source').value = s?.source ?? EXAMPLE;
  scriptStatus(s?.warnings ?? []);
  $('script-list').querySelectorAll('button').forEach((b) => b.classList.toggle('active', b.textContent === currentScript));
}

function scriptStatus(warnings: string[], ok = ''): void {
  const st = $('script-status');
  st.className = warnings.length ? 'warn' : '';
  st.textContent = warnings.length ? 'Avisos:\n' + warnings.map((w) => '· ' + w).join('\n') : ok;
}

export async function loadScripts(reset = true): Promise<void> {
  scripts = await window.onda.invoke<ScriptInfo[]>('scripts:list');
  const list = $('script-list');
  list.replaceChildren();
  for (const s of scripts) {
    const b = el('button', s.name === currentScript ? 'active' : '', s.name);
    b.type = 'button';
    b.addEventListener('click', () => showScript(s));
    list.append(b);
  }
  if (reset) showScript(scripts.find((s) => s.name === currentScript) ?? scripts[0] ?? null);
}

export async function openScripts(): Promise<void> {
  await loadScripts();
  dialog('dlg-scripts').showModal();
}
$('script-new').addEventListener('click', () => showScript(null));
$('script-save').addEventListener('click', async () => {
  const name = $<HTMLInputElement>('script-name').value.trim();
  if (!name) return;
  const saved = await window.onda.invoke<ScriptInfo>('scripts:save', name, $<HTMLTextAreaElement>('script-source').value);
  currentScript = saved.name;
  await loadScripts(false);
  $<HTMLInputElement>('script-name').value = saved.name;
  scriptStatus(saved.warnings, `Guardado y cargado: ${saved.name}`);
});
$('script-delete').addEventListener('click', async () => {
  if (!currentScript) return;
  await window.onda.invoke('scripts:delete', currentScript);
  currentScript = '';
  await loadScripts();
});
$<HTMLTextAreaElement>('script-source').addEventListener('keydown', (e) => {
  if (e.key === 'Tab') {
    e.preventDefault();
    const t = e.target as HTMLTextAreaElement;
    t.setRangeText('  ', t.selectionStart, t.selectionEnd, 'end');
  }
});

export function renderDcc(): void {
  const list = $('dcc-list');
  list.replaceChildren();
  // Botón de la barra: solo si hay transferencias, con el número de las que siguen en marcha o esperan respuesta.
  const live = [...dccs.values()].filter((d) => d.status === 'offered' || d.status === 'waiting' || d.status === 'active').length;
  const badge = $('dcc-badge');
  badge.hidden = live === 0;
  badge.textContent = String(live);
  const btn = $('btn-dcc');
  btn.hidden = dccs.size === 0;
  const label = live ? `Transferencias de archivos (${live} en curso)` : 'Transferencias de archivos';
  btn.setAttribute('aria-label', label);
  btn.dataset.tip = label;
  if (!dccs.size) list.append(el('div', 'empty', 'No hay transferencias. Para enviar un archivo, haz clic en un nick y elige «Enviar archivo…».'));
  const status: Record<DccInfo['status'], string> = {
    offered: 'pendiente de aceptar', waiting: 'esperando al destinatario', active: 'en curso', done: 'completado', failed: 'fallido', rejected: 'cancelado',
  };
  for (const d of [...dccs.values()].reverse()) {
    const row = el('div', 'dcc');
    const what = el('div', 'what');
    const dir = d.direction === 'in' ? `de ${d.nick}` : `para ${d.nick}`;
    what.append(el('div', '', d.type === 'SEND' ? `${d.filename} (${fmtSize(d.size)}) ${dir}` : `Chat directo ${d.direction === 'in' ? 'solicitado por' : 'con'} ${d.nick}`));
    what.append(el('div', 'sub', status[d.status] + (d.error ? `: ${d.error}` : '')));
    if (d.type === 'SEND' && d.status === 'active' && d.size) {
      const p = el('progress');
      p.max = d.size;
      p.value = d.transferred;
      what.append(p);
    }
    row.append(what);
    const btn = (label: string, cls: string, fn: () => unknown) => {
      const b = el('button', cls, label);
      b.type = 'button';
      b.addEventListener('click', () => void fn());
      row.append(b);
    };
    if (d.status === 'offered') {
      btn('Aceptar', 'primary', () => window.onda.invoke('dcc:accept', d.id));
      btn('Rechazar', '', () => window.onda.invoke('dcc:reject', d.id));
    } else if (d.status === 'active' || d.status === 'waiting') btn('Cancelar', '', () => window.onda.invoke('dcc:reject', d.id));
    else if (d.status === 'done' && d.path) btn('Mostrar en carpeta', '', () => window.onda.invoke('dcc:reveal', d.id));
    list.append(row);
  }
}

// ------------------------------------- portada de Ajustes (antes «Panel de control»)
// Lo configurable que tiene su propio diálogo: se abre encima de Ajustes y, al cerrarlo, se vuelve aquí sin perder nada.
const MORE_SETTINGS: [string, string, () => void][] = [
  ['Servidores y redes', '<path d="M9 7V3M15 7V3M7 7h10v5a5 5 0 0 1-10 0zM12 17v4"/>', () => $('btn-connect').click()],
  ['Sistema de ausencia', '<circle cx="12" cy="12" r="8"/><path d="M12 7.5V12l3 2"/>', () => openAway()],
  ['Teclas de función', '<rect x="3" y="6" width="18" height="12" rx="2"/><path d="M7 10h.01M11 10h.01M15 10h.01M7 14h10"/>', () => openFkeys()],
  ['Lista de avisos', '<path d="M6 16V11a6 6 0 0 1 12 0v5l2 2H4zM10 20a2 2 0 0 0 4 0"/>', () => openNotify()],
  ['Ignorados', '<circle cx="12" cy="12" r="8"/><path d="M6.5 6.5l11 11"/>', () => openIgnore()],
  ['Scripts', '<path d="M8 6l-5 6 5 6M16 6l5 6-5 6M13 4l-2 16"/>', () => void openScripts()],
  ['Transferencias de archivos', '<path d="M7 4v14M3 14l4 4 4-4M17 20V6M13 10l4-4 4 4"/>', () => openDcc()],
  ['Registros', '<path d="M5 4h11a3 3 0 0 1 3 3v13H8a3 3 0 0 1-3-3zM5 17a3 3 0 0 1 3-3h11"/>', () => openLogs()],
];
function svgIcon(paths: string): SVGSVGElement {
  // Los trazos son constantes definidas arriba, nunca texto del usuario.
  const doc = new DOMParser().parseFromString(`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" aria-hidden="true">${paths}</svg>`, 'image/svg+xml');
  return document.importNode(doc.documentElement, true) as unknown as SVGSVGElement;
}
{
  const grid = $('settings-more');
  for (const [label, icon, open] of MORE_SETTINGS) {
    const b = el('button');
    b.type = 'button';
    b.append(svgIcon(icon), el('span', '', label + '…'));
    b.addEventListener('click', () => open());
    grid.append(b);
  }
}

/** Ajustes del sistema de ausencia (mensaje, aviso automático, sufijo del nick). */
export function openAway(): void {
  const f = $<HTMLFormElement>('away-form');
  (f.elements.namedItem('awayMessage') as HTMLInputElement).value = st.settings.awayMessage;
  (f.elements.namedItem('awayAutoReply') as HTMLInputElement).checked = st.settings.awayAutoReply;
  (f.elements.namedItem('awayNickSuffix') as HTMLInputElement).value = st.settings.awayNickSuffix;
  dialog('dlg-away').showModal();
}
$('away-form').addEventListener('submit', () => {
  const f = new FormData($<HTMLFormElement>('away-form'));
  void window.onda.invoke('settings:update', {
    awayMessage: String(f.get('awayMessage') ?? '').trim() || 'Ausente',
    awayAutoReply: f.has('awayAutoReply'),
    awayNickSuffix: String(f.get('awayNickSuffix') ?? '').replace(/\s/g, '').slice(0, 12),
  } satisfies Partial<Settings>);
});

/** Rejilla de teclas de función: F, Mayús+F y Ctrl+F; las reservadas salen como texto y F1/F6 avisan al rellenarlas. */
export function openFkeys(): void {
  const table = $('fkeys-grid');
  table.replaceChildren();
  const head = el('tr');
  for (const t of ['Tecla', 'Sola', 'Con Mayús', 'Con Ctrl']) {
    const th = el('th', '', t);
    th.scope = 'col';
    head.append(th);
  }
  table.append(head);
  for (const n of FKEY_NUMBERS) {
    const tr = el('tr');
    const th = el('th', '', `F${n}`);
    th.scope = 'row';
    tr.append(th);
    for (const m of FKEY_MODS) {
      const id = `${m.id}F${n}`;
      const td = el('td');
      if (FKEY_BLOCKED[id]) {
        td.append(el('span', 'fkey-blocked', FKEY_BLOCKED[id]));
        td.setAttribute('aria-label', `${fkeyLabel(id)}: ${FKEY_BLOCKED[id]}`);
      } else {
        const box = el('input');
        box.name = id;
        box.autocomplete = 'off';
        box.spellcheck = false;
        box.setAttribute('aria-label', fkeyLabel(id));
        box.value = st.settings.fkeys?.[id] ?? '';
        if (FKEY_WARN[id]) box.classList.add('fkey-warn');
        td.append(box);
      }
      tr.append(td);
    }
    table.append(tr);
  }
  fkeysWarn();
  dialog('dlg-fkeys').showModal();
}
function fkeysValues(): Record<string, string> {
  const out: Record<string, string> = {};
  for (const i of $('fkeys-grid').querySelectorAll<HTMLInputElement>('input')) out[i.name] = i.value;
  return out;
}
function fkeysWarn(text?: string): void {
  const warn = fkeyWarnings(fkeysValues());
  $('fkeys-warn').textContent = [text, ...warn].filter(Boolean).join(' ');
}
$('fkeys-grid').addEventListener('input', () => fkeysWarn());
$('fkeys-template').addEventListener('click', () => {
  for (const [id, cmd] of Object.entries(OPERATOR_TEMPLATE)) {
    const box = $('fkeys-grid').querySelector<HTMLInputElement>(`input[name="${id}"]`);
    if (box) box.value = cmd;
  }
  const names = Object.keys(OPERATOR_TEMPLATE).map(fkeyLabel);
  fkeysWarn(`Plantilla puesta en ${names.slice(0, -1).join(', ')} y ${names[names.length - 1]}. Selecciona nicks en la lista y pulsa la tecla. Pulsa Guardar para quedártela.`);
});
$('fkeys-form').addEventListener('submit', () => {
  void window.onda.invoke('settings:update', { fkeys: cleanFkeys(fkeysValues()) } satisfies Partial<Settings>);
});

function renderIgnore(): void {
  const list = $('ignore-list');
  list.replaceChildren();
  if (!st.settings.ignore.length) list.append(el('div', 'empty', 'No ignoras a nadie.'));
  for (const m of st.settings.ignore) {
    const row = el('div', 'ign');
    const rm = el('button', '', 'Quitar');
    rm.type = 'button';
    rm.addEventListener('click', async () => {
      await window.onda.invoke('settings:update', { ignore: st.settings.ignore.filter((x) => x !== m) } satisfies Partial<Settings>);
      renderIgnore();
    });
    row.append(el('span', '', m), rm);
    list.append(row);
  }
}
export function openIgnore(): void {
  renderIgnore();
  dialog('dlg-ignore').showModal();
}
$('ignore-form').addEventListener('submit', async (e) => {
  e.preventDefault();
  const box = $<HTMLInputElement>('ignore-input');
  const mask = box.value.trim().split(/\s+/)[0];
  if (!mask) return;
  if (!st.settings.ignore.includes(mask)) await window.onda.invoke('settings:update', { ignore: [...st.settings.ignore, mask] } satisfies Partial<Settings>);
  box.value = '';
  renderIgnore();
});

// Lista de canales de la red
export const chanLists = new Map<string, ChannelListEntry[]>();
export let listSid = '';

/** Canales recibidos hasta ahora por conexión, mientras llega la lista. */
const listProgress = new Map<string, number>();
const listErrors = new Map<string, string>();
/** Redes que no dan la lista a quien acaba de llegar: cuánto hay que llevar conectado y cuándo se pedirá sola. */
const listWaits = new Map<string, { need: number; at: number }>();

export function chanListProgress(sid: string, count: number): void {
  listProgress.set(sid, count);
  if (listSid === sid && !chanLists.has(sid)) renderChanList();
}

export function chanListError(sid: string, text: string): void {
  listErrors.set(sid, text);
  listProgress.delete(sid);
  listWaits.delete(sid);
  if (listSid === sid) renderChanList();
}

let listTick: ReturnType<typeof setInterval> | undefined;

export function chanListWait(sid: string, seconds: number, need: number): void {
  listWaits.set(sid, { need, at: Date.now() + seconds * 1000 });
  if (listSid === sid) renderChanList();
  // La cuenta atrás, segundo a segundo, mientras haya alguna espera a la vista.
  listTick ??= setInterval(() => {
    for (const [k, w] of listWaits) if (Date.now() > w.at + 30000) listWaits.delete(k);
    if (!listWaits.size) {
      clearInterval(listTick);
      listTick = undefined;
    } else if (listWaits.has(listSid) && !chanLists.has(listSid) && dialog('dlg-list').open) renderChanList();
  }, 1000);
}

/** Orden de la lista (por defecto, de más a menos usuarios) y canal seleccionado en ella. */
let chanSort: ChanSort = { key: 'users', dir: -1 };
let selectedChan = '';
const SORT_LABELS: Record<ChanSortKey, string> = { name: 'Canal', users: 'Usuarios', topic: 'Tema' };

/** ¿Estoy ya en ese canal de la conexión de la lista? */
const joinedHere = (name: string) => getBuffer(listSid, name)?.type === 'channel';

function joinFromList(name: string, close: boolean): void {
  void window.onda.invoke('input', listSid, STATUS, `/join ${name}`);
  if (close) dialog('dlg-list').close();
}

function chanRows(): HTMLElement[] {
  return [...$('list-results').querySelectorAll<HTMLElement>('.chan-row')];
}

function selectChanRow(row: HTMLElement | undefined, focus = true): void {
  if (!row) return;
  selectedChan = row.dataset.name ?? '';
  for (const r of chanRows()) {
    const on = r === row;
    r.setAttribute('aria-selected', String(on));
    r.tabIndex = on ? 0 : -1;
  }
  $('list-results').setAttribute('aria-activedescendant', row.id);
  $<HTMLButtonElement>('list-join').disabled = false;
  if (focus) row.focus();
  row.scrollIntoView({ block: 'nearest' });
}

function chanRowMenu(row: HTMLElement, x: number, y: number, opts: MenuOptions = {}): void {
  const name = row.dataset.name ?? '';
  selectChanRow(row, false);
  showMenu(x, y, [
    ['Entrar', () => joinFromList(name, true)],
    ['Entrar sin cerrar la lista', () => {
      joinFromList(name, false);
      row.focus();
    }],
    null,
    ['Copiar el nombre', () => window.onda.invoke('clipboard:write', name)],
  ], { opener: row, label: name, ...opts });
}

function renderSortHead(): void {
  for (const b of $('list-head').querySelectorAll<HTMLButtonElement>('button')) {
    const k = b.dataset.sort as ChanSortKey;
    const on = chanSort.key === k;
    b.classList.toggle('on', on);
    b.replaceChildren(SORT_LABELS[k]);
    if (on) b.append(el('span', 'sort-arrow', chanSort.dir === 1 ? '▲' : '▼'));
    b.querySelector('.sort-arrow')?.setAttribute('aria-hidden', 'true');
    b.setAttribute('aria-pressed', String(on));
    b.title = `Ordenar por ${SORT_LABELS[k].toLowerCase()}`;
  }
}

export function renderChanList(): void {
  const all = chanLists.get(listSid);
  const out = $('list-results');
  const hadFocus = out.contains(document.activeElement);
  const scroll = out.scrollTop;
  out.replaceChildren();
  out.removeAttribute('aria-activedescendant');
  $<HTMLButtonElement>('list-join').disabled = true;
  renderSortHead();
  const status = $('list-status');
  status.classList.remove('error');
  if (!all) {
    const err = listErrors.get(listSid);
    const n = listProgress.get(listSid);
    const wait = listWaits.get(listSid);
    if (err) {
      status.classList.add('error');
      status.textContent = `El servidor no ha dado la lista: ${err}. Espera un poco y pulsa «Actualizar».`;
    } else if (wait && !n && wait.at > Date.now()) {
      const left = Math.ceil((wait.at - Date.now()) / 1000);
      status.textContent = `Esta red no da la lista de canales hasta llevar ${wait.need} s conectado. Onda la pedirá sola dentro de ${left} s; no hace falta que hagas nada.`;
    } else status.textContent = n ? `Recibiendo la lista… ${n.toLocaleString('es')} canales hasta ahora` : 'Pidiendo la lista al servidor…';
    return;
  }
  listProgress.delete(listSid);
  listWaits.delete(listSid);
  const hits = visibleChannels(all, $<HTMLInputElement>('list-filter').value, chanSort, stripFormatting);
  const total = all.filter((c) => !/^&server$/i.test(c.name)).length;
  status.textContent = `${hits.length} de ${total} canales${hits.length > 500 ? ' (se muestran los 500 primeros)' : ''}. Doble clic o Intro para entrar.`;
  let selected: HTMLElement | undefined;
  hits.slice(0, 500).forEach((c, n) => {
    const joined = joinedHere(c.name);
    const topic = stripFormatting(c.topic);
    const row = el('div', 'chan-row' + (joined ? ' joined' : ''));
    row.id = `chan-opt-${n}`;
    row.dataset.name = c.name;
    row.setAttribute('role', 'option');
    row.setAttribute('aria-selected', 'false');
    row.tabIndex = -1;
    const mark = el('span', 'mark', joined ? '✓' : '');
    mark.setAttribute('aria-hidden', 'true');
    row.append(mark, el('span', 'n', c.name), el('span', 'u', String(c.users)), el('span', 't', topic));
    row.setAttribute('aria-label', `${c.name}, ${c.users} ${c.users === 1 ? 'usuario' : 'usuarios'}${joined ? ', ya estás dentro' : ''}${topic ? `. ${topic}` : ''}`);
    row.title = joined ? `Ya estás en ${c.name}${topic ? ` · ${topic}` : ''}` : topic;
    row.addEventListener('click', () => selectChanRow(row));
    row.addEventListener('dblclick', (e) => {
      e.preventDefault();
      joinFromList(c.name, true);
    });
    row.addEventListener('contextmenu', (e) => {
      e.preventDefault();
      e.stopPropagation();
      chanRowMenu(row, e.clientX, e.clientY);
    });
    if (selectedChan && c.name.toLowerCase() === selectedChan.toLowerCase()) selected = row;
    out.append(row);
  });
  const first = out.querySelector<HTMLElement>('.chan-row');
  if (first && !selected) first.tabIndex = 0;
  if (selected) selectChanRow(selected, hadFocus);
  else if (hadFocus) first?.focus();
  out.scrollTop = scroll;
}

// Teclado de la lista: flechas, Inicio/Fin y RePág/AvPág mueven la selección; Intro entra; Mayús+F10 o la tecla Menú abren su menú.
$('list-results').addEventListener('keydown', (e) => {
  const rows = chanRows();
  if (!rows.length) return;
  const cur = rows.findIndex((r) => r.getAttribute('aria-selected') === 'true');
  const go = (i: number) => {
    e.preventDefault();
    selectChanRow(rows[Math.max(0, Math.min(rows.length - 1, i))]);
  };
  if (e.key === 'ArrowDown') go(cur + 1);
  else if (e.key === 'ArrowUp') go(cur < 0 ? 0 : cur - 1);
  else if (e.key === 'Home') go(0);
  else if (e.key === 'End') go(rows.length - 1);
  else if (e.key === 'PageDown') go(cur + 10);
  else if (e.key === 'PageUp') go(cur - 10);
  else if (e.key === 'Enter' && cur >= 0) {
    e.preventDefault();
    joinFromList(rows[cur].dataset.name ?? '', true);
  } else if ((e.key === 'F10' && e.shiftKey) || e.key === 'ContextMenu') {
    const row = rows[cur] ?? (e.target as HTMLElement).closest<HTMLElement>('.chan-row');
    if (!row) return;
    e.preventDefault();
    const r = row.getBoundingClientRect();
    chanRowMenu(row, r.left + 24, r.bottom, { byKeyboard: true, anchor: r });
  }
});
$('list-head').addEventListener('click', (e) => {
  const b = (e.target as HTMLElement).closest<HTMLButtonElement>('button[data-sort]');
  if (!b) return;
  chanSort = nextSort(chanSort, b.dataset.sort as ChanSortKey);
  renderChanList();
});

/** Abre la lista de canales de una conexión, vacía y «pidiendo…» hasta que lleguen los datos. */
export function openChanList(sid: string, loading: boolean): void {
  if (listSid !== sid) selectedChan = '';
  listSid = sid;
  if (loading) {
    chanLists.delete(sid);
    listErrors.delete(sid);
    listProgress.delete(sid);
    listWaits.delete(sid);
  }
  const dlg = dialog('dlg-list');
  if (!dlg.open) dlg.showModal();
  renderChanList();
}

function requestChanList(): void {
  chanLists.delete(listSid);
  listErrors.delete(listSid);
  listProgress.delete(listSid);
  listWaits.delete(listSid);
  renderChanList();
  void window.onda.invoke('input', listSid, STATUS, '/list');
}

$('btn-list').addEventListener('click', () => {
  const s = sessions.get(st.active.sid);
  if (!s || s.info.sid === LOCAL || s.info.state !== 'connected') {
    send('/list'); // muestra el aviso de «No estás conectado» en la ventana activa
    return;
  }
  if (chanLists.has(s.info.sid)) openChanList(s.info.sid, false);
  else {
    listSid = s.info.sid;
    requestChanList();
  }
});
$('list-refresh').addEventListener('click', requestChanList);
$('list-filter').addEventListener('input', renderChanList);
// «Entrar» (y Enter en el filtro): entra en el canal seleccionado; sin selección, en el único que quede o va a la lista.
$('list-form').addEventListener('submit', (e) => {
  e.preventDefault();
  const rows = chanRows();
  const sel = rows.find((r) => r.getAttribute('aria-selected') === 'true') ?? (rows.length === 1 ? rows[0] : undefined);
  if (sel) joinFromList(sel.dataset.name ?? '', true);
  else selectChanRow(rows[0]);
});
$('list-filter').addEventListener('keydown', (e) => {
  if (e.key === 'ArrowDown') {
    e.preventDefault();
    const rows = chanRows();
    selectChanRow(rows.find((r) => r.getAttribute('aria-selected') === 'true') ?? rows[0]);
  } else if (e.key === 'Enter') {
    e.preventDefault();
    $<HTMLFormElement>('list-form').requestSubmit();
  }
});

// Transferencias y registros
export function openDcc(): void {
  renderDcc();
  dialog('dlg-dcc').showModal();
}
$('btn-dcc').addEventListener('click', openDcc);
export function openLogs(): void {
  dialog('dlg-logs').showModal();
  $('logs-query').focus();
}
$('logs-form').addEventListener('submit', async (e) => {
  e.preventDefault();
  const q = $<HTMLInputElement>('logs-query').value.trim();
  const out = $('logs-results');
  out.replaceChildren();
  if (!q) return;
  const hits = await window.onda.invoke<{ network: string; buffer: string; line: string }[]>('logs:search', q);
  if (!hits.length) out.append(el('div', 'empty', 'Sin resultados.'));
  for (const h of hits) {
    const row = el('div', 'hit');
    row.append(el('span', 'where', `${h.network} / ${h.buffer}`), document.createTextNode(h.line));
    out.append(row);
  }
});

// Pregunta de uno o varios datos (sustituye a prompt(), que no existe en la aplicación)
export interface AskField {
  label: string;
  value?: string;
  /** Sugerencias (se ofrecen al escribir, como un autocompletado). */
  options?: string[];
  placeholder?: string;
  /** Campo obligatorio: con él vacío, Enter no acepta. */
  required?: boolean;
  password?: boolean;
  /** El valor se devuelve tal cual, sin quitarle los espacios de alrededor (contraseñas de archivos). */
  raw?: boolean;
}

/**
 * Diálogo con uno o varios campos. Enter acepta y Esc o Cancelar cierran: devuelve los valores (sin espacios
 * alrededor) o null si se cancela. `ok` cambia el texto del botón de aceptar («Entrar», «Cambiar»…).
 */
export function askFields(title: string, fields: AskField[], opts: { ok?: string; hint?: string } = {}): Promise<string[] | null> {
  const dlg = dialog('dlg-ask');
  $('ask-title').textContent = title;
  $('ask-ok').textContent = opts.ok ?? 'Aceptar';
  const hint = $('ask-hint');
  hint.textContent = opts.hint ?? '';
  hint.hidden = !opts.hint;
  const box = $('ask-fields');
  box.replaceChildren();
  const inputs = fields.map((f, n) => {
    const label = el('label', '', f.label);
    const input = el('input');
    input.value = f.value ?? '';
    input.autocomplete = 'off';
    input.spellcheck = false;
    if (f.placeholder) input.placeholder = f.placeholder;
    if (f.required) input.required = true;
    if (f.password || /contraseña|password/i.test(f.label)) input.type = 'password';
    label.append(input);
    if (f.options?.length) {
      const list = el('datalist');
      list.id = `ask-options-${n}`;
      for (const o of f.options) {
        const opt = el('option');
        opt.value = o;
        list.append(opt);
      }
      input.setAttribute('list', list.id);
      label.append(list);
    }
    box.append(label);
    return input;
  });
  dlg.returnValue = '';
  dlg.showModal();
  inputs[0]?.focus();
  inputs[0]?.select();
  return new Promise((resolve) => {
    dlg.addEventListener('close', () => resolve(dlg.returnValue === 'ok' ? inputs.map((i, n) => (fields[n]!.raw ? i.value : i.value.trim())) : null), { once: true });
  });
}

/** Confirmación (Desconectar, Salir…): Enter o el botón confirman, Esc o Cancelar no hacen nada. */
export function confirmAsk(title: string, text: string, ok: string): Promise<boolean> {
  const p = askFields(title, [], { ok, hint: text });
  $('ask-ok').focus();
  return p.then((v) => v !== null);
}

// ------------------------------------------------------------- entrar en un canal
const RECENT_KEY = 'onda.recientes';

/** Los 10 últimos canales en los que has entrado (en este equipo). */
export function recentChannels(): string[] {
  try {
    const v = JSON.parse(localStorage.getItem(RECENT_KEY) ?? '[]');
    return Array.isArray(v) ? v.filter((x): x is string => typeof x === 'string') : [];
  } catch {
    return [];
  }
}

export function rememberChannel(name: string): void {
  try {
    localStorage.setItem(RECENT_KEY, JSON.stringify(pushRecent(recentChannels(), name)));
  } catch {
    // sin almacenamiento: no se recuerdan
  }
}

/**
 * Diálogo único de «Entrar en un canal»: sugiere los canales recientes en los que no estás ya y añade «#»
 * si falta. Lo usan el icono, el menú Canal y el menú de la ventana del servidor. Nunca toca la caja de texto.
 */
export async function askJoin(sid: string, buffer: string): Promise<void> {
  const s = sessions.get(sid);
  const here = new Set([...(s?.buffers.values() ?? [])].filter((b) => b.type === 'channel').map((b) => b.name.toLowerCase()));
  const v = await askFields(
    s && sid !== LOCAL ? `Entrar en un canal de ${s.info.name}` : 'Entrar en un canal',
    [
      { label: 'Canal (o varios, separados por comas)', placeholder: '#canal', required: true, options: recentChannels().filter((c) => !here.has(c.toLowerCase())) },
      { label: 'Clave (solo si el canal la pide)', password: true },
    ],
    { ok: 'Entrar' },
  );
  const chans = v ? normalizeChannels(v[0]) : '';
  if (!chans) return;
  void window.onda.invoke('input', sid, buffer, `/join ${chans}${v![1] ? ' ' + v![1] : ''}`);
}

// ----------------------------------------------------- Ayuda (en diálogos: nunca se vuelca nada en el canal activo)

export function openSteps(): void {
  dialog('dlg-steps').showModal();
}

/** Ayuda > Comandos…: la misma lista que /help, en tablas por grupo. */
export function openCommands(): void {
  const box = $('commands-list');
  if (!box.childElementCount) {
    COMMAND_HELP.forEach((g, n) => {
      const h = el('h3', '', g.title);
      h.id = `cmd-sec-${n}`;
      const table = el('table', 'keys-table cmd-table');
      table.setAttribute('aria-labelledby', h.id);
      const head = el('tr');
      for (const t of ['Comando', 'Qué hace']) {
        const th = el('th', '', t);
        th.scope = 'col';
        head.append(th);
      }
      table.append(head);
      for (const c of g.commands) {
        const tr = el('tr');
        const td = el('td');
        td.append(el('code', '', c.syntax));
        const text = c.short?.length ? `${c.text} Abreviatura: ${c.short.map((x) => '/' + x).join(', ')}.` : c.text;
        tr.append(td, el('td', '', text));
        table.append(tr);
      }
      box.append(h, table);
    });
  }
  dialog('dlg-commands').showModal();
  box.scrollTop = 0;
}

export function openAbout(version: string): void {
  $('about-version').textContent = version || 'Onda IRC';
  dialog('dlg-about').showModal();
}

// ------------------------------------------------------------------ Lista de avisos (notify)

const nkey = (n: string) => n.toLowerCase();
let notifySel = '';

/** Estado de un nick en las redes conectadas: en línea (dónde y desde cuándo), desconectado, comprobando o sin conexión. */
export function notifyState(nick: string): { online: boolean; text: string } {
  const connected = [...sessions.values()].filter((s) => s.info.state === 'connected');
  if (!connected.length) return { online: false, text: 'Sin conexión' };
  const where = connected.filter((s) => s.info.presence?.online[nkey(nick)] !== undefined);
  if (where.length) {
    const since = Math.min(...where.map((s) => s.info.presence!.online[nkey(nick)]!));
    const hhmm = new Date(since).toLocaleTimeString('es-ES', { hour: '2-digit', minute: '2-digit' });
    return { online: true, text: `En línea en ${where.map((s) => s.info.name).join(', ')} · desde las ${hhmm}` };
  }
  if (connected.some((s) => !s.info.presence?.checked)) return { online: false, text: 'Comprobando…' };
  return { online: false, text: 'Desconectado' };
}

const notifyRows = () => [...$('notify-list').querySelectorAll<HTMLElement>('.item-n')];

function selectNotify(row: HTMLElement | undefined, focus = true): void {
  for (const r of notifyRows()) {
    const on = r === row;
    r.setAttribute('aria-selected', String(on));
    r.tabIndex = on ? 0 : -1;
  }
  notifySel = row?.dataset.nick ?? '';
  if (row && focus) {
    row.focus();
    row.scrollIntoView({ block: 'nearest' });
  }
  for (const id of ['notify-query', 'notify-whois', 'notify-edit', 'notify-remove']) $<HTMLButtonElement>(id).disabled = !row;
}

/** Repinta la lista (si está abierta): en línea primero, luego por orden alfabético. Conserva la selección y el foco. */
export function renderNotify(): void {
  const dlg = dialog('dlg-notify');
  if (!dlg.open) return;
  const list = $('notify-list');
  const hadFocus = list.contains(document.activeElement);
  const notes = st.settings.notifyNotes ?? {};
  const items = st.settings.notify.map((nick) => ({ nick, ...notifyState(nick), note: notes[nkey(nick)] ?? '' }));
  items.sort((a, b) => Number(b.online) - Number(a.online) || a.nick.localeCompare(b.nick, 'es', { sensitivity: 'base' }));
  list.replaceChildren();
  if (!items.length) list.append(el('div', 'empty', 'Aún no vigilas a nadie. Escribe un nick arriba y pulsa Intro.'));
  let selected: HTMLElement | undefined;
  for (const it of items) {
    const row = el('div', 'notify-row item-n');
    row.setAttribute('role', 'option');
    row.dataset.nick = it.nick;
    row.tabIndex = -1;
    const dot = el('span', 'pdot' + (it.online ? ' on' : ''));
    dot.setAttribute('aria-hidden', 'true');
    row.append(dot, el('span', 'nk', it.nick), el('span', 'ps' + (it.online ? ' on' : ''), it.text), el('span', 'nt', it.note));
    row.setAttribute('aria-label', `${it.nick}, ${it.text}${it.note ? `. Nota: ${it.note}` : ''}`);
    row.title = `${it.nick} · ${it.text}${it.note ? ` · ${it.note}` : ''}\nDoble clic o Intro: conversación privada · Supr: quitar · F2: cambiar la nota`;
    row.addEventListener('click', () => selectNotify(row));
    row.addEventListener('dblclick', () => notifyAction('query', it.nick));
    row.addEventListener('contextmenu', (e) => {
      e.preventDefault();
      e.stopPropagation();
      notifyMenu(row, e.clientX, e.clientY);
    });
    if (nkey(it.nick) === nkey(notifySel)) selected = row;
    list.append(row);
  }
  const first = notifyRows()[0];
  if (first && !selected) first.tabIndex = 0;
  selectNotify(selected, hadFocus);
  if (!selected && hadFocus) first?.focus();
  const methods = new Set([...sessions.values()].filter((s) => s.info.state === 'connected').map((s) => s.info.presence?.method ?? 'ison'));
  $('notify-method').textContent = !methods.size
    ? 'Sin conexión: el estado se comprobará al conectar.'
    : methods.has('ison')
      ? 'En las redes sin avisos inmediatos (MONITOR) se comprueba cada minuto.'
      : 'Los cambios llegan al momento.';
}

/** Conexión donde actuar sobre un nick: una en la que esté en línea o, si no, la activa (o la primera conectada). */
function notifySid(nick: string): string | null {
  const connected = [...sessions.values()].filter((s) => s.info.state === 'connected');
  const on = connected.find((s) => s.info.presence?.online[nkey(nick)] !== undefined);
  return on?.info.sid ?? connected.find((s) => s.info.sid === st.active.sid)?.info.sid ?? connected[0]?.info.sid ?? null;
}

async function notifyAction(what: 'query' | 'whois' | 'note' | 'remove', nick = notifySel): Promise<void> {
  if (!nick) return;
  if (what === 'remove') {
    const rows = notifyRows();
    const i = rows.findIndex((r) => r.dataset.nick === nick);
    notifySel = rows[i + 1]?.dataset.nick ?? rows[i - 1]?.dataset.nick ?? '';
    await window.onda.invoke('notify:remove', nick);
    renderNotify();
    const next = notifyRows().find((r) => r.dataset.nick === notifySel);
    if (next) selectNotify(next);
    else $('notify-nick').focus();
    return;
  }
  if (what === 'note') {
    const notes = st.settings.notifyNotes ?? {};
    const v = await askFields(`Nota sobre ${nick}`, [{ label: 'Nota', value: notes[nkey(nick)] ?? '', placeholder: 'Quién es, de qué lo conoces…' }], { ok: 'Guardar' });
    if (v) await window.onda.invoke('notify:note', nick, v[0] ?? '');
    notifyRows().find((r) => r.dataset.nick === nick)?.focus();
    return;
  }
  const sid = notifySid(nick);
  if (!sid) {
    $('notify-method').textContent = 'Conéctate a una red para hablar con alguien o pedir su información.';
    return;
  }
  dialog('dlg-notify').close();
  await window.onda.invoke('input', sid, STATUS, what === 'query' ? `/query ${nick}` : `/whois ${nick} ${nick}`);
}

function notifyMenu(row: HTMLElement, x: number, y: number, opts: MenuOptions = {}): void {
  const nick = row.dataset.nick ?? '';
  selectNotify(row, false);
  showMenu(x, y, [
    { label: '&Conversación privada', key: 'Intro', run: () => void notifyAction('query', nick) },
    { label: '&Información', hint: 'whois', run: () => void notifyAction('whois', nick) },
    { label: 'Cambiar la &nota…', key: 'F2', run: () => void notifyAction('note', nick) },
    { label: 'Copiar el ni&ck', run: () => void window.onda.invoke('clipboard:write', nick) },
    null,
    { label: '&Quitar de la lista', key: 'Supr', danger: true, run: () => void notifyAction('remove', nick) },
  ], { opener: row, label: nick, ...opts });
}

export function openNotify(prefill = ''): void {
  const dlg = dialog('dlg-notify');
  if (!dlg.open) dlg.showModal();
  $<HTMLInputElement>('notify-nick').value = prefill;
  $<HTMLInputElement>('notify-note').value = '';
  renderNotify();
  const first = notifyRows()[0];
  if (prefill || !first) $('notify-nick').focus();
  else selectNotify(notifyRows().find((r) => r.dataset.nick === notifySel) ?? first);
}

$('notify-form').addEventListener('submit', async (e) => {
  e.preventDefault();
  const nickBox = $<HTMLInputElement>('notify-nick');
  const nick = nickBox.value.trim().replace(/^[@+%&~]/, '');
  if (!nick) return nickBox.focus();
  if (/[\s,!@*?]/.test(nick)) {
    $('notify-method').textContent = 'Escribe solo el nick, sin espacios ni máscaras.';
    return nickBox.focus();
  }
  await window.onda.invoke('notify:add', nick, $<HTMLInputElement>('notify-note').value);
  notifySel = nick;
  renderNotify();
  nickBox.value = '';
  $<HTMLInputElement>('notify-note').value = '';
  nickBox.focus();
});
$('notify-query').addEventListener('click', () => void notifyAction('query'));
$('notify-whois').addEventListener('click', () => void notifyAction('whois'));
$('notify-edit').addEventListener('click', () => void notifyAction('note'));
$('notify-remove').addEventListener('click', () => void notifyAction('remove'));
$('notify-list').addEventListener('keydown', (e) => {
  const rows = notifyRows();
  if (!rows.length) return;
  const cur = rows.findIndex((r) => r.getAttribute('aria-selected') === 'true');
  const go = (i: number) => {
    e.preventDefault();
    selectNotify(rows[Math.max(0, Math.min(rows.length - 1, i))]);
  };
  if (e.key === 'ArrowDown') go(cur + 1);
  else if (e.key === 'ArrowUp') go(cur < 0 ? 0 : cur - 1);
  else if (e.key === 'Home') go(0);
  else if (e.key === 'End') go(rows.length - 1);
  else if (e.key === 'PageDown') go(cur + 10);
  else if (e.key === 'PageUp') go(cur - 10);
  else if (cur < 0) return;
  else if (e.key === 'Enter') {
    e.preventDefault();
    void notifyAction('query');
  } else if (e.key === 'Delete') {
    e.preventDefault();
    void notifyAction('remove');
  } else if (e.key === 'F2') {
    e.preventDefault();
    void notifyAction('note');
  } else if ((e.key === 'F10' && e.shiftKey) || e.key === 'ContextMenu') {
    e.preventDefault();
    const r = rows[cur].getBoundingClientRect();
    notifyMenu(rows[cur], r.left + 24, r.bottom, { byKeyboard: true, anchor: r });
  }
});
