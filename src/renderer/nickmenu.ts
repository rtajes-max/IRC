/**
 * Menú de un nick (lista de usuarios y nicks de la conversación), sin DOM: app.ts le pasa el estado y una
 * función `run(acción, nicks, evento)`. Depende de la situación: solo aparece lo que procede (Dar o Quitar
 * op según su prefijo), sin @ hay una fila gris con el motivo, sobre ti mismo no hay «Expulsar» y el bloque
 * de operador de red solo sale con el modo +o. Las letras de acceso son únicas en cada nivel contando todas
 * las variantes (lo comprueba test/nickmenu.test.ts), así que «tecla Menú + O/V/X/T/I…» ejecuta sin más.
 */
import { type MenuItem, literal } from './menu-model';

export interface NickTarget {
  nick: string;
  /** Prefijo en el canal («@», «%+», «» …). */
  prefix: string;
}

export type NickRun = (action: string, nicks: string[], e?: MouseEvent | KeyboardEvent) => void;

export interface NickMenuContext {
  run: NickRun;
  /** Nick o nicks sobre los que actúa el menú (con varios, el menú de selección múltiple). */
  targets: NickTarget[];
  /** Tu nick en esa red. */
  me: string;
  /** Canal en el que estás viendo al nick (sin él, no hay acciones de canal). */
  chan?: {
    name: string;
    /** Tu prefijo en el canal. */
    myPrefix: string;
    /** La red admite media op (h en PREFIX). */
    halfop: boolean;
    /** La red admite silenciar (+q como lista en CHANMODES). */
    quiet: boolean;
    /** Vetos del canal que le afectan (para «Quitar veto»). */
    bans: string[];
  };
  /** usuario@máquina, si se conoce. */
  userhost?: string;
  /** Máscaras de veto de tipo 0 a 4 (la 2 es *!*@máquina). */
  masks?: string[];
  /** Todos los elegidos están ignorados. */
  ignored: boolean;
  /** Está en tu lista de avisos. */
  notify: boolean;
  /** Estás ausente (menú sobre ti mismo). */
  away: boolean;
  /** Tienes el modo de operador de red (+o). */
  ircop: boolean;
  /** Bot que da op con «Darme op» de los servicios de la red, si lo hay. */
  askOp?: string;
  /** Servicios para un usuario del canal (ChanServ…). */
  services?: { bot: string; items: MenuItem[] | (() => MenuItem[]) };
  /** Tu cuenta (NickServ…), en el menú sobre ti mismo. */
  account?: { bot: string; items: MenuItem[] | (() => MenuItem[]) };
  /** Popups de los scripts para este nick. */
  scripts?: MenuItem[];
}

/** Nombre de cada prefijo para el lector de pantalla. */
export const PREFIX_NAMES: Record<string, string> = {
  '~': 'propietario', '&': 'administrador', '@': 'operador', '%': 'media op', '+': 'con voz',
};

/** Puedes dar y quitar op (eres @ o más). */
export const canOp = (prefix: string): boolean => /[~&@]/.test(prefix);
/** Puedes dar voz y expulsar (eres @ o %). */
export const canModerate = (prefix: string): boolean => canOp(prefix) || prefix.includes('%');

export function prefixName(prefix: string): string {
  return PREFIX_NAMES[prefix[0] ?? ''] ?? '';
}

/** Nombre accesible del menú: «Acciones para ana, operador» o «Acciones para 3 usuarios». */
export function nickMenuLabel(c: Pick<NickMenuContext, 'targets'>): string {
  if (c.targets.length > 1) return `Acciones para ${c.targets.length} usuarios`;
  const t = c.targets[0];
  const role = t ? prefixName(t.prefix) : '';
  return `Acciones para ${t?.nick ?? ''}${role ? `, ${role}` : ''}`;
}

/** Quita separadores al principio, al final y repetidos. */
function tidy(list: MenuItem[]): MenuItem[] {
  const out: MenuItem[] = [];
  for (const it of list) {
    if (it === null && (!out.length || out[out.length - 1] === null)) continue;
    out.push(it);
  }
  while (out.length && out[out.length - 1] === null) out.pop();
  return out;
}

