import * as fs from 'node:fs';
import * as net from 'node:net';
import * as os from 'node:os';
import * as path from 'node:path';
import * as tls from 'node:tls';
import { afterEach, describe, expect, it } from 'vitest';
import { AppCore, OPER_DELAY } from '../src/core/app';
import { CertError, Identity, certDetails, exportIdentity, generateIdentity } from '../src/core/certs';
import { IrcClient, SaslMech } from '../src/core/irc/client';
import { Line, NetworkConfig, STATUS, UiEvent } from '../src/core/types';
import { waitFor } from './helpers';

/** Una conexión recibida por el servidor simulado. */
interface Conn {
  /** Huella del certificado que ha presentado el cliente («» si no ha presentado ninguno). */
  fp: string;
  nick: string;
  lines: string[];
  w: (line: string) => void;
  sock: net.Socket;
}

interface SimOptions {
  /** Con certificado de servidor, escucha con TLS y pide (sin exigirlo) el del cliente, como hace un servidor IRC. */
  tls?: Identity;
  /** Lo que anuncia en `sasl=` («PLAIN,EXTERNAL»); sin ello, no ofrece cuentas. */
  sasl?: string;
  /** Huellas con las que se puede iniciar sesión (SASL EXTERNAL). */
  external?: string[];
  /** Cuentas «cuenta:contraseña» (SASL PLAIN). */
  accounts?: string[];
  /** Qué responde a OPER: 'ok', el número del error ('491', '464') o 'silencio'. */
  oper?: (c: Conn, name: string, password: string) => 'ok' | '491' | '464' | 'silencio';
  /** Tras la bienvenida (p. ej. para dar el estado de operador sin que nadie lo pida). */
  welcome?: (c: Conn) => void;
}

interface Sim {
  port: number;
  conns: Conn[];
  close: () => Promise<void>;
}

/** Lo que UnrealIRCd envía al dar el estado de operador: el cambio de modo, los avisos que se van a recibir y el 381. */
function makeOper(c: Conn): void {
  c.w(`:${c.nick} MODE ${c.nick} :+o`);
  c.w(`:irc.sim 008 ${c.nick} +bBcdfkqsSoO :Server notice mask`);
  c.w(`:irc.sim 381 ${c.nick} :You are now an IRC Operator`);
}

/** Un servidor IRC mínimo que responde como UnrealIRCd a lo que aquí importa: certificado, SASL y OPER. */
async function simServer(o: SimOptions = {}): Promise<Sim> {
  const conns: Conn[] = [];
  const socks = new Set<net.Socket>();
  const onConn = (sock: net.Socket): void => {
    socks.add(sock);
    sock.on('close', () => socks.delete(sock));
    sock.on('error', () => undefined);
    sock.setEncoding('utf8');
    const peer = sock instanceof tls.TLSSocket ? sock.getPeerCertificate() : undefined;
    const c: Conn = { fp: (peer?.fingerprint256 ?? '').replace(/:/g, '').toLowerCase(), nick: '*', lines: [], w: (l) => void sock.write(l + '\r\n'), sock };
    conns.push(c);
    let buf = '';
    let mech = '';
    // Como UnrealIRCd: un inicio de sesión empezado y no conseguido se da por cancelado (906) al terminar de entrar,
    // aunque ya se haya dicho que no con un 904.
    let saslOpen = false;
    sock.on('data', (d: string) => {
      buf += d;
      let i: number;
      while ((i = buf.indexOf('\r\n')) !== -1) {
        const line = buf.slice(0, i);
        buf = buf.slice(i + 2);
        c.lines.push(line);
        const [cmd, ...rest] = line.split(' ');
        if (line === 'CAP LS 302') c.w(`:irc.sim CAP * LS :${o.sasl !== undefined ? `sasl${o.sasl ? '=' + o.sasl : ''} ` : ''}server-time`);
        else if (cmd === 'NICK') c.nick = rest[0] ?? '*';
        else if (line.startsWith('CAP REQ')) c.w(`:irc.sim CAP * ACK ${line.slice(8)}`);
        else if (line === 'AUTHENTICATE EXTERNAL' || line === 'AUTHENTICATE PLAIN') {
          mech = rest[0]!;
          saslOpen = true;
          c.w('AUTHENTICATE +');
        } else if (cmd === 'AUTHENTICATE') {
          const plain = Buffer.from(rest[0] === '+' ? '' : rest[0] ?? '', 'base64').toString().split('\0');
          const ok = mech === 'EXTERNAL' ? !!c.fp && (o.external ?? []).includes(c.fp) : (o.accounts ?? []).includes(`${plain[1]}:${plain[2]}`);
          if (ok) {
            c.w(`:irc.sim 900 ${c.nick} ${c.nick}!u@h cuenta :You are now logged in as cuenta`);
            c.w(`:irc.sim 903 ${c.nick} :SASL authentication successful`);
            saslOpen = false;
          } else c.w(`:irc.sim 904 ${c.nick} :SASL authentication failed`);
        } else if (line === 'CAP END') {
          c.w(`:irc.sim 001 ${c.nick} :Welcome to the Sim IRC Network ${c.nick}!u@h`);
          c.w(`:irc.sim 004 ${c.nick} irc.sim UnrealIRCd-6.1.10 diknopqrstwxzBDGHIRSTWZ beIacdfhiklmnopqrstvzCDGHKLMNOPQRSTVZ`);
          c.w(`:irc.sim 005 ${c.nick} NETWORK=Sim PREFIX=(qaohv)~&@%+ CHANTYPES=# :are supported by this server`);
          c.w(`:irc.sim 422 ${c.nick} :MOTD File is missing`);
          if (saslOpen) c.w(`:irc.sim 906 ${c.nick} :SASL authentication aborted`);
          c.w(`:${c.nick} MODE ${c.nick} :+iwxz`);
          o.welcome?.(c);
        } else if (cmd === 'OPER') {
          const name = rest[0] ?? '';
          const password = rest.slice(1).join(' ').replace(/^:/, '');
          const r = o.oper?.(c, name, password) ?? '491';
          if (r === 'ok') makeOper(c);
          else if (r === '464') c.w(`:irc.sim 464 ${c.nick} :Password Incorrect`);
          else if (r === '491') c.w(`:irc.sim 491 ${c.nick} :No O-lines for your host`);
        } else if (cmd === 'MODE' && rest[1] === '-o') c.w(`:${c.nick} MODE ${c.nick} :-o`);
        else if (cmd === 'PING') c.w(`:irc.sim PONG irc.sim ${rest.join(' ')}`);
      }
    });
  };
  const srv = o.tls
    ? tls.createServer({ key: o.tls.key, cert: o.tls.cert, requestCert: true, rejectUnauthorized: false }, onConn)
    : net.createServer(onConn);
  await new Promise<void>((r) => srv.listen(0, '127.0.0.1', r));
  return {
    port: (srv.address() as net.AddressInfo).port,
    conns,
    close: () => new Promise<void>((r) => {
      for (const s of socks) s.destroy();
      srv.close(() => r());
    }),
  };
}

