/**
 * Servicios de cada red (los bots NickServ/ChanServ, CHaN/NiCK/CReG, X, Q…) y los menús que los usan.
 *
 * Cada red usa sus propios bots y comandos, así que hay perfiles ya preparados para los paquetes más
 * comunes y para las redes con bots propios, y el usuario puede editarlos por red.
 *
 * Los menús se escriben como los popups de mIRC: una línea por opción «Etiqueta:comando», «-» para un
 * separador y puntos al principio para los submenús. En los comandos se pueden usar:
 *   $nickbot $chanbot $regbot $memobot $operbot $hostbot  → nombre del bot de esa función en la red
 *   $chan → el canal · $nick → el usuario elegido · $me → tu nick
 *   $?="Pregunta" → se pregunta al usuario antes de enviar
 * Varios comandos se separan con « | ».
 */

export type ServiceRole = 'nick' | 'chan' | 'reg' | 'memo' | 'oper' | 'host';

export const SERVICE_ROLES: { role: ServiceRole; label: string }[] = [
  { role: 'nick', label: 'Nicks' },
  { role: 'chan', label: 'Canales' },
  { role: 'reg', label: 'Registro de canales' },
  { role: 'memo', label: 'Mensajes (memos)' },
  { role: 'oper', label: 'Operadores' },
  { role: 'host', label: 'Máscaras (vhost)' },
];

export interface ServiceProfile {
  /** Perfil del que parte (anope, atheme, ergo, hispano…). */
  id: string;
  name: string;
  bots: Partial<Record<ServiceRole, string>>;
  /** Menú de un usuario dentro de un canal. */
  user: string;
  /** Menú de la ventana de un canal. */
  channel: string;
  /** Menú de la ventana del servidor (tu cuenta, memos…). */
  server: string;
}

const ANOPE: ServiceProfile = {
  id: 'anope',
  name: 'Anope (NickServ, ChanServ, MemoServ…)',
  bots: { nick: 'NickServ', chan: 'ChanServ', memo: 'MemoServ', oper: 'OperServ', host: 'HostServ' },
  user: `Dar op:/msg $chanbot OP $chan $nick
Quitar op:/msg $chanbot DEOP $chan $nick
Dar voz:/msg $chanbot VOICE $chan $nick
Quitar voz:/msg $chanbot DEVOICE $chan $nick
-
Expulsar…:/msg $chanbot KICK $chan $nick $?="Motivo"
Vetar…:/msg $chanbot BAN $chan $nick $?="Motivo"
Quitar el veto:/msg $chanbot UNBAN $chan $nick
Expulsión automática (AKICK)…:/msg $chanbot AKICK $chan ADD $nick $?="Motivo"
-
Acceso en el canal
.Op automático (AOP):/msg $chanbot AOP $chan ADD $nick
.Voz automática (VOP):/msg $chanbot VOP $chan ADD $nick
.Quitar op automático:/msg $chanbot AOP $chan DEL $nick
.Quitar voz automática:/msg $chanbot VOP $chan DEL $nick
-
Información de su nick:/msg $nickbot INFO $nick
Enviarle un memo…:/msg $memobot SEND $nick $?="Mensaje"`,
  channel: `Información del canal:/msg $chanbot INFO $chan
Darme op:/msg $chanbot OP $chan
Invitarme:/msg $chanbot INVITE $chan
Quitarme el veto:/msg $chanbot UNBAN $chan
-
Lista de acceso:/msg $chanbot ACCESS $chan LIST
Expulsiones automáticas:/msg $chanbot AKICK $chan LIST
-
Registrar el canal…:/msg $chanbot REGISTER $chan $?="Descripción del canal"`,
  server: `Identificarme…:/msg $nickbot IDENTIFY $?="Contraseña"
Registrar mi nick…:/msg $nickbot REGISTER $?="Contraseña" $?="Correo electrónico"
Información de mi nick:/msg $nickbot INFO $me
Recuperar mi nick…:/msg $nickbot RECOVER $?="Nick" $?="Contraseña"
-
Leer mis memos:/msg $memobot LIST
Ayuda de los servicios:/msg $nickbot HELP`,
};

