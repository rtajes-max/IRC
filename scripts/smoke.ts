/**
 * Prueba de humo contra un servidor IRC real, usando el mismo núcleo que la aplicación.
 *
 *   npm run smoke                              → irc.rogertp.es:6697 con TLS
 *   npm run smoke -- servidor [puerto] [--plain] [--nick N] [--channel #c] [--traza] [--sin-verificar]
 *   ONDA_SMOKE_PASSWORD=… npm run smoke -- --account cuenta      (SASL; la contraseña solo por variable de entorno)
 *
 * Entran dos personas de prueba en un canal de pruebas (por defecto #onda-prueba, no en #general), se escriben por
 * el canal y por privado, y salen. La primera es el cliente IRC a secas, para ver qué dice el servidor. La segunda es
 * la aplicación entera sin su ventana (el núcleo que hay detrás, con sus ventanas de estado, de canal y de privado),
 * para ver lo que vería quien la usa: que no enseña errores al entrar, el historial al llegar a un canal, la lista
 * de canales y la ficha de una persona. Con TLS, cada una presenta un certificado de cliente recién creado: se
 * comprueba que el servidor ve la misma huella que enseña Onda y que un certificado que la red no conoce no impide
 * entrar.
 *
 * No registra cuentas ni pide el estado de operador, y solo abre dos conexiones: los servidores limitan cuántas
 * admiten seguidas desde un mismo sitio (UnrealIRCd, tres por minuto). `--traza` enseña además lo que el servidor
 * dice mientras se entra y lo que la aplicación pone en su ventana de estado; `--sin-verificar` acepta el
 * certificado de un servidor de pruebas montado en local.
 */
import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import { AppCore } from '../src/core/app';
import { certDetails, cleanFingerprint, generateIdentity } from '../src/core/certs';
import { IrcClient, MessageEvent, SaslMech } from '../src/core/irc/client';
import { Line, STATUS, UiEvent } from '../src/core/types';

const args = process.argv.slice(2);
const flag = (name: string) => {
  const i = args.indexOf(name);
  if (i === -1) return undefined;
  const v = args[i + 1];
  args.splice(i, 2);
  return v;
};
const option = (name: string) => {
  const i = args.indexOf(name);
  if (i !== -1) args.splice(i, 1);
  return i !== -1;
};
const plain = option('--plain');
const trace = option('--traza');
const unverified = option('--sin-verificar');
const nick = flag('--nick') ?? 'onda' + Math.floor(Math.random() * 9000 + 1000);
const channel = flag('--channel') ?? '#onda-prueba';
const account = flag('--account');
const host = args[0] ?? 'irc.rogertp.es';
const port = Number(args[1]) || (plain ? 6667 : 6697);
const password = process.env.ONDA_SMOKE_PASSWORD;

let failed = 0;
const title = (what: string) => console.log(`\n${what}`);
const ok = (what: string, detail = '') => console.log(`  ✓ ${what}${detail ? ` — ${detail}` : ''}`);
const bad = (what: string, detail = '') => {
  failed++;
  console.log(`  ✗ ${what}${detail ? ` — ${detail}` : ''}`);
};
const info = (what: string) => console.log(`  · ${what}`);

function waitFor(cond: () => boolean, ms: number): Promise<boolean> {
  return new Promise((resolve) => {
    const start = Date.now();
    const t = setInterval(() => {
      if (cond() || Date.now() - start > ms) {
        clearInterval(t);
        resolve(cond());
      }
    }, 50);
  });
}

interface Reply {
  command: string;
  params: string[];
}

/** Una persona de prueba: su conexión y lo que el servidor le va diciendo. */
interface Person {
  c: IrcClient;
  error: string;
  /** Resultado del inicio de sesión, si se ha intentado: si ha valido, lo que dijo el servidor y con qué. */
  sasl: { ok: boolean; text: string; mech: SaslMech } | null;
  messages: MessageEvent[];
  numerics: Reply[];
  /** Lo que ha llegado del servidor y lo enviado, sin lo que identifica a nadie más ni contraseñas. */
  lines: string[];
  fingerprint: string;
}

