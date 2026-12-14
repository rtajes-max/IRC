import { EventEmitter } from 'node:events';
import * as net from 'node:net';
import * as tls from 'node:tls';
import { IrcMessage, formatMessage, ircLower, parseMessage } from './message';

export interface IrcOptions {
  host: string;
  port: number;
  tls?: boolean;
  /** false permite certificados autofirmados (por defecto se verifican). */
  rejectUnauthorized?: boolean;
  nick: string;
  username?: string;
  realname?: string;
  password?: string;
  /** Certificado de cliente (PEM) que se presenta en la conexión cifrada: el servidor reconoce a quien conecta por su huella. */
  clientCert?: { cert: string; key: string };
  /**
   * Inicio de sesión en la cuenta: con el certificado (EXTERNAL), con contraseña (PLAIN) o, si están las dos
   * cosas, primero el certificado y, si el servidor no lo reconoce, la contraseña.
   */
  sasl?: { account?: string; password?: string; external?: boolean };
  autojoin?: string[];
  version?: string;
}

export interface ChannelUser {
  nick: string;
  prefix: string;
}

export interface Channel {
  name: string;
  topic: string;
  users: Map<string, ChannelUser>;
  joined: boolean;
  /** Modos del canal con parámetro (k, l…) o sin él (valor vacío). No incluye listas (b, e, I…) ni prefijos. */
  modes: Map<string, string>;
}

export interface MessageEvent {
  from: string;
  /** Nombre del búfer donde debe mostrarse (canal o nick del interlocutor). */
  target: string;
  text: string;
  kind: 'privmsg' | 'notice' | 'action';
  self: boolean;
  time: Date;
  history: boolean;
  /** Si llegó dentro de un lote de historial, el chat (canal o interlocutor) al que pertenece ese historial. */
  historyOf?: string;
  /** Y el número de ese lote (véase `Batch.id`). */
  historyBatch?: number;
  hostmask: string;
  tags: Record<string, string>;
}

/**
 * Algo que pasó antes en un chat (alguien entró, cambió el tema…) y que el servidor cuenta dentro del
 * historial cuando se le pide `draft/event-playback`. Es solo un relato: el estado actual no cambia.
 */
export type PastEvent = {
  /** Chat cuyo historial se está recibiendo. */
  target: string;
  /** Número del lote de historial en el que llegó (véase `Batch.id`). */
  batch: number;
  /** Quién lo hizo. */
  nick: string;
  hostmask: string;
  time: Date;
  msgid: string;
  /** ¿Fuiste tú, con tu apodo de ahora? En una expulsión, si te expulsaron a ti; en un cambio de apodo, si es uno de los tuyos. */
  self: boolean;
} & (
  | { type: 'join' }
  | { type: 'part' | 'quit'; reason: string }
  | { type: 'kick'; victim: string; reason: string }
  | { type: 'nick'; newNick: string }
  | { type: 'topic'; topic: string }
  | { type: 'mode'; modes: string; args: string[] }
);

/** Formas de iniciar sesión en la cuenta: con el certificado de cliente o con contraseña. */
export type SaslMech = 'EXTERNAL' | 'PLAIN';

/** Un lote de líneas que el servidor manda juntas; el de historial dice además de qué chat es. */
interface Batch {
  type: string;
  target: string;
  /** Número propio de cada lote recibido: el servidor repite sus referencias de una conexión a otra. */
  id: number;
}

let batchCount = 0;

const WANTED_CAPS = [
  'server-time', 'message-tags', 'multi-prefix', 'away-notify', 'account-notify', 'extended-join',
  'chghost', 'batch', 'echo-message', 'cap-notify', 'userhost-in-names', 'account-tag', 'setname',
  'invite-notify', 'draft/chathistory', 'chathistory',
  // Con ella, el historial trae los sucesos antiguos tal cual (JOIN, PART, QUIT…); sin ella, Ergo los cuenta
  // con mensajes en inglés de «HistServ».
  'draft/event-playback',
];

/** Cliente IRC con negociación de capacidades IRCv3, SASL PLAIN y seguimiento de estado. */
const UTF8 = new TextDecoder('utf-8', { fatal: true });
/** Caracteres de Windows-1252 en el rango 0x80–0x9F (el resto coincide con Latin-1). */
const CP1252 = '€\u0081‚ƒ„…†‡ˆ‰Š‹Œ\u008DŽ\u008F\u0090‘’“”•–—˜™š›œ\u009DžŸ';

/**
 * Descodifica una línea IRC. Casi todo llega en UTF-8, pero hay clientes antiguos que envían
 * Windows-1252/Latin-1 y una misma línea puede mezclar ambos (por ejemplo, un tema escrito con
 * un cliente viejo dentro de una respuesta del servidor). Se descodifica en UTF-8 cada secuencia
 * válida y como Windows-1252 cada byte suelto que no lo sea, en lugar de convertir la línea entera.
 */
