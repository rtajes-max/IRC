/** Menús de los servicios de cada red (NickServ/ChanServ, CHaN/NiCK/CReG, X, Q…) y la ventana para personalizarlos. */
import {
  PopupLine, SERVICE_PRESETS, SERVICE_ROLES, ServiceMenuEntry, ServiceProfile, ServiceRole, fillServiceCommand, parseServiceMenu,
  popupBlockEnd, popupIndent, popupLines, popupMove, popupText, presetById, serviceCommandUsable, serviceKey, servicePrompts,
} from '../core/services';
import { askFields } from './dialogs';
import { $, el } from './dom';
import { type MenuItem, autoAccessKeys } from './menu-model';
import { sessions, st } from './state';

/** Perfil de servicios en uso para una conexión: el personalizado o el detectado. */
export function profileFor(sid: string): ServiceProfile {
  const info = sessions.get(sid)?.info;
  const custom = st.settings.services ?? {};
  return custom[serviceKey(info?.name ?? '')] ?? custom[serviceKey(info?.network ?? '')] ?? presetById(info?.services ?? 'anope');
}

/**
 * Bot que atiende un menú de servicios en esta red (NickServ, ChanServ, CHaN…), o '' si no hay. Va como pista
 * gris junto a la etiqueta llana («Servicios del canal ‹ChanServ›», «Mi cuenta ‹NickServ›»). En un privado
 * (`query`) no hay canal: el que atiende es el bot de nicks.
 */
export function serviceBot(sid: string, which: 'user' | 'channel' | 'server' | 'query'): string {
  const b = profileFor(sid).bots;
  return (which === 'server' || which === 'query' ? b.nick || b.chan : b.chan || b.nick) ?? '';
}

/**
 * Elementos de menú de servicios para un usuario, un canal o la ventana del servidor. `run` envía cada
 * comando a la ventana. Solo acciones: para personalizar el menú de la red está Herramientas > Servicios de X….
 */
export function serviceItems(
  sid: string,
  which: 'user' | 'channel' | 'server',
  ctx: { chan?: string; nick?: string },
  run: (command: string) => void,
): MenuItem[] {
  const p = profileFor(sid);
  const me = sessions.get(sid)?.info.nick ?? '';
  const vars = { bots: p.bots, chan: ctx.chan, nick: ctx.nick, me };
  const build = (list: ServiceMenuEntry[]): MenuItem[] => {
    const out: MenuItem[] = [];
    for (const e of list) {
      if (!e) {
        if (out.length && out[out.length - 1] !== null) out.push(null);
      } else if (e.children) {
        const sub = build(e.children);
        if (sub.some(Boolean)) out.push({ label: plainLabel(e.label).label, hint: plainLabel(e.label).term, items: sub });
      } else if (e.command && serviceCommandUsable(e.command, vars)) {
        const command = e.command;
        const { label, term } = plainLabel(e.label);
        out.push({ label, hint: term ?? commandWord(command), run: async () => {
          const prompts = servicePrompts(command);
          let answers: string[] = [];
          if (prompts.length) {
            const got = await askFields(e.label.replace(/…$/, ''), prompts.map((label) => ({ label })));
            if (!got) return;
            answers = got;
          }
          for (const c of fillServiceCommand(command, { ...vars, answers })) run(c);
        } });
      }
    }
    while (out.length && out[out.length - 1] === null) out.pop();
    return out;
  };
  return autoAccessKeys(build(parseServiceMenu(p[which])));
}

/**
 * La jerga va como pista gris, no en la etiqueta: «Expulsión automática (AKICK)…» → «Expulsión automática…»
 * con la pista «AKICK».
 */
function plainLabel(label: string): { label: string; term?: string } {
  const m = /^(.*?)\s*\(([^()]+)\)\s*(…?)$/.exec(label);
  return m && m[1] ? { label: m[1] + m[3], term: m[2] } : { label };
}