/** Los números, avisos y errores del propio servidor; nunca lo que escriben otras personas. */
function fromServer(line: string): boolean {
  const m = /^(?:@\S+ )?(?::(\S+) )?(\S+)/.exec(line);
  if (!m) return false;
  const [, prefix = '', command] = m;
  if (prefix.includes('!')) return false;
  return /^\d{3}$/.test(command) || ['NOTICE', 'ERROR', 'CAP', 'AUTHENTICATE', 'PING', 'MODE'].includes(command);
}

/** Lo que se envía, sin secretos: ni contraseñas ni lo que va dentro de un inicio de sesión. */
function sent(line: string): string {
  if (/^PASS /i.test(line)) return 'PASS ***';
  if (/^OPER /i.test(line)) return 'OPER ***';
  if (/^AUTHENTICATE /i.test(line) && !/^AUTHENTICATE (PLAIN|EXTERNAL|\+|\*)$/i.test(line)) return 'AUTHENTICATE ***';
  if (/^PRIVMSG \S*serv\b/i.test(line)) return line.replace(/ :.*/, ' :***');
  return line;
}

function person(who: string, useCert: boolean): Person {
  const id = useCert ? generateIdentity() : undefined;
  const c = new IrcClient({
    host, port, tls: !plain, rejectUnauthorized: !unverified, nick: who, username: 'onda', realname: 'Prueba de humo de Onda IRC',
    clientCert: id,
    // Con cuenta y contraseña se prueba eso; sin ellas, que un certificado desconocido no estorba.
    sasl: account && password ? { account, password } : id ? { external: true } : undefined,
  });
  const p: Person = { c, error: '', sasl: null, messages: [], numerics: [], lines: [], fingerprint: id ? certDetails(id.cert).fingerprint : '' };
  c.on('error', (e: Error) => (p.error = e.message));
  c.on('servererror', (t: string) => (p.error = t));
  c.on('sasl', (okSasl: boolean, text: string, mech: SaslMech) => (p.sasl = { ok: okSasl, text, mech }));
  c.on('message', (m: MessageEvent) => p.messages.push(m));
  c.on('numeric', (m: Reply) => p.numerics.push({ command: m.command, params: m.params }));
  c.on('raw', (dir: 'in' | 'out', line: string) => {
    if (dir === 'out') p.lines.push(`>> ${sent(line)}`);
    else if (fromServer(line)) p.lines.push(`<< ${line}`);
  });
  return p;
}

/** La aplicación entera, sin su ventana: lo que pondría en cada una de las suyas. */
interface App {
  core: AppCore;
  sid: string;
  dir: string;
  events: UiEvent[];
  /** Huella del certificado que presenta («» sin cifrado). */
  fingerprint: string;
  /** Lo que enseña una ventana (la de estado, un canal o un privado), en orden. */
  shown: (buffer: string) => Line[];
  state: () => string;
  /** La conexión se ha caído alguna vez (la aplicación, por su cuenta, volvería a intentarlo). */
  dropped: () => boolean;
  nick: () => string;
}

type Ev<T extends UiEvent['type']> = Extract<UiEvent, { type: T }>;

/**
 * Arranca la aplicación en una carpeta de usar y tirar y la conecta como lo haría quien la usa: una red nueva con
 * su certificado e «Iniciar sesión en mi cuenta con el certificado», que es como se entra en una red donde el
 * certificado sirve para algo.
 */
function application(who: string): App {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'onda-humo-'));
  const core = new AppCore({ dataDir: dir });
  const events: UiEvent[] = [];
  core.on('ui', (ev: UiEvent) => events.push(ev));
  const cert = plain ? undefined : core.createCert('Prueba de humo');
  const sid = core.connect({
    name: 'Prueba de humo', host, port, tls: !plain, allowInvalidCert: unverified, nick: who, username: 'onda', realname: 'Prueba de humo de Onda IRC',
    autojoin: [], cert: cert?.fp, saslExternal: !!cert,
  });
  const session = () => [...events].reverse().find((e): e is Ev<'session'> => e.type === 'session' && e.sid === sid);
  return {
    core, sid, dir, events, fingerprint: cert?.fp ?? '',
    shown: (buffer) => events.filter((e): e is Ev<'line'> => e.type === 'line' && e.sid === sid && same(e.buffer, buffer)).map((e) => e.line),
    state: () => session()?.state ?? 'connecting',
    dropped: () => events.some((e) => e.type === 'session' && e.sid === sid && e.state === 'disconnected'),
    nick: () => session()?.nick ?? who,
  };
}

