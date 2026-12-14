import { describe, expect, it } from 'vitest';
import {
  FORMAT_CODES, certLabel, certMeta, countsAsUnread, formatCode, historyStep, inputIgnores, nextSort, normalizeChannels, pushRecent, shouldComplete, visibleChannels, withMention,
} from '../src/renderer/logic';

const k = (key: string, mods: Partial<{ ctrlKey: boolean; shiftKey: boolean; altKey: boolean; metaKey: boolean }> = {}) => ({
  key, ctrlKey: false, shiftKey: false, altKey: false, metaKey: false, ...mods,
});

describe('mensajes sin leer', () => {
  it('solo cuenta lo que otra persona dice ahora', () => {
    expect(countsAsUnread({ kind: 'msg' })).toBe(true);
    expect(countsAsUnread({ kind: 'action' })).toBe(true);
    expect(countsAsUnread({ kind: 'notice' })).toBe(true);
    // Lo tuyo y lo que trae el historial no son novedades.
    expect(countsAsUnread({ kind: 'msg', self: true })).toBe(false);
    expect(countsAsUnread({ kind: 'msg', history: true })).toBe(false);
    // Los sucesos del canal y las notas tampoco, pasen ahora o los cuente el historial.
    for (const kind of ['join', 'part', 'quit', 'kick', 'nick', 'topic', 'mode', 'info'] as const) {
      expect(countsAsUnread({ kind })).toBe(false);
      expect(countsAsUnread({ kind, history: true })).toBe(false);
    }
  });
});

describe('teclado de la caja de texto', () => {
  it('Ctrl+B/U/I/O/R/K dan sus códigos de formato de mIRC', () => {
    expect(formatCode(k('b', { ctrlKey: true }))).toBe('\x02');
    expect(formatCode(k('U', { ctrlKey: true }))).toBe('\x1f'); // con Bloq Mayús
    expect(formatCode(k('i', { ctrlKey: true }))).toBe('\x1d');
    expect(formatCode(k('o', { ctrlKey: true }))).toBe('\x0f');
    expect(formatCode(k('r', { ctrlKey: true }))).toBe('\x16');
    expect(formatCode(k('k', { ctrlKey: true }))).toBe('\x03');
    expect(Object.keys(FORMAT_CODES).sort()).toEqual(['b', 'i', 'k', 'o', 'r', 'u']);
  });

  it('Ctrl+Mayús+letra, AltGr (Ctrl+Alt) y la letra sola no son formato', () => {
    expect(formatCode(k('B', { ctrlKey: true, shiftKey: true }))).toBeNull();
    expect(formatCode(k('k', { ctrlKey: true, altKey: true }))).toBeNull();
    expect(formatCode(k('b'))).toBeNull();
    expect(formatCode(k('z', { ctrlKey: true }))).toBeNull();
  });

  it('Alt+flechas, AltGr y Ctrl+Z/C/V/A los deja pasar sin tocar la caja', () => {
    expect(inputIgnores(k('ArrowUp', { altKey: true }))).toBe(true);
    expect(inputIgnores(k('ArrowDown', { altKey: true }))).toBe(true);
    expect(inputIgnores(k('€', { ctrlKey: true, altKey: true }))).toBe(true);
    for (const c of ['z', 'x', 'c', 'v', 'a']) expect(inputIgnores(k(c, { ctrlKey: true }))).toBe(true);
    expect(inputIgnores(k('ArrowUp'))).toBe(false);
    expect(inputIgnores(k('Enter'))).toBe(false);
    expect(inputIgnores(k('b', { ctrlKey: true }))).toBe(false);
  });

  it('Tab solo completa tras un trozo de palabra o durante un ciclo', () => {
    expect(shouldComplete('', false)).toBe(false);
    expect(shouldComplete('hola ', false)).toBe(false);
    expect(shouldComplete('an', false)).toBe(true);
    expect(shouldComplete('hola an', false)).toBe(true);
    expect(shouldComplete('ana: ', true)).toBe(true);
  });
});

describe('historial con borrador', () => {
  it('guarda el borrador al subir y lo repone al bajar', () => {
    const items = ['tercero', 'segundo', 'primero'];
    const cur = { pos: -1, draft: '' };
    expect(historyStep(items, cur, 'borrador', 1)).toBe('tercero');
    expect(historyStep(items, cur, 'tercero', 1)).toBe('segundo');
    expect(historyStep(items, cur, 'segundo', -1)).toBe('tercero');
    expect(historyStep(items, cur, 'tercero', -1)).toBe('borrador');
    expect(historyStep(items, cur, 'borrador', -1)).toBeNull();
    expect(cur.pos).toBe(-1);
  });

  it('no pasa del final ni toca nada con el historial vacío', () => {
    const cur = { pos: -1, draft: '' };
    expect(historyStep([], cur, 'algo', 1)).toBeNull();
    expect(cur).toEqual({ pos: -1, draft: '' });
    const one = { pos: -1, draft: '' };
    expect(historyStep(['a'], one, 'x', 1)).toBe('a');
    expect(historyStep(['a'], one, 'a', 1)).toBeNull();
    expect(one.pos).toBe(0);
  });
});

