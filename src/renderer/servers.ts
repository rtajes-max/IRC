/**
 * Ventana «Servidores», como la de mIRC: tus redes y las redes públicas activas, cada una con
 * sus servidores. Doble clic en una red o en un servidor para conectar.
 */
import { NETWORK_CATALOG, type CatalogNetwork, type CatalogServer } from '../core/network-catalog';
import type { NetworkConfig, Settings } from '../core/types';
import { $, el } from './dom';
import { dialog, editNetwork } from './dialogs';
import { st } from './state';

type Entry =
  | { kind: 'mine'; net: NetworkConfig }
  | { kind: 'public'; net: CatalogNetwork };

let sortBy: 'name' | 'users' = 'users';
const expanded = new Set<string>();
/** Selección: «red» o «red\u0000índice de servidor». */
let selected = '';

const keyOf = (e: Entry) => `${e.kind}:${e.net.name}`;

function entries(): Entry[] {
  const mine: Entry[] = st.networks.map((net) => ({ kind: 'mine', net }));
  const hidden = new Set((st.settings.hiddenNetworks ?? []).map((n) => n.toLowerCase()));
  const pub: Entry[] = NETWORK_CATALOG.filter((n) => !hidden.has(n.name.toLowerCase())).map((net) => ({ kind: 'public', net }));
  pub.sort((a, b) =>
    sortBy === 'users'
      ? ((b.net as CatalogNetwork).users ?? 0) - ((a.net as CatalogNetwork).users ?? 0)
      : a.net.name.localeCompare(b.net.name, 'es', { sensitivity: 'base' }),
  );
  return [...mine, ...pub];
}

function serversOf(e: Entry): CatalogServer[] {
  if (e.kind === 'public') return e.net.servers;
  return [{ host: e.net.host, port: e.net.port, tls: e.net.tls, label: '' }];
}

function matches(e: Entry, q: string): boolean {
  if (!q) return true;
  const hay = [e.net.name, ...serversOf(e).map((s) => s.host), e.kind === 'public' ? `${e.net.lang} ${e.net.website} ${e.net.category ?? ''}` : ''].join(' ').toLowerCase();
  return hay.includes(q);
}

function findSelected(): { entry: Entry; server?: CatalogServer } | null {
  const [k, idx] = selected.split('\u0000');
  const entry = entries().find((e) => keyOf(e) === k);
  if (!entry) return null;
  return { entry, server: idx === undefined ? undefined : serversOf(entry)[Number(idx)] };
}

/** Datos de conexión para una red (y opcionalmente un servidor concreto). */
function configFor(entry: Entry, server?: CatalogServer): NetworkConfig {
  if (entry.kind === 'mine') return server ? { ...entry.net, host: server.host, port: server.port, tls: server.tls } : entry.net;
  const srv = server ?? entry.net.servers.find((s) => s.tls) ?? entry.net.servers[0];
  return { name: entry.net.name, host: srv.host, port: srv.port, tls: srv.tls, nick: st.settings.nick };
}

function connect(entry: Entry, server?: CatalogServer): void {
  dialog('dlg-servers').close();
  void window.onda.invoke('connect', configFor(entry, server), false);
}

function tlsBadge(s: CatalogServer): HTMLElement {
  const b = el('span', 'srv-port' + (s.tls ? ' tls' : ''), `${s.port}${s.tls ? ' · TLS' : ''}`);
  b.title = s.tls ? 'Conexión cifrada' : 'Sin cifrar';
  return b;
}

const CATEGORY_LABEL = { adultos: 'Adultos', descargas: 'Descargas' } as const;

function categoryTag(c: 'adultos' | 'descargas'): HTMLElement {
  const t = el('span', `srv-cat ${c}`, CATEGORY_LABEL[c]);
  t.title = c === 'adultos' ? 'Red de contenido para adultos' : 'Red dedicada a compartir archivos';
  return t;
}