/** Lo último que ha dicho el servidor, para entender un fallo. */
function lately(p: Person, n = 8): string {
  const last = p.lines.filter((l) => l.startsWith('<<') && !/ (372|375|376|PING) /.test(l)).slice(-n);
  return last.length ? '\n      ' + last.join('\n      ') : '';
}

async function enter(p: Person, what: string): Promise<boolean> {
  const c = p.c;
  c.connect();
  if (!(await waitFor(() => c.connected || !!p.error, 15000)) || !c.connected) {
    bad(`${what}: conexión`, p.error || 'sin respuesta en 15 s');
    return false;
  }
  ok(`${what}: conexión establecida`, plain ? 'sin cifrar' : unverified ? 'TLS, sin verificar el certificado del servidor' : 'TLS con certificado verificado');
  if (!(await waitFor(() => c.registered || !!p.error, 40000)) || !c.registered) {
    bad(`${what}: entrada en el servidor`, (p.error || 'sin respuesta en 40 s') + lately(p));
    c.disconnect();
    return false;
  }
  ok(`${what}: entrada en el servidor`, `nick ${c.nick}`);
  await waitFor(() => !!c.isupport.CHANTYPES, 5000);
  return true;
}

/** Envía una orden y espera a uno de los números que la cierran; devuelve los que han llegado mientras tanto. */
async function ask(p: Person, line: string, ends: (r: Reply) => boolean, ms = 15000): Promise<{ done: boolean; got: Reply[] }> {
  const from = p.numerics.length;
  p.c.send(line);
  const done = await waitFor(() => p.numerics.slice(from).some(ends), ms);
  return { done, got: p.numerics.slice(from) };
}

const last = (r: Reply) => r.params[r.params.length - 1] ?? '';
const sleep = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms));
const same = (a: string, b: string) => a.toLowerCase() === b.toLowerCase();