export function nickMenuItems(c: NickMenuContext): MenuItem[] {
  if (c.targets.length > 1) return multiItems(c);
  const t = c.targets[0];
  if (!t) return [];
  return t.nick.toLowerCase() === c.me.toLowerCase() ? selfItems(c, t) : userItems(c, t);
}

function header(t: NickTarget, userhost?: string): MenuItem {
  return { label: literal([t.nick, t.prefix[0], userhost].filter(Boolean).join(' · ')), header: true };
}

/** Menú sobre otro usuario. */
function userItems(c: NickMenuContext, t: NickTarget): MenuItem[] {
  const one = [t.nick];
  const run = (id: string) => (e?: MouseEvent | KeyboardEvent) => c.run(id, one, e);
  const n = literal(t.nick);
  const items: MenuItem[] = [
    header(t, c.userhost),
    { label: '&Conversación privada', key: 'Intro', hint: 'doble clic', run: run('query') },
    { label: 'In&formación', hint: 'whois', run: run('whois') },
    { label: '&Mencionar', run: run('mention') },
    { label: 'Copiar el &nick', run: run('copy') },
    { label: `&Ignorar a ${n}`, checked: c.ignored, run: run('ignore') },
    null,
  ];
  const ch = c.chan;
  if (ch) {
    if (canModerate(ch.myPrefix)) {
      const hostMask = c.masks?.[2] ?? `${t.nick}!*@*`;
      if (canOp(ch.myPrefix)) {
        items.push(t.prefix.includes('@')
          ? { label: 'Quitar &op', run: run('deop') }
          : { label: 'Dar &op', hint: '@', run: run('op') });
      }
      items.push(
        t.prefix.includes('+') ? { label: 'Quitar &voz', run: run('devoice') } : { label: 'Dar &voz', hint: '+', run: run('voice') },
        { label: 'E&xpulsar…', run: run('kick') },
        { label: 'Ve&tar y expulsar…', hint: hostMask, run: run('kickban') },
        {
          label: 'Más contro&l',
          items: tidy([
            ...(canOp(ch.myPrefix) && ch.halfop
              ? [t.prefix.includes('%') ? { label: 'Quitar &media op', run: run('dehalfop') } : { label: 'Dar &media op', hint: '%', run: run('halfop') }]
              : []),
            { label: 'Expulsar &sin motivo', run: run('kickBare') },
            null,
            { label: 'Vetar su máq&uina', hint: hostMask, run: run('banHost') },
            { label: 'Vetar su &nick', hint: `${t.nick}!*@*`, run: run('banNick') },
            { label: '&Vetar…', run: run('banAsk') },
            ...(ch.bans.length ? [{ label: '&Quitar veto', hint: ch.bans.join(' '), run: run('unban') }] : []),
            ...(ch.quiet ? [{ label: 'S&ilenciar', hint: '+q', run: run('quiet') }] : []),
            null,
            { label: 'Vetos &del canal…', run: run('banList') },
          ]),
        },
      );
    } else {
      items.push({ label: 'Moderar', disabled: `Necesitas @ en ${ch.name}` });
      if (c.askOp) items.push({ label: '&Pedir op', hint: c.askOp, run: run('askOp') });
    }
    items.push(null);
  }
  items.push({
    label: '&Usuario',
    items: [
      { label: 'Información &ampliada', run: run('whoisFull') },
      { label: '¿&Quién era?', hint: 'whowas', run: run('whowas') },
      { label: '&Invitar a un canal…', run: run('invite') },
      { label: 'A&visarme cuando entre o salga', hint: 'notify', checked: c.notify, run: run('notify') },
      null,
      {
        label: '&Comprobar su conexión',
        hint: 'CTCP',
        items: [
          { label: 'Medir el &retardo', hint: 'ping', run: run('ctcp:PING') },
          { label: 'Ver su &programa', hint: 'version', run: run('ctcp:VERSION') },
          { label: 'Ver su &hora', hint: 'time', run: run('ctcp:TIME') },
        ],
      },
      {
        label: 'Archivos y chat &directo',
        hint: 'DCC',
        items: [
          { label: '&Enviar un archivo…', run: run('dccSend') },
          { label: 'Enviar en modo &pasivo…', hint: 'si no puedes recibir conexiones', run: run('dccSendPassive') },
          { label: '&Chat directo', run: run('dccChat') },
        ],
      },
    ],
  });
  if (c.ircop) {
    items.push({
      label: 'Operador de &red',
      items: [
        { label: '&Desconectarle de la red…', hint: 'KILL', danger: true, run: run('kill') },
        { label: '&Vetarle en la red…', hint: 'K-line', danger: true, run: run('kline') },
      ],
    });
  }
  // Los servicios, al final (como en la barra de menús): dependen de la red.
  if (c.services) items.push({ label: '&Servicios del canal', hint: c.services.bot, items: c.services.items });
  if (c.scripts?.length) items.push(null, ...c.scripts);
  return tidy(items);
}