/** Orden que se manda al bot («/msg $chanbot OP $chan $nick» → «OP»), como pista de lo que hace por debajo. */
function commandWord(command: string): string | undefined {
  return /\/msg\s+\$\w+bot\s+([A-Za-z]+)/i.exec(command)?.[1]?.toUpperCase();
}

/**
 * Una entrada concreta del menú de servicios de la red (p. ej. «Darme op» del menú del canal), lista para
 * ejecutar, o undefined si el perfil de esta red no la tiene. Devuelve también el bot al que va.
 */
export function serviceCommand(
  sid: string,
  which: 'user' | 'channel' | 'server',
  label: RegExp,
  ctx: { chan?: string; nick?: string },
  run: (command: string) => void,
): { bot: string; run: () => void } | undefined {
  const p = profileFor(sid);
  const vars = { bots: p.bots, chan: ctx.chan, nick: ctx.nick, me: sessions.get(sid)?.info.nick ?? '' };
  const find = (list: ServiceMenuEntry[]): ServiceMenuEntry | undefined => {
    for (const e of list) {
      if (!e) continue;
      if (e.children) {
        const hit = find(e.children);
        if (hit) return hit;
      } else if (e.command && label.test(e.label) && serviceCommandUsable(e.command, vars) && !servicePrompts(e.command).length) return e;
    }
    return undefined;
  };
  const hit = find(parseServiceMenu(p[which]));
  if (!hit?.command) return undefined;
  const command = hit.command;
  const bot = /\$(nick|chan|reg|memo|oper|host)bot\b/.exec(command)?.[1] ?? 'chan';
  const role = SERVICE_ROLES.find((r) => r.role === bot)?.role ?? 'chan';
  return { bot: p.bots[role] ?? '', run: () => fillServiceCommand(command, { ...vars, answers: [] }).forEach(run) };
}

// ------------------------------------------------------------- ventana para personalizar

type MenuKey = 'user' | 'channel' | 'server';
const MENU_KEYS: MenuKey[] = ['user', 'channel', 'server'];
/** Dónde sale cada menú, para que se entienda qué se está editando. */
const MENU_WHERE: Record<MenuKey, string> = {
  user: 'Sale al hacer clic derecho en un usuario (Servicios del canal) y en los privados (Servicios de la red).',
  channel: 'Sale en Canal ▸ Servicios del canal y en el clic derecho de la conversación del canal.',
  server: 'Sale en Mi cuenta: en el menú Servidor, en la ventana del servidor y en el clic derecho sobre tu propio nick.',
};

let editing = '';
/** «Volver a lo detectado» pulsado: Guardar quita la versión personalizada; Cancelar la conserva. */
let resetPending = false;
const menus: Record<MenuKey, PopupLine[]> = { user: [], channel: [], server: [] };
let tab: MenuKey = 'user';
let sel = -1;
let textMode = false;

const list = () => $('svc-list');
const rows = () => [...list().querySelectorAll<HTMLElement>('.svc-row')];
const botValues = (): Partial<Record<ServiceRole, string>> => {
  const bots: Partial<Record<ServiceRole, string>> = {};
  for (const { role } of SERVICE_ROLES) {
    const v = $<HTMLInputElement>(`svc-bot-${role}`).value.trim().replace(/\s/g, '');
    if (v) bots[role] = v;
  }
  return bots;
};

function fillEditor(p: ServiceProfile): void {
  $<HTMLSelectElement>('svc-preset').value = SERVICE_PRESETS.some((x) => x.id === p.id) ? p.id : 'anope';
  for (const { role } of SERVICE_ROLES) $<HTMLInputElement>(`svc-bot-${role}`).value = p.bots[role] ?? '';
  for (const k of MENU_KEYS) menus[k] = popupLines(p[k]);
  sel = menus[tab].length ? 0 : -1;
  botSummary();
  renderEditor();
}

