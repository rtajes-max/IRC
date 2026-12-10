/**
 * Ventana de modos y tema de un canal, como la «Channel Central» de mIRC: tema (con los anteriores),
 * listas de vetos, excepciones e invitaciones, y los modos del canal con casillas.
 */
import type { ChannelInfo, ModeListEntry, UiEvent } from '../core/types';
import { stripFormatting } from '../core/irc/formatting';
import { $, el, key } from './dom';
import { sessions } from './state';

const LIST_LABELS: Record<string, { tab: string; hint: string }> = {
  b: { tab: 'Vetos', hint: 'Quien coincida con la máscara no puede entrar.' },
  e: { tab: 'Excepciones', hint: 'Quien coincida puede entrar aunque esté vetado.' },
  I: { tab: 'Invitaciones', hint: 'Quien coincida puede entrar aunque el canal sea solo con invitación.' },
  q: { tab: 'Silenciados', hint: 'Quien coincida puede estar en el canal pero no hablar.' },
};

const FLAG_LABELS: Record<string, string> = {
  t: 'Solo los operadores cambian el tema',
  n: 'Sin mensajes desde fuera del canal',
  i: 'Solo con invitación',
  m: 'Moderado (solo hablan los op y quien tiene voz)',
  p: 'Privado',
  s: 'Secreto (no sale en /list)',
  C: 'Sin peticiones CTCP',
};

type ListState = ModeListEntry[] | 'loading' | { error: string };

interface Central {
  sid: string;
  channel: string;
  info: ChannelInfo;
  tab: string;
  lists: Map<string, ListState>;
  selected: string | null;
  /** El usuario ha tocado los modos: no se sobrescriben con lo que llegue del servidor. */
  dirty: boolean;
  /** Eres @ (o %): puedes cambiar los modos y las listas. */
  op: boolean;
}

let cur: Central | null = null;

// --------------------------------------------------------- historial de temas

const TOPICS_KEY = 'onda.topics';

function topicsKey(sid: string, channel: string): string {
  return `${key(sessions.get(sid)?.info.name ?? '')}|${key(channel)}`;
}

function loadTopics(): Record<string, string[]> {
  try {
    const v = JSON.parse(localStorage.getItem(TOPICS_KEY) ?? '{}');
    return v && typeof v === 'object' ? v : {};
  } catch {
    return {};
  }
}

/** Guarda un tema visto en el canal (los 15 últimos, sin repetir). */
export function rememberTopic(sid: string, channel: string, topic: string): void {
  if (!topic.trim()) return;
  const all = loadTopics();
  const k = topicsKey(sid, channel);
  const list = (all[k] ?? []).filter((t) => t !== topic);
  all[k] = [topic, ...list].slice(0, 15);
  try {
    localStorage.setItem(TOPICS_KEY, JSON.stringify(all));
  } catch {
    // sin almacenamiento: el historial simplemente no se guarda
  }
}

/** Temas anteriores de un canal (del más reciente al más antiguo), sin el actual. */
export function topicHistory(sid: string, channel: string, current = ''): string[] {
  return (loadTopics()[topicsKey(sid, channel)] ?? []).filter((t) => t !== current);
}

// ----------------------------------------------------------------- ventana