export function decodeLine(buf: Buffer): string {
  try {
    return UTF8.decode(buf);
  } catch {
    /* mezcla de codificaciones: se resuelve byte a byte */
  }
  let out = '';
  let i = 0;
  while (i < buf.length) {
    const b = buf[i];
    const len = b >= 0xf0 && b <= 0xf4 ? 4 : b >= 0xe0 ? 3 : b >= 0xc2 && b <= 0xdf ? 2 : 1;
    if (b < 0x80) {
      out += String.fromCharCode(b);
      i++;
      continue;
    }
    if (len > 1 && i + len <= buf.length) {
      try {
        out += UTF8.decode(buf.subarray(i, i + len));
        i += len;
        continue;
      } catch {
        /* no es una secuencia UTF-8 válida */
      }
    }
    out += b >= 0x80 && b <= 0x9f ? CP1252[b - 0x80] : String.fromCharCode(b);
    i++;
  }
  return out;
}

export class IrcClient extends EventEmitter {
  nick: string;
  registered = false;
  connected = false;
  caps = new Set<string>();
  availableCaps = new Map<string, string>();
  isupport: Record<string, string> = {};
  /** Programa del servidor según el 004 (p. ej. «ergo-2.14.0» o «solanum-1.0»). */
  serverVersion = '';
  channels = new Map<string, Channel>();
  serverName = '';
  /** Modos de usuario propios (p. ej. «iow»): la «o» indica operador de red. */
  userModes = '';

  private socket: net.Socket | null = null;
  private inbuf: Buffer = Buffer.alloc(0);
  private capPending = 0;
  private capLsBuffer: string[] = [];
  /** Inicio de sesión: la forma que se está probando, las que quedan por probar y las que ya han fallado. */
  private saslMech: SaslMech | '' = '';
  private saslPending: SaslMech[] = [];
  private saslFailed: SaslMech[] = [];
  /** El servidor ya ha dicho que no a un intento de iniciar sesión, y puede repetirlo al terminar de entrar. */
  private saslRefused = false;
  private batches = new Map<string, Batch>();
  private prefixModes = 'ov';
  private prefixChars = '@+';
  private queue: string[] = [];
  private tokens = 4;
  private drainTimer: NodeJS.Timeout | null = null;
  private nickAttempts = 0;
  private closedByUser = false;
  private lastData = 0;
  private keepalive: NodeJS.Timeout | null = null;
  /** Segundos sin recibir nada tras los que la conexión se da por caída (se puede ajustar en pruebas). */
  deadAfter = 240;
  /** Último retardo medido con el servidor, en segundos (-1 si aún no se ha medido). */
  lag = -1;
  private lagTimer: NodeJS.Timeout | null = null;
  private ctcpReplies: number[] = [];

  constructor(public opts: IrcOptions) {
    super();
    this.nick = opts.nick;
  }

  get network(): string {
    return this.isupport.NETWORK || this.opts.host;
  }

  get chanTypes(): string {
    return this.isupport.CHANTYPES || '#&';
  }

  /** Dirección local de la conexión (se usa para anunciar DCC). */
  get localAddress(): string {
    return (this.socket?.localAddress ?? '127.0.0.1').replace(/^::ffff:/, '');
  }

  isChannel(name: string): boolean {
    return !!name && this.chanTypes.includes(name[0]);
  }

  isMe(nick: string): boolean {
    return ircLower(nick) === ircLower(this.nick);
  }

  channel(name: string): Channel | undefined {
    return this.channels.get(ircLower(name));
  }

  connect(): void {
    const { host, port } = this.opts;
    this.closedByUser = false;
    const onConnect = () => {
      this.connected = true;
      this.emit('connected');
      this.sendNow('CAP LS 302');
      if (this.opts.password) this.sendNow(formatMessage('PASS', [this.opts.password]));
      this.sendNow(formatMessage('NICK', [this.nick]));
      const user = this.opts.username || this.opts.nick;
      this.sendNow(formatMessage('USER', [user, '0', '*', this.opts.realname || user]));
    };
    let sock: net.Socket;
    try {
      sock = this.opts.tls
        ? tls.connect(
            {
              host, port, servername: net.isIP(host) ? undefined : host, rejectUnauthorized: this.opts.rejectUnauthorized !== false,
              // Con certificado de cliente, el servidor lo pide durante el saludo cifrado y calcula su huella.
              ...(this.opts.clientCert ? { cert: this.opts.clientCert.cert, key: this.opts.clientCert.key } : {}),
            },
            onConnect,
          )
        : net.connect({ host, port }, onConnect);
    } catch (err) {
      // Un certificado de cliente que no se puede usar: reintentar no lo arregla, así que se da por cerrada a propósito.
      this.closedByUser = true;
      queueMicrotask(() => {
        this.emit('error', err);
        this.emit('close', { wasConnected: false, byUser: true });
      });
      return;
    }
    this.socket = sock;
    sock.on('data', (d: Buffer) => this.onData(d));
    // Vigilancia: si el servidor calla, se le pregunta; si sigue callado, la conexión se da por caída.
    this.lastData = Date.now();
    this.keepalive = setInterval(() => {
      const idle = (Date.now() - this.lastData) / 1000;
      if (idle > this.deadAfter) sock.destroy(new Error('el servidor ha dejado de responder'));
      else if (this.registered && idle > this.deadAfter / 3) this.sendNow(`PING :onda${Date.now()}`);
    }, Math.max(250, (this.deadAfter * 1000) / 8));
    this.keepalive.unref();
    sock.on('error', (err: Error) => this.emit('error', err));
    sock.on('close', () => {
      const was = this.connected;
      this.connected = false;
      this.registered = false;
      this.userModes = '';
      this.caps.clear();
      this.saslMech = '';
      this.saslPending = [];
      this.saslRefused = false;
      this.channels.clear();
      this.queue = [];
      if (this.drainTimer) clearInterval(this.drainTimer);
      this.drainTimer = null;
      if (this.keepalive) clearInterval(this.keepalive);
      this.keepalive = null;
      if (this.lagTimer) clearInterval(this.lagTimer);
      this.lagTimer = null;
      this.lag = -1;
      this.socket = null;
      this.emit('close', { wasConnected: was, byUser: this.closedByUser });
    });
  }

