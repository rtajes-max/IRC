/**
 * Tabla única de atajos de teclado. La usan el `keydown` global de app.ts, la columna de atajos de los menús
 * y el diálogo Ayuda > Atajos de teclado. Sin DOM, para poder probarla con vitest (teclas repetidas, choques
 * con las letras de la barra de menús o con el formato de mIRC).
 *
 * Las teclas se escriben como se ven en la interfaz: «Ctrl+Mayús+J», «Alt+E», «Ctrl++», «F6». Se comparan con
 * `e.key` (no con `e.code`), así que valen en cualquier distribución de teclado.
 */

export type ShortcutSection = 'Ventanas' | 'Canales y conversaciones' | 'Conexión' | 'Herramientas' | 'Vista' | 'Menús' | 'Escritura' | 'Edición';

export interface Shortcut {
  /** Acción (la misma que usan los menús con ctx.run). */
  id: string;
  /** Teclas, la primera es la que se muestra en los menús. */
  keys: string[];
  /** Qué hace, para la ayuda. */
  label: string;
  section: ShortcutSection;
  /**
   * La gestiona otro sitio (el navegador, la caja de texto, la barra de menús o el motor de menús): sale en la
   * ayuda y cuenta para detectar teclas repetidas, pero el `keydown` global no la ejecuta.
   */
  builtin?: boolean;
  /** También funciona con un diálogo abierto (el zoom). */
  always?: boolean;
}

export const SHORTCUTS: Shortcut[] = [
  // Ventanas
  { id: 'nextWin', keys: ['Ctrl+Tab', 'Alt+↓'], label: 'Siguiente ventana', section: 'Ventanas' },
  { id: 'prevWin', keys: ['Ctrl+Mayús+Tab', 'Alt+↑'], label: 'Ventana anterior', section: 'Ventanas' },
  { id: 'nextActive', keys: ['Ctrl+.'], label: 'Siguiente ventana con actividad (primero las menciones)', section: 'Ventanas' },
  { id: 'goto', keys: ['Ctrl+G'], label: 'Ir a una ventana por su nombre', section: 'Ventanas' },
  ...[1, 2, 3, 4, 5, 6, 7, 8, 9].map((n): Shortcut => ({
    id: `win${n}`, keys: [`Ctrl+${n}`], label: `Ir a la ventana ${n} (en el orden de la barra de pestañas)`, section: 'Ventanas',
  })),
  { id: 'closeWin', keys: ['Ctrl+W'], label: 'Cerrar la ventana (en un canal, salir de él)', section: 'Ventanas' },
  { id: 'zoneNext', keys: ['F6', 'Ctrl+F6'], label: 'Saltar a la zona siguiente (botones, pestañas, conversación, usuarios, caja…)', section: 'Ventanas' },
  { id: 'zonePrev', keys: ['Mayús+F6', 'Ctrl+Mayús+F6'], label: 'Saltar a la zona anterior', section: 'Ventanas' },
  // Canales y conversaciones
  { id: 'join', keys: ['Ctrl+J'], label: 'Entrar en un canal', section: 'Canales y conversaciones' },
  { id: 'chanList', keys: ['Ctrl+Mayús+J'], label: 'Lista de canales de la red', section: 'Canales y conversaciones' },
  { id: 'query', keys: ['Ctrl+P'], label: 'Conversación privada', section: 'Canales y conversaciones' },
  { id: 'chanCentral', keys: ['Ctrl+M'], label: 'Modos y tema del canal', section: 'Canales y conversaciones' },
  { id: 'clear', keys: ['Ctrl+L'], label: 'Limpiar la ventana', section: 'Canales y conversaciones' },
  { id: 'find', keys: ['Ctrl+F'], label: 'Buscar en esta ventana', section: 'Canales y conversaciones' },
  { id: 'logs', keys: ['Ctrl+Mayús+F'], label: 'Buscar en el historial (registros)', section: 'Canales y conversaciones' },
  // Conexión
  { id: 'away', keys: ['Ctrl+Mayús+A'], label: 'Ausente / volver', section: 'Conexión' },
  { id: 'servers', keys: ['Alt+E'], label: 'Servidores', section: 'Conexión' },
  { id: 'quit', keys: ['Ctrl+Q'], label: 'Salir de Onda (pregunta si hay conexiones)', section: 'Conexión' },
  // Herramientas
  { id: 'settings', keys: ['Alt+O', 'Ctrl+,'], label: 'Ajustes', section: 'Herramientas' },
  { id: 'scripts', keys: ['Alt+R'], label: 'Scripts', section: 'Herramientas' },
  { id: 'help', keys: ['F1'], label: 'Atajos de teclado (esta lista)', section: 'Herramientas' },
  // Vista
  { id: 'zoomIn', keys: ['Ctrl++', 'Ctrl+='], label: 'Aumentar el tamaño', section: 'Vista', always: true },
  { id: 'zoomOut', keys: ['Ctrl+-'], label: 'Reducir el tamaño', section: 'Vista', always: true },
  { id: 'zoomReset', keys: ['Ctrl+0'], label: 'Tamaño normal', section: 'Vista', always: true },
  // Menús (los gestionan la barra de menús y el motor de menús)
  { id: 'menubar', keys: ['F10', 'Alt'], label: 'Ir a la barra de menús (Alt: al soltarla)', section: 'Menús', builtin: true },
  { id: 'menubarLetter', keys: ['Alt+S', 'Alt+C', 'Alt+V', 'Alt+H', 'Alt+N', 'Alt+Y'], label: 'Abrir Servidor, Canal, Ver, Herramientas, Ventana o Ayuda', section: 'Menús', builtin: true },
  { id: 'contextMenu', keys: ['Mayús+F10', 'Menú'], label: 'Menú contextual de lo que tiene el foco', section: 'Menús', builtin: true },
  { id: 'menuClose', keys: ['Esc'], label: 'Cerrar el menú o el diálogo', section: 'Menús', builtin: true },
  // Escritura (los gestiona la caja de texto)
  { id: 'send', keys: ['Intro', 'Ctrl+Intro'], label: 'Enviar', section: 'Escritura', builtin: true },
  { id: 'newline', keys: ['Mayús+Intro'], label: 'Nueva línea', section: 'Escritura', builtin: true },
  { id: 'complete', keys: ['Tab'], label: 'Completar un nick (tras un trozo de palabra)', section: 'Escritura', builtin: true },
  { id: 'history', keys: ['↑', '↓'], label: 'Mensajes enviados antes', section: 'Escritura', builtin: true },
  { id: 'fmtBold', keys: ['Ctrl+B'], label: 'Negrita', section: 'Escritura', builtin: true },
  { id: 'fmtItalic', keys: ['Ctrl+I'], label: 'Cursiva', section: 'Escritura', builtin: true },
  { id: 'fmtUnderline', keys: ['Ctrl+U'], label: 'Subrayado', section: 'Escritura', builtin: true },
  { id: 'fmtColor', keys: ['Ctrl+K'], label: 'Color (con paleta)', section: 'Escritura', builtin: true },
  { id: 'fmtReverse', keys: ['Ctrl+R'], label: 'Invertir', section: 'Escritura', builtin: true },
  { id: 'fmtPlain', keys: ['Ctrl+O'], label: 'Quitar formato', section: 'Escritura', builtin: true },
  // Edición (del sistema)
  { id: 'undo', keys: ['Ctrl+Z'], label: 'Deshacer', section: 'Edición', builtin: true },
  { id: 'cut', keys: ['Ctrl+X'], label: 'Cortar', section: 'Edición', builtin: true },
  { id: 'copy', keys: ['Ctrl+C'], label: 'Copiar', section: 'Edición', builtin: true },
  { id: 'paste', keys: ['Ctrl+V'], label: 'Pegar', section: 'Edición', builtin: true },
  { id: 'selectAll', keys: ['Ctrl+A'], label: 'Seleccionar todo', section: 'Edición', builtin: true },
];

