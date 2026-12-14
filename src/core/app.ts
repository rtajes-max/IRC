/**
 * Núcleo de la aplicación, independiente de Electron: sesiones IRC, comandos, scripts,
 * DCC y registros. Se comunica con la interfaz emitiendo eventos `ui`.
 */
import { EventEmitter } from 'node:events';
import * as fs from 'node:fs';
import * as path from 'node:path';
import { CertError, Identity, certDetails, exportIdentity, generateIdentity, importIdentity } from './certs';
import { DccChat, DccOffer, DccReceive, DccSend, parseDccOffer, parseDccResume } from './dcc';
import { IrcClient, MessageEvent, PastEvent, SaslMech } from './irc/client';
import { stripFormatting } from './irc/formatting';
import { IrcMessage, formatMessage, ircLower } from './irc/message';
import { Logger } from './logs';
import { NumericView, describeNumeric } from './numerics';
import { ServiceProfile, detectServices, isServiceBot, maskServiceSecret, presetById, serviceKey } from './services';
import { helpLines } from './help';
import { banMask, describeModes, isMask, kickLines, modeLines, modesPerLine, parseModeChanges, parsePrefix, targetsPerCommand } from './chanops';
import { NETWORK_CATALOG } from './network-catalog';
import { DialogView, MenuEntry, MslContext, MslEngine, MslHost, newContext, wildMatch } from './msl/engine';
import {
  BufferType, CertInfo, ChannelInfo, ChannelListEntry, DccInfo, LOCAL, Line, LineKind, NetworkConfig, NickEntry, NickInfo, STATUS, ScriptInfo, SessionInfo,
  Settings, ModeListEntry, Snapshot, UiEvent,
} from './types';

interface Buffer {
  name: string;
  type: BufferType;
  /** Las últimas líneas escritas en la ventana, para no repetirlas cuando el historial las vuelve a traer. */
  shown: Shown[];
  /** Los identificadores (msgid) de esas líneas. */
  msgids: Set<string>;
}

/** Lo que se recuerda de una línea ya escrita en una ventana. */
interface Shown {
  kind: LineKind;
  nick: string;
  text: string;
  time: number;
  msgid: string;
  /** Lote de historial en el que llegó (0 si llegó en directo). */
  batch: number;
  /** Último lote de historial que la trajo repetida: cada línea escrita explica una sola repetición por lote. */
  matched: number;
}

/** Líneas que se recuerdan de cada ventana: las mismas que conserva la interfaz. */
const SHOWN_MAX = 2000;
/** Margen para reconocer una línea del historial que llega sin identificador (o que se escribió sin él). */
const REPEAT_WINDOW = 2000;

interface Session {
  sid: string;
  cfg: NetworkConfig;
  client: IrcClient;
  buffers: Map<string, Buffer>;
  state: SessionInfo['state'];
  reconnects: number;
  reconnectTimer: NodeJS.Timeout | null;
  pendingRegistration?: { password: string; at: number };
  chanlist?: ChannelListEntry[];
  /** Estado de ausencia: mensaje, lo recibido mientras tanto y a quién se ha respondido ya. */
  away?: { message: string; since: number; log: string[]; replied: Map<string, number>; prevNick?: string };
  /** Protección contra inundaciones: marcas de tiempo recientes por nick e ignorados temporales. */
  flood: Map<string, number[]>;
  tempIgnore: Map<string, number>;
  /** Cuándo habló por última vez cada nick en cada canal (para el filtro de entradas y salidas). */
  spoke: Map<string, Map<string, number>>;
  /** usuario@máquina de cada nick visto (para vetar por máquina). */
  hosts: Map<string, string>;
  /** Hay un /list en curso (para avisar si el servidor lo rechaza). */
  listing?: boolean;
  /** Lo pedido en ese /list, por si hay que repetirlo, y la espera pendiente para hacerlo (véase `listRefused`). */
  listArgs?: string;
  listRetry?: NodeJS.Timeout | null;
  /** Cuándo se terminó de entrar en la red: hay servidores que no dejan hacer algunas cosas a quien acaba de llegar. */
  registeredAt?: number;
  /** Listas de modos pedidas desde la ventana del canal, por «canal modo». */
  modeLists: Map<string, ModeListEntry[]>;
  /** Canales cuyos modos se han pedido desde esa ventana (su 324 no se escribe en el canal). */
  modeQuery: Set<string>;
  createdQuery: Set<string>;
  /** Último veto puesto por ti en cada canal (para «Quitar el último veto» y /ub). */
  lastBan: Map<string, string>;
  /** Vetos conocidos de cada canal: los vistos en MODE y en las listas pedidas. */
  bans: Map<string, Set<string>>;
  /** Nicks cuyo usuario@máquina se ha pedido con USERHOST (su respuesta no se escribe). */
  pendingUserhost: Set<string>;
  /** Lista de avisos: nicks en línea en esta red (en minúsculas → desde cuándo) y si ya se ha comprobado. */
  presence: Map<string, number>;
  presenceChecked: boolean;
  /** Sin MONITOR, se pregunta con ISON: los nicks de cada ISON enviado, en orden, hasta su respuesta (303). */
  isonAsked: string[][];
  /** El último /OPER enviado, para entender la respuesta: si fue automático y con qué datos guardados (véase `operKey`). */
  operAsked?: { at: number; auto: boolean; key: string; said: string[] };
  /** Los datos de operador guardados que el servidor ya ha rechazado: con ellos no se vuelve a pedir al conectar. */
  operRejected?: string;
  /** Los datos de operador guardados que el servidor ya ha aceptado en esa conexión: si luego dice que no, no es por ellos. */
  operGranted?: { client: IrcClient; key: string };
}

/** Un certificado de cliente guardado, con su clave. */
interface StoredCert {
  fp: string;
  name: string;
  cert: string;
  /** Clave privada en PEM. Vacía si no se ha podido descifrar: entonces `sealed` conserva lo que había en disco. */
  key: string;
  sealed?: string;
  created: number;
  expires: number;
  keyType: string;
  spki: string;
}

/** Espera tras entrar en la red antes de pedir el estado de operador (por si el servidor lo da él solo al ver el certificado). */
export const OPER_DELAY = 1000;
/** Lo más que se espera (en segundos) a que un servidor deje pedir la lista de canales a quien acaba de llegar. */
const LIST_WAIT_MAX = 600;
/** Lo que se espera la respuesta a un /OPER. UnrealIRCd contesta al momento, pero retrasa a quien acaba de fallar otro. */
const OPER_SILENCE = 15000;
/**
 * Lo que el servidor envía para el programa y no para quien lo usa: sus letras de modos y sus límites (004 y 005,
 * que Onda aprovecha sin enseñarlos) y quién hay en un canal (353 y 366, que van a la lista de personas). Los
 * guiones los siguen recibiendo (`on RAW`).
 */
const FOR_THE_PROGRAM = new Set(['004', '005', '353', '366']);
/** Margen para atribuir una respuesta del servidor al último /OPER enviado. */
const OPER_REPLY_WINDOW = 30000;

/** Los datos con los que una red pide el estado de operador (para saber si los ya rechazados han cambiado). */
const operKey = (cfg: NetworkConfig): string => [cfg.operName ?? '', cfg.operPassword ?? '', cfg.tls ? cfg.cert ?? '' : ''].join('\n');

/** Números de las listas de modos: entrada y fin de lista. */
const MODE_LIST_NUMERICS: Record<string, { mode: string; end: boolean }> = {
  '367': { mode: 'b', end: false }, '368': { mode: 'b', end: true },
  '348': { mode: 'e', end: false }, '349': { mode: 'e', end: true },
  '346': { mode: 'I', end: false }, '347': { mode: 'I', end: true },
  '728': { mode: 'q', end: false }, '729': { mode: 'q', end: true },
};

export { banMask } from './chanops';

/** Tiempo durante el que se sigue mostrando la entrada o salida de alguien que ha hablado. */
export const TALKER_WINDOW = 10 * 60 * 1000;

// Textos de los sucesos de un canal: los mismos para lo que pasa ahora y para lo que el historial cuenta que pasó.
const withReason = (reason: string): string => (reason ? ` (${reason})` : '');
const joinText = (nick: string, channel: string): string => `${nick} ha entrado en ${channel}`;
const partText = (nick: string, channel: string, reason: string): string => `${nick} ha salido de ${channel}${withReason(reason)}`;
const quitText = (nick: string, reason: string): string => `${nick} ha abandonado el IRC${withReason(reason)}`;
const kickText = (victim: string, channel: string, by: string, reason: string): string =>
  `${victim} ha sido expulsado de ${channel} por ${by}${withReason(reason)}`;
const nickText = (oldNick: string, newNick: string, self: boolean): string => (self ? `Ahora eres ${newNick}` : `${oldNick} ahora es ${newNick}`);
const topicText = (nick: string, topic: string): string => `${nick} ha cambiado el tema a: ${topic}`;

/**
 * «HistServ» es el servicio con el que Ergo, a quien no ha pedido `draft/event-playback`, cuenta dentro del
 * historial lo que pasó en un canal («ana joined the channel»). Se exige su identidad completa: en una red con
 * otro servidor (UnrealIRCd, InspIRCd…) cualquiera puede llevar ese apodo y lo suyo sí son mensajes.
 */
const isHistServ = (m: MessageEvent): boolean => m.history && ircLower(m.from) === 'histserv' && m.hostmask.toLowerCase() === 'histserv@localhost';
/** Cómo cuenta «HistServ» que alguien entró, salió o se desconectó (lo escribe en inglés). */
const HISTSERV_COMING = /^(\S+) (?:(?:\[account: [^\]]*\] )?joined the channel|left the channel(?: \(.*\))?|quit(?: \(.*\))?)$/;

interface DccEntry {
  info: DccInfo;
  offer?: DccOffer;
  recv?: DccReceive;
  send?: DccSend;
  chat?: DccChat;
  token?: string;
  resumeTimer?: NodeJS.Timeout;
}

const DEFAULT_SETTINGS: Settings = {
  nick: 'onda' + Math.floor(Math.random() * 9000 + 1000),
  username: 'onda',
  realname: 'Usuario de Onda IRC',
  quitMessage: 'Onda IRC',
  theme: 'light',
  layout: 'modern',
  fontSize: 14,
  showTimestamps: true,
  logging: true,
  notifications: true,
  sendTyping: true,
  ignore: [],
  notify: [],
  notifyNotes: {},
  awayMessage: 'Ahora no estoy',
  awayAutoReply: true,
  awayNickSuffix: '',
  floodProtect: true,
  nickSuffix: ': ',
  fkeys: {},
  hiddenNetworks: [],
  joinParts: 'all',
  joinPartsByChannel: {},
  services: {},
  kickReason: '',
};

/** Abreviaturas de comandos: `/q nick` equivale a `/query nick`, `/ns texto` a `/msg NickServ texto`, etc. */
export const COMMAND_SHORTCUTS: Record<string, string> = {
  q: 'query', p: 'part', w: 'whois', wi: 'whois', k: 'kick', n: 'names', c: 'clear', s: 'server', m: 'msg', t: 'topic',
  a: 'away', i: 'ignore', dop: 'deop', v: 'voice', dv: 'devoice', b: 'ban', l: 'list', id: 'msg NickServ identify',
  ns: 'msg NickServ', cs: 'msg ChanServ', send: 'dcc send', chat: 'dcc chat', exit: 'quit', bye: 'quit',
};

/** Cifrado de contraseñas guardadas (en la aplicación lo aporta el almacén de claves del sistema). */
export interface SecretCodec {
  encrypt(plain: string): string;
  decrypt(cipher: string): string;
}

const SECRET_PREFIX = 'enc:v1:';
const SECRET_FIELDS = ['password', 'saslPassword', 'operPassword'] as const;

/** Red preconfigurada en la primera ejecución. */
export const DEFAULT_NETWORK: NetworkConfig = {
  name: 'RogerNet', host: 'irc.rogertp.es', port: 6697, tls: true, nick: '', autojoin: ['#general'],
};

export class AppCore extends EventEmitter implements MslHost {
  sessions = new Map<string, Session>();
  engine: MslEngine;
  logger: Logger;
  settings: Settings = { ...DEFAULT_SETTINGS };
  networks: NetworkConfig[] = [];
  active = { sid: LOCAL, buffer: STATUS };
  dataDir: string;
  version: string;

  private rootDir: string;
  private scriptsDir: string;
  private downloadsDir: string;
  private dccs = new Map<string, DccEntry>();
  private nextSid = 1;
  private nextDcc = 1;
  private varsTimer: NodeJS.Timeout | null = null;
  private secrets: SecretCodec | null;
  /** Cuánto se espera (ms) la respuesta a un /OPER antes de dar por hecho que no va a llegar. */
  private operSilence: number;
  private windows = new Map<string, string>();
  private certs: StoredCert[] = [];

  constructor(opts: { dataDir: string; downloadsDir?: string; version?: string; secrets?: SecretCodec; operSilence?: number }) {
    super();
    this.secrets = opts.secrets ?? null;
    this.operSilence = opts.operSilence ?? OPER_SILENCE;
    this.rootDir = opts.dataDir;
    this.dataDir = path.join(opts.dataDir, 'data');
    this.scriptsDir = path.join(opts.dataDir, 'scripts');
    this.downloadsDir = opts.downloadsDir ?? path.join(opts.dataDir, 'descargas');
    this.version = opts.version ?? 'Onda IRC 0.1';
    for (const d of [this.dataDir, this.scriptsDir]) fs.mkdirSync(d, { recursive: true });
    this.logger = new Logger(path.join(opts.dataDir, 'logs'));
    this.engine = new MslEngine(this);
    this.loadConfig();
    // Lista de avisos en servidores sin MONITOR: se pregunta con ISON cada minuto, como mIRC.
    setInterval(() => {
      for (const s of this.sessions.values()) this.pollIson(s);
    }, 60000).unref();
    this.logger.enabled = this.settings.logging;
    this.engine.onVarsChanged = () => {
      if (this.varsTimer) return;
      this.varsTimer = setTimeout(() => {
        this.varsTimer = null;
        this.saveVars();
      }, 500);
      this.varsTimer.unref();
    };
    this.engine.onUsersChanged = () =>
      fs.writeFileSync(path.join(this.rootDir, 'users.json'), JSON.stringify(this.engine.users, null, 2));
    for (const file of fs.readdirSync(this.scriptsDir).sort()) {
      if (file.endsWith('.mrc')) this.engine.load(file, fs.readFileSync(path.join(this.scriptsDir, file), 'utf8'));
    }
  }

  // ------------------------------------------------------- persistencia

