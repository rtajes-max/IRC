import { describe, expect, it } from 'vitest';
import { MenuItem, MenuItemObj, accessKeyConflicts, normalizeItem, parseLabel } from '../src/renderer/menu-model';
import { BAR_MENUS, BarContext, barMenu } from '../src/renderer/menubar';
const objs = (list: MenuItem[]) => list.map(normalizeItem).filter((x): x is MenuItemObj => !!x);
const text = (it: MenuItemObj) => parseLabel(it.label).text;

import {
  WinMenuContext, awayMenuItems, connectionMenuItems, inputMenuItems, logMenuItems, statusbarMenuItems, switchbarMenuItems, tabMenuItems,
  toolbarMenuItems, topicMenuItems, windowItems, windowMenuLabel, windowsMenuItems,
} from '../src/renderer/winmenu';

/** Registra la acción de cada elemento, para reconocer variantes excluyentes del mismo hueco. */
let last = '';
const run = (id: string, arg?: string) => {
  last = `${id}:${arg ?? ''}`;
};
function actionOf(it: MenuItemObj): string {
  if (!it.run) return `sub:${text(it).split(' ')[0]}`;
  last = '';
  void it.run();
  return last;
}
const services = { bot: 'ChanServ', items: [['Dar op', run], ['Quitar op', run]] as MenuItem[] };
const account = { bot: 'NickServ', items: [['Identificarme…', run]] as MenuItem[] };

/** Todas las variantes de ventana que cambian el menú. */
const WINDOWS: WinMenuContext[] = [
  { run, kind: 'channel', name: '#noia', network: 'PruebaNet', chan: { joinParts: null, lastBan: '*!*@h', op: true, services }, unread: 3, others: 2 },
  { run, kind: 'channel', name: '#noia', network: 'PruebaNet', chan: { joinParts: 'all', lastBan: '*!*@h', op: false } },
  { run, kind: 'channel', name: '&local', network: 'Prueba&Net', chan: { joinParts: 'none' } },
  { run, kind: 'query', name: 'ana', network: 'PruebaNet', query: { ignored: true, notify: true, services: account }, unread: 1, others: 3 },
  { run, kind: 'query', name: 'ana', network: 'PruebaNet', query: { ignored: false, notify: false } },
  { run, kind: 'status', name: 'PruebaNet', network: 'PruebaNet', status: { state: 'connected', account }, others: 2 },
  { run, kind: 'status', name: 'PruebaNet', network: 'PruebaNet', status: { state: 'disconnected' } },
  { run, kind: 'status', name: 'PruebaNet', network: 'PruebaNet', status: { state: 'connecting' } },
  { run, kind: 'console', name: 'Consola' },
  { run, kind: 'custom', name: '@mi-ventana', network: 'Onda' },
  { run, kind: 'dcc', name: '=ana', network: 'PruebaNet' },
];


/** Une los elementos de todas las variantes, nivel a nivel por la etiqueta del submenú (para contar letras). */
function union(menus: MenuItem[][]): MenuItem[] {
  const byLabel = new Map<string, MenuItemObj>();
  for (const list of menus) {
    for (const it of objs(list)) {
      if (it.header) continue;
      const k = text(it);
      const prev = byLabel.get(k);
      if (prev && Array.isArray(prev.items) && Array.isArray(it.items)) prev.items = union([prev.items, it.items]);
      else if (!prev) byLabel.set(k, { ...it, items: Array.isArray(it.items) ? [...it.items] : it.items });
    }
  }
  // Variantes del mismo hueco (Salir de #noia / de &local, Desconectar y cerrar / Cerrar sus ventanas) cuentan una vez:
  // misma letra y misma acción.
  const seen = new Set<string>();
  return [...byLabel.values()].filter((it) => {
    const id = `${parseLabel(it.label).key}|${actionOf(it)}`;
    if (seen.has(id)) return false;
    seen.add(id);
    return true;
  });
}