describe('mencionar', () => {
  it('pone el nick al principio sin borrar el borrador', () => {
    expect(withMention('hola que tal', 'ana', ':')).toBe('ana: hola que tal');
    expect(withMention('', 'ana', ': ')).toBe('ana: ');
    expect(withMention('  hola', 'ana', ',')).toBe('ana, hola');
  });
  it('no lo repite si ya está', () => {
    expect(withMention('ana: hola', 'ana', ':')).toBe('ana: hola');
    expect(withMention('ANA: hola', 'ana', ':')).toBe('ANA: hola');
  });
});

describe('entrar en un canal', () => {
  it('añade # si falta y admite varios', () => {
    expect(normalizeChannels('ayuda')).toBe('#ayuda');
    expect(normalizeChannels('#ayuda')).toBe('#ayuda');
    expect(normalizeChannels('ayuda, #musica  &local')).toBe('#ayuda,#musica,&local');
    expect(normalizeChannels('   ')).toBe('');
  });
  it('recientes: el último primero, sin repetir y como mucho 10', () => {
    let list: string[] = [];
    for (let n = 0; n < 12; n++) list = pushRecent(list, `#c${n}`);
    expect(list).toHaveLength(10);
    expect(list[0]).toBe('#c11');
    list = pushRecent(list, '#C5');
    expect(list[0]).toBe('#C5');
    expect(list.filter((c) => c.toLowerCase() === '#c5')).toHaveLength(1);
  });
});

describe('lista de canales', () => {
  const all = [
    { name: '#musica', users: 3, topic: 'Pon tu canción' },
    { name: '&SERVER', users: 0, topic: 'Server Messages' },
    { name: '#ayuda', users: 7, topic: 'Canal de \x02ayuda\x02' },
    { name: '#Zeta', users: 3, topic: '' },
  ];
  const strip = (t: string) => t.replace(/[\x02\x03\x0f\x16\x1d\x1f]/g, '');

  it('quita &SERVER y ordena por usuarios (de más a menos) por defecto', () => {
    expect(visibleChannels(all, '', { key: 'users', dir: -1 }).map((c) => c.name)).toEqual(['#ayuda', '#musica', '#Zeta']);
  });
  it('ordena por nombre sin distinguir mayúsculas y al revés', () => {
    expect(visibleChannels(all, '', { key: 'name', dir: 1 }).map((c) => c.name)).toEqual(['#ayuda', '#musica', '#Zeta']);
    expect(visibleChannels(all, '', { key: 'name', dir: -1 }).map((c) => c.name)).toEqual(['#Zeta', '#musica', '#ayuda']);
  });
  it('filtra por nombre o por tema sin formato', () => {
    expect(visibleChannels(all, 'AYUDA', { key: 'users', dir: -1 }, strip).map((c) => c.name)).toEqual(['#ayuda']);
    expect(visibleChannels(all, 'canción', { key: 'users', dir: -1 }).map((c) => c.name)).toEqual(['#musica']);
    expect(visibleChannels(all, 'server', { key: 'users', dir: -1 })).toEqual([]);
  });
  it('pulsar la misma cabecera invierte; otra empieza por su orden natural', () => {
    expect(nextSort({ key: 'users', dir: -1 }, 'users')).toEqual({ key: 'users', dir: 1 });
    expect(nextSort({ key: 'users', dir: -1 }, 'name')).toEqual({ key: 'name', dir: 1 });
    expect(nextSort({ key: 'name', dir: 1 }, 'users')).toEqual({ key: 'users', dir: -1 });
  });
});

describe('certificados de cliente en la interfaz', () => {
  const fp = '606e0f27e4701bb299e8f86f7015bbf726164f9d14d04ff85cab73d26cbb1388';
  it('se nombran por su nombre y el principio de la huella', () => {
    expect(certLabel({ name: 'RogerNet', fp })).toBe('RogerNet · 606e0f27…');
    expect(certLabel({ name: 'RogerNet', fp, locked: true })).toBe('RogerNet · 606e0f27… (no disponible)');
  });
  it('sus datos en una línea: clave, cuándo se guardó y hasta cuándo vale', () => {
    const created = new Date(2026, 11, 14, 10).getTime();
    const expires = new Date(2046, 11, 9, 10).getTime();
    expect(certMeta({ keyType: 'ECDSA P-256', created, expires }, created)).toBe('ECDSA P-256 · guardado el 14/12/2026 · vale hasta el 09/12/2046');
    expect(certMeta({ keyType: 'RSA 2048', created: 0, expires }, expires + 1)).toBe('RSA 2048 · caducó el 09/12/2046');
  });
});
