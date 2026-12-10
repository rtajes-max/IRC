/**
 * Menú contextual común: lo usan los menús de la barra, los de clic derecho y los popups de scripts.
 *
 * Cada nivel es un `role=menu` con filas en rejilla [marca][etiqueta][atajo o pista][▸]. Teclado:
 * ↑/↓ (con vuelta), Inicio/Fin, RePág/AvPág, → abre el submenú y ← vuelve, letras (typeahead y letras de
 * acceso &), Esc cierra solo el nivel actual y Tab lo cierra todo. Al cerrar, el foco vuelve a quien abrió
 * el menú (antes de ejecutar la acción, para que un diálogo que abra la acción lo devuelva al cerrarse).
 */
import { $, el } from './dom';
import {
  MenuItem, MenuItemObj, Point, accessKeyConflicts, ariaKeys, inTriangle, normalizeItem, parseLabel, placeBox, typeahead,
} from './menu-model';

export type { MenuItem, MenuItemObj } from './menu-model';
export { literal } from './menu-model';

export interface MenuOptions {
  /** Quién abrió el menú (recibe el foco al cerrarlo). Por defecto, el elemento con el foco. */
  opener?: HTMLElement | null;
  /** Rectángulo junto al que se coloca el menú sin taparlo (en vez de x, y). */
  anchor?: DOMRect;
  /** Lado del ancla: debajo (barra de menús, pestañas) o a un lado (lista de nicks). */
  side?: 'below' | 'left' | 'right';
  /** Abierto con el teclado: enfoca el primer elemento y subraya las letras de acceso. */
  byKeyboard?: boolean;
  /** Nombre accesible del menú («Acciones para ana»). */
  label?: string;
  /** Menús de la barra: ← / → en la raíz pasan al menú vecino. */
  bar?: (dir: -1 | 1) => void;
  /** Adónde va el foco al ejecutar un elemento, si no es el opener (barra de menús: a donde estaba antes). */
  returnTo?: HTMLElement | null;
  /** Se llama al cerrarse este menú (o al sustituirlo por otro). */
  onClose?: () => void;
}

/** Submenús abiertos, del primero al último nivel. */
let subs: HTMLElement[] = [];
let opener: HTMLElement | null = null;
let barNav: MenuOptions['bar'];
let returnTo: HTMLElement | null = null;
let onClose: (() => void) | undefined;
let uid = 0;

/** Retardos del ratón: abrir un submenú al pasar y cerrarlo al irse a otro elemento. */
const OPEN_DELAY = 120;
const CLOSE_DELAY = 300;

const root = () => $('context-menu');
const levels = (): HTMLElement[] => [root(), ...subs];
const isOpen = () => !root().hidden;
const items = (menu: HTMLElement) => [...menu.querySelectorAll<HTMLElement>('[role^="menuitem"]')];
const disabled = (b: HTMLElement) => b.getAttribute('aria-disabled') === 'true';

function closeSubs(from: number): void {
  for (const m of subs.splice(from)) m.remove();
  const owner = levels()[from];
  owner?.querySelectorAll('.has-sub.open').forEach((o) => {
    o.classList.remove('open');
    o.setAttribute('aria-expanded', 'false');
  });
}

/** ¿Se puede devolver el foco a este elemento? */
function focusable(e: HTMLElement | null): e is HTMLElement {
  return !!e && e.isConnected && e !== document.body && !e.closest('[hidden], [inert]') && !(e as HTMLButtonElement).disabled && e.getClientRects().length > 0;
}

/** Devuelve el foco a quien abrió el menú o, si ya no existe, a la caja de la ventana activa. */
function restoreFocus(to: HTMLElement | null = opener): void {
  const target = focusable(to) ? to : focusable(opener) ? opener : document.querySelector<HTMLElement>('.win.active .input');
  target?.focus({ preventScroll: true });
}

/**
 * Cierra el menú. Con `restore`, el foco vuelve al opener; sin él, solo si se iba a perder
 * (estaba en el menú o en BODY), para no robárselo a lo que se acaba de pulsar fuera.
 */
