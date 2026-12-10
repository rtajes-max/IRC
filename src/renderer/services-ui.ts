/** Menús de los servicios de cada red (NickServ/ChanServ, CHaN/NiCK/CReG, X, Q…) y la ventana para personalizarlos. */
import {
  SERVICE_PRESETS, SERVICE_ROLES, ServiceMenuEntry, ServiceProfile, ServiceRole, fillServiceCommand, parseServiceMenu, presetById,
  serviceCommandUsable, serviceKey, servicePrompts,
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

let editing = '';
/** «Volver a lo detectado» pulsado: Guardar quita la versión personalizada; Cancelar la conserva. */
let resetPending = false;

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
  $('svc-title').textContent = `Servicios de ${info.network || info.name}`;
  const detected = presetById(info.services ?? 'anope');
  const custom = (st.settings.services ?? {})[serviceKey(info.name)];
  resetPending = false;
  $<HTMLButtonElement>('svc-reset').disabled = !custom;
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

// «Volver a lo detectado» no borra nada por sí solo: carga lo detectado en la ventana y avisa. Guardar lo
// confirma (quita la versión personalizada) y Cancelar lo deshace.
$('svc-reset').addEventListener('click', () => {
  const info = sessions.get(editing)?.info;
  if (!info) return;
  const detected = presetById(info.services ?? 'anope');
  fillEditor(detected);
  resetPending = true;
  $<HTMLButtonElement>('svc-reset').disabled = true;
  $('svc-detected').textContent = `Cargado lo detectado (${detected.name}). Pulsa Guardar para quitar tu versión personalizada, o Cancelar para conservarla.`;
  $('svc-form').querySelector<HTMLButtonElement>('button[value=ok]')?.focus();
});
// Si después de volver a lo detectado se retoca algo, Guardar lo guarda como una versión personalizada nueva.
$('svc-form').addEventListener('input', () => (resetPending = false));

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