function botSummary(): void {
  const names = Object.values(botValues());
  $('svc-bots-sum').textContent = names.length ? names.join(', ') : 'ninguno';
}

/** El texto de la pestaña actual vuelve a la lista (si se estaba editando como texto). */
function syncFromText(): void {
  if (textMode) menus[tab] = popupLines($<HTMLTextAreaElement>('svc-textarea').value);
}

function renderEditor(focusList = false): void {
  for (const b of $('svc-tabs').querySelectorAll<HTMLElement>('[role=tab]')) {
    const on = b.dataset.menu === tab;
    b.setAttribute('aria-selected', String(on));
    b.tabIndex = on ? 0 : -1;
  }
  $('svc-panel').setAttribute('aria-labelledby', `svc-tab-${tab}`);
  list().setAttribute('aria-label', `Entradas del menú ${$(`svc-tab-${tab}`).textContent}`);
  $('svc-visual').hidden = textMode;
  $('svc-text').hidden = !textMode;
  if (textMode) {
    $<HTMLTextAreaElement>('svc-textarea').value = popupText(menus[tab]);
    $('svc-where').textContent = MENU_WHERE[tab];
    return;
  }
  const lines = menus[tab];
  const bots = botValues();
  const box = list();
  box.replaceChildren();
  if (!lines.length) box.append(el('div', 'empty hint', 'Este menú está vacío: pulsa «Añadir…».'));
  lines.forEach((l, i) => {
    const row = el('div', `svc-row ${l.kind}`);
    row.setAttribute('role', 'option');
    row.dataset.i = String(i);
    row.style.paddingLeft = `${8 + l.depth * 22}px`;
    row.tabIndex = i === sel ? 0 : -1;
    row.setAttribute('aria-selected', String(i === sel));
    row.setAttribute('aria-level', String(l.depth + 1));
    if (l.kind === 'sep') {
      row.append(el('span', 'lb'));
      row.setAttribute('aria-label', 'Separador');
    } else if (l.kind === 'sub') {
      const n = menus[tab].slice(i + 1, popupBlockEnd(lines, i)).filter((x) => x.depth === l.depth + 1).length;
      row.append(el('span', 'lb', l.label), el('span', 'cm', `${n} ${n === 1 ? 'entrada' : 'entradas'}`));
      row.setAttribute('aria-label', `${l.label}, submenú con ${n} ${n === 1 ? 'entrada' : 'entradas'}`);
    } else {
      row.append(el('span', 'lb', l.label), el('span', 'cm', l.command));
      const missing = missingBot(l.command, bots);
      if (missing) row.append(el('span', 'missing', `falta el bot de ${missing}`));
      row.setAttribute('aria-label', `${l.label}${missing ? `, no saldrá: falta el bot de ${missing}` : ''}`);
    }
    row.addEventListener('click', () => select(i));
    row.addEventListener('dblclick', () => void editAt(i));
    box.append(row);
  });
  if (sel < 0 && lines.length) rows()[0]!.tabIndex = 0;
  describe();
  if (focusList) rows()[sel]?.focus();
  rows()[sel]?.scrollIntoView({ block: 'nearest' });
  const l = lines[sel];
  const can = (id: string, on: boolean) => ($<HTMLButtonElement>(id).disabled = !on);
  can('svc-edit', !!l && l.kind !== 'sep');
  can('svc-del', !!l);
  can('svc-up', !!l && !!popupMove(lines, sel, -1));
  can('svc-down', !!l && !!popupMove(lines, sel, 1));
  can('svc-in', !!l && !!popupIndent(lines, sel, 1));
  can('svc-out', !!l && !!popupIndent(lines, sel, -1));
}

/** Rol del bot que usa un comando y que no tiene nombre en esta red (sus entradas no salen en los menús). */
function missingBot(command: string, bots: Partial<Record<ServiceRole, string>>): string | null {
  for (const m of command.matchAll(/\$(nick|chan|reg|memo|oper|host)bot\b/g)) {
    const role = m[1] as ServiceRole;
    if (!bots[role]) return SERVICE_ROLES.find((r) => r.role === role)?.label.toLowerCase() ?? role;
  }
  return null;
}