  private loadConfig(): void {
    try {
      const cfg = JSON.parse(fs.readFileSync(path.join(this.rootDir, 'config.json'), 'utf8'));
      this.settings = { ...DEFAULT_SETTINGS, ...(cfg.settings ?? {}) };
      this.networks = (Array.isArray(cfg.networks) ? cfg.networks : []).map((n: NetworkConfig) => this.openSecrets(n));
    } catch {
      // Primera ejecución: la red propia queda preconfigurada.
      this.networks = [{ ...DEFAULT_NETWORK, nick: this.settings.nick }];
    }
    try {
      const vars = JSON.parse(fs.readFileSync(path.join(this.rootDir, 'vars.json'), 'utf8'));
      for (const [k, v] of Object.entries(vars)) this.engine.vars.set(k, String(v));
    } catch {
      /* sin variables guardadas */
    }
    try {
      const users = JSON.parse(fs.readFileSync(path.join(this.rootDir, 'users.json'), 'utf8'));
      if (Array.isArray(users)) {
        this.engine.users = users
          .filter((u) => u && typeof u.mask === 'string' && Array.isArray(u.levels))
          .map((u) => ({ mask: u.mask, levels: u.levels.map(String) }));
      }
    } catch {
      /* sin lista de usuarios */
    }
    this.loadCerts();
  }

  private saveConfig(): void {
    const networks = this.networks.map((n) => this.sealSecrets(n));
    fs.writeFileSync(path.join(this.rootDir, 'config.json'), JSON.stringify({ settings: this.settings, networks }, null, 2));
  }

  /** Cifra las contraseñas de una red antes de escribirla en disco (si hay almacén de claves). */
  private sealSecrets(n: NetworkConfig): NetworkConfig {
    const out = { ...n };
    if (!this.secrets) return out;
    for (const f of SECRET_FIELDS) {
      const v = out[f];
      if (v) out[f] = SECRET_PREFIX + this.secrets.encrypt(v);
    }
    return out;
  }

  private openSecrets(n: NetworkConfig): NetworkConfig {
    const out = { ...n };
    for (const f of SECRET_FIELDS) {
      const v = out[f];
      if (!v || !v.startsWith(SECRET_PREFIX)) continue;
      try {
        if (!this.secrets) throw new Error('sin almacén de claves');
        out[f] = this.secrets.decrypt(v.slice(SECRET_PREFIX.length));
      } catch {
        delete out[f]; // no se puede descifrar: habrá que volver a escribirla
      }
    }
    return out;
  }

  private saveVars(): void {
    fs.writeFileSync(path.join(this.rootDir, 'vars.json'), JSON.stringify(Object.fromEntries(this.engine.vars), null, 2));
  }

  updateSettings(patch: Partial<Settings>): void {
    this.settings = { ...this.settings, ...patch };
    this.logger.enabled = this.settings.logging;
    this.saveConfig();
    this.ui({ type: 'settings', settings: this.settings });
  }

  saveNetwork(cfg: NetworkConfig): void {
    const i = this.networks.findIndex((n) => n.name === cfg.name);
    if (i === -1) this.networks.push(cfg);
    else this.networks[i] = cfg;
    this.saveConfig();
  }

  removeNetwork(name: string): void {
    this.networks = this.networks.filter((n) => n.name !== name);
    this.saveConfig();
  }

  // ------------------------------------------- certificados de cliente

  /*
   * Con un certificado, un servidor reconoce a quien se conecta sin que escriba nada: sirve para iniciar sesión
   * en la cuenta (SASL EXTERNAL) y, sobre todo, para que la administración dé el estado de operador solo a quien
   * presenta ese certificado. Lo que el servidor guarda es su huella; la clave privada no sale de aquí: se guarda
   * cifrada como las contraseñas y la interfaz solo ve los datos de `CertInfo`.
   */

  private get certsFile(): string {
    return path.join(this.rootDir, 'certs.json');
  }

  private loadCerts(): void {
    let saved: unknown;
    try {
      saved = JSON.parse(fs.readFileSync(this.certsFile, 'utf8')).certs;
    } catch {
      return; // sin certificados guardados
    }
    for (const e of Array.isArray(saved) ? saved : []) {
      if (!e || typeof e.cert !== 'string' || typeof e.key !== 'string') continue;
      try {
        const d = certDetails(e.cert);
        if (this.certs.some((c) => c.fp === d.fingerprint)) continue;
        const entry: StoredCert = {
          fp: d.fingerprint, name: String(e.name ?? '').slice(0, 60) || d.subject || 'Certificado', cert: e.cert, key: e.key,
          created: Number(e.created) || 0, expires: d.expires, keyType: d.keyType, spki: d.spki,
        };
        if (e.key.startsWith(SECRET_PREFIX)) {
          try {
            if (!this.secrets) throw new Error('sin almacén de claves');
            entry.key = this.secrets.decrypt(e.key.slice(SECRET_PREFIX.length));
          } catch {
            // No se puede abrir ahora (otro equipo, o el almacén de claves del sistema no responde): no se usa,
            // pero tampoco se tira; lo cifrado se conserva tal cual por si vuelve a poder abrirse.
            entry.key = '';
            entry.sealed = e.key;
          }
        }
        this.certs.push(entry);
      } catch {
        /* entrada ilegible: se ignora */
      }
    }
  }

  private saveCerts(): void {
    const certs = this.certs.map((c) => ({
      fp: c.fp, name: c.name, created: c.created, cert: c.cert,
      key: c.sealed ?? (this.secrets ? SECRET_PREFIX + this.secrets.encrypt(c.key) : c.key),
    }));
    // Se escribe aparte y se cambia de nombre: un corte a medias no puede dejar el archivo de claves a medio escribir.
    const tmp = this.certsFile + '.tmp';
    fs.writeFileSync(tmp, JSON.stringify({ certs }, null, 2), { mode: 0o600 });
    try {
      fs.chmodSync(tmp, 0o600);
    } catch {
      /* sistemas sin permisos de archivo */
    }
    fs.renameSync(tmp, this.certsFile);
  }

  private certInfo(c: StoredCert): CertInfo {
    return { fp: c.fp, spki: c.spki, name: c.name, expires: c.expires, created: c.created, keyType: c.keyType, ...(c.key ? {} : { locked: true }) };
  }

  listCerts(): CertInfo[] {
    return this.certs.map((c) => this.certInfo(c));
  }

  /** El certificado y la clave con esa huella, si están guardados y la clave se puede usar. */
  private identityOf(fp: string | undefined): Identity | null {
    const c = fp ? this.certs.find((x) => x.fp === fp) : undefined;
    return c?.key ? { cert: c.cert, key: c.key } : null;
  }

  private addCert(id: Identity, name: string): CertInfo {
    const d = certDetails(id.cert);
    const label = String(name ?? '').replace(/\s+/g, ' ').trim().slice(0, 60) || d.subject || 'Certificado';
    const old = this.certs.find((c) => c.fp === d.fingerprint);
    const entry: StoredCert = { fp: d.fingerprint, name: old?.name ?? label, cert: id.cert, key: id.key, created: old?.created ?? Date.now(), expires: d.expires, keyType: d.keyType, spki: d.spki };
    // Importar otra vez el mismo certificado no lo duplica (y devuelve la clave a uno que no se podía abrir).
    this.certs = old ? this.certs.map((c) => (c === old ? entry : c)) : [...this.certs, entry];
    this.saveCerts();
    this.ui({ type: 'certs', certs: this.listCerts() });
    return this.certInfo(entry);
  }

  /** Crea un certificado nuevo (con su clave) y lo guarda. `name` es solo para reconocerlo en la lista. */
  createCert(name: string): CertInfo {
    return this.addCert(generateIdentity(), name);
  }

  /**
   * Guarda un certificado traído de fuera: el texto de uno o varios archivos PEM que, entre todos, traen el
   * certificado y su clave. Lanza `CertError` (con `code`) si falta algo, no casan o la clave pide contraseña.
   */
  importCert(texts: string[], name: string, passphrase?: string): CertInfo {
    return this.addCert(importIdentity(texts, passphrase), name);
  }

  /** Importa un certificado de los archivos elegidos por el usuario: uno con todo, o el certificado y su clave por separado. */
  importCertFiles(files: string[], passphrase?: string): CertInfo {
    if (!files.length || files.length > 8) throw new CertError('formato', 'Elige el archivo del certificado y, si va aparte, el de su clave.');
    const texts = files.map((f) => {
      const base = path.basename(f);
      let data: string;
      try {
        if (fs.statSync(f).size > 512 * 1024) throw new CertError('formato', `«${base}» es demasiado grande para ser un certificado.`);
        data = fs.readFileSync(f, 'latin1'); // un PEM es texto ASCII; así un archivo binario se reconoce sin estropearlo
      } catch (err) {
        throw err instanceof CertError ? err : new CertError('formato', `No se puede leer «${base}».`);
      }
      if (!data.includes('-----BEGIN ')) {
        // Un almacén PKCS#12 (.p12, .pfx) o un certificado en DER son binarios: aquí se leen los de texto (PEM).
        throw new CertError('formato', /\.(p12|pfx)$/i.test(f) || data.charCodeAt(0) === 0x30
          ? `«${base}» no está en formato PEM. Si es un archivo .p12 o .pfx, conviértelo antes con: openssl pkcs12 -in ${base} -out certificado.pem -nodes`
          : `«${base}» no contiene un certificado ni una clave en formato PEM.`);
      }
      return data;
    });
    return this.importCert(texts, path.basename(files[0]!).replace(/\.[^.]+$/, ''), passphrase);
  }

  /** El certificado y su clave en un solo texto PEM, para llevarlo a otro equipo; con contraseña, la clave va cifrada. */
  exportCert(fp: string, passphrase?: string): string {
    const id = this.identityOf(fp);
    if (!id) throw new CertError('sin-clave', 'Ese certificado no está guardado o su clave no se puede abrir en este equipo.');
    return exportIdentity(id, passphrase);
  }

  /** Borra un certificado guardado. Las redes que lo usaban se quedan sin certificado. */
  removeCert(fp: string): void {
    if (!this.certs.some((c) => c.fp === fp)) return;
    this.certs = this.certs.filter((c) => c.fp !== fp);
    this.saveCerts();
    const without = (n: NetworkConfig): NetworkConfig => {
      const { cert: _cert, saslExternal: _external, ...rest } = n;
      return rest;
    };
    if (this.networks.some((n) => n.cert === fp)) {
      this.networks = this.networks.map((n) => (n.cert === fp ? without(n) : n));
      this.saveConfig();
      this.ui({ type: 'networks', networks: this.networks });
    }
    for (const s of this.sessions.values()) if (s.cfg.cert === fp) s.cfg = without(s.cfg);
    this.ui({ type: 'certs', certs: this.listCerts() });
  }

  // ---------------------------------------------------------- interfaz

  private ui(ev: UiEvent): void {
    this.emit('ui', ev);
  }

  snapshot(): Snapshot {
    return {
      sessions: [...this.sessions.values()].map((s) => ({
        ...this.sessionInfo(s),
        buffers: [...s.buffers.values()].map((b) => ({
          name: b.name,
          type: b.type,
          topic: s.client.channel(b.name)?.topic ?? '',
          nicks: b.type === 'channel' ? this.nickList(s, b.name) : [],
          lastBan: s.lastBan.get(ircLower(b.name)),
        })),
      })),
      settings: this.settings,
      networks: this.networks,
      certs: this.listCerts(),
      dccs: [...this.dccs.values()].map((d) => d.info),
      windows: [...this.windows.values()],
      dialogs: [...this.engine.dialogs.values()],
      version: this.version,
    };
  }

  private sessionInfo(s: Session): SessionInfo {
    return {
      sid: s.sid, name: s.cfg.name || s.cfg.host, state: s.state, nick: s.client.nick, lag: s.client.lag, away: !!s.away,
      services: detectServices([s.cfg.name, s.client.isupport.NETWORK ?? '', s.cfg.host], s.client.serverVersion),
      network: s.client.isupport.NETWORK,
      umodes: s.client.userModes,
      prefix: s.client.isupport.PREFIX,
      chanmodes: s.client.isupport.CHANMODES,
      presence: {
        online: Object.fromEntries(s.presence),
        checked: s.presenceChecked,
        method: s.client.isupport.MONITOR !== undefined ? 'monitor' : 'ison',
      },
    };
  }

  // --------------------------------------------------------- lista de avisos (notify)

  /**
   * Cambia el estado de un nick de la lista de avisos en una red. Avisa en la ventana activa solo si cambia
   * (y, la primera vez, solo si está en línea, como mIRC).
   */
  private setPresence(s: Session, nick: string, online: boolean, announce = true): boolean {
    const k = ircLower(nick);
    if (online === s.presence.has(k)) return false;
    if (online) s.presence.set(k, Date.now());
    else s.presence.delete(k);
    if (announce) {
      const where = this.active.sid === s.sid && s.buffers.has(ircLower(this.active.buffer)) ? this.active.buffer : STATUS;
      const name = s.cfg.name || s.cfg.host;
      this.line(s.sid, where, 'info', online ? `${nick} está en línea en ${name}` : `${nick} se ha desconectado de ${name}`, { highlight: online });
      this.engine.fire(online ? 'NOTIFY' : 'UNOTIFY', { cid: s.sid, nick });
    }
    return true;
  }

  /** Pregunta con ISON por la lista de avisos (servidores sin MONITOR). Líneas de hasta ~400 caracteres. */
  private pollIson(s: Session): void {
    const c = s.client;
    if (s.state !== 'connected' || c.isupport.MONITOR !== undefined || !this.settings.notify.length || s.isonAsked.length > 4) return;
    let chunk: string[] = [];
    const flush = () => {
      if (!chunk.length) return;
      s.isonAsked.push(chunk);
      c.send(`ISON ${chunk.join(' ')}`);
      chunk = [];
    };
    for (const n of this.settings.notify) {
      if (chunk.join(' ').length + n.length > 400) flush();
      chunk.push(n);
    }
    flush();
  }

  /** Respuesta a un ISON propio: quién de los preguntados está en línea. */
  private onIson(s: Session, reply: string): void {
    const asked = s.isonAsked.shift() ?? [];
    const on = new Set(reply.split(/\s+/).filter(Boolean).map(ircLower));
    const first = !s.presenceChecked;
    let changed = first;
    for (const n of asked) {
      // La primera comprobación solo anuncia a quien está en línea.
      if (this.setPresence(s, n, on.has(ircLower(n)), !first || on.has(ircLower(n)))) changed = true;
    }
    s.presenceChecked = true;
    if (changed) this.ui({ type: 'session', ...this.sessionInfo(s) });
  }

  /** Añade un nick a la lista de avisos (con una nota opcional) y lo vigila en todas las redes conectadas. */
  addNotify(nick: string, note = ''): void {
    nick = nick.trim();
    if (!nick || /[\s,]/.test(nick)) return;
    const has = this.settings.notify.some((n) => ircLower(n) === ircLower(nick));
    const notes = { ...(this.settings.notifyNotes ?? {}) };
    if (note.trim()) notes[ircLower(nick)] = note.trim();
    this.updateSettings({ notify: has ? this.settings.notify : [...this.settings.notify, nick], notifyNotes: notes });
    if (has) return;
    for (const s of this.sessions.values()) {
      if (s.state !== 'connected') continue;
      if (s.client.isupport.MONITOR !== undefined) s.client.send(`MONITOR + ${nick}`);
      else this.pollIson(s);
    }
  }

