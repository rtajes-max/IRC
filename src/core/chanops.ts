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