export async function openChanCentral(sid: string, channel: string): Promise<void> {
  const info = await window.onda.invoke<ChannelInfo | null>('chan:info', sid, channel);
  if (!info) return;
  const lists = info.listModes.split('').filter((m) => LIST_LABELS[m]);
  const op = /[~&@%]/.test(info.myPrefix);
  cur = { sid, channel: info.channel, info, tab: lists[0] ?? '', lists: new Map(), selected: null, dirty: false, op };
  rememberTopic(sid, info.channel, info.topic);
  $('cc-title').textContent = `Modos y tema de ${info.channel}`;
  // Sin @ no se deja editar lo que el servidor va a rechazar (y se dice por qué, antes de escribir nada).
  const topicLocked = !op && 't' in info.modes;
  const note = $('cc-note');
  note.hidden = op;
  note.textContent = op ? '' : topicLocked
    ? `No eres operador de ${info.channel}: el tema y los modos solo se pueden ver. El canal tiene +t, así que para cambiar el tema necesitas @.`
    : `No eres operador de ${info.channel}: puedes cambiar el tema, pero los modos y las listas solo se pueden ver (necesitas @).`;
  const topicBox = $<HTMLInputElement>('cc-topic');
  topicBox.value = info.topic;
  topicBox.readOnly = topicLocked;
  if (topicLocked) topicBox.setAttribute('aria-describedby', 'cc-note');
  else topicBox.removeAttribute('aria-describedby');
  $<HTMLFieldSetElement>('cc-modes-fs').disabled = !op;
  $<HTMLInputElement>('cc-mask').readOnly = !op;
  $<HTMLButtonElement>('cc-add').disabled = !op;
  renderHistory();
  if (topicLocked) $<HTMLSelectElement>('cc-history').disabled = true;
  renderTabs(lists);
  renderModes();
  $<HTMLInputElement>('cc-mask').value = '';
  const dlg = $<HTMLDialogElement>('dlg-chan');
  dlg.returnValue = '';
  if (!dlg.open) dlg.showModal();
  if (cur.tab) requestList(cur.tab);
}

function renderHistory(): void {
  if (!cur) return;
  const sel = $<HTMLSelectElement>('cc-history');
  const topics = loadTopics()[topicsKey(cur.sid, cur.channel)] ?? [];
  sel.replaceChildren(el('option', '', topics.length ? `Temas anteriores (${topics.length})` : 'Sin temas anteriores'));
  for (const t of topics) {
    const o = el('option', '', stripFormatting(t).slice(0, 120));
    o.value = t;
    sel.append(o);
  }
  sel.disabled = !topics.length;
  sel.selectedIndex = 0;
}

function renderTabs(lists: string[]): void {
  const tabs = $('cc-tabs');
  tabs.replaceChildren();
  $('cc-lists').hidden = !lists.length;
  for (const m of lists) {
    const t = el('button', 'cc-tab', LIST_LABELS[m]!.tab);
    t.type = 'button';
    t.setAttribute('role', 'tab');
    t.dataset.mode = m;
    t.addEventListener('click', () => {
      if (!cur) return;
      cur.tab = m;
      cur.selected = null;
      $<HTMLInputElement>('cc-mask').value = '';
      if (!cur.lists.has(m)) requestList(m);
      renderList();
    });
    tabs.append(t);
  }
  renderList();
}

function requestList(mode: string): void {
  if (!cur) return;
  cur.lists.set(mode, 'loading');
  renderList();
  void window.onda.invoke('chan:list', cur.sid, cur.channel, mode);
}

function renderList(): void {
  if (!cur) return;
  $('cc-tabs').querySelectorAll<HTMLElement>('.cc-tab').forEach((t) => {
    const on = t.dataset.mode === cur!.tab;
    t.classList.toggle('active', on);
    t.setAttribute('aria-selected', String(on));
  });
  const box = $('cc-list');
  box.replaceChildren();
  const state = cur.lists.get(cur.tab);
  $('cc-list-hint').textContent = LIST_LABELS[cur.tab]?.hint ?? '';
  if (state === 'loading' || state === undefined) box.append(el('div', 'cc-empty', 'Pidiendo la lista al servidor…'));
  else if (!Array.isArray(state)) box.append(el('div', 'cc-empty error', state.error));
  else if (!state.length) box.append(el('div', 'cc-empty', 'La lista está vacía.'));
  else {
    for (const e of state) {
      const row = el('button', 'cc-row' + (cur.selected === e.mask ? ' selected' : ''));
      row.type = 'button';
      row.setAttribute('role', 'option');
      row.append(
        el('span', 'm', e.mask),
        el('span', 'by', e.by || ''),
        el('span', 'at', e.at ? new Date(e.at).toLocaleString('es', { dateStyle: 'short', timeStyle: 'short' }) : ''),
      );
      row.addEventListener('click', () => {
        if (!cur) return;
        cur.selected = e.mask;
        $<HTMLInputElement>('cc-mask').value = e.mask;
        renderList();
      });
      box.append(row);
    }
  }
  const has = !!cur.selected && cur.op;
  $<HTMLButtonElement>('cc-edit').disabled = !has;
  $<HTMLButtonElement>('cc-del').disabled = !has;
}