/** Letras de la barra de menús (Alt+letra): Servidor, Canal, Ver, Herramientas, Ventana, Ayuda. */
export const MENUBAR_LETTERS = ['s', 'c', 'v', 'h', 'n', 'y'];
/** Ctrl+letra del formato de mIRC: solo sirven para formato, en ningún caso para otra cosa. */
export const FORMAT_LETTERS = ['b', 'u', 'i', 'o', 'r', 'k'];

export interface Combo {
  ctrl: boolean;
  shift: boolean;
  alt: boolean;
  /** Valor de `e.key` en minúsculas («j», «tab», «f6», «+», «arrowdown»). */
  key: string;
}

const NAMES: Record<string, string> = {
  '↑': 'arrowup', '↓': 'arrowdown', '←': 'arrowleft', '→': 'arrowright', Supr: 'delete', Intro: 'enter', Esc: 'escape',
  Espacio: ' ', Inicio: 'home', Fin: 'end', RePág: 'pageup', AvPág: 'pagedown', Menú: 'contextmenu',
};

/** «Ctrl+Mayús+J» → {ctrl, shift, key: 'j'}; «Ctrl++» → key '+'; «Alt» sola → key 'alt'. */
export function parseCombo(text: string): Combo {
  let rest = text;
  let key = '';
  if (rest.endsWith('++')) {
    key = '+';
    rest = rest.slice(0, -2);
  } else {
    const i = rest.lastIndexOf('+');
    key = i < 0 ? rest : rest.slice(i + 1);
    rest = i < 0 ? '' : rest.slice(0, i);
  }
  const mods = rest ? rest.split('+') : [];
  return {
    ctrl: mods.includes('Ctrl'),
    shift: mods.includes('Mayús'),
    alt: mods.includes('Alt'),
    key: (NAMES[key] ?? key).toLowerCase(),
  };
}

