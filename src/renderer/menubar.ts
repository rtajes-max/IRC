/**
 * Árboles de la barra de menús (Servidor, Canal, Ver, Herramientas, Ventana y Ayuda), sin DOM: app.ts les
 * pasa el estado y una función `run(acción, valor)`. Así se prueba con vitest que ninguna letra de acceso se
 * repite en un nivel, contando todas las variantes (conectado o no, en un canal o no, con servicios o sin ellos).
 */
import { type MenuItem, literal } from './menu-model';
import { keyText } from './shortcuts';

export type JoinPartMode = 'all' | 'talkers' | 'none';
export type Edge = 'top' | 'bottom' | 'left' | 'right';

export interface BarWindow {
  sid: string;
  buffer: string;
  /** Nombre fijo (no cambia con los avisos). */
  label: string;
  /** Red a la que pertenece (cabecera del grupo). */
  network: string;
  active: boolean;
  unread: number;
  highlight: boolean;
}

export interface BarContext {
  /** Ejecuta una acción (las mismas que SHORTCUTS) con un valor opcional. */
  run: (id: string, arg?: string, e?: MouseEvent | KeyboardEvent) => void;
  /** Red de la ventana activa (o la primera conectada desde la consola). */
  net?: {
    name: string;
    state: 'connecting' | 'connected' | 'disconnected';
    away: boolean;
    /** Operador de red: `is` si ya lo eres en esta red; `can` si la red tiene guardados tus datos de operador. Sin ello, no aparece. */
    oper?: 'is' | 'can';
    /** Submenú «Mi cuenta» (servicios de nicks) y el bot que lo atiende; sin él, no aparece. */
    account?: { bot: string; items: MenuItem[] | (() => MenuItem[]) };
  };
  /** Canal activo; sin él, el menú Canal sale en gris. */
  chan?: {
    name: string;
    /** Filtro propio del canal (null = el de todos). */
    joinParts: JoinPartMode | null;
    /** Último veto puesto en el canal (para «Quitar el último veto»). */
    lastBan?: string;
    /** Eres @ o % en el canal (sin ello, «Quitar el último veto» sale en gris). */
    op?: boolean;
    services?: { bot: string; items: MenuItem[] | (() => MenuItem[]) };
  };
  /** Tipo de la ventana activa: «Cerrar esta ventana» no existe en la consola. */
  active: { kind: 'channel' | 'query' | 'status' | 'console' | 'custom' | 'dcc'; name: string };
  theme: 'light' | 'dark' | 'classic';
  compact: boolean;
  showTimestamps: boolean;
  joinParts: JoinPartMode;
  view: { toolbar: boolean; switchbar: boolean; statusbar: boolean; tree: boolean; nicks: boolean; switchPos: Edge; statusPos: 'top' | 'bottom' };
  maxed: boolean;
  windows: BarWindow[];
  /** Red para «Servicios de X…» en Herramientas. */
  servicesNet?: string;
  dccCount: number;
  /** Cuántos de la lista de avisos están en línea (en alguna red). */
  notifyOnline?: number;
}

const JP: [JoinPartMode, string][] = [['all', '&Todas'], ['talkers', '&Solo de quien ha hablado'], ['none', '&Ninguna']];

/** Radios «Entradas y salidas» de un canal (los mismos en Canal, en el menú de la ventana y en el de su pestaña). */
export function channelJoinPartItems(channel: string, current: JoinPartMode | null, run: (mode: string) => (e?: MouseEvent | KeyboardEvent) => void): MenuItem[] {
  const group = `Entradas y salidas en ${literal(channel)}`;
  return [
    { label: '&Como en el resto', radio: true, checked: current === null, group, run: run('') },
    ...JP.map(([m, label]): MenuItem => ({ label, radio: true, checked: current === m, group, run: run(m) })),
  ];
}

export const BAR_MENUS = ['servidor', 'canal', 'ver', 'herramientas', 'ventana', 'ayuda'] as const;
export type BarMenu = (typeof BAR_MENUS)[number];