const serverId = generateIdentity();
const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));
const cleanup: (() => unknown)[] = [];
afterEach(async () => {
  for (const fn of cleanup.splice(0).reverse()) await fn();
});
async function sim(o: SimOptions = {}): Promise<Sim> {
  const s = await simServer(o);
  cleanup.push(() => s.close());
  return s;
}

describe('certificado de cliente e inicio de sesión con él', () => {
  function client(port: number, extra: Partial<ConstructorParameters<typeof IrcClient>[0]> = {}): IrcClient {
    const c = new IrcClient({ host: '127.0.0.1', port, tls: true, rejectUnauthorized: false, nick: 'ana', ...extra });
    c.on('error', () => undefined);
    cleanup.push(() => c.disconnect());
    return c;
  }
  const saslOf = (c: IrcClient) => {
    const seen: { ok: boolean; text: string; mech: SaslMech; failed: SaslMech[] }[] = [];
    c.on('sasl', (ok: boolean, text: string, mech: SaslMech, failed: SaslMech[]) => seen.push({ ok, text, mech, failed: [...failed] }));
    return seen;
  };

  it('presenta el certificado en la conexión cifrada y el servidor ve su huella', async () => {
    const id = generateIdentity();
    const srv = await sim({ tls: serverId });
    const c = client(srv.port, { clientCert: id });
    c.connect();
    await waitFor(() => c.registered, 'entrar');
    expect(srv.conns[0]!.fp).toBe(certDetails(id.cert).fingerprint);
    // Sin certificado configurado no se presenta ninguno.
    const d = client(srv.port, { nick: 'eva' });
    d.connect();
    await waitFor(() => d.registered, 'entrar sin certificado');
    expect(srv.conns[1]!.fp).toBe('');
    // Tener certificado no significa iniciar sesión con él: eso solo se intenta si se pide.
    expect(srv.conns[0]!.lines.some((l) => l.startsWith('AUTHENTICATE'))).toBe(false);
  });

  it('inicia sesión con el certificado (SASL EXTERNAL) sin enviar ninguna contraseña', async () => {
    const id = generateIdentity();
    const srv = await sim({ tls: serverId, sasl: 'PLAIN,EXTERNAL', external: [certDetails(id.cert).fingerprint] });
    const c = client(srv.port, { clientCert: id, sasl: { external: true, account: 'ana', password: 'no-debe-salir' } });
    const seen = saslOf(c);
    let account = '';
    c.on('loggedin', (a: string) => (account = a));
    c.connect();
    await waitFor(() => c.registered, 'entrar');
    const auth = srv.conns[0]!.lines.filter((l) => l.startsWith('AUTHENTICATE'));
    expect(auth).toEqual(['AUTHENTICATE EXTERNAL', 'AUTHENTICATE +']);
    expect(seen).toEqual([{ ok: true, text: 'SASL authentication successful', mech: 'EXTERNAL', failed: [] }]);
    expect(account).toBe('cuenta');
  });

  it('si el servidor no conoce el certificado, pasa a la contraseña en la misma entrada', async () => {
    const id = generateIdentity();
    const srv = await sim({ tls: serverId, sasl: 'EXTERNAL,PLAIN', external: [], accounts: ['ana:s3creta'] });
    const c = client(srv.port, { clientCert: id, sasl: { external: true, account: 'ana', password: 's3creta' } });
    const seen = saslOf(c);
    c.connect();
    await waitFor(() => c.registered, 'entrar');
    const auth = srv.conns[0]!.lines.filter((l) => l.startsWith('AUTHENTICATE'));
    expect(auth.slice(0, 3)).toEqual(['AUTHENTICATE EXTERNAL', 'AUTHENTICATE +', 'AUTHENTICATE PLAIN']);
    expect(Buffer.from(auth[3]!.split(' ')[1]!, 'base64').toString()).toBe('ana\0ana\0s3creta');
    expect(seen).toEqual([{ ok: true, text: 'SASL authentication successful', mech: 'PLAIN', failed: ['EXTERNAL'] }]);
    // Solo se termina la negociación una vez, al final.
    expect(srv.conns[0]!.lines.filter((l) => l === 'CAP END')).toHaveLength(1);
  });

  it('sin contraseña de reserva, un certificado desconocido se avisa y se entra sin cuenta', async () => {
    const srv = await sim({ tls: serverId, sasl: 'PLAIN,EXTERNAL' });
    const c = client(srv.port, { clientCert: generateIdentity(), sasl: { external: true } });
    const seen = saslOf(c);
    c.connect();
    // El servidor lo repite al terminar de entrar (906): se cuenta una vez, con lo primero que dijo.
    await waitFor(() => c.userModes.includes('z'), 'terminar de entrar');
    expect(seen).toEqual([{ ok: false, text: 'SASL authentication failed', mech: 'EXTERNAL', failed: ['EXTERNAL'] }]);
  });

  it('una contraseña que el servidor no acepta se avisa una sola vez, aunque el servidor lo repita al entrar', async () => {
    const srv = await sim({ tls: serverId, sasl: 'PLAIN,EXTERNAL', accounts: ['ana:s3creta'] });
    const c = client(srv.port, { sasl: { account: 'ana', password: 'otra' } });
    const seen = saslOf(c);
    c.connect();
    await waitFor(() => c.userModes.includes('z'), 'terminar de entrar');
    expect(srv.conns[0]!.lines.filter((l) => l === 'CAP END')).toHaveLength(1);
    expect(seen).toEqual([{ ok: false, text: 'SASL authentication failed', mech: 'PLAIN', failed: ['PLAIN'] }]);
  });

  it('un 906 que no repite ningún «no» anterior se sigue contando', async () => {
    const srv = await sim({ tls: serverId, sasl: 'PLAIN,EXTERNAL', welcome: (k) => k.w(`:irc.sim 906 ${k.nick} :SASL authentication aborted`) });
    const c = client(srv.port);
    const seen = saslOf(c);
    c.connect();
    await waitFor(() => seen.length > 0, 'el aviso');
    expect(seen).toEqual([{ ok: false, text: 'SASL authentication aborted', mech: '', failed: [] }]);
  });

  it('no intenta lo que el servidor dice no admitir, ni presenta el certificado sin cifrado', async () => {
    // El servidor solo admite contraseñas: con solo certificado se avisa (texto vacío = no se ha llegado a intentar).
    const soloClave = await sim({ tls: serverId, sasl: 'PLAIN' });
    const c = client(soloClave.port, { clientCert: generateIdentity(), sasl: { external: true } });
    const seen = saslOf(c);
    c.connect();
    await waitFor(() => c.registered, 'entrar');
    expect(seen).toEqual([{ ok: false, text: '', mech: 'EXTERNAL', failed: [] }]);
    expect(soloClave.conns[0]!.lines.some((l) => l.startsWith('AUTHENTICATE'))).toBe(false);
    // …y con certificado y contraseña usa directamente la contraseña.
    const d = client(soloClave.port, { nick: 'eva', clientCert: generateIdentity(), sasl: { external: true, account: 'eva', password: 'x' } });
    d.connect();
    await waitFor(() => soloClave.conns[1]?.lines.includes('AUTHENTICATE PLAIN') ?? false, 'usar la contraseña');
    expect(soloClave.conns[1]!.lines).not.toContain('AUTHENTICATE EXTERNAL');

    // Sin TLS no hay certificado que valga: no se pide EXTERNAL aunque el servidor lo anuncie.
    const plano = await sim({ sasl: 'PLAIN,EXTERNAL' });
    const e = client(plano.port, { tls: false, clientCert: generateIdentity(), sasl: { external: true } });
    e.connect();
    await waitFor(() => e.registered, 'entrar sin TLS');
    expect(plano.conns[0]!.lines.some((l) => l.startsWith('AUTHENTICATE') || l.includes('sasl'))).toBe(false);
  });

  it('un certificado estropeado da un error de conexión, no un fallo del programa', async () => {
    const srv = await sim({ tls: serverId });
    const c = client(srv.port, { clientCert: { cert: '-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----\n', key: 'nada' } });
    const errors: string[] = [];
    let closed: { byUser: boolean } | null = null;
    c.on('error', (e: Error) => errors.push(e.message));
    c.on('close', (info: { byUser: boolean }) => (closed = info));
    expect(() => c.connect()).not.toThrow();
    await waitFor(() => closed !== null, 'cierre');
    expect(errors).toHaveLength(1);
    // No tiene sentido reintentar con el mismo certificado: se da por cerrada como si la cerrara el usuario.
    expect(closed!.byUser).toBe(true);
    expect(srv.conns).toHaveLength(0);
  });
});