export function hideMenu(restore = false): void {
  if (!isOpen()) return;
  const lost = document.activeElement === document.body || inMenu(document.activeElement);
  closeSubs(0);
  root().hidden = true;
  barNav = undefined;
  clearTimeout(hover.timer);
  if (restore || lost) restoreFocus();
  closed();
}

function closed(): void {
  const fn = onClose;
  onClose = undefined;
  fn?.();
}

/** Primer elemento activo de un nivel (o el primero, si todos están en gris). */
function firstItem(menu: HTMLElement): HTMLElement | undefined {
  const all = items(menu);
  return all.find((b) => !disabled(b)) ?? all[0];
}

function focusItem(b: HTMLElement | undefined): void {
  if (!b) return;
  b.focus({ preventScroll: true });
  b.scrollIntoView({ block: 'nearest' });
}

/** Pinta la etiqueta con la letra de acceso en <u class="mnemonic">. */
function labelNode(label: string): HTMLElement {
  const p = parseLabel(label);
  const span = el('span', 'mi-label');
  if (p.index < 0) span.textContent = p.text;
  else span.append(p.text.slice(0, p.index), el('u', 'mnemonic', p.text[p.index]), p.text.slice(p.index + 1));
  return span;
}

// ----------------------------------------------------------------- ratón: intención y triángulo de seguridad

const hover: { timer?: number; pos?: Point; prev?: Point; moved: boolean } = { moved: false };

// Solo cuentan los movimientos reales: Chromium manda pointermove falsos tras un scroll o un repintado, y con
// un menú abierto por teclado bajo un ratón quieto el foco saltaría solo.
window.addEventListener('pointermove', (e) => {
  const p = { x: e.clientX, y: e.clientY };
  hover.moved = !hover.pos || hover.pos.x !== p.x || hover.pos.y !== p.y;
  if (hover.moved) {
    hover.prev = hover.pos;
    hover.pos = p;
  }
}, true);

/** ¿Va el puntero hacia el submenú abierto del nivel `level`? (triángulo entre el último punto y su borde cercano) */
function headingToSub(level: number): boolean {
  const sub = subs[level];
  const from = hover.prev;
  const p = hover.pos;
  if (!sub || !from || !p) return false;
  const r = sub.getBoundingClientRect();
  const edge = r.left >= from.x ? r.left : r.right;
  return inTriangle(p, from, { x: edge, y: r.top - 4 }, { x: edge, y: r.bottom + 4 });
}

// ----------------------------------------------------------------- pintado

function fill(menu: HTMLElement, list: MenuItem[], level: number): void {
  let group: { name: string; box: HTMLElement } | null = null;
  let lastHeader: HTMLElement | null = null;
  for (const raw of list) {
    const it = normalizeItem(raw);
    const into = (node: HTMLElement) => (group && it?.group === group.name ? group.box : menu).append(node);
    if (!it?.group || it.group !== group?.name) group = null;
    if (!it) {
      const hr = el('hr');
      hr.setAttribute('role', 'separator');
      menu.append(hr);
      lastHeader = null;
      continue;
    }
    if (it.group && !group) {
      const box = el('div', 'menu-group');
      box.setAttribute('role', 'group');
      if (lastHeader && lastHeader.textContent === parseLabel(it.group).text) box.setAttribute('aria-labelledby', lastHeader.id);
      else box.setAttribute('aria-label', parseLabel(it.group).text);
      menu.append(box);
      group = { name: it.group, box };
    }
    if (it.header) {
      const h = el('div', 'menu-title', parseLabel(it.label).text);
      h.id = `menu-h${++uid}`;
      h.setAttribute('role', 'presentation');
      into(h);
      lastHeader = h;
      // Cabecera al principio de su grupo: es la etiqueta del grupo.
      if (group && it.group === group.name && group.box.childElementCount === 1) {
        group.box.removeAttribute('aria-label');
        group.box.setAttribute('aria-labelledby', h.id);
      }
      continue;
    }
    into(row(menu, it, level));
  }
}