  disconnect(reason = ''): void {
    this.closedByUser = true;
    if (this.socket && this.connected) {
      this.sendNow(formatMessage('QUIT', [reason]));
      const s = this.socket;
      setTimeout(() => s.destroy(), 500).unref();
    } else this.socket?.destroy();
  }

  // ---------------------------------------------------------------- envío

  /** Envía una línea en bruto (con control de inundación). Nunca permite inyectar saltos de línea. */
  send(line: string): void {
    const clean = line.split(/[\r\n]/)[0];
    if (!clean) return;
    if (this.tokens > 0 && this.queue.length === 0) {
      this.tokens--;
      this.sendNow(clean);
    } else this.queue.push(clean);
    if (!this.drainTimer) {
      this.drainTimer = setInterval(() => {
        if (this.queue.length) this.sendNow(this.queue.shift()!);
        else if (this.tokens < 4) this.tokens++;
        else {
          clearInterval(this.drainTimer!);
          this.drainTimer = null;
        }
      }, 600);
      this.drainTimer.unref();
    }
  }

  private sendNow(line: string): void {
    const clean = line.split(/[\r\n]/)[0];
    if (!this.socket || this.socket.destroyed) return;
    this.socket.write(clean + '\r\n');
    this.emit('raw', 'out', clean);
  }

  private splitText(target: string, text: string): string[] {
    const max = Math.max(100, 400 - Buffer.byteLength(target));
    const out: string[] = [];
    for (const line of text.split(/\r?\n/)) {
      if (!line) continue;
      let cur = '';
      let bytes = 0;
      for (const word of line.split(/( +)/)) {
        const wb = Buffer.byteLength(word);
        if (bytes + wb > max && cur.trim()) {
          out.push(cur);
          cur = '';
          bytes = 0;
        }
        if (wb > max) {
          for (const ch of word) {
            const cb = Buffer.byteLength(ch);
            if (bytes + cb > max) {
              out.push(cur);
              cur = '';
              bytes = 0;
            }
            cur += ch;
            bytes += cb;
          }
        } else {
          cur += word;
          bytes += wb;
        }
      }
      if (cur.trim()) out.push(cur);
    }
    return out;
  }

  private sendText(command: 'PRIVMSG' | 'NOTICE', target: string, text: string, kind: MessageEvent['kind']): void {
    for (const part of this.splitText(target, text)) {
      const body = kind === 'action' ? `\x01ACTION ${part}\x01` : part;
      this.send(`${command} ${target} :${body}`);
      if (!this.caps.has('echo-message')) {
        this.emit('message', {
          from: this.nick, target, text: part, kind, self: true, time: new Date(), history: false, hostmask: '', tags: {},
        } satisfies MessageEvent);
      }
    }
  }

  say(target: string, text: string): void {
    this.sendText('PRIVMSG', target, text, 'privmsg');
  }
  notice(target: string, text: string): void {
    this.sendText('NOTICE', target, text, 'notice');
  }
  action(target: string, text: string): void {
    this.sendText('PRIVMSG', target, text, 'action');
  }
  ctcp(target: string, command: string, args = ''): void {
    this.send(`PRIVMSG ${target} :\x01${command.toUpperCase()}${args ? ' ' + args : ''}\x01`);
  }
  ctcpReply(target: string, command: string, args = ''): void {
    this.send(`NOTICE ${target} :\x01${command.toUpperCase()}${args ? ' ' + args : ''}\x01`);
  }
  join(channel: string, key = ''): void {
    this.send(`JOIN ${channel}${key ? ' ' + key : ''}`);
  }
  part(channel: string, reason = ''): void {
    this.send(reason ? `PART ${channel} :${reason}` : `PART ${channel}`);
  }
  setNick(nick: string): void {
    this.send(`NICK ${nick}`);
  }
  /** Indicador de escritura IRCv3 (+typing). No hace nada si el servidor no admite etiquetas. */
  typing(target: string, state: 'active' | 'paused' | 'done'): void {
    if (this.caps.has('message-tags')) this.send(`@+typing=${state} TAGMSG ${target}`);
  }
  /** Reacción IRCv3 (+draft/react) a un mensaje identificado por msgid. */
  react(target: string, msgid: string, emoji: string): void {
    if (this.caps.has('message-tags')) this.send(`@+draft/react=${emoji};+draft/reply=${msgid} TAGMSG ${target}`);
  }
  /** Solicita historial reciente si el servidor ofrece chathistory. */
  requestHistory(target: string, limit = 50): void {
    if (this.caps.has('draft/chathistory') || this.caps.has('chathistory')) this.send(`CHATHISTORY LATEST ${target} * ${limit}`);
  }