function renderModes(): void {
  if (!cur) return;
  const box = $('cc-modes-box');
  box.replaceChildren();
  const { flagModes, paramModes, modes } = cur.info;
  for (const m of Object.keys(FLAG_LABELS)) {
    if (!flagModes.includes(m)) continue;
    const label = el('label', 'check');
    const cb = el('input');
    cb.type = 'checkbox';
    cb.dataset.mode = m;
    cb.checked = m in modes;
    label.append(cb, ` ${FLAG_LABELS[m]} `, el('code', '', `+${m}`));
    box.append(label);
  }
  if (paramModes.includes('k')) {
    const label = el('label', 'check param');
    const cb = el('input');
    cb.type = 'checkbox';
    cb.dataset.mode = 'k';
    cb.checked = 'k' in modes;
    const v = el('input');
    v.id = 'cc-key';
    v.placeholder = 'clave';
    v.value = modes.k && modes.k !== '*' ? modes.k : '';
    v.addEventListener('input', () => (cb.checked = !!v.value));
    label.append(cb, ' Con clave para entrar ', v);
    box.append(label);
  }
  if (paramModes.includes('l')) {
    const label = el('label', 'check param');
    const cb = el('input');
    cb.type = 'checkbox';
    cb.dataset.mode = 'l';
    cb.checked = 'l' in modes;
    const v = el('input');
    v.id = 'cc-limit';
    v.type = 'number';
    v.min = '1';
    v.value = modes.l ?? '';
    v.addEventListener('input', () => (cb.checked = !!v.value));
    label.append(cb, ' Límite de ', v, ' usuarios');
    box.append(label);
  }
  const known = new Set([...Object.keys(FLAG_LABELS), 'k', 'l']);
  const others = Object.entries(modes).filter(([m]) => !known.has(m) || !(flagModes + paramModes).includes(m));
  $('cc-other').textContent = others.length
    ? `Otros modos activos: +${others.map(([m]) => m).join('')}${others.some(([, v]) => v) ? ' ' + others.map(([, v]) => v).filter(Boolean).join(' ') : ''}`
    : '';
  box.querySelectorAll('input').forEach((i) => i.addEventListener('input', () => cur && (cur.dirty = true)));
}

function apply(): void {
  if (!cur) return;
  const { sid, channel, info } = cur;
  const topic = $<HTMLInputElement>('cc-topic').value;
  if (topic !== info.topic && !$<HTMLInputElement>('cc-topic').readOnly) {
    void window.onda.invoke('chan:apply', sid, channel, { topic });
    rememberTopic(sid, channel, topic);
  }
  // Todos los cambios de modos en una sola orden MODE (los servidores limitan las líneas por segundo).
  let modes = '';
  let sign = '';
  const args: string[] = [];
  const add = (sg: '+' | '-', m: string, arg?: string) => {
    modes += (sign === sg ? '' : sg) + m;
    sign = sg;
    if (arg !== undefined) args.push(arg);
  };
  for (const cb of $('cc-modes-box').querySelectorAll<HTMLInputElement>('input[type=checkbox]')) {
    const m = cb.dataset.mode!;
    if (m === 'k' || m === 'l') continue;
    if (!cb.checked && m in info.modes) add('-', m);
  }
  const keyBox = document.querySelector<HTMLInputElement>('#cc-modes-box input[data-mode="k"]');
  const wantKey = keyBox?.checked ? $<HTMLInputElement>('cc-key').value.trim().replace(/\s/g, '') : '';
  const hadKey = info.modes.k;
  if (keyBox && hadKey !== undefined && (!wantKey || (wantKey !== hadKey && hadKey !== '*'))) add('-', 'k', hadKey || '*');
  const limBox = document.querySelector<HTMLInputElement>('#cc-modes-box input[data-mode="l"]');
  const n = Math.floor(Number(document.querySelector<HTMLInputElement>('#cc-limit')?.value));
  const wantLim = limBox?.checked && n > 0 ? String(n) : '';
  if (limBox && !wantLim && info.modes.l !== undefined) add('-', 'l');
  for (const cb of $('cc-modes-box').querySelectorAll<HTMLInputElement>('input[type=checkbox]')) {
    const m = cb.dataset.mode!;
    if (m === 'k' || m === 'l') continue;
    if (cb.checked && !(m in info.modes)) add('+', m);
  }
  if (keyBox && wantKey && wantKey !== hadKey) add('+', 'k', wantKey);
  if (limBox && wantLim && wantLim !== info.modes.l) add('+', 'l', wantLim);
  if (modes && cur.op) void window.onda.invoke('chan:apply', sid, channel, { modes, args });
}