export function barMenu(name: BarMenu, c: BarContext): MenuItem[] {
  const run = (id: string, arg?: string) => (e?: MouseEvent | KeyboardEvent) => c.run(id, arg, e);
  const key = (id: string) => keyText(id);
  switch (name) {
    case 'servidor': {
      const net = c.net;
      const items: MenuItem[] = [{ label: 'Ser&vidores…', key: key('servers'), run: run('servers') }];
      if (net) {
        const n = literal(net.name);
        items.push(net.state === 'disconnected'
          ? { label: `&Conectar a ${n}`, run: run('connect') }
          : { label: `&Desconectar de ${n}…`, run: run('disconnect') });
        items.push({ label: '&Reconectar', run: run('reconnect') });
      }
      items.push(
        { label: 'Conectar a &otro servidor…', run: run('connectOther') },
        null,
        { label: 'Cambiar de &nick…', run: run('nick') },
        { label: '&Ausente', checked: !!net?.away, key: key('away'), run: run('away'), disabled: net?.state === 'connected' ? undefined : 'Sin conexión' },
      );
      if (net?.oper) items.push(net.oper === 'is'
        ? { label: 'De&jar el estado de operador', run: run('deoper') }
        : { label: '&Pedir el estado de operador', run: run('oper'), disabled: net.state === 'connected' ? undefined : 'Sin conexión' });
      if (net?.account) items.push({ label: '&Mi cuenta', hint: net.account.bot, items: net.account.items });
      items.push(null, { label: 'Sa&lir de Onda', key: key('quit'), run: run('quit') });
      return items;
    }
    case 'canal': {
      const ch = c.chan;
      const off = ch ? undefined : 'Abre un canal';
      const items: MenuItem[] = [
        { label: '&Entrar en un canal…', key: key('join'), run: run('join') },
        { label: '&Lista de canales…', key: key('chanList'), run: run('chanList') },
        { label: 'Conversación &privada…', key: key('query'), run: run('query') },
        null,
      ];
      if (ch) items.push({ label: literal(ch.name), header: true });
      items.push(
        { label: '&Modos y tema…', key: key('chanCentral'), hint: ch ? 'doble clic' : undefined, disabled: off, run: run('chanCentral') },
        { label: 'Cambiar el &tema…', disabled: off, run: run('topic') },
        { label: '&Vetos, excepciones e invitaciones…', disabled: off, run: run('banList') },
      );
      if (ch?.lastBan) {
        items.push({
          label: '&Quitar el último veto', hint: ch.op === false ? undefined : ch.lastBan, run: run('unbanLast'),
          disabled: ch.op === false ? `Necesitas @ en ${ch.name}` : undefined,
        });
      }
      items.push({ label: '&Invitar a alguien…', disabled: off, run: run('invite') });
      if (ch) {
        items.push({ label: 'Entradas y sali&das', items: channelJoinPartItems(ch.name, ch.joinParts, (m) => run('chanJoinParts', m)) });
      } else items.push({ label: 'Entradas y sali&das', disabled: off, items: [] });
      // Los servicios, al final del bloque del canal.
      if (ch?.services) items.push({ label: 'Servi&cios del canal', hint: ch.services.bot, items: ch.services.items });
      items.push(
        null,
        { label: 'Volver a e&ntrar', hint: 'cycle', disabled: off, run: run('cycle') },
        { label: ch ? `&Salir de ${literal(ch.name)}` : '&Salir del canal', key: key('closeWin'), disabled: off, run: run('closeWin') },
      );
      return items;
    }
    case 'ver': {
      const toggle = (k: keyof BarContext['view'] & string, label: string): MenuItem => ({
        label, checked: !!c.view[k], run: run('toggleView', k),
      });
      return [
        { label: 'Aspecto', header: true, group: 'Aspecto' },
        { label: '&Claro', radio: true, checked: c.theme === 'light', group: 'Aspecto', run: run('theme', 'light') },
        { label: '&Oscuro', radio: true, checked: c.theme === 'dark', group: 'Aspecto', run: run('theme', 'dark') },
        { label: 'Cl&ásico (mIRC)', radio: true, checked: c.theme === 'classic', group: 'Aspecto', run: run('theme', 'classic') },
        null, // las casillas no son un cuarto tema: van aparte de los radios
        { label: 'Texto co&mpacto (estilo IRC)', checked: c.compact, run: run('compact') },
        { label: 'Mostrar la &hora', checked: c.showTimestamps, run: run('timestamps') },
        null,
        {
          label: 'Entradas y &salidas en todos los canales',
          items: JP.map(([m, label]): MenuItem => ({
            label, radio: true, checked: c.joinParts === m, group: 'Entradas y salidas en todos los canales', run: run('joinParts', m),
          })),
        },
        {
          label: '&Tamaño del texto',
          items: [
            { label: '&Aumentar', key: key('zoomIn'), run: run('zoomIn') },
            { label: '&Reducir', key: key('zoomOut'), run: run('zoomOut') },
            { label: '&Normal', key: key('zoomReset'), run: run('zoomReset') },
          ],
        },
        null,
        toggle('toolbar', 'Barra de &botones'),
        toggle('switchbar', 'Barra de &pestañas'),
        toggle('statusbar', 'Barra de &estado'),
        toggle('tree', 'Á&rbol de redes'),
        toggle('nicks', '&Lista de usuarios'),
        {
          label: 'Colocació&n de las barras',
          items: [
            { label: 'Pestañas', header: true, group: 'Pestañas' },
            ...([['top', 'Pestañas &arriba'], ['bottom', 'Pestañas a&bajo'], ['left', 'Pestañas a la &izquierda'], ['right', 'Pestañas a la &derecha']] as const)
              .map(([pos, label]): MenuItem => ({ label, radio: true, checked: c.view.switchPos === pos, group: 'Pestañas', run: run('switchPos', pos) })),
            null,
            { label: 'Barra de estado', header: true, group: 'Barra de estado' },
            ...([['top', 'Barra de estado a&rriba'], ['bottom', 'Barra de estado aba&jo']] as const)
              .map(([pos, label]): MenuItem => ({ label, radio: true, checked: c.view.statusPos === pos, group: 'Barra de estado', run: run('statusPos', pos) })),
          ],
        },
      ];
    }
    case 'herramientas':
      return [
        { label: '&Buscar en esta ventana…', key: key('find'), run: run('find') },
        { label: 'Buscar en el &historial…', key: key('logs'), hint: 'registros', run: run('logs') },
        null,
        { label: '&Transferencias de archivos…', hint: c.dccCount ? `${c.dccCount} · DCC` : 'DCC', run: run('dcc') },
        { label: '&Lista de avisos…', hint: c.notifyOnline ? `${c.notifyOnline} en línea` : 'notify', run: run('notifyList') },
        { label: '&Ignorados…', run: run('ignore') },
        { label: 'Teclas de &función…', run: run('fkeys') },
        { label: '&Scripts…', key: key('scripts'), run: run('scripts') },
        ...(c.servicesNet ? [{ label: `Ser&vicios de ${literal(c.servicesNet)}…`, run: run('servicesEditor') }] : []),
        null,
        { label: 'A&justes…', key: [key('settings'), 'Ctrl+,'].join(' / '), run: run('settings') },
      ];
    case 'ventana': {
      const groups = new Map<string, BarWindow[]>();
      for (const w of c.windows) groups.set(w.network, [...(groups.get(w.network) ?? []), w]);
      const open: MenuItem[] = [];
      let n = 0;
      for (const [network, list] of groups) {
        open.push({ label: literal(network), header: true, group: `ventanas-${network}` });
        for (const w of list) {
          n++;
          open.push({
            label: literal(w.label), radio: true, checked: w.active, group: `ventanas-${network}`,
            hint: w.unread ? `${w.unread} sin leer${w.highlight ? ' · mención' : ''}` : undefined,
            key: n <= 9 ? `Ctrl+${n}` : undefined,
            run: run('goWin', String(n - 1)),
          });
        }
      }
      return [
        { label: '&Siguiente ventana', key: key('nextWin'), run: run('nextWin') },
        { label: 'Ventana &anterior', key: key('prevWin'), run: run('prevWin') },
        { label: 'Siguiente con ac&tividad', key: key('nextActive'), run: run('nextActive') },
        { label: '&Ir a…', key: key('goto'), run: run('goto') },
        { label: '&Ventanas abiertas', items: open },
        null,
        {
          label: '&Organizar',
          items: [
            { label: '&Cascada', run: run('arrange', 'cascade') },
            { label: '&Mosaico', run: run('arrange', 'grid') },
            { label: 'En c&olumnas', run: run('arrange', 'columns') },
            { label: 'En &filas', run: run('arrange', 'rows') },
            null,
            { label: 'Minimi&zar todas', run: run('minimizeAll') },
          ],
        },
        { label: 'Ma&ximizar las ventanas', checked: c.maxed, run: run('maximize') },
        null,
        { label: '&Cerrar esta ventana', key: key('closeWin'), disabled: c.active.kind === 'console' ? 'La consola no se cierra' : undefined, run: run('closeWin') },
      ];
    }
    case 'ayuda':
      return [
        { label: '&Atajos de teclado…', key: key('help'), run: run('help') },
        { label: '&Primeros pasos…', run: run('firstSteps') },
        { label: '&Comandos…', hint: '/help', run: run('commands') },
        null,
        { label: 'Acerca &de Onda IRC…', run: run('about') },
      ];
  }
}