  // ------------------------------------------------------------- recepción

  private onData(d: Buffer): void {
    this.lastData = Date.now();
    this.inbuf = this.inbuf.length ? Buffer.concat([this.inbuf, d]) : d;
    let idx: number;
    while ((idx = this.inbuf.indexOf(0x0a)) !== -1) {
      const lineBuf = this.inbuf.subarray(0, idx);
      this.inbuf = this.inbuf.subarray(idx + 1);
      let line = decodeLine(lineBuf);
      line = line.replace(/\r$/, '');
      if (!line) continue;
      this.emit('raw', 'in', line);
      const msg = parseMessage(line);
      if (msg) {
        try {
          this.handle(msg);
        } catch (err) {
          this.emit('error', err);
        }
      }
    }
    if (this.inbuf.length > 65536) this.inbuf = Buffer.alloc(0);
  }

  private msgTime(msg: IrcMessage): Date {
    if (msg.tags.time) {
      const d = new Date(msg.tags.time);
      if (!isNaN(d.getTime())) return d;
    }
    return new Date();
  }

  private splitPrefix(entry: string): ChannelUser {
    let i = 0;
    while (i < entry.length && this.prefixChars.includes(entry[i])) i++;
    let nick = entry.slice(i);
    const bang = nick.indexOf('!');
    if (bang !== -1) nick = nick.slice(0, bang);
    return { nick, prefix: entry.slice(0, i) };
  }

  private sortPrefix(p: string): string {
    return [...new Set(p)].sort((a, b) => this.prefixChars.indexOf(a) - this.prefixChars.indexOf(b)).join('');
  }

  /** El lote de historial (chathistory o la reproducción de un bouncer) en el que viene un mensaje, si viene en uno. */
  private historyBatch(msg: IrcMessage): Batch | undefined {
    const batch = msg.tags.batch ? this.batches.get(msg.tags.batch) : undefined;
    return batch && /chathistory|playback/.test(batch.type) ? batch : undefined;
  }

