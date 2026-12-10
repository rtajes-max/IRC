import { describe, expect, it } from 'vitest';
import {
  MenuItem, accessKeyConflicts, ariaKeys, autoAccessKeys, fold, inTriangle, literal, normalizeItem, parseLabel, placeBox, typeahead,
} from '../src/renderer/menu-model';

describe('modelo de menú', () => {
  it('las tuplas antiguas pasan a objeto', () => {
    const run = () => 1;
    expect(normalizeItem(['Abrir', run])).toEqual({ label: 'Abrir', run });
    expect(normalizeItem(['Título', null])).toEqual({ label: 'Título', header: true });
    expect(normalizeItem(['Sub', [['A', run]]])).toEqual({ label: 'Sub', items: [['A', run]] });
    expect(normalizeItem(null)).toBeNull();
    const obj = { label: 'X', checked: true };
    expect(normalizeItem(obj)).toBe(obj);
  });

  it('separa la letra de acceso; && es un & literal', () => {
    expect(parseLabel('Vetar y e&xpulsar…')).toEqual({ text: 'Vetar y expulsar…', index: 9, key: 'x' });
    expect(parseLabel('Á&rbol de redes').key).toBe('r');
    expect(parseLabel('&Árbol').key).toBe('a'); // sin tilde
    expect(parseLabel('Quitar el ú&ltimo veto').key).toBe('l');
    expect(parseLabel('Tom && Jerry')).toEqual({ text: 'Tom & Jerry', index: -1, key: '' });
    expect(parseLabel('Sin letra')).toEqual({ text: 'Sin letra', index: -1, key: '' });
    expect(parseLabel('A & B').key).toBe(''); // & seguido de espacio no marca nada
    expect(parseLabel(`Canal ${literal('&local')}`).text).toBe('Canal &local');
    expect(parseLabel(`Canal ${literal('&local')}`).key).toBe('');
    expect(fold('Ñandú')).toBe('ñandu');
  });

  it('detecta letras de acceso repetidas en un mismo nivel, también en submenús', () => {
    const ok: MenuItem[] = [
      { label: 'Conversación &privada' }, { label: 'In&formación' }, { label: '&Ignorar a ana', checked: false }, null,
      { label: 'Más &control', items: [{ label: '&Vetar su máquina' }, { label: 'Vetar su &nick' }] },
      ['&Usuario', [['&Información ampliada', null], ['&Invitar…', () => 0]]], // la cabecera no cuenta
    ];
    expect(accessKeyConflicts(ok)).toEqual([]);
    const bad: MenuItem[] = [
      { label: '&Información' }, { label: '&Ignorar a ana' }, { label: 'E&xpulsar…' }, { label: 'Vetar y e&xpulsar…' },
      { label: 'Más', items: [{ label: '&Vetar' }, { label: '&Volver' }] },
    ];
    expect(accessKeyConflicts(bad)).toEqual([
      'Más: v (Vetar, Volver)',
      'raíz: i (Información, Ignorar a ana)',
      'raíz: x (Expulsar…, Vetar y expulsar…)',
    ]);
    // Las variantes condicionales (Dar|Quitar, Conectar|Desconectar) se comprueban juntas: basta con pasar su unión.
    const union: MenuItem[] = [{ label: '&Conectar a PruebaNet' }, { label: '&Desconectar de PruebaNet…' }, { label: '&Cerrar ventana' }];
    expect(accessKeyConflicts(union)).toEqual(['raíz: c (Conectar a PruebaNet, Cerrar ventana)']);
  });

  it('typeahead: una letra de acceso única ejecuta; si se repite, salta y cicla', () => {
    const e = [
      { label: 'Conversación &privada' }, { label: 'In&formación' }, { label: '&Copiar el nick' }, { label: 'Más &control' },
      { label: 'Ex&pulsar', disabled: true }, { label: '&Usuario' },
    ];
    expect(typeahead(e, 0, 'u')).toEqual({ index: 5, activate: true });
    expect(typeahead(e, 0, 'f')).toEqual({ index: 1, activate: true });
    // «c»: letra de Copiar y de Más control y además inicial de Conversación → solo salta, por orden
    expect(typeahead(e, -1, 'c')).toEqual({ index: 0, activate: false });
    expect(typeahead(e, 0, 'c')).toEqual({ index: 2, activate: false });
    expect(typeahead(e, 2, 'cc')).toEqual({ index: 3, activate: false });
    expect(typeahead(e, 3, 'c')).toEqual({ index: 0, activate: false }); // vuelve al principio
    // «p» es la letra de dos (una en gris): salta sin ejecutar
    expect(typeahead(e, 0, 'p')).toEqual({ index: 4, activate: false });
    // Única pero en gris: enfoca y no ejecuta
    expect(typeahead([{ label: '&Moderar', disabled: true }, { label: 'Otra' }], -1, 'm')).toEqual({ index: 0, activate: false });
    // Sin letras de acceso: por inicial, nunca ejecuta
    expect(typeahead([{ label: 'Scripts…' }, { label: 'Ajustes…' }], 0, 'a')).toEqual({ index: 1, activate: false });
    // Varias letras distintas: prefijo, sin tildes
    expect(typeahead([{ label: 'Barra de botones' }, { label: 'Árbol de redes' }, { label: 'Barra de estado' }], 0, 'bar')).toEqual({ index: 0, activate: false });
    expect(typeahead([{ label: 'Barra de botones' }, { label: 'Árbol de redes' }], 0, 'ar')).toEqual({ index: 1, activate: false });
    expect(typeahead([{ label: 'Uno' }], 0, 'z')).toBeNull();
  });

  it('atajos a aria-keyshortcuts', () => {
    expect(ariaKeys('Ctrl+Mayús+J')).toBe('Control+Shift+J');
    expect(ariaKeys('Ctrl++')).toBe('Control+Plus');
    expect(ariaKeys('Ctrl+-')).toBe('Control+Minus');
    expect(ariaKeys('Alt+O / Ctrl+,')).toBe('Alt+O Control+Comma');
    expect(ariaKeys('F1')).toBe('F1');
  });

  it('triángulo de seguridad', () => {
    const a = { x: 0, y: 50 };
    const b = { x: 100, y: 0 };
    const c = { x: 100, y: 100 };
    expect(inTriangle({ x: 50, y: 50 }, a, b, c)).toBe(true);
    expect(inTriangle({ x: 90, y: 10 }, a, b, c)).toBe(true);
    expect(inTriangle({ x: 10, y: 10 }, a, b, c)).toBe(false);
    expect(inTriangle({ x: 50, y: 95 }, a, b, c)).toBe(false);
  });

  it('coloca el menú sin tapar el ancla y sin salirse', () => {
    const anchor = { left: 900, top: 100, right: 1000, bottom: 120 };
    expect(placeBox(200, 300, 1280, 800, { anchor, side: 'below' })).toEqual({ left: 900, top: 120 });
    expect(placeBox(200, 300, 1280, 800, { anchor, side: 'left' })).toEqual({ left: 700, top: 100 });
    // abajo no cabe: encima
    expect(placeBox(200, 300, 1280, 800, { anchor: { left: 10, top: 700, right: 60, bottom: 720 }, side: 'below' })).toEqual({ left: 10, top: 400 });
    // a la derecha no cabe: a la izquierda del padre
    expect(placeBox(200, 100, 1280, 800, { anchor: { left: 1000, top: 10, right: 1200, bottom: 30 }, side: 'right' })).toEqual({ left: 800, top: 10 });
    // en un punto: se voltea si no cabe y nunca se sale
    expect(placeBox(200, 300, 1280, 800, { x: 1200, y: 700 })).toEqual({ left: 1000, top: 400 });
    expect(placeBox(200, 2000, 1280, 800, { x: 10, y: 10 })).toEqual({ left: 10, top: 4 });
  });
});

