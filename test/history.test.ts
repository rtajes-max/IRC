/**
 * Historial de los canales (IRCv3 `chathistory`): los sucesos antiguos que el servidor cuenta con
 * `draft/event-playback`, lo que cuenta «HistServ» cuando esa capacidad falta, y no repetir lo ya escrito,
 * con servidores que se comportan como Ergo, como UnrealIRCd y como InspIRCd; y que nada cambie en los que no
 * tienen historial (ircd-hybrid, Solanum, Bahamut).
 */
import * as fs from 'node:fs';
import * as net from 'node:net';
import * as os from 'node:os';
import * as path from 'node:path';
import { afterEach, describe, expect, it } from 'vitest';
import { AppCore } from '../src/core/app';
import { Line, UiEvent } from '../src/core/types';
import { countsAsUnread } from '../src/renderer/logic';
import { waitFor } from './helpers';

/** Ayer, para que el historial sea de verdad antiguo: `at(3)` son tres minutos (y `at(3, 1)`, un segundo más) después. */
const YESTERDAY = Date.now() - 24 * 3600 * 1000;
const at = (min: number, sec = 0): string => new Date(YESTERDAY + min * 60000 + sec * 1000).toISOString();

interface FakeOptions {
  /** Capacidades que ofrece el servidor; `null` si ni siquiera contesta a CAP (como Bahamut). */
  caps: string | null;
  /** Lo que el servidor guarda del canal: líneas con sus etiquetas, sin la del lote (la pone él). */
  story: string[];
  /** Reproduce el historial por su cuenta al entrar en el canal, sin que se lo pidan (como InspIRCd). */
  onJoin?: boolean;
}

/** Servidor de mentira: registra, deja entrar en los canales (siempre con ana y luis dentro) y entrega el historial. */
async function fakeServer(opt: FakeOptions) {
  const got: string[] = [];
  let sock: net.Socket | undefined;
  const srv = net.createServer((x) => {
    sock = x;
    // Como los servidores de verdad, cada conexión vuelve a empezar la cuenta de sus lotes.
    let ref = 0;
    x.setEncoding('utf8');
    x.on('error', () => undefined);
    const w = (...lines: string[]) => x.write(lines.map((l) => l + '\r\n').join(''));
    const playback = (target: string) => {
      const id = `h${++ref}`;
      w(`:srv BATCH +${id} chathistory ${target}`, ...opt.story.map((l) => `@batch=${id};${l}`), `:srv BATCH -${id}`);
    };
    let buf = '';
    x.on('data', (d: string) => {
      buf += d;
      let i: number;
      while ((i = buf.indexOf('\r\n')) !== -1) {
        const line = buf.slice(0, i);
        buf = buf.slice(i + 2);
        got.push(line);
        if (line === 'CAP LS 302') {
          if (opt.caps !== null) w(`:srv CAP * LS :${opt.caps}`);
        } else if (line.startsWith('CAP REQ :')) w(`:srv CAP * ACK :${line.slice(9)}`);
        else if (line === 'CAP END' || (opt.caps === null && line.startsWith('USER '))) w(':srv 001 yo :Hola', ':srv 005 yo CHANTYPES=# PREFIX=(ov)@+ CHANMODES=b,k,l,imnpst :are supported by this server');
        else if (line.startsWith('JOIN ')) {
          const ch = line.slice(5);
          w(`:yo!u@h JOIN ${ch}`, `:srv 332 yo ${ch} :Tema de hoy`, `:srv 353 yo = ${ch} :yo @ana luis`, `:srv 366 yo ${ch} :End of /NAMES list.`);
          if (opt.onJoin) playback(ch);
        } else if (line.startsWith('CHATHISTORY LATEST ')) playback(line.split(' ')[2]);
        else if (line.startsWith('PING ')) w(`:srv PONG srv ${line.slice(5)}`);
      }
    });
  });
  await new Promise<void>((r) => srv.listen(0, '127.0.0.1', r));
  return {
    srv, got,
    port: (srv.address() as net.AddressInfo).port,
    /** Algo que pasa ahora mismo en la conexión abierta. */
    live: (...lines: string[]) => sock!.write(lines.map((l) => l + '\r\n').join('')),
  };
}