  /** Quita un nick de la lista de avisos y deja de vigilarlo. */
  removeNotify(nick: string): void {
    const k = ircLower(nick);
    const notes = { ...(this.settings.notifyNotes ?? {}) };
    delete notes[k];
    this.updateSettings({ notify: this.settings.notify.filter((n) => ircLower(n) !== k), notifyNotes: notes });
    for (const s of this.sessions.values()) {
      if (s.state === 'connected' && s.client.isupport.MONITOR !== undefined) s.client.send(`MONITOR - ${nick}`);
      if (s.presence.delete(k)) this.ui({ type: 'session', ...this.sessionInfo(s) });
    }
  }

  /** Cambia la nota de un nick de la lista de avisos. */
  setNotifyNote(nick: string, note: string): void {
    const notes = { ...(this.settings.notifyNotes ?? {}) };
    if (note.trim()) notes[ircLower(nick)] = note.trim();
    else delete notes[ircLower(nick)];
    this.updateSettings({ notifyNotes: notes });
  }

  /** Bots y menús de servicios de una conexión: los personalizados para la red o los del perfil detectado. */
  serviceProfile(s: Session): ServiceProfile {
    const custom = this.settings.services ?? {};
    return custom[serviceKey(s.cfg.name || s.cfg.host)] ?? custom[serviceKey(s.client.isupport.NETWORK ?? '')]
      ?? presetById(this.sessionInfo(s).services ?? 'anope');
  }

  setActive(sid: string, buffer: string): void {
    this.active = { sid, buffer };
  }

  /** Escribe una línea en una ventana. `batch` es el lote de historial en el que llegó (0 si pasa ahora). */
  private line(sid: string, buffer: string, kind: LineKind, text: string, extra: Partial<Line> = {}, batch = 0): void {
    const line: Line = { time: Date.now(), kind, text, ...extra };
    const s = this.sessions.get(sid);
    const b = s?.buffers.get(ircLower(buffer));
    if (b && this.repeated(b, line, batch)) return;
    this.ui({ type: 'line', sid, buffer, line });
    if (!s || buffer === STATUS || line.history) return;
    const plain = stripFormatting(text);
    let out: string;
    switch (kind) {
      case 'msg': out = `<${line.prefix ?? ''}${line.nick}> ${plain}`; break;
      case 'action': out = `* ${line.nick} ${plain}`; break;
      case 'notice': out = `-${line.nick}- ${plain}`; break;
      default: out = `* ${plain}${line.detail ? ` [${line.detail}]` : ''}`;
    }
    this.logger.append(s.cfg.name || s.cfg.host, buffer, out, new Date(line.time));
  }

  /**
   * Apunta la línea entre las escritas en su ventana y dice si sobra: solo sobra la que viene del historial y
   * ya estaba. Se reconoce por su identificador (msgid) y, cuando ella o la escrita no lo tienen, por ser del
   * mismo tipo, apodo y texto con un par de segundos de margen en la hora. Dos líneas iguales de un mismo lote
   * son dos cosas distintas (alguien que repite «jaja»), y cada línea escrita explica una sola repetición por
   * lote, para no tragarse una igual que llegó mientras no estabas. Lo que pasa ahora nunca sobra.
   */
  private repeated(b: Buffer, line: Line, batch: number): boolean {
    const msgid = line.msgid ?? '';
    const nick = line.nick ?? '';
    if (line.history) {
      if (msgid && b.msgids.has(msgid)) return true;
      let same: Shown | undefined;
      for (const o of b.shown) {
        if (o.batch === batch || o.matched === batch || (msgid && o.msgid) || o.kind !== line.kind || o.nick !== nick || o.text !== line.text) continue;
        const apart = Math.abs(o.time - line.time);
        if (apart < REPEAT_WINDOW && (!same || apart < Math.abs(same.time - line.time))) same = o;
      }
      if (same) {
        same.matched = batch;
        return true;
      }
    }
    b.shown.push({ kind: line.kind, nick, text: line.text, time: line.time, msgid, batch, matched: 0 });
    if (msgid) b.msgids.add(msgid);
    if (b.shown.length > SHOWN_MAX) for (const old of b.shown.splice(0, b.shown.length - SHOWN_MAX)) if (old.msgid) b.msgids.delete(old.msgid);
    return false;
  }

  private forgetShown(b: Buffer | undefined): void {
    if (!b) return;
    b.shown = [];
    b.msgids.clear();
  }

  /** ¿Ha hablado este nick en el canal hace poco? Para un suceso antiguo: ¿había hablado poco antes de ese momento (`at`)? */
  private talker(s: Session, channel: string, nick: string, at?: number): boolean {
    const t = s.spoke.get(ircLower(channel))?.get(ircLower(nick));
    if (t === undefined) return false;
    return at === undefined ? Date.now() - t < TALKER_WINDOW : at >= t && at - t < TALKER_WINDOW;
  }

  private note(sid: string, buffer: string, text: string): void {
    this.line(sid, buffer, 'info', text);
  }

  private error(sid: string, buffer: string, text: string): void {
    this.line(sid, buffer, 'error', text);
  }

  private ensureBuffer(s: Session, name: string, type: BufferType): Buffer {
    const key = ircLower(name);
    let b = s.buffers.get(key);
    if (!b) {
      b = { name, type, shown: [], msgids: new Set() };
      s.buffers.set(key, b);
      this.ui({ type: 'buffer:add', sid: s.sid, buffer: name, bufferType: type });
    }
    return b;
  }

  private removeBuffer(s: Session, name: string): void {
    const b = s.buffers.get(ircLower(name));
    if (!b || b.type === 'status') return;
    s.buffers.delete(ircLower(name));
    s.lastBan.delete(ircLower(name));
    s.bans.delete(ircLower(name));
    this.ui({ type: 'buffer:remove', sid: s.sid, buffer: b.name });
    if (this.active.sid === s.sid && ircLower(this.active.buffer) === ircLower(name)) this.active = { sid: s.sid, buffer: STATUS };
  }

  private nickList(s: Session, chan: string): NickEntry[] {
    const ch = s.client.channel(chan);
    if (!ch) return [];
    const order = '~&@%+';
    const rank = (p: string) => (p ? (order.indexOf(p[0]) === -1 ? 9 : order.indexOf(p[0])) : 10);
    return [...ch.users.values()]
      .map((u) => ({ nick: u.nick, prefix: u.prefix }))
      .sort((a, b) => rank(a.prefix) - rank(b.prefix) || a.nick.toLowerCase().localeCompare(b.nick.toLowerCase()));
  }

  private emitNicks(s: Session, chan: string): void {
    this.ui({ type: 'nicks', sid: s.sid, buffer: chan, nicks: this.nickList(s, chan) });
  }

  /** ¿Está ignorado este remitente? Se compara el nick y la máscara completa nick!usuario@host. */
  private ignored(nick: string, hostmask: string): boolean {
    const full = `${nick}!${hostmask || '*@*'}`;
    return this.settings.ignore.some((m) => (/[!@]/.test(m) ? wildMatch(m, full) : wildMatch(m, nick)));
  }

  /**
   * Protección personal: cuenta lo que envía un nick y, si supera el límite en la ventana de tiempo,
   * lo ignora durante dos minutos. Devuelve true si el mensaje debe descartarse.
   */
  private flooding(s: Session, nick: string, kind: 'ctcp' | 'msg'): boolean {
    const k = ircLower(nick);
    const now = Date.now();
    if ((s.tempIgnore.get(k) ?? 0) > now) return true;
    if (!this.settings.floodProtect) return false;
    const [limit, windowMs] = kind === 'ctcp' ? [4, 10000] : [8, 6000];
    const key = `${kind}:${k}`;
    const times = (s.flood.get(key) ?? []).filter((t) => now - t < windowMs);
    times.push(now);
    s.flood.set(key, times);
    if (s.flood.size > 500) s.flood.clear();
    if (times.length < limit) return false;
    s.tempIgnore.set(k, now + 120000);
    s.flood.delete(key);
    this.line(s.sid, STATUS, 'error', `Protección: ${nick} está inundando con ${kind === 'ctcp' ? 'peticiones CTCP' : 'mensajes privados'}; se le ignora durante 2 minutos.`);
    return true;
  }

  private setAway(s: Session, message: string): void {
    const c = s.client;
    const prevNick = this.settings.awayNickSuffix && !c.nick.endsWith(this.settings.awayNickSuffix) ? c.nick : undefined;
    s.away = { message, since: Date.now(), log: [], replied: new Map(), prevNick };
    c.send(`AWAY :${message}`);
    if (prevNick) c.setNick(prevNick + this.settings.awayNickSuffix);
    this.note(s.sid, this.active.sid === s.sid ? this.active.buffer : STATUS, `Ahora estás ausente: ${message}`);
    this.ui({ type: 'session', ...this.sessionInfo(s) });
  }

  private setBack(s: Session): void {
    const away = s.away;
    s.away = undefined;
    s.client.send('AWAY');
    if (away?.prevNick) s.client.setNick(away.prevNick);
    const where = this.active.sid === s.sid ? this.active.buffer : STATUS;
    if (away) {
      const mins = Math.max(1, Math.round((Date.now() - away.since) / 60000));
      this.note(s.sid, where, `Has vuelto tras ${mins} min. ${away.log.length ? `Mientras tanto te escribieron ${away.log.length === 1 ? 'una vez' : `${away.log.length} veces`}:` : 'Nadie te escribió mientras tanto.'}`);
      for (const l of away.log) this.line(s.sid, where, 'info', l);
    }
    this.ui({ type: 'session', ...this.sessionInfo(s) });
  }

  // --------------------------------------------------------- conexiones

  connect(cfg: NetworkConfig): string {
    const sid = 's' + this.nextSid++;
    const s: Session = {
      sid, cfg, client: this.makeClient(cfg), buffers: new Map(), state: 'connecting', reconnects: 0, reconnectTimer: null,
      flood: new Map(), tempIgnore: new Map(), spoke: new Map(), hosts: new Map(), modeLists: new Map(), modeQuery: new Set(), createdQuery: new Set(),
      lastBan: new Map(), bans: new Map(), pendingUserhost: new Set(),
      presence: new Map(), presenceChecked: false, isonAsked: [],
    };
    this.sessions.set(sid, s);
    this.ui({ type: 'session', ...this.sessionInfo(s) });
    this.ensureBuffer(s, STATUS, 'status');
    this.ui({ type: 'activate', sid, buffer: STATUS });
    this.active = { sid, buffer: STATUS };
    this.wire(s);
    this.note(sid, STATUS, `Conectando a ${cfg.host}:${cfg.port}${cfg.tls ? ' (TLS)' : ''}…`);
    this.certNote(s);
    s.client.connect();
    return sid;
  }

  private makeClient(cfg: NetworkConfig): IrcClient {
    // El certificado de la red se presenta siempre que la conexión sea cifrada; con qué fin lo decide el servidor.
    const id = cfg.tls ? this.identityOf(cfg.cert) : null;
    const external = !!(id && cfg.saslExternal);
    const plain = !!(cfg.saslAccount && cfg.saslPassword);
    return new IrcClient({
      host: cfg.host,
      port: cfg.port,
      tls: cfg.tls,
      rejectUnauthorized: !cfg.allowInvalidCert,
      nick: cfg.nick || this.settings.nick,
      username: cfg.username || this.settings.username,
      realname: cfg.realname || this.settings.realname,
      password: cfg.password || undefined,
      clientCert: id ?? undefined,
      sasl: external || plain ? { account: cfg.saslAccount, password: cfg.saslPassword, external } : undefined,
      autojoin: cfg.autojoin,
      version: this.version,
    });
  }

  /** Avisa si la red tiene un certificado que no se va a presentar, para que se entienda lo que el servidor diga después. */
  private certNote(s: Session): void {
    if (!s.cfg.cert) return;
    if (!s.cfg.tls) this.error(s.sid, STATUS, 'Esta red tiene un certificado, pero solo se presenta en conexiones seguras: activa TLS en los datos de la red.');
    else if (!this.identityOf(s.cfg.cert)) this.error(s.sid, STATUS, 'El certificado de esta red no se puede usar (ya no está guardado o su clave no se puede abrir): se conecta sin él.');
  }

  /**
   * Pide el estado de operador de red. Si los datos son los guardados en la red, `stored` permite recordar un
   * rechazo y no volver a pedirlo en cada reconexión: cada intento fallido queda anotado en el servidor.
   */
  private sendOper(s: Session, name: string, password: string, auto: boolean, stored: boolean): void {
    const ask = { at: Date.now(), auto, key: stored ? operKey(s.cfg) : '', said: [] as string[] };
    const c = s.client;
    s.operAsked = ask;
    c.send(formatMessage('OPER', password ? [name, password] : [name]));
    // UnrealIRCd rechaza algunas peticiones solo con un aviso, sin número de error (la clase de operador está mal
    // puesta en el servidor, la conexión no es segura…): si no llega otra respuesta, se cuenta lo que haya dicho.
    setTimeout(() => {
      if (s.operAsked !== ask || this.sessions.get(s.sid) !== s || s.client !== c || !c.registered) return;
      s.operAsked = undefined;
      if (c.userModes.includes('o')) return;
      const said = (ask.said[0] ?? '').replace(/^[*\s]+/, '').replace(/[.\s]+$/, '');
      // Sin una palabra del servidor no se sabe si es un no o un retraso: eso no se recuerda como rechazo.
      if (said && ask.key && !(s.operGranted?.client === c && s.operGranted.key === ask.key)) s.operRejected = ask.key;
      const again = said && ask.auto ? ' No se volverá a pedir al conectar hasta que cambies esos datos o escribas /oper.' : '';
      const here = this.active.sid === s.sid && s.buffers.has(ircLower(this.active.buffer)) ? this.active.buffer : STATUS;
      this.error(s.sid, s.buffers.get(ircLower(here))?.name ?? STATUS, said ? `El servidor no te ha dado el estado de operador. Ha dicho: «${said}».${again}` : 'El servidor no ha contestado a tu petición de operador.');
    }, this.operSilence).unref();
  }

  /**
   * Al terminar de entrar en una red con datos de operador se pide el estado, salvo que el servidor ya lo haya
   * dado él solo al ver el certificado (Ergo con `auto`, UnrealIRCd con `auto-login`) o que ya haya rechazado
   * estos mismos datos.
   */
  private autoOper(s: Session): void {
    const c = s.client;
    if (!s.cfg.operName || s.cfg.operAuto === false || s.operRejected === operKey(s.cfg)) return;
    setTimeout(() => {
      if (this.sessions.get(s.sid) !== s || s.client !== c || !c.registered || c.userModes.includes('o')) return;
      this.sendOper(s, s.cfg.operName!, s.cfg.operPassword ?? '', true, true);
    }, OPER_DELAY).unref();
  }

