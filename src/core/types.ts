import type { ServiceProfile } from './services';
/** Tipos compartidos entre el núcleo, el proceso principal y la interfaz. */
import type { DialogView } from './msl/engine';

export type { DialogControlView, DialogView } from './msl/engine';

export const STATUS = '*';
export const LOCAL = 'local';

export interface NetworkConfig {
  name: string;
  host: string;
  port: number;
  tls: boolean;
  nick: string;
  username?: string;
  realname?: string;
  password?: string;
  saslAccount?: string;
  saslPassword?: string;
  /** Certificado de cliente que se presenta en esta red: la huella de uno de los guardados (véase `CertInfo`). */
  cert?: string;
  /** Iniciar sesión en la cuenta con el certificado (SASL EXTERNAL), sin contraseña. */
  saslExternal?: boolean;
  /**
   * Operador de red, para quien lo sea en esta red: el nombre y, si el servidor la pide, la contraseña de /OPER.
   * Cada servidor lo hace a su manera (solo certificado, certificado y contraseña, o solo contraseña), así que
   * son datos de cada red. Salvo que `operAuto` sea false, se pide al conectar.
   */
  operName?: string;
  operPassword?: string;
  operAuto?: boolean;
  autojoin?: string[];
  allowInvalidCert?: boolean;
  autoconnect?: boolean;
  /** Comandos que se ejecutan al conectar (uno por línea), como el «Perform» de mIRC. */
  perform?: string[];
}

/**
 * Un certificado de cliente guardado. La interfaz solo conoce esto; la clave privada no sale del proceso principal.
 */
export interface CertInfo {
  /** Huella SHA-256 en hexadecimal y minúsculas: lo que se le da a quien administra el servidor. */
  fp: string;
  /** La otra huella que admiten algunos servidores: la de la clave pública (SPKI), en base64 (UnrealIRCd: `spkifp`). */
  spki: string;
  /** Nombre para reconocerlo en la lista (la red para la que se creó o el archivo del que vino). */
  name: string;
  /** Cuándo caduca y cuándo se guardó (ms). */
  expires: number;
  created: number;
  /** «ECDSA P-256», «RSA 2048»… */
  keyType: string;
  /** Su clave está guardada, pero ahora no se puede abrir (se cifró con el almacén de claves de otro equipo o sesión): no se puede usar. */
  locked?: boolean;
}

/** Lo que devuelve «Importar…»: el certificado guardado, o por qué no se ha podido. */
export type CertImportResult =
  | { cert: CertInfo }
  | { canceled: true }
  /** La clave va protegida con contraseña: se pide y se repite con `token`. `wrong`: la que se dio no era. */
  | { needsPassphrase: true; wrong: boolean; token: string }
  | { error: string };

/** Lo que devuelve «Exportar…»: dónde se ha escrito el archivo. */
export type CertExportResult = { path: string } | { canceled: true } | { error: string };

export interface Settings {
  nick: string;
  username: string;
  realname: string;
  quitMessage: string;
  theme: 'dark' | 'light' | 'classic';
  /** Distribución de la ventana: clásica (compacta, estilo cliente IRC tradicional) o moderna. */
  layout: 'classic' | 'modern';
  fontSize: number;
  showTimestamps: boolean;
  logging: boolean;
  notifications: boolean;
  sendTyping: boolean;
  /** Nicks o máscaras (nick!usuario@host, con comodines) cuyos mensajes no se muestran. */
  ignore: string[];
  /** Nicks de los que se avisa cuando entran o salen de la red. */
  notify: string[];
  /** Nota de cada nick de la lista de avisos (clave: nick en minúsculas). */
  notifyNotes?: Record<string, string>;
  /** Sistema de ausencia: mensaje por defecto, respuesta automática y sufijo opcional para el nick. */
  awayMessage: string;
  awayAutoReply: boolean;
  awayNickSuffix: string;
  /** Protección personal: ignora un rato a quien inunda con privados o peticiones CTCP. */
  floodProtect: boolean;
  /** Lo que se añade al completar un nick al principio de la línea. */
  nickSuffix: string;
  /** Redes del catálogo que el usuario ha quitado de la lista de servidores. */
  hiddenNetworks: string[];
  /** Qué entradas, salidas y desconexiones se ven en los canales: todas, solo las de quien ha hablado hace poco, o ninguna. */
  joinParts: JoinPartMode;
  /** Excepciones por canal (clave «red|#canal» en minúsculas). */
  joinPartsByChannel: Record<string, JoinPartMode>;
  /** Servicios personalizados por red (clave: nombre de la red en minúsculas). */
  services: Record<string, ServiceProfile>;
  /** Comandos asignados a las teclas de función (F1…F12). */
  fkeys: Record<string, string>;
  /** Motivo de expulsión por defecto (vacío: el KICK va sin motivo). */
  kickReason?: string;
}

export type JoinPartMode = 'all' | 'talkers' | 'none';

export type LineKind =
  | 'msg' | 'action' | 'notice' | 'info' | 'error' | 'join' | 'part' | 'quit' | 'kick' | 'nick' | 'topic' | 'mode'
  | 'echo' | 'ctcp' | 'server';

export interface Line {
  time: number;
  kind: LineKind;
  text: string;
  nick?: string;
  prefix?: string;
  self?: boolean;
  highlight?: boolean;
  history?: boolean;
  msgid?: string;
  /** Entrada, salida o desconexión de otra persona (se puede ocultar). */
  noise?: boolean;
  /** Esa persona había hablado en el canal en los últimos diez minutos. */
  talker?: boolean;
  /** Dato secundario que se muestra al pasar el ratón (p. ej. usuario@máquina). */
  detail?: string;
}

