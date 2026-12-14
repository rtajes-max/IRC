/**
 * Lógica de la interfaz que no toca el DOM: teclado de la caja de texto, historial, menciones,
 * canales recientes y lista de canales. Va aparte para poder probarla con vitest.
 */
import type { ChannelListEntry, Line } from '../core/types';

/**
 * ¿Cuenta esta línea como mensaje sin leer (y puede avisar si te nombra)? Solo lo que otra persona dice ahora:
 * ni lo tuyo, ni lo que trae el historial, ni los sucesos del canal (entradas, salidas, cambios de tema…).
 */
export function countsAsUnread(line: Pick<Line, 'kind' | 'self' | 'history'>): boolean {
  return (line.kind === 'msg' || line.kind === 'action' || line.kind === 'notice') && !line.self && !line.history;
}

/** Códigos de formato de mIRC que se insertan con Ctrl+letra en la caja de texto. */
export const FORMAT_CODES: Readonly<Record<string, string>> = {
  b: '\x02', // negrita
  u: '\x1f', // subrayado
  i: '\x1d', // cursiva
  o: '\x0f', // quitar formato
  r: '\x16', // invertir
  k: '\x03', // color
};

/** Nombres de los 16 colores de mIRC, en el orden de sus números. */
export const COLOR_NAMES = [
  'Blanco', 'Negro', 'Azul marino', 'Verde', 'Rojo', 'Granate', 'Morado', 'Naranja',
  'Amarillo', 'Verde lima', 'Verde azulado', 'Cian', 'Azul', 'Rosa', 'Gris', 'Gris claro',
] as const;

export interface KeyLike {
  key: string;
  ctrlKey: boolean;
  shiftKey: boolean;
  altKey: boolean;
  metaKey: boolean;
}

/** Código de formato para Ctrl+B/U/I/O/R/K (sin Mayús, Alt ni Meta), o null si la tecla es otra. */
export function formatCode(e: KeyLike): string | null {
  if (!e.ctrlKey || e.shiftKey || e.altKey || e.metaKey) return null;
  return FORMAT_CODES[e.key.toLowerCase()] ?? null;
}

/**
 * La caja de texto deja pasar sin tocarla toda combinación con Alt (también AltGr, que en Windows llega
 * como Ctrl+Alt), con Meta o con Ctrl que no sea de formato: Alt+↑/↓ cambian de ventana sin traer el
 * historial, y Ctrl+Z/X/C/V/A siguen con su comportamiento normal.
 */
export function inputIgnores(e: KeyLike): boolean {
  return e.altKey || e.metaKey || (e.ctrlKey && !formatCode(e));
}

/**
 * Tab completa un nick solo si justo antes del cursor hay un trozo de palabra o si ya hay un ciclo de
 * completado en marcha. Si no, Tab sale de la caja como en cualquier otro campo (no hay trampa de foco).
 */
export function shouldComplete(beforeCaret: string, cycling: boolean): boolean {
  return cycling || /\S$/.test(beforeCaret);
}

/** Historial de líneas enviadas (compartido) y posición y borrador de cada caja. */
export interface HistoryCursor {
  /** -1: en el borrador; 0: la línea más reciente… */
  pos: number;
  /** Lo que había escrito antes de recorrer el historial. */
  draft: string;
}

/**
 * Un paso por el historial (dir = 1 hacia atrás con ↑, -1 hacia delante con ↓). Devuelve el texto que
 * debe quedar en la caja o null si no hay a dónde ir. Al salir del borrador lo guarda y al volver lo repone.
 */
export function historyStep(items: readonly string[], cur: HistoryCursor, current: string, dir: 1 | -1): string | null {
  const next = cur.pos + dir;
  if (next < -1 || next >= items.length) return null;
  if (cur.pos === -1) cur.draft = current;
  cur.pos = next;
  return next === -1 ? cur.draft : items[next];
}

