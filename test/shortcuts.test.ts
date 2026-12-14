import fs from 'node:fs';
import { describe, expect, it } from 'vitest';
import { MenuItem, accessKeyConflicts, normalizeItem, parseLabel } from '../src/renderer/menu-model';
import { BAR_MENUS, BarContext, barMenu } from '../src/renderer/menubar';
import {
  FORMAT_LETTERS, MENUBAR_LETTERS, SHORTCUTS, Shortcut, findShortcut, isAltGr, keyText, nextWithActivity, parseCombo, shortcutConflicts,
  zoomStep,
} from '../src/renderer/shortcuts';

const press = (key: string, mods: { ctrl?: boolean; shift?: boolean; alt?: boolean; altGraph?: boolean } = {}) =>
  findShortcut({ key, ctrlKey: !!mods.ctrl, shiftKey: !!mods.shift, altKey: !!mods.alt, altGraph: mods.altGraph })?.id;

describe('tabla de atajos', () => {
  it('no tiene teclas repetidas ni pisa la barra de menús, el formato de mIRC o F10', () => {
    expect(shortcutConflicts()).toEqual([]);
  });

  it('detecta teclas repetidas y choques', () => {
    const bad: Shortcut[] = [
      { id: 'a', keys: ['Ctrl+J'], label: '', section: 'Ventanas' },
      { id: 'b', keys: ['Ctrl+J'], label: '', section: 'Ventanas' },
      { id: 'c', keys: ['Alt+S'], label: '', section: 'Ventanas' },
      { id: 'd', keys: ['Ctrl+Mayús+K'], label: '', section: 'Ventanas' },
      { id: 'e', keys: ['F10'], label: '', section: 'Ventanas' },
    ];
    const out = shortcutConflicts(bad);
    expect(out).toHaveLength(4);
    expect(out.join('\n')).toMatch(/Ctrl\+J: a y b/);
    expect(out.join('\n')).toMatch(/Alt\+S: choca con la barra/);
    expect(out.join('\n')).toMatch(/formato/);
    expect(out.join('\n')).toMatch(/F10/);
  });

  it('lee las combinaciones como se escriben en la interfaz', () => {
    expect(parseCombo('Ctrl+Mayús+J')).toEqual({ ctrl: true, shift: true, alt: false, key: 'j' });
    expect(parseCombo('Ctrl++')).toEqual({ ctrl: true, shift: false, alt: false, key: '+' });
    expect(parseCombo('Alt+↓').key).toBe('arrowdown');
    expect(parseCombo('F6')).toEqual({ ctrl: false, shift: false, alt: false, key: 'f6' });
  });

  it('encuentra el atajo de cada tecla, con e.key', () => {
    expect(press('j', { ctrl: true })).toBe('join');
    expect(press('J', { ctrl: true, shift: true })).toBe('chanList');
    expect(press('Tab', { ctrl: true })).toBe('nextWin');
    expect(press('Tab', { ctrl: true, shift: true })).toBe('prevWin');
    expect(press('ArrowDown', { alt: true })).toBe('nextWin');
    expect(press('3', { ctrl: true })).toBe('win3');
    expect(press('.', { ctrl: true })).toBe('nextActive');
    expect(press('g', { ctrl: true })).toBe('goto');
    expect(press('w', { ctrl: true })).toBe('closeWin');
    expect(press('e', { alt: true })).toBe('servers');
    expect(press('o', { alt: true })).toBe('settings');
    expect(press(',', { ctrl: true })).toBe('settings');
    expect(press('F1')).toBe('help');
    expect(press('F6')).toBe('zoneNext');
    expect(press('F6', { shift: true })).toBe('zonePrev');
    // Ctrl+F6 y Ctrl+Mayús+F6: alias fijos de F6, aunque F6 tenga un comando asignado.
    expect(press('F6', { ctrl: true })).toBe('zoneNext');
    expect(press('F6', { ctrl: true, shift: true })).toBe('zonePrev');
    // Zoom: Ctrl++ en teclado español, Ctrl+= o Ctrl+Mayús+= en inglés.
    expect(press('+', { ctrl: true })).toBe('zoomIn');
    expect(press('=', { ctrl: true })).toBe('zoomIn');
    expect(press('+', { ctrl: true, shift: true })).toBe('zoomIn');
    expect(press('-', { ctrl: true })).toBe('zoomOut');
    expect(press('0', { ctrl: true })).toBe('zoomReset');
  });

  it('no ejecuta lo que gestionan otros (formato, edición, barra de menús)', () => {
    for (const k of FORMAT_LETTERS) expect(press(k, { ctrl: true })).toBeUndefined();
    expect(press('c', { ctrl: true })).toBeUndefined();
    expect(press('s', { alt: true })).toBeUndefined();
    expect(press('F10')).toBeUndefined();
    expect(press('F10', { shift: true })).toBeUndefined();
    expect(press('j')).toBeUndefined();
    expect(press('J', { ctrl: true })).toBe('join'); // Bloq Mayús: sigue siendo Ctrl+J
    expect(press('j', { ctrl: true, alt: true })).toBeUndefined();
  });

  it('ignora AltGr (€, @, #) en cualquier sistema', () => {
    expect(isAltGr({ key: 'AltGraph', ctrlKey: false, altKey: false, shiftKey: false })).toBe(true);
    expect(press('e', { ctrl: true, alt: true })).toBeUndefined(); // Windows: AltGr = Ctrl+Alt
    expect(press('€', { altGraph: true })).toBeUndefined();
    expect(press('e', { alt: true, altGraph: true })).toBeUndefined();
    expect(press('o', { alt: true, ctrl: true })).toBeUndefined();
  });

  it('ningún Alt+letra global coincide con una letra de la barra', () => {
    for (const s of SHORTCUTS.filter((x) => !x.builtin)) {
      for (const k of s.keys) {
        const c = parseCombo(k);
        if (c.alt && /^\p{L}$/u.test(c.key)) expect(MENUBAR_LETTERS).not.toContain(c.key);
      }
    }
  });

  it('da el texto de la columna de atajos', () => {
    expect(keyText('chanList')).toBe('Ctrl+Mayús+J');
    expect(keyText('nada')).toBeUndefined();
  });

  it('zoom por niveles y siguiente ventana con actividad', () => {
    expect(zoomStep(1, 1)).toBe(1.1);
    expect(zoomStep(1, -1)).toBe(0.9);
    expect(zoomStep(1.5, 0)).toBe(1);
    expect(zoomStep(3, 1)).toBe(3);
    expect(zoomStep(0.5, -1)).toBe(0.5);
    const w = (unread: number, highlight = false) => ({ unread, highlight });
    expect(nextWithActivity([w(0), w(2), w(0), w(1, true)], 0)).toBe(3); // primero las menciones
    expect(nextWithActivity([w(0), w(2), w(0), w(1)], 1)).toBe(3);
    expect(nextWithActivity([w(0), w(0)], 0)).toBe(-1);
  });
});