const ATHEME: ServiceProfile = {
  id: 'atheme',
  name: 'Atheme (Libera.Chat y otras)',
  bots: { nick: 'NickServ', chan: 'ChanServ', memo: 'MemoServ', oper: 'OperServ', host: 'HostServ' },
  user: `Dar op:/msg $chanbot OP $chan $nick
Quitar op:/msg $chanbot DEOP $chan $nick
Dar voz:/msg $chanbot VOICE $chan $nick
Quitar voz:/msg $chanbot DEVOICE $chan $nick
-
Expulsar…:/msg $chanbot KICK $chan $nick $?="Motivo"
Vetar:/msg $chanbot BAN $chan $nick
Quitar el veto:/msg $chanbot UNBAN $chan $nick
Silenciar:/msg $chanbot QUIET $chan $nick
Expulsión automática (AKICK)…:/msg $chanbot AKICK $chan ADD $nick $?="Motivo"
-
Acceso en el canal
.Op automático:/msg $chanbot FLAGS $chan $nick +O
.Voz automática:/msg $chanbot FLAGS $chan $nick +V
.Quitarle todo el acceso:/msg $chanbot FLAGS $chan $nick -*
-
Información de su cuenta:/msg $nickbot INFO $nick`,
  channel: `Información del canal:/msg $chanbot INFO $chan
Darme op:/msg $chanbot OP $chan
Invitarme:/msg $chanbot INVITE $chan
Quitarme el veto:/msg $chanbot UNBAN $chan
-
Lista de acceso:/msg $chanbot FLAGS $chan
Expulsiones automáticas:/msg $chanbot AKICK $chan LIST
-
Registrar el canal:/msg $chanbot REGISTER $chan`,
  server: `Identificarme…:/msg $nickbot IDENTIFY $?="Cuenta" $?="Contraseña"
Registrar mi nick…:/msg $nickbot REGISTER $?="Contraseña" $?="Correo electrónico"
Información de mi cuenta:/msg $nickbot INFO $me
Recuperar mi nick…:/msg $nickbot REGAIN $?="Nick" $?="Contraseña"
-
Leer mis memos:/msg $memobot LIST
Ayuda de los servicios:/msg $nickbot HELP`,
};

const ERGO: ServiceProfile = {
  id: 'ergo',
  name: 'Ergo (NickServ, ChanServ, HostServ)',
  bots: { nick: 'NickServ', chan: 'ChanServ', host: 'HostServ' },
  user: `Dar op:/msg $chanbot OP $chan $nick
Quitar op:/msg $chanbot DEOP $chan $nick
-
Acceso en el canal
.Op automático:/msg $chanbot AMODE $chan +o $nick
.Voz automática:/msg $chanbot AMODE $chan +v $nick
.Quitar el op automático:/msg $chanbot AMODE $chan -o $nick
.Quitar la voz automática:/msg $chanbot AMODE $chan -v $nick
-
Información de su cuenta:/msg $nickbot INFO $nick`,
  channel: `Información del canal:/msg $chanbot INFO $chan
Darme op:/msg $chanbot OP $chan
-
Modos automáticos (AMODE):/msg $chanbot AMODE $chan
-
Registrar el canal:/msg $chanbot REGISTER $chan`,
  server: `Identificarme…:/msg $nickbot IDENTIFY $?="Cuenta" $?="Contraseña"
Registrar mi nick…:/msg $nickbot REGISTER $?="Contraseña" $?="Correo electrónico"
Información de mi cuenta:/msg $nickbot INFO
Echar a quien usa mi nick (GHOST)…:/msg $nickbot GHOST $?="Nick"
-
Ayuda de los servicios:/msg $nickbot HELP`,
};