/** Explica la entrada elegida: qué manda, con un ejemplo, y dónde está. */
function describe(): void {
  const where = $('svc-where');
  const lines = menus[tab];
  const l = lines[sel];
  where.replaceChildren();
  if (!l) {
    where.textContent = MENU_WHERE[tab];
    return;
  }
  let parent = '';
  for (let j = sel - 1; j >= 0; j--) if (lines[j]!.depth < l.depth) {
    parent = lines[j]!.label;
    break;
  }
  const inside = parent ? ` Dentro de «${parent}».` : '';
  if (l.kind === 'sep') {
    where.textContent = `Separador: una raya entre grupos de entradas.${inside}`;
    return;
  }
  if (l.kind === 'sub') {
    where.textContent = `Submenú.${inside} Para meter una entrada, ponla justo debajo y pulsa «Meter en el submenú» (Alt+→).`;
    return;
  }
  const me = sessions.get(editing)?.info.nick ?? 'tu_nick';
  const prompts = servicePrompts(l.command);
  const sent = fillServiceCommand(l.command, { bots: botValues(), chan: '#canal', nick: 'ana', me, answers: prompts.map((p) => `«${p}»`) });
  where.append('Ejemplo, sobre ana en #canal: ');
  sent.forEach((c, k) => {
    if (k) where.append(' y ');
    where.append(el('code', '', c));
  });
  if (prompts.length) where.append(`. Antes pregunta: ${prompts.join(', ')}.`);
  where.append(inside);
}

function select(i: number, focus = true): void {
  sel = Math.max(-1, Math.min(menus[tab].length - 1, i));
  renderEditor(focus);
}

function setTab(k: MenuKey, focusTab = false): void {
  syncFromText();
  tab = k;
  sel = menus[tab].length ? 0 : -1;
  renderEditor();
  if (focusTab) $(`svc-tab-${k}`).focus();
}

function changed(): void {
  resetPending = false;
}

async function editEntry(title: string, l?: PopupLine, sub = false): Promise<{ label: string; command: string } | null> {
  const fields = sub
    ? [{ label: 'Nombre del submenú', value: l?.label ?? '', required: true }]
    : [
        { label: 'Etiqueta', value: l?.label ?? '', required: true, placeholder: 'Dar op' },
        { label: 'Comando', value: l?.command ?? '', required: true, placeholder: '/msg $chanbot OP $chan $nick',
          options: ['/msg $chanbot ', '/msg $nickbot ', '/msg $memobot ', '/msg $operbot ', '/msg $hostbot '] },
      ];
  const v = await askFields(title, fields, {
    ok: l ? 'Guardar' : 'Añadir',
    hint: sub ? undefined : 'Variables: $chanbot, $nickbot… (los bots), $chan (canal), $nick (usuario), $me (tú). $?="Pregunta" pregunta antes de enviar; varios comandos con |.',
  });
  if (!v) return null;
  const label = (v[0] ?? '').trim().replace(/:/g, '');
  if (!label) return null;
  return { label, command: sub ? '' : (v[1] ?? '').trim() };
}

async function editAt(i: number): Promise<void> {
  const l = menus[tab][i];
  if (!l || l.kind === 'sep') return;
  const got = await editEntry(l.kind === 'sub' ? 'Cambiar el submenú' : 'Cambiar la entrada', l, l.kind === 'sub');
  if (got) {
    menus[tab][i] = { ...l, ...got };
    changed();
  }
  select(i);
}