function render(): void {
  const tree = $('srv-tree');
  const q = $<HTMLInputElement>('srv-filter').value.trim().toLowerCase();
  tree.replaceChildren();
  let lastKind = '';
  const list = entries().filter((e) => matches(e, q));
  for (const e of list) {
    if (e.kind !== lastKind) {
      tree.append(el('div', 'srv-group', e.kind === 'mine' ? 'Mis redes' : 'Redes públicas'));
      lastKind = e.kind;
    }
    const k = keyOf(e);
    const servers = serversOf(e);
    const open = expanded.has(k) || (!!q && servers.some((s) => s.host.toLowerCase().includes(q)));
    const row = el('div', 'srv-net' + (selected === k ? ' sel' : ''));
    row.setAttribute('role', 'treeitem');
    row.setAttribute('aria-expanded', String(open));
    row.setAttribute('aria-selected', String(selected === k));
    const twisty = el('button', 'srv-twisty', open ? '▾' : '▸');
    twisty.type = 'button';
    twisty.tabIndex = -1;
    twisty.setAttribute('aria-label', open ? 'Plegar' : 'Desplegar');
    twisty.addEventListener('click', (ev) => {
      ev.stopPropagation();
      if (open) expanded.delete(k);
      else expanded.add(k);
      render();
    });
    row.append(twisty, el('span', 'srv-folder', e.kind === 'mine' ? '★' : '▣'), el('span', 'srv-name', e.net.name));
    if (e.kind === 'public' && e.net.category) row.append(categoryTag(e.net.category));
    if (e.kind === 'public' && e.net.users) row.append(el('span', 'srv-users', `${e.net.users.toLocaleString('es-ES')} usuarios`));
    row.addEventListener('click', () => select(k));
    row.addEventListener('dblclick', () => connect(e));
    tree.append(row);
    if (open) {
      servers.forEach((s, i) => {
        const sk = `${k}\u0000${i}`;
        const srow = el('div', 'srv-host' + (selected === sk ? ' sel' : ''));
        srow.setAttribute('role', 'treeitem');
        srow.setAttribute('aria-selected', String(selected === sk));
        srow.append(el('span', 'srv-label', s.label || 'Servidor'), el('span', 'srv-hostname', s.host), tlsBadge(s));
        srow.addEventListener('click', () => select(sk));
        srow.addEventListener('dblclick', () => connect(e, s));
        tree.append(srow);
      });
    }
  }
  if (!list.length) tree.append(el('div', 'empty', 'Ninguna red coincide con la búsqueda.'));
  $('srv-restore').hidden = !(st.settings.hiddenNetworks ?? []).length;
  $('srv-sort').textContent = sortBy === 'users' ? 'Ordenar: usuarios' : 'Ordenar: A–Z';
  renderDetail();
  tree.querySelector('.sel')?.scrollIntoView({ block: 'nearest' });
}

function select(k: string): void {
  selected = k;
  render();
}

