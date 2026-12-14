/**
 * Ayuda de los comandos, en un solo sitio: `/help` la escribe en la ventana donde se teclea y Ayuda > Comandos…
 * la enseña en un diálogo (sin volcar nada en el canal activo). Sin dependencias, para probarla con vitest.
 */

export interface CommandHelp {
  /** Sintaxis tal como se escribe («/join #canal»). */
  syntax: string;
  /** Qué hace, en español llano. */
  text: string;
  /** Abreviaturas (sin la barra). */
  short?: string[];
}

export interface CommandGroup {
  title: string;
  commands: CommandHelp[];
}

export const COMMAND_HELP: CommandGroup[] = [
  {
    title: 'Conexión',
    commands: [
      { syntax: '/server red | host[:puerto]', text: 'Conecta a una red guardada o del catálogo (/server liberachat), o a un servidor. Con -e, cifrado TLS.', short: ['s'] },
      { syntax: '/nick nuevo', text: 'Cambia tu nick.' },
      { syntax: '/away [mensaje]', text: 'Te marca ausente; sin mensaje, vuelves.', short: ['a'] },
      { syntax: '/quit [mensaje]', text: 'Se desconecta de la red.' },
      { syntax: '/register contraseña', text: 'Registra tu nick en la red (en Ergo guarda la cuenta para identificarte sola).' },
      { syntax: '/id contraseña', text: 'Te identifica con el bot de nicks de la red.' },
    ],
  },
  {
    title: 'Canales',
    commands: [
      { syntax: '/join #canal [clave]', text: 'Entra en un canal (varios, separados por comas).', short: ['j'] },
      { syntax: '/part [#canal] [motivo]', text: 'Sale del canal.', short: ['p'] },
      { syntax: '/cycle', text: 'Sale y vuelve a entrar en el canal.' },
      { syntax: '/list [filtro]', text: 'Lista de canales de la red.', short: ['l'] },
      { syntax: '/topic [#canal] [tema]', text: 'Muestra o cambia el tema.', short: ['t'] },
      { syntax: '/channel', text: 'Modos y tema del canal: modos, tema, vetos, excepciones e invitaciones.' },
      { syntax: '/names [#canal]', text: 'Quién hay en el canal.', short: ['n'] },
      { syntax: '/invite nick [#canal]', text: 'Invita a alguien al canal.' },
    ],
  },
  {
    title: 'Conversaciones',
    commands: [
      { syntax: '/msg nick texto', text: 'Manda un mensaje privado sin abrir ventana.', short: ['m'] },
      { syntax: '/query nick [texto]', text: 'Abre una conversación privada.', short: ['q'] },
      { syntax: '/me acción', text: 'Describe una acción («* ana saluda»).' },
      { syntax: '/notice nick texto', text: 'Manda un aviso.' },
      { syntax: '/whois nick', text: 'Información sobre alguien.', short: ['w'] },
      { syntax: '/ignore nick', text: 'Deja de mostrar lo que escribe alguien (/unignore nick para dejar de ignorarle).', short: ['i'] },
      { syntax: '/notify [-r] nick [nota]', text: 'Te avisa cuando alguien entra o sale de la red (-r lo quita). Gestiona la lista en Herramientas › Lista de avisos.' },
      { syntax: '/ctcp nick ping|version|time', text: 'Comprueba la conexión, el programa o la hora de alguien.' },
      { syntax: '/dcc send [-p] nick archivo · /dcc chat nick', text: 'Envía un archivo (-p: pasivo) o abre un chat directo. Revela tu IP a la otra persona.' },
    ],
  },
  {
    title: 'Moderar (con @)',
    commands: [
      { syntax: '/op nick[,nick…] · /deop', text: 'Da o quita op (varios a la vez, agrupados por línea).' },
      { syntax: '/voice nick[,nick…] · /devoice', text: 'Da o quita voz.', short: ['v', 'dv'] },
      { syntax: '/kick [#canal] nick[,nick…] [motivo]', text: 'Expulsa (sin motivo usa el de Ajustes).', short: ['k'] },
      { syntax: '/ban nick [0-4] · /unban máscara', text: 'Veta o quita un veto; el número elige el tipo de máscara.', short: ['b'] },
      { syntax: '/kb nick[,nick…] [motivo]', text: 'Veta su máquina y le expulsa.' },
      { syntax: '/ub [#canal] [máscara|nick]', text: 'Quita tu último veto, esa máscara o los vetos de ese nick.' },
      { syntax: '/mode #canal modos', text: 'Cambia los modos del canal.' },
      { syntax: '/oper [nombre [contraseña]]', text: 'Pide el estado de operador de red; a secas usa los datos guardados en la red (y su certificado).' },
      { syntax: '/netban nick [1d] [motivo]', text: 'Veto en toda la red (solo operadores de red).' },
    ],
  },
  {
    title: 'Servicios y scripts',
    commands: [
      { syntax: '/ns texto · /cs texto', text: 'Habla con el bot de nicks o el de canales de la red.' },
      { syntax: '/load archivo.mrc · /unload archivo.mrc', text: 'Carga o descarga un script de mIRC.' },
      { syntax: '//comando', text: 'Con dos barras se evalúan los identificadores (//echo -a $me).' },
      { syntax: '/clear', text: 'Limpia la ventana.', short: ['c'] },
      { syntax: '/help', text: 'Esta lista, en la ventana donde la escribes.' },
    ],
  },
];

/** Líneas cortas para `/help` escrito en una ventana: una por grupo, más las abreviaturas. */
export function helpLines(groups: CommandGroup[] = COMMAND_HELP): string[] {
  const lines = groups.map((g) => `${g.title}: ${g.commands.map((c) => c.syntax).join(' · ')}`);
  const shorts = groups.flatMap((g) => g.commands.flatMap((c) => (c.short ?? []).map((s) => `/${s} ${c.syntax.split(/[\s[|]/)[0].slice(1)}`)));
  lines.push(`Abreviaturas: ${shorts.join(' · ')}`);
  lines.push('Más ayuda: Ayuda > Comandos… y Ayuda > Atajos de teclado (F1).');
  return lines;
}