/** Inserta después de la entrada elegida (y de su submenú), al mismo nivel. */
function insertAfterSel(line: Omit<PopupLine, 'depth'>): void {
  const lines = menus[tab];
  const cur = lines[sel];
  const at = cur ? popupBlockEnd(lines, sel) : lines.length;
  lines.splice(at, 0, { ...line, depth: cur?.depth ?? 0 });
  changed();
  select(at);
}

function apply(r: { lines: PopupLine[]; index: number } | null): void {
  if (!r) return;
  menus[tab] = r.lines;
  changed();
  select(r.index);
}

function removeSel(): void {
  const lines = menus[tab];
  if (!lines[sel]) return;
  lines.splice(sel, popupBlockEnd(lines, sel) - sel);
  changed();
  select(Math.min(sel, lines.length - 1));
}

export function openServicesEditor(sid: string): void {
  editing = sid;
  const info = sessions.get(sid)?.info;
  if (!info) return;
  $('svc-title').textContent = `Servicios de ${info.network || info.name}`;
  const detected = presetById(info.services ?? 'anope');
  const custom = (st.settings.services ?? {})[serviceKey(info.name)];
  resetPending = false;
  $<HTMLButtonElement>('svc-reset').disabled = !custom;
  $('svc-detected').textContent = custom
    ? `Personalizado para esta red (basado en ${presetById(custom.id).name}).`
    : `Detectado automáticamente: ${detected.name}.`;
  const selBox = $<HTMLSelectElement>('svc-preset');
  if (!selBox.options.length) {
    for (const p of SERVICE_PRESETS) {
      const o = el('option', '', p.name);
      o.value = p.id;
      selBox.append(o);
    }
  }
  textMode = false;
  $<HTMLInputElement>('svc-textmode').checked = false;
  tab = 'user';
  fillEditor(profileFor(sid));
  const dlg = $<HTMLDialogElement>('dlg-services');
  dlg.returnValue = '';
  dlg.showModal();
  rows()[0]?.focus();
}

/** Al elegir otro tipo se cargan sus bots y menús, que luego se pueden retocar. */
$<HTMLSelectElement>('svc-preset').addEventListener('change', (e) => {
  fillEditor(presetById((e.target as HTMLSelectElement).value));
  changed();
});
for (const { role } of SERVICE_ROLES) $(`svc-bot-${role}`).addEventListener('input', () => {
  botSummary();
  if (!textMode) renderEditor();
});

// Pestañas: clic o ←/→, Inicio/Fin (una sola parada de Tab).
for (const b of $('svc-tabs').querySelectorAll<HTMLElement>('[role=tab]')) b.addEventListener('click', () => setTab(b.dataset.menu as MenuKey));
$('svc-tabs').addEventListener('keydown', (e) => {
  const i = MENU_KEYS.indexOf(tab);
  const to = e.key === 'ArrowRight' ? (i + 1) % 3 : e.key === 'ArrowLeft' ? (i + 2) % 3 : e.key === 'Home' ? 0 : e.key === 'End' ? 2 : -1;
  if (to < 0) return;
  e.preventDefault();
  setTab(MENU_KEYS[to]!, true);
});

$<HTMLInputElement>('svc-textmode').addEventListener('change', (e) => {
  syncFromText();
  textMode = (e.target as HTMLInputElement).checked;
  sel = Math.min(sel, menus[tab].length - 1);
  renderEditor();
});
$('svc-textarea').addEventListener('input', () => changed());

$('svc-add').addEventListener('click', async () => {
  const got = await editEntry('Nueva entrada');
  if (got) insertAfterSel({ kind: 'item', ...got });
  else rows()[sel]?.focus();
});
$('svc-addsub').addEventListener('click', async () => {
  const got = await editEntry('Nuevo submenú', undefined, true);
  if (got) insertAfterSel({ kind: 'sub', ...got });
  else rows()[sel]?.focus();
});
$('svc-addsep').addEventListener('click', () => insertAfterSel({ kind: 'sep', label: '', command: '' }));
$('svc-edit').addEventListener('click', () => void editAt(sel));
$('svc-del').addEventListener('click', () => removeSel());
$('svc-up').addEventListener('click', () => apply(popupMove(menus[tab], sel, -1)));
$('svc-down').addEventListener('click', () => apply(popupMove(menus[tab], sel, 1)));
$('svc-in').addEventListener('click', () => apply(popupIndent(menus[tab], sel, 1)));
$('svc-out').addEventListener('click', () => apply(popupIndent(menus[tab], sel, -1)));

