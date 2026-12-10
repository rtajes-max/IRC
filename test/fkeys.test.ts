import { describe, expect, it } from 'vitest';
import { COMMAND_HELP, helpLines } from '../src/core/help';
import { accessKeyConflicts, normalizeItem, parseLabel } from '../src/renderer/menu-model';
import { BarContext, barMenu } from '../src/renderer/menubar';
import {
  FKEY_BLOCKED, FKEY_WARN, OPERATOR_TEMPLATE, cleanFkeys, expandFkey, fkeyId, fkeyIds, fkeyLabel, fkeyWarnings,
} from '../src/renderer/fkeys';
import { SHORTCUTS, comboId, parseCombo } from '../src/renderer/shortcuts';

const ev = (key: string, m: { ctrl?: boolean; shift?: boolean; alt?: boolean; meta?: boolean } = {}) =>
  fkeyId({ key, ctrlKey: !!m.ctrl, shiftKey: !!m.shift, altKey: !!m.alt, metaKey: !!m.meta });

/** 'SF5' → combinación de SHORTCUTS («Mayús+F5»), para comparar con la tabla de atajos. */
const asCombo = (id: string) => comboId(parseCombo(fkeyLabel(id)));

describe('teclas de función', () => {
  it('lee F, Mayús+F y Ctrl+F; nunca Alt, Ctrl+Mayús ni las reservadas', () => {
    expect(ev('F5')).toBe('F5');
    expect(ev('F5', { shift: true })).toBe('SF5');
    expect(ev('F5', { ctrl: true })).toBe('CF5');
    expect(ev('F12', { ctrl: true })).toBe('CF12');
    expect(ev('F5', { alt: true })).toBeUndefined();
    expect(ev('F5', { ctrl: true, shift: true })).toBeUndefined();
    expect(ev('F5', { meta: true })).toBeUndefined();
    expect(ev('F10')).toBeUndefined();
    expect(ev('F10', { shift: true })).toBeUndefined();
    expect(ev('F6', { ctrl: true })).toBeUndefined();
    expect(ev('F13')).toBeUndefined();
    expect(ev('a')).toBeUndefined();
  });

  it('F10, Mayús+F10 y Ctrl+F6 no se pueden guardar; lo vacío se descarta', () => {
    expect(cleanFkeys({ F10: '/x', SF10: '/y', CF6: '/z', F5: ' /op $snick ', F7: '  ', CF2: '/away', G1: '/no' })).toEqual({ F5: '/op $snick', CF2: '/away' });
    for (const k of Object.keys(FKEY_BLOCKED)) expect(fkeyIds()).toContain(k);
    expect(fkeyIds()).toHaveLength(36);
  });

  it('avisa justo de las teclas que quitan algo de serie (las que están en la tabla de atajos)', () => {
    const taken = new Set(SHORTCUTS.flatMap((s) => s.keys.map((k) => comboId(parseCombo(k)))));
    const clash = fkeyIds().filter((id) => !FKEY_BLOCKED[id] && taken.has(asCombo(id)));
    expect(clash.sort()).toEqual(Object.keys(FKEY_WARN).sort());
    expect(fkeyWarnings({ F1: '/help', F6: '', F2: '/x' })).toEqual([FKEY_WARN.F1]);
    expect(fkeyWarnings({ SF6: '/x' })[0]).toMatch(/Ctrl\+Mayús\+F6/);
  });

  it('la plantilla de operador usa F5, F7, F8, F9, Mayús+F5 y Mayús+F9 (ni F6 ni reservadas)', () => {
    expect(Object.keys(OPERATOR_TEMPLATE).sort()).toEqual(['F5', 'F7', 'F8', 'F9', 'SF5', 'SF9']);
    for (const k of Object.keys(OPERATOR_TEMPLATE)) {
      expect(FKEY_BLOCKED[k]).toBeUndefined();
      expect(FKEY_WARN[k]).toBeUndefined();
    }
    expect(OPERATOR_TEMPLATE.SF5).not.toMatch(/\$\?|:/); // sin diálogo ni motivo: el de Ajustes
  });

  it('sustituye $snick, $chan y $me, y no manda comandos cojos', () => {
    const c = { snick: ['ana', 'luis'], chan: '#noia', me: 'yo' };
    expect(expandFkey(OPERATOR_TEMPLATE.F5, c)).toEqual({ text: '/op #noia ana,luis' });
    expect(expandFkey(OPERATOR_TEMPLATE.SF5, { ...c, snick: ['pepe'] })).toEqual({ text: '/kick #noia pepe' });
    expect(expandFkey('/me es $me en $chan', c)).toEqual({ text: '/me es yo en #noia' });
    expect(expandFkey('/msg $memo hola', c)).toEqual({ text: '/msg $memo hola' });
    expect(expandFkey('/op $SNICK', c)).toEqual({ text: '/op ana,luis' });
    expect(expandFkey('/op $snick', { ...c, snick: [] })).toEqual({ error: expect.stringMatching(/Selecciona/) });
    expect(expandFkey('/topic $chan hola', { ...c, chan: undefined })).toEqual({ error: expect.stringMatching(/canal/) });
    expect(expandFkey('/away', { snick: [], me: 'yo' })).toEqual({ text: '/away' });
  });

  it('pone nombres legibles', () => {
    expect(fkeyLabel('F1')).toBe('F1');
    expect(fkeyLabel('SF9')).toBe('Mayús+F9');
    expect(fkeyLabel('CF12')).toBe('Ctrl+F12');
  });
});

describe('ayuda', () => {
  const ctx: BarContext = {
    run: () => undefined, active: { kind: 'console', name: '' }, theme: 'light', compact: false, showTimestamps: true, joinParts: 'all',
    view: { toolbar: true, switchbar: true, statusbar: true, tree: false, nicks: true, switchPos: 'bottom', statusPos: 'bottom' },
    maxed: false, windows: [], dccCount: 0,
  };

  it('Ayuda: Atajos, Primeros pasos, Comandos y Acerca de, todo en diálogos (con «…») y letras únicas', () => {
    const items = barMenu('ayuda', ctx).map(normalizeItem);
    const labels = items.filter(Boolean).map((i) => parseLabel(i!.label).text);
    expect(labels).toEqual(['Atajos de teclado…', 'Primeros pasos…', 'Comandos…', 'Acerca de Onda IRC…']);
    expect(accessKeyConflicts(barMenu('ayuda', ctx))).toEqual([]);
  });

  it('Herramientas ya no tiene Panel de control y conserva Teclas de función y Ajustes', () => {
    const labels = barMenu('herramientas', ctx).map(normalizeItem).filter(Boolean).map((i) => parseLabel(i!.label).text);
    expect(labels).not.toContain('Panel de control…');
    expect(labels).toContain('Teclas de función…');
    expect(labels).toContain('Ajustes…');
  });

  it('la lista de comandos no repite comandos ni abreviaturas y /help sale de ella', () => {
    const syntaxes = COMMAND_HELP.flatMap((g) => g.commands.map((c) => c.syntax));
    expect(new Set(syntaxes).size).toBe(syntaxes.length);
    const shorts = COMMAND_HELP.flatMap((g) => g.commands.flatMap((c) => c.short ?? []));
    expect(new Set(shorts).size).toBe(shorts.length);
    const lines = helpLines();
    expect(lines).toHaveLength(COMMAND_HELP.length + 2);
    expect(lines.join('\n')).toMatch(/\/j join/);
    expect(lines.join('\n')).toMatch(/\/kb nick/);
  });
});