describe('letras de acceso automáticas (menús de servicios y scripts)', () => {
  it('pone una letra distinta a cada elemento, respeta las que hay y entra en los submenús', () => {
    const run = () => 0;
    const items: MenuItem[] = [
      ['Dar op', run], ['Quitar op', run], ['Dar voz', run], ['Quitar voz', run], null,
      { label: '&Expulsar…', run }, ['Expulsar sin motivo', run], ['Vetar…', run],
      ['Acceso en el canal', [['Op automático', run], ['Voz automática', run], ['Quitar op automático', run]]],
      ['Información de su nick', run], ['Enviarle un memo…', run],
    ];
    const out = autoAccessKeys(items);
    expect(accessKeyConflicts(out)).toEqual([]);
    const keys = out.map((it) => (it ? parseLabel(normalizeItem(it)!.label).key : '-'));
    expect(keys.slice(0, 4)).toEqual(['d', 'q', 'v', 'u']);
    expect(keys[5]).toBe('e'); // la que ya traía
    expect(out.every((it) => !it || parseLabel(normalizeItem(it)!.label).key)).toBe(true);
    const sub = normalizeItem(out[8])!.items as MenuItem[];
    expect(sub.every((it) => parseLabel(normalizeItem(it)!.label).key)).toBe(true);
    expect(normalizeItem(out[0])!.run).toBe(run);
  });
  it('todos los menús de servicios de las redes quedan sin letras repetidas', async () => {
    const { SERVICE_PRESETS, parseServiceMenu } = await import('../src/core/services');
    for (const p of SERVICE_PRESETS) {
      for (const which of ['user', 'channel', 'server'] as const) {
        const conv = (list: ReturnType<typeof parseServiceMenu>): MenuItem[] =>
          list.map((e) => (!e ? null : e.children ? [e.label, conv(e.children)] : [e.label, () => 0]));
        expect(accessKeyConflicts(autoAccessKeys(conv(parseServiceMenu(p[which]))))).toEqual([]);
      }
    }
  });
});
