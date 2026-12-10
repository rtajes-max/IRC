/** Menús de los servicios de cada red (NickServ/ChanServ, CHaN/NiCK/CReG, X, Q…) y la ventana para personalizarlos. */
import {
  SERVICE_PRESETS, SERVICE_ROLES, ServiceMenuEntry, ServiceProfile, ServiceRole, fillServiceCommand, parseServiceMenu, presetById,
  serviceCommandUsable, serviceKey, servicePrompts,
} from '../core/services';
import { askFields } from './dialogs';
import { $, el } from './dom';
import { type MenuItem, literal } from './menu-model';
import { sessions, st } from './state';

/** Nombre con el que se guarda la personalización: el de la red tal como la tienes guardada. */
function networkName(sid: string): string {
  return sessions.get(sid)?.info.name ?? '';
}

/** Perfil de servicios en uso para una conexión: el personalizado o el detectado. */
export function profileFor(sid: string): ServiceProfile {
  const info = sessions.get(sid)?.info;
  const custom = st.settings.services ?? {};
  return custom[serviceKey(info?.name ?? '')] ?? custom[serviceKey(info?.network ?? '')] ?? presetById(info?.services ?? 'anope');
}

/** Nombre corto para el submenú: «Servicios (CHaN)», «Servicios (ChanServ)»… */
export function servicesLabel(sid: string, which: 'user' | 'channel' | 'server'): string {
  const b = profileFor(sid).bots;
  const bot = which === 'server' ? b.nick || b.chan : b.chan || b.nick;
  return bot ? `Servicios (${bot})` : 'Servicios';
}

/** Bot que atiende un menú de servicios en esta red (NickServ, ChanServ, CHaN…), o '' si no hay. */
export function serviceBot(sid: string, which: 'user' | 'channel' | 'server'): string {
  const b = profileFor(sid).bots;
  return (which === 'server' ? b.nick || b.chan : b.chan || b.nick) ?? '';
}

/**
 * Elementos de menú de servicios para un usuario, un canal o la ventana del servidor. `run` envía cada
 * comando a la ventana. Al final, un acceso para personalizar el menú de esta red.
 */
export function serviceItems(
  sid: string,
  which: 'user' | 'channel' | 'server',
  ctx: { chan?: string; nick?: string },
  run: (command: string) => void,
  opts: { customize?: boolean } = {},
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
        if (sub.some(Boolean)) out.push([e.label, sub]);
      } else if (e.command && serviceCommandUsable(e.command, vars)) {
        const command = e.command;
        out.push([e.label, async () => {
          const prompts = servicePrompts(command);
          let answers: string[] = [];
          if (prompts.length) {
            const got = await askFields(e.label.replace(/…$/, ''), prompts.map((label) => ({ label })));
            if (!got) return;
            answers = got;
          }
          for (const c of fillServiceCommand(command, { ...vars, answers })) run(c);
        }]);
      }
    }
    while (out.length && out[out.length - 1] === null) out.pop();
    return out;
  };
  const items = build(parseServiceMenu(p[which]));
  if (opts.customize === false) return items;
  if (items.length) items.push(null);
  items.push([`Personalizar los servicios de ${literal(networkName(sid))}…`, () => openServicesEditor(sid)]);
  return items;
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

let editing = '';

function fillEditor(p: ServiceProfile): void {
  $<HTMLSelectElement>('svc-preset').value = SERVICE_PRESETS.some((x) => x.id === p.id) ? p.id : 'anope';
  for (const { role } of SERVICE_ROLES) $<HTMLInputElement>(`svc-bot-${role}`).value = p.bots[role] ?? '';
  $<HTMLTextAreaElement>('svc-user').value = p.user;
  $<HTMLTextAreaElement>('svc-channel').value = p.channel;
  $<HTMLTextAreaElement>('svc-server').value = p.server;
}

export function openServicesEditor(sid: string): void {
  editing = sid;
  const info = sessions.get(sid)?.info;
  if (!info) return;
  $('svc-title').textContent = `Servicios de ${info.name}`;
  const detected = presetById(info.services ?? 'anope');
  const custom = (st.settings.services ?? {})[serviceKey(info.name)];
  $('svc-detected').textContent = custom
    ? `Tienes una versión personalizada para esta red (basada en ${presetById(custom.id).name}).`
    : `Detectado automáticamente: ${detected.name}.`;
  const sel = $<HTMLSelectElement>('svc-preset');
  if (!sel.options.length) {
    for (const p of SERVICE_PRESETS) {
      const o = el('option', '', p.name);
      o.value = p.id;
      sel.append(o);
    }
  }
  fillEditor(profileFor(sid));
  const dlg = $<HTMLDialogElement>('dlg-services');
  dlg.returnValue = '';
  dlg.showModal();
}

/** Al elegir otro tipo se cargan sus bots y menús, que luego se pueden retocar. */
$<HTMLSelectElement>('svc-preset').addEventListener('change', (e) => fillEditor(presetById((e.target as HTMLSelectElement).value)));

$('svc-reset').addEventListener('click', () => {
  const info = sessions.get(editing)?.info;
  if (!info) return;
  const services = { ...(st.settings.services ?? {}) };
  delete services[serviceKey(info.name)];
  st.settings = { ...st.settings, services };
  void window.onda.invoke('settings:update', { services });
  $<HTMLDialogElement>('dlg-services').close();
});

$<HTMLFormElement>('svc-form').addEventListener('submit', (e) => {
  const submitter = (e as SubmitEvent).submitter as HTMLButtonElement | null;
  if (submitter?.value !== 'ok') return;
  const info = sessions.get(editing)?.info;
  if (!info) return;
  const bots: Partial<Record<ServiceRole, string>> = {};
  for (const { role } of SERVICE_ROLES) {
    const v = $<HTMLInputElement>(`svc-bot-${role}`).value.trim().replace(/\s/g, '');
    if (v) bots[role] = v;
  }
  const base = presetById($<HTMLSelectElement>('svc-preset').value);
  const profile: ServiceProfile = {
    id: base.id,
    name: `${info.name} (personalizado)`,
    bots,
    user: $<HTMLTextAreaElement>('svc-user').value,
    channel: $<HTMLTextAreaElement>('svc-channel').value,
    server: $<HTMLTextAreaElement>('svc-server').value,
  };
  const services = { ...(st.settings.services ?? {}), [serviceKey(info.name)]: profile };
  st.settings = { ...st.settings, services };
  void window.onda.invoke('settings:update', { services });
});
