import { describe, expect, it } from 'vitest';
import { MenuItem, MenuItemObj, accessKeyConflicts, normalizeItem, parseLabel } from '../src/renderer/menu-model';
import { NickMenuContext, canModerate, canOp, nickMenuItems, nickMenuLabel } from '../src/renderer/nickmenu';

const services = { bot: 'ChanServ', items: [['Dar op', () => undefined], ['Quitar op', () => undefined]] as MenuItem[] };
const account = { bot: 'NickServ', items: [['Identificarme…', () => undefined]] as MenuItem[] };

function ctx(over: Partial<NickMenuContext> = {}): NickMenuContext {
  return {
    run: () => undefined,
    targets: [{ nick: 'ana', prefix: '' }],
    me: 'yo',
    chan: { name: '#noia', myPrefix: '@', halfop: true, quiet: true, bans: ['*!*@127.0.0.1'] },
    userhost: '~ana@127.0.0.1',
    masks: ['*!~ana@127.0.0.1', '*!*ana@127.0.0.1', '*!*@127.0.0.1', '*!*ana@127.0.0.*', '*!*@127.0.0.*'],
    ignored: false,
    notify: false,
    away: false,
    ircop: true,
    askOp: 'ChanServ',
    services,
    account,
    scripts: [],
    ...over,
  };
}

const ana = (prefix: string) => ({ targets: [{ nick: 'ana', prefix }] });
const chan = (myPrefix: string, extra: Partial<NonNullable<NickMenuContext['chan']>> = {}) =>
  ({ chan: { name: '#noia', myPrefix, halfop: true, quiet: true, bans: ['*!*@127.0.0.1'], ...extra } });

/** Situaciones que cambian el menú: tu prefijo, el suyo, servicios, IRCop, tú mismo, varios… */
const SINGLE: NickMenuContext[] = [
  ctx(),
  ctx({ ...ana('@') }),
  ctx({ ...ana('@%+') }),
  ctx({ ...ana('+'), ...chan('%') }),
  ctx({ ...chan(''), askOp: undefined }),
  ctx({ ...chan('') }),
  ctx({ ...chan('@', { halfop: false, quiet: false, bans: [] }), ircop: false, services: undefined }),
  ctx({ chan: undefined }),
  ctx({ ignored: true, notify: true }),
];
const SELF: NickMenuContext[] = [
  ctx({ targets: [{ nick: 'yo', prefix: '@' }], ...chan('@') }),
  ctx({ targets: [{ nick: 'yo', prefix: '%+' }], ...chan('%+') }),
  ctx({ targets: [{ nick: 'yo', prefix: '' }], ...chan('') }),
  ctx({ targets: [{ nick: 'YO', prefix: '' }], ...chan(''), askOp: undefined, account: undefined, away: true }),
  ctx({ targets: [{ nick: 'yo', prefix: '' }], chan: undefined }),
];
const three = [{ nick: 'ana', prefix: '@' }, { nick: 'luis', prefix: '+' }, { nick: 'pepe', prefix: '' }];
const MULTI: NickMenuContext[] = [
  ctx({ targets: three }),
  ctx({ targets: three, ...chan('') }),
  ctx({ targets: three, ...chan('%') }),
  ctx({ targets: three, ignored: true }),
];

/** Alternativas excluyentes del mismo hueco (Dar o Quitar): pueden compartir letra. */
const SLOT: Record<string, string> = { deop: 'op', devoice: 'voice', dehalfop: 'halfop' };

/** Menú de una variante con cada elemento marcado con la acción que ejecuta. */
function tagged(c: NickMenuContext): MenuItem[] {
  let last = '';
  const spy: NickMenuContext = { ...c, run: (id) => void (last = id) };
  const tag = (list: MenuItem[]): MenuItem[] => list.map((raw) => {
    const it = normalizeItem(raw);
    if (!it || it.header) return raw;
    if (it.items) {
      const sub = typeof it.items === 'function' ? it.items() : it.items;
      return { ...it, items: Array.isArray(sub) ? tag(sub) : [] };
    }
    last = '';
    it.run?.();
    return { ...it, slot: last ? SLOT[last] ?? last : parseLabel(it.label).text } as MenuItem;
  });
  return tag(nickMenuItems(spy));
}

