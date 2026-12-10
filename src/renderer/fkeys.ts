/**
 * Teclas de función del usuario (F, Mayús+F y Ctrl+F), sin DOM: qué teclas se pueden asignar, cuáles avisan,
 * la plantilla de operador y la sustitución de $snick, $chan y $me. app.ts y dialogs.ts lo usan; vitest lo prueba.
 */

/** Modificadores de la rejilla: '' = F sola, 'S' = Mayús+F, 'C' = Ctrl+F (los nombres que guarda Settings.fkeys). */
export const FKEY_MODS = [
  { id: '', label: '' },
  { id: 'S', label: 'Mayús+' },
  { id: 'C', label: 'Ctrl+' },
] as const;

export const FKEY_NUMBERS = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12];

/** Nombre visible de una tecla guardada: 'SF5' → «Mayús+F5». */
export function fkeyLabel(id: string): string {
  const m = /^([SC]?)F(\d+)$/.exec(id);
  if (!m) return id;
  return `${FKEY_MODS.find((x) => x.id === m[1])!.label}F${m[2]}`;
}

/** Teclas que nunca se asignan: abren la barra de menús o el menú contextual, o son el alias fijo del salto entre zonas. */
export const FKEY_BLOCKED: Record<string, string> = {
  F10: 'Reservada: barra de menús',
  SF10: 'Reservada: menú contextual',
  CF6: 'Reservada: saltar entre zonas',
};

/** Teclas que se pueden asignar, pero quitan algo de serie: el diálogo lo avisa. */
export const FKEY_WARN: Record<string, string> = {
  F1: 'F1 deja de abrir la ayuda de atajos (sigue en Ayuda > Atajos de teclado).',
  F6: 'F6 deja de saltar entre zonas: usa Ctrl+F6.',
  SF6: 'Mayús+F6 deja de saltar a la zona anterior: usa Ctrl+Mayús+F6.',
};

/** Plantilla de operador (D10): no usa F6 ni F10. Actúa sobre los nicks seleccionados en la lista. */
export const OPERATOR_TEMPLATE: Record<string, string> = {
  F5: '/op $chan $snick',
  F7: '/deop $chan $snick',
  F8: '/voice $chan $snick',
  F9: '/devoice $chan $snick',
  // Sin motivo: el core usa el «Motivo de expulsión por defecto» de Ajustes, sin preguntar.
  SF5: '/kick $chan $snick',
  SF9: '/kb $chan $snick',
};

/** Todas las teclas de la rejilla, en orden (F1, Mayús+F1, Ctrl+F1, F2…). */
export function fkeyIds(): string[] {
  return FKEY_NUMBERS.flatMap((n) => FKEY_MODS.map((m) => `${m.id}F${n}`));
}

export interface FkeyEvent {
  key: string;
  ctrlKey: boolean;
  shiftKey: boolean;
  altKey: boolean;
  metaKey?: boolean;
}

/** Tecla guardada que corresponde a una pulsación ('F5', 'SF5', 'CF5'), o undefined (Alt, Ctrl+Mayús, reservadas). */
export function fkeyId(e: FkeyEvent): string | undefined {
  if (!/^F([1-9]|1[0-2])$/.test(e.key) || e.altKey || e.metaKey || (e.ctrlKey && e.shiftKey)) return undefined;
  const id = (e.ctrlKey ? 'C' : e.shiftKey ? 'S' : '') + e.key;
  return FKEY_BLOCKED[id] ? undefined : id;
}

/** Quita lo vacío y lo reservado antes de guardar. */
export function cleanFkeys(map: Record<string, string>): Record<string, string> {
  const out: Record<string, string> = {};
  for (const [k, v] of Object.entries(map)) {
    const t = String(v ?? '').trim();
    if (t && /^[SC]?F([1-9]|1[0-2])$/.test(k) && !FKEY_BLOCKED[k]) out[k] = t;
  }
  return out;
}

/** Avisos de las teclas asignadas que quitan algo de serie. */
export function fkeyWarnings(map: Record<string, string>): string[] {
  return Object.keys(FKEY_WARN).filter((k) => String(map[k] ?? '').trim()).map((k) => FKEY_WARN[k]);
}

export interface FkeyContext {
  /** Nicks seleccionados en la lista de usuarios de la ventana activa (sin el propio). */
  snick: string[];
  /** Canal activo, si lo es. */
  chan?: string;
  me: string;
}

/**
 * Sustituye $snick (los seleccionados, separados por comas), $chan y $me. Si el comando necesita una selección o
 * un canal que no hay, devuelve el motivo para avisar en lugar de mandar un comando cojo.
 */
export function expandFkey(cmd: string, c: FkeyContext): { text: string } | { error: string } {
  const uses = (v: string) => new RegExp(`\\$${v}(?![\\w-])`, 'i').test(cmd);
  if (uses('chan') && !c.chan) return { error: 'Abre un canal para usar esta tecla' };
  if (uses('snick') && !c.snick.length) return { error: 'Selecciona a alguien en la lista de usuarios' };
  const text = cmd.replace(/\$(snick|chan|me)(?![\w-])/gi, (_m, v: string) => {
    const name = v.toLowerCase();
    return name === 'snick' ? c.snick.join(',') : name === 'chan' ? c.chan ?? '' : c.me;
  });
  return { text };
}