  /** La respuesta del servidor a un /OPER: apunta lo que significa y devuelve cómo contarlo (o null si no lo es). */
  private operReply(s: Session, msg: IrcMessage): NumericView | null {
    const asked = s.operAsked && Date.now() - s.operAsked.at < OPER_REPLY_WINDOW ? s.operAsked : undefined;
    if (msg.command === '381') {
      if (asked?.key) s.operGranted = { client: s.client, key: asked.key };
      s.operAsked = undefined;
      s.operRejected = undefined;
      return { where: asked && !asked.auto ? 'active' : 'status', text: 'Ya eres operador de esta red.', kind: 'info' };
    }
    // 491: no hay operador con ese nombre para ti. 464: contraseña (o certificado) incorrectos; también lo usa
    // el servidor para su propia contraseña de entrada, así que solo cuenta si se acaba de pedir.
    if (msg.command !== '491' && !(msg.command === '464' && asked)) return null;
    s.operAsked = undefined;
    // Con estos mismos datos ya lo ha dado en esta conexión: no están mal. Hay servidores que hacen esperar
    // entre un OPER y el siguiente (Ergo contesta «You must wait…»), y eso no es un rechazo que recordar.
    const worked = !!asked?.key && s.operGranted?.client === s.client && s.operGranted.key === asked.key;
    if (asked?.key && !worked) s.operRejected = asked.key;
    const said = (msg.params[msg.params.length - 1] ?? '').replace(/[.\s]+$/, '');
    const check = worked
      ? 'Con estos mismos datos te lo ha dado hace un momento: espera un poco y vuelve a pedirlo.'
      : s.cfg.tls && s.cfg.cert
        ? 'Comprueba con quien administra la red tu nombre de operador y que la huella de tu certificado es la que tiene dada de alta.'
        : 'Comprueba el nombre y la contraseña de operador.';
    const again = asked?.auto ? ' No se volverá a pedir al conectar hasta que cambies esos datos o escribas /oper.' : '';
    return { where: 'active', kind: 'error', text: `El servidor no te ha dado el estado de operador${said ? ` (${said})` : ''}. ${check}${again}` };
  }

  /**
   * El servidor no da todavía la lista de canales («debes llevar conectado al menos 60 segundos…»). Si dice
   * cuánto hay que llevar, se espera lo que falte y se vuelve a pedir, una sola vez (y devuelve true: ya está
   * contado); si no, se da por rechazada.
   */
  private listRefused(s: Session, said: string): boolean {
    const need = Number(/\d+/.exec(said)?.[0] ?? 0);
    const c = s.client;
    // `null` es que ya se ha repetido una vez por esta petición: no se insiste.
    if (need > 0 && need <= LIST_WAIT_MAX && s.listRetry === undefined) {
      const here = s.registeredAt ? (Date.now() - s.registeredAt) / 1000 : 0;
      const left = Math.max(1, Math.ceil(need - here) + 1);
      this.ui({ type: 'chanlist:wait', sid: s.sid, seconds: left, need });
      this.note(s.sid, STATUS, `Esta red no da la lista de canales hasta llevar ${need} s conectado: se pedirá sola dentro de ${left} s.`);
      s.listRetry = setTimeout(() => {
        s.listRetry = null;
        if (this.sessions.get(s.sid) === s && s.client === c && c.registered && s.listing) c.send(s.listArgs ? `LIST ${s.listArgs}` : 'LIST');
      }, left * 1000);
      s.listRetry.unref();
      return true;
    }
    s.listing = false;
    s.chanlist = undefined;
    this.ui({ type: 'chanlist:error', sid: s.sid, text: said || 'El servidor ha rechazado la petición' });
    return false;
  }

  private reconnect(s: Session): void {
    if (s.reconnectTimer) clearTimeout(s.reconnectTimer);
    s.reconnectTimer = null;
    s.client.removeAllListeners();
    // Al reconectar se vuelve a entrar en los canales que estaban abiertos.
    const open = [...s.buffers.values()].filter((b) => b.type === 'channel').map((b) => b.name);
    const autojoin = [...new Set([...(s.cfg.autojoin ?? []), ...open].map((c) => c.trim()).filter(Boolean))];
    s.client = this.makeClient({ ...s.cfg, autojoin });
    s.state = 'connecting';
    this.ui({ type: 'session', ...this.sessionInfo(s) });
    this.wire(s);
    this.note(s.sid, STATUS, `Conectando a ${s.cfg.host}:${s.cfg.port}…`);
    this.certNote(s);
    s.client.connect();
  }

  closeSession(sid: string): void {
    const s = this.sessions.get(sid);
    if (!s) return;
    if (s.reconnectTimer) clearTimeout(s.reconnectTimer);
    s.client.disconnect(this.settings.quitMessage);
    s.client.removeAllListeners();
    s.client.on('error', () => undefined);
    this.sessions.delete(sid);
    this.ui({ type: 'session:remove', sid });
    if (this.active.sid === sid) this.active = { sid: LOCAL, buffer: STATUS };
  }

  shutdown(): void {
    for (const s of this.sessions.values()) {
      if (s.reconnectTimer) clearTimeout(s.reconnectTimer);
      s.client.disconnect(this.settings.quitMessage);
    }
    this.engine.dispose();
    if (this.varsTimer) {
      clearTimeout(this.varsTimer);
      this.saveVars();
    }
  }