// ------------------------------------------------------------- barra de menús

function ctx(over: Partial<BarContext> = {}): BarContext {
  return {
    run: () => undefined,
    net: { name: 'PruebaNet', state: 'connected', away: false, account: { bot: 'NickServ', items: [['Identificarme…', () => 0]] } },
    chan: { name: '#noia', joinParts: null, lastBan: '*!*@h', services: { bot: 'ChanServ', items: [['Darme op', () => 0]] } },
    active: { kind: 'channel', name: '#noia' },
    theme: 'light', compact: false, showTimestamps: true, joinParts: 'all',
    view: { toolbar: true, switchbar: true, statusbar: true, tree: false, nicks: true, switchPos: 'bottom', statusPos: 'bottom' },
    maxed: true,
    windows: [
      { sid: 'local', buffer: '*', label: 'Consola', network: 'Onda', active: false, unread: 0, highlight: false },
      { sid: 's1', buffer: '*', label: '127.0.0.1', network: 'PruebaNet', active: false, unread: 0, highlight: false },
      { sid: 's1', buffer: '#noia', label: '#noia', network: 'PruebaNet', active: true, unread: 3, highlight: true },
    ],
    servicesNet: 'PruebaNet',
    dccCount: 0,
    ...over,
  };
}

/** Todas las variantes que cambian un menú: conectado o no, ausente, en un canal o no, con o sin servicios… */
const VARIANTS: BarContext[] = [
  ctx(),
  ctx({ net: { name: 'PruebaNet', state: 'disconnected', away: false } }),
  ctx({ net: { name: 'PruebaNet', state: 'connected', away: true } }),
  ctx({ net: undefined, chan: undefined, active: { kind: 'console', name: '*' }, servicesNet: undefined }),
  ctx({ chan: { name: '#a&b', joinParts: 'none' }, active: { kind: 'channel', name: '#a&b' } }),
  ctx({ chan: undefined, active: { kind: 'query', name: 'ana' }, dccCount: 2 }),
  // Operador de red: con datos para pedirlo, siéndolo ya, y sin conexión.
  ctx({ net: { name: 'PruebaNet', state: 'connected', away: false, oper: 'can' } }),
  ctx({ net: { name: 'PruebaNet', state: 'connected', away: false, oper: 'is' } }),
  ctx({ net: { name: 'PruebaNet', state: 'disconnected', away: false, oper: 'can' } }),
];