const open: { app: AppCore; srv: net.Server }[] = [];
afterEach(() => {
  for (const o of open.splice(0)) {
    o.app.shutdown();
    o.srv.close();
  }
});

/** Conecta la aplicación al servidor de mentira como «yo» y entra en #canal. */
async function connect(opt: FakeOptions, script?: string) {
  const f = await fakeServer(opt);
  const app = new AppCore({ dataDir: fs.mkdtempSync(path.join(os.tmpdir(), 'onda-hist-')) });
  open.push({ app, srv: f.srv });
  if (script) app.saveScript('prueba', script);
  const ev: UiEvent[] = [];
  app.on('ui', (e: UiEvent) => ev.push(e));
  const sid = app.connect({ name: 'L', host: '127.0.0.1', port: f.port, tls: false, nick: 'yo', autojoin: ['#canal'] });
  /** Las líneas escritas en #canal (desde el suceso número `from` de la interfaz). */
  const lines = (from = 0): Line[] => ev.slice(from).flatMap((e) => (e.type === 'line' && e.buffer === '#canal' ? [e.line] : []));
  const count = (text: string): number => lines().filter((l) => l.text === text).length;
  const seen = (text: string, from = 0) => waitFor(() => lines(from).some((l) => l.text === text), `la línea «${text}»`);
  const client = () => app.sessions.get(sid)!.client;
  return { ...f, app, ev, sid, lines, count, seen, client };
}