  private wire(s: Session): void {
    const c = s.client;
    const sid = s.sid;
    const base = (extra: Partial<MslContext> & { text?: string; isMe?: boolean }) => ({ cid: sid, ...extra });
    // La hora y el identificador que el servidor pone a cada suceso: así, cuando el historial lo vuelva a contar,
    // se reconoce que es el mismo y no se repite.
    const stamp = (e: { time: Date; msgid?: string }): Pick<Line, 'time' | 'msgid'> => ({ time: e.time.getTime(), msgid: e.msgid || undefined });
    const modeText = (nick: string, modes: string, args: string[]): string =>
      describeModes(nick, modes, args, { isMe: (n) => c.isMe(n), groups: c.chanModeGroups(), prefixModes: parsePrefix(c.isupport.PREFIX).modes });

    c.on('error', (err: Error) => this.error(sid, STATUS, `Error de conexión: ${err.message}`));
    c.on('servererror', (text: string) => this.error(sid, STATUS, `El servidor cerró la conexión: ${text}`));
    c.on('sasl', (ok: boolean, text: string, mech: SaslMech = 'PLAIN', failed: SaslMech[] = []) => {
      // Para que el servidor reconozca el certificado hay que darlo de alta una vez en la cuenta.
      const enroll = `Para darlo de alta, inicia sesión con tu contraseña y escribe: /msg NickServ CERT ADD ${s.cfg.cert ?? ''}`.trim();
      if (ok) {
        if (mech === 'PLAIN' && failed.includes('EXTERNAL')) this.note(sid, STATUS, `Esta red aún no conoce tu certificado: se ha iniciado sesión con la contraseña. ${enroll}`);
        this.note(sid, STATUS, mech === 'EXTERNAL' ? 'Autenticación con tu certificado correcta' : 'Autenticación SASL correcta');
      } else if (!text) {
        this.error(sid, STATUS, mech === 'EXTERNAL' ? 'Este servidor no admite iniciar sesión con certificado.' : 'Este servidor no admite iniciar sesión con contraseña (SASL PLAIN).');
      } else if (mech === 'EXTERNAL') {
        this.error(sid, STATUS, `El servidor no ha reconocido tu certificado para iniciar sesión: ${text}. ${enroll}`);
      } else this.error(sid, STATUS, `Falló la autenticación SASL: ${text}`);
    });
    c.on('loggedin', (account: string) => {
      this.note(sid, STATUS, `Sesión iniciada como ${account}`);
      // Tras /register, la cuenta se guarda en la red para identificarse sola (SASL) en adelante.
      const pending = s.pendingRegistration;
      s.pendingRegistration = undefined;
      if (!pending || Date.now() - pending.at > 120000) return;
      s.cfg = { ...s.cfg, saslAccount: account || c.nick, saslPassword: pending.password };
      if (this.networks.some((n) => n.name === s.cfg.name)) {
        this.saveNetwork(s.cfg);
        this.note(sid, STATUS, 'Cuenta registrada. Se ha guardado en esta red para identificarte automáticamente.');
      } else this.note(sid, STATUS, 'Cuenta registrada. Guarda esta red desde «Conectar» para identificarte automáticamente.');
    });
    c.on('lag', () => this.ui({ type: 'session', ...this.sessionInfo(s) }));
    c.on('umode', () => this.ui({ type: 'session', ...this.sessionInfo(s) }));
    c.on('registered', () => {
      s.state = 'connected';
      s.reconnects = 0;
      s.registeredAt = Date.now();
      // Una red sin cuentas (o sin entrar en ellas al conectar): que no parezca que el certificado ha fallado.
      if (c.wantsExternal && !c.availableCaps.has('sasl')) this.note(sid, STATUS, 'Esta red no ofrece iniciar sesión al conectar: tu certificado se presenta igualmente, pero no hay cuenta en la que entrar con él.');
      this.ui({ type: 'session', ...this.sessionInfo(s) });
      this.engine.fire('CONNECT', base({ nick: c.nick, isMe: true }));
      for (const line of s.cfg.perform ?? []) {
        const cmd = line.trim();
        if (cmd) this.engine.execLine(cmd.startsWith('/') ? cmd : '/' + cmd, this.ctxFor(sid, STATUS), cmd.startsWith('//'));
      }
    });
    c.on('close', ({ wasConnected, byUser }: { wasConnected: boolean; byUser: boolean }) => {
      if (!this.sessions.has(sid)) return;
      s.state = 'disconnected';
      // Una lista de canales a medias ya no va a llegar: que su ventana no se quede esperando.
      if (s.listRetry) clearTimeout(s.listRetry);
      s.listRetry = undefined;
      if (s.listing) {
        s.listing = false;
        s.chanlist = undefined;
        this.ui({ type: 'chanlist:error', sid, text: 'se ha cortado la conexión' });
      }
      s.presence.clear();
      s.presenceChecked = false;
      s.isonAsked = [];
      this.ui({ type: 'session', ...this.sessionInfo(s) });
      for (const b of s.buffers.values()) {
        this.note(sid, b.name, 'Desconectado');
        if (b.type === 'channel') this.ui({ type: 'nicks', sid, buffer: b.name, nicks: [] });
      }
      if (wasConnected) this.engine.fire('DISCONNECT', base({ nick: c.nick, isMe: true }));
      if (!byUser && s.reconnects < 8) {
        const delay = Math.min(120, 5 * 2 ** s.reconnects);
        s.reconnects++;
        this.note(sid, STATUS, `Reintentando en ${delay} s…`);
        s.reconnectTimer = setTimeout(() => this.reconnect(s), delay * 1000);
        s.reconnectTimer.unref();
      }
    });

    c.on('numeric', (msg: IrcMessage) => {
      const text = msg.params.slice(1).join(' ');
      // Lista de canales (/list): se reúne y se entrega entera a la interfaz.
      if (msg.command === '321') {
        s.chanlist = [];
        return;
      }
      // Algunos servidores no envían el 321 de inicio: la lista empieza con el primer 322.
      if (msg.command === '322' && !s.chanlist) s.chanlist = [];
      if (msg.command === '322' && s.chanlist) {
        if (s.chanlist.length < 20000) s.chanlist.push({ name: msg.params[1] ?? '', users: Number(msg.params[2]) || 0, topic: msg.params[3] ?? '' });
        if (s.chanlist.length % 250 === 0) this.ui({ type: 'chanlist:progress', sid, count: s.chanlist.length });
        return;
      }
      // El servidor rechaza o corta el /list (p. ej. Libera: «usado hace poco, espera»).
      if (s.listing && (msg.command === '263' || msg.command === '416' || msg.command === '481')) {
        s.listing = false;
        s.chanlist = undefined;
        this.ui({ type: 'chanlist:error', sid, text: msg.params[msg.params.length - 1] ?? 'El servidor ha rechazado la petición' });
      }
      // UnrealIRCd, tal como viene, no da la lista a quien acaba de llegar, y lo dice como si no conociera la orden.
      if (s.listing && msg.command === '421' && /^list$/i.test(msg.params[1] ?? '') && this.listRefused(s, msg.params[msg.params.length - 1] ?? '')) return;
      if (msg.command === '323') s.listing = false;
      if (msg.command === '323' && s.chanlist) {
        this.ui({ type: 'chanlist', sid, channels: s.chanlist.sort((a, b) => b.users - a.users) });
        this.note(sid, STATUS, `Lista de canales recibida: ${s.chanlist.length}`);
        s.chanlist = undefined;
        return;
      }
      // Listas de modos pedidas desde la ventana del canal: se entregan a la ventana y no se escriben.
      const ml = MODE_LIST_NUMERICS[msg.command];
      if (ml) {
        const q = msg.command === '728' || msg.command === '729' ? 1 : 0;
        const chan = msg.params[1] ?? '';
        const k = `${ircLower(chan)} ${ml.mode}`;
        const list = s.modeLists.get(k);
        if (list) {
          if (!ml.end) {
            const at = Number(msg.params[4 + q]) || 0;
            if (list.length < 5000) list.push({ mask: msg.params[2 + q] ?? '', by: (msg.params[3 + q] ?? '').split('!')[0], at: at * 1000 });
          } else {
            s.modeLists.delete(k);
            if (ml.mode === 'b') s.bans.set(ircLower(chan), new Set(list.map((x) => x.mask)));
            this.ui({ type: 'modelist', sid, channel: chan, mode: ml.mode, entries: list });
          }
          return;
        }
      }
      if (msg.command === '482' || msg.command === '472') {
        const chan = msg.params[1] ?? '';
        for (const k of [...s.modeLists.keys()]) {
          if (msg.command === '482' ? k.startsWith(ircLower(chan) + ' ') : k.endsWith(' ' + chan)) {
            s.modeLists.delete(k);
            const [c0, mode] = k.split(' ');
            this.ui({ type: 'modelist', sid, channel: msg.command === '482' ? chan : c0!, mode: mode!, entries: [], error: msg.params[msg.params.length - 1] });
          }
        }
      }
      if (msg.command === '324') {
        const chan = msg.params[1] ?? '';
        this.ui({ type: 'chanmodes', sid, channel: chan, modes: Object.fromEntries(c.channel(chan)?.modes ?? []) });
        if (s.modeQuery.delete(ircLower(chan))) {
          s.createdQuery.add(ircLower(chan)); // y el 329 (fecha de creación) que suele seguirle
          return;
        }
      }
      if (msg.command === '329' && s.createdQuery.delete(ircLower(msg.params[1] ?? ''))) return;
      if (msg.command === '311' && msg.params[1]) s.hosts.set(ircLower(msg.params[1]), `${msg.params[2]}@${msg.params[3]}`);
      // USERHOST pedido para el menú de un nick: «nick*=+usuario@máquina …». No se escribe.
      if (msg.command === '302' && s.pendingUserhost.size) {
        let mine = false;
        for (const entry of (msg.params[1] ?? '').split(' ')) {
          const m = /^([^*=]+)\*?=[+-](.+@.+)$/.exec(entry);
          if (!m) continue;
          s.hosts.set(ircLower(m[1]), m[2]);
          mine = s.pendingUserhost.delete(ircLower(m[1])) || mine;
        }
        if (mine) return;
      }
      // Avisos de amigos (MONITOR): 730 en línea, 731 desconectado.
      if (msg.command === '730' || msg.command === '731') {
        const first = !s.presenceChecked;
        for (const entry of (msg.params[1] ?? '').split(',')) {
          const nick = entry.split('!')[0];
          // Tras el MONITOR + inicial, el servidor dice quién está y quién no: solo se anuncia a quien está.
          if (nick) this.setPresence(s, nick, msg.command === '730', msg.command === '730' || !first);
        }
        s.presenceChecked = true;
        this.ui({ type: 'session', ...this.sessionInfo(s) });
        return;
      }
      if (msg.command === '734') {
        this.error(sid, STATUS, `La lista de avisos supera el máximo de este servidor (${msg.params[1] ?? '?'}): no se vigila a ${msg.params[2] ?? 'todos'}`);
        return;
      }
      if (msg.command === '732' || msg.command === '733') return;
      // Respuesta a un ISON de la lista de avisos: no se escribe.
      if (msg.command === '303' && s.isonAsked.length) {
        this.onIson(s, msg.params[1] ?? '');
        return;
      }
      if (msg.command === '004' || msg.command === '005') this.ui({ type: 'session', ...this.sessionInfo(s) });
      if ((msg.command === '376' || msg.command === '422') && this.settings.notify.length) {
        if (c.isupport.MONITOR !== undefined) c.send(`MONITOR + ${this.settings.notify.join(',')}`);
        else this.pollIson(s);
      }
      if (msg.command === '376' || msg.command === '422') this.autoOper(s);
      const oper = this.operReply(s, msg);
      const r = this.engine.fire('RAW', base({ numeric: msg.command, rawmsg: msg.raw, text: msg.params.join(' ') }), true);
      const view = r.haltdef ? null : oper ?? describeNumeric(msg);
      if (view) {
        // WHOIS y similares a la ventana activa de esta conexión; datos de canal a su canal.
        const here = this.active.sid === sid && s.buffers.has(ircLower(this.active.buffer)) ? this.active.buffer : STATUS;
        const target = view.where === 'active' ? here : view.where === 'channel' && view.channel && s.buffers.has(ircLower(view.channel)) ? view.channel
          : view.kind === 'error' ? here : STATUS;
        this.line(sid, s.buffers.get(ircLower(target))?.name ?? STATUS, view.kind ?? 'server', view.text);
      } else if (!r.haltdef && !FOR_THE_PROGRAM.has(msg.command)) {
        const isError = /^[45]\d\d$/.test(msg.command);
        const target = isError && this.active.sid === sid ? this.active.buffer : STATUS;
        this.line(sid, s.buffers.has(ircLower(target)) ? target : STATUS, isError ? 'error' : 'server', text);
      }
      this.engine.fire('RAW', base({ numeric: msg.command, rawmsg: msg.raw, text: msg.params.join(' ') }));
    });

    c.on('message', (m: MessageEvent) => {
      const isChan = !!m.target && c.isChannel(m.target);
      const event = m.kind === 'action' ? 'ACTION' : m.kind === 'notice' ? 'NOTICE' : 'TEXT';
      const init = base({
        nick: m.from, chan: isChan ? m.target : undefined, target: isChan ? m.target : c.nick, address: m.hostmask,
        text: m.text, isMe: m.self,
      });
      if (m.hostmask && m.hostmask.includes('@') && !m.hostmask.startsWith('undefined')) s.hosts.set(ircLower(m.from), m.hostmask);
      if (!m.self && this.ignored(m.from, m.hostmask)) return;
      // Lo que diga el servidor mientras hay un /OPER sin contestar puede ser la respuesta (véase `sendOper`).
      if (m.kind === 'notice' && !isChan && !m.history && !m.hostmask.includes('@') && s.operAsked && s.operAsked.said.length < 4) s.operAsked.said.push(stripFormatting(m.text));
      // Lo que «HistServ» cuenta dentro del historial no lo ha dicho nadie: es una nota, no un mensaje (ni
      // cuenta como sin leer, ni es una mención aunque nombre tu apodo, ni llega a los scripts).
      if (isHistServ(m)) {
        const b = s.buffers.get(ircLower(m.historyOf || m.target));
        // Cada nota lleva, tras un «_», el identificador del suceso que cuenta: si ese suceso ya se vio en
        // directo no hace falta repetirlo en inglés. Tampoco se cuentan tus entradas, salidas y desconexiones.
        const msgid = m.tags.msgid ?? '';
        const told = msgid.includes('_') ? msgid.slice(msgid.indexOf('_') + 1) : '';
        const who = HISTSERV_COMING.exec(stripFormatting(m.text))?.[1];
        if (!b || (told && b.msgids.has(told)) || (who && c.isMe(who))) return;
        this.line(sid, b.name, 'info', m.text, { history: true, time: m.time.getTime(), msgid: m.tags.msgid }, m.historyBatch);
        return;
      }
      if (!m.self && !m.history && !isChan && m.kind !== 'notice' && this.flooding(s, m.from, 'msg')) return;
      if (!m.self && (s.tempIgnore.get(ircLower(m.from)) ?? 0) > Date.now()) return;
      const scripted = !m.self && !m.history;
      if (scripted && this.engine.fire(event, init, true).haltdef) return;

      // Órdenes a los bots de servicios (menús o /msg NickServ): como en mIRC, no abren un privado; el eco
      // «-> *ChanServ* OP #noia ana» sale en la ventana activa (sin la contraseña).
      if (m.self && !m.history && !isChan && m.target && !s.buffers.has(ircLower(m.target)) && isServiceBot(m.target, this.serviceProfile(s).bots)) {
        const here = this.active.sid === sid ? s.buffers.get(ircLower(this.active.buffer))?.name ?? STATUS : STATUS;
        const shown = maskServiceSecret(stripFormatting(m.text));
        this.line(sid, here, 'echo', m.kind === 'notice' ? `-> -${m.target}- ${shown}` : `-> *${m.target}* ${shown}`, { time: m.time.getTime() });
        return;
      }
      let buffer = STATUS;
      if (isChan) buffer = this.ensureBuffer(s, m.target, 'channel').name;
      else if (m.target && (m.kind !== 'notice' || s.buffers.has(ircLower(m.target)))) buffer = this.ensureBuffer(s, m.target, 'query').name;

      const kind: LineKind = m.kind === 'privmsg' ? 'msg' : m.kind;
      const mention = new RegExp(`(^|[^A-Za-z0-9_])${c.nick.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}($|[^A-Za-z0-9_])`, 'i');
      const highlight = !m.self && !m.history && m.kind !== 'notice' && (!isChan || mention.test(stripFormatting(m.text)));
      const prefix = isChan ? c.channel(m.target)?.users.get(ircLower(m.from))?.prefix[0] ?? '' : '';
      this.line(sid, buffer, kind, m.text, {
        nick: m.from, prefix, self: m.self, highlight, history: m.history, time: m.time.getTime(), msgid: m.tags.msgid,
      }, m.historyBatch);
      this.ui({ type: 'typing', sid, buffer, nick: m.from, state: 'done' });
      if (isChan && !m.self && m.kind !== 'notice') {
        const ch = ircLower(m.target);
        let map = s.spoke.get(ch);
        if (!map) s.spoke.set(ch, (map = new Map()));
        const at = Math.min(m.time.getTime(), Date.now());
        if (at > (map.get(ircLower(m.from)) ?? 0)) map.set(ircLower(m.from), at);
        if (map.size > 500) for (const [n, t] of map) if (Date.now() - t > TALKER_WINDOW) map.delete(n);
      }
      // Sistema de ausencia: se anota quién escribió y, si procede, se le avisa una vez cada diez minutos.
      if (s.away && highlight) {
        const t = new Date(m.time);
        const hhmm = `${String(t.getHours()).padStart(2, '0')}:${String(t.getMinutes()).padStart(2, '0')}`;
        if (s.away.log.length < 200) s.away.log.push(`[${hhmm}] <${m.from}${isChan ? ` en ${m.target}` : ''}> ${stripFormatting(m.text)}`);
        const last = s.away.replied.get(ircLower(m.from)) ?? 0;
        if (this.settings.awayAutoReply && Date.now() - last > 600000) {
          s.away.replied.set(ircLower(m.from), Date.now());
          c.send(`NOTICE ${m.from} :Estoy ausente: ${s.away.message}`);
        }
      }
      if (scripted) this.engine.fire(event, init);
    });

    c.on('join', (e: { nick: string; channel: string; hostmask: string; self: boolean; time: Date; msgid: string }) => {
      const init = base({ nick: e.nick, chan: e.channel, target: e.channel, address: e.hostmask, isMe: e.self });
      const b = this.ensureBuffer(s, e.channel, 'channel');
      if (e.hostmask && !e.hostmask.startsWith('undefined')) s.hosts.set(ircLower(e.nick), e.hostmask);
      if (e.self) {
        this.ui({ type: 'activate', sid, buffer: b.name });
        this.active = { sid, buffer: b.name };
        c.requestHistory(e.channel);
      }
      if (!this.engine.fire('JOIN', init, true).haltdef) {
        if (e.self) this.line(sid, b.name, 'join', `Has entrado en ${e.channel}`, { ...stamp(e), nick: e.nick });
        else this.line(sid, b.name, 'join', joinText(e.nick, e.channel), {
          ...stamp(e), nick: e.nick, noise: true, talker: this.talker(s, e.channel, e.nick), detail: e.hostmask,
        });
      }
      this.emitNicks(s, e.channel);
      this.engine.fire('JOIN', init);
    });

    c.on('part', (e: { nick: string; channel: string; reason: string; hostmask: string; self: boolean; time: Date; msgid: string }) => {
      const init = base({ nick: e.nick, chan: e.channel, target: e.channel, address: e.hostmask, text: e.reason, isMe: e.self });
      if (e.self) {
        this.removeBuffer(s, e.channel);
        s.spoke.delete(ircLower(e.channel));
      } else if (!this.engine.fire('PART', init, true).haltdef) {
        this.line(sid, e.channel, 'part', partText(e.nick, e.channel, e.reason), {
          ...stamp(e), nick: e.nick, noise: true, talker: this.talker(s, e.channel, e.nick), detail: e.hostmask,
        });
        this.emitNicks(s, e.channel);
      }
      this.engine.fire('PART', init);
    });

    c.on('kick', (e: { nick: string; channel: string; victim: string; reason: string; self: boolean; time: Date; msgid: string }) => {
      const init = base({ nick: e.nick, chan: e.channel, target: e.channel, knick: e.victim, text: e.reason, isMe: e.self });
      this.line(sid, e.channel, 'kick', kickText(e.victim, e.channel, e.nick, e.reason), { ...stamp(e), nick: e.nick, highlight: e.self });
      this.emitNicks(s, e.channel);
      this.engine.fire('KICK', init);
    });

    c.on('quit', (e: { nick: string; reason: string; channels: string[]; hostmask: string; time: Date; msgid: string }) => {
      const init = base({ nick: e.nick, address: e.hostmask, text: e.reason });
      const hide = this.engine.fire('QUIT', init, true).haltdef;
      for (const ch of e.channels) {
        if (!hide) this.line(sid, ch, 'quit', quitText(e.nick, e.reason), {
          ...stamp(e), nick: e.nick, noise: true, talker: this.talker(s, ch, e.nick), detail: e.hostmask,
        });
        this.emitNicks(s, ch);
      }
      if (!hide && s.buffers.has(ircLower(e.nick))) this.line(sid, e.nick, 'quit', quitText(e.nick, ''));
      this.engine.fire('QUIT', init);
    });

    c.on('nick', (e: { oldNick: string; newNick: string; channels: string[]; self: boolean; time: Date; msgid: string }) => {
      const text = nickText(e.oldNick, e.newNick, e.self);
      for (const ch of e.channels) {
        const map = s.spoke.get(ircLower(ch));
        const t = map?.get(ircLower(e.oldNick));
        if (map && t !== undefined) {
          map.delete(ircLower(e.oldNick));
          map.set(ircLower(e.newNick), t);
        }
        this.line(sid, ch, 'nick', text, { ...stamp(e), nick: e.newNick });
        this.emitNicks(s, ch);
      }
      if (e.self) {
        this.note(sid, STATUS, text);
        this.ui({ type: 'session', ...this.sessionInfo(s) });
      }
      const q = s.buffers.get(ircLower(e.oldNick));
      if (q && q.type === 'query' && !s.buffers.has(ircLower(e.newNick))) {
        this.removeBuffer(s, e.oldNick);
        this.ensureBuffer(s, e.newNick, 'query');
      }
      this.engine.fire('NICK', base({ nick: e.oldNick, newnick: e.newNick, isMe: e.self }));
    });

    c.on('topic', (e: { channel: string; topic: string; nick: string; initial: boolean; time: Date; msgid?: string }) => {
      if (!s.buffers.has(ircLower(e.channel))) return;
      this.ui({ type: 'topic', sid, buffer: e.channel, topic: e.topic });
      if (e.initial) {
        if (e.topic) this.line(sid, e.channel, 'topic', `Tema: ${e.topic}`);
      } else {
        this.line(sid, e.channel, 'topic', topicText(e.nick, e.topic), { ...stamp(e), nick: e.nick });
        this.engine.fire('TOPIC', base({ nick: e.nick, chan: e.channel, target: e.channel, text: e.topic }));
      }
    });

    c.on('mode', (e: { nick: string; target: string; modes: string; args: string[]; time: Date; msgid: string }) => {
      const raw = `${e.modes} ${e.args.join(' ')}`.trim();
      const text = c.isChannel(e.target)
        ? modeText(e.nick, e.modes, e.args)
        : c.isMe(e.target)
          ? `Tus modos de usuario: ${raw}${c.isMe(e.nick) ? '' : ` (los cambia ${e.nick})`}`
          : `${e.nick} cambia los modos de ${e.target}: ${raw}`;
      if (c.isChannel(e.target) && s.buffers.has(ircLower(e.target))) {
        this.trackBans(s, e.target, e.nick, e.modes, e.args);
        this.ui({ type: 'chanmodes', sid, channel: e.target, modes: Object.fromEntries(c.channel(e.target)?.modes ?? []) });
        this.line(sid, e.target, 'mode', text, { ...stamp(e), nick: e.nick });
        this.emitNicks(s, e.target);
        this.engine.fire('MODE', base({ nick: e.nick, chan: e.target, target: e.target, text: `${e.modes} ${e.args.join(' ')}`.trim() }));
      } else this.line(sid, STATUS, 'mode', text);
    });

    // Lo que el historial cuenta que pasó en un canal (con `draft/event-playback`): las mismas líneas que en
    // directo, pero como historial y sin tocar nada de ahora. Ni la lista de gente, ni el tema, ni los modos,
    // ni los scripts, ni los avisos: aquello ya pasó.
    c.on('past', (e: PastEvent) => {
      const b = s.buffers.get(ircLower(e.target));
      if (!b || b.type !== 'channel') return;
      const then = e.time.getTime();
      const old: Partial<Line> = { history: true, time: then, msgid: e.msgid || undefined, nick: e.nick };
      const noise: Partial<Line> = { ...old, noise: true, talker: this.talker(s, b.name, e.nick, then), detail: e.hostmask || undefined };
      // Tus entradas, salidas y desconexiones de otras veces no se cuentan: cada reconexión dejaría las suyas.
      if (e.self && (e.type === 'join' || e.type === 'part' || e.type === 'quit')) return;
      switch (e.type) {
        case 'join':
          this.line(sid, b.name, 'join', joinText(e.nick, b.name), noise, e.batch);
          break;
        case 'part':
          this.line(sid, b.name, 'part', partText(e.nick, b.name, e.reason), noise, e.batch);
          break;
        case 'quit':
          this.line(sid, b.name, 'quit', quitText(e.nick, e.reason), noise, e.batch);
          break;
        case 'kick':
          this.line(sid, b.name, 'kick', kickText(e.victim, b.name, e.nick, e.reason), old, e.batch);
          break;
        case 'nick':
          this.line(sid, b.name, 'nick', nickText(e.nick, e.newNick, e.self), { ...old, nick: e.newNick }, e.batch);
          break;
        case 'topic':
          this.line(sid, b.name, 'topic', topicText(e.nick, e.topic), old, e.batch);
          break;
        case 'mode':
          this.line(sid, b.name, 'mode', modeText(e.nick, e.modes, e.args), old, e.batch);
          break;
      }
    });

    c.on('names', (e: { channel: string }) => this.emitNicks(s, e.channel));
    c.on('typing', (e: { nick: string; target: string; state: string }) => this.ui({ type: 'typing', sid, buffer: e.target, nick: e.nick, state: e.state }));
    c.on('react', (e: { nick: string; target: string; emoji: string; msgid: string }) => this.ui({ type: 'react', sid, buffer: e.target, ...e }));
    c.on('invite', (e: { nick: string; channel: string }) => {
      if (!this.ignored(e.nick, '')) this.note(sid, STATUS, `${e.nick} te invita a ${e.channel}`);
    });
    c.on('ctcpreply', (e: { from: string; command: string; args: string }) => {
      let text = e.args;
      if (e.command === 'PING' && /^\d+$/.test(e.args)) text = `${((Date.now() - Number(e.args)) / 1000).toFixed(2)} s`;
      this.line(sid, this.active.sid === sid ? this.active.buffer : STATUS, 'ctcp', `[${e.from} respuesta ${e.command}] ${text}`);
    });
    c.on('ctcp', (e: { from: string; target: string; command: string; args: string; hostmask: string }) => {
      if (this.ignored(e.from, e.hostmask) || this.flooding(s, e.from, 'ctcp')) return;
      if (e.command === 'DCC') {
        this.onDccOffer(s, e.from, e.args);
        return;
      }
      const r = this.engine.fire('CTCP', base({ nick: e.from, address: e.hostmask, target: e.target, text: `${e.command} ${e.args}`.trim() }));
      if (!r.haltdef) this.line(sid, STATUS, 'ctcp', `[${e.from} CTCP ${e.command}] ${e.args}`.trim());
    });
  }

