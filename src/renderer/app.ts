import { MIRC_COLORS, stripFormatting } from '../core/irc/formatting';
import type {
  BufferType, ChannelListEntry, DccInfo, JoinPartMode, Line, NetworkConfig, NickEntry, NickInfo, ScriptInfo, SessionInfo, Settings, Snapshot, UiEvent,
} from '../core/types';
import { parsePrefix } from '../core/chanops';
import { $, el, key } from './dom';
import { appendFormatted, fmtSize, nickColor, splitRelay } from './format';
import { MenuItem, MenuOptions, hideMenu, inMenu, literal, menuFrom, showMenu } from './menu';
import { syncDialog } from './script-dialogs';
import { openServers } from './servers';
import { chanCentralEvent, openChanCentral, rememberTopic, topicHistory } from './chancentral';
import { openServicesEditor, profileFor, serviceBot, serviceCommand, serviceItems } from './services-ui';
import { NickTarget, canModerate, nickMenuItems, nickMenuLabel, prefixName } from './nickmenu';
import {
  AskField, askFields, askJoin, certsChanged, chanListError, chanListProgress, chanListWait, chanLists, confirmAsk, dialog, editNetwork, listSid, loadScripts, msSinceDialogClose,
  openAbout, openAway, openChanList, openCommands, openDcc, openFkeys, openIgnore, openNotify, renderNotify, openLogs, openScripts, openSettings, openSteps, rememberChannel, renderChanList, renderDcc,
} from './dialogs';
import { COLOR_NAMES, HistoryCursor, countsAsUnread, formatCode, historyStep, inputIgnores, shouldComplete, withMention } from './logic';
import { fold } from './menu-model';
import { BarContext, BarMenu, barMenu } from './menubar';
import {
  FORMAT_ITEMS, WinMenuContext, awayMenuItems, connectionMenuItems, inputMenuItems, logMenuItems, statusbarMenuItems, switchbarMenuItems,
  tabMenuItems, toolbarMenuItems, topicMenuItems, windowMenuText, windowsMenuItems,
} from './winmenu';
import { expandFkey, fkeyId, fkeyLabel } from './fkeys';
import { SHORTCUTS, findShortcut, isAltGr, nextWithActivity, zoomStep } from './shortcuts';
import {
  BufferState, LOCAL, MAX_LINES, SessionState, STATUS, activeBuffer, dccs, ensureSession, getBuffer, isActive, newBuffer, send, sessions, st,
} from './state';

/** Líneas enviadas, de la más reciente a la más antigua (comunes a todas las ventanas). */
const history: string[] = [];

/** Ventana flotante de un búfer (canal, privado, estado…), como las de mIRC. */
interface Win {
  sid: string;
  name: string;
  root: HTMLElement;
  title: HTMLElement;
  topic: HTMLElement;
  log: HTMLElement;
  nicks: HTMLElement;
  typing: HTMLElement;
  mynick: HTMLElement;
  input: HTMLTextAreaElement;
  /** Nicks seleccionados en la lista de usuarios (por su clave en minúsculas). */
  sel: Set<string>;
  /** Nick con el foco itinerante de la lista y punto de partida de Mayús+clic / Mayús+flechas. */
  cursor?: string;
  anchor?: string;
  /** Posición en el historial y borrador guardado de esta caja. */
  hist: HistoryCursor;
}
const wins = new Map<string, Win>();
const winId = (sid: string, buffer: string) => `${sid}\u0000${key(buffer)}`;
const winOf = (sid: string, buffer: string) => wins.get(winId(sid, buffer));
const desktop = $('desktop');
// Elementos de la ventana activa: los usan el completado, la inserción de texto y la búsqueda.
let log: HTMLElement = el('div');
let input: HTMLTextAreaElement = el('textarea');
let zTop = 10;


/** Redes plegadas en el árbol (por sid). */
const treeCollapsed = new Set<string>();

function activate(sid: string, buffer: string, focus = true): void {
  const b = getBuffer(sid, buffer);
  if (!b) return;
  if (b.type !== 'status') treeCollapsed.delete(sid); // ir a una ventana de una red plegada la despliega
  const w = ensureWin(sid, b);
  const changed = !isActive(sid, b.name);
  st.active = { sid, buffer: b.name };
  touchMru(sid, b.name);
  b.unread = 0;
  b.highlight = false;
  w.root.classList.remove('min');
  w.root.style.zIndex = String(++zTop);
  for (const o of wins.values()) o.root.classList.toggle('active', o === w);
  log = w.log;
  input = w.input;
  if (changed) void window.onda.invoke('setActive', sid, b.name);
  if (findQuery) $('find-count').textContent = `${b.lines.filter(matchesFind).length} coincidencias`;
  renderTree();
  const s = sessions.get(sid);
  renderStatus();
  if (desktop.classList.contains('maxed')) w.log.scrollTop = w.log.scrollHeight;
  if (focus && $('find').hidden) input.focus();
}

// --------------------------------------------------------------- ventana anterior (MRU)

/** Ventanas de la más reciente a la más antigua: al salir de un canal o cerrar un privado se vuelve a la anterior. */
const mru: { sid: string; buffer: string }[] = [];

function touchMru(sid: string, buffer: string): void {
  const i = mru.findIndex((x) => x.sid === sid && key(x.buffer) === key(buffer));
  if (i >= 0) mru.splice(i, 1);
  mru.unshift({ sid, buffer });
  if (mru.length > 100) mru.length = 100;
}

/**
 * Ventana a la que volver cuando desaparece la activa: la usada más recientemente de esa misma red que siga
 * abierta (o de cualquiera, si la red ya no existe); si no hay, la del servidor o la consola.
 */
function previousWindow(sid: string, gone: string): { sid: string; buffer: string } {
  const alive = (x: { sid: string; buffer: string }) => !(x.sid === sid && key(x.buffer) === key(gone)) && !!getBuffer(x.sid, x.buffer);
  const same = mru.find((x) => x.sid === sid && alive(x));
  if (same) return same;
  if (getBuffer(sid, STATUS)) return { sid, buffer: STATUS };
  return mru.find(alive) ?? { sid: LOCAL, buffer: STATUS };
}

// --------------------------------------------------------------- ventanas

interface Geo { x: number; y: number; w: number; h: number }
let savedGeo: Record<string, Geo> = {};
try {
  savedGeo = JSON.parse(localStorage.getItem('onda.ventanas') ?? '{}');
  if (localStorage.getItem('onda.max') === '1') desktop.classList.add('maxed');
} catch {
  /* sin posiciones guardadas */
}
let geoTimer = 0;
function saveGeo(): void {
  window.clearTimeout(geoTimer);
  geoTimer = window.setTimeout(() => {
    try {
      localStorage.setItem('onda.ventanas', JSON.stringify(savedGeo));
      localStorage.setItem('onda.max', desktop.classList.contains('maxed') ? '1' : '0');
    } catch {
      /* almacenamiento no disponible */
    }
  }, 300);
}

function placeWin(w: Win, g: Geo): void {
  const dw = Math.max(320, desktop.clientWidth);
  const dh = Math.max(200, desktop.clientHeight);
  const width = Math.min(Math.max(260, g.w), dw);
  const height = Math.min(Math.max(150, g.h), dh);
  w.root.style.left = Math.max(0, Math.min(g.x, dw - 80)) + 'px';
  w.root.style.top = Math.max(0, Math.min(g.y, dh - 30)) + 'px';
  w.root.style.width = width + 'px';
  w.root.style.height = height + 'px';
}

function rememberWin(w: Win): void {
  if (desktop.classList.contains('maxed') || w.root.classList.contains('min')) return;
  savedGeo[key(w.name === STATUS ? `*${w.sid === LOCAL ? 'onda' : 'estado'}` : w.name)] = {
    x: w.root.offsetLeft, y: w.root.offsetTop, w: w.root.offsetWidth, h: w.root.offsetHeight,
  };
  saveGeo();
}

function setMaxed(on: boolean): void {
  desktop.classList.toggle('maxed', on);
  saveGeo();
  for (const w of wins.values()) w.log.scrollTop = w.log.scrollHeight;
}

/** Coloca las ventanas visibles en cascada, en mosaico (cuadrícula), en columnas o en filas. */
function arrange(mode: 'cascade' | 'grid' | 'columns' | 'rows'): void {
  setMaxed(false);
  const list = [...wins.values()].filter((w) => !w.root.classList.contains('min'));
  if (!list.length) return;
  const dw = desktop.clientWidth;
  const dh = desktop.clientHeight;
  if (mode === 'cascade') {
    list.forEach((w, n) => {
      const off = (n % 8) * 30;
      placeWin(w, { x: off, y: off, w: Math.round(dw * 0.66), h: Math.round(dh * 0.7) });
      w.root.style.zIndex = String(++zTop);
    });
  } else {
    const cols = mode === 'columns' ? list.length : mode === 'rows' ? 1 : Math.ceil(Math.sqrt(list.length));
    const rows = Math.ceil(list.length / cols);
    list.forEach((w, n) => {
      const r = Math.floor(n / cols);
      const inRow = r === rows - 1 ? list.length - cols * (rows - 1) : cols;
      const cw = dw / inRow;
      placeWin(w, { x: Math.round((n % cols) * cw), y: Math.round(r * (dh / rows)), w: Math.floor(cw), h: Math.floor(dh / rows) });
    });
  }
  for (const w of list) {
    rememberWin(w);
    w.log.scrollTop = w.log.scrollHeight;
  }
  const cur = winOf(st.active.sid, st.active.buffer);
  if (cur) cur.root.style.zIndex = String(++zTop);
}

function closeWinAction(w: Win): void {
  const b = getBuffer(w.sid, w.name);
  // La consola y las ventanas de estado no se cierran con la X (sería desconectar): se minimizan.
  if (!b || b.type === 'status') minimizeWin(w);
  else void window.onda.invoke('closeBuffer', w.sid, w.name);
}

function minimizeWin(w: Win): void {
  rememberWin(w);
  w.root.classList.add('min');
  if (isActive(w.sid, w.name)) {
    const next = [...wins.values()].filter((o) => !o.root.classList.contains('min')).sort((a, b) => Number(b.root.style.zIndex) - Number(a.root.style.zIndex))[0];
    if (next) activate(next.sid, next.name);
    else renderTree();
  }
}

function ensureWin(sid: string, b: BufferState): Win {
  const id = winId(sid, b.name);
  const had = wins.get(id);
  if (had) return had;
  const root = el('section', 'win');
  root.dataset.type = b.type;
  const bar = el('header', 'win-bar');
  const title = el('span', 'win-title');
  const topic = el('span', 'win-topic');
  const mk = (cls: string, glyph: string, label: string, fn: () => void) => {
    const btn = el('button', 'win-btn ' + cls, glyph);
    btn.type = 'button';
    btn.title = label;
    btn.setAttribute('aria-label', label);
    btn.addEventListener('click', (e) => {
      e.stopPropagation();
      fn();
    });
    return btn;
  };
  const body = el('div', 'win-body');
  const wlog = el('div', 'log');
  wlog.setAttribute('role', 'log');
  // Enfocable (F6, Tab): con el teclado se recorre con las flechas y Mayús+F10 abre su menú.
  wlog.tabIndex = 0;
  wlog.setAttribute('aria-label', `Conversación de ${b.type === 'status' ? (sid === LOCAL ? 'la consola' : sessions.get(sid)?.info.name ?? '') : b.name}`);
  const nicks = el('aside', 'nicks');
  nicks.setAttribute('aria-label', 'Usuarios del canal');
  body.append(wlog, nicks);
  const typing = el('div', 'typing');
  const form = el('form', 'input-form');
  // Tu nick junto a la caja: pulsarlo cambia de nick.
  const mynick = el('button', 'my-nick');
  mynick.type = 'button';
  mynick.title = 'Cambiar de nick';
  mynick.addEventListener('click', () => nickDialog(sid, b.name));
  const winput = el('textarea', 'input');
  winput.rows = 1;
  winput.placeholder = 'Mensaje o /comando';
  winput.autocomplete = 'off';
  winput.spellcheck = true;
  form.append(mynick, winput);
  form.addEventListener('submit', (e) => e.preventDefault());
  const w: Win = { sid, name: b.name, root, title, topic, log: wlog, nicks, typing, mynick, input: winput, hist: { pos: -1, draft: '' }, sel: new Set() };
  bar.append(
    title, topic,
    mk('min', '–', 'Minimizar', () => minimizeWin(w)),
    mk('max', '□', 'Maximizar o restaurar', () => {
      activate(sid, b.name);
      setMaxed(!desktop.classList.contains('maxed'));
    }),
    mk('close', '×', b.type === 'status' ? 'Minimizar' : b.type === 'channel' ? 'Salir del canal' : 'Cerrar', () => closeWinAction(w)),
  );
  root.append(bar, body, typing, form);
  wins.set(id, w);

  // Posición: la guardada para ese nombre o, si no, en cascada.
  const n = wins.size - 1;
  const saved = savedGeo[key(b.name === STATUS ? `*${sid === LOCAL ? 'onda' : 'estado'}` : b.name)];
  desktop.append(root);
  placeWin(w, saved ?? {
    x: 16 + (n % 8) * 28, y: 12 + (n % 8) * 28,
    w: Math.round(Math.max(420, desktop.clientWidth * 0.62)), h: Math.round(Math.max(260, desktop.clientHeight * 0.68)),
  });
  root.style.zIndex = String(++zTop);

  // Activar al pulsar en cualquier parte; arrastrar por la barra de título.
  root.addEventListener('pointerdown', () => {
    if (!isActive(sid, b.name)) activate(sid, b.name, false);
  });
  root.addEventListener('mouseup', (e) => {
    const t = e.target as HTMLElement;
    if (window.getSelection()?.isCollapsed && !t.closest('button, a, textarea, input, select, .nicks')) winput.focus();
    rememberWin(w); // también recoge los cambios de tamaño hechos con el tirador
  });
  bar.addEventListener('dblclick', (e) => {
    if (!(e.target as HTMLElement).closest('button, .win-topic')) setMaxed(!desktop.classList.contains('maxed'));
  });
  bar.addEventListener('pointerdown', (e) => {
    if ((e.target as HTMLElement).closest('button, .win-topic[tabindex]') || desktop.classList.contains('maxed')) return;
    const dx = e.clientX - root.offsetLeft;
    const dy = e.clientY - root.offsetTop;
    const move = (m: PointerEvent) => {
      root.style.left = Math.max(0, Math.min(desktop.clientWidth - 80, m.clientX - dx)) + 'px';
      root.style.top = Math.max(0, Math.min(desktop.clientHeight - 30, m.clientY - dy)) + 'px';
    };
    const up = () => {
      window.removeEventListener('pointermove', move);
      window.removeEventListener('pointerup', up);
      rememberWin(w);
    };
    window.addEventListener('pointermove', move);
    window.addEventListener('pointerup', up);
  });
  // Clic derecho (o Mayús+F10) en la conversación: Copiar y Pegar arriba; lo de la ventana, en su submenú padre.
  wlog.addEventListener('contextmenu', async (e) => {
    const t = e.target as HTMLElement;
    if (t.closest('.nick') && !window.getSelection()?.toString()) return; // el nick tiene su propio menú
    e.preventDefault();
    const { clientX, clientY } = e;
    const opts = menuFrom(e, { label: 'Conversación' });
    // Mayús+F10 con el foco en la conversación entera: el menú sale arriba a la izquierda de ella, no en su borde inferior.
    if (opts.byKeyboard && document.activeElement === wlog) {
      const r = wlog.getBoundingClientRect();
      opts.anchor = new DOMRect(r.left + 12, r.top + 8, 0, 0);
    }
    const selection = window.getSelection()?.toString() ?? '';
    const link = t.closest('a') as HTMLAnchorElement | null;
    const row = t.closest('.row') as HTMLElement | null;
    const cur = getBuffer(sid, b.name) ?? b;
    const who = row?.dataset.nick;
    const run = (id: string) => {
      switch (id) {
        case 'copySel': return copyText(selection, 'Copiada la selección');
        case 'copyLine': return copyText(row?.dataset.plain ?? '', 'Copiada la línea');
        case 'paste':
          winput.focus();
          return void window.onda.invoke('edit', 'paste');
        case 'openLink': return link && window.open(link.href, '_blank', 'noopener');
        case 'copyLink': return link && copyText(link.href, 'Copiado el enlace');
        case 'mention': return who && mention(w, who);
      }
    };
    // En un privado solo hay dos personas: «Mencionar» no tiene sentido.
    const items = logMenuItems({ run, win: winContext(sid, cur), selection: !!selection, line: !!row?.dataset.plain, link: !!link, mention: cur.type === 'channel' ? who : undefined });
    // Popups de los scripts para canal, privado o estado
    const extra = await scriptItems();
    if (extra.length) items.push(null, ...extra);
    showMenu(clientX, clientY, items, opts);
  });
  // Con el teclado, las líneas se recorren con ↑/↓ (Inicio/Fin, RePág/AvPág) y Mayús+F10 abre el menú de la
  // línea (Copiar esta línea, Mencionar…). Esc vuelve a la conversación entera.
  wlog.addEventListener('keydown', (e) => {
    if (e.ctrlKey || e.altKey || e.metaKey || e.shiftKey) return;
    const rows = [...wlog.querySelectorAll<HTMLElement>(':scope > .row')];
    if (!rows.length) return;
    const curRow = (document.activeElement instanceof HTMLElement ? document.activeElement.closest('.row') : null) as HTMLElement | null;
    const i = curRow && wlog.contains(curRow) ? rows.indexOf(curRow) : -1;
    let to: number;
    switch (e.key) {
      case 'ArrowUp': to = i < 0 ? rows.length - 1 : Math.max(0, i - 1); break;
      case 'ArrowDown': if (i < 0) return; to = Math.min(rows.length - 1, i + 1); break;
      case 'PageUp': to = i < 0 ? rows.length - 1 : Math.max(0, i - 10); break;
      case 'PageDown': if (i < 0) return; to = Math.min(rows.length - 1, i + 10); break;
      case 'Home': to = 0; break;
      case 'End': to = rows.length - 1; break;
      case 'Escape':
        if (i < 0) return;
        e.preventDefault();
        e.stopPropagation();
        wlog.focus();
        return;
      default: return;
    }
    e.preventDefault();
    const r = rows[to]!;
    r.tabIndex = -1;
    r.focus({ preventScroll: true });
    r.scrollIntoView({ block: 'nearest' });
  });
  // Doble clic en la conversación de un canal: ventana de modos y tema (como la «Channel Central» de mIRC).
  wlog.addEventListener('dblclick', (e) => {
    const t = e.target as HTMLElement;
    if (b.type !== 'channel' || t.closest('.nick, a, .react')) return;
    // El final de un doble clic en un diálogo que acaba de cerrarse (p. ej. la lista de canales) no cuenta.
    if (msSinceDialogClose() < 500) return;
    window.getSelection()?.removeAllRanges();
    openChanCentral(sid, b.name);
  });
  // Tema de la cabecera (en un canal): enfocable; doble clic o Intro lo cambian; clic derecho o Mayús+F10, su menú.
  if (b.type === 'channel') {
    topic.tabIndex = 0;
    topic.setAttribute('role', 'button');
    topic.addEventListener('dblclick', (e) => {
      e.stopPropagation();
      void editTopic(sid, b.name);
    });
    topic.addEventListener('keydown', (e) => {
      if ((e.key === 'Enter' || e.key === ' ') && !e.ctrlKey && !e.altKey && !e.metaKey) {
        e.preventDefault();
        void editTopic(sid, b.name);
      }
    });
    topic.addEventListener('contextmenu', (e) => {
      e.preventDefault();
      e.stopPropagation();
      void topicMenu(sid, b.name, e.clientX, e.clientY, menuFrom(e, { opener: topic, label: `Tema de ${b.name}` }));
    });
  }
  attachInput(w);
  renderHeader(w);
  renderLog(w);
  renderNicks(w);
  return w;
}