/** IRC-Hispano / ChatHispano: CHaN, NiCK, CReG, MeMO (según su manual del fundador). */
const HISPANO: ServiceProfile = {
  id: 'hispano',
  name: 'IRC-Hispano / ChatHispano (CHaN, NiCK, CReG…)',
  bots: { nick: 'NiCK', chan: 'CHaN', reg: 'CReG', memo: 'MeMO', oper: 'OPeR' },
  user: `Dar op:/msg $chanbot OP $chan $nick
Quitar op:/msg $chanbot DEOP $chan $nick
Dar voz:/msg $chanbot VOICE $chan $nick
Quitar voz:/msg $chanbot DEVOICE $chan $nick
-
Expulsión automática (AKICK)…:/msg $chanbot AKICK $chan ADD $nick!*@* $?="Motivo"
Quitar la expulsión automática:/msg $chanbot AKICK $chan DEL $nick!*@*
-
Acceso en el canal
.Dar acceso…:/msg $chanbot ACCESS $chan ADD $nick $?="Nivel (p. ej. 300)"
.Quitar el acceso:/msg $chanbot ACCESS $chan DEL $nick`,
  channel: `Identificarme como fundador…:/msg $chanbot IDENTIFY $chan $?="Contraseña del canal"
Invitarme:/msg $chanbot INVITE $chan
Quitarme el veto:/msg $chanbot UNBAN $chan
-
Lista de acceso:/msg $chanbot ACCESS $chan LIST
Expulsiones automáticas:/msg $chanbot AKICK $chan LIST
Niveles de acceso:/msg $chanbot LEVELS $chan LIST
-
Estado del registro:/msg $regbot ESTADO $chan
Registrar el canal…:/msg $regbot REGISTRA $chan $?="Contraseña del canal" $?="Descripción"`,
  server: `Identificarme…:/msg $nickbot IDENTIFY $?="Contraseña"
-
Ayuda de nicks:/msg $nickbot HELP
Ayuda de canales:/msg $chanbot HELP
Ayuda del registro de canales:/msg $regbot HELP`,
};

/** ChatZona: NiCK, CHaN y CReG (según sus páginas de ayuda). */
const CHATZONA: ServiceProfile = {
  ...HISPANO,
  id: 'chatzona',
  name: 'ChatZona (NiCK, CHaN, CReG)',
  bots: { nick: 'NiCK', chan: 'CHaN', reg: 'CReG' },
  server: `Identificarme…:/msg $nickbot IDENTIFY $?="Contraseña"
Registrar mi nick…:/msg $nickbot REGISTER $?="Correo electrónico"
Estado de mi nick:/msg $nickbot STATUS $me
-
Ayuda de nicks:/msg $nickbot HELP
Ayuda de canales:/msg $chanbot HELP
Ayuda del registro de canales:/msg $regbot HELP`,
};

/** Undernet: el bot X (CService). */
const UNDERNET: ServiceProfile = {
  id: 'undernet',
  name: 'Undernet (X)',
  bots: { chan: 'X' },
  user: `Dar op:/msg $chanbot OP $chan $nick
Quitar op:/msg $chanbot DEOP $chan $nick
Dar voz:/msg $chanbot VOICE $chan $nick
Quitar voz:/msg $chanbot DEVOICE $chan $nick
-
Expulsar…:/msg $chanbot KICK $chan $nick $?="Motivo"
Vetar…:/msg $chanbot BAN $chan $nick!*@* $?="Motivo"
Quitar el veto:/msg $chanbot UNBAN $chan $nick!*@*
-
Darle acceso…:/msg $chanbot ADDUSER $chan $nick $?="Nivel (100 op, 25 voz)"`,
  channel: `Información del canal:/msg $chanbot CHANINFO $chan
Darme op:/msg $chanbot OP $chan
Invitarme:/msg $chanbot INVITE $chan
-
Lista de acceso:/msg $chanbot ACCESS $chan *
Lista de vetos:/msg $chanbot LBANLIST $chan *`,
  server: `Identificarme…:/msg x@channels.undernet.org LOGIN $?="Usuario" $?="Contraseña"
Ayuda de X:/msg $chanbot HELP`,
};

