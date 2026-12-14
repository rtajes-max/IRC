/**
 * Prueba de humo contra un servidor IRC real, usando el mismo núcleo que la aplicación.
 *
 *   npm run smoke                              → irc.rogertp.es:6697 con TLS
 *   npm run smoke -- servidor [puerto] [--plain] [--nick N] [--channel #c] [--traza] [--sin-verificar]
 *   ONDA_SMOKE_PASSWORD=… npm run smoke -- --account cuenta      (SASL; la contraseña solo por variable de entorno)
 *
 * Entran dos personas de prueba en un canal de pruebas (por defecto #onda-prueba, no en #general), se escriben por
 * el canal y por privado, y salen. Con TLS, la primera presenta un certificado de cliente recién creado: se comprueba
 * que el servidor ve la misma huella que enseña Onda y que un certificado que la red no conoce no impide entrar.
 *
 * No registra cuentas ni pide el estado de operador, y solo abre dos conexiones: los servidores limitan cuántas
 * admiten seguidas desde un mismo sitio (UnrealIRCd, tres por minuto). `--traza` enseña además lo que el servidor
 * dice mientras se entra; `--sin-verificar` acepta el certificado de un servidor de pruebas montado en local.
 */
import { certDetails, cleanFingerprint, generateIdentity } from '../src/core/certs';
import { IrcClient, MessageEvent, SaslMech } from '../src/core/irc/client';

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

  if (c.channel(channel)) {
    const text = `prueba de humo ${Date.now()} áéíñ 🚀`;
    c.say(channel, text);
    if (await waitFor(() => a.messages.some((m) => m.self && m.text === text), 10000)) {
      const echo = a.messages.find((m) => m.self && m.text === text)!;
      ok('Envío de mensaje', c.caps.has('echo-message') ? `eco del servidor recibido${echo.tags.msgid ? ' con msgid' : ''}` : 'eco local');
    } else bad('Envío de mensaje', 'no llegó el eco' + lately(a));

    if (c.caps.has('draft/chathistory') || c.caps.has('chathistory')) {
      const before = a.messages.length;
      c.requestHistory(channel, 10);
      if (await waitFor(() => a.messages.slice(before).some((m) => m.history), 8000)) ok('Historial del servidor (chathistory)');
      else info('chathistory no devolvió mensajes (normal en un canal sin historial activado)');
    }
  }

  // ------------------------------------------------------------ la segunda persona
  title('Dos personas');
  const b = person(`${nick}b`.slice(0, Number(c.isupport.NICKLEN) || 30), false);
  const d = b.c;
  if (await enter(b, 'Segunda persona')) {
    if (c.channel(channel)) {
      d.join(channel);
      const both = await waitFor(() => !!d.channel(channel) && [...(c.channel(channel)?.users.values() ?? [])].some((u) => same(u.nick, d.nick)), 15000);
      if (both) ok('Las dos se ven en el canal', `${d.channel(channel)!.users.size} usuario(s)`);
      else bad('Las dos se ven en el canal', 'la segunda no ha entrado o la primera no la ve' + lately(b));
      if (both) {
        const said = `hola desde ${c.nick} ${Date.now()}`;
        c.say(channel, said);
        if (await waitFor(() => b.messages.some((m) => m.text === said && same(m.from, c.nick) && same(m.target, channel)), 10000)) ok('Mensaje de una a otra por el canal');
        else bad('Mensaje de una a otra por el canal', 'no ha llegado' + lately(b));
      }
    }
    const pm = `privado de prueba ${Date.now()}`;
    d.say(c.nick, pm);
    if (await waitFor(() => a.messages.some((m) => m.text === pm && same(m.from, d.nick)), 10000)) {
      ok('Mensaje privado', `de ${d.nick} a ${c.nick}`);
      const back = `recibido ${Date.now()}`;
      c.say(d.nick, back);
      if (await waitFor(() => b.messages.some((m) => m.text === back && same(m.from, c.nick)), 10000)) ok('Respuesta por privado');
      else bad('Respuesta por privado', 'no ha llegado' + lately(a));
    } else bad('Mensaje privado', 'no ha llegado' + lately(b));
    d.disconnect('prueba de humo terminada');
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
  c.disconnect('prueba de humo terminada');
  await waitFor(() => !c.connected && !d.connected, 5000);
  console.log(failed ? `\nResultado: ${failed} comprobación(es) fallida(s).` : '\nResultado: todo correcto.');
  process.exit(failed ? 1 : 0);
}

void main();