function row(menu: HTMLElement, it: MenuItemObj, level: number): HTMLElement {
  const b = el('button', 'mi');
  b.type = 'button';
  b.tabIndex = -1;
  const isSub = !!it.items;
  const role = it.radio ? 'menuitemradio' : it.checked !== undefined ? 'menuitemcheckbox' : 'menuitem';
  b.setAttribute('role', role);
  if (role !== 'menuitem') b.setAttribute('aria-checked', String(!!it.checked));
  if (it.danger) b.classList.add('danger');
  b.dataset.label = it.label;
  const mark = el('span', 'mi-mark');
  mark.setAttribute('aria-hidden', 'true');
  b.append(mark, labelNode(it.label));
  // Columna derecha: atajo y pista (o el motivo de estar en gris). No entran en el nombre accesible.
  const right = el('span', 'mi-right');
  right.setAttribute('aria-hidden', 'true');
  const reason = typeof it.disabled === 'string' ? it.disabled : '';
  const hint = reason || it.hint;
  if (hint) {
    right.append(el('span', 'mi-hint', hint));
    // Descripción en texto: con aria-describedby hacia la pista (oculta), Chromium la metía también en el nombre.
    b.setAttribute('aria-description', hint);
  }
  if (it.key) {
    right.append(el('kbd', 'menu-key', it.key));
    b.setAttribute('aria-keyshortcuts', ariaKeys(it.key));
  }
  b.append(right);
  const arrow = el('span', 'mi-arrow', isSub ? '▸' : '');
  arrow.setAttribute('aria-hidden', 'true');
  b.append(arrow);
  if (it.disabled) {
    b.setAttribute('aria-disabled', 'true');
    if (reason) b.title = reason;
  }
  if (isSub) {
    b.classList.add('has-sub');
    b.setAttribute('aria-haspopup', 'menu');
    b.setAttribute('aria-expanded', 'false');
  }

  const open = async (focus: boolean) => {
    if (disabled(b)) return;
    if (b.classList.contains('open') && subs[level]) {
      if (focus) focusItem(firstItem(subs[level]));
      return;
    }
    closeSubs(level);
    const sub = el('div', 'context-menu sub');
    sub.setAttribute('role', 'menu');
    sub.setAttribute('aria-label', parseLabel(it.label).text);
    sub.tabIndex = -1;
    if (menu.classList.contains('kbd') || focus) sub.classList.add('kbd');
    subs.push(sub); // reserva el nivel mientras llegan los elementos
    const list = typeof it.items === 'function' ? await it.items() : it.items ?? [];
    if (subs[level] !== sub || !isOpen()) return; // se cerró mientras tanto
    fill(sub, list, level + 1);
    wire(sub, level + 1);
    menu.parentElement!.append(sub);
    b.classList.add('open');
    b.setAttribute('aria-expanded', 'true');
    const r = b.getBoundingClientRect();
    const pr = menu.getBoundingClientRect();
    const s = sub.getBoundingClientRect();
    const pos = placeBox(s.width, s.height, window.innerWidth, window.innerHeight, {
      anchor: { left: pr.left + 2, right: pr.right - 2, top: r.top - 5, bottom: r.bottom }, side: 'right',
    });
    sub.style.left = pos.left + 'px';
    sub.style.top = pos.top + 'px';
    if (focus) focusItem(firstItem(sub));
  };

  const activate = (e?: MouseEvent | KeyboardEvent) => {
    if (disabled(b)) return;
    if (isSub) {
      void open(true);
      return;
    }
    const to = returnTo;
    hideMenu();
    restoreFocus(to ?? opener); // primero el foco, luego la acción: así un diálogo nativo lo devuelve al cerrarse
    void it.run?.(e);
  };
  (b as HTMLElement & { activate?: typeof activate; open?: typeof open }).activate = activate;
  (b as HTMLElement & { open?: typeof open }).open = open;

  b.addEventListener('click', (e) => {
    e.stopPropagation();
    activate(e);
  });
  b.addEventListener('pointermove', () => {
    if (!hover.moved) return;
    const toward = !!subs[level] && !b.classList.contains('open') && headingToSub(level);
    if (toward) {
      // Va en diagonal hacia el submenú: esperar antes de cambiar nada.
      clearTimeout(hover.timer);
      hover.timer = window.setTimeout(() => {
        if (b.matches(':hover')) {
          focusItem(b);
          closeSubs(level);
          if (isSub) void open(false);
        }
      }, CLOSE_DELAY);
      return;
    }
    if (document.activeElement !== b) b.focus({ preventScroll: true });
    clearTimeout(hover.timer);
    if (isSub) {
      if (!b.classList.contains('open')) hover.timer = window.setTimeout(() => b.matches(':hover') && void open(false), OPEN_DELAY);
    } else if (subs[level]) {
      hover.timer = window.setTimeout(() => {
        if (!subs[level]?.matches(':hover')) closeSubs(level);
      }, CLOSE_DELAY);
    }
  });
  return b;
}