/** Profundidad de submenús, sin contar los de servicios (Servicios del canal, Servicios de X, Mi cuenta). */
function depth(list: MenuItem[], d = 0): number {
  let max = d;
  for (const it of objs(list)) {
    if (!it.items || /^(Servicios|Mi cuenta)/.test(text(it))) continue;
    max = Math.max(max, depth(Array.isArray(it.items) ? it.items : [], d + 1));
  }
  return max;
}

/** Todas las etiquetas (recorriendo submenús estáticos). */
function labels(list: MenuItem[]): string[] {
  return objs(list).flatMap((it) => [text(it), ...(Array.isArray(it.items) && !/^(Servicios|Mi cuenta)/.test(text(it)) ? labels(it.items) : [])]);
}

const logMenus = (w: WinMenuContext) => [
  logMenuItems({ run, win: w, selection: true, line: true, link: true, mention: 'luis' }),
  logMenuItems({ run, win: w, selection: false, line: false, link: false }),
];
const inputMenus = (w: WinMenuContext) => [
  inputMenuItems({ run, win: w, selection: true, editable: true }),
  inputMenuItems({ run, win: w, selection: false, editable: true }),
];

describe('menús de las ventanas', () => {
  it('letras de acceso únicas por nivel en el submenú de cada tipo de ventana, contando todas las variantes', () => {
    for (const kind of ['channel', 'query', 'status', 'console', 'custom', 'dcc']) {
      const same = WINDOWS.filter((w) => w.kind === kind);
      expect(accessKeyConflicts(union(same.map((w) => windowItems(w)))), kind).toEqual([]);
      expect(accessKeyConflicts(union(same.map((w) => tabMenuItems(w)))), `pestaña ${kind}`).toEqual([]);
    }
  });

  it('letras únicas en el clic derecho de la conversación y de la caja, con cualquier ventana', () => {
    for (const kind of ['channel', 'query', 'status', 'console', 'custom', 'dcc']) {
      const same = WINDOWS.filter((w) => w.kind === kind);
      expect(accessKeyConflicts(union(same.flatMap(logMenus))), kind).toEqual([]);
      expect(accessKeyConflicts(union(same.flatMap(inputMenus))), kind).toEqual([]);
    }
    expect(accessKeyConflicts(inputMenuItems({ run, selection: false, editable: false }))).toEqual([]);
  });

  it('toda acción tiene letra de acceso', () => {
    for (const w of WINDOWS) {
      for (const list of [tabMenuItems(w), ...logMenus(w), ...inputMenus(w)]) {
        for (const it of objs(list)) if (!it.header) expect(parseLabel(it.label).key, it.label).not.toBe('');
      }
    }
  });

  it('Copiar y Pegar arriba; el resto, en un submenú padre con el nombre de la ventana', () => {
    const ch = WINDOWS[0];
    const log = objs(logMenus(ch)[0]).map(text);
    expect(log.slice(0, 3)).toEqual(['Copiar', 'Copiar esta línea', 'Pegar']);
    expect(log.at(-1)).toBe('Canal #noia');
    expect(objs(logMenus(ch)[1]).map(text)).toEqual(['Pegar', 'Canal #noia']);
    expect(objs(logMenuItems({ run, win: WINDOWS[3], selection: false, line: false, link: false })).map(text)).toEqual(['Pegar', 'Privado con ana']);
    expect(objs(logMenuItems({ run, win: WINDOWS[5], selection: false, line: false, link: false })).map(text)).toEqual(['Pegar', 'Servidor PruebaNet']);
    // En la consola, nada más que buscar y limpiar.
    expect(objs(logMenuItems({ run, win: WINDOWS[8], selection: true, line: false, link: false })).map(text)).toEqual(['Copiar', 'Pegar', 'Buscar…', 'Limpiar la ventana']);
    expect(windowMenuLabel({ kind: 'channel', name: '&local' })).toBe('C&anal &&local');
  });

  it('el menú de la pestaña es el mismo contenido sin envolver, con cabecera y sin Copiar ni Pegar', () => {
    for (const w of WINDOWS) {
      const tab = objs(tabMenuItems(w));
      expect(tab[0].header).toBe(true);
      const body = tab.slice(1).map(text);
      expect(body).not.toContain('Copiar');
      expect(body).not.toContain('Pegar');
      for (const t of objs(windowItems(w)).map(text)) expect(body).toContain(t);
    }
    expect(objs(tabMenuItems(WINDOWS[8])).slice(1).map(text)).toEqual(['Buscar…', 'Limpiar la ventana']);
    expect(objs(tabMenuItems(WINDOWS[0])).map(text)).toContain('Cerrar las demás pestañas de PruebaNet');
  });

  it('el privado no tiene «Más ▸», y nada pasa de 2 niveles de submenú salvo los servicios', () => {
    for (const w of WINDOWS) {
      expect(objs(windowItems(w)).map(text)).not.toContain('Más');
      for (const list of [tabMenuItems(w), ...logMenus(w), ...inputMenus(w)]) expect(depth(list), w.kind).toBeLessThanOrEqual(2);
    }
    for (const name of BAR_MENUS) expect(depth(barMenu(name, BAR)), name).toBeLessThanOrEqual(2);
  });

  it('sin jerga IRC ni paréntesis en las etiquetas (va como pista gris)', () => {
    const all = [
      ...WINDOWS.flatMap((w) => [tabMenuItems(w), ...logMenus(w), ...inputMenus(w)]),
      topicMenuItems({ run, channel: '#noia', topic: 'hola', history: ['a', 'b'] }),
      toolbarMenuItems(run, false), switchbarMenuItems(run, 'bottom'), statusbarMenuItems(run, 'top'),
      connectionMenuItems(run, { name: 'PruebaNet', state: 'connected' }), awayMenuItems(run, true, true), windowsMenuItems(run, false),
    ].flatMap(labels);
    for (const l of all) expect(l, l).not.toMatch(/DCC|CTCP|NickServ|ChanServ|whois|MOTD|\(/);
  });

  it('servicios al final del bloque de la ventana, con el bot como pista', () => {
    const ch = objs(windowItems(WINDOWS[0]));
    const i = ch.findIndex((x) => text(x) === 'Servicios del canal');
    expect(ch[i].hint).toBe('ChanServ');
    const raw = windowItems(WINDOWS[0]);
    expect(raw[raw.findIndex((x) => normalizeItem(x)?.label === 'Servi&cios del canal') + 1]).toBeNull(); // último del bloque
    const q = objs(windowItems(WINDOWS[3]));
    const sv = q.find((x) => text(x) === 'Servicios de PruebaNet');
    expect(sv?.hint).toBe('NickServ');
    expect(objs(windowItems(WINDOWS[4])).map(text)).not.toContain('Servicios de PruebaNet');
    const st = objs(windowItems(WINDOWS[5]));
    expect(st.find((x) => text(x) === 'Mi cuenta')?.hint).toBe('NickServ');
  });

  it('Conectar o Desconectar según el estado; Reconectar siempre; Desconectar y cerrar pide confirmación', () => {
    const on = objs(windowItems(WINDOWS[5])).map(text);
    expect(on).toContain('Desconectar de PruebaNet…');
    expect(on).not.toContain('Conectar a PruebaNet');
    expect(on).toContain('Reconectar');
    expect(on).toContain('Desconectar y cerrar…');
    const off = objs(windowItems(WINDOWS[6]));
    expect(off.map(text)).toContain('Conectar a PruebaNet');
    expect(off.find((x) => text(x) === 'Entrar en un canal…')?.disabled).toBe('Sin conexión');
  });

  it('Quitar el último veto sale solo si hay uno, en gris sin @', () => {
    expect(objs(windowItems(WINDOWS[0])).find((x) => text(x) === 'Quitar el último veto')?.disabled).toBeUndefined();
    expect(objs(windowItems(WINDOWS[1])).find((x) => text(x) === 'Quitar el último veto')?.disabled).toBe('Necesitas @ en #noia');
    expect(objs(windowItems(WINDOWS[2])).map(text)).not.toContain('Quitar el último veto');
  });

  it('Ignorar y Avisarme son casillas en el privado', () => {
    const q = objs(windowItems(WINDOWS[3]));
    expect(q.find((x) => text(x) === 'Ignorar a ana')?.checked).toBe(true);
    expect(q.find((x) => text(x) === 'Avisarme cuando entre o salga')?.checked).toBe(true);
    expect(objs(windowItems(WINDOWS[4])).find((x) => text(x) === 'Ignorar a ana')?.checked).toBe(false);
  });

  it('la caja ofrece Formato y siempre las mismas filas, en gris si no aplican', () => {
    const box = objs(inputMenuItems({ run, win: WINDOWS[0], selection: false, editable: true }));
    expect(box.map(text)).toEqual(['Deshacer', 'Cortar', 'Copiar', 'Pegar', 'Seleccionar todo', 'Formato', 'Canal #noia']);
    expect(box.find((x) => text(x) === 'Cortar')?.disabled).toBe('Sin selección');
    const fmt = box.find((x) => text(x) === 'Formato')!;
    expect(objs(fmt.items as MenuItem[]).map((x) => x.key)).toEqual(['Ctrl+B', 'Ctrl+I', 'Ctrl+U', 'Ctrl+K', 'Ctrl+R', 'Ctrl+O']);
    // Una caja de un diálogo no tiene Formato ni ventana.
    expect(objs(inputMenuItems({ run, selection: true, editable: true })).map(text)).not.toContain('Formato');
  });

  it('el tema de la cabecera: copiar, cambiar, modos y los anteriores (en gris si no puedes)', () => {
    const t = objs(topicMenuItems({ run, channel: '#noia', topic: 'hola', history: ['uno', 'dos', 'tres', 'cuatro', 'cinco', 'seis'] }));
    expect(t.map(text)).toEqual(['Copiar el tema', 'Cambiar el tema…', 'Modos y tema…', 'Temas anteriores']);
    expect((t[3].items as MenuItem[]).length).toBe(5);
    const locked = objs(topicMenuItems({ run, channel: '#noia', topic: '', history: ['uno'], locked: 'Necesitas @ en #noia' }));
    expect(locked.map(text)).not.toContain('Copiar el tema');
    expect(locked.find((x) => text(x) === 'Temas anteriores')?.disabled).toBe('Necesitas @ en #noia');
    expect(accessKeyConflicts(topicMenuItems({ run, channel: '#noia', topic: 'a&b', history: ['x & y', 'z'] }))).toEqual([]);
  });

  it('menús de las barras con letras únicas y sin «Arriba» repetido', () => {
    for (const list of [
      toolbarMenuItems(run, true), switchbarMenuItems(run, 'left'), statusbarMenuItems(run, 'bottom'),
      connectionMenuItems(run, { name: 'PruebaNet', state: 'connected' }), connectionMenuItems(run, { name: 'PruebaNet', state: 'disconnected' }),
      connectionMenuItems(run), awayMenuItems(run, false, false), windowsMenuItems(run, true),
    ]) {
      expect(accessKeyConflicts(list)).toEqual([]);
      const flat = labels(list);
      expect(flat.filter((l) => l === 'Arriba').length).toBeLessThanOrEqual(1);
    }
    expect(objs(connectionMenuItems(run, { name: 'PruebaNet', state: 'connected' })).map(text)).toEqual(['Reconectar', 'Desconectar de PruebaNet…', 'Servidores…']);
    expect(objs(awayMenuItems(run, true, true))[0].checked).toBe(true);
  });
});

const BAR: BarContext = {
  run,
  net: { name: 'PruebaNet', state: 'connected', away: false, account },
  chan: { name: '#noia', joinParts: null, lastBan: '*!*@h', op: true, services },
  active: { kind: 'channel', name: '#noia' },
  theme: 'light', compact: false, showTimestamps: true, joinParts: 'all',
  view: { toolbar: true, switchbar: true, statusbar: true, tree: false, nicks: true, switchPos: 'bottom', statusPos: 'bottom' },
  maxed: false,
  windows: [{ sid: 's', buffer: '#noia', label: '#noia', network: 'PruebaNet', active: true, unread: 0, highlight: false }],
  servicesNet: 'PruebaNet',
  dccCount: 0,
};
