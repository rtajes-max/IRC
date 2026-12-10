/**
 * Menús de las ventanas, sin DOM: el submenú de la ventana (canal, privado, servidor, consola), el clic derecho
 * en la conversación y en la caja de texto, el menú de las pestañas, el del tema de la cabecera y los de las
 * barras (botones, pestañas, estado). app.ts les pasa el estado y una función `run(acción, valor)`; así se
 * prueba con vitest que ninguna letra de acceso se repite en un nivel (contando todas las variantes), que no
 * hay más de 2 niveles de submenú salvo en Servicios y que no hay jerga IRC en las etiquetas.
 *
 * Regla del usuario: en el clic derecho de una ventana, Copiar y Pegar van arriba y el resto en un submenú
 * padre con el nombre de la ventana («Canal #noia ▸»). El menú de la pestaña muestra ese mismo contenido sin
 * envolver (windowItems es la fuente única).
 */
import { type MenuItem, literal } from './menu-model';
import { channelJoinPartItems, type Edge, type JoinPartMode } from './menubar';
import { keyText } from './shortcuts';

export type WinKind = 'channel' | 'query' | 'status' | 'console' | 'custom' | 'dcc';
type Run = (id: string, arg?: string, e?: MouseEvent | KeyboardEvent) => void;
/** Submenú de servicios de la red (sus elementos salen del perfil de la red) y el bot que lo atiende. */
export interface ServicesSub {
  bot: string;
  items: MenuItem[] | (() => MenuItem[] | Promise<MenuItem[]>);
}

export interface WinMenuContext {
  run: Run;
  kind: WinKind;
  /** Canal, nick del privado o nombre de la red (en la ventana del servidor). */
  name: string;
  /** Nombre de la red (para «Cerrar las demás pestañas de X» y «Servicios de X»). */
  network?: string;
  chan?: {
    joinParts: JoinPartMode | null;
    /** Último veto puesto (para «Quitar el último veto»). */
    lastBan?: string;
    /** Eres @ o % (sin ello, «Quitar el último veto» sale en gris). */
    op?: boolean;
    services?: ServicesSub;
  };
  query?: { ignored: boolean; notify: boolean; services?: ServicesSub };
  status?: { state: 'connecting' | 'connected' | 'disconnected'; account?: ServicesSub };
  /** Mensajes sin leer (Marcar como leído). */
  unread?: number;
  /** Otras pestañas de la misma red (Cerrar las demás). */
  others?: number;
}

const r = (run: Run, id: string, arg?: string) => (e?: MouseEvent | KeyboardEvent) => run(id, arg, e);

/** Nombre de la ventana para el submenú padre: «C&anal #noia», «P&rivado con ana», «&Servidor PruebaNet». */
export function windowMenuLabel(c: Pick<WinMenuContext, 'kind' | 'name'>): string {
  const n = literal(c.name);
  switch (c.kind) {
    case 'channel': return `C&anal ${n}`;
    case 'query': return `P&rivado con ${n}`;
    case 'status': return `&Servidor ${n}`;
    default: return `&Ventana ${n}`;
  }
}

/** El mismo nombre como texto (aria-label del menú). */
export function windowMenuText(c: Pick<WinMenuContext, 'kind' | 'name'>): string {
  return windowMenuLabel(c).replace(/&(.)/g, '$1');
}

/**
 * Contenido del submenú de una ventana (§4.4). Con `tab`, el de su pestaña (§4.6): el mismo, más «Marcar
 * como leído» y «Cerrar las demás pestañas» justo antes de cerrarla.
 */