describe('sucesos del historial (draft/event-playback)', () => {
  const CAPS = 'server-time message-tags batch extended-join draft/chathistory draft/event-playback';
  /** Lo que pasó ayer en el canal, tal como lo cuenta un servidor con `draft/event-playback`. */
  const yesterday = (): string[] => [
    `time=${at(0)};msgid=e1 :pepe!p@casa.pepe JOIN #canal * :Pepe`,
    `time=${at(1)};msgid=m1 :pepe!p@casa.pepe PRIVMSG #canal :hola, ¿anda yo por aquí?`,
    `time=${at(2)};msgid=e2 :pepe!p@casa.pepe NICK pepito`,
    `time=${at(3)};msgid=e3 :ana!a@h TOPIC #canal :Tema de ayer`,
    `time=${at(4)};msgid=e4 :ana!a@h MODE #canal +v pepito`,
    `time=${at(5)};msgid=e5 :ana!a@h KICK #canal luis :sin gritar`,
    `time=${at(6)};msgid=e6 :pepito!p@casa.pepe PART #canal :hasta luego`,
    `time=${at(20)};msgid=e7 :eva!e@h JOIN #canal * :Eva`,
    `time=${at(21)};msgid=m2 :eva!e@h PRIVMSG #canal :me tengo que ir`,
    `time=${at(22)};msgid=e8 :eva!e@h QUIT :Connection closed`,
    // Lo tuyo de otras veces: entradas, salidas, desconexiones y un cambio de apodo de ida y vuelta.
    `time=${at(30)};msgid=e9 :yo!u@h JOIN #canal * :Yo`,
    `time=${at(31)};msgid=e10 :yo!u@h PART #canal :me voy`,
    `time=${at(32)};msgid=e11 :yo!u@h JOIN #canal * :Yo`,
    `time=${at(33)};msgid=e12 :yo!u@h NICK otro`,
    `time=${at(34)};msgid=e13 :otro!u@h NICK yo`,
    `time=${at(35)};msgid=e14 :yo!u@h QUIT :connection closed`,
    // Cosas que no son sucesos del canal y hoy ya no significan nada.
    `+typing=active;time=${at(36)};msgid=e15 :ana!a@h TAGMSG #canal`,
    `time=${at(37)};msgid=e16 :ana!a@h INVITE yo #canal`,
    `time=${at(38)};msgid=m3 :ana!a@h PRIVMSG #canal :\x01VERSION\x01`,
    `time=${at(39)};msgid=m4 :ana!a@h PRIVMSG #canal :fin`,
  ];

  it('pide la capacidad y cuenta lo que pasó, en castellano, sin cambiar nada de ahora', async () => {
    const t = await connect({ caps: CAPS, story: yesterday() }, 'on !*:JOIN:#:{ msg $chan te saludo, $nick }');
    await t.seen('fin');
    expect(t.got.find((l) => l.startsWith('CAP REQ'))).toContain('draft/event-playback');
    expect(t.got).toContain('CHATHISTORY LATEST #canal * 50');

    // Las mismas frases que en directo, como líneas de historial y en el orden en que pasaron.
    const past = t.lines().filter((l) => l.history);
    expect(past.map((l) => [l.kind, l.text])).toEqual([
      ['join', 'pepe ha entrado en #canal'],
      ['msg', 'hola, ¿anda yo por aquí?'],
      ['nick', 'pepe ahora es pepito'],
      ['topic', 'ana ha cambiado el tema a: Tema de ayer'],
      ['mode', 'ana da voz a pepito (+v)'],
      ['kick', 'luis ha sido expulsado de #canal por ana (sin gritar)'],
      ['part', 'pepito ha salido de #canal (hasta luego)'],
      ['join', 'eva ha entrado en #canal'],
      ['msg', 'me tengo que ir'],
      ['quit', 'eva ha abandonado el IRC (Connection closed)'],
      ['nick', 'Ahora eres otro'],
      ['nick', 'Ahora eres yo'],
      ['msg', 'fin'],
    ]);
    // Con la hora de entonces y su identificador; las entradas y salidas, con lo que necesita el filtro
    // (la dirección de la persona y si había hablado poco antes de aquel momento).
    expect(past[0]).toMatchObject({ time: Date.parse(at(0)), msgid: 'e1', nick: 'pepe', noise: true, talker: false, detail: 'p@casa.pepe' });
    expect(past[9]).toMatchObject({ time: Date.parse(at(22)), msgid: 'e8', nick: 'eva', noise: true, talker: true, detail: 'e@h' });

    // Lo tuyo de otras veces no aparece: ni entradas, ni salidas, ni desconexiones.
    expect(t.lines().filter((l) => ['join', 'part', 'quit'].includes(l.kind) && l.nick === 'yo').map((l) => l.text)).toEqual(['Has entrado en #canal']);

    // Nada de ahora ha cambiado: ni la gente del canal, ni el tema, ni los modos, ni tu apodo, ni las ventanas.
    const ch = t.client().channel('#canal')!;
    expect([...ch.users.values()].map((u) => u.prefix + u.nick).sort()).toEqual(['@ana', 'luis', 'yo']);
    expect(ch.topic).toBe('Tema de hoy');
    expect(t.client().nick).toBe('yo');
    const nicks = t.ev.flatMap((e) => (e.type === 'nicks' ? [e.nicks.map((n) => n.prefix + n.nick)] : []));
    expect(nicks[nicks.length - 1]).toEqual(['@ana', 'luis', 'yo']);
    expect(nicks.flat().some((n) => /pepe|pepito|eva|otro/.test(n))).toBe(false);
    expect(t.ev.flatMap((e) => (e.type === 'topic' ? [e.topic] : []))).toEqual(['Tema de hoy']);
    expect(t.ev.some((e) => e.type === 'chanmodes' || e.type === 'buffer:remove')).toBe(false);
    expect(t.ev.some((e) => e.type === 'session' && e.nick !== 'yo')).toBe(false);

    // No cuentan como mensajes sin leer ni como menciones, aunque uno nombre tu apodo…
    expect(past.some((l) => countsAsUnread(l) || l.highlight)).toBe(false);
    // …ni avisan de nada: ni «está escribiendo», ni invitaciones, ni respuestas a un CTCP de ayer, ni scripts.
    expect(t.ev.some((e) => e.type === 'typing' && e.state !== 'done')).toBe(false);
    expect(t.ev.some((e) => e.type === 'line' && /te invita|VERSION/.test(e.line.text))).toBe(false);
    expect(t.got.some((l) => /^(PRIVMSG|NOTICE) /.test(l))).toBe(false);

    // Lo que pasa ahora sí cuenta: cambia la lista, llega a los scripts y un mensaje que te nombra avisa.
    t.live(`@time=${new Date().toISOString()};msgid=v1 :marta!m@h JOIN #canal * :Marta`, `@time=${new Date().toISOString()};msgid=v2 :marta!m@h PRIVMSG #canal :yo, ¿estás?`);
    await t.seen('yo, ¿estás?');
    await waitFor(() => t.got.includes('PRIVMSG #canal :te saludo, marta'), 'el script saluda a quien entra ahora');
    expect(t.client().channel('#canal')!.users.has('marta')).toBe(true);
    const now = t.lines().filter((l) => l.nick === 'marta');
    expect(now.map((l) => [l.kind, l.text, !!l.history])).toEqual([['join', 'marta ha entrado en #canal', false], ['msg', 'yo, ¿estás?', false]]);
    expect(countsAsUnread(now[1])).toBe(true);
    expect(now[1].highlight).toBe(true);
    expect(countsAsUnread(now[0])).toBe(false);
  });

  it('no repite lo ya escrito cuando el historial vuelve a llegar, ni siquiera al reconectar', async () => {
    const story = [
      `time=${at(0)};msgid=e1 :pepe!p@casa.pepe JOIN #canal * :Pepe`,
      `time=${at(1)};msgid=m1 :pepe!p@casa.pepe PRIVMSG #canal :hola`,
      // Sucesos sin identificador: se reconocen por el tipo, el apodo, el texto y la hora.
      `time=${at(2)} :eva!e@h JOIN #canal * :Eva`,
      `time=${at(3)} :eva!e@h QUIT :Ping timeout`,
      `time=${at(4)};msgid=m2 :ana!a@h PRIVMSG #canal :fin 1`,
    ];
    const t = await connect({ caps: CAPS, story });
    await t.seen('fin 1');

    // Algo pasa en directo: con identificador (marta) y sin él (raúl).
    const now = new Date();
    t.live(
      `@time=${now.toISOString()};msgid=v1 :marta!m@h JOIN #canal * :Marta`,
      `@time=${now.toISOString()};msgid=v2 :marta!m@h PRIVMSG #canal :ya estoy`,
      `@time=${now.toISOString()} :raul!r@h JOIN #canal * :Raúl`,
    );
    await t.seen('raul ha entrado en #canal');

    // El servidor lo guarda todo y se le vuelve a pedir el historial: solo sale lo que aún no estaba escrito.
    story.push(
      `time=${now.toISOString()};msgid=v1 :marta!m@h JOIN #canal * :Marta`,
      `time=${now.toISOString()};msgid=v2 :marta!m@h PRIVMSG #canal :ya estoy`,
      // El servidor guardó la entrada de raúl con un segundo de diferencia: sigue siendo la misma.
      `time=${new Date(now.getTime() + 1000).toISOString()} :raul!r@h JOIN #canal * :Raúl`,
      `time=${at(5)};msgid=m3 :ana!a@h PRIVMSG #canal :fin 2`,
    );
    // Otra entrada de eva, una hora antes de la que ya se ve: mismo texto pero otro momento, así que es otra.
    story.unshift(`time=${at(-60)} :eva!e@h JOIN #canal * :Eva`);
    t.app.input(t.sid, '#canal', '/history');
    await t.seen('fin 2');
    const once = ['pepe ha entrado en #canal', 'hola', 'eva ha abandonado el IRC (Ping timeout)', 'fin 1', 'marta ha entrado en #canal', 'ya estoy', 'raul ha entrado en #canal', 'fin 2'];
    expect(once.map((x) => [x, t.count(x)])).toEqual(once.map((x) => [x, 1]));
    expect(t.count('eva ha entrado en #canal')).toBe(2);
    expect(t.lines().filter((l) => l.history).map((l) => l.text).slice(-2)).toEqual(['eva ha entrado en #canal', 'fin 2']);

    // Se cae la conexión y se vuelve a entrar: el servidor repite sus referencias de lote y trae además tu
    // desconexión y tu nueva entrada. No se repite nada, y lo tuyo no aparece.
    story.push(
      `time=${new Date().toISOString()};msgid=q1 :yo!u@h QUIT :Reconectando`,
      `time=${new Date().toISOString()};msgid=q2 :yo!u@h JOIN #canal * :Yo`,
      `time=${new Date().toISOString()};msgid=m4 :ana!a@h PRIVMSG #canal :fin 3`,
    );
    t.app.input(t.sid, '#canal', '/reconnect');
    await t.seen('fin 3');
    expect(t.got.filter((l) => l === 'CHATHISTORY LATEST #canal * 50').length).toBe(2);
    expect([...once, 'fin 3'].map((x) => [x, t.count(x)])).toEqual([...once, 'fin 3'].map((x) => [x, 1]));
    expect(t.count('eva ha entrado en #canal')).toBe(2);
    expect(t.lines().some((l) => /^yo ha /.test(l.text))).toBe(false);
    expect(t.count('Has entrado en #canal')).toBe(2);

    // Una ventana vaciada con /clear no tiene nada escrito: el historial vuelve a verse entero.
    const cleared = t.ev.length;
    t.app.input(t.sid, '#canal', '/clear');
    story.push(`time=${new Date().toISOString()};msgid=m5 :ana!a@h PRIVMSG #canal :fin 4`);
    t.app.input(t.sid, '#canal', '/history');
    await t.seen('fin 4', cleared);
    expect(t.lines(cleared).map((l) => l.text)).toEqual([
      'eva ha entrado en #canal', 'pepe ha entrado en #canal', 'hola', 'eva ha entrado en #canal', 'eva ha abandonado el IRC (Ping timeout)', 'fin 1',
      'marta ha entrado en #canal', 'ya estoy', 'raul ha entrado en #canal', 'fin 2', 'fin 3', 'fin 4',
    ]);
  }, 15000);
});