// Teclado de la lista: ↑/↓ Inicio Fin eligen; Intro/F2 editan; Supr quita; Alt+flechas mueven y meten/sacan.
list().addEventListener('keydown', (e) => {
  const n = menus[tab].length;
  if (!n) return;
  const k = e.key;
  if (e.altKey && !e.ctrlKey) {
    const r = k === 'ArrowUp' ? popupMove(menus[tab], sel, -1) : k === 'ArrowDown' ? popupMove(menus[tab], sel, 1)
      : k === 'ArrowRight' ? popupIndent(menus[tab], sel, 1) : k === 'ArrowLeft' ? popupIndent(menus[tab], sel, -1) : undefined;
    if (r === undefined) return;
    e.preventDefault();
    e.stopPropagation();
    apply(r);
    return;
  }
  if (e.ctrlKey || e.metaKey) return;
  const go = (i: number) => {
    e.preventDefault();
    select(i);
  };
  if (k === 'ArrowDown') go(sel + 1);
  else if (k === 'ArrowUp') go(Math.max(0, sel - 1));
  else if (k === 'Home') go(0);
  else if (k === 'End') go(n - 1);
  else if (k === 'PageDown') go(sel + 8);
  else if (k === 'PageUp') go(Math.max(0, sel - 8));
  else if (k === 'Enter' || k === 'F2') {
    e.preventDefault(); // Intro edita la entrada, no guarda la ventana
    void editAt(sel);
  } else if (k === 'Delete') {
    e.preventDefault();
    removeSel();
  }
});

// «Volver a lo detectado» no borra nada por sí solo: carga lo detectado en la ventana y avisa. Guardar lo
// confirma (quita la versión personalizada) y Cancelar lo deshace.
$('svc-reset').addEventListener('click', () => {
  const info = sessions.get(editing)?.info;
  if (!info) return;
  const detected = presetById(info.services ?? 'anope');
  fillEditor(detected);
  resetPending = true;
  $<HTMLButtonElement>('svc-reset').disabled = true;
  $('svc-detected').textContent = `Cargado lo detectado (${detected.name}). Guardar quita tu versión personalizada; Cancelar la conserva.`;
  $('svc-form').querySelector<HTMLButtonElement>('button[value=ok]')?.focus();
});

$<HTMLFormElement>('svc-form').addEventListener('submit', (e) => {
  const submitter = (e as SubmitEvent).submitter as HTMLButtonElement | null;
  // Intro en un campo envía sin «submitter»: cuenta como Guardar (Cancelar es type=button y cierra aparte).
  if (submitter && submitter.value !== 'ok') return;
  const info = sessions.get(editing)?.info;
  if (!info) return;
  if (resetPending) {
    resetPending = false;
    const services = { ...(st.settings.services ?? {}) };
    delete services[serviceKey(info.name)];
    st.settings = { ...st.settings, services };
    void window.onda.invoke('settings:update', { services });
    return;
  }
  syncFromText();
  const base = presetById($<HTMLSelectElement>('svc-preset').value);
  const profile: ServiceProfile = {
    id: base.id,
    name: `${info.name} (personalizado)`,
    bots: botValues(),
    user: popupText(menus.user),
    channel: popupText(menus.channel),
    server: popupText(menus.server),
  };
  const services = { ...(st.settings.services ?? {}), [serviceKey(info.name)]: profile };
  st.settings = { ...st.settings, services };
  void window.onda.invoke('settings:update', { services });
});