/** Une las variantes por hueco, nivel a nivel, para comprobar que ninguna letra se repite en ninguna situación. */
function union(lists: MenuItem[][]): MenuItem[] {
  const bySlot = new Map<string, MenuItem>();
  for (const list of lists) {
    for (const raw of list) {
      const it = normalizeItem(raw);
      if (!it || it.header) continue;
      const sub = typeof it.items === 'function' ? it.items() : it.items;
      const slot = Array.isArray(sub) ? `sub:${parseLabel(it.label).text}` : (it as unknown as { slot: string }).slot;
      const prev = bySlot.get(slot);
      const prevSub = prev && Array.isArray(normalizeItem(prev)?.items) ? (normalizeItem(prev)!.items as MenuItem[]) : [];
      if (Array.isArray(sub)) bySlot.set(slot, { label: it.label, items: union([prevSub, sub]) });
      else if (!prev) bySlot.set(slot, { label: it.label, slot, disabled: it.disabled } as MenuItem);
      else if (parseLabel(normalizeItem(prev)!.label).key !== parseLabel(it.label).key) bySlot.set(`${slot}|${it.label}`, { label: it.label, slot: `${slot}|${it.label}` } as MenuItem);
    }
  }
  return [...bySlot.values()];
}

const objs = (c: NickMenuContext) => nickMenuItems(c).map((i) => normalizeItem(i)).filter((i): i is MenuItemObj => !!i);
const texts = (c: NickMenuContext) => objs(c).map((i) => parseLabel(i.label).text);
const find = (c: NickMenuContext, text: string) => objs(c).find((i) => parseLabel(i.label).text === text);