function removeWin(sid: string, buffer: string): void {
  const w = winOf(sid, buffer);
  if (!w) return;
  w.root.remove();
  wins.delete(winId(sid, buffer));
}

// --------------------------------------------------------------- dibujado

/** Nombre accesible de una pestaña: «#noia, 3 sin leer, te han mencionado». */
function tabName(sid: string, b: BufferState): string {
  const name = windowTitle(sid, b);
  const parts = [b.type === 'status' && sid !== LOCAL ? `${name}, ${stateLabel(sessions.get(sid)?.info.state ?? 'disconnected')}` : name];
  if (b.unread) parts.push(`${b.unread} sin leer`);
  if (b.highlight) parts.push('te han mencionado');
  if (winOf(sid, b.name)?.root.classList.contains('min')) parts.push('minimizada');
  return parts.join(', ');
}

/** Menú de una pestaña (barra de ventanas o árbol), anclado a ella sin taparla. */
function tabMenu(e: MouseEvent, sid: string, b: BufferState, btn: HTMLElement, side: 'below' | 'left' | 'right'): void {
  e.preventDefault();
  const anchor = btn.getBoundingClientRect();
  const opts = menuFrom(e, { label: windowMenuText(winContext(sid, b)), opener: btn });
  showMenu(e.clientX, e.clientY, tabMenuItems(winContext(sid, b)), e.button === 2 ? opts : { ...opts, anchor, side });
}

/** Si el foco estaba en una pestaña de `box`, su id (para devolvérselo tras repintar). */
const focusedTab = (box: HTMLElement) => (box.contains(document.activeElement) ? (document.activeElement as HTMLElement).dataset.win : undefined);
/** Pestaña de `box` con ese id (los ids llevan un carácter nulo: no sirven en un selector). */
const tabById = (box: HTMLElement, id: string | undefined) => [...box.querySelectorAll<HTMLElement>('[data-win]')].find((x) => x.dataset.win === id);

/**
 * Árbol de redes (role=tree): una fila de red (nivel 1, plegable) con sus ventanas debajo (nivel 2).
 * Una sola parada de Tab (la ventana activa). ↑/↓ recorren las filas visibles y cambian de ventana, como en la
 * barra de ventanas; ← pliega la red o sube a ella; → la despliega o baja a su primera ventana; Inicio/Fin;
 * * despliega todas; una letra salta a la siguiente ventana que empieza por ella; Supr cierra; Intro va a la caja.
 */
function renderTree(): void {
  const tree = $('tree');
  const had = focusedTab(tree);
  tree.replaceChildren();
  tree.setAttribute('role', 'tree');
  for (const s of sessions.values()) {
    const sid = s.info.sid;
    const collapsed = treeCollapsed.has(sid);
    const net = el('div', 'net');
    net.setAttribute('role', 'none');
    const group = el('div', 'net-group');
    group.setAttribute('role', 'group');
    group.hidden = collapsed;
    const list = [...s.buffers.values()].sort((a, b) => TYPE_ORDER.indexOf(a.type) - TYPE_ORDER.indexOf(b.type) || a.name.localeCompare(b.name));
    const hasChildren = list.some((b) => b.type !== 'status');
    for (const b of list) {
      const isNet = b.type === 'status';
      const row = el('button', 'item' + (isNet ? ' net-row' : ''));
      row.type = 'button';
      row.dataset.win = winId(sid, b.name);
      row.setAttribute('role', 'treeitem');
      row.setAttribute('aria-level', isNet ? '1' : '2');
      const on = isActive(sid, b.name);
      row.setAttribute('aria-selected', String(on));
      row.tabIndex = on ? 0 : -1;
      if (on) row.classList.add('active');
      if (b.unread) row.classList.add('unread');
      if (isNet) {
        if (hasChildren) row.setAttribute('aria-expanded', String(!collapsed));
        const caret = el('span', 'caret', hasChildren ? (collapsed ? '▸' : '▾') : '');
        caret.setAttribute('aria-hidden', 'true');
        caret.addEventListener('click', (e) => {
          e.stopPropagation();
          toggleNet(sid, !treeCollapsed.has(sid), row);
        });
        row.append(caret, el('span', 'dot ' + s.info.state));
      }
      row.append(el('span', 'label', isNet ? s.info.name : b.name));
      // Plegada, la fila de la red suma lo no leído de sus ventanas.
      const hidden = isNet && collapsed ? list.filter((x) => x.type !== 'status') : [];
      const unread = b.unread + hidden.reduce((n, x) => n + x.unread, 0);
      const hl = b.highlight || hidden.some((x) => x.highlight);
      if (unread) {
        const badge = el('span', 'badge' + (hl ? ' hl' : ''), String(Math.min(unread, 999)));
        badge.setAttribute('aria-hidden', 'true');
        row.append(badge);
      }
      const x = closeX(sid, b);
      if (x) row.append(x);
      row.setAttribute('aria-label', tabName(sid, b) + (hidden.length ? ` · ${hidden.length} ventanas plegadas${unread ? `, ${unread} sin leer` : ''}` : ''));
      row.title = isNet ? `${s.info.name} (${stateLabel(s.info.state)})` : b.name;
      row.addEventListener('click', () => activate(sid, b.name));
      row.addEventListener('dblclick', (e) => {
        if (isNet && hasChildren && !(e.target as HTMLElement).closest('.tab-x')) toggleNet(sid, !treeCollapsed.has(sid), row);
      });
      row.addEventListener('keydown', (e) => treeKey(e, row, sid, b));
      row.addEventListener('contextmenu', (e) => tabMenu(e, sid, b, row, 'right'));
      (isNet ? net : group).append(row);
    }
    if (group.childElementCount) net.append(group);
    tree.append(net);
  }
  // El foco sigue en la misma pestaña o, si se ha cerrado o plegado, en la activa (o en su red).
  if (had) (tabById(tree, had) ?? visibleTreeRows().find((r) => r.classList.contains('active')) ?? visibleTreeRows()[0])?.focus({ preventScroll: true });
  // Si la activa queda dentro de una red plegada, la parada de Tab pasa a la fila de esa red.
  if (!visibleTreeRows().some((r) => r.tabIndex === 0)) {
    const act = tree.querySelector<HTMLElement>('.item.active');
    const stop = act?.closest('.net')?.querySelector<HTMLElement>('.net-row') ?? visibleTreeRows()[0];
    if (stop) stop.tabIndex = 0;
  }
  renderSwitchbar();
}

/** Filas del árbol que se ven (las de redes plegadas no). */
const visibleTreeRows = (): HTMLElement[] => [...$('tree').querySelectorAll<HTMLElement>('.item')].filter((r) => !r.closest('[hidden]'));

function toggleNet(sid: string, collapse: boolean, from?: HTMLElement): void {
  if (collapse) treeCollapsed.add(sid);
  else treeCollapsed.delete(sid);
  const id = from?.dataset.win;
  const focused = from && document.activeElement === from;
  renderTree();
  if (focused && id) tabById($('tree'), id)?.focus();
  announce(collapse ? 'Red plegada' : 'Red desplegada');
}