export function windowItems(c: WinMenuContext, tab = false): MenuItem[] {
  const run = c.run;
  const key = (id: string) => keyText(id);
  const net = literal(c.network ?? '');
  const items: MenuItem[] = [];
  // Comunes: buscar, copiar y limpiar. La letra de «Limpiar» y «Copiar toda» son las mismas en todas.
  const common: MenuItem[] = [
    { label: '&Buscar…', key: key('find'), run: r(run, 'find') },
    { label: 'Copi&ar toda la conversación', run: r(run, 'copyAll') },
    { label: 'Lim&piar la ventana', key: key('clear'), run: r(run, 'clear') },
  ];
  /** «Marcar como leído» y «Cerrar las demás» (solo en la pestaña), con la letra que queda libre en cada tipo. */
  const tabExtras = (read: string, others: string): MenuItem[] => (tab ? [
    { label: read, disabled: c.unread ? undefined : 'No hay nada sin leer', run: r(run, 'markRead') },
    ...(c.network ? [{ label: `${others} de ${net}`, disabled: c.others ? undefined : 'No hay otras', run: r(run, 'closeOthers') }] : []),
  ] : []);

  switch (c.kind) {
    case 'channel': {
      const ch = c.chan ?? { joinParts: null };
      items.push(
        { label: '&Modos y tema…', key: key('chanCentral'), hint: 'doble clic', run: r(run, 'chanCentral') },
        { label: 'Cambiar el &tema…', run: r(run, 'topic') },
        { label: '&Vetos, excepciones e invitaciones…', run: r(run, 'banList') },
      );
      if (ch.lastBan) {
        items.push({
          label: '&Quitar el último veto', hint: ch.op === false ? undefined : ch.lastBan, run: r(run, 'unbanLast'),
          disabled: ch.op === false ? `Necesitas @ en ${c.name}` : undefined,
        });
      }
      items.push(
        { label: '&Invitar a alguien…', run: r(run, 'invite') },
        { label: 'Entradas y sali&das', items: channelJoinPartItems(c.name, ch.joinParts, (m) => r(run, 'chanJoinParts', m)) },
      );
      // Los servicios, al final del bloque del canal.
      if (ch.services) items.push({ label: 'Servi&cios del canal', hint: ch.services.bot, items: ch.services.items });
      items.push(
        null, ...common, null,
        ...tabExtras('Marcar como &leído', 'Cerrar las d&emás pestañas'),
        { label: 'Volver a e&ntrar', hint: 'cycle', run: r(run, 'cycle') },
        { label: `&Salir de ${literal(c.name)}`, key: key('closeWin'), run: r(run, 'close') },
      );
      return items;
    }
    case 'query': {
      const q = c.query ?? { ignored: false, notify: false };
      const nick = literal(c.name);
      items.push(
        { label: 'In&formación', hint: 'whois', run: r(run, 'whois') },
        { label: `&Ignorar a ${nick}`, checked: q.ignored, run: r(run, 'ignore') },
        { label: 'A&visarme cuando entre o salga', hint: 'notify', checked: q.notify, run: r(run, 'notify') },
        { label: 'Invi&tar a un canal…', run: r(run, 'inviteTo') },
        { label: '&Enviar un archivo…', hint: 'DCC', run: r(run, 'dccSend') },
        { label: 'C&hat directo', hint: 'DCC', run: r(run, 'dccChat') },
        {
          label: 'Comprobar su &conexión', hint: 'CTCP',
          items: [
            { label: 'Medir el &retardo', hint: 'ping', run: r(run, 'ctcp', 'PING') },
            { label: 'Ver su &programa', hint: 'version', run: r(run, 'ctcp', 'VERSION') },
            { label: 'Ver su &hora', hint: 'time', run: r(run, 'ctcp', 'TIME') },
          ],
        },
      );
      // Servicios de la red (su bot de nicks), al final del bloque.
      if (q.services) items.push({ label: `&Servicios de ${net || 'la red'}`, hint: q.services.bot, items: q.services.items });
      items.push(
        null, ...common, null,
        ...tabExtras('Marcar como &leído', 'Cerrar las de&más pestañas'),
        { label: 'Cerrar c&onversación', key: key('closeWin'), run: r(run, 'close') },
      );
      return items;
    }
    case 'status': {
      const s = c.status ?? { state: 'disconnected' };
      const on = s.state === 'connected';
      const off = on ? undefined : 'Sin conexión';
      items.push(
        { label: '&Entrar en un canal…', key: key('join'), disabled: off, run: r(run, 'join') },
        { label: '&Lista de canales…', key: key('chanList'), disabled: off, run: r(run, 'chanList') },
        { label: 'Mensaje de bien&venida', hint: 'MOTD', disabled: off, run: r(run, 'motd') },
      );
      if (s.account) items.push({ label: '&Mi cuenta', hint: s.account.bot, items: s.account.items });
      items.push(
        null,
        { label: '&Reconectar', run: r(run, 'reconnect') },
        s.state === 'disconnected'
          ? { label: `&Conectar a ${literal(c.name)}`, run: r(run, 'connect') }
          : { label: `&Desconectar de ${literal(c.name)}…`, run: r(run, 'disconnect') },
        null, ...common, null,
        ...tabExtras('Marcar como le&ído', 'Cerrar las demás pe&stañas'),
        s.state === 'disconnected'
          ? { label: 'Cerrar sus ven&tanas', run: r(run, 'close') }
          : { label: 'Desconec&tar y cerrar…', danger: true, run: r(run, 'close') },
      );
      return items;
    }
    case 'console':
      return [
        { label: '&Buscar…', key: key('find'), run: r(run, 'find') },
        { label: 'Lim&piar la ventana', key: key('clear'), run: r(run, 'clear') },
      ];
    default:
      return [
        ...common,
        null,
        ...tabExtras('Marcar como &leído', 'Cerrar las d&emás pestañas'),
        { label: '&Cerrar la ventana', key: key('closeWin'), run: r(run, 'close') },
      ];
  }
}