describe('menú del nick', () => {
  for (const [name, variants] of [['otro usuario', SINGLE], ['yo mismo', SELF], ['varios', MULTI]] as const) {
    it(`${name}: ninguna letra de acceso se repite en un nivel, con todas las variantes juntas`, () => {
      const all = union(variants.map(tagged));
      expect(accessKeyConflicts(all)).toEqual([]);
      // Todo lo que se puede ejecutar o abrir lleva letra (salvo los servicios de la red, que define el perfil).
      const walk = (list: MenuItem[], inServices = false): string[] => list.flatMap((raw) => {
        const it = normalizeItem(raw);
        if (!it || it.header || inServices) return [];
        const sub = Array.isArray(it.items) ? walk(it.items, /Servicios|cuenta/.test(it.label)) : [];
        return [...(parseLabel(it.label).key || it.disabled ? [] : [it.label]), ...sub];
      });
      expect(walk(all)).toEqual([]);
    });
  }

  it('las letras que prometen los atajos: Menú + C, F, M, N, I, O, V, X, T, L', () => {
    const keys = Object.fromEntries(objs(ctx()).filter((i) => !i.header).map((i) => [parseLabel(i.label).key, parseLabel(i.label).text]));
    expect(keys).toMatchObject({
      c: 'Conversación privada', f: 'Información', m: 'Mencionar', n: 'Copiar el nick', i: 'Ignorar a ana', o: 'Dar op', v: 'Dar voz',
      x: 'Expulsar…', t: 'Vetar y expulsar…', l: 'Más control', u: 'Usuario', r: 'Operador de red', s: 'Servicios del canal',
    });
  });

  it('cabecera con el nick, su prefijo y su máquina; nombre accesible con su papel', () => {
    const c = ctx({ ...ana('@') });
    expect(objs(c)[0]).toMatchObject({ header: true, label: 'ana · @ · ~ana@127.0.0.1' });
    expect(nickMenuLabel(c)).toBe('Acciones para ana, operador');
    expect(nickMenuLabel(ctx())).toBe('Acciones para ana');
    expect(nickMenuLabel(ctx({ targets: three }))).toBe('Acciones para 3 usuarios');
  });

  it('Dar o Quitar según su prefijo, nunca los dos', () => {
    expect(texts(ctx())).toEqual(expect.arrayContaining(['Dar op', 'Dar voz']));
    expect(texts(ctx())).not.toContain('Quitar op');
    const op = texts(ctx({ ...ana('@+') }));
    expect(op).toEqual(expect.arrayContaining(['Quitar op', 'Quitar voz']));
    expect(op).not.toContain('Dar op');
    // Vetar y expulsar enseña la máscara real.
    expect(find(ctx(), 'Vetar y expulsar…')?.hint).toBe('*!*@127.0.0.1');
  });

  it('siendo % solo voz y expulsar; media op y silenciar solo si la red los admite', () => {
    const half = texts(ctx({ ...chan('%') }));
    expect(half).not.toContain('Dar op');
    expect(half).toEqual(expect.arrayContaining(['Dar voz', 'Expulsar…', 'Vetar y expulsar…']));
    const more = (c: NickMenuContext) => (find(c, 'Más control')!.items as MenuItem[]).map((i) => normalizeItem(i) && parseLabel(normalizeItem(i)!.label).text);
    expect(more(ctx())).toEqual(expect.arrayContaining(['Dar media op', 'Silenciar', 'Quitar veto']));
    const plain = more(ctx({ ...chan('@', { halfop: false, quiet: false, bans: [] }) }));
    expect(plain).not.toContain('Dar media op');
    expect(plain).not.toContain('Silenciar');
    expect(plain).not.toContain('Quitar veto');
  });

  it('sin @: una fila gris con el motivo y «Pedir op» si hay servicios', () => {
    const c = ctx({ ...chan('') });
    expect(find(c, 'Moderar')).toMatchObject({ disabled: 'Necesitas @ en #noia' });
    expect(find(c, 'Pedir op')).toMatchObject({ hint: 'ChanServ' });
    expect(texts(c)).not.toContain('Expulsar…');
    expect(texts(ctx({ ...chan(''), askOp: undefined }))).not.toContain('Pedir op');
  });

  it('el bloque de operador de red solo sale con +o; los servicios, al final', () => {
    expect(texts(ctx({ ircop: false }))).not.toContain('Operador de red');
    const all = texts(ctx());
    expect(all.indexOf('Servicios del canal')).toBe(all.length - 1);
    expect(all.indexOf('Operador de red')).toBeGreaterThan(all.indexOf('Usuario'));
    expect(texts(ctx({ services: undefined }))).not.toContain('Servicios del canal');
  });

  it('Ignorar es una casilla en el primer nivel', () => {
    expect(find(ctx(), 'Ignorar a ana')).toMatchObject({ checked: false });
    expect(find(ctx({ ignored: true }), 'Ignorar a ana')).toMatchObject({ checked: true });
  });

  it('sobre mí mismo: sin privado, sin expulsarme y con Quitarme op o Darme op', () => {
    const op = texts(SELF[0]);
    expect(op).toEqual(expect.arrayContaining(['Información', 'Cambiar de nick…', 'Ausente', 'Copiar el nick', 'Quitarme op', 'Mi cuenta']));
    for (const t of ['Conversación privada', 'Expulsar…', 'Vetar y expulsar…', 'Mencionar', 'Usuario']) expect(op).not.toContain(t);
    expect(texts(SELF[1])).toEqual(expect.arrayContaining(['Quitarme media op', 'Quitarme voz']));
    expect(find(SELF[2], 'Darme op')).toMatchObject({ hint: 'ChanServ' });
    expect(texts(SELF[3])).not.toContain('Darme op');
    expect(find(SELF[3], 'Ausente')).toMatchObject({ checked: true });
  });

  it('con varios: cabecera, acciones en gris sin @ y solo sobre quien procede', () => {
    const got: [string, string[]][] = [];
    const c = ctx({ targets: three, run: (id, nicks) => void got.push([id, nicks]) });
    expect(objs(c)[0]).toMatchObject({ header: true, label: '3 usuarios seleccionados' });
    for (const i of objs(c)) if (!i.header && !i.disabled) i.run?.();
    expect(got).toEqual(expect.arrayContaining([
      ['op', ['luis', 'pepe']], ['deop', ['ana']], ['voice', ['ana', 'pepe']], ['devoice', ['luis']], ['kick', ['ana', 'luis', 'pepe']],
    ]));
    const off = objs(ctx({ targets: three, ...chan('') })).filter((i) => i.disabled).map((i) => parseLabel(i.label).text);
    expect(off).toEqual(['Dar op', 'Quitar op', 'Dar voz', 'Quitar voz', 'Expulsar…', 'Vetar y expulsar…']);
    const half = objs(ctx({ targets: three, ...chan('%') })).filter((i) => i.disabled).map((i) => parseLabel(i.label).text);
    expect(half).toEqual(['Dar op', 'Quitar op']);
  });

  it('sin jerga IRC en las etiquetas y como mucho 2 niveles de submenú', () => {
    const walk = (list: MenuItem[], depth: number): void => {
      for (const raw of list) {
        const it = normalizeItem(raw);
        if (!it || it.header) continue;
        expect(parseLabel(it.label).text).not.toMatch(/\b(DCC|CTCP|NickServ|ChanServ|whois|whowas|notify|KILL|K-line)\b|[()]/);
        if (Array.isArray(it.items) && !/Servicios|cuenta/.test(it.label)) {
          expect(depth).toBeLessThan(2);
          walk(it.items, depth + 1);
        }
      }
    };
    for (const c of [...SINGLE, ...SELF, ...MULTI]) walk(nickMenuItems(c), 0);
  });

  it('quién puede moderar', () => {
    expect(canOp('@')).toBe(true);
    expect(canOp('~')).toBe(true);
    expect(canOp('%+')).toBe(false);
    expect(canModerate('%')).toBe(true);
    expect(canModerate('+')).toBe(false);
  });
});