/** Une las variantes de un menú en un solo nivel (con submenús ya resueltos) para comprobar las letras. */
function union(lists: MenuItem[][]): MenuItem[] {
  const bySlot = new Map<string, MenuItem>();
  for (const list of lists) {
    for (const raw of list) {
      const it = normalizeItem(raw);
      if (!it || it.header) continue;
      const sub = typeof it.items === 'function' ? it.items() : it.items;
      const slot = Array.isArray(sub) ? `sub:${parseLabel(it.label).text}` : (it as unknown as { slot: string }).slot ?? it.label;
      const prev = bySlot.get(slot);
      const prevSub = prev && Array.isArray(normalizeItem(prev)?.items) ? (normalizeItem(prev)!.items as MenuItem[]) : [];
      if (Array.isArray(sub)) bySlot.set(slot, { label: it.label, items: union([prevSub, sub]) });
      else if (!prev) bySlot.set(slot, { label: it.label, slot } as MenuItem);
      else if (parseLabel(normalizeItem(prev)!.label).key !== parseLabel(it.label).key) bySlot.set(`${slot}|${it.label}`, { label: it.label, slot: `${slot}|${it.label}` } as MenuItem);
    }
  }
  return [...bySlot.values()];
}

/** Menú de una variante, con cada elemento marcado con la acción que ejecuta. */
function tagged(name: (typeof BAR_MENUS)[number], c: BarContext): MenuItem[] {
  let last = '';
  const spy: BarContext = { ...c, run: (id, arg) => void (last = `${id}:${arg ?? ''}`) };
  const tag = (list: MenuItem[]): MenuItem[] => list.map((raw) => {
    const it = normalizeItem(raw);
    if (!it || it.header) return raw;
    if (it.items) {
      const sub = typeof it.items === 'function' ? it.items() : it.items;
      return { ...it, items: Array.isArray(sub) ? tag(sub) : [] };
    }
    last = '';
    it.run?.();
    return { ...it, slot: last || parseLabel(it.label).text } as MenuItem;
  });
  return tag(barMenu(name, spy));
}