/** Menú sobre tu propio nick: nada de expulsarte ni de abrir un privado contigo. */
function selfItems(c: NickMenuContext, t: NickTarget): MenuItem[] {
  const one = [t.nick];
  const run = (id: string) => (e?: MouseEvent | KeyboardEvent) => c.run(id, one, e);
  const items: MenuItem[] = [
    header(t, c.userhost),
    { label: 'In&formación', hint: 'whois', run: run('whois') },
    { label: 'Cambiar de &nick…', run: run('nick') },
    { label: '&Ausente', checked: c.away, run: run('away') },
    { label: '&Copiar el nick', run: run('copy') },
  ];
  const ch = c.chan;
  if (ch) {
    items.push(null);
    if (canOp(ch.myPrefix)) items.push({ label: '&Quitarme op', run: run('deop') });
    else if (c.askOp) items.push({ label: '&Darme op', hint: c.askOp, run: run('askOp') });
    if (ch.myPrefix.includes('%')) items.push({ label: 'Quitarme m&edia op', run: run('dehalfop') });
    if (ch.myPrefix.includes('+')) items.push({ label: 'Quitarme &voz', run: run('devoice') });
  }
  if (c.account) items.push(null, { label: '&Mi cuenta', hint: c.account.bot, items: c.account.items });
  if (c.scripts?.length) items.push(null, ...c.scripts);
  return tidy(items);
}

/** Menú para varios nicks seleccionados: un solo motivo y las MODE agrupadas. */
function multiItems(c: NickMenuContext): MenuItem[] {
  const all = c.targets;
  const nicks = all.map((t) => t.nick);
  const ch = c.chan;
  const mine = ch?.myPrefix ?? '';
  const opReason = ch ? `Necesitas @ en ${ch.name}` : 'Fuera de un canal';
  const pick = (want: (t: NickTarget) => boolean) => all.filter(want).map((t) => t.nick);
  const act = (id: string, list: string[], allowed: boolean, none: string): MenuItem => ({
    run: (e?: MouseEvent | KeyboardEvent) => c.run(id, list, e),
    disabled: !allowed ? opReason : list.length ? undefined : none,
    label: '',
  });
  const opOk = !!ch && canOp(mine);
  const modOk = !!ch && canModerate(mine);
  const items: MenuItem[] = [
    { label: `${all.length} usuarios seleccionados`, header: true },
    { ...act('op', pick((t) => !t.prefix.includes('@')), opOk, 'Ya son todos @'), label: 'Dar &op', hint: '@' },
    { ...act('deop', pick((t) => t.prefix.includes('@')), opOk, 'Ninguno es @'), label: '&Quitar op' },
    { ...act('voice', pick((t) => !t.prefix.includes('+')), modOk, 'Ya tienen voz todos'), label: 'Dar &voz', hint: '+' },
    { ...act('devoice', pick((t) => t.prefix.includes('+')), modOk, 'Ninguno tiene voz'), label: 'Quitar vo&z' },
    null,
    { ...act('kick', nicks, modOk, ''), label: 'E&xpulsar…', hint: 'un motivo para todos' },
    { ...act('kickban', nicks, modOk, ''), label: 'Ve&tar y expulsar…' },
    null,
    { label: `&Ignorar a los ${all.length}`, checked: c.ignored, run: (e) => c.run('ignore', nicks, e) },
    { label: '&Copiar los nicks', run: (e) => c.run('copy', nicks, e) },
  ];
  return tidy(items);
}
