/**
 * Acciones de operador sobre un canal, sin red ni Electron: máscaras de veto, cambios de modo agrupados
 * según ISUPPORT (MODES) y expulsiones de varios nicks según TARGMAX. Lo usan el núcleo y la interfaz.
 */

/** Máscara de veto al estilo de mIRC: 0 *!usuario@máquina … 4 *!*@*.dominio. Sin máquina conocida, nick!*@*. */
export function banMask(nick: string, userhost: string | undefined, type = 2): string {
  if (!userhost || !userhost.includes('@')) return `${nick}!*@*`;
  const [user, host] = userhost.split('@') as [string, string];
  const bare = user.replace(/^[~^=+-]/, '');
  const isIp = /^[\d.]+$|:/.test(host);
  const domain = isIp ? host.replace(/[^.:]+$/, '*') : host.split('.').length > 2 ? '*.' + host.split('.').slice(1).join('.') : host;
  switch (type) {
    case 0: return `*!${user}@${host}`;
    case 1: return `*!*${bare}@${host}`;
    case 3: return `*!*${bare}@${domain}`;
    case 4: return `*!*@${domain}`;
    default: return `*!*@${host}`;
  }
}

/** ¿Es una máscara (lleva !, @ o comodines) y no un nick suelto? */
export const isMask = (s: string): boolean => /[!@*?]/.test(s);

/** Cuántos cambios de modo con parámetro admite una línea MODE (ISUPPORT MODES; 3 si no lo dice). */
export function modesPerLine(isupport: Record<string, string | undefined>): number {
  const v = isupport.MODES;
  if (v === undefined) return 3;
  if (v === '') return 12; // sin límite declarado: un tope prudente
  const n = Number(v);
  return Number.isFinite(n) && n > 0 ? Math.min(n, 12) : 3;
}

/**
 * Líneas MODE para aplicar el mismo cambio (p. ej. «+o») a varios parámetros, agrupadas de `max` en `max`:
 * modeLines('#noia', '+o', ['ana', 'luis', 'pepe'], 3) → ['MODE #noia +ooo ana luis pepe'].
 */
export function modeLines(chan: string, change: string, params: string[], max = 3): string[] {
  const sign = change[0] === '-' ? '-' : '+';
  const letter = change.replace(/^[+-]/, '')[0] ?? '';
  const list = params.filter(Boolean);
  const out: string[] = [];
  const step = Math.max(1, max);
  for (let i = 0; i < list.length; i += step) {
    const part = list.slice(i, i + step);
    out.push(`MODE ${chan} ${sign}${letter.repeat(part.length)} ${part.join(' ')}`);
  }
  return out;
}

/**
 * Cuántos destinos admite un comando según ISUPPORT TARGMAX («KICK:4», «KICK:» = sin límite).
 * Sin TARGMAX o sin el comando en él, 1: se manda un comando por destino.
 */
export function targetsPerCommand(isupport: Record<string, string | undefined>, command: string): number {
  const t = isupport.TARGMAX;
  if (t === undefined) return 1;
  for (const part of t.split(',')) {
    const [cmd, n = ''] = part.split(':');
    if (cmd?.toUpperCase() !== command.toUpperCase()) continue;
    if (n === '') return 20;
    const v = Number(n);
    return Number.isFinite(v) && v > 0 ? Math.min(v, 20) : 1;
  }
  return 1;
}

/**
 * Líneas KICK para expulsar a uno o varios nicks con el mismo motivo. Sin motivo, el KICK va sin él (el
 * servidor pone el nick de quien expulsa), en vez de repetir el nick de la víctima.
 */
export function kickLines(chan: string, nicks: string[], reason = '', max = 1): string[] {
  const list = nicks.filter(Boolean);
  const out: string[] = [];
  const step = Math.max(1, max);
  const tail = reason.trim() ? ` :${reason.trim()}` : '';
  for (let i = 0; i < list.length; i += step) out.push(`KICK ${chan} ${list.slice(i, i + step).join(',')}${tail}`);
  return out;
}

export interface ModeChange {
  add: boolean;
  mode: string;
  arg?: string;
}

/**
 * Separa una línea MODE de canal en cambios sueltos, sabiendo qué modos llevan parámetro: los de prefijo
 * (PREFIX, p. ej. «ohv») y los grupos de CHANMODES (listas siempre; «always» siempre; «onSet» al poner).
 */
export function parseModeChanges(
  modes: string,
  args: string[],
  groups: { list: string; always: string; onSet: string },
  prefixModes: string,
): ModeChange[] {
  const out: ModeChange[] = [];
  let add = true;
  let ai = 0;
  for (const m of modes) {
    if (m === '+') add = true;
    else if (m === '-') add = false;
    else if (prefixModes.includes(m) || groups.list.includes(m) || groups.always.includes(m) || (add && groups.onSet.includes(m))) {
      out.push({ add, mode: m, arg: args[ai++] });
    } else out.push({ add, mode: m });
  }
  return out;
}

/** Modos de prefijo y sus símbolos según ISUPPORT PREFIX («(qaohv)~&@%+»); por defecto «(ov)@+». */
export function parsePrefix(prefix: string | undefined): { modes: string; chars: string } {
  const m = /^\(([^)]*)\)(.*)$/.exec(prefix ?? '');
  return m && m[1].length === m[2].length ? { modes: m[1], chars: m[2] } : { modes: 'ov', chars: '@+' };
}