function renderDetail(): void {
  const box = $('srv-detail');
  box.replaceChildren();
  const cur = findSelected();
  $<HTMLButtonElement>('srv-connect').disabled = !cur;
  $<HTMLButtonElement>('srv-edit').disabled = !cur;
  $<HTMLButtonElement>('srv-delete').disabled = !cur;
  if (!cur) {
    box.append(el('p', 'hint', 'Elige una red para ver sus datos.'));
    return;
  }
  const { entry, server } = cur;
  box.append(el('h3', '', entry.net.name));
  const dl = el('dl');
  const add = (dt: string, dd: string | HTMLElement) => {
    dl.append(el('dt', '', dt));
    const d = el('dd');
    d.append(dd);
    dl.append(d);
  };
  const srv = server ?? (entry.kind === 'public' ? entry.net.servers.find((s) => s.tls) ?? entry.net.servers[0] : serversOf(entry)[0]);
  add('Servidor', srv.host);
  add('Puerto', `${srv.port}${srv.tls ? ' (cifrado TLS)' : ' (sin cifrar)'}`);
  if (entry.kind === 'public') {
    if (entry.net.category) add('Tipo', categoryTag(entry.net.category));
    if (entry.net.lang) add('Idioma', entry.net.lang);
    if (entry.net.users) add('Usuarios', `≈ ${entry.net.users.toLocaleString('es-ES')}`);
    if (entry.net.website) {
      const a = el('a', '', entry.net.website.replace(/^https?:\/\//, ''));
      a.href = entry.net.website;
      a.target = '_blank';
      a.rel = 'noreferrer noopener';
      add('Web', a);
    }
  } else {
    add('Nick', entry.net.nick || st.settings.nick);
    if (entry.net.autojoin?.length) add('Canales', entry.net.autojoin.join(', '));
  }
  box.append(dl);
  if (entry.kind === 'public' && entry.net.notes) box.append(el('p', 'hint', entry.net.notes));
}

function move(delta: number): void {
  const rows = [...$('srv-tree').querySelectorAll<HTMLElement>('.srv-net, .srv-host')];
  if (!rows.length) return;
  const i = rows.findIndex((r) => r.classList.contains('sel'));
  const next = rows[Math.max(0, Math.min(rows.length - 1, i + delta))];
  next.click();
}

export function openServers(): void {
  if (!selected) {
    const first = entries()[0];
    if (first) selected = keyOf(first);
  }
  $<HTMLInputElement>('srv-filter').value = '';
  render();
  dialog('dlg-servers').showModal();
  $('srv-tree').focus();
}

$('srv-filter').addEventListener('input', render);
$('srv-tree').addEventListener('keydown', (e) => {
  const cur = findSelected();
  if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
    e.preventDefault();
    move(e.key === 'ArrowDown' ? 1 : -1);
  } else if (e.key === 'Enter' && cur) {
    e.preventDefault();
    connect(cur.entry, cur.server);
  } else if ((e.key === 'ArrowRight' || e.key === 'ArrowLeft') && cur && !cur.server) {
    e.preventDefault();
    if (e.key === 'ArrowRight') expanded.add(keyOf(cur.entry));
    else expanded.delete(keyOf(cur.entry));
    render();
  }
});
$('srv-connect').addEventListener('click', () => {
  const cur = findSelected();
  if (cur) connect(cur.entry, cur.server);
});
$('srv-add').addEventListener('click', () => {
  dialog('dlg-servers').close();
  editNetwork({ name: '', host: '', port: 6697, tls: true, nick: st.settings.nick });
});
$('srv-edit').addEventListener('click', () => {
  const cur = findSelected();
  if (!cur) return;
  dialog('dlg-servers').close();
  // Editar una red pública crea una copia en «Mis redes» con tus datos (nick, canales, cuenta).
  editNetwork(configFor(cur.entry, cur.server));
});
$('srv-delete').addEventListener('click', async () => {
  const cur = findSelected();
  if (!cur) return;
  if (cur.entry.kind === 'mine') {
    const name = cur.entry.net.name;
    await window.onda.invoke('network:remove', name);
    st.networks = st.networks.filter((n) => n.name !== name);
  } else {
    const hidden = [...(st.settings.hiddenNetworks ?? []), cur.entry.net.name];
    // Se aplica ya en la lista; el ajuste guardado llega después por el canal de eventos.
    st.settings = { ...st.settings, hiddenNetworks: hidden };
    await window.onda.invoke('settings:update', { hiddenNetworks: hidden } satisfies Partial<Settings>);
  }
  selected = '';
  render();
});
$('srv-sort').addEventListener('click', () => {
  sortBy = sortBy === 'users' ? 'name' : 'users';
  render();
});
$('srv-restore').addEventListener('click', async () => {
  st.settings = { ...st.settings, hiddenNetworks: [] };
  await window.onda.invoke('settings:update', { hiddenNetworks: [] } satisfies Partial<Settings>);
  render();
});