  // ------------------------------------------------------------ entrada

  private ctxFor(sid: string, buffer: string): MslContext {
    const s = this.sessions.get(sid);
    const isChan = !!s && s.buffers.get(ircLower(buffer))?.type === 'channel';
    return newContext({
      cid: s ? sid : null, chan: isChan ? buffer : undefined, target: buffer === STATUS ? undefined : buffer,
      nick: s?.client.nick ?? this.settings.nick,
    });
  }

  /** Procesa lo que el usuario escribe en un búfer. */
  input(sid: string, buffer: string, text: string): void {
    this.active = { sid, buffer };
    for (const line of text.split(/\r?\n/)) {
      if (!line.trim()) continue;
      const ctx = this.ctxFor(sid, buffer);
      if (line.startsWith('/')) {
        this.engine.execLine(line, ctx, line.startsWith('//'));
        continue;
      }
      const init = { cid: ctx.cid, chan: ctx.chan, target: ctx.target, nick: ctx.nick, text: line, isMe: true };
      if (this.engine.fire('INPUT', init).haltdef) continue;
      if (buffer.startsWith('@')) continue; // ventana personalizada: solo la atienden los scripts (on INPUT)
      this.sayTo(sid, buffer, line);
    }
  }

  private sayTo(sid: string, buffer: string, text: string): void {
    const s = this.sessions.get(sid);
    if (!s || buffer === STATUS) {
      this.error(sid, STATUS, 'Esta ventana no es un canal ni una conversación. Usa /join #canal o /msg nick texto.');
      return;
    }
    if (buffer.startsWith('=')) {
      const d = [...this.dccs.values()].find((x) => x.chat && x.info.sid === sid && ircLower('=' + x.info.nick) === ircLower(buffer));
      if (d?.chat?.write(text)) this.line(sid, buffer, 'msg', text, { nick: s.client.nick, self: true });
      else this.error(sid, buffer, 'El chat DCC no está conectado');
      return;
    }
    if (!s.client.registered) {
      this.error(sid, buffer, 'No estás conectado');
      return;
    }
    s.client.say(buffer, text);
  }

  typing(sid: string, buffer: string, state: 'active' | 'paused' | 'done'): void {
    const s = this.sessions.get(sid);
    if (s && this.settings.sendTyping && buffer !== STATUS && !buffer.startsWith('=') && s.client.registered) s.client.typing(buffer, state);
  }

  private closeWindow(name: string): boolean {
    const real = this.windows.get(name.toLowerCase());
    if (!real) return false;
    this.windows.delete(name.toLowerCase());
    this.ui({ type: 'buffer:remove', sid: LOCAL, buffer: real });
    if (this.active.sid === LOCAL && this.active.buffer.toLowerCase() === name.toLowerCase()) this.active = { sid: LOCAL, buffer: STATUS };
    return true;
  }

  /** Estado de un canal para la ventana de modos y tema; pide además los modos actuales al servidor. */
  channelInfo(sid: string, channel: string): ChannelInfo | null {
    const s = this.sessions.get(sid);
    const ch = s?.client.channel(channel);
    if (!s || !ch || !s.client.connected) return null;
    const g = s.client.chanModeGroups();
    s.modeQuery.add(ircLower(channel));
    s.client.send(`MODE ${ch.name}`);
    return {
      channel: ch.name, topic: ch.topic, modes: Object.fromEntries(ch.modes),
      listModes: g.list, flagModes: g.flags, paramModes: g.always + g.onSet,
      myPrefix: ch.users.get(ircLower(s.client.nick))?.prefix ?? '',
    };
  }

  /** Sigue los vetos conocidos del canal y el último que has puesto tú (llega con el eco del MODE). */
  private trackBans(s: Session, chan: string, by: string, modes: string, args: string[]): void {
    const c = s.client;
    const k = ircLower(chan);
    for (const ch of parseModeChanges(modes, args, c.chanModeGroups(), parsePrefix(c.isupport.PREFIX).modes)) {
      if (ch.mode !== 'b' || !ch.arg) continue;
      let set = s.bans.get(k);
      if (!set) s.bans.set(k, (set = new Set()));
      if (ch.add) {
        set.add(ch.arg);
        if (c.isMe(by)) this.setLastBan(s, chan, ch.arg);
      } else {
        set.delete(ch.arg);
        const last = s.lastBan.get(k);
        if (last && ircLower(last) === ircLower(ch.arg)) this.setLastBan(s, chan, null);
      }
    }
  }

  private setLastBan(s: Session, chan: string, mask: string | null): void {
    const k = ircLower(chan);
    if (mask) s.lastBan.set(k, mask);
    else s.lastBan.delete(k);
    this.ui({ type: 'lastban', sid: s.sid, channel: s.buffers.get(k)?.name ?? chan, mask });
  }

  /** Vetos conocidos del canal que afectan a un nick (por su nick!usuario@máquina). */
  private bansFor(s: Session, chan: string, nick: string): string[] {
    const full = `${nick}!${s.hosts.get(ircLower(nick)) ?? '*@*'}`;
    return [...(s.bans.get(ircLower(chan)) ?? [])].filter((m) => wildMatch(m, full));
  }

  /**
   * Datos de un nick para su menú: usuario@máquina (si se conoce), las cinco máscaras de veto y los vetos
   * del canal que le afectan. Si no se conoce su máquina, se pregunta al servidor para la próxima vez.
   */
  nickInfo(sid: string, chan: string, nick: string): NickInfo {
    const s = this.sessions.get(sid);
    const userhost = s?.hosts.get(ircLower(nick));
    if (s && !userhost && s.client.registered && /^[^\s,*?!@]+$/.test(nick)) {
      s.pendingUserhost.add(ircLower(nick));
      s.client.send(`USERHOST ${nick}`);
    }
    return {
      userhost,
      masks: [0, 1, 2, 3, 4].map((t) => banMask(nick, userhost, t)),
      bans: s && chan ? this.bansFor(s, chan, nick) : [],
    };
  }

  /** Pide una lista de modos (b, e, I, q) para la ventana del canal; llega como evento «modelist». */
  requestModeList(sid: string, channel: string, mode: string): void {
    const s = this.sessions.get(sid);
    if (!s?.client.connected || !/^[A-Za-z]$/.test(mode) || !s.client.chanModeGroups().list.includes(mode)) return;
    s.modeLists.set(`${ircLower(channel)} ${mode}`, []);
    s.client.send(`MODE ${channel} +${mode}`);
  }

  /** Aplica cambios de modos y tema hechos en la ventana del canal. */
  applyChannel(sid: string, channel: string, change: { topic?: string; modes?: string; args?: string[] }): void {
    const s = this.sessions.get(sid);
    if (!s?.client.connected || !s.client.isChannel(channel)) return;
    if (typeof change.topic === 'string') s.client.send(`TOPIC ${channel} :${change.topic.replace(/[\r\n]/g, ' ')}`);
    const modes = String(change.modes ?? '').replace(/[^A-Za-z+-]/g, '');
    const args = (change.args ?? []).map((a) => String(a).replace(/[\s]/g, '')).filter(Boolean);
    if (/[A-Za-z]/.test(modes)) s.client.send(`MODE ${channel} ${modes}${args.length ? ' ' + args.join(' ') : ''}`);
  }

  closeBuffer(sid: string, buffer: string): void {
    if (buffer.startsWith('@') && this.closeWindow(buffer)) return;
    const s = this.sessions.get(sid);
    if (!s) return;
    const b = s.buffers.get(ircLower(buffer));
    if (!b) return;
    if (b.type === 'status') this.closeSession(sid);
    else if (b.type === 'channel' && s.client.channel(buffer)) s.client.part(buffer);
    else this.removeBuffer(s, buffer);
  }

  // ---------------------------------------------------- interfaz MslHost

  private sessionOf(ctx: MslContext): Session | undefined {
    return this.sessions.get(ctx.cid ?? '') ?? this.sessions.get(this.active.sid);
  }

  info(ctx: MslContext) {
    const s = this.sessionOf(ctx);
    return {
      me: s?.client.nick ?? this.settings.nick,
      server: s?.client.serverName || s?.cfg.host || '',
      network: s?.client.network ?? '',
      active: this.active.buffer === STATUS ? 'Status Window' : this.active.buffer,
      channels: s ? [...s.client.channels.values()].map((c) => c.name) : [],
    };
  }

  nicks(ctx: MslContext, chan: string): NickEntry[] {
    const s = this.sessionOf(ctx);
    return s ? this.nickList(s, chan) : [];
  }

  echo(text: string, target: string | null, ctx: MslContext, flags: string): void {
    const s = this.sessionOf(ctx);
    const sid = s?.sid ?? LOCAL;
    if (target?.startsWith('@')) {
      const name = this.windows.get(target.toLowerCase());
      if (name) this.ui({ type: 'line', sid: LOCAL, buffer: name, line: { time: Date.now(), kind: 'echo', text } });
      return;
    }
    let buffer = STATUS;
    if (target && s?.buffers.has(ircLower(target))) buffer = s.buffers.get(ircLower(target))!.name;
    else if (flags.includes('a') && this.active.sid === sid) buffer = this.active.buffer;
    this.ui({ type: 'line', sid, buffer, line: { time: Date.now(), kind: 'echo', text } });
  }

  dialogChanged(name: string, view: DialogView | null): void {
    this.ui({ type: 'dialog', name, view });
  }

  /** Acción del usuario sobre un diálogo de script (clic, texto, selección o cierre). */
  dialogEvent(name: string, event: string, id: number, value?: { text?: string; checked?: boolean; sel?: number }): void {
    this.engine.dialogEvent(String(name), String(event), Number(id) || 0, value && typeof value === 'object' ? value : {});
  }

  raw(line: string, ctx: MslContext): void {
    const s = this.sessionOf(ctx);
    if (s?.client.connected) s.client.send(line);
    else this.error(s?.sid ?? LOCAL, STATUS, `Comando desconocido o sin conexión: ${line.split(' ')[0]}`);
  }