describe('historial sin draft/event-playback', () => {
  it('lo que cuenta HistServ (Ergo) son notas del historial, no mensajes', async () => {
    const hs = ':HistServ!HistServ@localhost PRIVMSG #canal';
    const story = [
      `time=${at(0)};msgid=_e1 ${hs} :pepe [account: pepe] joined the channel`,
      `time=${at(1)};msgid=m1 :pepe!p@casa.pepe PRIVMSG #canal :hola`,
      `time=${at(2)};msgid=_e2 ${hs} :ana set the channel topic to: Tema de ayer`,
      `time=${at(3)};msgid=_e3 ${hs} :ana kicked yo (fuera)`,
      // Lo tuyo de otras veces.
      `time=${at(4)};msgid=_e4 ${hs} :yo joined the channel`,
      `time=${at(5)};msgid=_e5 ${hs} :yo left the channel (me voy)`,
      `time=${at(6)};msgid=_e6 ${hs} :yo [account: yo] joined the channel`,
      `time=${at(7)};msgid=_e7 ${hs} :yo quit (connection closed)`,
      `time=${at(8)};msgid=m2 :ana!a@h PRIVMSG #canal :fin 1`,
    ];
    const t = await connect({ caps: 'server-time message-tags batch draft/chathistory', story });
    await t.seen('fin 1');
    expect(t.got.find((l) => l.startsWith('CAP REQ'))).toBe('CAP REQ :server-time message-tags batch draft/chathistory');

    const past = t.lines().filter((l) => l.history);
    expect(past.map((l) => [l.kind, l.nick, l.text])).toEqual([
      ['info', undefined, 'pepe [account: pepe] joined the channel'],
      ['msg', 'pepe', 'hola'],
      ['info', undefined, 'ana set the channel topic to: Tema de ayer'],
      ['info', undefined, 'ana kicked yo (fuera)'],
      ['msg', 'ana', 'fin 1'],
    ]);
    // Ni mensajes sin leer ni menciones, aunque nombren tu apodo; y nadie llamado HistServ ha dicho nada.
    expect(past.some((l) => countsAsUnread(l) || l.highlight)).toBe(false);
    expect(t.lines().some((l) => l.nick?.toLowerCase() === 'histserv')).toBe(false);
    expect(t.ev.flatMap((e) => (e.type === 'topic' ? [e.topic] : []))).toEqual(['Tema de hoy']);

    // Marta entra en directo. Cuando el historial vuelve a llegar, HistServ cuenta también esa entrada (con el
    // identificador del suceso tras un «_»): ni se repite lo que ya contó ni lo que se vio en directo.
    t.live(`@time=${new Date().toISOString()};msgid=v1 :marta!m@h JOIN #canal`);
    await t.seen('marta ha entrado en #canal');
    story.push(`time=${new Date().toISOString()};msgid=_v1 ${hs} :marta joined the channel`, `time=${new Date().toISOString()};msgid=m3 :ana!a@h PRIVMSG #canal :fin 2`);
    t.app.input(t.sid, '#canal', '/history');
    await t.seen('fin 2');
    expect(t.lines().filter((l) => l.kind === 'info' && l.history).length).toBe(3);
    expect(t.lines().filter((l) => /marta/.test(l.text)).map((l) => l.text)).toEqual(['marta ha entrado en #canal']);
  });

  it('como UnrealIRCd: solo mensajes, con identificador; alguien que se llama HistServ es una persona más', async () => {
    const story = [
      `time=${at(0)};msgid=u1 :ana!a@h PRIVMSG #canal :buenas`,
      `time=${at(1)};msgid=u2 :HistServ!~hs@clk-4F1A.example.net PRIVMSG #canal :yo: no soy un servicio`,
      // Dos mensajes iguales y seguidos son dos mensajes.
      `time=${at(2)};msgid=u3 :luis!l@h PRIVMSG #canal :jaja`,
      `time=${at(2)};msgid=u4 :luis!l@h PRIVMSG #canal :jaja`,
      `time=${at(3)};msgid=u5 :ana!a@h NOTICE #canal :fin 1`,
    ];
    const t = await connect({ caps: 'server-time message-tags batch draft/chathistory', story });
    await t.seen('fin 1');
    expect(t.lines().filter((l) => l.history).map((l) => [l.kind, l.nick, l.text])).toEqual([
      ['msg', 'ana', 'buenas'], ['msg', 'HistServ', 'yo: no soy un servicio'], ['msg', 'luis', 'jaja'], ['msg', 'luis', 'jaja'], ['notice', 'ana', 'fin 1'],
    ]);

    // Luis lo vuelve a decir en directo; al reconectar, el historial lo trae todo otra vez y algo nuevo.
    const now = new Date().toISOString();
    t.live(`@time=${now};msgid=u6 :luis!l@h PRIVMSG #canal :jaja`);
    await waitFor(() => t.count('jaja') === 3, 'el mensaje en directo');
    story.push(`time=${now};msgid=u6 :luis!l@h PRIVMSG #canal :jaja`, `time=${new Date().toISOString()};msgid=u7 :luis!l@h PRIVMSG #canal :jaja`, `time=${new Date().toISOString()};msgid=u8 :ana!a@h PRIVMSG #canal :fin 2`);
    t.app.input(t.sid, '#canal', '/reconnect');
    await t.seen('fin 2');
    expect(['buenas', 'yo: no soy un servicio', 'jaja', 'fin 1', 'fin 2'].map((x) => t.count(x))).toEqual([1, 1, 4, 1, 1]);
  }, 15000);

  it('como InspIRCd: el historial llega solo al entrar y sin identificadores', async () => {
    const story = [
      `time=${at(0)} :ana!a@h PRIVMSG #canal :buenas`,
      `time=${at(1)} :luis!l@h PRIVMSG #canal :jaja`,
      `time=${at(1, 1)} :luis!l@h PRIVMSG #canal :jaja`,
      `time=${at(2)} :ana!a@h PRIVMSG #canal :fin 1`,
    ];
    const t = await connect({ caps: 'server-time batch', story, onJoin: true });
    await t.seen('fin 1');
    expect(t.got.some((l) => l.startsWith('CHATHISTORY'))).toBe(false);
    expect(t.lines().filter((l) => l.history).map((l) => l.text)).toEqual(['buenas', 'jaja', 'jaja', 'fin 1']);

    // Luis dice algo en directo y, mientras se reconecta, lo repite un segundo después: al volver, el servidor
    // reproduce todo el historial. Lo ya escrito no se repite y el mensaje que faltaba no se pierde.
    const now = Date.now();
    t.live(`@time=${new Date(now).toISOString()} :luis!l@h PRIVMSG #canal :otra vez`);
    await t.seen('otra vez');
    story.push(
      `time=${new Date(now).toISOString()} :luis!l@h PRIVMSG #canal :otra vez`,
      `time=${new Date(now + 1000).toISOString()} :luis!l@h PRIVMSG #canal :otra vez`,
      `time=${new Date(now + 2000).toISOString()} :ana!a@h PRIVMSG #canal :fin 2`,
    );
    t.app.input(t.sid, '#canal', '/reconnect');
    await t.seen('fin 2');
    expect(['buenas', 'jaja', 'otra vez', 'fin 1', 'fin 2'].map((x) => t.count(x))).toEqual([1, 2, 2, 1, 1]);
    const again = t.lines().filter((l) => l.text === 'otra vez');
    expect(again.map((l) => [!!l.history, l.time])).toEqual([[false, now], [true, now + 1000]]);
  }, 15000);
});

