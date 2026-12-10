/**
 * Modelo de los menús, sin DOM: tipos, letras de acceso (&), búsqueda por letra (typeahead), texto de los
 * atajos y el «triángulo de seguridad» de los submenús. Va aparte de menu.ts para poder probarlo con vitest.
 */

/** Elemento de menú en forma de objeto. */
export interface MenuItemObj {
  /** Texto. Un `&` delante de una letra la marca como letra de acceso; `&&` es un `&` literal. */
  label: string;
  /** Acción. Recibe el evento que la disparó (p. ej. para Mayús+clic). */
  run?: (e?: MouseEvent | KeyboardEvent) => unknown;
  /** Submenú: elementos o una función que los trae (p. ej. de los scripts). */
  items?: MenuItem[] | (() => MenuItem[] | Promise<MenuItem[]>);
  /** Atajo de teclado que se muestra a la derecha («Ctrl+F»). */
  key?: string;
  /** Pista gris a la derecha: el término IRC («whois») o una máscara. No forma parte del nombre accesible. */
  hint?: string;
  /** Casilla (menuitemcheckbox), o radio marcado si `radio`. */
  checked?: boolean;
  /** Opción excluyente (menuitemradio); `checked` indica la elegida. */
  radio?: boolean;
  /** En gris: `true`, o el motivo, que se ve a la derecha y se anuncia como descripción. */
  disabled?: string | boolean;
  /** Acción peligrosa (desconectar, KILL…). */
  danger?: boolean;
  /** Cabecera no pulsable (p. ej. el nick sobre el que actúa el menú). */
  header?: true;
  /** Los elementos seguidos con el mismo `group` van en un role=group con esa etiqueta. */
  group?: string;
}

/**
 * Elemento de menú: objeto o, por compatibilidad (scripts, servicios), tupla: [texto, acción];
 * [texto, null] = cabecera; [texto, elementos] = submenú. `null` = separador.
 */
export type MenuItem = MenuItemObj | [string, (() => unknown) | null] | [string, MenuItem[]] | null;

/** Pasa una tupla al modelo de objeto (los objetos y separadores quedan igual). */
export function normalizeItem(it: MenuItem): MenuItemObj | null {
  if (!it) return null;
  if (!Array.isArray(it)) return it;
  const [label, what] = it;
  if (what === null) return { label, header: true };
  if (Array.isArray(what)) return { label, items: what };
  return { label, run: what };
}

/** Escapa los `&` de un texto que no debe tener letra de acceso (nombres de canal como «&local», redes…). */
export const literal = (s: string): string => s.replace(/&/g, '&&');

export interface ParsedLabel {
  /** Texto visible, sin los `&` de marca. */
  text: string;
  /** Posición de la letra de acceso en `text`, o -1. */
  index: number;
  /** Letra de acceso normalizada (minúscula y sin tilde), o ''. */
  key: string;
}

/** Quita mayúsculas y tildes para comparar letras («Á» = «a»). La ñ se conserva. */
export function fold(s: string): string {
  return s
    .toLowerCase()
    .replace(/ñ/g, '\u0001')
    .normalize('NFD')
    .replace(/[̀-ͯ]/g, '')
    .replace(/\u0001/g, 'ñ');
}

/** Separa el texto y la letra de acceso: «Vetar y e&xpulsar…» → x. Solo cuenta el primer `&` válido. */
export function parseLabel(label: string): ParsedLabel {
  let text = '';
  let index = -1;
  for (let i = 0; i < label.length; i++) {
    const c = label[i];
    if (c === '&' && label[i + 1] === '&') {
      text += '&';
      i++;
    } else if (c === '&' && i + 1 < label.length && /\S/.test(label[i + 1]) && index < 0) {
      index = text.length;
    } else {
      text += c;
    }
  }
  return { text, index, key: index >= 0 ? fold(text[index]) : '' };
}

/** Letras de acceso repetidas en un mismo nivel (y en sus submenús ya cargados). Devuelve «Ruta: letra (A, B)». */
export function accessKeyConflicts(items: MenuItem[], path = ''): string[] {
  const out: string[] = [];
  const seen = new Map<string, string[]>();
  for (const raw of items) {
    const it = normalizeItem(raw);
    if (!it || it.header) continue;
    const p = parseLabel(it.label);
    if (p.key) seen.set(p.key, [...(seen.get(p.key) ?? []), p.text]);
    if (Array.isArray(it.items)) out.push(...accessKeyConflicts(it.items, path ? `${path} > ${p.text}` : p.text));
  }
  for (const [k, labels] of seen) if (labels.length > 1) out.push(`${path || 'raíz'}: ${k} (${labels.join(', ')})`);
  return out;
}

/**
 * Pone letra de acceso a los elementos que no la tienen (menús que vienen de fuera: servicios de la red,
 * scripts), sin repetir ninguna del mismo nivel: primero la inicial de una palabra libre y, si no, cualquier
 * letra libre de la etiqueta. Respeta las que ya traen `&`. Entra en los submenús ya cargados.
 */