/** Texto normalizado de una combinación, para comparar («ctrl+shift+j»). */
export function comboId(c: Combo): string {
  return [c.ctrl && 'ctrl', c.alt && 'alt', c.shift && 'shift', c.key].filter(Boolean).join('+');
}

/** Teclas de símbolo: con ellas Mayús no cuenta (Ctrl++ en un teclado inglés es Ctrl+Mayús+=). */
const isSymbol = (k: string) => k.length === 1 && !/[\p{L}\p{N} ]/u.test(k);

export interface KeyLike {
  key: string;
  ctrlKey: boolean;
  shiftKey: boolean;
  altKey: boolean;
  metaKey?: boolean;
  /** AltGr pulsada (getModifierState('AltGraph')). */
  altGraph?: boolean;
}

/** ¿Es AltGr? En Windows llega como Ctrl+Alt; en Linux, como AltGraph. AltGr+E (€), AltGr+2 (@)… nunca son atajos. */
export function isAltGr(e: KeyLike): boolean {
  return !!e.altGraph || e.key === 'AltGraph' || (e.ctrlKey && e.altKey);
}

/** ¿Coincide la tecla pulsada con la combinación? (Cmd cuenta como Ctrl en macOS.) */
export function matches(e: KeyLike, c: Combo): boolean {
  if (isAltGr(e)) return false;
  const ctrl = e.ctrlKey || !!e.metaKey;
  const key = e.key.toLowerCase();
  if (ctrl !== c.ctrl || e.altKey !== c.alt) return false;
  if (key !== c.key) return false;
  return isSymbol(c.key) || e.shiftKey === c.shift;
}

/** Atajo (no `builtin`) que corresponde a una tecla, o undefined. */
export function findShortcut(e: KeyLike, table: Shortcut[] = SHORTCUTS): Shortcut | undefined {
  if (['Control', 'Shift', 'Alt', 'Meta', 'AltGraph'].includes(e.key)) return undefined;
  return table.find((s) => !s.builtin && s.keys.some((k) => matches(e, parseCombo(k))));
}

/** Texto del atajo para la columna de los menús (la primera tecla), o undefined. */
export function keyText(id: string, table: Shortcut[] = SHORTCUTS): string | undefined {
  return table.find((s) => s.id === id)?.keys[0];
}

/** Problemas de la tabla: teclas repetidas, Alt+letra de la barra, formato de mIRC o F10 ocupados por otra cosa. */
export function shortcutConflicts(table: Shortcut[] = SHORTCUTS): string[] {
  const out: string[] = [];
  const seen = new Map<string, string>();
  for (const s of table) {
    for (const k of s.keys) {
      const c = parseCombo(k);
      const id = comboId(c);
      const prev = seen.get(id);
      if (prev && prev !== s.id) out.push(`${k}: ${prev} y ${s.id}`);
      seen.set(id, s.id);
      const plainLetter = /^\p{L}$/u.test(c.key);
      if (c.alt && !c.ctrl && !c.shift && plainLetter && MENUBAR_LETTERS.includes(c.key) && s.id !== 'menubarLetter') {
        out.push(`${k}: choca con la barra de menús (${s.id})`);
      }
      if (c.ctrl && !c.alt && FORMAT_LETTERS.includes(c.key) && !s.id.startsWith('fmt')) out.push(`${k}: es de formato (${s.id})`);
      if (!c.ctrl && !c.alt && c.key === 'f10' && !['menubar', 'contextMenu'].includes(s.id)) out.push(`${k}: F10 está reservada (${s.id})`);
    }
  }
  return out;
}

/** Niveles de zoom (como los de Chromium). */
export const ZOOM_LEVELS = [0.5, 0.67, 0.75, 0.8, 0.9, 1, 1.1, 1.25, 1.5, 1.75, 2, 2.5, 3];

/** Siguiente nivel de zoom: dir 1 aumenta, -1 reduce, 0 vuelve al normal. */
export function zoomStep(current: number, dir: -1 | 0 | 1): number {
  if (dir === 0) return 1;
  if (dir > 0) return ZOOM_LEVELS.find((z) => z > current + 0.001) ?? ZOOM_LEVELS[ZOOM_LEVELS.length - 1];
  return [...ZOOM_LEVELS].reverse().find((z) => z < current - 0.001) ?? ZOOM_LEVELS[0];
}

/** Siguiente ventana con actividad: primero las que te mencionan, luego las que tienen algo sin leer, tras la actual. */
export function nextWithActivity<T extends { unread: number; highlight: boolean }>(list: T[], current: number): number {
  const order = list.map((_, i) => (current + 1 + i) % list.length);
  return order.find((i) => list[i].highlight) ?? order.find((i) => list[i].unread > 0) ?? -1;
}
