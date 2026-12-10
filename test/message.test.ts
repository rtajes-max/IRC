import { describe, expect, it } from 'vitest';
import { parseFormatting, stripFormatting } from '../src/core/irc/formatting';
import { decodeLine } from '../src/core/irc/client';
import { formatMessage, ircLower, parseMessage } from '../src/core/irc/message';
import { describeNumeric, duration } from '../src/core/numerics';

describe('parseMessage', () => {
  it('analiza prefijo, comando y parámetros', () => {
    const m = parseMessage(':ana!u@host.example PRIVMSG #canal :hola a todos')!;
    expect(m.nick).toBe('ana');
    expect(m.user).toBe('u');
    expect(m.host).toBe('host.example');
    expect(m.command).toBe('PRIVMSG');
    expect(m.params).toEqual(['#canal', 'hola a todos']);
  });

  it('analiza etiquetas IRCv3 con escapes', () => {
    const m = parseMessage('@time=2026-01-02T03:04:05.000Z;+draft/x=a\\sb\\:c;solo :srv 001 yo :Bienvenido')!;
    expect(m.tags.time).toBe('2026-01-02T03:04:05.000Z');
    expect(m.tags['+draft/x']).toBe('a b;c');
    expect(m.tags.solo).toBe('');
    expect(m.command).toBe('001');
  });

  it('admite parámetro final vacío y comandos sin prefijo', () => {
    expect(parseMessage('PING :abc')!.params).toEqual(['abc']);
    expect(parseMessage(':n!u@h TOPIC #c :')!.params).toEqual(['#c', '']);
    expect(parseMessage('')).toBeNull();
  });

  it('formatMessage añade ":" solo cuando hace falta', () => {
    expect(formatMessage('PRIVMSG', ['#c', 'hola mundo'])).toBe('PRIVMSG #c :hola mundo');
    expect(formatMessage('JOIN', ['#c'])).toBe('JOIN #c');
    expect(formatMessage('TAGMSG', ['#c'], { '+typing': 'active' })).toBe('@+typing=active TAGMSG #c');
  });

  it('ircLower sigue rfc1459', () => {
    expect(ircLower('Nick[A]\\')).toBe('nick{a}|');
  });
});

describe('formato mIRC', () => {
  it('interpreta negrita y colores', () => {
    const segs = parseFormatting('a\x02b\x02 \x0304,01rojo\x03 fin');
    expect(segs[0]).toEqual({ text: 'a' });
    expect(segs[1]).toMatchObject({ text: 'b', bold: true });
    expect(segs[3]).toMatchObject({ text: 'rojo', fg: 4, bg: 1 });
    expect(segs[4]).toEqual({ text: ' fin' });
  });

  it('elimina los códigos', () => {
    expect(stripFormatting('\x02hola\x0f \x0312,4mundo\x03\x1d!')).toBe('hola mundo!');
  });
});

describe('descodificación de líneas', () => {
  it('UTF-8, Latin-1/Windows-1252 y mezcla de ambos en una misma línea', () => {
    expect(decodeLine(Buffer.from('aquí ñandú 🚀', 'utf8'))).toBe('aquí ñandú 🚀');
    expect(decodeLine(Buffer.from([0x61, 0x71, 0x75, 0xed, 0x20, 0x80]))).toBe('aquí €');
    const mixed = Buffer.concat([Buffer.from('las normas se pueden ver aquí ', 'utf8'), Buffer.from([0x44, 0x69, 0x73, 0x66, 0x72, 0xfa, 0x74, 0x65, 0x6e])]);
    expect(decodeLine(mixed)).toBe('las normas se pueden ver aquí Disfrúten');
  });
});

describe('respuestas numéricas', () => {
  const n = (line: string) => describeNumeric(parseMessage(line)!);
  it('el WHOIS va a la ventana activa y con texto legible', () => {
    expect(n(':srv 311 yo Browser ~web host.example * :Developer')).toEqual({ where: 'active', text: 'Browser es ~web@host.example (Developer)' });
    expect(n(':srv 319 yo Browser :@#unix #python ')).toEqual({ where: 'active', text: 'Browser está en: @#unix #python' });
    expect(n(':srv 312 yo Browser edinburgh.chathispano.com :Chat Hispano IRC Server 3')?.text).toBe('Browser está en el servidor edinburgh.chathispano.com (Chat Hispano IRC Server 3)');
    expect(n(':srv 317 yo Browser 3725 1767879817 :seconds idle, signon time')?.text).toMatch(/^Browser lleva 1 h 2 min inactivo; conectado desde el \d\d\/\d\d\/2026 \d\d:\d\d$/);
    expect(n(':srv 307 yo Browser :es un nick registrado')?.text).toBe('Browser es un nick registrado');
    expect(n(':srv 330 yo Browser browser :is logged in as')?.text).toBe('Browser ha iniciado sesión como browser');
    expect(n(':srv 318 yo Browser :End of /WHOIS list.')?.text).toBe('Fin del WHOIS de Browser');
  });
  it('los datos de un canal van a ese canal; lo demás, a estado', () => {
    expect(n(':srv 333 yo #albacete jaydem!u@h 1767879817')).toMatchObject({ where: 'channel', channel: '#albacete' });
    expect(n(':srv 329 yo #cadiz 1760206378')?.text).toMatch(/^Canal creado el /);
    expect(n(':srv 372 yo :- Bienvenido')).toBeNull();
    expect(duration(45)).toBe('45 s');
    expect(duration(90061)).toBe('1 d 1 h');
  });
  it('los errores frecuentes salen en español, como error y en su canal', () => {
    expect(n(':srv 482 yo #noia :You are not channel operator')).toEqual({
      where: 'channel', channel: '#noia', kind: 'error', text: 'No eres operador de #noia: el servidor ha rechazado el cambio (necesitas @).',
    });
    expect(n(':srv 474 yo #cerrado :Cannot join channel (+b)')).toMatchObject({ where: 'active', kind: 'error', text: 'No puedes entrar en #cerrado: estás vetado.' });
    expect(n(':srv 401 yo pepito :No such nick')?.text).toBe('pepito no está conectado ahora mismo (no hay nadie con ese nick).');
    // «Tema puesto por…» es información normal (no la letra monoespaciada de las respuestas del servidor)
    expect(n(':srv 333 yo #albacete jaydem!u@h 1767879817')?.kind).toBe('info');
  });
});