function listChange(sign: '+' | '-', mask: string): void {
  if (!cur || !mask) return;
  void window.onda.invoke('chan:apply', cur.sid, cur.channel, { modes: sign + cur.tab, args: [mask] });
}

/** Tras cambiar una lista, se vuelve a pedir para ver cómo ha quedado. */
function refreshSoon(): void {
  const c = cur;
  if (!c) return;
  c.selected = null;
  window.setTimeout(() => cur === c && requestList(c.tab), 700);
}

$('cc-add').addEventListener('click', () => {
  const mask = $<HTMLInputElement>('cc-mask').value.trim().replace(/\s/g, '');
  if (!mask) return;
  listChange('+', mask);
  $<HTMLInputElement>('cc-mask').value = '';
  refreshSoon();
});
$('cc-edit').addEventListener('click', () => {
  const mask = $<HTMLInputElement>('cc-mask').value.trim().replace(/\s/g, '');
  if (!cur?.selected || !mask || mask === cur.selected) return;
  listChange('-', cur.selected);
  listChange('+', mask);
  refreshSoon();
});
$('cc-del').addEventListener('click', () => {
  if (!cur?.selected) return;
  listChange('-', cur.selected);
  $<HTMLInputElement>('cc-mask').value = '';
  refreshSoon();
});
$('cc-refresh').addEventListener('click', () => cur && requestList(cur.tab));
$('cc-mask').addEventListener('keydown', (e) => {
  if (e.key === 'Enter' && cur?.op) {
    e.preventDefault();
    $('cc-add').click();
  }
});
$<HTMLSelectElement>('cc-history').addEventListener('change', (e) => {
  const sel = e.target as HTMLSelectElement;
  if (sel.selectedIndex > 0) $<HTMLInputElement>('cc-topic').value = sel.value;
  sel.selectedIndex = 0;
});
$<HTMLFormElement>('cc-form').addEventListener('submit', (e) => {
  const submitter = (e as SubmitEvent).submitter as HTMLButtonElement | null;
  if (submitter?.value === 'ok') apply();
});
$('dlg-chan').addEventListener('close', () => (cur = null));

/** Modos o listas que llegan del servidor mientras la ventana está abierta. */
export function chanCentralEvent(ev: UiEvent): void {
  if (!cur) return;
  if (ev.type === 'chanmodes' && ev.sid === cur.sid && key(ev.channel) === key(cur.channel)) {
    cur.info.modes = ev.modes;
    if (!cur.dirty) renderModes();
  } else if (ev.type === 'modelist' && ev.sid === cur.sid && key(ev.channel) === key(cur.channel)) {
    cur.lists.set(ev.mode, ev.error ? { error: `El servidor no la muestra: ${ev.error}` } : ev.entries);
    if (ev.mode === cur.tab) renderList();
  }
}