describe('AppCore: certificados guardados y operador de red', () => {
  /** Un «almacén de claves» de mentira que deja ver si algo se guarda sin cifrar. */
  const codec = { encrypt: (p: string) => Buffer.from('k:' + p).toString('hex'), decrypt: (c: string) => Buffer.from(c, 'hex').toString().slice(2) };

  function app(dir = fs.mkdtempSync(path.join(os.tmpdir(), 'onda-oper-')), secrets: typeof codec | null = codec) {
    const core = new AppCore({ dataDir: dir, secrets: secrets ?? undefined });
    const lines: { sid: string; buffer: string; line: Line }[] = [];
    const events: UiEvent[] = [];
    core.on('ui', (ev: UiEvent) => {
      events.push(ev);
      if (ev.type === 'line') lines.push(ev);
    });
    cleanup.push(() => core.shutdown());
    const session = (sid: string) => (core as any).sessions.get(sid);
    const umodes = (sid: string): string => session(sid)?.client.userModes ?? '';
    const said = (sid: string, re: RegExp) => lines.some((l) => l.sid === sid && re.test(l.line.text));
    return { core, dir, lines, events, session, umodes, said };
  }
  const netFor = (srv: Sim, extra: Partial<NetworkConfig> = {}): NetworkConfig =>
    ({ name: 'Sim', host: '127.0.0.1', port: srv.port, tls: true, allowInvalidCert: true, nick: 'rogelio', autojoin: [], ...extra });
  const opers = (srv: Sim, n = 0) => srv.conns[n]!.lines.filter((l) => l.startsWith('OPER'));

  it('guarda los certificados con la clave cifrada, los conserva y la interfaz nunca ve la clave', () => {
    const a = app();
    const made = a.core.createCert('  RogerNet  ');
    expect(made).toMatchObject({ name: 'RogerNet', keyType: 'ECDSA P-256' });
    expect(made.fp).toMatch(/^[0-9a-f]{64}$/);
    expect(made.spki).toHaveLength(44);
    expect(a.events.at(-1)).toEqual({ type: 'certs', certs: [made] });
    expect(a.core.snapshot().certs).toEqual([made]);
    expect(JSON.stringify(a.core.snapshot())).not.toContain('PRIVATE KEY');

    const file = path.join(a.dir, 'certs.json');
    const raw = fs.readFileSync(file, 'utf8');
    expect(raw).toContain('BEGIN CERTIFICATE');
    expect(raw).not.toContain('PRIVATE KEY');
    expect(raw).toContain('"key": "enc:v1:');
    if (process.platform !== 'win32') expect(fs.statSync(file).mode & 0o077).toBe(0);
    expect(fs.existsSync(file + '.tmp')).toBe(false);

    // Otra sesión del programa los vuelve a tener; sin el almacén de claves del sistema, siguen ahí pero no se pueden usar…
    expect(app(a.dir).core.listCerts()).toEqual([made]);
    const locked = app(a.dir, null);
    expect(locked.core.listCerts()).toEqual([{ ...made, locked: true }]);
    expect(() => locked.core.exportCert(made.fp)).toThrow(CertError);
    // …ni se pierden al guardar otro: cuando el almacén vuelve, vuelven a servir.
    locked.core.createCert('otro');
    const back = app(a.dir);
    expect(back.core.listCerts().map((c) => [c.name, !!c.locked])).toEqual([['RogerNet', false], ['otro', false]]);
    expect(certDetails(exportIdentityOf(back.core, made.fp)).fingerprint).toBe(made.fp);
  });

  /** El certificado exportado de un núcleo (solo su parte pública). */
  function exportIdentityOf(core: AppCore, fp: string): string {
    return /-----BEGIN CERTIFICATE-----[\s\S]+?-----END CERTIFICATE-----/.exec(core.exportCert(fp))![0];
  }

  it('importa de archivos, exporta con contraseña y no duplica', () => {
    const a = app();
    const id = generateIdentity();
    const fp = certDetails(id.cert).fingerprint;
    const crt = path.join(a.dir, 'operador rogelio.crt');
    const key = path.join(a.dir, 'operador.key');
    fs.writeFileSync(crt, id.cert);
    fs.writeFileSync(key, id.key);
    const got = a.core.importCertFiles([key, crt]);
    expect(got).toMatchObject({ fp, name: 'operador' });
    expect(a.core.importCertFiles([crt, key])).toMatchObject({ fp, name: 'operador' });
    expect(a.core.listCerts()).toHaveLength(1);

    const err = (fn: () => unknown): string => {
      try {
        fn();
        return '';
      } catch (e) {
        return `${(e as CertError).code}: ${(e as Error).message}`;
      }
    };
    expect(err(() => a.core.importCertFiles([crt]))).toMatch(/^sin-clave/);
    expect(err(() => a.core.importCertFiles([path.join(a.dir, 'no-existe.pem')]))).toMatch(/^formato: No se puede leer «no-existe.pem»/);
    const p12 = path.join(a.dir, 'yo.p12');
    fs.writeFileSync(p12, Buffer.from([0x30, 0x82, 0x0a, 0x01, 0x02, 0x01, 0x03, 0xff, 0x00]));
    expect(err(() => a.core.importCertFiles([p12]))).toMatch(/^formato: .*openssl pkcs12 -in yo\.p12/);
    expect(err(() => a.core.importCertFiles([]))).toMatch(/^formato/);

    const sealed = path.join(a.dir, 'protegido.pem');
    fs.writeFileSync(sealed, a.core.exportCert(fp, 'clave del archivo'));
    const b = app();
    expect(err(() => b.core.importCertFiles([sealed]))).toMatch(/^protegida/);
    expect(err(() => b.core.importCertFiles([sealed], 'otra'))).toMatch(/^contrasena/);
    expect(b.core.importCertFiles([sealed], 'clave del archivo')).toMatchObject({ fp, name: 'protegido' });
    expect(exportIdentity(id)).toContain(exportIdentityOf(b.core, fp));
  });

  it('al borrar un certificado, las redes que lo usaban se quedan sin él', () => {
    const a = app();
    const mine = a.core.createCert('mío');
    const other = a.core.createCert('otro');
    a.core.saveNetwork({ name: 'Una', host: 'a.example', port: 6697, tls: true, nick: 'x', cert: mine.fp, saslExternal: true, operName: 'rogelio' });
    a.core.saveNetwork({ name: 'Dos', host: 'b.example', port: 6697, tls: true, nick: 'x', cert: other.fp });
    a.events.length = 0;
    a.core.removeCert(mine.fp);
    expect(a.core.listCerts()).toEqual([other]);
    // (la primera es la red que viene preconfigurada)
    expect(a.core.networks.slice(1).map((n) => [n.name, n.cert, n.saslExternal, n.operName])).toEqual([['Una', undefined, undefined, 'rogelio'], ['Dos', other.fp, undefined, undefined]]);
    expect(a.events.map((e) => e.type)).toEqual(['networks', 'certs']);
    // Y queda escrito: al reabrir, ni el certificado ni la referencia.
    const again = app(a.dir);
    expect(again.core.listCerts()).toEqual([other]);
    expect(again.core.networks.find((n) => n.name === 'Una')?.cert).toBeUndefined();
    // La contraseña de operador se guarda cifrada, como las demás.
    a.core.saveNetwork({ name: 'Tres', host: 'c.example', port: 6697, tls: true, nick: 'x', operName: 'rogelio', operPassword: 'muy-secreta' });
    expect(fs.readFileSync(path.join(a.dir, 'config.json'), 'utf8')).not.toContain('muy-secreta');
    expect(app(a.dir).core.networks.find((n) => n.name === 'Tres')?.operPassword).toBe('muy-secreta');
  });

  it('con solo el certificado: pide el estado de operador al entrar y el servidor lo da por la huella', async () => {
    const a = app();
    const cert = a.core.createCert('Sim');
    const srv = await sim({ tls: serverId, oper: (c, name, password) => (name === 'rogelio' && c.fp === cert.fp && !password ? 'ok' : '464') });
    const sid = a.core.connect(netFor(srv, { cert: cert.fp, operName: 'rogelio' }));
    await waitFor(() => a.umodes(sid).includes('o'), 'estado de operador');
    expect(srv.conns[0]!.fp).toBe(cert.fp);
    expect(opers(srv)).toEqual(['OPER rogelio']);
    expect(a.said(sid, /^Ya eres operador de esta red\.$/)).toBe(true);
    expect(a.said(sid, /You are now an IRC Operator/)).toBe(false);
    expect(a.said(sid, /Avisos del servidor que recibes como operador: \+bBcdfkqsSoO/)).toBe(true);
    expect(a.core.snapshot().sessions.find((s) => s.sid === sid)?.umodes).toContain('o');
  });

  it('con certificado y contraseña la envía, sin enseñarla en ninguna ventana', async () => {
    const a = app();
    const cert = a.core.createCert('Sim');
    const srv = await sim({ tls: serverId, oper: (c, name, password) => (c.fp === cert.fp && name === 'rogelio' && password === 'clave con espacios' ? 'ok' : '464') });
    const sid = a.core.connect(netFor(srv, { cert: cert.fp, operName: 'rogelio', operPassword: 'clave con espacios' }));
    await waitFor(() => a.umodes(sid).includes('o'), 'estado de operador');
    expect(opers(srv)).toEqual(['OPER rogelio :clave con espacios']);
    expect(a.lines.some((l) => l.line.text.includes('clave con espacios'))).toBe(false);
  });

  it('si el servidor lo da él solo al ver el certificado, no se pide', async () => {
    const a = app();
    const cert = a.core.createCert('Sim');
    // UnrealIRCd con «auto-login» (o Ergo con «auto»): el estado llega con la bienvenida.
    const srv = await sim({ tls: serverId, welcome: (c) => c.fp === cert.fp && makeOper(c) });
    const sid = a.core.connect(netFor(srv, { cert: cert.fp, operName: 'rogelio' }));
    await waitFor(() => a.umodes(sid).includes('o'), 'estado de operador');
    await sleep(OPER_DELAY + 300);
    expect(opers(srv)).toEqual([]);
    expect(a.said(sid, /^Ya eres operador de esta red\.$/)).toBe(true);
  });

  it('un rechazo se explica y no se repite en cada reconexión, hasta que se pide a mano', async () => {
    const a = app();
    const cert = a.core.createCert('Sim');
    let accept = false;
    const srv = await sim({ tls: serverId, oper: () => (accept ? 'ok' : '464') });
    const sid = a.core.connect(netFor(srv, { cert: cert.fp, operName: 'rogelio' }));
    await waitFor(() => a.said(sid, /no te ha dado el estado de operador/), 'rechazo');
    const told = a.lines.find((l) => l.sid === sid && /no te ha dado/.test(l.line.text))!;
    expect(told.line.kind).toBe('error');
    expect(told.line.text).toBe('El servidor no te ha dado el estado de operador (Password Incorrect). Comprueba con quien administra la red tu nombre de operador y que la huella de tu certificado es la que tiene dada de alta. No se volverá a pedir al conectar hasta que cambies esos datos o escribas /oper.');
    expect(a.umodes(sid)).not.toContain('o');

    (a.core as any).reconnect(a.session(sid));
    await waitFor(() => srv.conns.length === 2 && a.session(sid).client.registered, 'reconectar');
    await sleep(OPER_DELAY + 300);
    expect(opers(srv, 1)).toEqual([]);

    // A mano sí: /oper a secas usa los datos guardados. Si ahora el servidor lo acepta, queda olvidado el rechazo.
    accept = true;
    a.core.input(sid, STATUS, '/oper');
    await waitFor(() => a.umodes(sid).includes('o'), 'estado de operador a mano');
    expect(opers(srv, 1)).toEqual(['OPER rogelio']);
    expect(a.session(sid).operRejected).toBeUndefined();
    expect(a.core.input(sid, STATUS, '/oper')).toBeFalsy();
    expect(a.said(sid, /Ya eres operador de esta red\.$/)).toBe(true);
  });

  it('si el servidor hace esperar para volver a pedirlo (Ergo), no lo toma por un rechazo de los datos', async () => {
    const a = app();
    const cert = a.core.createCert('Sim');
    let wait = false;
    const srv = await sim({
      tls: serverId,
      oper: (c) => {
        if (!wait) return 'ok';
        c.w(`:irc.sim 491 ${c.nick} :You must wait 6.995s before issuing OPER again`);
        return 'silencio';
      },
    });
    const sid = a.core.connect(netFor(srv, { cert: cert.fp, operName: 'rogelio' }));
    await waitFor(() => a.umodes(sid).includes('o'), 'estado de operador al entrar');

    // Lo deja y lo vuelve a pedir enseguida: el servidor dice que espere.
    a.core.input(sid, STATUS, '/raw MODE rogelio -o');
    await waitFor(() => !a.umodes(sid).includes('o'), 'dejar el estado de operador');
    wait = true;
    a.core.input(sid, STATUS, '/oper');
    await waitFor(() => a.said(sid, /no te ha dado el estado de operador/), 'la espera');
    expect(a.lines.find((l) => /no te ha dado/.test(l.line.text))!.line.text)
      .toBe('El servidor no te ha dado el estado de operador (You must wait 6.995s before issuing OPER again). Con estos mismos datos te lo ha dado hace un momento: espera un poco y vuelve a pedirlo.');
    expect(a.session(sid).operRejected).toBeUndefined();

    // Pasado el rato, lo mismo vale; y al reconectar se vuelve a pedir solo.
    wait = false;
    a.core.input(sid, STATUS, '/oper');
    await waitFor(() => a.umodes(sid).includes('o'), 'operador otra vez');
    (a.core as any).reconnect(a.session(sid));
    await waitFor(() => srv.conns.length === 2 && opers(srv, 1).length === 1, 'el OPER de la reconexión');
    await waitFor(() => a.umodes(sid).includes('o'), 'operador tras reconectar');
    expect(opers(srv, 0)).toEqual(['OPER rogelio', 'OPER rogelio', 'OPER rogelio']);

    // En la conexión nueva, un «no» sin haberlo dado antes en ella sí cuenta como rechazo de los datos.
    a.core.input(sid, STATUS, '/raw MODE rogelio -o');
    await waitFor(() => !a.umodes(sid).includes('o'), 'dejarlo de nuevo');
    (a.core as any).reconnect(a.session(sid));
    wait = true;
    await waitFor(() => srv.conns.length === 3 && opers(srv, 2).length === 1, 'el OPER de la tercera conexión');
    await waitFor(() => a.session(sid).operRejected !== undefined, 'apuntado como rechazo');
    expect(a.lines.filter((l) => /no te ha dado/.test(l.line.text)).pop()!.line.text).toContain('Comprueba con quien administra la red');
  });

  it('un rechazo que el servidor solo dice con un aviso (UnrealIRCd) también se cuenta, con sus palabras, y no se repite', async () => {
    // UnrealIRCd no manda número de error si la clase de operador está mal puesta en el servidor o si exige otra
    // conexión: solo un aviso. En RogerNet, además, en español: no se puede adivinar por el texto.
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'onda-oper-'));
    const core = new AppCore({ dataDir: dir, secrets: codec, operSilence: 500 });
    cleanup.push(() => core.shutdown());
    const lines: { sid: string; buffer: string; line: Line }[] = [];
    core.on('ui', (ev: UiEvent) => {
      if (ev.type === 'line') lines.push(ev);
    });
    const session = (sid: string) => (core as any).sessions.get(sid);
    const cert = core.createCert('Sim');
    let mode: 'aviso' | 'nada' | 'tarde' = 'aviso';
    const srv = await sim({
      tls: serverId,
      oper: (c) => {
        if (mode === 'aviso') c.w(`:irc.sim NOTICE ${c.nick} :*** ERROR: Hay una clase de operador (oper::operclass) que no existe en tu bloque oper.`);
        if (mode === 'tarde') setTimeout(() => makeOper(c), 900);
        return 'silencio';
      },
    });
    const sid = core.connect(netFor(srv, { cert: cert.fp, operName: 'rogelio' }));
    const denied = () => lines.filter((l) => l.sid === sid && /estado de operador|petición de operador/.test(l.line.text)).map((l) => l.line.text);
    await waitFor(() => denied().length === 1, 'el aviso del servidor, contado');
    expect(denied()[0]).toBe('El servidor no te ha dado el estado de operador. Ha dicho: «ERROR: Hay una clase de operador (oper::operclass) que no existe en tu bloque oper». No se volverá a pedir al conectar hasta que cambies esos datos o escribas /oper.');
    expect(lines.find((l) => l.line.text === denied()[0])!.line.kind).toBe('error');
    expect(session(sid).operRejected).toBeTruthy();

    // Al reconectar no se le insiste al servidor.
    (core as any).reconnect(session(sid));
    await waitFor(() => srv.conns.length === 2 && session(sid).client.registered, 'reconectar');
    await sleep(OPER_DELAY + 400);
    expect(opers(srv, 1)).toEqual([]);

    // Si el servidor no dice nada de nada, se cuenta eso, y no se da por rechazado (puede ser solo un retraso).
    mode = 'nada';
    core.input(sid, STATUS, '/oper');
    await waitFor(() => denied().length === 2, 'sin respuesta');
    expect(denied()[1]).toBe('El servidor no ha contestado a tu petición de operador.');

    // Y si la respuesta llega tarde, vale igual: ya es operador y se vuelve a pedir solo en adelante.
    mode = 'tarde';
    core.input(sid, STATUS, '/oper');
    await waitFor(() => session(sid).client.userModes.includes('o'), 'el estado de operador, con retraso', 6000);
    await waitFor(() => lines.some((l) => l.sid === sid && l.line.text === 'Ya eres operador de esta red.'), 'la buena noticia');
    expect(session(sid).operRejected).toBeUndefined();
  });

  it('un nombre de operador desconocido (491) también se explica; sin certificado, habla de la contraseña', async () => {
    const a = app();
    const srv = await sim({ tls: serverId, oper: () => '491' });
    const sid = a.core.connect(netFor(srv, { operName: 'nadie', operPassword: 'x' }));
    await waitFor(() => a.said(sid, /no te ha dado el estado de operador/), 'rechazo');
    expect(a.lines.find((l) => /no te ha dado/.test(l.line.text))!.line.text)
      .toBe('El servidor no te ha dado el estado de operador (No O-lines for your host). Comprueba el nombre y la contraseña de operador. No se volverá a pedir al conectar hasta que cambies esos datos o escribas /oper.');
    expect(srv.conns[0]!.fp).toBe('');
  });

  it('con «pedirlo al conectar» desmarcado solo se pide con /oper, que también admite otros datos', async () => {
    const a = app();
    const seen: string[] = [];
    const srv = await sim({ tls: serverId, oper: (_c, name, password) => (seen.push(`${name}/${password}`), name === 'rogelio' ? 'ok' : '491') });
    const sid = a.core.connect(netFor(srv, { operName: 'rogelio', operPassword: 'guardada', operAuto: false }));
    await waitFor(() => a.session(sid).client.registered, 'entrar');
    await sleep(OPER_DELAY + 300);
    expect(seen).toEqual([]);
    // Con argumentos se envía exactamente lo escrito (aquí, otro nombre y sin contraseña)…
    a.core.input(sid, STATUS, '/oper otra');
    await waitFor(() => a.said(sid, /no te ha dado el estado de operador/), 'rechazo de otro nombre');
    expect(a.session(sid).operRejected).toBeUndefined(); // los datos guardados no se han probado
    expect(a.lines.find((l) => /no te ha dado/.test(l.line.text))!.line.text).not.toContain('No se volverá a pedir');
    // …y a secas, los guardados en la red.
    a.core.input(sid, STATUS, '/oper');
    await waitFor(() => a.umodes(sid).includes('o'), 'estado de operador');
    expect(seen).toEqual(['otra/', 'rogelio/guardada']);
    // Dejarlo también se refleja.
    a.core.input(sid, STATUS, '/raw MODE rogelio -o');
    await waitFor(() => !a.umodes(sid).includes('o'), 'dejar el estado de operador');
  });

  it('sin datos de operador, /oper dice cómo se usa y no envía nada; un 464 ajeno a OPER no se confunde', async () => {
    const a = app();
    const srv = await sim({ tls: serverId });
    const sid = a.core.connect(netFor(srv));
    await waitFor(() => a.session(sid).client.registered, 'entrar');
    a.core.input(sid, STATUS, '/oper');
    await sleep(200);
    expect(opers(srv)).toEqual([]);
    expect(a.said(sid, /^Uso: \/oper nombre \[contraseña\]/)).toBe(true);
    srv.conns[0]!.w(':irc.sim 464 rogelio :Password Incorrect');
    await waitFor(() => a.said(sid, /Password Incorrect/), '464 suelto');
    expect(a.said(sid, /estado de operador/)).toBe(false);
  });

  it('avisa cuando el certificado de la red no se va a presentar', async () => {
    const a = app();
    const cert = a.core.createCert('Sim');
    const plano = await sim();
    const sid = a.core.connect(netFor(plano, { tls: false, cert: cert.fp }));
    await waitFor(() => a.session(sid).client.registered, 'entrar sin TLS');
    expect(a.said(sid, /solo se presenta en conexiones seguras/)).toBe(true);
    const srv = await sim({ tls: serverId });
    const sid2 = a.core.connect(netFor(srv, { cert: 'f'.repeat(64) }));
    await waitFor(() => a.session(sid2).client.registered, 'entrar sin el certificado');
    expect(a.said(sid2, /El certificado de esta red no se puede usar/)).toBe(true);
    expect(srv.conns[0]!.fp).toBe('');
  });

  it('cuenta en claro cómo ha ido el inicio de sesión con certificado', async () => {
    const a = app();
    const cert = a.core.createCert('Sim');
    const ok = await sim({ tls: serverId, sasl: 'PLAIN,EXTERNAL', external: [cert.fp] });
    const s1 = a.core.connect(netFor(ok, { cert: cert.fp, saslExternal: true }));
    await waitFor(() => a.said(s1, /^Autenticación con tu certificado correcta$/), 'sesión con certificado');
    expect(a.said(s1, /^Sesión iniciada como cuenta$/)).toBe(true);

    const fallback = await sim({ tls: serverId, sasl: 'PLAIN,EXTERNAL', accounts: ['rogelio:clave'] });
    const s2 = a.core.connect(netFor(fallback, { cert: cert.fp, saslExternal: true, saslAccount: 'rogelio', saslPassword: 'clave' }));
    await waitFor(() => a.said(s2, /^Autenticación SASL correcta$/), 'sesión con contraseña');
    expect(a.said(s2, new RegExp(`^Esta red aún no conoce tu certificado: se ha iniciado sesión con la contraseña\\. Para darlo de alta, .*: /msg NickServ CERT ADD ${cert.fp}$`))).toBe(true);

    const unknown = await sim({ tls: serverId, sasl: 'PLAIN,EXTERNAL' });
    const s3 = a.core.connect(netFor(unknown, { cert: cert.fp, saslExternal: true }));
    await waitFor(() => a.said(s3, /no ha reconocido tu certificado para iniciar sesión/), 'certificado desconocido');
    expect(a.lines.find((l) => l.sid === s3 && /no ha reconocido/.test(l.line.text))!.line.kind).toBe('error');
    // UnrealIRCd lo repite al terminar de entrar («906 … cancelada»): en la ventana se cuenta una sola vez.
    await waitFor(() => a.umodes(s3).includes('z'), 'terminar de entrar');
    expect(a.lines.filter((l) => l.sid === s3 && l.line.kind === 'error' && !/MOTD/.test(l.line.text)).map((l) => l.line.text))
      .toEqual([`El servidor no ha reconocido tu certificado para iniciar sesión: SASL authentication failed. Para darlo de alta, inicia sesión con tu contraseña y escribe: /msg NickServ CERT ADD ${cert.fp}`]);
    // Lo mismo con una contraseña que el servidor no acepta.
    const wrong = await sim({ tls: serverId, sasl: 'PLAIN,EXTERNAL', accounts: ['rogelio:clave'] });
    const s7 = a.core.connect(netFor(wrong, { saslAccount: 'rogelio', saslPassword: 'otra' }));
    await waitFor(() => a.umodes(s7).includes('z'), 'entrar con la contraseña equivocada');
    expect(a.lines.filter((l) => l.sid === s7 && l.line.kind === 'error' && !/MOTD/.test(l.line.text)).map((l) => l.line.text))
      .toEqual(['Falló la autenticación SASL: SASL authentication failed']);

    const none = await sim({ tls: serverId, sasl: 'PLAIN' });
    const s4 = a.core.connect(netFor(none, { cert: cert.fp, saslExternal: true }));
    await waitFor(() => a.said(s4, /^Este servidor no admite iniciar sesión con certificado\.$/), 'servidor sin EXTERNAL');
    // Una red sin cuentas (RogerNet, con UnrealIRCd y sin servicios): ahí el certificado es para otra cosa, y que
    // no haya sesión que iniciar no es ningún error.
    const bare = await sim({ tls: serverId });
    const s6 = a.core.connect(netFor(bare, { cert: cert.fp, saslExternal: true }));
    await waitFor(() => a.said(s6, /^Esta red no ofrece iniciar sesión al conectar: tu certificado se presenta igualmente, pero no hay cuenta en la que entrar con él\.$/), 'red sin cuentas');
    expect(a.lines.filter((l) => l.sid === s6 && l.line.kind === 'error' && !/MOTD/.test(l.line.text)).map((l) => l.line.text)).toEqual([]);
    expect(bare.conns[0]!.fp).toBe(cert.fp);
    expect(bare.conns[0]!.lines.some((l) => l.startsWith('AUTHENTICATE'))).toBe(false);
    // Sin marcar «iniciar sesión con el certificado» no se intenta, aunque el certificado se presente.
    const quiet = await sim({ tls: serverId, sasl: 'PLAIN,EXTERNAL', external: [cert.fp] });
    const s5 = a.core.connect(netFor(quiet, { cert: cert.fp }));
    await waitFor(() => a.session(s5).client.registered, 'entrar');
    expect(quiet.conns[0]!.fp).toBe(cert.fp);
    expect(quiet.conns[0]!.lines.some((l) => l.startsWith('AUTHENTICATE'))).toBe(false);
  });
});