  command(nameIn: string, argsIn: string, ctx: MslContext): boolean {
    // Abreviaturas de los comandos más usados (los alias de los scripts tienen prioridad sobre ellas).
    let short = COMMAND_SHORTCUTS[nameIn];
    // /ns, /cs e /id van a los bots de servicios de la red (NiCK y CHaN en IRC-Hispano, Q en QuakeNet…).
    const sess = this.sessionOf(ctx);
    if (short && sess && /NickServ|ChanServ/.test(short)) {
      const bots = this.serviceProfile(sess).bots;
      short = short.replace('NickServ', bots.nick || 'NickServ').replace('ChanServ', bots.chan || 'ChanServ');
    }
    const name = short ? short.split(' ')[0] : nameIn;
    const args = short && short.includes(' ') ? `${short.slice(short.indexOf(' ') + 1)} ${argsIn}`.trim() : argsIn;
    const s = this.sessionOf(ctx);
    const sid = s?.sid ?? LOCAL;
    const here = ctx.target ?? (this.active.sid === sid ? this.active.buffer : STATUS);
    const chan = ctx.chan ?? (s && s.buffers.get(ircLower(here))?.type === 'channel' ? here : '');
    const toks = args.split(' ').filter(Boolean);
    const tail = (n: number) => args.split(' ').filter(Boolean).slice(n).join(' ');
    const fail = (msg: string) => {
      this.error(sid, this.active.sid === sid ? this.active.buffer : STATUS, msg);
      return true;
    };
    const online = (): Session | null => (s && s.client.registered ? s : null);
    const needChan = (first: string | undefined) => (first && s?.client.isChannel(first) ? { c: first, rest: 1 } : { c: chan, rest: 0 });

    switch (name) {
      case 'server':
      case 'connect': {
        if (!toks.length) return fail('Uso: /server [-e] servidor[:puerto] [puerto] [contraseña]');
        let tls = false;
        while (toks[0]?.startsWith('-')) {
          if (/e|ssl|tls/i.test(toks[0])) tls = true;
          toks.shift();
        }
        const saved = this.networks.find((n) => n.name.toLowerCase() === (toks[0] ?? '').toLowerCase());
        if (saved) {
          this.connect(saved);
          return true;
        }
        // Una red del catálogo de «Servidores» por su nombre (como los grupos de servidores de mIRC).
        const wanted = (toks[0] ?? '').toLowerCase();
        // Nombre exacto («Libera.Chat»), o sin puntos ni guiones («liberachat») si no parece un servidor.
        const plain = (x: string) => x.toLowerCase().replace(/[^a-z0-9]/g, '');
        const looksLikeHost = /[.:]/.test(wanted);
        const pub = NETWORK_CATALOG.find((n) => n.name.toLowerCase() === wanted || (!looksLikeHost && plain(n.name) === plain(wanted)));
        if (pub) {
          const srv = pub.servers.find((x) => x.tls) ?? pub.servers[0];
          this.connect({ name: pub.name, host: srv.host, port: srv.port, tls: srv.tls, nick: this.settings.nick });
          return true;
        }
        let [host, portStr] = (toks.shift() ?? '').split(':');
        if (!portStr && /^\+?\d+$/.test(toks[0] ?? '')) portStr = toks.shift()!;
        if (portStr?.startsWith('+')) {
          tls = true;
          portStr = portStr.slice(1);
        }
        if (!host) return fail('Falta el servidor');
        const port = Number(portStr) || (tls ? 6697 : 6667);
        if (port === 6697) tls = true;
        this.connect({ name: host, host, port, tls, nick: this.settings.nick, password: toks[0] });
        return true;
      }
      case 'disconnect':
        s?.client.disconnect(args || this.settings.quitMessage);
        return true;
      case 'quit':
        if (s) this.closeSession(s.sid);
        return true;
      case 'reconnect':
        if (s) {
          s.client.disconnect('Reconectando');
          setTimeout(() => this.sessions.has(s.sid) && this.reconnect(s), 800);
        }
        return true;
      case 'join':
      case 'j': {
        if (!online()) return fail('No estás conectado');
        if (!toks[0]) return fail('Uso: /join #canal [clave]');
        for (const ch of toks[0].split(',')) s!.client.join(s!.client.isChannel(ch) ? ch : '#' + ch, toks[1]);
        return true;
      }
      case 'part':
      case 'leave': {
        if (!online()) return fail('No estás conectado');
        const { c, rest } = needChan(toks[0]);
        if (!c) return fail('Uso: /part [#canal] [motivo]');
        s!.client.part(c, tail(rest));
        return true;
      }
      case 'msg':
      case 'say':
      case 'notice':
      case 'me':
      case 'describe':
      case 'action': {
        if (!online()) return fail('No estás conectado');
        const explicit = name === 'msg' || name === 'notice' || name === 'describe';
        const target = explicit ? toks[0] : here;
        const text = explicit ? tail(1) : args;
        if (!target || target === STATUS || !text) return fail(`Uso: /${name} ${explicit ? 'destino ' : ''}texto`);
        if (name === 'notice') s!.client.notice(target, text);
        else if (name === 'msg' || name === 'say') s!.client.say(target, text);
        else s!.client.action(target, text);
        return true;
      }
      case 'amsg':
      case 'ame':
        if (!online()) return fail('No estás conectado');
        for (const ch of s!.client.channels.values()) name === 'amsg' ? s!.client.say(ch.name, args) : s!.client.action(ch.name, args);
        return true;
      case 'query': {
        if (!s || !toks[0]) return fail('Uso: /query nick [texto]');
        const b = this.ensureBuffer(s, toks[0], 'query');
        this.ui({ type: 'activate', sid, buffer: b.name });
        this.active = { sid, buffer: b.name };
        if (tail(1) && online()) s.client.say(toks[0], tail(1));
        return true;
      }
      case 'nick':
        if (!toks[0]) return fail('Uso: /nick nuevo_nick');
        if (s?.client.connected) s.client.setNick(toks[0]);
        else this.updateSettings({ nick: toks[0] });
        return true;
      case 'topic': {
        if (!online()) return fail('No estás conectado');
        const { c, rest } = needChan(toks[0]);
        if (!c) return fail('Uso: /topic [#canal] [tema]');
        s!.client.send(tail(rest) ? `TOPIC ${c} :${tail(rest)}` : `TOPIC ${c}`);
        return true;
      }
      case 'kick': {
        if (!online()) return fail('No estás conectado');
        const { c, rest } = needChan(toks[0]);
        if (!c || !toks[rest]) return fail('Uso: /kick [#canal] nick[,nick…] [motivo]');
        // Sin motivo: el de Ajustes, o ninguno (nunca el nick de la víctima). Varios nicks según TARGMAX.
        const reason = tail(rest + 1) || this.settings.kickReason || '';
        const nicks = toks[rest].split(',').filter(Boolean);
        for (const l of kickLines(c, nicks, reason, targetsPerCommand(s!.client.isupport, 'KICK'))) s!.client.send(l);
        return true;
      }
      case 'op': case 'deop': case 'voice': case 'devoice': case 'halfop': case 'dehalfop': case 'ban': case 'unban': {
        if (!online()) return fail('No estás conectado');
        const { c, rest } = needChan(toks[0]);
        const who = toks.slice(rest).flatMap((t) => t.split(',')).filter(Boolean);
        // /ban [#canal] nick tipo: el tipo (0-4) elige la máscara a partir de la máquina del nick, como en mIRC.
        const type = name.endsWith('ban') && who.length > 1 && /^[0-4]$/.test(who[who.length - 1]!) ? Number(who.pop()) : undefined;
        if (!c || !who.length) return fail(`Uso: /${name} [#canal] nick${name.endsWith('ban') ? ' [tipo 0-4]' : ''}`);
        const mode = { op: '+o', deop: '-o', voice: '+v', devoice: '-v', halfop: '+h', dehalfop: '-h', ban: '+b', unban: '-b' }[name]!;
        const params = who.map((w) => (!name.endsWith('ban') || /[!@*]/.test(w) ? w : type === undefined ? w + '!*@*' : banMask(w, s!.hosts.get(ircLower(w)), type)));
        // Varios nicks en el menor número de líneas que admite el servidor (MODES): MODE #c +ooo a b c.
        for (const l of modeLines(c, mode, params, modesPerLine(s!.client.isupport))) s!.client.send(l);
        return true;
      }
      case 'kb':
      case 'kickban': {
        if (!online()) return fail('No estás conectado');
        const { c, rest } = needChan(toks[0]);
        const who = (toks[rest] ?? '').split(',').filter(Boolean);
        if (!c || !who.length) return fail('Uso: /kb [#canal] nick[,nick…] [motivo]  (veta su máquina y le expulsa)');
        const masks = who.map((w) => banMask(w, s!.hosts.get(ircLower(w))));
        for (const l of modeLines(c, '+b', masks, modesPerLine(s!.client.isupport))) s!.client.send(l);
        for (const l of kickLines(c, who, tail(rest + 1) || this.settings.kickReason || 'Vetado', targetsPerCommand(s!.client.isupport, 'KICK'))) {
          s!.client.send(l);
        }
        return true;
      }
      case 'ub': {
        // /ub [#canal]: quita el último veto que pusiste; /ub [#canal] máscara|nick: quita esa máscara o los vetos de ese nick.
        if (!online()) return fail('No estás conectado');
        const { c, rest } = needChan(toks[0]);
        if (!c) return fail('Uso: /ub [#canal] [máscara o nick]  (sin nada, quita el último veto que pusiste)');
        const what = toks.slice(rest);
        let masks: string[];
        if (!what.length) {
          const last = s!.lastBan.get(ircLower(c));
          if (!last) return fail(`No has puesto ningún veto en ${c} desde que entraste.`);
          masks = [last];
        } else {
          masks = what.flatMap((w) => {
            if (isMask(w)) return [w];
            const known = this.bansFor(s!, c, w);
            return known.length ? known : [`${w}!*@*`];
          });
        }
        for (const l of modeLines(c, '-b', masks, modesPerLine(s!.client.isupport))) s!.client.send(l);
        return true;
      }
      case 'cycle':
      case 'hop': {
        if (!online()) return fail('No estás conectado');
        const { c } = needChan(toks[0]);
        if (!c || !s!.client.isChannel(c)) return fail('Uso: /cycle [#canal]');
        const key = s!.client.channel(c)?.modes.get('k');
        s!.client.send(`PART ${c} :Vuelvo enseguida`);
        s!.client.send(key ? `JOIN ${c} ${key}` : `JOIN ${c}`);
        return true;
      }
      case 'channel': {
        if (!online()) return fail('No estás conectado');
        const { c } = needChan(toks[0]);
        if (!c || !s!.client.isChannel(c)) return fail('Uso: /channel [#canal]  (abre la ventana de modos y tema)');
        this.ui({ type: 'chancentral:open', sid: s!.sid, channel: s!.client.channel(c)?.name ?? c });
        return true;
      }
      case 'mode':
        if (!online()) return fail('No estás conectado');
        s!.client.send(`MODE ${toks.length && !/^[+-]/.test(toks[0]) ? args : `${chan || s!.client.nick} ${args}`}`);
        return true;
      case 'register': {
        if (!online()) return fail('No estás conectado');
        if (!toks[0]) return fail('Uso: /register contraseña  (registra tu nick actual como cuenta en la red)');
        s!.pendingRegistration = { password: args, at: Date.now() };
        s!.client.send(`PRIVMSG ${this.serviceProfile(s!).bots.nick || 'NickServ'} :REGISTER ${args}`);
        this.note(sid, STATUS, `Solicitando el registro de la cuenta ${s!.client.nick}…`);
        return true;
      }
      case 'notify': {
        const where = this.active.sid === sid ? this.active.buffer : STATUS;
        const remove = toks.includes('-r');
        const nick = toks.filter((t) => !t.startsWith('-'))[0];
        if (!nick) {
          const state = (n: string) => (s && s.state === 'connected' ? (s.presence.has(ircLower(n)) ? ' (en línea)' : s.presenceChecked ? ' (desconectado)' : '') : '');
          this.note(sid, where, this.settings.notify.length
            ? `Lista de avisos: ${this.settings.notify.map((n) => n + state(n)).join(', ')}  ·  Herramientas › Lista de avisos para gestionarla`
            : 'Lista de avisos vacía. Uso: /notify nick [nota]  ·  /notify -r nick  ·  o Herramientas › Lista de avisos');
          return true;
        }
        if (remove) this.removeNotify(nick);
        else this.addNotify(nick, toks.slice(toks.indexOf(nick) + 1).join(' '));
        this.note(sid, where, remove ? `${nick} eliminado de la lista de avisos` : `Se te avisará cuando ${nick} entre o salga de la red`);
        return true;
      }
      case 'list':
        if (!online()) return fail('No estás conectado');
        s!.chanlist = undefined;
        s!.listing = true;
        s!.listArgs = args;
        if (s!.listRetry) clearTimeout(s!.listRetry);
        s!.listRetry = undefined;
        s!.client.send(args ? `LIST ${args}` : 'LIST');
        this.ui({ type: 'chanlist:open', sid });
        this.note(sid, STATUS, 'Pidiendo la lista de canales…');
        return true;
      case 'ignore':
      case 'unignore': {
        const where = this.active.sid === sid ? this.active.buffer : STATUS;
        const mask = toks.filter((t) => !t.startsWith('-'))[0];
        if (!mask) {
          this.note(sid, where, this.settings.ignore.length ? `Ignorados: ${this.settings.ignore.join(', ')}` : 'No ignoras a nadie. Uso: /ignore nick  ·  /unignore nick');
          return true;
        }
        const has = this.settings.ignore.some((m) => m.toLowerCase() === mask.toLowerCase());
        if (name === 'ignore' && !toks.includes('-r')) {
          if (!has) this.updateSettings({ ignore: [...this.settings.ignore, mask] });
          this.note(sid, where, `Ignorando a ${mask}`);
        } else {
          this.updateSettings({ ignore: this.settings.ignore.filter((m) => m.toLowerCase() !== mask.toLowerCase()) });
          this.note(sid, where, has ? `Ya no ignoras a ${mask}` : `${mask} no estaba ignorado`);
        }
        return true;
      }
      case 'netban': {
        // /netban nick [duración] [motivo]: veto en toda la red (K-line) por la máquina del nick. Solo operadores de red.
        if (!online()) return fail('No estás conectado');
        const who = toks[0];
        if (!who) return fail('Uso: /netban nick [duración: 30m, 2h, 1d…] [motivo]  (K-line; hace falta ser operador de red)');
        const userhost = s!.hosts.get(ircLower(who));
        const host = userhost?.split('@')[1];
        if (!host) return fail(`No sé desde qué máquina se conecta ${who}. Haz /whois ${who} y vuelve a intentarlo.`);
        const dur = /^\d+[smhdwy]?$/i.test(toks[1] ?? '') ? toks[1]! : '';
        const reason = tail(dur ? 2 : 1) || 'Vetado';
        const soft = s!.client.serverVersion.toLowerCase();
        const minutes = dur ? Math.max(1, Math.round(Number(dur.replace(/\D/g, '')) * ({ s: 1 / 60, m: 1, h: 60, d: 1440, w: 10080, y: 525600 }[dur.slice(-1).toLowerCase()] ?? 1))) : 0;
        if (soft.includes('ergo') || soft.includes('oragono')) s!.client.send(`KLINE ANDKILL ${dur ? `duration ${dur} ` : ''}*!*@${host} ${reason}`);
        else if (soft.includes('unreal') || soft.includes('inspircd')) s!.client.send(`KLINE *@${host} ${dur || '0'} :${reason}`);
        else s!.client.send(`KLINE ${minutes ? minutes + ' ' : ''}*@${host} :${reason}`);
        return true;
      }
      case 'oper': {
        // /oper a secas usa los datos de operador guardados en la red; con argumentos, exactamente lo escrito.
        if (!online()) return fail('No estás conectado');
        const name = toks[0] ?? s!.cfg.operName ?? '';
        if (!name) return fail('Uso: /oper nombre [contraseña]  (o guarda tu nombre de operador en los datos de esta red y escribe solo /oper)');
        if (/o/.test(s!.client.userModes)) return fail('Ya eres operador de esta red.');
        this.sendOper(s!, name, toks.length ? tail(1) : s!.cfg.operPassword ?? '', false, !toks.length);
        return true;
      }
      case 'whois':
        if (!online()) return fail('No estás conectado');
        s!.client.send(`WHOIS ${toks[0] ?? s!.client.nick}`);
        return true;
      case 'names':
        if (!online()) return fail('No estás conectado');
        s!.client.send(`NAMES ${toks[0] ?? chan}`.trim());
        return true;
      case 'away':
        if (!online()) return fail('No estás conectado');
        // /away sin texto alterna: te marca ausente con el mensaje por defecto, o te trae de vuelta.
        if (!args && s!.away) this.setBack(s!);
        else this.setAway(s!, args || this.settings.awayMessage || 'Ausente');
        return true;
      case 'back':
        if (online()) this.setBack(s!);
        return true;
      case 'ctcp':
        if (!online()) return fail('No estás conectado');
        if (toks.length < 2) return fail('Uso: /ctcp nick comando');
        s!.client.ctcp(toks[0], toks[1], toks[1].toUpperCase() === 'PING' ? String(Date.now()) : tail(2));
        return true;
      case 'ping':
        if (online() && toks[0]) s!.client.ctcp(toks[0], 'PING', String(Date.now()));
        return true;
      case 'raw':
      case 'quote':
        if (!s?.client.connected) return fail('No estás conectado');
        s.client.send(args);
        return true;
      case 'window': {
        const flags = toks[0]?.startsWith('-') ? toks.shift()! : '';
        const name = toks[0] ?? '';
        if (!name.startsWith('@') || name.length < 2) return fail('Uso: /window [-c] @nombre');
        if (flags.includes('c')) {
          this.closeWindow(name);
          return true;
        }
        if (!this.windows.has(name.toLowerCase())) {
          this.windows.set(name.toLowerCase(), name);
          this.ui({ type: 'buffer:add', sid: LOCAL, buffer: name, bufferType: 'custom' });
        }
        if (!flags.includes('h') && !flags.includes('n')) {
          this.ui({ type: 'activate', sid: LOCAL, buffer: this.windows.get(name.toLowerCase())! });
          this.active = { sid: LOCAL, buffer: this.windows.get(name.toLowerCase())! };
        }
        return true;
      }
      case 'aline': {
        while (toks[0]?.startsWith('-')) toks.shift();
        let color = '';
        if (toks.length > 2 && /^\d{1,2}$/.test(toks[0])) color = toks.shift()!;
        const name = this.windows.get((toks[0] ?? '').toLowerCase());
        if (!name) return fail('Uso: /aline [color] @ventana texto (la ventana debe existir: /window @nombre)');
        const text = toks.slice(1).join(' ');
        this.ui({ type: 'line', sid: LOCAL, buffer: name, line: { time: Date.now(), kind: 'echo', text: color ? `\x03${color.padStart(2, '0')}${text}` : text } });
        return true;
      }
      case 'clear':
        if (toks[0]?.startsWith('@') && this.windows.has(toks[0].toLowerCase())) {
          this.ui({ type: 'buffer:clear', sid: LOCAL, buffer: this.windows.get(toks[0].toLowerCase())! });
          return true;
        }
        this.ui({ type: 'buffer:clear', sid: this.active.buffer.startsWith('@') ? LOCAL : sid, buffer: this.active.buffer.startsWith('@') ? this.active.buffer : here });
        // Una ventana vaciada ya no tiene nada escrito: si luego se pide el historial, vuelve a verse entero.
        if (!this.active.buffer.startsWith('@')) this.forgetShown(s?.buffers.get(ircLower(here)));
        return true;
      case 'close':
        this.closeBuffer(sid, toks[0] ?? here);
        return true;
      case 'history':
        online()?.client.requestHistory(toks[0] ?? here, Number(toks[1]) || 100);
        return true;
      case 'load':
      case 'reload': {
        const file = (toks[toks.length - 1] ?? '').replace(/^-\w+$/, '');
        const full = path.join(this.scriptsDir, path.basename(file));
        if (!file || !fs.existsSync(full)) return fail(`No existe el script ${file || '(sin nombre)'} en ${this.scriptsDir}`);
        this.loadScriptFile(path.basename(file));
        this.note(sid, STATUS, `Script cargado: ${path.basename(file)}`);
        return true;
      }
      case 'unload': {
        const file = path.basename((toks[toks.length - 1] ?? '').replace(/^-\w+$/, ''));
        this.note(sid, STATUS, this.engine.unload(file) ? `Script descargado: ${file}` : `El script ${file} no estaba cargado`);
        this.ui({ type: 'scripts' });
        return true;
      }
      case 'dcc': {
        const sub = (toks[0] ?? '').toLowerCase();
        if (!online()) return fail('No estás conectado');
        const passive = toks[1] === '-p';
        if (passive) toks.splice(1, 1);
        if (sub === 'send' && toks[1] && toks[2]) void this.dccSend(sid, toks[1], toks.slice(2).join(' ').replace(/^"(.*)"$/, '$1'), passive);
        else if (sub === 'chat' && toks[1]) void this.dccChat(sid, toks[1]);
        else return fail('Uso: /dcc send [-p] nick archivo  ·  /dcc chat nick  (-p: envío pasivo, si no puedes recibir conexiones)');
        return true;
      }
      case 'help':
        for (const l of helpLines()) this.line(sid, this.active.sid === sid ? this.active.buffer : STATUS, 'info', l);
        return true;
    }
    return false;
  }

