import { describe, expect, it } from 'vitest';
import { banMask, isMask, kickLines, modeLines, modesPerLine, parseModeChanges, parsePrefix, targetsPerCommand } from '../src/core/chanops';

describe('acciones de operador agrupadas', () => {
  it('agrupa los cambios de modo según MODES (3 por defecto)', () => {
    expect(modeLines('#noia', '+o', ['ana', 'luis', 'pepe'])).toEqual(['MODE #noia +ooo ana luis pepe']);
    expect(modeLines('#noia', '-v', ['a', 'b', 'c', 'd'], 3)).toEqual(['MODE #noia -vvv a b c', 'MODE #noia -v d']);
    expect(modeLines('#noia', '+b', ['*!*@x', '*!*@y'], 1)).toEqual(['MODE #noia +b *!*@x', 'MODE #noia +b *!*@y']);
    expect(modeLines('#noia', '+o', [])).toEqual([]);
  });

  it('lee MODES y TARGMAX de ISUPPORT', () => {
    expect(modesPerLine({})).toBe(3);
    expect(modesPerLine({ MODES: '5' })).toBe(5);
    expect(modesPerLine({ MODES: '' })).toBe(12);
    expect(targetsPerCommand({}, 'KICK')).toBe(1);
    expect(targetsPerCommand({ TARGMAX: 'PRIVMSG:4,KICK:3,NOTICE:4' }, 'KICK')).toBe(3);
    expect(targetsPerCommand({ TARGMAX: 'PRIVMSG:4,KICK:' }, 'kick')).toBe(20);
    expect(targetsPerCommand({ TARGMAX: 'PRIVMSG:4' }, 'KICK')).toBe(1);
  });

  it('expulsa sin repetir el nick como motivo y respeta TARGMAX', () => {
    expect(kickLines('#noia', ['pepe'])).toEqual(['KICK #noia pepe']);
    expect(kickLines('#noia', ['pepe'], ' fuera ')).toEqual(['KICK #noia pepe :fuera']);
    expect(kickLines('#noia', ['ana', 'luis', 'pepe'], 'adiós', 2)).toEqual(['KICK #noia ana,luis :adiós', 'KICK #noia pepe :adiós']);
    expect(kickLines('#noia', ['ana', 'luis'], 'x', 1)).toEqual(['KICK #noia ana :x', 'KICK #noia luis :x']);
  });

  it('separa una línea MODE en cambios con su parámetro', () => {
    const groups = { list: 'beI', always: 'k', onSet: 'l', flags: 'imnpst' };
    expect(parseModeChanges('+ob-l+bk', ['ana', '*!*@x', '*!*@y', 'clave'], groups, 'ohv')).toEqual([
      { add: true, mode: 'o', arg: 'ana' },
      { add: true, mode: 'b', arg: '*!*@x' },
      { add: false, mode: 'l' },
      { add: true, mode: 'b', arg: '*!*@y' },
      { add: true, mode: 'k', arg: 'clave' },
    ]);
  });

  it('lee PREFIX y reconoce máscaras', () => {
    expect(parsePrefix('(qaohv)~&@%+')).toEqual({ modes: 'qaohv', chars: '~&@%+' });
    expect(parsePrefix(undefined)).toEqual({ modes: 'ov', chars: '@+' });
    expect(isMask('*!*@host')).toBe(true);
    expect(isMask('ana')).toBe(false);
    expect(banMask('ana', '~ana@127.0.0.1')).toBe('*!*@127.0.0.1');
  });
});