/** Teclado de un nivel. */
function wire(menu: HTMLElement, level: number): void {
  let buffer = '';
  let bufferTimer: number | undefined;
  menu.addEventListener('contextmenu', (e) => {
    e.preventDefault();
    e.stopPropagation();
  });
  menu.addEventListener('pointerenter', () => {
    // Volver al submenú abierto cancela el cierre pendiente.
    if (level > 0) clearTimeout(hover.timer);
  });
  menu.addEventListener('keydown', (e) => {
    const list = items(menu);
    const cur = list.indexOf(document.activeElement as HTMLElement);
    const go = (i: number) => {
      e.preventDefault();
      if (list.length) focusItem(list[(i + list.length) % list.length]);
    };
    const stop = () => {
      e.preventDefault();
      e.stopPropagation();
    };
    const item = list[cur] as (HTMLElement & { activate?: (e?: KeyboardEvent) => void; open?: (f: boolean) => Promise<void> }) | undefined;
    switch (e.key) {
      case 'ArrowDown':
        stop();
        return go(cur < 0 ? 0 : cur + 1);
      case 'ArrowUp':
        stop();
        return go(cur < 0 ? list.length - 1 : cur - 1);
      case 'Home':
        stop();
        return go(0);
      case 'End':
        stop();
        return go(list.length - 1);
      case 'PageDown':
        stop();
        return focusItem(list[Math.min(list.length - 1, Math.max(0, cur) + 5)]);
      case 'PageUp':
        stop();
        return focusItem(list[Math.max(0, cur - 5)]);
      case 'ArrowRight':
        stop();
        if (item?.classList.contains('has-sub') && !disabled(item)) void item.open?.(true);
        else if (barNav) barNav(1);
        return;
      case 'ArrowLeft':
        stop();
        if (level > 0) return back(level);
        if (barNav) barNav(-1);
        return;
      case 'Escape':
        stop();
        if (level > 0) return back(level);
        return hideMenu(true);
      case 'Tab':
        stop();
        return hideMenu(true);
      case 'Enter':
      case ' ':
        if (buffer && e.key === ' ') break; // espacio dentro de una búsqueda por letras
        stop();
        if (item) item.activate?.(e);
        return;
      case 'F10':
      case 'ContextMenu':
        if (e.key === 'ContextMenu' || e.shiftKey) stop();
        return;
    }
    // Letras: typeahead y letras de acceso. AltGr llega como Ctrl+Alt: se ignora con cualquier modificador.
    if (e.key.length !== 1 || e.ctrlKey || e.altKey || e.metaKey || e.getModifierState?.('AltGraph')) return;
    stop();
    buffer += e.key;
    clearTimeout(bufferTimer);
    bufferTimer = window.setTimeout(() => (buffer = ''), 500);
    const hit = typeahead(list.map((b) => ({ label: b.dataset.label ?? '', disabled: disabled(b) })), cur, buffer);
    if (!hit) return;
    const target = list[hit.index] as HTMLElement & { activate?: (e?: KeyboardEvent) => void };
    focusItem(target);
    if (hit.activate) {
      buffer = '';
      target.activate?.(e);
    }
  });
}