describe('servidores sin historial', () => {
  it('como Bahamut (ni contesta a CAP): no se pide historial y lo que pasa ahora se cuenta entero, aunque se repita', async () => {
    const t = await connect({ caps: null, story: [] });
    await waitFor(() => t.client().channel('#canal')?.users.size === 3, 'la lista de gente');
    // Sin etiquetas no hay hora ni identificador: luis sale y entra dos veces seguidas y repite un mensaje.
    t.live(
      ':luis!l@h PART #canal', ':luis!l@h JOIN #canal', ':luis!l@h PART #canal', ':luis!l@h JOIN #canal',
      ':luis!l@h PRIVMSG #canal :jaja', ':luis!l@h PRIVMSG #canal :jaja', ':ana!a@h PRIVMSG #canal :fin',
    );
    await t.seen('fin');
    expect(t.got.some((l) => l.startsWith('CAP REQ') || l.startsWith('CHATHISTORY'))).toBe(false);
    expect(t.lines().filter((l) => l.nick === 'luis').map((l) => [l.kind, l.text])).toEqual([
      ['part', 'luis ha salido de #canal'], ['join', 'luis ha entrado en #canal'], ['part', 'luis ha salido de #canal'], ['join', 'luis ha entrado en #canal'],
      ['msg', 'jaja'], ['msg', 'jaja'],
    ]);
    expect(t.lines().some((l) => l.history || l.msgid)).toBe(false);
    expect([...t.client().channel('#canal')!.users.keys()].sort()).toEqual(['ana', 'luis', 'yo']);
  });

  it('un lote que no es de historial (netsplit, netjoin) es de ahora: cambia la lista de gente', async () => {
    const t = await connect({ caps: 'server-time message-tags batch', story: [] });
    await waitFor(() => t.client().channel('#canal')?.users.size === 3, 'la lista de gente');
    t.live(
      ':srv BATCH +n1 netsplit hub.test hoja.test',
      '@batch=n1 :ana!a@h QUIT :hub.test hoja.test',
      '@batch=n1 :luis!l@h QUIT :hub.test hoja.test',
      ':srv BATCH -n1',
      ':srv BATCH +n2 netjoin hub.test hoja.test',
      '@batch=n2 :ana!a@h JOIN #canal',
      ':srv BATCH -n2',
      ':ana!a@h PRIVMSG #canal :fin',
    );
    await t.seen('fin');
    expect(t.got.some((l) => l.startsWith('CHATHISTORY'))).toBe(false);
    expect([...t.client().channel('#canal')!.users.keys()].sort()).toEqual(['ana', 'yo']);
    expect(t.lines().filter((l) => l.kind === 'quit' || (l.kind === 'join' && l.nick === 'ana')).map((l) => [l.text, !!l.history])).toEqual([
      ['ana ha abandonado el IRC (hub.test hoja.test)', false],
      ['luis ha abandonado el IRC (hub.test hoja.test)', false],
      ['ana ha entrado en #canal', false],
    ]);
    const nicks = t.ev.flatMap((e) => (e.type === 'nicks' ? [e.nicks.map((n) => n.prefix + n.nick)] : []));
    expect(nicks[nicks.length - 1]).toEqual(['ana', 'yo']);
  });
});
