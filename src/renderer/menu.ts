/** Menú contextual común: lo usan los menús de la barra, los de clic derecho y los popups de scripts. */
import { $, el } from './dom';

/**
 * Elemento de menú: [texto, acción]; acción nula = título no pulsable; [texto, elementos] = submenú;
 * `null` = separador.
 */
export type MenuItem = [string, (() => unknown) | null] | [string, MenuItem[]] | null;

/** Submenús abiertos, del primero al último nivel. */
let subs: HTMLElement[] = [];

function closeSubs(from: number): void {
  for (const m of subs.splice(from)) m.remove();
}

export function hideMenu(): void {
  closeSubs(0);
  $('context-menu').hidden = true;
}

function place(menu: HTMLElement, x: number, y: number, flipFrom?: DOMRect): void {
  const r = menu.getBoundingClientRect();
  let left = x;
  // Un submenú que no cabe a la derecha se abre a la izquierda de su padre.
  if (flipFrom && left + r.width > window.innerWidth - 4) left = flipFrom.left - r.width + 2;
  menu.style.left = Math.max(4, Math.min(left, window.innerWidth - r.width - 4)) + 'px';
  menu.style.top = Math.max(4, Math.min(y, window.innerHeight - r.height - 4)) + 'px';
}

function fill(menu: HTMLElement, items: MenuItem[], level: number): void {
  let hoverTimer: number | undefined;
  for (const it of items) {
    if (!it) {
      menu.append(el('hr'));
      continue;
    }
    const [label, what] = it;
    if (what === null) {
      menu.append(el('div', 'menu-title', label));
      continue;
    }
    const b = el('button', Array.isArray(what) ? 'has-sub' : '', label);
    b.type = 'button';
    if (Array.isArray(what)) {
      b.setAttribute('aria-haspopup', 'menu');
      const open = (focus: boolean) => {
        closeSubs(level);
        const sub = el('div', 'context-menu sub');
        sub.setAttribute('role', 'menu');
        fill(sub, what, level + 1);
        menu.parentElement!.append(sub);
        subs.push(sub);
        menu.querySelectorAll('.has-sub.open').forEach((o) => o.classList.remove('open'));
        b.classList.add('open');
        const r = b.getBoundingClientRect();
        place(sub, r.right - 2, r.top - 5, menu.getBoundingClientRect());
        if (focus) (sub.querySelector('button') as HTMLElement | null)?.focus();
      };
      b.addEventListener('click', (e) => {
        e.stopPropagation();
        open(true);
      });
      b.addEventListener('pointerenter', () => {
        clearTimeout(hoverTimer);
        hoverTimer = window.setTimeout(() => open(false), 120);
      });
      b.addEventListener('pointerleave', () => clearTimeout(hoverTimer));
      b.addEventListener('keydown', (e) => {
        if (e.key === 'ArrowRight' || e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          open(true);
        }
      });
    } else {
      b.addEventListener('pointerenter', () => {
        clearTimeout(hoverTimer);
        hoverTimer = window.setTimeout(() => {
          closeSubs(level);
          menu.querySelectorAll('.has-sub.open').forEach((o) => o.classList.remove('open'));
        }, 120);
      });
      b.addEventListener('click', () => {
        hideMenu();
        void what();
      });
    }
    menu.append(b);
  }
  menu.addEventListener('keydown', (e) => {
    const buttons = [...menu.querySelectorAll<HTMLButtonElement>(':scope > button')];
    const i = buttons.indexOf(document.activeElement as HTMLButtonElement);
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault();
      buttons[(i + (e.key === 'ArrowDown' ? 1 : -1) + buttons.length) % buttons.length]?.focus();
    } else if (e.key === 'ArrowLeft' && level > 0) {
      e.preventDefault();
      e.stopPropagation();
      const parent = level === 1 ? $('context-menu') : subs[level - 2];
      closeSubs(level - 1);
      (parent?.querySelector('.has-sub.open') as HTMLElement | null)?.focus();
      parent?.querySelectorAll('.has-sub.open').forEach((o) => o.classList.remove('open'));
    }
  });
}

export function showMenu(x: number, y: number, items: MenuItem[]): void {
  closeSubs(0);
  const menu = $('context-menu');
  menu.replaceChildren();
  menu.replaceWith(menu.cloneNode(false)); // quita los manejadores de teclado del menú anterior
  const fresh = $('context-menu');
  fill(fresh, items, 0);
  // Dentro de un diálogo abierto el menú debe ir en él, o quedaría tapado.
  (document.querySelector('dialog[open]') ?? document.body).append(fresh);
  fresh.hidden = false;
  place(fresh, x, y);
  (fresh.querySelector('button') as HTMLElement | null)?.focus();
}

/** ¿Está el elemento dentro del menú o de alguno de sus submenús? */
export function inMenu(target: EventTarget | null): boolean {
  return target instanceof Node && (!!$('context-menu').contains(target) || subs.some((m) => m.contains(target)));
}