/** Teclado del árbol de redes (patrón treeview de WAI-ARIA, con la selección siguiendo al foco). */
function treeKey(e: KeyboardEvent, row: HTMLElement, sid: string, b: BufferState): void {
  if (e.ctrlKey || e.altKey || e.metaKey) return;
  const rows = visibleTreeRows();
  const i = rows.indexOf(row);
  const isNet = b.type === 'status';
  const expandable = row.hasAttribute('aria-expanded');
  const go = (to: HTMLElement | undefined) => {
    if (!to) return;
    e.preventDefault();
    const id = to.dataset.win;
    const target = orderedWindows().find((x) => winId(x.sid, x.b.name) === id);
    if (target) activate(target.sid, target.b.name, false);
    tabById($('tree'), id)?.focus();
  };
  switch (e.key) {
    case 'ArrowDown': return go(rows[i + 1]);
    case 'ArrowUp': return go(rows[i - 1]);
    case 'Home': return go(rows[0]);
    case 'End': return go(rows[rows.length - 1]);
    case 'ArrowRight':
      e.preventDefault();
      if (isNet && expandable && treeCollapsed.has(sid)) return toggleNet(sid, false, row);
      if (isNet && expandable) return go(rows[i + 1]);
      return;
    case 'ArrowLeft':
      e.preventDefault();
      if (isNet && expandable && !treeCollapsed.has(sid)) return toggleNet(sid, true, row);
      if (!isNet) return go(row.closest('.net')?.querySelector<HTMLElement>('.net-row') ?? undefined);
      return;
    case '*':
      e.preventDefault();
      if (treeCollapsed.size) {
        treeCollapsed.clear();
        renderTree();
        tabById($('tree'), row.dataset.win)?.focus();
      }
      return;
    case 'Delete':
      if (e.shiftKey) return;
      e.preventDefault();
      closingFrom = { bar: 'tree', at: performance.now() };
      void closeTab(sid, b);
      return;
  }
  // Escribir una letra salta a la siguiente fila visible cuyo nombre empieza por ella (sin contar # y &).
  if (e.key.length === 1 && /\S/.test(e.key)) {
    const ch = e.key.toLowerCase();
    const name = (r: HTMLElement) => (r.querySelector('.label')?.textContent ?? '').toLowerCase().replace(/^[#&!+]+/, '');
    const order = [...rows.slice(i + 1), ...rows.slice(0, i + 1)];
    const hit = order.find((r) => name(r).startsWith(ch)) ?? order.find((r) => (r.querySelector('.label')?.textContent ?? '').toLowerCase().startsWith(ch));
    if (hit) go(hit);
  }
}

/** Supr sobre una pestaña: al cerrarse, el foco se queda en la barra (en la pestaña vecina que pasa a activa). */
let closingFrom: { bar: 'tree' | 'switchbar'; at: number } | null = null;

/** Activa la ventana anterior tras cerrar una; si se cerró con Supr desde una barra, el foco sigue en ella. */
function activateAfterClose(to: { sid: string; buffer: string }): void {
  const from = closingFrom && performance.now() - closingFrom.at < 5000 ? closingFrom.bar : null;
  closingFrom = null;
  activate(to.sid, to.buffer, !from);
  if (!from) return;
  const tab = document.querySelector<HTMLElement>(from === 'tree' ? '#tree .item.active' : '#switchbar .sw.active');
  tab?.focus();
  if (document.activeElement !== tab) input.focus();
}

/**
 * Barra de ventanas: una pestaña por ventana abierta (role=tablist). Una sola parada de Tab (la activa);
 * ←/→ (↑/↓ en vertical), Inicio y Fin cambian de ventana sin salir de la barra; Supr la cierra.
 */
function renderSwitchbar(): void {
  const bar = $('switchbar');
  const had = focusedTab(bar);
  bar.replaceChildren();
  const vertical = () => view.switchPos === 'left' || view.switchPos === 'right';
  const side = () => (view.switchPos === 'left' ? 'right' : view.switchPos === 'right' ? 'left' : 'below');
  for (const { sid, b } of orderedWindows()) {
    const s = sessions.get(sid)!;
    const btn = el('button', 'sw');
    btn.dataset.win = winId(sid, b.name);
    btn.append(el('span', 'sw-label', b.type === 'status' ? s.info.name : b.name));
    const x = closeX(sid, b);
    if (x) btn.append(x);
    btn.type = 'button';
    btn.setAttribute('role', 'tab');
    const on = isActive(sid, b.name);
    btn.setAttribute('aria-selected', String(on));
    btn.tabIndex = on ? 0 : -1;
    btn.setAttribute('aria-label', tabName(sid, b));
    if (on) btn.classList.add('active');
    if (b.highlight) btn.classList.add('hl');
    else if (b.unread) btn.classList.add('unread');
    if (b.type === 'status') btn.classList.add('status');
    btn.title = b.unread ? `${b.name === STATUS ? s.info.name : b.name} (${b.unread} sin leer)` : b.type === 'status' ? s.info.name : b.name;
    if (winOf(sid, b.name)?.root.classList.contains('min')) btn.classList.add('minimized');
    btn.addEventListener('click', () => activate(sid, b.name));
    btn.addEventListener('auxclick', (e) => {
      if (e.button === 1) void closeTab(sid, b);
    });
    btn.addEventListener('contextmenu', (e) => tabMenu(e, sid, b, btn, side()));
    btn.addEventListener('keydown', (e) => {
      if (e.ctrlKey || e.altKey || e.metaKey) return;
      const tabs = [...bar.querySelectorAll<HTMLElement>('.sw')];
      const i = tabs.indexOf(btn);
      const next = vertical() ? 'ArrowDown' : 'ArrowRight';
      const prev = vertical() ? 'ArrowUp' : 'ArrowLeft';
      let to = -1;
      if (e.key === next) to = (i + 1) % tabs.length;
      else if (e.key === prev) to = (i - 1 + tabs.length) % tabs.length;
      else if (e.key === 'Home') to = 0;
      else if (e.key === 'End') to = tabs.length - 1;
      else if (e.key === 'Delete' && !e.shiftKey) {
        e.preventDefault();
        closingFrom = { bar: 'switchbar', at: performance.now() };
        void closeTab(sid, b);
        return;
      }
      if (to < 0) return;
      e.preventDefault();
      const id = tabs[to].dataset.win;
      const target = orderedWindows().find((x) => winId(x.sid, x.b.name) === id);
      if (target) activate(target.sid, target.b.name, false); // la ventana cambia; el foco se queda en la barra
      tabById(bar, id)?.focus();
    });
    bar.append(btn);
  }
  if (had) (tabById(bar, had) ?? bar.querySelector<HTMLElement>('.sw.active'))?.focus({ preventScroll: true });
}

function stateLabel(st: SessionInfo['state']): string {
  return { connecting: 'conectando', connected: 'conectado', disconnected: 'desconectado', local: 'local' }[st];
}

function renderHeader(w: Win | undefined = winOf(st.active.sid, st.active.buffer)): void {
  if (!w) return;
  const b = getBuffer(w.sid, w.name);
  const s = sessions.get(w.sid);
  w.title.replaceChildren();
  w.topic.replaceChildren();
  if (!b || !s) return;
  w.title.append(b.type === 'status' ? s.info.name : b.name);
  if (b.type === 'channel') w.title.append(el('span', 'count', `[${b.nicks.length}]`));
  if (b.type === 'status') w.topic.textContent = s.info.sid === LOCAL ? 'Consola' : stateLabel(s.info.state);
  else appendFormatted(w.topic, b.topic);
  w.topic.title = stripFormatting(b.topic);
  if (b.type === 'channel') {
    const plain = stripFormatting(b.topic).trim();
    w.topic.title = `${plain ? plain + '\n' : ''}Doble clic o Intro: cambiar el tema · clic derecho: más`;
    w.topic.setAttribute('aria-label', plain ? `Tema de ${b.name}: ${plain}` : `${b.name} no tiene tema`);
    w.topic.setAttribute('aria-description', 'Intro para cambiarlo, Mayús+F10 para más opciones');
    if (!plain) w.topic.textContent = 'Sin tema · doble clic para ponerlo';
    w.topic.classList.toggle('empty', !plain);
  }
  w.mynick.textContent = s.info.sid === LOCAL ? st.settings.nick : s.info.nick;
}

function renderNicks(w: Win | undefined = winOf(st.active.sid, st.active.buffer)): void {
  if (!w) return;
  const b = getBuffer(w.sid, w.name);
  const pane = w.nicks;
  // Si el foco estaba en la lista, vuelve al mismo nick tras repintar (p. ej. al darle op desde su menú).
  const hadFocus = pane.contains(document.activeElement);
  const before = [...pane.querySelectorAll<HTMLElement>('.nick-row[role=option]')].map((r) => r.dataset.nick ?? '');
  pane.hidden = !b || b.type !== 'channel';
  pane.replaceChildren();
  if (!b || b.type !== 'channel') return;
  const count = el('div', 'count', `${b.nicks.length} ${b.nicks.length === 1 ? 'usuario' : 'usuarios'}`);
  count.id = `nc-${winId(w.sid, w.name).replace(/\W/g, '_')}`;
  const list = el('div', 'nick-list');
  list.setAttribute('role', 'listbox');
  list.setAttribute('aria-multiselectable', 'true');
  list.setAttribute('aria-label', `Usuarios de ${b.name}`);
  list.setAttribute('aria-describedby', count.id);
  // La selección y el foco itinerante sobreviven a los repintados mientras los nicks sigan en el canal.
  const present = new Map(b.nicks.map((n) => [key(n.nick), n.nick]));
  for (const k of [...w.sel]) if (!present.has(k)) w.sel.delete(k);
  // Si se va el nick del foco (expulsado, sale), el foco pasa a su vecino de abajo (o de arriba), no al primero.
  if (w.cursor && !present.has(key(w.cursor))) {
    const i = before.findIndex((n) => key(n) === key(w.cursor!));
    const next = i < 0 ? undefined : [...before.slice(i + 1), ...before.slice(0, i).reverse()].find((n) => present.has(key(n)));
    w.cursor = next ? present.get(key(next)) : undefined;
  }
  if (w.anchor && !present.has(key(w.anchor))) w.anchor = undefined;
  const cursor = key(w.cursor ?? [...w.sel].map((k) => present.get(k)).find(Boolean) ?? b.nicks[0]?.nick ?? '');
  for (const n of b.nicks) {
    const row = el('div', 'nick-row');
    row.setAttribute('role', 'option');
    row.dataset.nick = n.nick;
    row.tabIndex = key(n.nick) === cursor ? 0 : -1;
    const ignored = isIgnored(n.nick);
    row.append(el('span', 'pfx', n.prefix[0] ?? ''), el('span', 'nick-name', n.nick));
    if (ignored) {
      row.classList.add('ignored');
      const mark = el('span', 'ign-mark', '⦸');
      mark.setAttribute('aria-hidden', 'true');
      row.append(mark);
    }
    row.style.color = nickColor(n.nick);
    const role = prefixName(n.prefix);
    row.setAttribute('aria-label', [n.nick, role, ignored ? 'ignorado' : ''].filter(Boolean).join(', '));
    row.title = `${n.nick}${ignored ? ' (ignorado)' : ''} · doble clic o Intro: conversación privada · clic derecho: acciones`;
    list.append(row);
  }
  paintSelection(w, list);
  wireNickList(w, list);
  pane.append(count, list);
  if (hadFocus) list.querySelector<HTMLElement>('.nick-row[tabindex="0"]')?.focus({ preventScroll: true });
  if (b.relayed.size) {
    pane.append(el('div', 'count bridge', 'Por puentes'));
    for (const [name, network] of [...b.relayed].sort((x, y) => x[0].localeCompare(y[0]))) {
      const row = el('button', 'nick-row relayed');
      row.type = 'button';
      const tag = el('span', 'net-tag', network);
      tag.dataset.net = network.toLowerCase();
      row.append(el('span', 'pfx', ''), document.createTextNode(name), tag);
      row.title = `${name}, desde ${network}. Pulsa para mencionarle.`;
      row.addEventListener('click', () => mention(w, name));
      pane.append(row);
    }
  }
}

const nickRows = (list: HTMLElement) => [...list.querySelectorAll<HTMLElement>('.nick-row[role=option]')];

/** Marca la selección (aria-selected) y el foco itinerante sin repintar la lista. */
function paintSelection(w: Win, list: HTMLElement): void {
  const cur = key(w.cursor ?? '');
  const rows = nickRows(list);
  const hasCursor = rows.some((r) => key(r.dataset.nick ?? '') === cur);
  rows.forEach((r, i) => {
    const k = key(r.dataset.nick ?? '');
    const on = w.sel.has(k);
    r.setAttribute('aria-selected', String(on));
    r.classList.toggle('selected', on);
    r.tabIndex = (hasCursor ? k === cur : r.tabIndex === 0 || (i === 0 && !rows.some((x) => x.tabIndex === 0))) ? 0 : -1;
  });
}

/** Lleva el foco itinerante a una fila (y opcionalmente cambia la selección). */
function focusNick(w: Win, list: HTMLElement, row: HTMLElement): void {
  w.cursor = row.dataset.nick;
  paintSelection(w, list);
  row.focus({ preventScroll: false });
  row.scrollIntoView({ block: 'nearest' });
}

/** Selecciona desde el ancla hasta esta fila (Mayús+clic, Mayús+flechas). */
function selectRange(w: Win, list: HTMLElement, row: HTMLElement, add = false): void {
  const rows = nickRows(list);
  const from = rows.findIndex((r) => key(r.dataset.nick ?? '') === key(w.anchor ?? ''));
  const to = rows.indexOf(row);
  const [a, z] = from < 0 ? [to, to] : [Math.min(from, to), Math.max(from, to)];
  if (!add) w.sel.clear();
  for (const r of rows.slice(a, z + 1)) w.sel.add(key(r.dataset.nick ?? ''));
  if (from < 0) w.anchor = row.dataset.nick;
}

function selectOnly(w: Win, nick: string): void {
  w.sel = new Set([key(nick)]);
  w.anchor = nick;
  w.cursor = nick;
}

/** Nicks seleccionados en el orden de la lista. */
function selectedNicks(w: Win): string[] {
  const b = getBuffer(w.sid, w.name);
  return (b?.nicks ?? []).filter((n) => w.sel.has(key(n.nick))).map((n) => n.nick);
}

const nickTypeahead = { text: '', at: 0 };

/**
 * Lista de usuarios como listbox de selección múltiple: un clic selecciona; Ctrl+clic suma o quita; Mayús+clic
 * selecciona un tramo; doble clic o Intro abren el privado. Con el teclado: ↑/↓, Inicio/Fin, RePág/AvPág,
 * escribir las primeras letras, Mayús+flechas para ampliar, Ctrl+flechas para moverse sin cambiar la selección,
 * Ctrl+Espacio para sumar o quitar y Ctrl+A para todos. Mayús+F10 o la tecla Menú abren el menú de la selección.
 */
function wireNickList(w: Win, list: HTMLElement): void {
  const rowOf = (t: EventTarget | null) => (t as HTMLElement | null)?.closest<HTMLElement>('.nick-row[role=option]') ?? null;
  list.addEventListener('mousedown', (e) => {
    if (e.shiftKey) e.preventDefault(); // sin seleccionar texto con Mayús+clic
  });
  list.addEventListener('click', (e) => {
    const row = rowOf(e.target);
    if (!row) return;
    const nick = row.dataset.nick ?? '';
    if (e.shiftKey) selectRange(w, list, row, e.ctrlKey || e.metaKey);
    else if (e.ctrlKey || e.metaKey) {
      const k = key(nick);
      if (w.sel.has(k)) w.sel.delete(k);
      else w.sel.add(k);
      w.anchor = nick;
    } else selectOnly(w, nick);
    focusNick(w, list, row);
  });
  list.addEventListener('dblclick', (e) => {
    const row = rowOf(e.target);
    if (row && !e.ctrlKey && !e.shiftKey) openQuery(w.sid, row.dataset.nick ?? '');
  });
  list.addEventListener('contextmenu', (e) => {
    const row = rowOf(e.target);
    if (!row) return;
    e.preventDefault();
    const nick = row.dataset.nick ?? '';
    // Sobre una fila de la selección, el menú actúa sobre toda ella; si no, solo sobre ese nick.
    if (!w.sel.has(key(nick))) selectOnly(w, nick);
    w.cursor = nick;
    paintSelection(w, list);
    if (e.button === 2) row.focus({ preventScroll: true });
    const many = selectedNicks(w);
    // A la izquierda de la lista, a la altura de la fila: no tapa ni la fila ni a los demás usuarios.
    const lr = list.getBoundingClientRect();
    const rr = row.getBoundingClientRect();
    const anchor = new DOMRect(lr.left, rr.top, lr.width, rr.height);
    void nickMenu(e.clientX, e.clientY, many.length > 1 ? many : [nick], w.sid, w.name, menuFrom(e, { side: 'left', opener: row, anchor }));
  });
  list.addEventListener('keydown', (e) => {
    const row = rowOf(e.target);
    if (!row || e.altKey || e.metaKey) return;
    const rows = nickRows(list);
    const i = rows.indexOf(row);
    const go = (n: number) => {
      const to = rows[Math.max(0, Math.min(rows.length - 1, n))];
      if (!to) return;
      e.preventDefault();
      if (e.shiftKey) selectRange(w, list, to);
      else if (!e.ctrlKey) selectOnly(w, to.dataset.nick ?? '');
      focusNick(w, list, to);
    };
    switch (e.key) {
      case 'ArrowDown': return go(i + 1);
      case 'ArrowUp': return go(i - 1);
      case 'Home': return go(0);
      case 'End': return go(rows.length - 1);
      case 'PageDown': return go(i + 10);
      case 'PageUp': return go(i - 10);
      case 'Enter':
        if (e.ctrlKey || e.shiftKey) return;
        e.preventDefault();
        return openQuery(w.sid, row.dataset.nick ?? '');
      case ' ': {
        e.preventDefault();
        const nick = row.dataset.nick ?? '';
        if (e.ctrlKey) {
          const k = key(nick);
          if (w.sel.has(k)) w.sel.delete(k);
          else w.sel.add(k);
          w.anchor = nick;
        } else if (e.shiftKey) selectRange(w, list, row);
        else selectOnly(w, nick);
        return focusNick(w, list, row);
      }
    }
    if (e.ctrlKey && !e.shiftKey && e.key.toLowerCase() === 'a') {
      e.preventDefault();
      w.sel = new Set(rows.map((r) => key(r.dataset.nick ?? '')));
      paintSelection(w, list);
      return;
    }
    // Escribir las primeras letras de un nick lleva a él (sin contar el prefijo @, +…).
    if (e.key.length === 1 && !e.ctrlKey && /\S/.test(e.key)) {
      const now = performance.now();
      nickTypeahead.text = now - nickTypeahead.at > 500 ? e.key.toLowerCase() : nickTypeahead.text + e.key.toLowerCase();
      nickTypeahead.at = now;
      const t = nickTypeahead.text;
      const same = [...t].every((c) => c === t[0]);
      const needle = same ? t[0] : t;
      const order = [...rows.slice(i + (same || t.length === 1 ? 1 : 0)), ...rows.slice(0, i + (same || t.length === 1 ? 1 : 0))];
      const hit = order.find((r) => (r.dataset.nick ?? '').toLowerCase().startsWith(needle));
      if (hit) {
        e.preventDefault();
        selectOnly(w, hit.dataset.nick ?? '');
        focusNick(w, list, hit);
      }
    }
  });
}

interface ScriptMenuEntry {
  label: string;
  id?: string;
  separator?: boolean;
  children?: ScriptMenuEntry[];
}

/** Convierte los popups de los scripts en elementos de menú; los submenús se muestran sangrados bajo su título. */
async function scriptItems(nick?: string): Promise<MenuItem[]> {
  const { sid, buffer } = st.active;
  let entries: ScriptMenuEntry[] = [];
  try {
    entries = await window.onda.invoke<ScriptMenuEntry[]>('menu:get', sid, buffer, nick);
  } catch {
    return [];
  }
  const walk = (list: ScriptMenuEntry[]): MenuItem[] => {
    const out: MenuItem[] = [];
    for (const e of list) {
      if (e.separator) out.push(null);
      else if (e.children) out.push([e.label, walk(e.children)]);
      else if (e.id) out.push([e.label, () => window.onda.invoke('menu:run', e.id, sid, buffer, nick)]);
    }
    return out;
  };
  return walk(entries);
}

/** Ejecuta un comando como si se escribiera en una ventana concreta (no necesariamente la activa). */
function runIn(sid: string, buffer: string, text: string): void {
  void window.onda.invoke('input', sid, buffer, text);
}

/** Abre (o trae al frente) la conversación privada con un nick. */
function openQuery(sid: string, nick: string): void {
  runIn(sid, getBuffer(sid, st.active.buffer) ? st.active.buffer : STATUS, `/query ${nick}`);
}

const isIgnored = (nick: string) => st.settings.ignore.some((m) => key(m) === key(nick));
const isNotified = (nick: string) => (st.settings.notify ?? []).some((m) => key(m) === key(nick));

/** Qué modos admite la red: media op (h en PREFIX) y silenciar (+q como lista en CHANMODES, no como prefijo). */
function netModes(sid: string): { halfop: boolean; quiet: boolean } {
  const info = sessions.get(sid)?.info;
  const pfx = parsePrefix(info?.prefix);
  const lists = (info?.chanmodes ?? 'beI').split(',')[0] ?? '';
  return { halfop: pfx.modes.includes('h'), quiet: lists.includes('q') && !pfx.modes.includes('q') };
}

/**
 * Menú de uno o varios nicks (lista de usuarios o conversación). El árbol sale de nickmenu.ts según la
 * situación; aquí se reúnen los datos (prefijos, máquina, vetos, servicios) y se ejecutan las acciones.
 */
async function nickMenu(x: number, y: number, who: string | string[], sid = st.active.sid, buffer = st.active.buffer, opts: MenuOptions = {}): Promise<void> {
  const b = getBuffer(sid, buffer);
  const s = sessions.get(sid);
  // Con varios, tú no cuentas (no te vas a expulsar ni ignorar); si solo quedas tú y otro, es el menú de uno.
  let names = Array.isArray(who) ? who : [who];
  if (names.length > 1) names = names.filter((n) => key(n) !== key(s?.info.nick ?? ''));
  if (!names.length) names = [s?.info.nick ?? ''];
  const nick = names[0] ?? '';
  const chan = b?.type === 'channel' ? b.name : '';
  const me = s?.info.nick ?? '';
  const prefixOf = (n: string) => b?.nicks.find((x) => key(x.nick) === key(n))?.prefix ?? '';
  const targets: NickTarget[] = names.map((n) => ({ nick: n, prefix: prefixOf(n) }));
  const single = names.length === 1;
  const [extra, info] = await Promise.all([
    single ? scriptItems(nick) : Promise.resolve([] as MenuItem[]),
    single && s && sid !== LOCAL
      ? window.onda.invoke<NickInfo>('nick:info', sid, chan, nick).catch(() => undefined)
      : Promise.resolve(undefined),
  ]);
  const here = (text: string) => runIn(sid, buffer, text);
  const isMe = single && key(nick) === key(me);
  const askOp = chan && s?.info.state === 'connected'
    ? serviceCommand(sid, 'channel', /^darme op\b/i, { chan }, (c) => runIn(sid, buffer, c))
    : undefined;
  const userBot = serviceBot(sid, 'user');
  const accountBot = serviceBot(sid, 'server');
  const modes = netModes(sid);
  const ask = (title: string, fields: AskField[], ok: string, then: (v: string[]) => void) =>
    void askFields(title, fields, { ok }).then((v) => v && then(v));
  const kickReason = st.settings.kickReason ?? '';

  const run = (id: string, list: string[], e?: MouseEvent | KeyboardEvent): void => {
    const one = list[0] ?? nick;
    const many = list.join(',');
    const who2 = list.length === 1 ? one : `${list.length} usuarios`;
    if (id.startsWith('ctcp:')) return here(`/ctcp ${one} ${id.slice(5)}`);
    switch (id) {
      case 'query': return openQuery(sid, one);
      case 'whois': return here(`/whois ${one}`);
      case 'whoisFull': return here(`/whois ${one} ${one}`);
      case 'whowas': return here(`/whowas ${one}`);
      case 'mention': return mention(winOf(sid, buffer), one);
      case 'copy': return copyText(list.join(' '), list.length === 1 ? `Copiado el nick ${one}` : `Copiados ${list.length} nicks`);
      case 'ignore': return toggleIgnore(sid, buffer, list);
      case 'notify': return toggleNotify(sid, buffer, one);
      case 'op': case 'deop': case 'voice': case 'devoice': case 'halfop': case 'dehalfop':
        if (list.length > 1) announce(`Pedido al servidor: ${MODE_WORDS[id]} a ${spokenList(list)}`);
        return here(`/${id} ${chan} ${list.join(' ')}`);
      case 'kick': {
        const done = (r = '') => {
          if (list.length > 1) announce(`Pedido al servidor: expulsar a ${spokenList(list)}`);
          here(`/kick ${chan} ${many}${r.trim() ? ` ${r.trim()}` : ''}`);
        };
        // Mayús+clic: sin preguntar, con el motivo de Ajustes.
        if (e?.shiftKey) return done();
        return ask(`Expulsar a ${who2} de ${chan}`, [{ label: 'Motivo', value: kickReason || 'Expulsado', placeholder: 'sin motivo' }], 'Expulsar', ([r]) => done(r));
      }
      case 'kickban': {
        const done = (r = '') => {
          if (list.length > 1) announce(`Pedido al servidor: vetar y expulsar a ${spokenList(list)}`);
          here(`/kb ${chan} ${many}${r.trim() ? ` ${r.trim()}` : ''}`);
        };
        if (e?.shiftKey) return done();
        return ask(`Vetar y expulsar a ${who2} de ${chan}`, [{ label: 'Motivo', value: kickReason || 'Vetado' }], 'Vetar y expulsar', ([r]) => done(r));
      }
      case 'kickBare': return here(`/quote KICK ${chan} ${one}`);
      case 'banHost': return here(`/ban ${chan} ${info?.masks[2] ?? `${one}!*@*`}`);
      case 'banNick': return here(`/ban ${chan} ${one}!*@*`);
      case 'banAsk': {
        const masks = info?.masks ?? [`${one}!*@*`];
        return ask(`Vetar a ${one} en ${chan}`, [{ label: 'Máscara', value: masks[2] ?? masks[0], required: true, options: [...new Set([...masks, `${one}!*@*`])] }],
          'Vetar', ([m]) => m?.trim() && here(`/ban ${chan} ${m.trim()}`));
      }
      case 'unban': return here(`/ub ${chan} ${(info?.bans.length ? info.bans : [one]).join(' ')}`);
      case 'quiet': return here(`/mode ${chan} +q ${info?.masks[2] ?? `${one}!*@*`}`);
      case 'banList': return runAction('banList');
      case 'askOp': return askOp?.run();
      case 'invite':
        return ask(`Invitar a ${one}`, [{ label: 'Canal', value: chan || '#', required: true }], 'Invitar', ([c]) => here(`/invite ${one} ${c}`));
      case 'dccSend': return void window.onda.invoke('dcc:send', sid, one);
      case 'dccSendPassive': return void window.onda.invoke('dcc:send', sid, one, true);
      case 'dccChat': return void window.onda.invoke('dcc:chat', sid, one);
      case 'kill':
        return ask(`Desconectar a ${one} de la red`, [{ label: 'Motivo', value: 'Desconectado' }], 'Desconectarle',
          ([r]) => here(`/quote KILL ${one} :${r || 'Desconectado'}`));
      case 'kline':
        return ask(`Vetar a ${one} en toda la red`, [
          { label: 'Duración (30m, 2h, 1d… vacío = para siempre)', value: '1d' },
          { label: 'Motivo', value: 'Vetado' },
        ], 'Vetarle en la red', ([d, r]) => here(`/netban ${one} ${d?.trim() ?? ''} ${r}`.replace(/  +/g, ' ')));
      case 'nick': return nickDialog();
      case 'away': return toggleAway();
    }
  };

  const ctx = {
    run,
    targets,
    me,
    chan: chan ? { name: chan, myPrefix: prefixOf(me), halfop: modes.halfop, quiet: modes.quiet, bans: info?.bans ?? [] } : undefined,
    userhost: info?.userhost,
    masks: info?.masks,
    ignored: names.every(isIgnored),
    notify: isNotified(nick),
    away: !!s?.info.away,
    ircop: isIrcop(s),
    askOp: askOp?.bot,
    services: chan && userBot && profileFor(sid).user.trim() && !isMe
      ? { bot: userBot, items: () => serviceItems(sid, 'user', { chan, nick }, (c) => runIn(sid, buffer, c)) }
      : undefined,
    account: isMe && s?.info.state === 'connected' && accountBot && profileFor(sid).server.trim()
      ? { bot: accountBot, items: () => serviceItems(sid, 'server', {}, (c) => runIn(sid, STATUS, c)) }
      : undefined,
    scripts: extra,
  };
  showMenu(x, y, nickMenuItems(ctx), { label: nickMenuLabel(ctx), ...opts });
}

// ------------------------------------------------- avisos (región role=status de la barra de estado)

let liveTimer = 0;
/** Anuncia algo al lector de pantalla (y lo muestra un rato en la barra de estado): copiar, ignorar, op en bloque… */
function announce(text: string): void {
  const live = $('sb-live');
  window.clearTimeout(liveTimer);
  live.textContent = '';
  // Vaciar y volver a escribir: así se anuncia aunque el texto se repita.
  window.setTimeout(() => {
    live.textContent = text;
    liveTimer = window.setTimeout(() => (live.textContent = ''), 8000);
  }, 50);
}

function copyText(text: string, said: string): void {
  if (!text) return;
  void window.onda.invoke('clipboard:write', text).then(() => announce(said));
}

const MODE_WORDS: Record<string, string> = {
  op: 'dar op', deop: 'quitar op', voice: 'dar voz', devoice: 'quitar voz', halfop: 'dar media op', dehalfop: 'quitar media op',
};

/** «ana, luis y pepe». */
function spokenList(list: string[]): string {
  return list.length < 2 ? list.join('') : `${list.slice(0, -1).join(', ')} y ${list[list.length - 1]}`;
}

/** Ignorar (casilla): si ya están todos ignorados, se deja de ignorarlos; si no, se ignora a los que falten. */
function toggleIgnore(sid: string, buffer: string, list: string[]): void {
  const all = list.every(isIgnored);
  for (const n of list) if (all || !isIgnored(n)) runIn(sid, buffer, `/${all ? 'unignore' : 'ignore'} ${n}`);
  const who = list.length === 1 ? list[0] : `los ${list.length}`;
  announce(all
    ? `Ya no ignoras a ${who}.`
    : `Has ignorado a ${who}. Para deshacerlo, desmarca «Ignorar» en ${list.length === 1 ? 'su' : 'el'} menú.`);
}

function toggleNotify(sid: string, buffer: string, nick: string): void {
  const on = isNotified(nick);
  runIn(sid, buffer, `/notify ${on ? '-r ' : ''}${nick}`);
  announce(on ? `Ya no te aviso de ${nick}.` : `Te avisaré cuando ${nick} entre o salga.`);
}

// ------------------------------------------------- menús de las ventanas

/** ¿Se puede cerrar esta pestaña? La consola de Onda no. */
const closable = (sid: string, b: BufferState) => !(sid === LOCAL && b.type !== 'custom');

function closeLabel(b: BufferState): string {
  return b.type === 'status' ? 'Desconectar y cerrar' : b.type === 'channel' ? 'Salir del canal' : 'Cerrar';
}

/** Cierra una pestaña: sale del canal, cierra el privado o, en la de un servidor, desconecta (tras confirmarlo). */
async function closeTab(sid: string, b: BufferState): Promise<void> {
  if (!closable(sid, b)) return;
  const s = sessions.get(sid);
  if (b.type === 'status' && s && s.info.state !== 'disconnected') {
    const chans = [...s.buffers.values()].filter((x) => x.type === 'channel').length;
    const ok = await confirmAsk(`Desconectar de ${netName(s)}`, `${chans ? `Saldrás de ${chans === 1 ? 'un canal' : `${chans} canales`} y se` : 'Se'} cerrarán todas sus ventanas.`, 'Desconectar y cerrar');
    if (!ok) return;
  }
  void window.onda.invoke('closeBuffer', sid, b.name);
}

/** La × de las pestañas del árbol y de la barra de ventanas (con el teclado: Supr o su menú). */
function closeX(sid: string, b: BufferState): HTMLElement | null {
  if (!closable(sid, b)) return null;
  const x = el('span', 'tab-x', '×');
  x.title = closeLabel(b);
  x.setAttribute('aria-hidden', 'true');
  x.addEventListener('click', (e) => {
    e.stopPropagation();
    void closeTab(sid, b);
  });
  x.addEventListener('pointerdown', (e) => e.stopPropagation());
  return x;
}

/** Estado de una ventana para sus menús (winmenu.ts): el submenú de la ventana, el de su pestaña… */
function winContext(sid: string, b: BufferState): WinMenuContext {
  const s = sessions.get(sid);
  const kind: WinMenuContext['kind'] = sid === LOCAL && b.type === 'status' ? 'console' : b.type;
  const net = s && sid !== LOCAL ? netName(s) : undefined;
  const connected = s?.info.state === 'connected';
  const me = key(s?.info.nick ?? '');
  const ctx: WinMenuContext = {
    run: winRun(sid, b),
    kind,
    name: b.type === 'status' ? (sid === LOCAL ? 'Consola' : net ?? b.name) : b.name,
    network: net,
    unread: b.unread,
    others: s ? [...s.buffers.values()].filter((x) => x !== b && x.type !== 'status').length : 0,
  };
  if (kind === 'channel') {
    const chanBot = serviceBot(sid, 'channel');
    ctx.chan = {
      joinParts: st.settings.joinPartsByChannel?.[chanKey(sid, b.name)] ?? null,
      lastBan: b.lastBan,
      op: canModerate(b.nicks.find((n) => key(n.nick) === me)?.prefix ?? ''),
      services: connected && chanBot && profileFor(sid).channel.trim()
        ? { bot: chanBot, items: () => serviceItems(sid, 'channel', { chan: b.name }, (c) => runIn(sid, b.name, c)) }
        : undefined,
    };
  } else if (kind === 'query') {
    const bot = serviceBot(sid, 'query');
    ctx.query = {
      ignored: isIgnored(b.name),
      notify: isNotified(b.name),
      services: connected && bot && profileFor(sid).user.trim()
        ? { bot, items: () => serviceItems(sid, 'user', { nick: b.name }, (c) => runIn(sid, b.name, c)) }
        : undefined,
    };
  } else if (kind === 'status' && s) {
    const bot = serviceBot(sid, 'server');
    ctx.status = {
      state: s.info.state === 'local' ? 'disconnected' : s.info.state,
      account: connected && bot && profileFor(sid).server.trim()
        ? { bot, items: () => serviceItems(sid, 'server', {}, (c) => runIn(sid, STATUS, c)) }
        : undefined,
    };
  }
  return ctx;
}

/** Ejecuta una acción del menú de una ventana sobre esa ventana (no necesariamente la activa). */
function winRun(sid: string, b: BufferState): WinMenuContext['run'] {
  const here = (text: string) => runIn(sid, b.name, text);
  const s = () => sessions.get(sid);
  return (id, arg) => {
    switch (id) {
      // canal
      case 'chanCentral': return void openChanCentral(sid, b.name);
      case 'topic': return void editTopic(sid, b.name);
      case 'banList': return void openBanList(sid, b.name);
      case 'unbanLast': return here(`/ub ${b.name}`);
      case 'invite': return inviteDialog(sid, b.name);
      case 'chanJoinParts':
        setChannelJoinParts(sid, b.name, (arg || null) as JoinPartMode | null);
        return renderLog(winOf(sid, b.name));
      case 'cycle': return here(`/cycle ${b.name}`);
      // privado
      case 'whois': return here(`/whois ${b.name}`);
      case 'ignore': return toggleIgnore(sid, b.name, [b.name]);
      case 'notify': return toggleNotify(sid, b.name, b.name);
      case 'inviteTo': return inviteToDialog(sid, b.name);
      case 'dccSend': return void window.onda.invoke('dcc:send', sid, b.name);
      case 'dccChat': return void window.onda.invoke('dcc:chat', sid, b.name);
      case 'ctcp': return here(`/ctcp ${b.name} ${arg}`);
      // servidor
      case 'join': return void askJoin(sid, b.name);
      case 'chanList':
        activate(sid, b.name, false);
        return runAction('chanList');
      case 'motd': return here('/motd');
      case 'reconnect': case 'connect': return runIn(sid, STATUS, '/reconnect');
      case 'disconnect': return void disconnectNet(s());
      // comunes
      case 'find':
        activate(sid, b.name, false);
        return openFind();
      case 'copyAll': {
        const rows = [...(winOf(sid, b.name)?.log.querySelectorAll<HTMLElement>('.row') ?? [])].map((r) => r.dataset.plain ?? '').filter(Boolean);
        return copyText(rows.join('\n'), `Copiada la conversación (${rows.length} ${rows.length === 1 ? 'línea' : 'líneas'})`);
      }
      case 'clear': return here('/clear');
      case 'markRead':
        b.unread = 0;
        b.highlight = false;
        return renderTree();
      case 'closeOthers': return void closeOthers(sid, b);
      case 'close': return void closeTab(sid, b);
    }
  };
}

/** «Cerrar las demás pestañas de X»: sale de los otros canales y cierra los otros privados de esa red (pregunta antes). */
async function closeOthers(sid: string, keep: BufferState): Promise<void> {
  const s = sessions.get(sid);
  if (!s) return;
  const rest = [...s.buffers.values()].filter((x) => x !== keep && x.type !== 'status');
  if (!rest.length) return;
  const chans = rest.filter((x) => x.type === 'channel').length;
  const others = rest.length - chans;
  const what = [chans && `saldrás de ${chans === 1 ? 'un canal' : `${chans} canales`}`, others && `cerrarás ${others === 1 ? 'una ventana' : `${others} ventanas`}`].filter(Boolean).join(' y ');
  if (!(await confirmAsk(`Cerrar las demás pestañas de ${netName(s)}`, `En ${netName(s)} ${what}.`, 'Cerrar'))) return;
  for (const x of rest) void window.onda.invoke('closeBuffer', sid, x.name);
}

/** Menú del tema de la cabecera (§4.7): copiar, cambiar, modos y los temas anteriores. */
async function topicMenu(sid: string, channel: string, x: number, y: number, opts: MenuOptions): Promise<void> {
  const b = getBuffer(sid, channel);
  if (!b) return;
  const topic = stripFormatting(b.topic);
  const me = key(sessions.get(sid)?.info.nick ?? '');
  const op = canModerate(b.nicks.find((n) => key(n.nick) === me)?.prefix ?? '');
  // Con +t, sin @ no se puede cambiar el tema.
  const info = op ? null : await window.onda.invoke<{ modes: Record<string, string> } | null>('chan:info', sid, channel).catch(() => null);
  const locked = !op && info && 't' in info.modes ? `Necesitas @ en ${channel}` : undefined;
  const winRunner = winRun(sid, b);
  const run = (id: string, arg?: string) => {
    if (id === 'copyTopic') return copyText(topic, 'Copiado el tema');
    if (id === 'setTopic') return runIn(sid, channel, `/topic ${channel} ${arg ?? ''}`);
    return winRunner(id, arg);
  };
  showMenu(x, y, topicMenuItems({ run, channel, topic, history: topicHistory(sid, channel, b.topic).slice(0, 5).map(stripFormatting), locked }), opts);
}

let findQuery = '';

function matchesFind(line: Line): boolean {
  return !findQuery || `${line.nick ?? ''} ${stripFormatting(line.text)}`.toLowerCase().includes(findQuery);
}

// Filtro de entradas, salidas y desconexiones en los canales
function chanKey(sid: string, channel: string): string {
  return `${key(sessions.get(sid)?.info.name ?? '')}|${key(channel)}`;
}

function joinPartMode(sid: string, channel: string): JoinPartMode {
  return st.settings.joinPartsByChannel?.[chanKey(sid, channel)] ?? st.settings.joinParts ?? 'all';
}

/** Entradas y salidas que no se ven según el filtro del canal (siguen en los registros). */
function hiddenLine(sid: string, b: BufferState, line: Line): boolean {
  if (!line.noise || b.type !== 'channel') return false;
  const mode = joinPartMode(sid, b.name);
  return mode === 'none' || (mode === 'talkers' && !line.talker);
}

function setChannelJoinParts(sid: string, channel: string, mode: JoinPartMode | null): void {
  const map = { ...(st.settings.joinPartsByChannel ?? {}) };
  if (mode) map[chanKey(sid, channel)] = mode;
  else delete map[chanKey(sid, channel)];
  st.settings = { ...st.settings, joinPartsByChannel: map };
  void window.onda.invoke('settings:update', { joinPartsByChannel: map });
}

function lineRow(b: BufferState, line: Line): HTMLElement {
  const row = el('div', `row ${line.kind}`);
  if (findQuery && matchesFind(line)) row.classList.add('match');
  // En un privado todo va dirigido a ti: el resaltado de mención no aporta nada y solo recarga la vista.
  if (line.highlight && b.type !== 'query') row.classList.add('highlight');
  if (line.self) row.classList.add('self');
  if (line.history) row.classList.add('history');
  const d = new Date(line.time);
  const time = el('span', 'time', `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`);
  time.title = d.toLocaleString();
  row.append(time);
  if (line.nick && (line.kind === 'msg' || line.kind === 'notice')) {
    const relay = splitRelay(line.nick);
    if (!line.self) row.dataset.nick = relay.name; // «Mencionar a ana» en el clic derecho de la línea
    const nick = el('span', 'nick', (line.prefix ?? '') + relay.name);
    nick.style.color = nickColor(line.nick);
    if (relay.network) {
      nick.classList.add('relayed');
      nick.title = `${relay.name}, desde ${relay.network}`;
      const tag = el('span', 'net-tag', relay.network);
      tag.dataset.net = relay.network.toLowerCase();
      nick.append(tag);
    } else {
      nick.title = `${line.nick} · doble clic: conversación privada · Mayús+clic: mencionar · clic derecho: acciones`;
      // Mayús+clic: mencionar (pone «ana: » al principio de la caja sin borrar el borrador).
      nick.addEventListener('click', (e) => {
        if (!e.shiftKey || e.ctrlKey || e.altKey) return;
        e.preventDefault();
        window.getSelection()?.removeAllRanges();
        mention(winOf(st.active.sid, st.active.buffer), line.nick!);
      });
      nick.addEventListener('dblclick', (e) => {
        e.stopPropagation();
        openQuery(st.active.sid, line.nick!);
      });
      nick.addEventListener('contextmenu', (e) => {
        e.preventDefault();
        e.stopPropagation();
        void nickMenu(e.clientX, e.clientY, line.nick!, st.active.sid, st.active.buffer, menuFrom(e));
      });
    }
    row.append(nick);
  }
  const body = el('span', 'body');
  if (line.kind === 'action') body.append(`* ${splitRelay(line.nick ?? '').name} `);
  else if (line.kind !== 'msg' && line.kind !== 'notice' && line.kind !== 'echo') body.append('· ');
  appendFormatted(body, line.text);
  if (line.detail) body.title = `${line.nick ?? ''} (${line.detail})`;
  if (line.msgid) {
    row.dataset.msgid = line.msgid;
    for (const r of b.reactions.get(line.msgid) ?? []) body.append(el('span', 'react', r));
  }
  row.append(body);
  // Texto de la línea tal como se copia al portapapeles: [hora] <nick> mensaje
  const hhmm = `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`;
  const plain = stripFormatting(line.text);
  row.dataset.plain =
    line.kind === 'msg' ? `[${hhmm}] <${line.nick ?? ''}> ${plain}`
    : line.kind === 'notice' ? `[${hhmm}] -${line.nick ?? ''}- ${plain}`
    : line.kind === 'action' ? `[${hhmm}] * ${line.nick ?? ''} ${plain}`
    : `[${hhmm}] ${line.kind === 'echo' ? '' : '* '}${plain}`;
  return row;
}

function renderLog(w: Win | undefined = winOf(st.active.sid, st.active.buffer)): void {
  if (!w) return;
  const b = getBuffer(w.sid, w.name);
  w.log.replaceChildren();
  if (!b) return;
  if (!b.lines.length) w.log.append(el('div', 'empty', 'Aún no hay mensajes aquí.'));
  const frag = document.createDocumentFragment();
  for (const l of b.lines) if (!hiddenLine(w.sid, b, l)) frag.append(lineRow(b, l));
  w.log.append(frag);
  w.log.scrollTop = w.log.scrollHeight;
}

function renderTyping(w: Win | undefined = winOf(st.active.sid, st.active.buffer)): void {
  if (!w) return;
  const b = getBuffer(w.sid, w.name);
  const names = b ? [...b.typing.keys()] : [];
  w.typing.textContent = !names.length
    ? ''
    : names.length === 1
      ? `${names[0]} está escribiendo…`
      : names.length <= 3
        ? `${names.join(', ')} están escribiendo…`
        : 'Varias personas están escribiendo…';
}

function applySettings(): void {
  document.documentElement.dataset.theme = st.settings.theme;
  document.documentElement.dataset.layout = st.settings.layout;
  document.documentElement.style.setProperty('--size', st.settings.fontSize + 'px');
  desktop.classList.toggle('no-times', !st.settings.showTimestamps);
}

// ----------------------------------------------------------------- eventos

function onUi(ev: UiEvent): void {
  switch (ev.type) {
    case 'session': {
      const before = sessions.get(ev.sid)?.info;
      const { type: _type, ...info } = ev;
      ensureSession(info);
      renderStatus();
      renderNotify();
      // Un cambio que solo afecta al lag no necesita redibujar nada más.
      if (before && before.state === ev.state && before.nick === ev.nick && before.name === ev.name && before.network === ev.network) break;
      renderTree();
      for (const w of wins.values()) if (w.sid === ev.sid) renderHeader(w);
      break;
    }
    case 'session:remove':
      for (const w of [...wins.values()]) if (w.sid === ev.sid) removeWin(w.sid, w.name);
      sessions.delete(ev.sid);
      if (st.active.sid === ev.sid) activateAfterClose(previousWindow(ev.sid, STATUS));
      else renderTree();
      break;
    case 'buffer:add':
      ensureWin(ev.sid, getBuffer(ev.sid, ev.buffer, ev.bufferType)!);
      renderTree();
      if (ev.bufferType === 'channel') {
        rememberChannel(ev.buffer);
        if (listSid === ev.sid && dialog('dlg-list').open) renderChanList(); // marca ✓ el canal en la lista
      }
      break;
    case 'buffer:remove':
      removeWin(ev.sid, ev.buffer);
      sessions.get(ev.sid)?.buffers.delete(key(ev.buffer));
      // Al salir de un canal o cerrar un privado (desde el menú, Ctrl+W, la × o /part), vuelve a la ventana anterior.
      if (isActive(ev.sid, ev.buffer)) activateAfterClose(previousWindow(ev.sid, ev.buffer));
      else renderTree();
      if (listSid === ev.sid && dialog('dlg-list').open) renderChanList();
      break;
    case 'buffer:clear': {
      const b = getBuffer(ev.sid, ev.buffer);
      if (b) b.lines = [];
      renderLog(winOf(ev.sid, ev.buffer));
      break;
    }
    case 'activate':
      activate(ev.sid, ev.buffer);
      break;
    case 'line': {
      const b = getBuffer(ev.sid, ev.buffer) ?? getBuffer(ev.sid, STATUS) ?? getBuffer(LOCAL, STATUS)!;
      const sid = getBuffer(ev.sid, ev.buffer) || getBuffer(ev.sid, STATUS) ? ev.sid : LOCAL;
      b.lines.push(ev.line);
      // Quien escribe a través de un puente no figura en la lista del canal: se le añade aparte.
      if (ev.line.nick && b.type === 'channel') {
        const relay = splitRelay(ev.line.nick);
        if (relay.network && b.relayed.get(relay.name) !== relay.network) {
          b.relayed.set(relay.name, relay.network);
          renderNicks(winOf(sid, b.name));
        }
      }
      if (b.lines.length > MAX_LINES) b.lines.splice(0, b.lines.length - MAX_LINES);
      const lw = winOf(sid, b.name);
      if (lw && !hiddenLine(sid, b, ev.line)) {
        const wl = lw.log;
        const atBottom = wl.scrollHeight - wl.scrollTop - wl.clientHeight < 60;
        wl.querySelector('.empty')?.remove();
        wl.append(lineRow(b, ev.line));
        while (wl.childElementCount > MAX_LINES) wl.firstElementChild!.remove();
        if (findQuery && isActive(sid, b.name)) $('find-count').textContent = `${b.lines.filter(matchesFind).length} coincidencias`;
        if (atBottom || ev.line.self) wl.scrollTop = wl.scrollHeight;
      }
      if (countsAsUnread(ev.line) && (!isActive(sid, b.name) || !document.hasFocus())) {
        if (!isActive(sid, b.name)) {
          b.unread++;
          if (ev.line.highlight) {
            b.highlight = true;
            lastNote = { sid, buffer: b.name, text: `${ev.line.nick ?? ''} en ${b.type === 'query' ? 'privado' : b.name}: ${stripFormatting(ev.line.text).slice(0, 80)}` };
            renderStatus();
          }
          renderTree();
        }
        if (ev.line.highlight && st.settings.notifications && typeof Notification !== 'undefined' && Notification.permission === 'granted') {
          const n = new Notification(`${ev.line.nick ?? ''} en ${b.name}`, { body: stripFormatting(ev.line.text).slice(0, 200), silent: false });
          n.onclick = () => {
            window.focus();
            activate(sid, b.name);
          };
        }
      }
      break;
    }
    case 'nicks': {
      const b = getBuffer(ev.sid, ev.buffer);
      if (b) b.nicks = ev.nicks;
      renderNicks(winOf(ev.sid, ev.buffer));
      renderHeader(winOf(ev.sid, ev.buffer));
      if (isActive(ev.sid, ev.buffer)) renderToolbar(); // Modos y Vetos, en gris sin @
      break;
    }
    case 'topic': {
      const b = getBuffer(ev.sid, ev.buffer);
      if (b) b.topic = ev.topic;
      rememberTopic(ev.sid, ev.buffer, ev.topic);
      renderHeader(winOf(ev.sid, ev.buffer));
      break;
    }
    case 'typing': {
      const b = getBuffer(ev.sid, ev.buffer);
      if (!b) break;
      window.clearTimeout(b.typing.get(ev.nick));
      b.typing.delete(ev.nick);
      if (ev.state === 'active' || ev.state === 'paused') {
        b.typing.set(ev.nick, window.setTimeout(() => {
          b.typing.delete(ev.nick);
          renderTyping(winOf(ev.sid, ev.buffer));
        }, ev.state === 'active' ? 6000 : 30000));
      }
      renderTyping(winOf(ev.sid, ev.buffer));
      break;
    }
    case 'react': {
      const b = getBuffer(ev.sid, ev.buffer);
      if (!b || !ev.msgid) break;
      const list = b.reactions.get(ev.msgid) ?? [];
      list.push(ev.emoji);
      b.reactions.set(ev.msgid, list);
      const rw = winOf(ev.sid, ev.buffer);
      if (rw) {
        const row = [...rw.log.querySelectorAll<HTMLElement>('.row')].find((r) => r.dataset.msgid === ev.msgid);
        row?.querySelector('.body')?.append(el('span', 'react', ev.emoji));
      }
      break;
    }
    case 'dialog':
      syncDialog(ev.name, ev.view);
      break;
    case 'lastban': {
      const b = getBuffer(ev.sid, ev.channel);
      if (b) b.lastBan = ev.mask ?? undefined;
      break;
    }
    case 'chanlist:open':
      openChanList(ev.sid, true);
      break;
    case 'chanlist':
      chanLists.set(ev.sid, ev.channels);
      if (listSid === ev.sid) renderChanList();
      break;
    case 'chanlist:progress':
      chanListProgress(ev.sid, ev.count);
      break;
    case 'chanlist:error':
      chanListError(ev.sid, ev.text);
      break;
    case 'chanlist:wait':
      chanListWait(ev.sid, ev.seconds, ev.need);
      break;
    case 'chancentral:open':
      openChanCentral(ev.sid, ev.channel);
      break;
    case 'chanmodes':
    case 'modelist':
      chanCentralEvent(ev);
      break;
    case 'dcc':
      dccs.set(ev.dcc.id, ev.dcc);
      renderDcc();
      break;
    case 'scripts':
      if ($<HTMLDialogElement>('dlg-scripts').open) void loadScripts(false);
      break;
    case 'certs':
      st.certs = ev.certs;
      certsChanged();
      break;
    case 'networks':
      st.networks = ev.networks;
      break;
    case 'settings':
      st.settings = ev.settings;
      applySettings();
      renderNotify();
      renderStatus();
      for (const w of wins.values()) {
        renderHeader(w);
        renderLog(w);
        renderNicks(w);
      }
      break;
  }
}

// ----------------------------------------------------------------- entrada

/**
 * Mencionar: pone «ana: » al principio de la caja de esa ventana sin borrar lo que hubiera escrito.
 * Junto con el formato (Ctrl+B…), es lo único que escribe en la caja; ninguna acción mete comandos en ella.
 */
function mention(w: Win | undefined, nick: string): void {
  if (!w) return;
  w.input.value = withMention(w.input.value, nick, st.settings.nickSuffix || ':');
  w.input.focus();
  w.input.setSelectionRange(w.input.value.length, w.input.value.length);
  if (w.input === input) autosize();
}

/** Inserta texto (códigos de formato) donde está el cursor de una caja. */
function insertAtCaret(box: HTMLTextAreaElement, text: string): void {
  box.setRangeText(text, box.selectionStart, box.selectionEnd, 'end');
  box.focus();
  if (box === input) autosize();
}

// Paleta de colores de Ctrl+K: se escribe el número (como en mIRC) o se pulsa un color. Esc la cierra.
const palette = el('div', 'color-palette');
palette.hidden = true;
palette.setAttribute('role', 'group');
palette.setAttribute('aria-label', 'Colores: escribe el número o pulsa uno');
let paletteBox: HTMLTextAreaElement | null = null;
let paletteDigits = 0;
MIRC_COLORS.forEach((color, n) => {
  const sw = el('button', 'swatch', String(n));
  sw.type = 'button';
  sw.tabIndex = -1;
  sw.style.background = color;
  sw.style.color = [0, 7, 8, 9, 11, 15].includes(n) ? '#000' : '#fff';
  sw.title = `${n} · ${COLOR_NAMES[n]}`;
  sw.setAttribute('aria-label', `${n}, ${COLOR_NAMES[n]}`);
  sw.addEventListener('pointerdown', (e) => e.preventDefault()); // el foco se queda en la caja
  sw.addEventListener('click', () => {
    const box = paletteBox;
    hidePalette();
    if (box) insertAtCaret(box, String(n).padStart(2, '0'));
  });
  palette.append(sw);
});
palette.append(el('span', 'palette-hint', 'Escribe el número o pulsa un color · Esc'));
document.body.append(palette);

function showPalette(box: HTMLTextAreaElement): void {
  paletteBox = box;
  paletteDigits = 0;
  palette.hidden = false;
  const r = box.getBoundingClientRect();
  const pw = palette.offsetWidth;
  palette.style.left = Math.max(4, Math.min(r.left, window.innerWidth - pw - 4)) + 'px';
  palette.style.top = Math.max(4, r.top - palette.offsetHeight - 6) + 'px';
}

function hidePalette(): void {
  palette.hidden = true;
  paletteBox = null;
}

function autosize(): void {
  input.style.height = 'auto';
  input.style.height = Math.min(140, input.scrollHeight + 2) + 'px';
  input.style.overflowY = input.scrollHeight > 140 ? 'auto' : 'hidden';
}

let typingSent = 0;
function notifyTyping(state: 'active' | 'done'): void {
  const b = activeBuffer();
  if (!b || b.type === 'status' || b.type === 'dcc' || !st.settings.sendTyping) return;
  if (state === 'active') {
    if (Date.now() - typingSent < 3000) return;
    typingSent = Date.now();
  } else {
    if (!typingSent) return;
    typingSent = 0;
  }
  void window.onda.invoke('typing', st.active.sid, st.active.buffer, state);
}

let completion: { start: number; matches: string[]; index: number; base: string } | null = null;

/** Completa el nick (o canal, o comando) en la caja de la ventana `w`, no en la de la ventana activa global. */
function tabComplete(w: Win): void {
  const input = w.input;
  const pos = input.selectionStart;
  if (!completion) {
    const before = input.value.slice(0, pos);
    const m = /(\S+)$/.exec(before);
    if (!m) return;
    const word = m[1].toLowerCase();
    const b = getBuffer(w.sid, w.name);
    const s = sessions.get(w.sid);
    const pool = word.startsWith('#')
      ? [...(s?.buffers.values() ?? [])].filter((x) => x.type === 'channel').map((x) => x.name)
      : word.startsWith('/')
        ? ['/join', '/part', '/msg', '/query', '/me', '/nick', '/topic', '/kick', '/op', '/deop', '/voice', '/whois', '/away', '/server', '/quit', '/dcc', '/load', '/help', '/clear', '/notice', '/mode', '/ctcp']
        : [...(b?.nicks ?? []).map((n) => n.nick), ...(b?.relayed.keys() ?? [])];
    const matches = pool.filter((x) => x.toLowerCase().startsWith(word));
    if (!matches.length) return;
    completion = { start: pos - m[1].length, matches, index: 0, base: input.value.slice(pos) };
  } else completion.index = (completion.index + 1) % completion.matches.length;
  const pick = completion.matches[completion.index];
  const suffix = completion.start === 0 && !/^[#/]/.test(pick) ? (st.settings.nickSuffix || ':').trimEnd() + ' ' : ' ';
  input.value = input.value.slice(0, completion.start) + pick + suffix + completion.base;
  const caret = completion.start + pick.length + suffix.length;
  input.setSelectionRange(caret, caret);
}

/**
 * Teclado de la línea de escritura de una ventana: enviar, historial (que guarda el borrador), completado
 * de nicks con Tab y formato de mIRC con Ctrl+B/U/I/O/R/K. Alt+lo que sea y los demás Ctrl+letra no se tocan.
 */
function attachInput(w: Win): void {
  const box = w.input;
  box.addEventListener('focus', () => {
    if (!isActive(w.sid, w.name)) activate(w.sid, w.name, false);
  });
  box.addEventListener('blur', () => {
    if (paletteBox === box) hidePalette();
  });
  box.addEventListener('keydown', (e) => {
    if (e.key !== 'Tab') completion = null;
    if (paletteBox === box && !['Shift', 'Control', 'Alt'].includes(e.key)) {
      if (e.key === 'Escape') {
        e.preventDefault();
        e.stopPropagation();
        hidePalette();
        return;
      }
      // Dos cifras (o algo que no sea una cifra) terminan de elegir el color.
      if (/^\d$/.test(e.key) && !e.ctrlKey && !e.altKey) {
        if (++paletteDigits >= 2) hidePalette();
      } else hidePalette();
    }
    const code = formatCode(e);
    if (code) {
      e.preventDefault();
      insertAtCaret(box, code);
      if (code === '\x03') showPalette(box);
      return;
    }
    const ctrlEnter = e.key === 'Enter' && e.ctrlKey && !e.altKey && !e.metaKey; // Ctrl+Intro también envía, como antes
    if (inputIgnores(e) && !ctrlEnter) return;
    if (e.key === 'Enter' && !e.shiftKey) {
      e.preventDefault();
      const text = box.value;
      if (!text.trim()) return;
      history.unshift(text);
      if (history.length > 200) history.pop();
      w.hist = { pos: -1, draft: '' };
      box.value = '';
      autosize();
      notifyTyping('done');
      send(text);
    } else if (e.key === 'Tab') {
      // Sin trampa de foco: Mayús+Tab nunca se intercepta y Tab solo completa tras un trozo de palabra.
      if (e.shiftKey || !shouldComplete(box.value.slice(0, box.selectionStart), !!completion)) return;
      e.preventDefault();
      tabComplete(w);
    } else if ((e.key === 'ArrowUp' || e.key === 'ArrowDown') && !e.shiftKey && !box.value.includes('\n')) {
      const text = historyStep(history, w.hist, box.value, e.key === 'ArrowUp' ? 1 : -1);
      if (text === null) return;
      e.preventDefault();
      box.value = text;
      box.setSelectionRange(text.length, text.length);
      autosize();
    }
  });
  box.addEventListener('input', () => {
    autosize();
    if (box.value && !box.value.startsWith('/')) notifyTyping('active');
    else notifyTyping('done');
  });
}

// Clic derecho (o Mayús+F10) en cualquier caja de texto: siempre las mismas filas, en gris si no aplican. En la caja
// de una ventana, además, Formato ▸ y el submenú de la ventana (§4.5).
document.addEventListener('contextmenu', (e) => {
  const box = (e.target as HTMLElement).closest('textarea, input') as HTMLInputElement | HTMLTextAreaElement | null;
  if (!box || (box instanceof HTMLInputElement && ['checkbox', 'radio', 'number', 'button', 'submit'].includes(box.type))) return;
  e.preventDefault();
  const editable = !box.readOnly && !box.disabled;
  const w = [...wins.values()].find((x) => x.input === box);
  const b = w ? getBuffer(w.sid, w.name) : undefined;
  const run = (id: string, arg?: string) => {
    box.focus();
    if (id === 'undo') return document.execCommand('undo');
    if (id === 'format') {
      const f = FORMAT_ITEMS.find((x) => x.id === arg);
      if (!f || !(box instanceof HTMLTextAreaElement)) return;
      insertAtCaret(box, f.code);
      if (f.code === '\x03') showPalette(box);
      return;
    }
    return window.onda.invoke('edit', id);
  };
  const items = inputMenuItems({ run, selection: box.selectionStart !== box.selectionEnd, editable, win: w && b ? winContext(w.sid, b) : undefined });
  showMenu(e.clientX, e.clientY, items, menuFrom(e, { opener: box, label: 'Edición' }));
});

document.addEventListener('click', (e) => {
  if (!$('context-menu').hidden && !inMenu(e.target)) hideMenu();
});
/** Ejecuta la tecla de función del usuario en la ventana activa, con $snick (selección de la lista), $chan y $me. */
function runFkey(id: string, cmd: string): void {
  const b = activeBuffer();
  const w = winOf(st.active.sid, st.active.buffer);
  const me = sessions.get(st.active.sid)?.info.nick ?? '';
  const snick = w && b?.type === 'channel' ? selectedNicks(w).filter((n) => key(n) !== key(me)) : [];
  const r = expandFkey(cmd, { snick, chan: b?.type === 'channel' ? b.name : undefined, me });
  if ('error' in r) return announce(`${fkeyLabel(id)}: ${r.error}`);
  send(r.text);
  if (/\$snick/i.test(cmd)) announce(`${fkeyLabel(id)}: ${r.text}`);
}

// Atajos globales (tabla SHORTCUTS) y teclas de función del usuario.
document.addEventListener('keydown', (e) => {
  if (e.key === 'Escape' && !$('context-menu').hidden) hideMenu(true);
  if (e.defaultPrevented || !$('context-menu').hidden || inMenu(e.target)) return;
  const modal = !!document.querySelector('dialog[open]');
  const altGraph = e.getModifierState?.('AltGraph');
  // Teclas de función asignadas (F, Mayús+F, Ctrl+F; F1 y F6 también, con aviso en su diálogo). F10, Mayús+F10 y
  // Ctrl+F6 nunca: abren la barra de menús, el menú contextual y saltan entre zonas.
  const fk = !modal && !altGraph ? fkeyId(e) : undefined;
  const fcmd = fk ? st.settings.fkeys?.[fk] : undefined;
  if (fk && fcmd) {
    e.preventDefault();
    runFkey(fk, fcmd);
    return;
  }
  const sc = findShortcut({ key: e.key, ctrlKey: e.ctrlKey, shiftKey: e.shiftKey, altKey: e.altKey, metaKey: e.metaKey, altGraph });
  if (!sc || (modal && !sc.always)) return;
  e.preventDefault();
  runAction(sc.id, undefined, e);
});

// Barra de menús y opciones de «Ver» (se recuerdan en este equipo)
type Edge = 'top' | 'bottom' | 'left' | 'right';
const view: {
  tree: boolean; nicks: boolean; switchbar: boolean; toolbar: boolean; statusbar: boolean; switchPos: Edge; statusPos: 'top' | 'bottom';
  /** Barra de botones con iconos y texto (si no, solo iconos). */
  toolbarText: boolean;
} = {
  tree: false, nicks: true, switchbar: true, toolbar: true, statusbar: true, switchPos: 'bottom', statusPos: 'bottom', toolbarText: false,
};
try {
  Object.assign(view, JSON.parse(localStorage.getItem('onda.ver') ?? '{}'));
} catch {
  /* sin preferencias guardadas */
}
function applyView(): void {
  document.body.classList.toggle('hide-tree', !view.tree);
  document.body.classList.toggle('hide-nicks', !view.nicks);
  document.body.classList.toggle('hide-switchbar', !view.switchbar);
  document.body.classList.toggle('hide-toolbar', !view.toolbar);
  document.body.classList.toggle('tb-text', !!view.toolbarText);
  // Barra de ventanas: arriba o abajo va en la columna principal; a izquierda o derecha, junto al escritorio.
  if (!['top', 'bottom', 'left', 'right'].includes(view.switchPos)) view.switchPos = 'bottom';
  const bar = $('switchbar');
  const vertical = view.switchPos === 'left' || view.switchPos === 'right';
  bar.classList.toggle('vertical', vertical);
  bar.setAttribute('aria-orientation', vertical ? 'vertical' : 'horizontal');
  if (view.switchPos === 'left') $('chat').before(bar);
  else if (view.switchPos === 'right') $('chat').after(bar);
  else $('layout').before(bar);
  document.body.classList.toggle('switch-bottom', view.switchPos === 'bottom');
  document.body.classList.toggle('status-top', view.statusPos === 'top');
  $('statusbar').hidden = !view.statusbar;
  try {
    localStorage.setItem('onda.ver', JSON.stringify(view));
  } catch {
    /* almacenamiento no disponible */
  }
}
applyView();

// ------------------------------------------- acciones con diálogo (nunca escriben en la caja)

/** Conexión sobre la que actúan Entrar/Privado: la de la ventana activa o, desde la consola, la primera conectada. */
function actionTarget(): { sid: string; buffer: string } {
  if (st.active.sid !== LOCAL) return st.active;
  const s = [...sessions.values()].find((x) => x.info.sid !== LOCAL && x.info.state === 'connected');
  return s ? { sid: s.info.sid, buffer: STATUS } : st.active;
}

function joinDialog(): void {
  const t = actionTarget();
  if (sessions.get(t.sid)?.info.state !== 'connected') return send('/join'); // avisa de «No estás conectado»
  void askJoin(t.sid, t.buffer);
}

function queryDialog(): void {
  const t = actionTarget();
  const s = sessions.get(t.sid);
  const b = getBuffer(t.sid, t.buffer);
  const me = key(s?.info.nick ?? '');
  const nicks = [...new Set([
    ...(b?.nicks ?? []).map((n) => n.nick),
    ...[...(s?.buffers.values() ?? [])].filter((x) => x.type === 'query').map((x) => x.name),
  ])].filter((n) => key(n) !== me);
  void askFields('Conversación privada', [{ label: 'Nick', required: true, options: nicks }], { ok: 'Abrir' }).then((v) => {
    const nick = v?.[0].split(/\s+/)[0];
    if (nick) openQuery(t.sid, nick);
  });
}

function nickDialog(sid = st.active.sid, buffer = st.active.buffer): void {
  const current = sid === LOCAL ? st.settings.nick : sessions.get(sid)?.info.nick ?? st.settings.nick;
  void askFields('Cambiar de nick', [{ label: 'Nick nuevo', value: current, required: true }], { ok: 'Cambiar' }).then((v) => {
    const nick = v?.[0].split(/\s+/)[0];
    if (nick && nick !== current) runIn(sid, buffer, `/nick ${nick}`);
  });
}

function awayDialog(): void {
  const s = netTarget();
  const sid = s?.info.sid ?? st.active.sid;
  const buffer = sid === st.active.sid ? st.active.buffer : STATUS;
  void askFields('Ausente', [{ label: 'Mensaje de ausencia', value: st.settings.awayMessage || 'Ausente' }], {
    ok: 'Marcarme ausente',
    hint: 'Quien te escriba verá este mensaje. Para volver: Servidor > Ausente o Ctrl+Mayús+A.',
  }).then((v) => v && runIn(sid, buffer, `/away ${v[0] || 'Ausente'}`));
}

function registerDialog(): void {
  const { sid, buffer } = st.active;
  void askFields('Registrar mi nick', [
    { label: 'Contraseña', password: true, required: true },
    { label: 'Correo electrónico (si la red lo pide)' },
  ], { ok: 'Registrar', hint: `Registra tu nick actual como cuenta en ${sessions.get(sid)?.info.name ?? 'la red'}.` })
    .then((v) => v && runIn(sid, buffer, `/register ${v[0]}${v[1] ? ' ' + v[1] : ''}`));
}

/** «Cambiar el tema…»: abre Modos y tema con el foco en el tema. */
async function editTopic(sid = st.active.sid, channel = st.active.buffer): Promise<void> {
  const b = getBuffer(sid, channel);
  if (b?.type !== 'channel') return send('/topic'); // explica que hay que estar en un canal
  await openChanCentral(sid, b.name);
  const t = $<HTMLInputElement>('cc-topic');
  t.focus();
  t.select();
}

/** «Vetos, excepciones e invitaciones…»: Modos y tema con el foco en las pestañas de las listas. */
async function openBanList(sid: string, channel: string): Promise<void> {
  await openChanCentral(sid, channel);
  $('cc-tabs').querySelector<HTMLElement>('.cc-tab')?.focus();
}

// ------------------------------------------------- orden de las ventanas (barra de pestañas, Ctrl+1…9, Ventana)

const TYPE_ORDER: BufferType[] = ['status', 'channel', 'query', 'dcc', 'custom'];

/** Ventanas en el orden de la barra de pestañas: por red, y dentro de ella estado, canales, privados… */
function orderedWindows(): { sid: string; b: BufferState }[] {
  const out: { sid: string; b: BufferState }[] = [];
  for (const s of sessions.values()) {
    const list = [...s.buffers.values()].sort((a, b) => TYPE_ORDER.indexOf(a.type) - TYPE_ORDER.indexOf(b.type) || a.name.localeCompare(b.name));
    for (const b of list) out.push({ sid: s.info.sid, b });
  }
  return out;
}

function windowTitle(sid: string, b: BufferState): string {
  if (b.type !== 'status') return b.name;
  return sid === LOCAL ? 'Consola' : sessions.get(sid)?.info.name ?? b.name;
}

function cycleWindow(dir: 1 | -1): void {
  const all = orderedWindows();
  const i = all.findIndex((x) => isActive(x.sid, x.b.name));
  const next = all[(i + dir + all.length) % all.length];
  if (next) activate(next.sid, next.b.name);
}

function goWindow(n: number): void {
  const w = orderedWindows()[n];
  if (w) activate(w.sid, w.b.name);
}

function nextActiveWindow(): void {
  const all = orderedWindows();
  const i = nextWithActivity(all.map((x) => x.b), all.findIndex((x) => isActive(x.sid, x.b.name)));
  if (i >= 0) activate(all[i].sid, all[i].b.name);
}

/** «Ir a…» (Ctrl+G): elegir una ventana por su nombre. */
function gotoDialog(): void {
  const all = orderedWindows();
  const names = [...new Set(all.map((x) => windowTitle(x.sid, x.b)))];
  void askFields('Ir a una ventana', [{ label: 'Nombre de la ventana', required: true, options: names }], { ok: 'Ir' }).then((v) => {
    const q = v?.[0].toLowerCase();
    if (!q) return;
    const title = (x: { sid: string; b: BufferState }) => windowTitle(x.sid, x.b).toLowerCase();
    const hit = all.find((x) => title(x) === q) ?? all.find((x) => title(x).startsWith(q)) ?? all.find((x) => title(x).includes(q));
    if (hit) activate(hit.sid, hit.b.name);
  });
}

// ------------------------------------------------- red sobre la que actúan Servidor y los atajos

/** Red de la ventana activa o, desde la consola, la primera conectada (o la primera que haya). */
function netTarget(): SessionState | undefined {
  const own = sessions.get(st.active.sid);
  if (own && own.info.sid !== LOCAL) return own;
  const real = [...sessions.values()].filter((x) => x.info.sid !== LOCAL);
  return real.find((x) => x.info.state === 'connected') ?? real[0];
}

const netName = (s: SessionState) => s.info.network || s.info.name;
/** ¿Tienes el estado de operador de red (+o) en esa conexión? */
const isIrcop = (s?: SessionState): boolean => /[oO]/.test(s?.info.umodes ?? '');

/** Desconectar siempre pide confirmación (con lo que se pierde: los canales abiertos). */
async function disconnectNet(s: SessionState | undefined = netTarget()): Promise<void> {
  if (!s || s.info.state === 'disconnected') return;
  const chans = [...s.buffers.values()].filter((b) => b.type === 'channel').length;
  const ok = await confirmAsk(`Desconectar de ${netName(s)}`, `${chans ? `Saldrás de ${chans === 1 ? 'un canal' : `${chans} canales`}. ` : ''}Podrás volver con Servidor > Conectar.`, 'Desconectar');
  if (ok) runIn(s.info.sid, STATUS, '/disconnect');
}

async function quitApp(): Promise<void> {
  const live = [...sessions.values()].filter((x) => x.info.sid !== LOCAL && x.info.state !== 'disconnected');
  if (live.length) {
    const what = live.length === 1 ? `Se cerrará la conexión con ${netName(live[0])}.` : `Se cerrarán ${live.length} conexiones.`;
    if (!(await confirmAsk('Salir de Onda', what, 'Salir'))) return;
  }
  window.close();
}

function toggleAway(): void {
  const s = netTarget();
  if (!s || s.info.state !== 'connected') return send('/away'); // explica que no hay conexión
  if (s.info.away) runIn(s.info.sid, sessions.get(st.active.sid) === s ? st.active.buffer : STATUS, '/back');
  else awayDialog();
}

function closeActive(): void {
  const b = activeBuffer();
  if (b) closeTab(st.active.sid, b);
}

async function zoom(dir: -1 | 0 | 1): Promise<void> {
  const cur = await window.onda.invoke<number>('zoom');
  const next = zoomStep(cur || 1, dir);
  await window.onda.invoke('zoom', next);
  try {
    localStorage.setItem('onda.zoom', String(next));
  } catch {
    /* almacenamiento no disponible */
  }
}

function inviteDialog(sid = st.active.sid, channel = st.active.buffer): void {
  const b = getBuffer(sid, channel);
  if (b?.type !== 'channel') return;
  const s = sessions.get(sid);
  const here = new Set(b.nicks.map((n) => key(n.nick)));
  const known = [...(s?.buffers.values() ?? [])].filter((x) => x.type === 'query' && !here.has(key(x.name))).map((x) => x.name);
  void askFields(`Invitar a alguien a ${b.name}`, [{ label: 'Nick', required: true, options: known }], { ok: 'Invitar' }).then((v) => {
    const nick = v?.[0].split(/\s+/)[0];
    if (nick) runIn(sid, b.name, `/invite ${nick} ${b.name}`);
  });
}

/** Invitar a alguien (desde su privado) a uno de tus canales. */
function inviteToDialog(sid: string, nick: string): void {
  const chans = [...(sessions.get(sid)?.buffers.values() ?? [])].filter((x) => x.type === 'channel').map((x) => x.name);
  void askFields(`Invitar a ${nick}`, [{ label: 'Canal', value: chans[0] ?? '#', required: true, options: chans }], { ok: 'Invitar' }).then((v) => {
    const chan = v?.[0].split(/\s+/)[0];
    if (chan) runIn(sid, nick, `/invite ${nick} ${chan}`);
  });
}

function openFind(): void {
  $('find').hidden = false;
  $('find-input').focus();
}

// ------------------------------------------------- acciones (las usan la barra de menús y los atajos)

const ACTIONS: Record<string, (arg?: string, e?: MouseEvent | KeyboardEvent) => unknown> = {
  // Servidor
  servers: () => openServers(),
  connect: () => {
    const s = netTarget();
    if (s) runIn(s.info.sid, STATUS, '/reconnect');
  },
  disconnect: () => disconnectNet(),
  reconnect: () => {
    const s = netTarget();
    if (s) runIn(s.info.sid, STATUS, '/reconnect');
  },
  oper: () => {
    const s = netTarget();
    if (s) runIn(s.info.sid, STATUS, '/oper');
  },
  deoper: () => {
    const s = netTarget();
    if (s) runIn(s.info.sid, STATUS, `/raw MODE ${s.info.nick} -o`);
  },
  connectOther: () => editNetwork({ name: '', host: '', port: 6697, tls: true, nick: st.settings.nick }),
  nick: () => nickDialog(),
  away: () => toggleAway(),
  awayMessage: () => awayDialog(),
  awaySettings: () => openAway(),
  quit: () => quitApp(),
  // Canal
  join: () => joinDialog(),
  chanList: () => $('btn-list').click(),
  query: () => queryDialog(),
  chanCentral: () => {
    const b = activeBuffer();
    if (b?.type === 'channel') void openChanCentral(st.active.sid, b.name);
  },
  topic: () => editTopic(),
  banList: () => {
    const b = activeBuffer();
    if (b?.type === 'channel') void openBanList(st.active.sid, b.name);
  },
  invite: () => inviteDialog(),
  unbanLast: () => {
    const b = activeBuffer();
    if (b?.type === 'channel') runIn(st.active.sid, b.name, `/ub ${b.name}`);
  },
  chanJoinParts: (m) => {
    const b = activeBuffer();
    if (b?.type !== 'channel') return;
    setChannelJoinParts(st.active.sid, b.name, (m || null) as JoinPartMode | null);
    renderLog();
  },
  cycle: () => {
    const b = activeBuffer();
    if (b?.type === 'channel') runIn(st.active.sid, b.name, `/cycle ${b.name}`);
  },
  closeWin: () => closeActive(),
  clear: () => {
    if (activeBuffer()) send('/clear');
  },
  // Ver
  theme: (t) => window.onda.invoke('settings:update', { theme: t }),
  compact: () => window.onda.invoke('settings:update', { layout: st.settings.layout === 'classic' ? 'modern' : 'classic' }),
  timestamps: () => window.onda.invoke('settings:update', { showTimestamps: !st.settings.showTimestamps }),
  joinParts: (m) => window.onda.invoke('settings:update', { joinParts: m }),
  zoomIn: () => zoom(1),
  zoomOut: () => zoom(-1),
  zoomReset: () => zoom(0),
  toggleView: (k) => {
    const name = k as 'tree' | 'nicks' | 'switchbar' | 'toolbar' | 'statusbar';
    view[name] = !view[name];
    applyView();
  },
  toolbarText: (on) => {
    view.toolbarText = !!on;
    applyView();
  },
  switchPos: (pos) => {
    view.switchPos = pos as Edge;
    view.switchbar = true;
    applyView();
  },
  statusPos: (pos) => {
    view.statusPos = pos as 'top' | 'bottom';
    view.statusbar = true;
    applyView();
  },
  // Herramientas
  find: () => openFind(),
  logs: () => openLogs(),
  dcc: () => openDcc(),
  ignore: () => openIgnore(),
  notifyList: () => openNotify(),
  fkeys: () => openFkeys(),
  scripts: () => openScripts(),
  servicesEditor: () => {
    const s = netTarget();
    if (s) openServicesEditor(s.info.sid);
  },
  settings: () => openSettings(),
  // Ventana
  nextWin: () => cycleWindow(1),
  prevWin: () => cycleWindow(-1),
  nextActive: () => nextActiveWindow(),
  goto: () => gotoDialog(),
  goWin: (n) => goWindow(Number(n)),
  ...Object.fromEntries([1, 2, 3, 4, 5, 6, 7, 8, 9].map((n) => [`win${n}`, () => goWindow(n - 1)])),
  arrange: (mode) => arrange(mode as 'cascade' | 'grid' | 'columns' | 'rows'),
  minimizeAll: () => {
    for (const w of [...wins.values()]) {
      rememberWin(w);
      w.root.classList.add('min');
    }
    renderTree();
  },
  maximize: () => setMaxed(!desktop.classList.contains('maxed')),
  zoneNext: () => moveZone(1),
  zonePrev: () => moveZone(-1),
  // Ayuda
  help: () => openKeysHelp(),
  firstSteps: () => openSteps(),
  commands: () => openCommands(),
  about: () => openAbout(appVersion),
};

function runAction(id: string, arg?: string, e?: MouseEvent | KeyboardEvent): void {
  void ACTIONS[id]?.(arg, e);
}

/** Estado que necesitan los menús de la barra. */
function barContext(): BarContext {
  const s = netTarget();
  const b = activeBuffer();
  const chan = b?.type === 'channel' ? b : undefined;
  const sid = st.active.sid;
  const accountBot = s ? serviceBot(s.info.sid, 'server') : '';
  const chanBot = chan ? serviceBot(sid, 'channel') : '';
  return {
    run: runAction,
    net: s ? {
      name: netName(s),
      state: s.info.state === 'local' ? 'disconnected' : s.info.state,
      away: !!s.info.away,
      oper: s.info.state === 'connected' && isIrcop(s) ? 'is' : st.networks.some((n) => n.name === s.info.name && n.operName) ? 'can' : undefined,
      account: s.info.state === 'connected' && profileFor(s.info.sid).server.trim() && accountBot
        ? { bot: accountBot, items: () => serviceItems(s.info.sid, 'server', {}, (c) => runIn(s.info.sid, STATUS, c)) }
        : undefined,
    } : undefined,
    chan: chan ? {
      name: chan.name,
      joinParts: st.settings.joinPartsByChannel?.[chanKey(sid, chan.name)] ?? null,
      lastBan: chan.lastBan,
      op: canModerate(chan.nicks.find((n) => key(n.nick) === key(sessions.get(sid)?.info.nick ?? ''))?.prefix ?? ''),
      services: profileFor(sid).channel.trim() && chanBot
        ? { bot: chanBot, items: () => serviceItems(sid, 'channel', { chan: chan.name }, (c) => runIn(sid, chan.name, c)) }
        : undefined,
    } : undefined,
    active: { kind: !b || (sid === LOCAL && b.type === 'status') ? 'console' : b.type, name: b?.name ?? '' },
    theme: st.settings.theme,
    compact: st.settings.layout === 'classic',
    showTimestamps: !!st.settings.showTimestamps,
    joinParts: st.settings.joinParts ?? 'all',
    view: { ...view },
    maxed: desktop.classList.contains('maxed'),
    windows: orderedWindows().map(({ sid: wsid, b: wb }) => ({
      sid: wsid, buffer: wb.name, label: windowTitle(wsid, wb),
      network: wsid === LOCAL ? 'Onda' : netName(sessions.get(wsid)!),
      active: isActive(wsid, wb.name), unread: wb.unread, highlight: wb.highlight,
    })),
    servicesNet: s ? netName(s) : undefined,
    notifyOnline: st.settings.notify.filter((n) => [...sessions.values()].some((x) => x.info.state === 'connected' && x.info.presence?.online[n.toLowerCase()] !== undefined)).length,
    dccCount: [...dccs.values()].filter((d) => d.status === 'active' || d.status === 'offered' || d.status === 'waiting').length,
  };
}

// ------------------------------------------------- barra de menús (role=menubar)

const barButtons = () => [...document.querySelectorAll<HTMLButtonElement>('#menubar [data-menu]')];
/** Título cuyo menú está abierto. */
let barOpen: HTMLButtonElement | null = null;
/** Dónde estaba el foco antes de entrar en la barra (vuelve ahí al salir o al ejecutar algo). */
let barReturn: HTMLElement | null = null;
const inBar = (t: EventTarget | null) => t instanceof Node && $('menubar').contains(t);
const menuOpen = () => !$('context-menu').hidden;
const modalOpen = () => !!document.querySelector('dialog[open]');

function rememberReturn(): void {
  const a = document.activeElement as HTMLElement | null;
  if (a && a !== document.body && !inBar(a) && !inMenu(a)) barReturn = a;
}

function setBarTab(btn: HTMLButtonElement): void {
  for (const b of barButtons()) b.tabIndex = b === btn ? 0 : -1;
}

function leaveBar(): void {
  const to = barReturn && barReturn.isConnected && barReturn.getClientRects().length ? barReturn : input;
  to.focus({ preventScroll: true });
}

function openBarMenu(btn: HTMLButtonElement, byKeyboard: boolean): void {
  rememberReturn();
  const r = btn.getBoundingClientRect();
  showMenu(r.left, r.bottom, barMenu(btn.dataset.menu as BarMenu, barContext()), {
    anchor: r, side: 'below', byKeyboard, label: btn.textContent ?? '',
    // Con el teclado, Esc vuelve al título; con el ratón, a donde estaba. Al ejecutar algo, siempre a donde estaba.
    opener: byKeyboard ? btn : barReturn,
    returnTo: barReturn,
    // ← / → en la raíz: el menú vecino de la barra
    bar: (dir) => {
      const all = barButtons();
      const next = all[(all.indexOf(btn) + dir + all.length) % all.length];
      if (next) openBarMenu(next, true);
    },
    onClose: () => {
      btn.classList.remove('open');
      btn.setAttribute('aria-expanded', 'false');
      if (barOpen === btn) barOpen = null;
    },
  });
  barOpen = btn;
  btn.classList.add('open');
  btn.setAttribute('aria-expanded', 'true');
  setBarTab(btn);
}

/** F10 o Alt (al soltarla): entrar en la barra por «Servidor», o salir de ella si ya se estaba. */
function toggleBar(): void {
  if (menuOpen()) {
    const wasBar = !!barOpen;
    hideMenu();
    if (wasBar) return leaveBar();
  }
  if (inBar(document.activeElement)) return leaveBar();
  rememberReturn();
  const first = barButtons()[0];
  setBarTab(first);
  first.focus();
}

barButtons().forEach((btn, i, all) => {
  // El ratón no le quita el foco a la caja: al elegir algo, el foco sigue donde estaba.
  btn.addEventListener('mousedown', (e) => e.preventDefault());
  btn.addEventListener('click', (e) => {
    e.stopPropagation();
    // Segundo clic en el título abierto: se cierra.
    if (barOpen === btn && menuOpen()) {
      hideMenu();
      if (e.detail !== 0) leaveBar();
      return;
    }
    openBarMenu(btn, e.detail === 0);
  });
  // Con un menú de la barra abierto, pasar el ratón por otro título lo cambia.
  btn.addEventListener('pointermove', (e) => {
    if (barOpen && barOpen !== btn && menuOpen() && (e.movementX || e.movementY)) openBarMenu(btn, false);
  });
  btn.addEventListener('keydown', (e) => {
    const go = (n: number) => {
      e.preventDefault();
      const b = all[(n + all.length) % all.length];
      setBarTab(b);
      b.focus();
    };
    if (e.altKey || e.ctrlKey || e.metaKey) return;
    switch (e.key) {
      case 'ArrowRight': return go(i + 1);
      case 'ArrowLeft': return go(i - 1);
      case 'Home': return go(0);
      case 'End': return go(all.length - 1);
      case 'ArrowDown':
      case 'ArrowUp':
      case 'Enter':
      case ' ':
        e.preventDefault();
        return openBarMenu(btn, true);
      case 'Escape':
        e.preventDefault();
        return leaveBar();
    }
    // Una letra abre el menú que la tiene subrayada.
    if (e.key.length === 1) {
      const hit = all.find((b) => b.dataset.key === fold(e.key));
      if (hit) {
        e.preventDefault();
        openBarMenu(hit, true);
      }
    }
  });
});

// Alt sola (al soltarla, sin otra tecla en medio) entra en la barra; mientras se mantiene, se subrayan las letras.
let altArmed = false;
document.addEventListener('keydown', (e) => {
  const altGr = isAltGr({ key: e.key, ctrlKey: e.ctrlKey, altKey: e.altKey, shiftKey: e.shiftKey, altGraph: e.getModifierState?.('AltGraph') });
  if (e.key === 'Alt' && !altGr && !e.repeat && !e.ctrlKey && !e.shiftKey && !e.metaKey) {
    altArmed = true;
    document.body.classList.add('show-mnemonics');
    return;
  }
  if (e.key !== 'Alt') altArmed = false;
  if (altGr) return;
  // F10: barra de menús (Mayús+F10 es el menú contextual).
  if (e.key === 'F10' && !e.shiftKey && !e.ctrlKey && !e.altKey && !e.metaKey) {
    e.preventDefault();
    if (!modalOpen()) toggleBar();
    return;
  }
  // Alt+letra de la barra: abre ese menú.
  if (e.altKey && !e.ctrlKey && !e.metaKey && !e.shiftKey && e.key.length === 1 && !modalOpen()) {
    const hit = barButtons().find((b) => b.dataset.key === fold(e.key));
    if (hit) {
      e.preventDefault();
      e.stopPropagation();
      openBarMenu(hit, true);
    }
  }
}, true);
document.addEventListener('keyup', (e) => {
  if (e.key !== 'Alt' && e.key !== 'AltGraph') return;
  document.body.classList.remove('show-mnemonics');
  const armed = altArmed;
  altArmed = false;
  if (armed && e.key === 'Alt' && !modalOpen()) {
    e.preventDefault();
    toggleBar();
  }
}, true);
const disarm = () => {
  altArmed = false;
  document.body.classList.remove('show-mnemonics');
};
window.addEventListener('blur', disarm);
document.addEventListener('pointerdown', disarm, true);

// ------------------------------------------------- F6: saltar entre zonas

/** Zonas de F6, en orden: botones, pestañas, árbol, conversación, usuarios, caja y barra de estado. */
const ZONES: { box: () => HTMLElement | null; target: (box: HTMLElement) => HTMLElement | null }[] = [
  { box: () => $('toolbar'), target: (z) => z.querySelector<HTMLElement>('.tb[tabindex="0"]') ?? z.querySelector<HTMLElement>('.tb') },
  { box: () => $('switchbar'), target: (z) => z.querySelector<HTMLElement>('.sw.active') ?? z.querySelector<HTMLElement>('.sw') },
  { box: () => $('tree'), target: (z) => z.querySelector<HTMLElement>('.item[tabindex="0"]') ?? z.querySelector<HTMLElement>('.item') },
  { box: () => document.querySelector<HTMLElement>('.win.active .log'), target: (z) => (z.hasAttribute('tabindex') ? z : null) },
  { box: () => document.querySelector<HTMLElement>('.win.active .nicks'), target: (z) => z.querySelector<HTMLElement>('.nick-row[tabindex="0"]') ?? z.querySelector<HTMLElement>('.nick-row') },
  { box: () => document.querySelector<HTMLElement>('.win.active .input-form'), target: (z) => z.querySelector<HTMLElement>('.input') },
  { box: () => $('statusbar'), target: (z) => [...z.querySelectorAll<HTMLElement>('button')].find((b) => b.getClientRects().length) ?? null },
];
const zoneMemory = new Map<number, HTMLElement>();
const visible = (e: HTMLElement | null): e is HTMLElement => !!e && e.isConnected && e.getClientRects().length > 0 && !e.closest('[hidden]');

document.addEventListener('focusin', (e) => {
  const t = e.target as HTMLElement;
  ZONES.forEach((z, i) => {
    if (z.box()?.contains(t)) zoneMemory.set(i, t);
  });
});

/**
 * Chromium no activa :focus-visible con teclas que llevan Ctrl (Ctrl+F6, alias fijo de F6), así que el anillo
 * de foco se pinta con la clase .kbd-focus hasta que el elemento pierde el foco.
 */
function markKeyboardFocus(t: HTMLElement): void {
  if (document.activeElement !== t || t.classList.contains('kbd-focus')) return;
  t.classList.add('kbd-focus');
  const off = () => t.classList.remove('kbd-focus');
  t.addEventListener('blur', off, { once: true });
  t.addEventListener('pointerdown', off, { once: true });
}

function moveZone(dir: 1 | -1): void {
  const a = document.activeElement;
  let cur = ZONES.findIndex((z) => !!a && !!z.box()?.contains(a));
  if (cur < 0) cur = dir > 0 ? -1 : ZONES.length;
  for (let step = 1; step <= ZONES.length; step++) {
    const i = (((cur + dir * step) % ZONES.length) + ZONES.length) % ZONES.length;
    const box = ZONES[i].box();
    if (!visible(box)) continue;
    const mem = zoneMemory.get(i);
    const target = mem && box.contains(mem) && visible(mem) ? mem : ZONES[i].target(box);
    if (visible(target)) {
      target.focus();
      markKeyboardFocus(target);
      return;
    }
  }
}

// ------------------------------------------------- Ayuda > Atajos de teclado (generado desde SHORTCUTS)

function openKeysHelp(): void {
  const box = $('keys-list');
  box.replaceChildren();
  const sections = [...new Set(SHORTCUTS.map((s) => s.section))];
  sections.forEach((sec, n) => {
    const h = el('h3', '', sec);
    h.id = `keys-sec-${n}`;
    const table = el('table', 'keys-table');
    table.setAttribute('aria-labelledby', h.id);
    const head = el('tr');
    for (const t of ['Teclas', 'Qué hace']) {
      const th = el('th', '', t);
      th.scope = 'col';
      head.append(th);
    }
    table.append(head);
    for (const s of SHORTCUTS.filter((x) => x.section === sec && !/^win[2-9]$/.test(x.id))) {
      const tr = el('tr');
      const keys = el('td');
      // Ctrl+1 … Ctrl+9 en una sola fila.
      const list = s.id === 'win1' ? ['Ctrl+1', 'Ctrl+9'] : s.keys;
      const label = s.id === 'win1' ? 'Ir a la ventana 1 a 9 (en el orden de la barra de pestañas)' : s.label;
      list.forEach((k, i) => {
        if (i) keys.append(s.id === 'win1' ? ' … ' : i === list.length - 1 ? ' o ' : ', ');
        keys.append(el('kbd', '', k));
      });
      tr.append(keys, el('td', '', label));
      table.append(tr);
    }
    box.append(h, table);
  });
  const fk = Object.keys(st.settings.fkeys ?? {}).filter((k) => /^S?F(1|6)$/.test(k));
  if (fk.length) {
    box.prepend(el('p', 'hint', `Tienes ${fk.join(' y ')} asignada${fk.length > 1 ? 's' : ''} en Teclas de función y tiene${fk.length > 1 ? 'n' : ''} prioridad. Ctrl+F6 y Ctrl+Mayús+F6 siempre saltan entre zonas.`));
  }
  dialog('dlg-keys').showModal();
  box.scrollTop = 0;
}
$('steps-keys').addEventListener('click', () => openKeysHelp());

// ------------------------------------------------- barra de botones (role=toolbar)

/** Botones visibles de la barra, en orden: una sola parada de Tab y ←/→, Inicio y Fin entre ellos. */
const toolButtons = () => [...document.querySelectorAll<HTMLButtonElement>('#toolbar .tb')].filter((x) => !x.hidden && !x.closest('[hidden]'));

/** Deja tabindex=0 en un único botón visible (el indicado, el que lo tenía o el primero). */
function rovingToolbar(to?: HTMLButtonElement): void {
  const all = toolButtons();
  const cur = to ?? all.find((x) => x.tabIndex === 0) ?? all[0];
  for (const x of document.querySelectorAll<HTMLButtonElement>('#toolbar .tb')) x.tabIndex = x === cur ? 0 : -1;
}

$('toolbar').addEventListener('focusin', (e) => {
  const t = (e.target as HTMLElement).closest<HTMLButtonElement>('.tb');
  if (t) rovingToolbar(t);
});
$('toolbar').addEventListener('keydown', (e) => {
  const t = (e.target as HTMLElement).closest<HTMLButtonElement>('.tb');
  if (!t || e.ctrlKey || e.altKey || e.metaKey) return;
  const all = toolButtons();
  const i = all.indexOf(t);
  const go = (n: number) => {
    e.preventDefault();
    const to = all[(n + all.length) % all.length];
    rovingToolbar(to);
    to.focus();
  };
  if (e.key === 'ArrowRight') go(i + 1);
  else if (e.key === 'ArrowLeft') go(i - 1);
  else if (e.key === 'Home') go(0);
  else if (e.key === 'End') go(all.length - 1);
  else if (e.key === 'ArrowDown' && t.getAttribute('aria-haspopup') === 'menu') {
    e.preventDefault();
    t.click();
  }
});
// Clic derecho (o Mayús+F10) en la barra: solo iconos o iconos y texto, y ocultarla.
$('toolbar').addEventListener('contextmenu', (e) => {
  e.preventDefault();
  showMenu(e.clientX, e.clientY, toolbarMenuItems(runAction, !!view.toolbarText), menuFrom(e, { label: 'Barra de botones' }));
});

/** Abre el menú de un botón con ▾ anclado a él (aria-expanded mientras está abierto). */
function buttonMenu(btn: HTMLElement, items: MenuItem[], label: string, e: MouseEvent): void {
  e.stopPropagation(); // si no, el clic llega al documento y lo cierra
  // Segundo clic con su menú abierto: se cierra.
  if (btn.getAttribute('aria-expanded') === 'true' && !$('context-menu').hidden) return hideMenu(true);
  const r = btn.getBoundingClientRect();
  btn.setAttribute('aria-expanded', 'true');
  showMenu(r.left, r.bottom, items, {
    anchor: r, side: 'below', opener: btn, label, byKeyboard: e.detail === 0,
    onClose: () => btn.setAttribute('aria-expanded', 'false'),
  });
}

const connTarget = () => {
  const s = netTarget();
  return s ? { name: netName(s), state: (s.info.state === 'local' ? 'disconnected' : s.info.state) as 'connecting' | 'connected' | 'disconnected' } : undefined;
};

$('btn-connect').addEventListener('click', () => openServers());
// Conectar/Desconectar en un solo botón: un segundo clic en medio segundo no cuenta (un doble clic no conecta y desconecta).
let connClick = 0;
$('btn-conn').addEventListener('click', () => {
  const now = performance.now();
  if (now - connClick < 500) return;
  connClick = now;
  const s = netTarget();
  if (!s) return openServers();
  if (s.info.state === 'disconnected' || s.info.state === 'local') runIn(s.info.sid, STATUS, '/reconnect');
  else void disconnectNet(s);
});
$('btn-conn-menu').addEventListener('click', (e) => buttonMenu($('btn-conn-menu'), connectionMenuItems(runAction, connTarget()), 'Conexión', e));
$('btn-join').addEventListener('click', () => joinDialog());
$('btn-query').addEventListener('click', () => queryDialog());
$('btn-away').addEventListener('click', () => toggleAway());
$('btn-away-menu').addEventListener('click', (e) => {
  const s = netTarget();
  buttonMenu($('btn-away-menu'), awayMenuItems(runAction, !!s?.info.away, s?.info.state === 'connected'), 'Ausencia', e);
});
// Modos y tema y Vetos: solo con un canal activo. Sin @ se abren igual (como el menú Canal y el doble clic),
// pero en modo de solo lectura y avisándolo en la etiqueta.
$('btn-modes').addEventListener('click', () => runAction('chanCentral'));
$('btn-bans').addEventListener('click', () => runAction('banList'));
$('btn-find').addEventListener('click', () => openFind());
$('btn-windows').addEventListener('click', (e) => buttonMenu($('btn-windows'), windowsMenuItems(runAction, desktop.classList.contains('maxed')), 'Ventanas', e));

/** Estado de la barra de botones: conexión, ausente, botones del canal. */
function renderToolbar(): void {
  const s = netTarget();
  const conn = $('btn-conn');
  const on = !!s && (s.info.state === 'connected' || s.info.state === 'connecting');
  const label = !s ? 'Conectar…' : on ? `Desconectar de ${netName(s)}` : `Conectar a ${netName(s)}`;
  conn.classList.toggle('connected', on);
  conn.setAttribute('aria-label', label);
  conn.dataset.tip = label;
  conn.querySelector('.tb-text')!.textContent = on ? 'Desconectar' : 'Conectar';
  const away = !!s?.info.away;
  const btnAway = $('btn-away');
  btnAway.setAttribute('aria-pressed', String(away));
  btnAway.classList.toggle('on', away);
  btnAway.dataset.tip = away ? 'Ausente (pulsa para volver) · Ctrl+Mayús+A' : 'Ausente · Ctrl+Mayús+A';
  const b = activeBuffer();
  const chan = b?.type === 'channel' ? b : undefined;
  const me = key(sessions.get(st.active.sid)?.info.nick ?? '');
  const op = !!chan && canModerate(chan.nicks.find((n) => key(n.nick) === me)?.prefix ?? '');
  $('sep-chan').hidden = !chan;
  for (const [id, label2, shortcut] of [['btn-modes', 'Modos y tema', 'Ctrl+M'], ['btn-bans', 'Vetos, excepciones e invitaciones', '']] as const) {
    const btn = $(id);
    btn.hidden = !chan;
    const reason = chan && !op ? `solo ver: necesitas @ en ${chan.name} para cambiarlos` : '';
    btn.dataset.tip = [label2, shortcut, reason].filter(Boolean).join(' · ');
    if (reason) btn.setAttribute('aria-description', reason);
    else btn.removeAttribute('aria-description');
  }
  rovingToolbar();
}

// ------------------------------------------------- barras de pestañas y de estado

$('switchbar').addEventListener('contextmenu', (e) => {
  if ((e.target as HTMLElement).closest('.sw')) return;
  e.preventDefault();
  showMenu(e.clientX, e.clientY, switchbarMenuItems(runAction, view.switchPos), menuFrom(e, { label: 'Barra de pestañas' }));
});
$('statusbar').addEventListener('contextmenu', (e) => {
  e.preventDefault();
  showMenu(e.clientX, e.clientY, statusbarMenuItems(runAction, view.statusPos), menuFrom(e, { label: 'Barra de estado' }));
});
$('sb-net').addEventListener('click', (e) => buttonMenu($('sb-net'), connectionMenuItems(runAction, connTarget()), 'Conexión', e));
$('sb-nick').addEventListener('click', () => {
  const s = netTarget();
  nickDialog(s?.info.sid ?? st.active.sid, s && s.info.sid !== st.active.sid ? STATUS : st.active.buffer);
});
$('sb-away').addEventListener('click', () => {
  const s = netTarget();
  if (s?.info.away) runIn(s.info.sid, sessions.get(st.active.sid) === s ? st.active.buffer : STATUS, '/back');
});

// ----------------------------------------------------- barra de estado y título
let lastNote: { sid: string; buffer: string; text: string } | null = null;

function renderStatus(): void {
  const s = sessions.get(st.active.sid);
  const b = activeBuffer();
  const d = new Date();
  $('sb-clock').textContent = `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`;
  const real = s && s.info.sid !== LOCAL ? s : [...sessions.values()].find((x) => x.info.sid !== LOCAL);
  const net = $('sb-net');
  net.className = real ? real.info.state : '';
  net.textContent = real ? `${real.info.name} (${stateLabel(real.info.state)})` : 'Sin conexión';
  net.setAttribute('aria-label', real ? `Conexión con ${real.info.name}: ${stateLabel(real.info.state)}` : 'Sin conexión');
  const nick = real ? real.info.nick : st.settings.nick;
  $('sb-nick').textContent = nick;
  $('sb-nick').setAttribute('aria-label', `Tu nick: ${nick}. Cambiar de nick`);
  const lag = real && real.info.state === 'connected' && (real.info.lag ?? -1) >= 0 ? real.info.lag! : -1;
  $('sb-lag').textContent = lag >= 0 ? `Lag: ${lag.toFixed(lag < 10 ? 2 : 0)} s` : '';
  $('sb-away').hidden = !real?.info.away;
  $('sb-oper').hidden = !(real && real.info.state === 'connected' && isIrcop(real));
  renderToolbar();
  $('sb-log').textContent = st.settings.logging ? 'Registro activado' : 'Registro desactivado';
  const note = $('sb-note');
  if (lastNote && isActive(lastNote.sid, lastNote.buffer)) lastNote = null;
  note.hidden = !lastNote;
  note.textContent = lastNote ? `● ${lastNote.text}` : '';
  const name = b ? (b.type === 'status' ? s?.info.name ?? 'Onda' : b.name) : 'Onda';
  const parts = [name];
  if (real) parts.push(real.info.state === 'connected' ? `${real.info.name}${lag >= 0 ? ` · lag ${lag.toFixed(1)} s` : ''}` : stateLabel(real.info.state));
  if (real?.info.away) parts.push('ausente');
  document.title = `${parts.join(' · ')} — Onda IRC`;
}
$('sb-note').addEventListener('click', () => {
  if (lastNote) activate(lastNote.sid, lastNote.buffer);
});
window.setInterval(renderStatus, 20000);


// Búsqueda en la conversación (Ctrl+F)
function applyFind(): void {
  findQuery = $<HTMLInputElement>('find-input').value.trim().toLowerCase();
  desktop.classList.toggle('finding', !!findQuery);
  for (const w of wins.values()) renderLog(w);
  const b = activeBuffer();
  $('find-count').textContent = findQuery && b ? `${b.lines.filter(matchesFind).length} coincidencias` : '';
}
function closeFind(): void {
  $('find').hidden = true;
  $<HTMLInputElement>('find-input').value = '';
  applyFind();
  input.focus();
}
$('find-input').addEventListener('input', applyFind);
$('find-input').addEventListener('keydown', (e) => {
  if (e.key === 'Escape') closeFind();
});
$('find-close').addEventListener('click', closeFind);

// ------------------------------------------------------------------ inicio

/** «Onda IRC 0.9.0», para Ayuda > Acerca de. */
let appVersion = 'Onda IRC';

async function start(): Promise<void> {
  const snap = await window.onda.invoke<Snapshot>('snapshot');
  if (snap.version) appVersion = snap.version;
  st.settings = snap.settings;
  st.networks = snap.networks;
  st.certs = snap.certs ?? [];
  applySettings();
  const local = ensureSession({ sid: LOCAL, name: 'Onda', state: 'local', nick: st.settings.nick });
  const welcome = newBuffer(STATUS, 'status');
  const now = Date.now();
  for (const text of [
    'Te damos la bienvenida a Onda IRC.',
    'Pulsa «Conectar» o escribe /server RogerNet para empezar. En Ayuda > Primeros pasos tienes una guía y F1 enseña los atajos.',
    'Tus scripts de mIRC (.mrc) se gestionan desde «Scripts».',
  ]) welcome.lines.push({ time: now, kind: 'info', text });
  local.buffers.set(STATUS, welcome);
  ensureWin(LOCAL, welcome);
  for (const s of snap.sessions) {
    const { buffers, ...info } = s;
    const st = ensureSession(info);
    for (const b of buffers) {
      const buf = getBuffer(st.info.sid, b.name, b.type)!;
      buf.topic = b.topic;
      buf.nicks = b.nicks;
      buf.lastBan = b.lastBan;
      ensureWin(st.info.sid, buf);
    }
  }
  for (const w of snap.windows) ensureWin(LOCAL, getBuffer(LOCAL, w, 'custom')!);
  for (const d of snap.dialogs) syncDialog(d.name, d);
  for (const d of snap.dccs) dccs.set(d.id, d);
  window.onda.onUi(onUi);
  activate(LOCAL, STATUS);
  renderDcc();
  renderStatus();
  try {
    const z = Number(localStorage.getItem('onda.zoom'));
    if (z && z !== 1) void window.onda.invoke('zoom', z);
  } catch {
    /* sin zoom guardado */
  }
}

void start();