async function main(): Promise<void> {
  console.log(`Prueba de humo: ${host}:${port} ${plain ? '(sin cifrar)' : '(TLS)'} como ${nick}`);
  if (account && !password) {
    console.log('Falta la variable de entorno ONDA_SMOKE_PASSWORD para --account.');
    process.exit(2);
  }

  // ------------------------------------------------------------ la primera persona
  title('Entrar');
  const a = person(nick, !plain);
  const c = a.c;
  if (!(await enter(a, 'Primera persona'))) process.exit(1);
  // Los modos propios llegan justo después de la bienvenida.
  await waitFor(() => !!c.userModes, 3000);
  info(`Red: ${c.network} · servidor: ${c.serverName} · programa: ${c.serverVersion || '?'}`);
  info(`Capacidades que ofrece: ${[...c.availableCaps].map(([k, v]) => (v ? `${k}=${v}` : k)).sort().join(' ') || '(ninguna)'}`);
  info(`Capacidades activas: ${[...c.caps].sort().join(' ') || '(ninguna)'}`);
  info(`ISUPPORT: NICKLEN=${c.isupport.NICKLEN ?? '?'} CHANTYPES=${c.isupport.CHANTYPES ?? '?'} PREFIX=${c.isupport.PREFIX ?? '?'} MONITOR=${c.isupport.MONITOR ?? 'no'} CASEMAPPING=${c.isupport.CASEMAPPING ?? '?'}`);
  info(`Modos propios al entrar: ${c.userModes ? '+' + c.userModes : '(ninguno)'}`);
  for (const cap of ['server-time', 'message-tags', 'echo-message', 'batch']) {
    if (c.caps.has(cap)) ok(`Capacidad ${cap}`);
    else info(`El servidor no ofrece ${cap}`);
  }
  if (trace) {
    title('Lo que dice el servidor mientras se entra');
    const motd = a.lines.filter((l) => / 372 /.test(l)).length;
    for (const l of a.lines.filter((x) => !/ 372 /.test(x)).slice(0, 70)) console.log(`      ${l}`);
    if (motd) console.log(`      (y ${motd} líneas de mensaje del día)`);
  }

  // ------------------------------------------------------------ cuenta y certificado
  title('Cuenta y certificado');
  const mechs = c.availableCaps.get('sasl');
  if (account) {
    if (a.sasl?.ok) ok('Autenticación SASL', account);
    else bad('Autenticación SASL', a.sasl?.text || 'rechazada o no ofrecida por el servidor');
  } else if (!plain) {
    if (mechs === undefined) info('La red no ofrece iniciar sesión al entrar (sin SASL): las cuentas, si las hay, van por NickServ');
    else if (!a.sasl) bad('Inicio de sesión con certificado', `el servidor ofrece sasl=${mechs} pero no ha contestado al intento` + lately(a));
    else if (a.sasl.ok) bad('Inicio de sesión con certificado', 'el servidor ha dado por buena una cuenta con un certificado recién creado');
    else if (!a.sasl.text) info(`La red admite cuentas (sasl=${mechs}) pero no con certificado`);
    else ok('Un certificado que la red no conoce no impide entrar', `el servidor dice «${a.sasl.text}» y se entra sin cuenta`);
  }
  if (plain) info('Sin cifrado no se presenta certificado de cliente');
  else {
    const whois = await ask(a, `WHOIS ${c.nick}`, (r) => r.command === '318' || r.command === '401');
    const line = whois.got.find((r) => r.command === '276');
    const seen = cleanFingerprint(/[0-9a-f:]{64,}/i.exec(line ? last(line) : '')?.[0] ?? '');
    if (seen && seen === a.fingerprint) ok('El servidor ve tu certificado de cliente', `la misma huella que enseña Onda: ${seen.slice(0, 16)}…`);
    else if (seen) bad('El servidor ve otro certificado', `huella que dice: ${seen}; la de Onda: ${a.fingerprint}`);
    else if (/unreal|ergo|oragono|inspircd|solanum/i.test(c.serverVersion)) {
      bad('El servidor no dice haber visto el certificado de cliente', 'en tu propia ficha (WHOIS) no viene su huella (276)' + lately(a));
    } else info('Este servidor no enseña la huella del certificado en la ficha (WHOIS)');
    if (whois.got.some((r) => r.command === '671')) ok('El servidor te ve con conexión cifrada');
  }

  // ------------------------------------------------------------ canal
  title('Canal');
  c.join(channel);
  if (await waitFor(() => !!c.channel(channel), 15000)) {
    await waitFor(() => (c.channel(channel)?.users.size ?? 0) > 0, 5000);
    ok(`Entrada en ${channel}`, `${c.channel(channel)!.users.size} usuario(s)`);
  } else {
    bad(`Entrada en ${channel}`, 'el servidor no lo ha confirmado' + lately(a));
  }

  /** Lo primero que se dice en el canal, y si el servidor lo guarda para quien llegue después. */
  let first = '';
  let stored = false;
  if (c.channel(channel)) {
    // En UnrealIRCd el historial es cosa de cada canal (+H líneas:minutos) y viene apagado. Quien estrena un canal
    // manda en él, así que se enciende aquí: es lo que deja comprobar que quien llega después ve lo anterior.
    const me = [...c.channel(channel)!.users.values()].find((u) => same(u.nick, c.nick));
    const perChannel = (c.isupport.CHANMODES ?? '').split(',').slice(0, 3).join('').includes('H');
    if (perChannel && me?.prefix.includes('@') && !c.channel(channel)!.modes.has('H')) {
      c.send(`MODE ${channel} +H 20:60`);
      if (await waitFor(() => !!c.channel(channel)?.modes.has('H'), 8000)) ok('Historial del canal activado', `+H ${c.channel(channel)!.modes.get('H')}`);
      else info('El servidor no ha dejado activar el historial del canal (+H)' + lately(a, 3));
    }

    const text = `prueba de humo ${Date.now()} áéíñ 🚀`;
    c.say(channel, text);
    if (await waitFor(() => a.messages.some((m) => m.self && m.text === text), 10000)) {
      const echo = a.messages.find((m) => m.self && m.text === text)!;
      first = text;
      ok('Envío de mensaje', c.caps.has('echo-message') ? `eco del servidor recibido${echo.tags.msgid ? ' con msgid' : ''}` : 'eco local');
    } else bad('Envío de mensaje', 'no llegó el eco' + lately(a));

    if (c.caps.has('draft/chathistory') || c.caps.has('chathistory')) {
      const before = a.messages.length;
      c.requestHistory(channel, 10);
      if (await waitFor(() => a.messages.slice(before).some((m) => m.history), 8000)) {
        stored = a.messages.slice(before).some((m) => m.history && m.text === first);
        ok('Historial del servidor (chathistory)');
      } else info('chathistory no devolvió mensajes (normal en un canal sin historial activado)');
    }
  }

  // ------------------------------------------------------------ la segunda persona: la aplicación entera
  title('La aplicación entera, como segunda persona');
  const b = application(`${nick}b`.slice(0, Number(c.isupport.NICKLEN) || 30));
  const status = () => b.shown(STATUS);
  const errors = (lines: Line[]) => lines.filter((l) => l.kind === 'error');
  const texts = (lines: Line[]) => '\n      ' + lines.map((l) => `[${l.kind}] ${visible(l)}`).join('\n      ');
  /** Lo que la aplicación enseña, salvo lo que haya escrito alguien que no es de la prueba. */
  const visible = (l: Line) => (l.nick && !l.nick.includes('.') && !same(l.nick, c.nick) && !same(l.nick, b.nick()) ? '(algo de otra persona: no se enseña aquí)' : l.text);
  // Si la conexión se cae, la aplicación vuelve a intentarlo sola: aquí no se la deja, que el servidor es de verdad.
  await waitFor(() => b.state() === 'connected' || b.dropped(), 45000);
  const inside = b.state() === 'connected' && !b.dropped();
  if (!inside) {
    bad('La aplicación entra en el servidor', texts(status().slice(-8)));
    b.core.closeSession(b.sid);
  } else {
    ok('La aplicación entra en el servidor', `nick ${b.nick()}`);
    // Lo que el servidor dice nada más entrar (mensaje del día, modos, avisos) llega en los instantes siguientes.
    await sleep(3000);
    // Con cuentas en la red, que no conozca un certificado recién creado sí se dice como error; lo demás no debe serlo.
    const expected = (l: Line) => mechs !== undefined && /certificado/.test(l.text);
    const wrong = errors(status()).filter((l) => !expected(l));
    if (!wrong.length) ok('La ventana de estado no enseña ningún error al entrar');
    else bad('La ventana de estado enseña errores al entrar', texts(wrong));
    if (!plain && mechs === undefined) {
      if (status().some((l) => l.kind !== 'error' && /no ofrece iniciar sesión al conectar/.test(l.text))) ok('Red sin cuentas: se dice sin alarma que el certificado se presenta igual');
      else bad('Red sin cuentas: falta la explicación sobre el certificado', texts(status().slice(-8)));
    }

    // La ficha de una persona, pedida como la pediría cualquiera; el «Fin del WHOIS» lo pone Onda, no el servidor.
    const before = status().length;
    b.core.input(b.sid, STATUS, `/whois ${b.nick()}`);
    if (await waitFor(() => status().slice(before).some((l) => /^Fin del WHOIS de /.test(l.text)), 15000)) {
      const card = status().slice(before);
      ok('Ficha de una persona (/whois) en la aplicación', `${card.length - 1} dato(s)`);
      if (!plain) {
        const seen = card.map((l) => cleanFingerprint(/\b[0-9a-f:]{64,}\b/i.exec(l.text)?.[0] ?? '')).find((fp) => fp.length === 64);
        if (seen === b.fingerprint) ok('La ficha enseña la huella del certificado de la aplicación', `${seen.slice(0, 16)}…`);
        else if (seen) bad('La ficha enseña otra huella', `la que sale: ${seen}; la de Onda: ${b.fingerprint}`);
        else if (/unreal|ergo|oragono|inspircd|solanum/i.test(c.serverVersion)) bad('La ficha no enseña la huella del certificado', texts(card));
      }
    } else bad('Ficha de una persona (/whois) en la aplicación', 'no ha llegado entera' + texts(status().slice(before)));

    if (c.channel(channel)) {
      const room = () => b.shown(channel);
      b.core.input(b.sid, STATUS, `/join ${channel}`);
      const both = await waitFor(
        () => b.events.some((e) => e.type === 'buffer:add' && e.sid === b.sid && same(e.buffer, channel)) && [...(c.channel(channel)?.users.values() ?? [])].some((u) => same(u.nick, b.nick())),
        15000,
      );
      if (both) ok('La aplicación entra en el canal y la primera persona la ve');
      else bad('La aplicación entra en el canal y la primera persona la ve', texts(status().slice(-6)));
      if (both) {
        if (stored) {
          // Lo que se dijo antes de llegar lo pide la aplicación al entrar: tiene que salir, y una sola vez.
          await waitFor(() => room().some((l) => l.text === first), 10000);
          await sleep(1500);
          const old = room().filter((l) => l.text === first);
          if (old.length === 1 && old[0]!.history) ok('Al llegar, la aplicación enseña lo que se dijo antes', 'una sola vez y marcado como historial');
          else if (old.length === 1) bad('Lo anterior a la llegada sale sin marcar como historial');
          else if (!old.length) bad('Al llegar, la aplicación no enseña lo que se dijo antes', texts(room().slice(-6)));
          else bad('Lo anterior a la llegada sale repetido', `${old.length} veces`);
        }
        const said = `hola desde ${c.nick} ${Date.now()}`;
        c.say(channel, said);
        if (await waitFor(() => room().some((l) => l.kind === 'msg' && l.text === said && same(l.nick ?? '', c.nick) && !l.history), 10000)) ok('Mensaje de una persona a la aplicación por el canal');
        else bad('Mensaje de una persona a la aplicación por el canal', 'no sale en la ventana del canal' + texts(room().slice(-6)));
        const reply = `hola desde la aplicación ${Date.now()}`;
        b.core.input(b.sid, channel, reply);
        const got = await waitFor(() => a.messages.some((m) => m.text === reply && same(m.from, b.nick()) && same(m.target, channel)), 10000);
        await waitFor(() => room().some((l) => l.text === reply), 5000);
        await sleep(500);
        const mine = room().filter((l) => l.text === reply);
        if (got && mine.length === 1 && mine[0]!.self) ok('La aplicación escribe en el canal', 'la otra persona lo recibe y la aplicación lo enseña una sola vez');
        else bad('La aplicación escribe en el canal', !got ? 'la otra persona no lo ha recibido' + lately(a) : `la aplicación lo enseña ${mine.length} veces`);
      }
    }

    const pm = `privado de prueba ${Date.now()}`;
    c.say(b.nick(), pm);
    if (await waitFor(() => b.shown(c.nick).some((l) => l.text === pm && same(l.nick ?? '', c.nick)), 10000)) {
      ok('Mensaje privado', `la aplicación abre la conversación con ${c.nick}`);
      const back = `recibido ${Date.now()}`;
      b.core.input(b.sid, c.nick, back);
      if (await waitFor(() => a.messages.some((m) => m.text === back && same(m.from, b.nick())), 10000)) ok('Respuesta por privado desde la aplicación');
      else bad('Respuesta por privado desde la aplicación', 'no ha llegado' + lately(a));
    } else bad('Mensaje privado', 'no sale en la aplicación' + texts(status().slice(-6)));

    // La lista de canales, como la pide la ventana «Lista de canales». Si la red hace esperar a quien acaba de
    // llegar (UnrealIRCd tal como viene, un minuto), la aplicación lo dice y la pide sola.
    const from = b.events.length;
    type Answer = Ev<'chanlist'> | Ev<'chanlist:error'> | Ev<'chanlist:wait'>;
    const answers = () => b.events.slice(from).filter((e): e is Answer => (e.type === 'chanlist' || e.type === 'chanlist:error' || e.type === 'chanlist:wait') && e.sid === b.sid);
    const final = () => answers().find((e) => e.type !== 'chanlist:wait');
    b.core.input(b.sid, STATUS, '/list');
    await waitFor(() => answers().length > 0, 20000);
    const wait = answers().find((e): e is Ev<'chanlist:wait'> => e.type === 'chanlist:wait');
    if (wait && !final()) {
      info(`La red no da la lista hasta llevar ${wait.need} s conectado: la aplicación lo dice y la pedirá sola en ${wait.seconds} s`);
      await waitFor(() => !!final(), (wait.seconds + 20) * 1000);
    }
    const listed = final();
    if (listed?.type === 'chanlist') {
      const here = listed.channels.some((ch) => same(ch.name, channel));
      ok(`Lista de canales en la aplicación${wait ? ', pedida sola tras la espera' : ''}`, `${listed.channels.length} canal(es)${here ? `, entre ellos ${channel}` : ''}`);
    } else if (listed?.type === 'chanlist:error') info(`La red no da la lista de canales y la aplicación lo dice: «${listed.text}»`);
    else bad('Lista de canales en la aplicación', 'no ha llegado ni se ha explicado por qué' + texts(status().slice(-6)));

    if (trace) {
      title('Lo que la aplicación ha puesto en su ventana de estado');
      const motd = new Set(a.numerics.filter((r) => r.command === '372').map(last));
      const lines = status().filter((l) => !motd.has(l.text));
      for (const l of lines.slice(0, 90)) console.log(`      [${l.kind}] ${visible(l)}`);
      if (lines.length > 90) console.log(`      (y ${lines.length - 90} líneas más)`);
      if (lines.length < status().length) console.log(`      (y ${status().length - lines.length} líneas de mensaje del día)`);
    }
  }

  // ------------------------------------------------------------ lo que la red deja hacer nada más entrar
  title('Lista de canales y servicios');
  const noList = (r: Reply) => ['263', '416', '481'].includes(r.command) || (r.command === '421' && same(r.params[1] ?? '', 'LIST'));
  const list = await ask(a, 'LIST', (r) => r.command === '323' || noList(r), 20000);
  const refused = list.got.find(noList);
  if (refused) info(`El servidor no da todavía la lista de canales (${refused.command}): «${last(refused)}»`);
  else if (list.done) ok('Lista de canales', `${list.got.filter((r) => r.command === '322').length} canal(es)`);
  else bad('Lista de canales', 'el servidor no ha contestado' + lately(a));

  const serv = await ask(a, 'WHOIS NickServ', (r) => r.command === '318' || r.command === '401');
  const who = serv.got.find((r) => r.command === '311');
  const where = serv.got.find((r) => r.command === '312');
  if (who) info(`NickServ está: «${last(who)}»${where ? ` · en ${where.params[2] ?? '?'} («${last(where)}»)` : ''}`);
  else info('No hay NickServ en esta red ahora mismo: no se pueden registrar apodos con /register');

  // ------------------------------------------------------------ salir
  title('Salir');
  if (c.channel(channel)) {
    c.part(channel, 'fin de la prueba');
    if (await waitFor(() => !c.channel(channel), 8000)) ok(`Salida de ${channel}`);
    else bad(`Salida de ${channel}`);
  }
  if (inside) {
    if (c.channel(channel)) b.core.input(b.sid, channel, `/part ${channel}`);
    await sleep(500);
    b.core.closeSession(b.sid);
  }
  b.core.shutdown();
  c.disconnect('prueba de humo terminada');
  await waitFor(() => !c.connected, 5000);
  // La carpeta de la aplicación (su configuración y el certificado de la prueba) no se queda en el disco.
  fs.rmSync(b.dir, { recursive: true, force: true });
  console.log(failed ? `\nResultado: ${failed} comprobación(es) fallida(s).` : '\nResultado: todo correcto.');
  process.exit(failed ? 1 : 0);
}

void main();