/** Nombre de cada rango de prefijo, con su artículo para «quitar el/la …». */
const RANKS: Record<string, [string, string]> = {
  q: ['fundador', 'el rango de fundador'], a: ['admin', 'el admin'], o: ['op', 'el op'], h: ['medio op', 'el medio op'], v: ['voz', 'la voz'],
};

/** Frases de los modos de canal sin parámetro (o con parámetro al ponerlos), en tercera persona. */
const FLAGS: Record<string, [(a?: string) => string, () => string]> = {
  t: [() => 'reserva el tema a los operadores', () => 'deja que cualquiera cambie el tema'],
  n: [() => 'cierra el canal a mensajes de fuera', () => 'abre el canal a mensajes de fuera'],
  m: [() => 'modera el canal (solo hablan op y voz)', () => 'quita la moderación del canal'],
  i: [() => 'pone el canal solo por invitación', () => 'quita el «solo por invitación»'],
  s: [() => 'hace el canal secreto', () => 'quita el secreto del canal'],
  p: [() => 'hace el canal privado', () => 'quita el privado del canal'],
  k: [(a) => (a && a !== '*' ? `pone la clave «${a}»` : 'pone una clave'), () => 'quita la clave'],
  l: [(a) => `limita el canal a ${a ?? '?'} usuarios`, () => 'quita el límite de usuarios'],
  C: [() => 'prohíbe los CTCP al canal', () => 'permite los CTCP al canal'],
  c: [() => 'prohíbe los colores', () => 'permite los colores'],
};

/** Frases de las listas de máscaras: [poner, quitar]. */
const LISTS: Record<string, [string, string]> = {
  b: ['veta a', 'quita el veto a'],
  e: ['añade una excepción de veto para', 'quita la excepción de veto de'],
  I: ['añade una invitación permanente para', 'quita la invitación permanente de'],
  q: ['silencia a', 'quita el silencio a'],
};

const enumerate = (xs: string[]): string => (xs.length < 2 ? xs.join('') : `${xs.slice(0, -1).join(', ')} y ${xs[xs.length - 1]}`);

/**
 * Un cambio de modo de canal en castellano llano, para la ventana: «luis da op a ana y pepe (+oo)»,
 * «luis te quita el op: ya no eres operador (-o)», «Vetas a *!*@host (+b)». Los cambios seguidos del mismo
 * tipo se agrupan; los modos desconocidos salen como «pone +X arg». Al final, entre paréntesis, los modos
 * tal cual, para quien los conoce.
 */
export function describeModes(
  setter: string,
  modes: string,
  args: string[],
  opts: { isMe: (nick: string) => boolean; groups: { list: string; always: string; onSet: string }; prefixModes: string },
): string {
  const changes = parseModeChanges(modes, args, opts.groups, opts.prefixModes);
  const byMe = opts.isMe(setter);
  const clauses: string[] = [];
  let i = 0;
  while (i < changes.length) {
    const ch = changes[i]!;
    const isRank = opts.prefixModes.includes(ch.mode) && ch.arg !== undefined;
    const isList = !isRank && opts.groups.list.includes(ch.mode) && ch.arg !== undefined;
    if (isRank && opts.isMe(ch.arg!)) {
      const [name, art] = RANKS[ch.mode] ?? [`+${ch.mode}`, `el +${ch.mode}`];
      const self = byMe ? (ch.add ? `te das ${name}` : `te quitas ${art}`) : ch.add ? `te da ${name}` : `te quita ${art}`;
      const tail = ch.mode === 'o' ? (ch.add ? ': ya eres operador' : ': ya no eres operador') : '';
      clauses.push(self + tail);
      i++;
      continue;
    }
    if (isRank || isList) {
      // Agrupa los siguientes cambios iguales (mismo signo y modo) sobre otros nicks o máscaras.
      const who: string[] = [ch.arg!];
      let j = i + 1;
      while (j < changes.length && changes[j]!.mode === ch.mode && changes[j]!.add === ch.add && changes[j]!.arg !== undefined && !(isRank && opts.isMe(changes[j]!.arg!))) {
        who.push(changes[j]!.arg!);
        j++;
      }
      if (isRank) {
        const [name, art] = RANKS[ch.mode] ?? [`+${ch.mode}`, `el +${ch.mode}`];
        clauses.push(ch.add ? `da ${name} a ${enumerate(who)}` : `quita ${art} a ${enumerate(who)}`);
      } else {
        const [put, take] = LISTS[ch.mode] ?? [`pone +${ch.mode}`, `quita +${ch.mode}`];
        clauses.push(`${ch.add ? put : take} ${enumerate(who)}`);
      }
      i = j;
      continue;
    }
    const f = FLAGS[ch.mode];
    clauses.push(f ? (ch.add ? f[0](ch.arg) : f[1]()) : `${ch.add ? 'pone' : 'quita'} ${ch.add ? '+' : '-'}${ch.mode}${ch.arg ? ' ' + ch.arg : ''}`);
    i++;
  }
  const raw = `(${modes.replace(/^([^+-])/, '+$1')})`;
  if (!clauses.length) return `${setter} cambia los modos ${raw}`;
  // En segunda persona si los cambia uno mismo: «da» → «das», «pone» → «pones»… (las frases empiezan por un verbo
  // en presente; las que empiezan por «te» ya están conjugadas).
  const conj = (c: string): string => (byMe && !/^te /.test(c) ? c.replace(/^(\S+)/, '$1s') : c);
  const body = enumerate(clauses.map(conj));
  return byMe ? `${body[0]!.toUpperCase()}${body.slice(1)} ${raw}` : `${setter} ${body} ${raw}`;
}