/** QuakeNet: el bot Q. */
const QUAKENET: ServiceProfile = {
  id: 'quakenet',
  name: 'QuakeNet (Q)',
  bots: { nick: 'Q', chan: 'Q' },
  user: `Dar op:/msg $chanbot OP $chan $nick
Quitar op:/msg $chanbot DEOP $chan $nick
Dar voz:/msg $chanbot VOICE $chan $nick
Quitar voz:/msg $chanbot DEVOICE $chan $nick
-
Veto permanente…:/msg $chanbot PERMBAN $chan $nick!*@* $?="Motivo"
-
Acceso en el canal
.Op automático:/msg $chanbot CHANLEV $chan $nick +ao
.Voz automática:/msg $chanbot CHANLEV $chan $nick +av
.Quitarle el acceso:/msg $chanbot CHANLEV $chan $nick -aov`,
  channel: `Información del canal:/msg $chanbot CHANFLAGS $chan
Darme op:/msg $chanbot OP $chan
Invitarme:/msg $chanbot INVITE $chan
-
Lista de acceso:/msg $chanbot CHANLEV $chan
Lista de vetos:/msg $chanbot BANLIST $chan`,
  server: `Identificarme…:/msg Q@CServe.quakenet.org AUTH $?="Usuario" $?="Contraseña"
Ayuda de Q:/msg $chanbot HELP`,
};

const NONE: ServiceProfile = {
  id: 'none',
  name: 'Sin servicios (EFnet, IRCnet…)',
  bots: {},
  user: '',
  channel: '',
  server: '',
};

export const SERVICE_PRESETS: ServiceProfile[] = [ANOPE, ATHEME, ERGO, HISPANO, CHATZONA, UNDERNET, QUAKENET, NONE];

export function presetById(id: string): ServiceProfile {
  return SERVICE_PRESETS.find((p) => p.id === id) ?? ANOPE;
}

/** Elige el perfil por el nombre de la red y el programa del servidor; si no se reconoce, Anope. */
export function detectServices(names: string[], serverVersion = ''): string {
  const n = names.join(' ').toLowerCase();
  const v = serverVersion.toLowerCase();
  if (/hispano/.test(n)) return 'hispano';
  if (/chatzona/.test(n)) return 'chatzona';
  if (/undernet/.test(n)) return 'undernet';
  if (/quakenet/.test(n)) return 'quakenet';
  if (/libera/.test(n)) return 'atheme';
  if (/\befnet\b|\bircnet\b/.test(n)) return 'none';
  if (/ergo|oragono/.test(v)) return 'ergo';
  return 'anope';
}

/** Clave con la que se guarda la personalización de una red. */
export const serviceKey = (network: string) => network.trim().toLowerCase();

export type ServiceMenuEntry = { label: string; command?: string; children?: ServiceMenuEntry[] } | null;

/** Lee un menú escrito como los popups de mIRC (puntos para los submenús, «-» separador). */
export function parseServiceMenu(text: string): ServiceMenuEntry[] {
  const root: ServiceMenuEntry[] = [];
  const stack: ServiceMenuEntry[][] = [root];
  for (const raw of text.split(/\r?\n/)) {
    if (!raw.trim() || raw.trim().startsWith(';')) continue;
    const depth = /^\.*/.exec(raw)![0].length;
    const line = raw.slice(depth).trim();
    while (stack.length > depth + 1) stack.pop();
    const list = stack[Math.min(depth, stack.length - 1)]!;
    if (line === '-') {
      list.push(null);
      continue;
    }
    const i = line.indexOf(':');
    if (i === -1) {
      const sub: ServiceMenuEntry = { label: line, children: [] };
      list.push(sub);
      stack.push(sub.children!);
    } else list.push({ label: line.slice(0, i).trim(), command: line.slice(i + 1).trim() });
  }
  return root;
}