describe('barra de menús', () => {
  it('las letras de la barra son únicas y son las de MENUBAR_LETTERS', () => {
    expect(new Set(MENUBAR_LETTERS).size).toBe(BAR_MENUS.length);
  });

  for (const name of BAR_MENUS) {
    it(`«${name}»: ninguna letra de acceso se repite, con todas sus variantes juntas`, () => {
      const all = union(VARIANTS.map((c) => tagged(name, c)));
      expect(accessKeyConflicts(all)).toEqual([]);
      // Toda entrada con acción o submenú lleva letra de acceso (salvo las ventanas abiertas y los servicios).
      const missing = all.map((i) => normalizeItem(i)!).filter((i) => !parseLabel(i.label).key).map((i) => i.label);
      expect(missing).toEqual([]);
    });
  }

  it('Ver cabe en 16 filas y tiene los temas como radios arriba', () => {
    const ver = barMenu('ver', ctx());
    expect(ver.filter(Boolean).length).toBeLessThanOrEqual(16); // los separadores no son filas
    // Las casillas no van pegadas a los radios del tema (no parecen un cuarto tema).
    const i = ver.findIndex((x) => /Clásico/.test(parseLabel(normalizeItem(x)?.label ?? '').text));
    expect(i).toBeGreaterThan(0);
    expect(ver[i + 1]).toBeNull();
    const radios = ver.map((i) => normalizeItem(i)).filter((i) => i?.radio);
    expect(radios.map((r) => parseLabel(r!.label).text)).toEqual(['Claro', 'Oscuro', 'Clásico (mIRC)']);
    expect(radios.filter((r) => r!.checked)).toHaveLength(1);
  });

  it('Servidor: Conectar o Desconectar según el estado; Reconectar siempre', () => {
    const labels = (c: BarContext) => barMenu('servidor', c).map((i) => normalizeItem(i)?.label ?? '---');
    const on = labels(ctx());
    expect(on).toContain('&Desconectar de PruebaNet…');
    expect(on).not.toContain('&Conectar a PruebaNet');
    expect(on).toContain('&Reconectar');
    expect(on).toContain('&Mi cuenta');
    const off = labels(VARIANTS[1]);
    expect(off).toContain('&Conectar a PruebaNet');
    expect(off).not.toContain('&Desconectar de PruebaNet…');
    expect(off).toContain('&Reconectar');
    expect(off).not.toContain('&Mi cuenta');
  });

  it('Servidor: el estado de operador solo sale en las redes donde lo eres o tienes datos para pedirlo', () => {
    const items = (c: BarContext) => barMenu('servidor', c).map((i) => normalizeItem(i)).filter(Boolean);
    const oper = (c: BarContext) => items(c).filter((i) => /operador/.test(i!.label));
    expect(oper(ctx())).toEqual([]);
    expect(oper(VARIANTS[1])).toEqual([]);
    const can = oper(ctx({ net: { name: 'PruebaNet', state: 'connected', away: false, oper: 'can' } }));
    expect(can.map((i) => [i!.label, i!.disabled])).toEqual([['&Pedir el estado de operador', undefined]]);
    const off = oper(ctx({ net: { name: 'PruebaNet', state: 'disconnected', away: false, oper: 'can' } }));
    expect(off.map((i) => [i!.label, i!.disabled])).toEqual([['&Pedir el estado de operador', 'Sin conexión']]);
    const is = oper(ctx({ net: { name: 'PruebaNet', state: 'connected', away: false, oper: 'is' } }));
    expect(is.map((i) => i!.label)).toEqual(['De&jar el estado de operador']);
    const ran: string[] = [];
    const spy = (o: 'can' | 'is'): BarContext => ctx({ run: (id) => void ran.push(id), net: { name: 'PruebaNet', state: 'connected', away: false, oper: o } });
    void oper(spy('can'))[0]!.run!();
    void oper(spy('is'))[0]!.run!();
    expect(ran).toEqual(['oper', 'deoper']);
  });

  it('Canal en gris (con el motivo) fuera de un canal; Entrar y Lista siempre activos', () => {
    const items = barMenu('canal', VARIANTS[5]).map((i) => normalizeItem(i)).filter(Boolean);
    const enabled = items.filter((i) => !i!.disabled && !i!.header).map((i) => parseLabel(i!.label).text);
    expect(enabled).toEqual(['Entrar en un canal…', 'Lista de canales…', 'Conversación privada…']);
    for (const i of items.filter((x) => x!.disabled)) expect(i!.disabled).toBe('Abre un canal');
    // Dentro de un canal, «Salir de #noia» y los servicios al final del bloque del canal.
    const inChan = barMenu('canal', ctx()).map((i) => normalizeItem(i)?.label ?? '---');
    expect(inChan).toContain('&Salir de #noia');
    expect(inChan.indexOf('Servi&cios del canal')).toBe(inChan.indexOf('---', 4) - 1);
  });

  it('la jerga IRC va en la pista, nunca en la etiqueta', () => {
    for (const name of BAR_MENUS) {
      for (const c of VARIANTS) {
        const walk = (list: MenuItem[]) => {
          for (const raw of list) {
            const it = normalizeItem(raw);
            if (!it || it.header) continue;
            expect(parseLabel(it.label).text).not.toMatch(/\b(DCC|CTCP|NickServ|ChanServ|whois|cycle|notify)\b/);
            if (Array.isArray(it.items)) walk(it.items);
          }
        };
        walk(barMenu(name, c));
      }
    }
  });

  it('toda acción que lanza la barra existe en la tabla de acciones de la interfaz', () => {
    // La barra solo conoce el nombre de la acción: si falta en la tabla, la entrada del menú no hace nada.
    const src = fs.readFileSync('src/renderer/app.ts', 'utf8');
    const from = src.indexOf('const ACTIONS');
    const table = src.slice(from, src.indexOf('\n};', from));
    const known = new Set([...table.matchAll(/^  ([A-Za-z]\w*): /gm)].map((m) => m[1]));
    for (let n = 1; n <= 9; n++) known.add(`win${n}`);
    expect(known.has('servers')).toBe(true);
    const used = new Set<string>();
    const walk = (list: MenuItem[]) => {
      for (const raw of list) {
        const it = normalizeItem(raw);
        if (!it || it.header) continue;
        const sub = typeof it.items === 'function' ? it.items() : it.items;
        if (Array.isArray(sub)) walk(sub);
        else it.run?.();
      }
    };
    for (const name of BAR_MENUS) for (const c of VARIANTS) walk(barMenu(name, { ...c, run: (id) => void used.add(id) }));
    expect(used.size).toBeGreaterThan(40);
    expect([...used].filter((id) => !known.has(id))).toEqual([]);
  });

  it('los atajos que enseñan los menús salen de la tabla', () => {
    const keys = new Set(SHORTCUTS.flatMap((s) => s.keys));
    for (const name of BAR_MENUS) {
      const walk = (list: MenuItem[]) => {
        for (const raw of list) {
          const it = normalizeItem(raw);
          if (it?.key) for (const k of it.key.split(' / ')) expect(keys.has(k) || /^Ctrl\+[1-9]$/.test(k)).toBe(true);
          if (Array.isArray(it?.items)) walk(it.items);
        }
      };
      walk(barMenu(name, ctx()));
    }
  });
});