/** Menú de la pestaña (barra de ventanas o árbol): cabecera con el nombre y el contenido de la ventana sin envolver. */
export function tabMenuItems(c: WinMenuContext): MenuItem[] {
  return [{ label: literal(c.name), header: true }, ...windowItems(c, true)];
}

export interface LogMenuContext {
  run: Run;
  win: WinMenuContext;
  /** Hay texto seleccionado. */
  selection: boolean;
  /** Se pulsó sobre una línea (Copiar esta línea). */
  line: boolean;
  /** Se pulsó sobre un enlace. */
  link: boolean;
  /** Se pulsó sobre un mensaje de otra persona (Mencionar a luis). */
  mention?: string;
}

/** Clic derecho en la conversación (§4.4): Copiar y Pegar arriba; lo de la ventana, en su submenú. */
export function logMenuItems(c: LogMenuContext): MenuItem[] {
  const run = c.run;
  const items: MenuItem[] = [];
  if (c.selection) items.push({ label: '&Copiar', key: keyText('copy'), run: r(run, 'copySel') });
  if (c.line) items.push({ label: 'Copiar esta &línea', run: r(run, 'copyLine') });
  items.push({ label: '&Pegar', key: keyText('paste'), run: r(run, 'paste') });
  if (c.link) items.push(null, { label: 'Abrir &enlace', run: r(run, 'openLink') }, { label: 'Copiar e&nlace', run: r(run, 'copyLink') });
  if (c.mention) items.push({ label: `&Mencionar a ${literal(c.mention)}`, run: r(run, 'mention') });
  if (c.win.kind === 'console') {
    // En la consola no hay submenú: solo buscar y limpiar.
    items.push(
      null,
      { label: '&Buscar…', key: keyText('find'), run: r(c.win.run, 'find') },
      { label: 'Limpiar la &ventana', key: keyText('clear'), run: r(c.win.run, 'clear') },
    );
  } else items.push(null, { label: windowMenuLabel(c.win), items: windowItems(c.win) });
  return items;
}