  private handle(msg: IrcMessage): void {
    const p = msg.params;
    // Lo que viene dentro del historial y no es un mensaje ya pasó: se cuenta, pero no cambia nada de ahora.
    if (msg.command !== 'PRIVMSG' && msg.command !== 'NOTICE' && msg.command !== 'BATCH') {
      const past = this.historyBatch(msg);
      if (past) {
        this.handlePast(msg, past);
        return;
      }
    }
    switch (msg.command) {
      case 'PING':
        this.sendNow(formatMessage('PONG', [p[p.length - 1] ?? '']));
        return;
      case 'PONG': {
        const payload = p[p.length - 1] ?? '';
        // Respuesta a nuestra medición de retardo: «lag» + marca de tiempo.
        if (payload.startsWith('lag')) {
          const sent = Number(payload.slice(3));
          if (sent > 0) {
            this.lag = Math.max(0, (Date.now() - sent) / 1000);
            this.emit('lag', this.lag);
          }
        }
        this.emit('pong', payload);
        return;
      }
      case 'CAP':
        this.handleCap(msg);
        return;
      case 'AUTHENTICATE':
        if (p[0] !== '+') return;
        // Con el certificado no hay nada que decir: quién eres ya lo sabe el servidor por la conexión.
        if (this.saslMech === 'EXTERNAL') this.sendNow('AUTHENTICATE +');
        else if (this.saslMech === 'PLAIN' && this.opts.sasl) {
          const { account = '', password = '' } = this.opts.sasl;
          const b64 = Buffer.from(`${account}\0${account}\0${password}`).toString('base64');
          for (let i = 0; i < b64.length; i += 400) this.sendNow('AUTHENTICATE ' + b64.slice(i, i + 400));
          if (b64.length % 400 === 0) this.sendNow('AUTHENTICATE +');
        }
        return;
      case '900':
        this.emit('loggedin', p[2] ?? '');
        return;
      case '903':
        this.emit('sasl', true, p[p.length - 1], this.saslMech, this.saslFailed);
        this.saslMech = '';
        this.saslPending = [];
        this.saslRefused = false;
        if (!this.registered) this.sendNow('CAP END');
        return;
      case '902': case '904': case '905': case '906': case '908':
        if (msg.command !== '908') {
          // UnrealIRCd, tras decir que no (904), da el intento por cancelado (906) al terminar de entrar: es el mismo
          // fallo, que ya está contado, y no otro.
          if (msg.command === '906' && !this.saslMech && this.saslRefused) {
            this.saslRefused = false;
            return;
          }
          if (this.saslMech) this.saslFailed.push(this.saslMech);
          // Si queda otra forma de entrar (la contraseña, tras fallar el certificado), se prueba antes de rendirse.
          if (this.saslPending.length && !this.registered) {
            this.nextSasl();
            return;
          }
          this.emit('sasl', false, p[p.length - 1], this.saslMech, this.saslFailed);
          this.saslRefused = !!this.saslMech && msg.command !== '906';
          this.saslMech = '';
          if (!this.registered) this.sendNow('CAP END');
        }
        return;
      case '001':
        this.registered = true;
        this.nick = p[0] || this.nick;
        this.serverName = msg.prefix;
        this.emit('numeric', msg);
        this.emit('registered');
        this.sendNow(`PING :lag${Date.now()}`);
        this.lagTimer = setInterval(() => this.registered && this.sendNow(`PING :lag${Date.now()}`), 30000);
        this.lagTimer.unref();
        for (const ch of this.opts.autojoin ?? []) if (ch.trim()) this.join(ch.trim());
        return;
      case '221': // RPL_UMODEIS: los modos de usuario actuales
        this.userModes = (p[1] ?? '').replace(/[^A-Za-z]/g, '');
        this.emit('umode', this.userModes);
        this.emit('numeric', msg);
        return;
      case '381': // RPL_YOUREOPER
        if (!this.userModes.includes('o')) this.userModes += 'o';
        this.emit('umode', this.userModes);
        this.emit('numeric', msg);
        return;
      case '004':
        this.serverVersion = p[2] ?? '';
        this.emit('numeric', msg);
        return;
      case '324': {
        const ch = this.channel(p[1]);
        if (ch) {
          ch.modes.clear();
          this.applyChannelModes(ch, p[2] ?? '', p.slice(3));
        }
        this.emit('numeric', msg);
        return;
      }
      case '005':
        for (const tok of p.slice(1, -1)) {
          const eq = tok.indexOf('=');
          if (eq === -1) this.isupport[tok] = '';
          else this.isupport[tok.slice(0, eq)] = tok.slice(eq + 1);
        }
        {
          const m = /^\(([^)]*)\)(.*)$/.exec(this.isupport.PREFIX ?? '');
          if (m) {
            this.prefixModes = m[1];
            this.prefixChars = m[2];
          }
        }
        this.emit('numeric', msg);
        return;
      case '432': case '433': case '436': case '437':
        if (!this.registered) {
          this.nickAttempts++;
          if (this.nickAttempts > 5) {
            this.emit('numeric', msg);
            return;
          }
          // 432 = nick no válido: en servidores con nicks cortos (9 caracteres) se prueba recortado.
          const base = msg.command === '432' ? this.opts.nick.slice(0, 9 - this.nickAttempts + 1) : this.opts.nick;
          this.nick = msg.command === '432' ? base : base + '_'.repeat(this.nickAttempts);
          this.sendNow(formatMessage('NICK', [this.nick]));
        }
        this.emit('numeric', msg);
        return;
      case 'JOIN': {
        const name = p[0];
        if (this.isMe(msg.nick)) {
          this.channels.set(ircLower(name), { name, topic: '', users: new Map(), joined: true, modes: new Map() });
        }
        const ch = this.channel(name);
        ch?.users.set(ircLower(msg.nick), { nick: msg.nick, prefix: '' });
        this.emit('join', {
          nick: msg.nick, channel: name, hostmask: `${msg.user}@${msg.host}`, account: p[1] ?? '', time: this.msgTime(msg), msgid: msg.tags.msgid ?? '',
          self: this.isMe(msg.nick),
        });
        return;
      }
      case 'PART': {
        const name = p[0];
        const self = this.isMe(msg.nick);
        this.channel(name)?.users.delete(ircLower(msg.nick));
        if (self) this.channels.delete(ircLower(name));
        this.emit('part', { nick: msg.nick, channel: name, reason: p[1] ?? '', hostmask: `${msg.user}@${msg.host}`, time: this.msgTime(msg), msgid: msg.tags.msgid ?? '', self });
        return;
      }
      case 'KICK': {
        const [name, victim, reason = ''] = p;
        const self = this.isMe(victim);
        this.channel(name)?.users.delete(ircLower(victim));
        if (self) this.channels.delete(ircLower(name));
        this.emit('kick', { nick: msg.nick, channel: name, victim, reason, time: this.msgTime(msg), msgid: msg.tags.msgid ?? '', self });
        return;
      }
      case 'QUIT': {
        const affected: string[] = [];
        for (const ch of this.channels.values()) if (ch.users.delete(ircLower(msg.nick))) affected.push(ch.name);
        this.emit('quit', { nick: msg.nick, reason: p[0] ?? '', channels: affected, hostmask: `${msg.user}@${msg.host}`, time: this.msgTime(msg), msgid: msg.tags.msgid ?? '' });
        return;
      }
      case 'NICK': {
        const newNick = p[0];
        const affected: string[] = [];
        for (const ch of this.channels.values()) {
          const u = ch.users.get(ircLower(msg.nick));
          if (u) {
            ch.users.delete(ircLower(msg.nick));
            ch.users.set(ircLower(newNick), { nick: newNick, prefix: u.prefix });
            affected.push(ch.name);
          }
        }
        const self = this.isMe(msg.nick);
        if (self) this.nick = newNick;
        this.emit('nick', { oldNick: msg.nick, newNick, channels: affected, self, time: this.msgTime(msg), msgid: msg.tags.msgid ?? '' });
        return;
      }
      case '353': {
        const ch = this.channel(p[2]);
        if (ch) {
          for (const entry of (p[3] ?? '').split(' ')) {
            if (!entry) continue;
            const u = this.splitPrefix(entry);
            ch.users.set(ircLower(u.nick), u);
          }
        }
        return;
      }
      case '366':
        this.emit('names', { channel: p[1] });
        return;
      case '331':
      case '332': {
        const ch = this.channel(p[1]);
        const topic = msg.command === '332' ? p[2] ?? '' : '';
        if (ch) ch.topic = topic;
        this.emit('topic', { channel: p[1], topic, nick: '', initial: true, time: this.msgTime(msg) });
        return;
      }
      case 'TOPIC': {
        const ch = this.channel(p[0]);
        if (ch) ch.topic = p[1] ?? '';
        this.emit('topic', { channel: p[0], topic: p[1] ?? '', nick: msg.nick, initial: false, time: this.msgTime(msg), msgid: msg.tags.msgid ?? '' });
        return;
      }
      case 'MODE':
        this.handleMode(msg);
        return;
      case 'PRIVMSG':
      case 'NOTICE':
        this.handleText(msg);
        return;
      case 'TAGMSG': {
        const target = this.isChannel(p[0]) ? p[0] : msg.nick;
        if (this.isMe(msg.nick)) return;
        if (msg.tags['+typing']) this.emit('typing', { nick: msg.nick, target, state: msg.tags['+typing'] });
        if (msg.tags['+draft/react']) this.emit('react', { nick: msg.nick, target, emoji: msg.tags['+draft/react'], msgid: msg.tags['+draft/reply'] ?? '' });
        return;
      }
      case 'BATCH': {
        const ref = p[0] ?? '';
        if (ref.startsWith('+')) this.batches.set(ref.slice(1), { type: p[1] ?? '', target: p[2] ?? '', id: ++batchCount });
        else if (ref.startsWith('-')) this.batches.delete(ref.slice(1));
        return;
      }
      case 'AWAY':
        this.emit('away', { nick: msg.nick, message: p[0] ?? '' });
        return;
      case 'ACCOUNT':
        this.emit('account', { nick: msg.nick, account: p[0] === '*' ? '' : p[0] });
        return;
      case 'CHGHOST':
      case 'SETNAME':
        return;
      case 'INVITE':
        this.emit('invite', { nick: msg.nick, target: p[0], channel: p[1] ?? '' });
        return;
      case 'ERROR':
        this.emit('servererror', p[0] ?? '');
        return;
      default:
        if (/^\d{3}$/.test(msg.command)) this.emit('numeric', msg);
        else this.emit('unhandled', msg);
    }
  }

  private handleCap(msg: IrcMessage): void {
    const sub = (msg.params[1] ?? '').toUpperCase();
    const more = msg.params[2] === '*';
    const list = (msg.params[more ? 3 : 2] ?? '').split(' ').filter(Boolean);
    if (sub === 'LS' || sub === 'NEW') {
      this.capLsBuffer.push(...list);
      if (more) return;
      const fresh: string[] = [];
      for (const c of this.capLsBuffer) {
        const eq = c.indexOf('=');
        const name = eq === -1 ? c : c.slice(0, eq);
        this.availableCaps.set(name, eq === -1 ? '' : c.slice(eq + 1));
        fresh.push(name);
      }
      this.capLsBuffer = [];
      const want = fresh.filter((c) => !this.caps.has(c) && (WANTED_CAPS.includes(c) || (c === 'sasl' && this.wantsSasl() && !this.registered)));
      if (want.length) {
        this.capPending++;
        this.sendNow('CAP REQ :' + want.join(' '));
      } else if (!this.registered && sub === 'LS') this.sendNow('CAP END');
    } else if (sub === 'ACK') {
      for (const c of list) {
        if (c.startsWith('-')) this.caps.delete(c.slice(1));
        else this.caps.add(c);
      }
      this.capPending = Math.max(0, this.capPending - 1);
      this.afterCapReply();
    } else if (sub === 'NAK') {
      this.capPending = Math.max(0, this.capPending - 1);
      // Si el servidor rechaza el lote, se piden una a una.
      if (list.length > 1) {
        for (const c of list) {
          this.capPending++;
          this.sendNow('CAP REQ :' + c);
        }
      }
      this.afterCapReply();
    } else if (sub === 'DEL') {
      for (const c of list) {
        this.caps.delete(c);
        this.availableCaps.delete(c);
      }
    }
  }

  private afterCapReply(): void {
    if (this.registered || this.capPending > 0) return;
    this.emit('caps', [...this.caps]);
    if (this.caps.has('sasl') && this.wantsSasl()) {
      this.saslFailed = [];
      this.saslPending = this.saslPlan();
      if (this.saslPending.length) {
        this.nextSasl();
        return;
      }
      // El servidor admite cuentas, pero no de la forma configurada (p. ej. no acepta certificados).
      this.emit('sasl', false, '', this.opts.sasl?.external ? 'EXTERNAL' : 'PLAIN', []);
    }
    this.sendNow('CAP END');
  }

  /** Se quiere iniciar sesión con el certificado y hay uno que presentar (en una conexión cifrada). */
  get wantsExternal(): boolean {
    return !!this.opts.sasl?.external && !!this.opts.tls && !!this.opts.clientCert;
  }

  /** ¿Hay con qué iniciar sesión? Un certificado (en una conexión cifrada) o una cuenta con su contraseña. */
  private wantsSasl(): boolean {
    const s = this.opts.sasl;
    return !!s && ((!!s.external && !!this.opts.tls && !!this.opts.clientCert) || (!!s.account && !!s.password));
  }

  /** Las formas de iniciar sesión que se van a probar, por orden: lo configurado que el servidor diga admitir. */
  private saslPlan(): SaslMech[] {
    const s = this.opts.sasl;
    if (!s) return [];
    // Con CAP 3.2 el servidor dice cuáles admite («sasl=PLAIN,EXTERNAL»); si no lo dice, se prueba sin más.
    const offered = (this.availableCaps.get('sasl') ?? '').toUpperCase().split(',').filter(Boolean);
    const ok = (m: SaslMech) => !offered.length || offered.includes(m);
    const plan: SaslMech[] = [];
    if (s.external && this.opts.tls && this.opts.clientCert && ok('EXTERNAL')) plan.push('EXTERNAL');
    if (s.account && s.password && ok('PLAIN')) plan.push('PLAIN');
    return plan;
  }

  private nextSasl(): void {
    this.saslMech = this.saslPending.shift() ?? '';
    if (this.saslMech) this.sendNow('AUTHENTICATE ' + this.saslMech);
  }

  /** Grupos de modos de canal según el servidor: listas, con parámetro siempre, con parámetro al poner, sin parámetro. */
  chanModeGroups(): { list: string; always: string; onSet: string; flags: string } {
    const [list = 'beI', always = 'k', onSet = 'l', flags = 'imnpst'] = (this.isupport.CHANMODES ?? 'beI,k,l,imnpst').split(',');
    return { list, always, onSet, flags };
  }

  private applyChannelModes(ch: Channel | undefined, modes: string, args: string[]): void {
    const g = this.chanModeGroups();
    let adding = true;
    let ai = 0;
    for (const m of modes) {
      if (m === '+') adding = true;
      else if (m === '-') adding = false;
      else if (this.prefixModes.includes(m)) {
        const nick = args[ai++];
        const u = nick ? ch?.users.get(ircLower(nick)) : undefined;
        if (u) {
          const sym = this.prefixChars[this.prefixModes.indexOf(m)];
          u.prefix = adding ? this.sortPrefix(u.prefix + sym) : u.prefix.replace(sym, '');
        }
      } else if (g.list.includes(m)) ai++;
      else if (g.always.includes(m)) {
        const v = args[ai++] ?? '';
        if (adding) ch?.modes.set(m, v);
        else ch?.modes.delete(m);
      } else if (g.onSet.includes(m)) {
        if (adding) ch?.modes.set(m, args[ai++] ?? '');
        else ch?.modes.delete(m);
      } else if (adding) ch?.modes.set(m, '');
      else ch?.modes.delete(m);
    }
  }

  private handleMode(msg: IrcMessage): void {
    const [target, modes = '', ...args] = msg.params;
    if (this.isChannel(target)) this.applyChannelModes(this.channel(target), modes, args);
    else if (this.isMe(target)) {
      let add = true;
      let set = this.userModes;
      for (const m of modes) {
        if (m === '+') add = true;
        else if (m === '-') add = false;
        else if (add && !set.includes(m)) set += m;
        else if (!add) set = set.replace(m, '');
      }
      this.userModes = set;
      this.emit('umode', set);
    }
    this.emit('mode', { nick: msg.nick || msg.prefix, target, modes, args, time: this.msgTime(msg), msgid: msg.tags.msgid ?? '' });
  }

  /**
   * Un suceso antiguo que llega dentro de un lote de historial (con `draft/event-playback`). Solo se avisa de
   * él con «past»: la lista de gente, el tema y los modos de ahora no se tocan. Lo que no sea un suceso de
   * canal (TAGMSG, INVITE…) se descarta: un «está escribiendo» de ayer no significa nada hoy.
   */
  private handlePast(msg: IrcMessage, batch: Batch): void {
    const p = msg.params;
    const names = msg.command === 'QUIT' || msg.command === 'NICK' ? '' : p[0] ?? '';
    const target = batch.target || (this.isChannel(names) ? names : '');
    if (!target) return;
    const base = {
      target,
      batch: batch.id,
      nick: msg.nick || msg.prefix,
      hostmask: msg.user ? `${msg.user}@${msg.host}` : '',
      time: this.msgTime(msg),
      msgid: msg.tags.msgid ?? '',
      self: this.isMe(msg.nick),
    };
    let e: PastEvent;
    switch (msg.command) {
      case 'JOIN':
        e = { ...base, type: 'join' };
        break;
      case 'PART':
        e = { ...base, type: 'part', reason: p[1] ?? '' };
        break;
      case 'QUIT':
        e = { ...base, type: 'quit', reason: p[0] ?? '' };
        break;
      case 'KICK':
        e = { ...base, type: 'kick', victim: p[1] ?? '', reason: p[2] ?? '', self: this.isMe(p[1] ?? '') };
        break;
      case 'NICK':
        e = { ...base, type: 'nick', newNick: p[0] ?? '', self: base.self || this.isMe(p[0] ?? '') };
        break;
      case 'TOPIC':
        e = { ...base, type: 'topic', topic: p[1] ?? '' };
        break;
      case 'MODE':
        if (!this.isChannel(names)) return;
        e = { ...base, type: 'mode', modes: p[1] ?? '', args: p.slice(2) };
        break;
      default:
        return;
    }
    this.emit('past', e);
  }

  private handleText(msg: IrcMessage): void {
    const batch = this.historyBatch(msg);
    // Ergo cuenta algunos sucesos antiguos de un privado con un PRIVMSG de «HistServ» que solo trae el texto:
    // dentro del historial, un único parámetro es el texto y el destino es el chat del lote.
    const [rawTarget, text = ''] = batch && msg.params.length === 1 ? [batch.target, msg.params[0]] : msg.params;
    const isNotice = msg.command === 'NOTICE';
    const self = this.isMe(msg.nick);
    const fromServer = !msg.user && msg.nick.includes('.');
    const target = this.isChannel(rawTarget.replace(/^[@+%~&]+(?=[#&])/, ''))
      ? rawTarget.replace(/^[@+%~&]+(?=[#&])/, '')
      : self
        ? rawTarget
        : msg.nick;
    const base = {
      from: msg.nick || msg.prefix,
      target,
      self,
      time: this.msgTime(msg),
      history: !!batch,
      historyOf: batch?.target || undefined,
      historyBatch: batch?.id,
      hostmask: msg.user ? `${msg.user}@${msg.host}` : '',
      tags: msg.tags,
    };

    if (text.startsWith('\x01')) {
      const body = text.slice(1).replace(/\x01$/, '');
      const sp = body.indexOf(' ');
      const cmd = (sp === -1 ? body : body.slice(0, sp)).toUpperCase();
      const args = sp === -1 ? '' : body.slice(sp + 1);
      if (cmd === 'ACTION' && !isNotice) {
        this.emit('message', { ...base, text: args, kind: 'action' } satisfies MessageEvent);
        return;
      }
      // Un CTCP que viene del historial es de otro momento: ni se contesta ni se anota.
      if (batch) return;
      if (isNotice) {
        this.emit('ctcpreply', { from: msg.nick, command: cmd, args });
        return;
      }
      if (self) return;
      // Como mucho tres respuestas automáticas cada diez segundos: una ráfaga de CTCP no debe
      // hacer que el propio cliente inunde al servidor.
      const now = Date.now();
      this.ctcpReplies = this.ctcpReplies.filter((t) => now - t < 10000);
      if (['VERSION', 'PING', 'TIME'].includes(cmd) && this.ctcpReplies.length < 3) {
        this.ctcpReplies.push(now);
        if (cmd === 'VERSION') this.ctcpReply(msg.nick, 'VERSION', this.opts.version || 'Onda IRC');
        else if (cmd === 'PING') this.ctcpReply(msg.nick, 'PING', args);
        else this.ctcpReply(msg.nick, 'TIME', new Date().toString());
      }
      this.emit('ctcp', { from: msg.nick, target, command: cmd, args, hostmask: base.hostmask });
      return;
    }

    this.emit('message', {
      ...base,
      target: isNotice && (fromServer || !msg.nick || !this.registered) ? '' : target,
      text,
      kind: isNotice ? 'notice' : 'privmsg',
    } satisfies MessageEvent);
  }
}