export type BufferType = 'status' | 'channel' | 'query' | 'dcc' | 'custom';

export interface NickEntry {
  nick: string;
  prefix: string;
}

/** Lo que el menú de un nick necesita saber de él: su máquina, las máscaras para vetarle y los vetos que le afectan. */
export interface NickInfo {
  userhost?: string;
  /** Máscaras de veto de tipo 0 a 4 (2 = *!*@máquina). */
  masks: string[];
  bans: string[];
}

export interface SessionInfo {
  sid: string;
  name: string;
  state: 'connecting' | 'connected' | 'disconnected' | 'local';
  nick: string;
  /** Retardo con el servidor en segundos (-1 si no se conoce). */
  lag?: number;
  away?: boolean;
  /** Perfil de servicios detectado para la red (anope, atheme, ergo, hispano…). */
  services?: string;
  /** Nombre de la red según el servidor (NETWORK), si lo da. */
  network?: string;
  /** Modos de usuario propios («iow»…): con «o» eres operador de red. */
  umodes?: string;
  /** ISUPPORT PREFIX («(qaohv)~&@%+») y CHANMODES («beI,k,l,imnpst»), para saber qué modos admite la red. */
  prefix?: string;
  chanmodes?: string;
  /** Lista de avisos en esta red: nicks en línea (minúsculas → desde cuándo, ms), si ya se ha comprobado y cómo. */
  presence?: { online: Record<string, number>; checked: boolean; method: 'monitor' | 'ison' };
}

export interface DccInfo {
  id: string;
  sid: string;
  nick: string;
  direction: 'in' | 'out';
  type: 'SEND' | 'CHAT';
  filename: string;
  size: number;
  transferred: number;
  status: 'offered' | 'waiting' | 'active' | 'done' | 'failed' | 'rejected';
  error?: string;
  path?: string;
}

/** Entrada de una lista de modos del canal (vetos, excepciones, invitaciones, silenciados…). */
export interface ModeListEntry {
  mask: string;
  by: string;
  /** Momento en milisegundos (0 si el servidor no lo da). */
  at: number;
}

/** Lo que necesita la ventana de modos y tema de un canal. */
export interface ChannelInfo {
  channel: string;
  topic: string;
  modes: Record<string, string>;
  /** Modos de lista que admite el servidor (b, e, I, q…). */
  listModes: string;
  /** Modos sencillos y con parámetro que admite el servidor. */
  flagModes: string;
  paramModes: string;
  /** Tu prefijo en el canal (@, %, +…), vacío si no tienes ninguno. */
  myPrefix: string;
}

export interface ChannelListEntry {
  name: string;
  users: number;
  topic: string;
}

export type UiEvent =
  | ({ type: 'session' } & SessionInfo)
  | { type: 'session:remove'; sid: string }
  | { type: 'buffer:add'; sid: string; buffer: string; bufferType: BufferType }
  | { type: 'buffer:remove'; sid: string; buffer: string }
  | { type: 'buffer:clear'; sid: string; buffer: string }
  | { type: 'activate'; sid: string; buffer: string }
  | { type: 'line'; sid: string; buffer: string; line: Line }
  | { type: 'nicks'; sid: string; buffer: string; nicks: NickEntry[] }
  | { type: 'topic'; sid: string; buffer: string; topic: string }
  | { type: 'typing'; sid: string; buffer: string; nick: string; state: string }
  | { type: 'react'; sid: string; buffer: string; nick: string; emoji: string; msgid: string }
  | { type: 'dcc'; dcc: DccInfo }
  | { type: 'dialog'; name: string; view: DialogView | null }
  | { type: 'chanlist'; sid: string; channels: ChannelListEntry[] }
  | { type: 'chanlist:open'; sid: string }
  | { type: 'chanlist:progress'; sid: string; count: number }
  | { type: 'chanlist:error'; sid: string; text: string }
  /** La red no da la lista a quien acaba de llegar: se pedirá sola dentro de `seconds` (hay que llevar `need` conectado). */
  | { type: 'chanlist:wait'; sid: string; seconds: number; need: number }
  | { type: 'chancentral:open'; sid: string; channel: string }
  | { type: 'chanmodes'; sid: string; channel: string; modes: Record<string, string> }
  | { type: 'modelist'; sid: string; channel: string; mode: string; entries: ModeListEntry[]; error?: string }
  | { type: 'lastban'; sid: string; channel: string; mask: string | null }
  | { type: 'scripts' }
  | { type: 'certs'; certs: CertInfo[] }
  | { type: 'networks'; networks: NetworkConfig[] }
  | { type: 'settings'; settings: Settings };

export interface Snapshot {
  sessions: (SessionInfo & { buffers: { name: string; type: BufferType; topic: string; nicks: NickEntry[]; lastBan?: string }[] })[];
  settings: Settings;
  networks: NetworkConfig[];
  /** Certificados de cliente guardados (sin sus claves). */
  certs: CertInfo[];
  dccs: DccInfo[];
  /** Ventanas personalizadas creadas por scripts (/window @nombre). */
  windows: string[];
  /** Diálogos de scripts abiertos. */
  dialogs: DialogView[];
  /** «Onda IRC 0.9.0» (para Ayuda > Acerca de). */
  version?: string;
}

export interface ScriptInfo {
  name: string;
  source: string;
  warnings: string[];
}