export function autoAccessKeys(items: MenuItem[]): MenuItem[] {
  const objs = items.map((raw) => normalizeItem(raw));
  const used = new Set<string>();
  for (const it of objs) if (it && !it.header) {
    const k = parseLabel(it.label).key;
    if (k) used.add(k);
  }
  return objs.map((it) => {
    if (!it) return null;
    const keep = Array.isArray(it.items) ? { ...it, items: autoAccessKeys(it.items) } : it;
    if (it.header || parseLabel(it.label).key) return keep;
    // Posiciones candidatas en la etiqueta (sin escapar `&&`): iniciales de palabra y luego el resto.
    const text = it.label;
    const starts: number[] = [];
    const rest: number[] = [];
    for (let i = 0; i < text.length; i++) {
      if (!/[\p{L}\d]/u.test(text[i]!) || text[i] === '&') continue;
      if (i > 0 && text[i - 1] === '&') continue;
      (i === 0 || /[\s(‹/-]/.test(text[i - 1]!) ? starts : rest).push(i);
    }
    const at = [...starts, ...rest].find((i) => !used.has(fold(text[i]!)));
    if (at === undefined) return keep;
    used.add(fold(text[at]!));
    return { ...keep, label: text.slice(0, at) + '&' + text.slice(at) };
  });
}

export interface TypeaheadEntry {
  label: string;
  disabled?: boolean;
}

/**
 * Qué hace una tecla escrita en un menú abierto. `buffer` es lo tecleado en los últimos 500 ms, ya con la
 * tecla nueva. Si es una sola letra y es la letra de acceso de un único elemento, se ejecuta (si está
 * activo). Si no, el foco salta a la siguiente coincidencia (letra de acceso o inicio de la etiqueta),
 * y repetir la letra va pasando por ellas.
 */
export function typeahead(entries: TypeaheadEntry[], current: number, buffer: string): { index: number; activate: boolean } | null {
  const b = fold(buffer);
  if (!b) return null;
  const parsed = entries.map((e) => parseLabel(e.label));
  const single = [...b].every((c) => c === b[0]);
  if (b.length === 1) {
    const owners = parsed.map((p, i) => (p.key === b ? i : -1)).filter((i) => i >= 0);
    if (owners.length === 1) return { index: owners[0], activate: !entries[owners[0]].disabled };
  }
  // Varias letras iguales seguidas = ciclar por las que empiezan por esa letra.
  const needle = single ? b[0] : b;
  const byKey = single ? parsed.map((p, i) => (p.key === needle ? i : -1)).filter((i) => i >= 0) : [];
  const byText = parsed.map((p, i) => (fold(p.text.trim()).startsWith(needle) ? i : -1)).filter((i) => i >= 0);
  const matches = [...new Set([...byKey, ...byText])].sort((x, y) => x - y);
  if (!matches.length) return null;
  // Con varias letras distintas, la coincidencia actual sigue valiendo; si no, la siguiente.
  const from = single ? current + 1 : current;
  const next = matches.find((i) => i >= from) ?? matches[0];
  return { index: next, activate: false };
}

/** Texto de atajo de la interfaz («Ctrl+Mayús+J») a `aria-keyshortcuts` («Control+Shift+J»). */
export function ariaKeys(keys: string): string {
  return keys
    .split(/\s*\/\s*/)
    .map((combo) =>
      combo
        .split('+')
        .map((p, i, all) => {
          if (p === '' && i === all.length - 1) return 'Plus';
          const map: Record<string, string> = {
            Ctrl: 'Control', Mayús: 'Shift', Alt: 'Alt', AltGr: 'AltGraph', Supr: 'Delete', Intro: 'Enter', Esc: 'Escape',
            Inicio: 'Home', Fin: 'End', RePág: 'PageUp', AvPág: 'PageDown', Espacio: 'Space', Tab: 'Tab',
            '↑': 'ArrowUp', '↓': 'ArrowDown', '←': 'ArrowLeft', '→': 'ArrowRight', '-': 'Minus', '.': 'Period', ',': 'Comma',
          };
          return map[p] ?? p;
        })
        .filter((p, i, all) => !(p === '' && all[i + 1] === 'Plus'))
        .join('+'),
    )
    .join(' ');
}

export interface Point {
  x: number;
  y: number;
}

/** ¿Está `p` dentro del triángulo a-b-c? Sirve para no cerrar un submenú si el puntero va en diagonal hacia él. */
export function inTriangle(p: Point, a: Point, b: Point, c: Point): boolean {
  const s = (p1: Point, p2: Point, p3: Point) => (p1.x - p3.x) * (p2.y - p3.y) - (p2.x - p3.x) * (p1.y - p3.y);
  const d1 = s(p, a, b);
  const d2 = s(p, b, c);
  const d3 = s(p, c, a);
  const neg = d1 < 0 || d2 < 0 || d3 < 0;
  const pos = d1 > 0 || d2 > 0 || d3 > 0;
  return !(neg && pos);
}

/** Coloca una caja de `w`×`h` junto a `anchor` sin taparlo, dentro de una vista de `vw`×`vh` (margen 4 px). */
export function placeBox(
  w: number, h: number, vw: number, vh: number,
  at: { x: number; y: number } | { anchor: { left: number; top: number; right: number; bottom: number }; side: 'below' | 'left' | 'right' },
): { left: number; top: number } {
  const m = 4;
  let left: number;
  let top: number;
  if ('anchor' in at) {
    const a = at.anchor;
    if (at.side === 'below') {
      left = a.left;
      top = a.bottom;
      if (top + h > vh - m && a.top - h >= m) top = a.top - h; // no cabe debajo: encima
    } else {
      const toLeft = at.side === 'left';
      left = toLeft ? a.left - w : a.right;
      if (toLeft && left < m && a.right + w <= vw - m) left = a.right;
      else if (!toLeft && left + w > vw - m && a.left - w >= m) left = a.left - w;
      top = a.top;
    }
  } else {
    left = at.x;
    top = at.y;
    if (left + w > vw - m && at.x - w >= m) left = at.x - w; // como los menús nativos: se voltea
    if (top + h > vh - m && at.y - h >= m) top = at.y - h;
  }
  return {
    left: Math.max(m, Math.min(left, vw - w - m)),
    top: Math.max(m, Math.min(top, vh - h - m)),
  };
}