  // ------------------------------------------------------------ scripts

  private menuContext(sid: string, buffer: string, nick?: string): MslContext {
    const ctx = this.ctxFor(sid, buffer);
    if (nick) ctx.params = [nick];
    else if (!ctx.chan && ctx.target) ctx.params = [ctx.target];
    return ctx;
  }

  /** Popups de los scripts para la ventana indicada: nicklist si se pasa un nick; si no, según el tipo de búfer. */
  scriptMenu(sid: string, buffer: string, nick?: string): MenuEntry[] {
    const type = this.sessions.get(sid)?.buffers.get(ircLower(buffer))?.type;
    const kind = nick ? 'nicklist' : type === 'channel' ? 'channel' : type === 'query' || type === 'dcc' ? 'query' : 'status';
    return this.engine.menu(kind, this.menuContext(sid, buffer, nick));
  }

  runScriptMenu(id: string, sid: string, buffer: string, nick?: string): void {
    this.engine.runMenu(String(id), this.menuContext(sid, buffer, nick));
  }

  private loadScriptFile(file: string): ScriptInfo {
    const source = fs.readFileSync(path.join(this.scriptsDir, file), 'utf8');
    const script = this.engine.load(file, source);
    this.engine.fire('LOAD', { cid: null });
    this.ui({ type: 'scripts' });
    return { name: file, source, warnings: script.warnings };
  }

  listScripts(): ScriptInfo[] {
    return fs
      .readdirSync(this.scriptsDir)
      .filter((f) => f.endsWith('.mrc'))
      .sort()
      .map((f) => ({
        name: f,
        source: fs.readFileSync(path.join(this.scriptsDir, f), 'utf8'),
        warnings: this.engine.scripts.get(f)?.warnings ?? [],
      }));
  }

  saveScript(nameIn: string, source: string): ScriptInfo {
    let name = path.basename(nameIn).replace(/[^A-Za-z0-9_.\-]/g, '_');
    if (!name.endsWith('.mrc')) name += '.mrc';
    fs.writeFileSync(path.join(this.scriptsDir, name), source);
    return this.loadScriptFile(name);
  }

  deleteScript(name: string): void {
    const file = path.basename(name);
    this.engine.unload(file);
    fs.rmSync(path.join(this.scriptsDir, file), { force: true });
    this.ui({ type: 'scripts' });
  }

  searchLogs(query: string) {
    return this.logger.search(query);
  }

  // ---------------------------------------------------------------- DCC

  private dccUpdate(d: DccEntry, patch: Partial<DccInfo> = {}): void {
    Object.assign(d.info, patch);
    this.ui({ type: 'dcc', dcc: { ...d.info } });
  }

  private newDcc(info: Omit<DccInfo, 'id'>): DccEntry {
    const d: DccEntry = { info: { id: 'd' + this.nextDcc++, ...info } };
    this.dccs.set(d.info.id, d);
    return d;
  }

  private onDccOffer(s: Session, from: string, args: string): void {
    const res = parseDccResume(args);
    if (res) {
      const same = (x: DccEntry) => x.info.sid === s.sid && ircLower(x.info.nick) === ircLower(from);
      if (res.kind === 'RESUME') {
        // El destinatario ya tiene parte del archivo: se envía solo lo que falta.
        const mine = [...this.dccs.values()].find((x) => x.send && same(x) && x.info.status === 'waiting' && x.send.port === res.port);
        if (mine?.send?.resumeFrom(res.position)) {
          const name = mine.info.filename.includes(' ') ? `"${mine.info.filename}"` : mine.info.filename;
          s.client.ctcp(from, 'DCC', `ACCEPT ${name} ${res.port} ${res.position}`);
        }
      } else {
        const theirs = [...this.dccs.values()].find((x) => x.recv && x.resumeTimer && same(x) && x.offer?.port === res.port);
        if (theirs && res.position === theirs.recv!.resumePosition()) {
          clearTimeout(theirs.resumeTimer);
          theirs.resumeTimer = undefined;
          theirs.recv!.start(res.position);
        }
      }
      return;
    }
    const offer = parseDccOffer(args);
    if (!offer) {
      this.note(s.sid, STATUS, `${from} envió una oferta DCC que no se admite (${args.split(' ')[0]})`);
      return;
    }
    // Respuesta a un envío pasivo nuestro: el destinatario indica dónde conectarse.
    if (offer.type === 'SEND' && offer.token && offer.port > 0) {
      const mine = [...this.dccs.values()].find(
        (x) => x.send && x.token === offer.token && x.info.sid === s.sid && ircLower(x.info.nick) === ircLower(from) && x.info.status === 'waiting',
      );
      if (mine) {
        mine.send!.connectTo(offer.ip, offer.port);
        return;
      }
    }
    if (offer.port === 0 && !offer.token) return;
    const d = this.newDcc({
      sid: s.sid, nick: from, direction: 'in', type: offer.type, filename: offer.type === 'SEND' ? offer.filename : '',
      size: offer.size, transferred: 0, status: 'offered',
    });
    d.offer = offer;
    this.dccUpdate(d);
    this.line(s.sid, STATUS, 'info', offer.type === 'SEND'
      ? `${from} quiere enviarte el archivo "${offer.filename}" (${offer.size} bytes). Acéptalo o recházalo en el panel de transferencias.`
      : `${from} solicita un chat DCC. Acéptalo o recházalo en el panel de transferencias.`, { highlight: true });
  }

  /** Las ofertas entrantes nunca se aceptan solas: siempre lo decide el usuario. */
  dccAccept(id: string): void {
    const d = this.dccs.get(id);
    const s = d && this.sessions.get(d.info.sid);
    if (!d || !s || !d.offer || d.info.status !== 'offered') return;
    if (d.offer.type === 'SEND') {
      const recv = new DccReceive(d.offer, this.downloadsDir);
      d.recv = recv;
      recv.on('progress', (n: number) => this.dccUpdate(d, { transferred: n, status: 'active' }));
      recv.on('done', (p: string) => {
        this.dccUpdate(d, { status: 'done', path: p });
        this.note(s.sid, STATUS, `Archivo recibido de ${d.info.nick}: ${p}`);
      });
      recv.on('error', (e: Error) => this.dccUpdate(d, { status: 'failed', error: e.message }));
      this.dccUpdate(d, { status: 'active' });
      if (d.offer.token) {
        recv
          .listenPassive(s.client.localAddress)
          .then((ctcp) => s.client.ctcp(d.info.nick, 'DCC', ctcp))
          .catch((e: Error) => this.dccUpdate(d, { status: 'failed', error: e.message }));
      } else {
        const pos = recv.resumePosition();
        if (pos > 0) {
          // Hay una descarga parcial: se pide continuar; si el remitente no contesta, se empieza de cero.
          const name = d.offer.filename.includes(' ') ? `"${d.offer.filename}"` : d.offer.filename;
          s.client.ctcp(d.info.nick, 'DCC', `RESUME ${name} ${d.offer.port} ${pos}`);
          d.resumeTimer = setTimeout(() => {
            d.resumeTimer = undefined;
            if (d.info.status === 'active') recv.start();
          }, 8000);
          d.resumeTimer.unref();
        } else recv.start();
      }
    } else {
      const chat = new DccChat();
      this.attachChat(s, d, chat);
      chat.connect(d.offer.ip, d.offer.port);
    }
  }

  dccReject(id: string): void {
    const d = this.dccs.get(id);
    if (!d) return;
    if (d.resumeTimer) clearTimeout(d.resumeTimer);
    d.resumeTimer = undefined;
    d.recv?.cancel();
    d.send?.cancel();
    d.chat?.close();
    this.dccUpdate(d, { status: d.info.status === 'done' ? 'done' : 'rejected' });
  }

  private attachChat(s: Session, d: DccEntry, chat: DccChat): void {
    d.chat = chat;
    const buffer = '=' + d.info.nick;
    chat.on('open', () => {
      this.ensureBuffer(s, buffer, 'dcc');
      this.dccUpdate(d, { status: 'active' });
      this.note(s.sid, buffer, `Chat DCC con ${d.info.nick} establecido`);
      this.ui({ type: 'activate', sid: s.sid, buffer });
    });
    chat.on('line', (text: string) => {
      this.ensureBuffer(s, buffer, 'dcc');
      this.line(s.sid, buffer, 'msg', text, { nick: d.info.nick, highlight: true });
    });
    chat.on('error', (e: Error) => this.dccUpdate(d, { status: 'failed', error: e.message }));
    chat.on('close', () => {
      if (d.info.status === 'active') this.dccUpdate(d, { status: 'done' });
      if (s.buffers.has(ircLower(buffer))) this.note(s.sid, buffer, 'Chat DCC cerrado');
    });
  }

  async dccSend(sid: string, nick: string, filePath: string, passive = false): Promise<void> {
    const s = this.sessions.get(sid);
    if (!s) return;
    if (!fs.existsSync(filePath) || !fs.statSync(filePath).isFile()) {
      this.error(sid, STATUS, `No se encuentra el archivo: ${filePath}`);
      return;
    }
    const send = new DccSend(filePath);
    const d = this.newDcc({
      sid, nick, direction: 'out', type: 'SEND', filename: path.basename(filePath), size: fs.statSync(filePath).size,
      transferred: 0, status: 'waiting',
    });
    d.send = send;
    send.on('progress', (n: number) => this.dccUpdate(d, { transferred: n, status: 'active' }));
    send.on('done', () => {
      this.dccUpdate(d, { status: 'done' });
      this.note(sid, STATUS, `Archivo enviado a ${nick}: ${d.info.filename}`);
    });
    send.on('error', (e: Error) => this.dccUpdate(d, { status: 'failed', error: e.message }));
    try {
      if (passive) d.token = String(Math.floor(Math.random() * 9e8) + 1e8);
      const ctcp = passive ? send.passiveOffer(d.token!) : await send.listen(s.client.localAddress);
      s.client.ctcp(nick, 'DCC', ctcp);
      this.dccUpdate(d);
      this.note(sid, STATUS, `Ofreciendo "${d.info.filename}" a ${nick} por DCC…`);
    } catch (e) {
      this.dccUpdate(d, { status: 'failed', error: (e as Error).message });
    }
  }

  async dccChat(sid: string, nick: string): Promise<void> {
    const s = this.sessions.get(sid);
    if (!s) return;
    const chat = new DccChat();
    const d = this.newDcc({ sid, nick, direction: 'out', type: 'CHAT', filename: '', size: 0, transferred: 0, status: 'waiting' });
    this.attachChat(s, d, chat);
    try {
      s.client.ctcp(nick, 'DCC', await chat.listen(s.client.localAddress));
      this.dccUpdate(d);
      this.note(sid, STATUS, `Solicitando chat DCC a ${nick}…`);
    } catch (e) {
      this.dccUpdate(d, { status: 'failed', error: (e as Error).message });
    }
  }
}