/** Pone «ana: » al principio del texto sin borrar nada (y sin repetirlo si ya está). */
export function withMention(text: string, nick: string, suffix = ':'): string {
  const head = `${nick}${suffix.trimEnd()} `;
  if (text.toLowerCase().startsWith(head.toLowerCase())) return text;
  return head + text.replace(/^\s+/, '');
}

/** Normaliza lo escrito en «Entrar en un canal»: «ayuda, #musica» → «#ayuda,#musica». */
export function normalizeChannels(text: string, chantypes = '#&!+'): string {
  return text
    .split(/[\s,]+/)
    .filter(Boolean)
    .map((c) => (chantypes.includes(c[0]) ? c : '#' + c))
    .join(',');
}

/** Añade un canal al principio de la lista de recientes, sin repetir (sin distinguir mayúsculas). */
export function pushRecent(list: readonly string[], name: string, max = 10): string[] {
  const k = name.toLowerCase();
  return [name, ...list.filter((x) => x.toLowerCase() !== k)].slice(0, max);
}

export type ChanSortKey = 'name' | 'users' | 'topic';
export interface ChanSort {
  key: ChanSortKey;
  dir: 1 | -1;
}

/** Canales que no son de conversación y no se ofrecen en la lista (como el &SERVER de ngircd). */
export const HIDDEN_CHANNELS = /^&server$/i;

/** Lista de canales filtrada y ordenada. El filtro busca en el nombre y en el tema (ya sin formato). */
export function visibleChannels(
  all: readonly ChannelListEntry[],
  filter: string,
  sort: ChanSort,
  plainTopic: (t: string) => string = (t) => t,
): ChannelListEntry[] {
  const q = filter.trim().toLowerCase();
  const out = all.filter(
    (c) => !HIDDEN_CHANNELS.test(c.name) && (!q || c.name.toLowerCase().includes(q) || plainTopic(c.topic).toLowerCase().includes(q)),
  );
  const cmp: Record<ChanSortKey, (a: ChannelListEntry, b: ChannelListEntry) => number> = {
    name: (a, b) => a.name.localeCompare(b.name, 'es', { sensitivity: 'base' }),
    users: (a, b) => a.users - b.users,
    topic: (a, b) => plainTopic(a.topic).localeCompare(plainTopic(b.topic), 'es', { sensitivity: 'base' }),
  };
  return out.sort((a, b) => sort.dir * cmp[sort.key](a, b) || a.name.localeCompare(b.name, 'es', { sensitivity: 'base' }));
}

/** Al pulsar una cabecera: la misma columna invierte el orden; otra empieza por su orden natural. */
export function nextSort(cur: ChanSort, key: ChanSortKey): ChanSort {
  if (cur.key === key) return { key, dir: cur.dir === 1 ? -1 : 1 };
  return { key, dir: key === 'users' ? -1 : 1 };
}

// ------------------------------------------------------------- certificados de cliente

const shortDate = (ms: number): string => {
  const d = new Date(ms);
  return `${String(d.getDate()).padStart(2, '0')}/${String(d.getMonth() + 1).padStart(2, '0')}/${d.getFullYear()}`;
};

/** Cómo se nombra un certificado guardado en una lista: su nombre y el principio de la huella, que es lo que distingue a dos con el mismo nombre. */
export function certLabel(c: { name: string; fp: string; locked?: boolean }): string {
  return `${c.name} · ${c.fp.slice(0, 8)}…${c.locked ? ' (no disponible)' : ''}`;
}

/** Los datos de un certificado en una línea: su clave, cuándo se guardó y hasta cuándo vale. */
export function certMeta(c: { keyType: string; created: number; expires: number }, now = Date.now()): string {
  const parts = [c.keyType];
  if (c.created) parts.push(`guardado el ${shortDate(c.created)}`);
  parts.push(c.expires < now ? `caducó el ${shortDate(c.expires)}` : `vale hasta el ${shortDate(c.expires)}`);
  return parts.join(' · ');
}