/** Preguntas ($?="…") que lleva un comando, en orden. */
export function servicePrompts(command: string): string[] {
  return [...command.matchAll(/\$\?="([^"]*)"/g)].map((m) => m[1]!);
}

/** Sustituye los bots, el canal, el nick y las respuestas en un comando del menú. */
export function fillServiceCommand(
  command: string,
  vars: { bots: Partial<Record<ServiceRole, string>>; chan?: string; nick?: string; me?: string; answers?: string[] },
): string[] {
  let k = 0;
  const filled = command
    .replace(/\$\?="[^"]*"/g, () => (vars.answers?.[k++] ?? '').trim())
    .replace(/\$(nickbot|chanbot|regbot|memobot|operbot|hostbot|chan|nick|me)\b/g, (_, v: string) => {
      if (v.endsWith('bot')) return vars.bots[v.slice(0, -3) as ServiceRole] ?? '';
      return (v === 'chan' ? vars.chan : v === 'nick' ? vars.nick : vars.me) ?? '';
    });
  return filled
    .split(/\s\|\s/)
    .map((c) => c.replace(/\s+/g, ' ').trim())
    .filter(Boolean)
    .map((c) => (c.startsWith('/') ? c : '/' + c));
}

/** ¿Usa el comando algo que no hay (canal fuera de un canal, nick sin usuario, bot que la red no tiene)? */
export function serviceCommandUsable(command: string, vars: { bots: Partial<Record<ServiceRole, string>>; chan?: string; nick?: string }): boolean {
  for (const m of command.matchAll(/\$(nickbot|chanbot|regbot|memobot|operbot|hostbot|chan|nick)\b/g)) {
    const v = m[1]!;
    if (v.endsWith('bot') ? !vars.bots[v.slice(0, -3) as ServiceRole] : v === 'chan' ? !vars.chan : !vars.nick) return false;
  }
  return true;
}

/** ¿Es `target` un bot de servicios de la red (los del perfil, o cualquier *Serv)? Admite «NickServ@services.red». */
export function isServiceBot(target: string, bots: Partial<Record<ServiceRole, string>>): boolean {
  const name = target.split('@')[0]!.toLowerCase();
  if (!name) return false;
  return Object.values(bots).some((b) => !!b && b.toLowerCase() === name) || /^[a-z]+serv$/i.test(name);
}

/**
 * Texto de una orden a un bot de servicios tal como se enseña (eco «-> *NickServ* …»): sin la contraseña de
 * IDENTIFY, REGISTER, LOGIN, AUTH, GHOST, RECOVER, RELEASE, REGAIN, DROP ni SET PASSWORD.
 */
export function maskServiceSecret(text: string): string {
  const set = /^(\s*SET\s+PASSWORD\s+)\S.*$/i.exec(text);
  if (set) return set[1] + '••••••';
  const m = /^(\s*(?:IDENTIFY|ID|LOGIN|AUTH|REGISTER|GHOST|RECOVER|RELEASE|REGAIN|DROP)\b)(\s+\S.*)?$/i.exec(text);
  return m ? m[1] + (m[2] ? ' ••••••' : '') : text;
}

// ------------------------------------------------- edición de menús línea a línea (editor visual)

/** Una línea de un menú de servicios: entrada con comando, submenú (sin comando) o separador, con su nivel. */
export interface PopupLine {
  depth: number;
  kind: 'item' | 'sub' | 'sep';
  label: string;
  command: string;
}

