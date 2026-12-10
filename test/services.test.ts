import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import { describe, expect, it } from 'vitest';
import { AppCore } from '../src/core/app';
import {
  popupIndent, popupLines, popupMove, popupText,
  SERVICE_PRESETS, detectServices, fillServiceCommand, isServiceBot, maskServiceSecret, parseServiceMenu, presetById, serviceCommandUsable, servicePrompts,
} from '../src/core/services';
import { UiEvent } from '../src/core/types';
import { waitFor } from './helpers';

describe('servicios de cada red', () => {
  it('reconoce la red o el servidor y, si no, usa Anope', () => {
    expect(detectServices(['IRC-Hispano', '', 'irc.irc-hispano.org'])).toBe('hispano');
    expect(detectServices(['ChatHispano'])).toBe('hispano');
    expect(detectServices(['ChatZona'])).toBe('chatzona');
    expect(detectServices(['Libera.Chat'])).toBe('atheme');
    expect(detectServices(['Undernet'])).toBe('undernet');
    expect(detectServices(['QuakeNet'])).toBe('quakenet');
    expect(detectServices(['EFnet'])).toBe('none');
    expect(detectServices(['RogerNet', 'RogerNet', 'irc.rogertp.es'], 'ergo-2.14.0')).toBe('ergo');
    expect(detectServices(['MiRed'], 'UnrealIRCd-6.1')).toBe('anope');
  });

  it('lee los menús como los popups de mIRC y rellena bots, canal, nick y preguntas', () => {
    const menu = parseServiceMenu('Op:/msg $chanbot OP $chan $nick\n-\nAcceso\n.Dar…:/msg $chanbot ACCESS $chan ADD $nick $?="Nivel"\n; comentario\n');
    expect(menu).toEqual([
      { label: 'Op', command: '/msg $chanbot OP $chan $nick' },
      null,
      { label: 'Acceso', children: [{ label: 'Dar…', command: '/msg $chanbot ACCESS $chan ADD $nick $?="Nivel"' }] },
    ]);
    const bots = presetById('hispano').bots;
    const cmd = '/msg $chanbot ACCESS $chan ADD $nick $?="Nivel"';
    expect(servicePrompts(cmd)).toEqual(['Nivel']);
    expect(fillServiceCommand(cmd, { bots, chan: '#sala', nick: 'ana', answers: ['300'] })).toEqual(['/msg CHaN ACCESS #sala ADD ana 300']);
    expect(fillServiceCommand('msg $nickbot INFO $me | msg $memobot LIST', { bots: presetById('anope').bots, me: 'yo' }))
      .toEqual(['/msg NickServ INFO yo', '/msg MemoServ LIST']);
    // Fuera de un canal no se ofrece lo que necesita canal, ni lo que usa un bot que la red no tiene.
    expect(serviceCommandUsable('/msg $chanbot OP $chan $nick', { bots, nick: 'ana' })).toBe(false);
    expect(serviceCommandUsable('/msg $memobot SEND $nick hola', { bots: presetById('chatzona').bots, nick: 'ana' })).toBe(false);
  });

  it('todos los perfiles tienen menús que se leen y usan bots que existen', () => {
    for (const p of SERVICE_PRESETS) {
      for (const which of ['user', 'channel', 'server'] as const) {
        const walk = (list: ReturnType<typeof parseServiceMenu>): void => {
          for (const e of list) {
            if (!e) continue;
            if (e.children) walk(e.children);
            else {
              expect(e.command, `${p.id}/${which}: ${e.label}`).toMatch(/^\//);
              for (const m of e.command!.matchAll(/\$(nick|chan|reg|memo|oper|host)bot\b/g)) expect(p.bots[m[1] as 'nick'], `${p.id}: falta el bot ${m[1]}`).toBeTruthy();
            }
          }
        };
        walk(parseServiceMenu(p[which]));
      }
    }
  });

  it('/cs, /ns e /id van a los bots de la red (CHaN y NiCK en IRC-Hispano), y se pueden personalizar', async () => {
    const net = await import('node:net');
    const sent: string[] = [];
    const srv = net.createServer((x) => {
      x.setEncoding('utf8');
      x.on('error', () => undefined);
      let buf = '';
      x.on('data', (d: string) => {
        buf += d;
        let i: number;
        while ((i = buf.indexOf('\r\n')) !== -1) {
          const line = buf.slice(0, i);
          buf = buf.slice(i + 2);
          sent.push(line);
          if (line.startsWith('USER ')) x.write(':srv 001 yo :Hola\r\n:srv 005 yo NETWORK=IRC-Hispano :ok\r\n');
        }
      });
    });
    await new Promise<void>((r) => srv.listen(0, '127.0.0.1', r));
    const port = (srv.address() as import('node:net').AddressInfo).port;
    const app = new AppCore({ dataDir: fs.mkdtempSync(path.join(os.tmpdir(), 'onda-svc-')) });
    const ev: UiEvent[] = [];
    app.on('ui', (e: UiEvent) => ev.push(e));
    const sid = app.connect({ name: 'Mi red', host: '127.0.0.1', port, tls: false, nick: 'yo' });
    await waitFor(() => ev.some((e) => e.type === 'session' && e.services === 'hispano' && e.network === 'IRC-Hispano'), 'perfil detectado');
    app.input(sid, 'status', '/cs OP #sala ana');
    app.input(sid, 'status', '/id secreto');
    app.updateSettings({ services: { 'mi red': { ...presetById('hispano'), bots: { nick: 'NICK2', chan: 'CANALES' } } } });
    app.input(sid, 'status', '/ns INFO ana');
    app.input(sid, 'status', '/cs INFO #sala');
    await waitFor(() => sent.some((l) => l.startsWith('PRIVMSG CANALES')), 'enviado');
    expect(sent).toEqual(expect.arrayContaining([
      'PRIVMSG CHaN :OP #sala ana', 'PRIVMSG NiCK :identify secreto', 'PRIVMSG NICK2 :INFO ana', 'PRIVMSG CANALES :INFO #sala',
    ]));
    app.shutdown();
    srv.close();
  });
});

describe('órdenes a los bots de servicios', () => {
  it('reconoce los bots del perfil y cualquier *Serv', () => {
    const bots = presetById('hispano').bots;
    expect(isServiceBot('CHaN', bots)).toBe(true);
    expect(isServiceBot('nickserv', presetById('anope').bots)).toBe(true);
    expect(isServiceBot('NickServ@services.dal.net', {})).toBe(true);
    expect(isServiceBot('Q', presetById('quakenet').bots)).toBe(true);
    expect(isServiceBot('ana', bots)).toBe(false);
    expect(isServiceBot('X', presetById('anope').bots)).toBe(false);
  });
  it('el eco no enseña contraseñas', () => {
    expect(maskServiceSecret('IDENTIFY secreto')).toBe('IDENTIFY ••••••');
    expect(maskServiceSecret('identify cuenta secreto')).toBe('identify ••••••');
    expect(maskServiceSecret('REGISTER clave yo@correo.es')).toBe('REGISTER ••••••');
    expect(maskServiceSecret('SET PASSWORD nueva')).toBe('SET PASSWORD ••••••');
    expect(maskServiceSecret('OP #noia ana')).toBe('OP #noia ana');
    expect(maskServiceSecret('INFO ana')).toBe('INFO ana');
  });
});

describe('edición de menús línea a línea', () => {
  const text = 'Dar op:/msg $chanbot OP $chan $nick\n-\nAcceso\n.Ver:/msg $chanbot ACCESS $chan LIST\n.Quitar:/msg $chanbot ACCESS $chan DEL $nick\nInfo:/msg $nickbot INFO $nick';
  it('lee y escribe la sintaxis de popups sin perder nada', () => {
    const l = popupLines(text);
    expect(l.map((x) => [x.depth, x.kind, x.label])).toEqual([
      [0, 'item', 'Dar op'], [0, 'sep', ''], [0, 'sub', 'Acceso'], [1, 'item', 'Ver'], [1, 'item', 'Quitar'], [0, 'item', 'Info'],
    ]);
    expect(popupText(l)).toBe(text);
    expect(popupLines('; comentario\n\nA:b')).toHaveLength(1);
    // Un salto de nivel imposible se corrige.
    expect(popupLines('A:b\n..C:d')[1]!.depth).toBe(0);
  });
  it('mueve una entrada o un submenú entero dentro de su nivel', () => {
    const l = popupLines(text);
    const up = popupMove(l, 5, -1)!; // Info sube por encima del submenú Acceso completo
    expect(up.index).toBe(2);
    expect(up.lines.map((x) => x.label)).toEqual(['Dar op', '', 'Info', 'Acceso', 'Ver', 'Quitar']);
    const down = popupMove(l, 2, 1)!; // el submenú baja con sus hijos
    expect(down.lines.map((x) => x.label)).toEqual(['Dar op', '', 'Info', 'Acceso', 'Ver', 'Quitar']);
    expect(down.index).toBe(3);
    expect(popupMove(l, 3, -1)).toBeNull(); // primera de su submenú
    expect(popupMove(l, 4, 1)).toBeNull(); // última de su submenú
  });
  it('mete y saca entradas de un submenú', () => {
    const l = popupLines(text);
    const out = popupIndent(l, 4, -1)!; // «Quitar» sale de Acceso y queda justo después
    expect(out.lines.map((x) => `${x.depth}${x.label}`)).toEqual(['0Dar op', '0', '0Acceso', '1Ver', '0Quitar', '0Info']);
    const back = popupIndent(out.lines, 4, 1)!; // y vuelve a entrar al final de Acceso
    expect(popupText(back.lines)).toBe(text);
    expect(popupIndent(l, 0, 1)).toBeNull(); // no hay submenú encima
    expect(popupIndent(l, 0, -1)).toBeNull(); // ya está arriba del todo
  });
});