/** Códigos de formato de mIRC del submenú Formato (los mismos que Ctrl+B, I, U, K, R, O). */
export const FORMAT_ITEMS: { id: string; label: string; code: string; key: string }[] = [
  { id: 'fmtBold', label: '&Negrita', code: '\x02', key: 'Ctrl+B' },
  { id: 'fmtItalic', label: '&Cursiva', code: '\x1d', key: 'Ctrl+I' },
  { id: 'fmtUnderline', label: '&Subrayado', code: '\x1f', key: 'Ctrl+U' },
  { id: 'fmtColor', label: 'C&olor…', code: '\x03', key: 'Ctrl+K' },
  { id: 'fmtReverse', label: '&Invertir', code: '\x16', key: 'Ctrl+R' },
  { id: 'fmtPlain', label: '&Quitar formato', code: '\x0f', key: 'Ctrl+O' },
];

export interface InputMenuContext {
  run: Run;
  selection: boolean;
  editable: boolean;
  /** Caja de una ventana: lleva Formato y el submenú de la ventana. */
  win?: WinMenuContext;
}

/** Clic derecho (o Mayús+F10) en una caja de texto (§4.5): siempre las mismas filas, en gris si no aplican. */
export function inputMenuItems(c: InputMenuContext): MenuItem[] {
  const run = c.run;
  const noSel = c.selection ? undefined : 'Sin selección';
  const ro = c.editable ? undefined : 'Solo lectura';
  const items: MenuItem[] = [
    { label: '&Deshacer', key: keyText('undo'), disabled: ro, run: r(run, 'undo') },
    null,
    { label: 'Cor&tar', key: keyText('cut'), disabled: ro ?? noSel, run: r(run, 'cut') },
    { label: '&Copiar', key: keyText('copy'), disabled: noSel, run: r(run, 'copy') },
    { label: '&Pegar', key: keyText('paste'), disabled: ro, run: r(run, 'paste') },
    { label: 'Seleccionar t&odo', key: keyText('selectAll'), run: r(run, 'selectAll') },
  ];
  if (!c.win) return items;
  items.push(
    null,
    { label: '&Formato', disabled: ro, items: FORMAT_ITEMS.map((f): MenuItem => ({ label: f.label, key: f.key, run: r(run, 'format', f.id) })) },
  );
  if (c.win.kind === 'console') {
    items.push(null, { label: '&Buscar…', key: keyText('find'), run: r(c.win.run, 'find') }, { label: 'Limpiar la &ventana', key: keyText('clear'), run: r(c.win.run, 'clear') });
  } else items.push(null, { label: windowMenuLabel(c.win), items: windowItems(c.win) });
  return items;
}

export interface TopicMenuContext {
  run: Run;
  channel: string;
  topic: string;
  /** Temas anteriores del canal (los 5 últimos, sin el actual). */
  history: string[];
  /** Motivo por el que no puedes cambiar el tema (+t sin @), o undefined. */
  locked?: string;
}

/** Clic derecho en el tema de la cabecera (§4.7). */
export function topicMenuItems(c: TopicMenuContext): MenuItem[] {
  const run = c.run;
  const items: MenuItem[] = [];
  if (c.topic) items.push({ label: '&Copiar el tema', run: r(run, 'copyTopic') });
  items.push(
    { label: 'Cambiar el &tema…', hint: 'doble clic', disabled: c.locked, run: r(run, 'topic') },
    { label: '&Modos y tema…', key: keyText('chanCentral'), run: r(run, 'chanCentral') },
    {
      label: 'Temas &anteriores',
      disabled: c.locked ?? (c.history.length ? undefined : 'No hay temas anteriores'),
      items: c.history.slice(0, 5).map((t, i): MenuItem => ({
        label: `&${i + 1}  ${literal(t.length > 70 ? t.slice(0, 69) + '…' : t)}`,
        run: r(run, 'setTopic', t),
      })),
    },
  );
  return items;
}