/** Lee el texto de un menú (sintaxis de popups de mIRC) como lista de líneas; ignora vacías y comentarios. */
export function popupLines(text: string): PopupLine[] {
  const out: PopupLine[] = [];
  for (const raw of text.split(/\r?\n/)) {
    if (!raw.trim() || raw.trim().startsWith(';')) continue;
    const depth = /^\.*/.exec(raw)![0].length;
    // Un nivel no puede saltar más de uno por encima del anterior (como hace el lector del menú).
    const d = Math.min(depth, out.length ? out[out.length - 1]!.depth + (out[out.length - 1]!.kind === 'sub' ? 1 : 0) : 0);
    const line = raw.slice(depth).trim();
    if (line === '-') out.push({ depth: d, kind: 'sep', label: '', command: '' });
    else {
      const i = line.indexOf(':');
      if (i === -1) out.push({ depth: d, kind: 'sub', label: line, command: '' });
      else out.push({ depth: d, kind: 'item', label: line.slice(0, i).trim(), command: line.slice(i + 1).trim() });
    }
  }
  return out;
}

/** Escribe las líneas de vuelta en la sintaxis de popups. */
export function popupText(lines: PopupLine[]): string {
  return lines
    .map((l) => '.'.repeat(l.depth) + (l.kind === 'sep' ? '-' : l.kind === 'sub' ? l.label : `${l.label}:${l.command}`))
    .join('\n');
}

/** Fin (exclusivo) del bloque de la línea i: ella y, si es un submenú, todo lo que cuelga de él. */
export function popupBlockEnd(lines: PopupLine[], i: number): number {
  let j = i + 1;
  while (j < lines.length && lines[j]!.depth > lines[i]!.depth) j++;
  return j;
}

/** Hermano anterior de la línea i dentro del mismo submenú (índice de su inicio) o -1. */
function prevSibling(lines: PopupLine[], i: number): number {
  const d = lines[i]!.depth;
  for (let j = i - 1; j >= 0; j--) {
    if (lines[j]!.depth < d) return -1;
    if (lines[j]!.depth === d) return j;
  }
  return -1;
}

/**
 * Mueve la línea i (con su submenú, si lo es) una posición arriba o abajo dentro de su submenú. Devuelve las
 * líneas nuevas y dónde ha quedado, o null si no se puede mover.
 */
export function popupMove(lines: PopupLine[], i: number, dir: -1 | 1): { lines: PopupLine[]; index: number } | null {
  if (dir < 0) {
    const p = prevSibling(lines, i);
    if (p < 0) return null;
    const end = popupBlockEnd(lines, i);
    const out = [...lines.slice(0, p), ...lines.slice(i, end), ...lines.slice(p, i), ...lines.slice(end)];
    return { lines: out, index: p };
  }
  const end = popupBlockEnd(lines, i);
  if (end >= lines.length || lines[end]!.depth !== lines[i]!.depth) return null;
  const nextEnd = popupBlockEnd(lines, end);
  const out = [...lines.slice(0, i), ...lines.slice(end, nextEnd), ...lines.slice(i, end), ...lines.slice(nextEnd)];
  return { lines: out, index: i + (nextEnd - end) };
}

/**
 * Mete la línea i en el submenú que tiene justo encima (al final de él) o la saca al nivel de su submenú padre
 * (justo después de él). Null si no se puede.
 */
export function popupIndent(lines: PopupLine[], i: number, dir: -1 | 1): { lines: PopupLine[]; index: number } | null {
  const end = popupBlockEnd(lines, i);
  const block = lines.slice(i, end);
  const shift = (b: PopupLine[], by: number) => b.map((l) => ({ ...l, depth: l.depth + by }));
  if (dir > 0) {
    const p = prevSibling(lines, i);
    if (p < 0 || lines[p]!.kind !== 'sub') return null;
    // El bloque ya va justo después del submenú anterior (y de sus hijos): basta con bajarlo un nivel.
    return { lines: [...lines.slice(0, i), ...shift(block, 1), ...lines.slice(end)], index: i };
  }
  if (lines[i]!.depth === 0) return null;
  let parent = i - 1;
  while (parent >= 0 && lines[parent]!.depth >= lines[i]!.depth) parent--;
  const rest = [...lines.slice(0, i), ...lines.slice(end)];
  const at = popupBlockEnd(rest, parent);
  return { lines: [...rest.slice(0, at), ...shift(block, -1), ...rest.slice(at)], index: at };
}