/** Cierra el submenú del nivel `level` y devuelve el foco a su elemento padre. */
function back(level: number): void {
  const parent = levels()[level - 1];
  const owner = parent?.querySelector<HTMLElement>('.has-sub.open');
  closeSubs(level - 1);
  focusItem(owner ?? undefined);
}

export function showMenu(x: number, y: number, list: MenuItem[], opts: MenuOptions = {}): void {
  const prev = document.activeElement as HTMLElement | null;
  const wasOpen = isOpen();
  if (wasOpen) closed(); // el menú anterior se sustituye: avisa a quien lo abrió
  closeSubs(0);
  clearTimeout(hover.timer);
  const old = root();
  const menu = old.cloneNode(false) as HTMLElement; // sin los manejadores del menú anterior
  old.replaceWith(menu);
  // Quien abre: el indicado, o lo que tenía el foco (si era el propio menú, se conserva el opener anterior).
  if (opts.opener !== undefined) opener = opts.opener;
  else if (!(wasOpen && prev && inMenu(prev))) opener = prev && prev !== document.body ? prev : null;
  barNav = opts.bar;
  returnTo = opts.returnTo ?? null;
  onClose = opts.onClose;
  menu.className = opts.byKeyboard ? 'kbd' : '';
  menu.setAttribute('role', 'menu');
  menu.tabIndex = -1;
  if (opts.label) menu.setAttribute('aria-label', opts.label);
  else menu.removeAttribute('aria-label');
  fill(menu, list, 0);
  wire(menu, 0);
  // Aviso para quien escribe menús: una letra de acceso repetida deja de ejecutar y solo salta.
  const dup = accessKeyConflicts(list);
  if (dup.length) console.warn('Letras de acceso repetidas:', dup.join('; '));
  // Dentro de un diálogo abierto el menú debe ir en él, o quedaría tapado.
  (document.querySelector('dialog[open]') ?? document.body).append(menu);
  menu.hidden = false;
  menu.scrollTop = 0;
  const r = menu.getBoundingClientRect();
  const pos = placeBox(r.width, r.height, window.innerWidth, window.innerHeight,
    opts.anchor ? { anchor: opts.anchor, side: opts.side ?? 'below' } : { x, y });
  menu.style.left = pos.left + 'px';
  menu.style.top = pos.top + 'px';
  if (opts.byKeyboard) focusItem(firstItem(menu));
  else menu.focus({ preventScroll: true });
}

/**
 * Opciones para un menú abierto desde un evento `contextmenu`: si vino del teclado (Mayús+F10 o la tecla
 * Menú), se ancla al elemento enfocado y enfoca su primer elemento.
 */
export function menuFrom(e: MouseEvent, extra: MenuOptions = {}): MenuOptions {
  // Chromium manda el del teclado con button = -1 (y pointerType «mouse»); el del ratón, con button = 2.
  const byKeyboard = e.button !== 2;
  if (!byKeyboard) return { ...extra };
  const t = (document.activeElement && document.activeElement !== document.body ? document.activeElement : e.target) as HTMLElement;
  return { byKeyboard: true, anchor: t.getBoundingClientRect(), opener: t, ...extra };
}

/** ¿Está el elemento dentro del menú o de alguno de sus submenús? */
export function inMenu(target: EventTarget | null): boolean {
  return target instanceof Node && (!!root().contains(target) || subs.some((m) => m.contains(target)));
}

// Clic fuera, ventana sin foco o cambio de tamaño: se cierra.
window.addEventListener('blur', () => hideMenu());
window.addEventListener('resize', () => hideMenu());