// ------------------------------------------------------------------ barras

/** Clic derecho en la barra de botones. */
export function toolbarMenuItems(run: Run, withText: boolean): MenuItem[] {
  const group = 'Botones';
  return [
    { label: 'Solo &iconos', radio: true, checked: !withText, group, run: r(run, 'toolbarText', '') },
    { label: 'Iconos y &texto', radio: true, checked: withText, group, run: r(run, 'toolbarText', '1') },
    null,
    { label: '&Ocultar la barra de botones', run: r(run, 'toggleView', 'toolbar') },
  ];
}

/** Clic derecho en la zona vacía de la barra de pestañas. */
export function switchbarMenuItems(run: Run, pos: Edge): MenuItem[] {
  const group = 'Colocación de las pestañas';
  const places: [Edge, string][] = [['top', '&Arriba'], ['bottom', 'A&bajo'], ['left', '&Izquierda'], ['right', '&Derecha']];
  return [
    { label: '&Colocación', items: places.map(([p, label]): MenuItem => ({ label, radio: true, checked: pos === p, group, run: r(run, 'switchPos', p) })) },
    null,
    { label: '&Ocultar la barra de pestañas', run: r(run, 'toggleView', 'switchbar') },
  ];
}

/** Clic derecho en la barra de estado. */
export function statusbarMenuItems(run: Run, pos: 'top' | 'bottom'): MenuItem[] {
  const group = 'Colocación de la barra de estado';
  return [
    {
      label: '&Colocación',
      items: ([['top', '&Arriba'], ['bottom', 'A&bajo']] as const).map(([p, label]): MenuItem => ({
        label, radio: true, checked: pos === p, group, run: r(run, 'statusPos', p),
      })),
    },
    null,
    { label: '&Ocultar la barra de estado', run: r(run, 'toggleView', 'statusbar') },
  ];
}

/** Menú de la conexión (▾ del botón Conectar/Desconectar y pastilla de la red en la barra de estado). */
export function connectionMenuItems(run: Run, net?: { name: string; state: 'connecting' | 'connected' | 'disconnected' }): MenuItem[] {
  const items: MenuItem[] = [];
  if (net) {
    items.push(
      { label: '&Reconectar', run: r(run, 'reconnect') },
      net.state === 'disconnected'
        ? { label: `&Conectar a ${literal(net.name)}`, run: r(run, 'connect') }
        : { label: `&Desconectar de ${literal(net.name)}…`, run: r(run, 'disconnect') },
      null,
    );
  }
  items.push({ label: 'Ser&vidores…', key: keyText('servers'), run: r(run, 'servers') });
  return items;
}

/** Menú del ▾ de Ausente. */
export function awayMenuItems(run: Run, away: boolean, connected: boolean): MenuItem[] {
  const off = connected ? undefined : 'Sin conexión';
  return [
    { label: '&Ausente', checked: away, key: keyText('away'), disabled: off, run: r(run, 'away') },
    { label: '&Mensaje de ausencia…', disabled: off, run: r(run, 'awayMessage') },
    null,
    { label: 'A&justes de ausencia…', run: r(run, 'awaySettings') },
  ];
}

/** Menú «Ventanas ▾» de la barra de botones. */
export function windowsMenuItems(run: Run, maxed: boolean): MenuItem[] {
  return [
    { label: '&Cascada', run: r(run, 'arrange', 'cascade') },
    { label: '&Mosaico', run: r(run, 'arrange', 'grid') },
    { label: 'En c&olumnas', run: r(run, 'arrange', 'columns') },
    { label: 'En &filas', run: r(run, 'arrange', 'rows') },
    null,
    { label: 'Ma&ximizar las ventanas', checked: maxed, run: r(run, 'maximize') },
    { label: 'Minimi&zar todas', run: r(run, 'minimizeAll') },
  ];
}
