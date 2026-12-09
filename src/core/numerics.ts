/**
 * Presentación de las respuestas numéricas del servidor: a qué ventana van y con qué texto.
 *
 * - Las respuestas a una consulta del usuario (WHOIS, WHOWAS, ausencia) van a la ventana activa,
 *   que es donde se escribió el comando.
 * - Los datos de un canal (quién puso el tema, cuándo se creó, sus modos) van a ese canal.
 * - El resto, a la ventana de estado.
 */
import type { IrcMessage } from './irc/message';

export interface NumericView {
  where: 'active' | 'channel' | 'status';
  channel?: string;
  text: string;
}

/** Respuestas de WHOIS y WHOWAS. */
const WHOIS = new Set([
  '301', '307', '310', '311', '312', '313', '314', '317', '318', '319', '320', '330', '335', '338', '369',
  '378', '379', '671', '276',
]);

function when(epoch: string): string {
  const n = Number(epoch);
  if (!Number.isFinite(n) || n <= 0) return epoch;
  const d = new Date(n * 1000);
  const p = (v: number) => String(v).padStart(2, '0');
  return `${p(d.getDate())}/${p(d.getMonth() + 1)}/${d.getFullYear()} ${p(d.getHours())}:${p(d.getMinutes())}`;
}

/** Duración legible: «3 d 2 h», «5 h 12 min», «40 s». */
export function duration(secondsIn: number): string {
  let s = Math.max(0, Math.floor(secondsIn));
  const d = Math.floor(s / 86400);
  s %= 86400;
  const h = Math.floor(s / 3600);
  s %= 3600;
  const m = Math.floor(s / 60);
  s %= 60;
  if (d) return `${d} d${h ? ` ${h} h` : ''}`;
  if (h) return `${h} h${m ? ` ${m} min` : ''}`;
  if (m) return `${m} min${s ? ` ${s} s` : ''}`;
  return `${s} s`;
}

export function describeNumeric(msg: IrcMessage): NumericView | null {
  const p = msg.params;
  const nick = p[1] ?? '';
  const last = p[p.length - 1] ?? '';
  if (WHOIS.has(msg.command)) {
    let text: string;
    switch (msg.command) {
      case '311':
        text = `${nick} es ${p[2] ?? ''}@${p[3] ?? ''}${p[5] ? ` (${p[5]})` : ''}`;
        break;
      case '314':
        text = `${nick} era ${p[2] ?? ''}@${p[3] ?? ''}${p[5] ? ` (${p[5]})` : ''}`;
        break;
      case '312':
        text = `${nick} está en el servidor ${p[2] ?? ''}${p[3] ? ` (${p[3]})` : ''}`;
        break;
      case '313':
        text = `${nick} es operador de la red`;
        break;
      case '317': {
        const idle = Number(p[2]);
        const signon = p.length > 4 ? p[3] : '';
        text = `${nick} lleva ${duration(idle)} inactivo${signon ? `; conectado desde el ${when(signon)}` : ''}`;
        break;
      }
      case '318':
        text = `Fin del WHOIS de ${nick}`;
        break;
      case '369':
        text = `Fin del WHOWAS de ${nick}`;
        break;
      case '319':
        text = `${nick} está en: ${last.trim()}`;
        break;
      case '330':
        text = `${nick} ha iniciado sesión como ${p[2] ?? ''}`;
        break;
      case '301':
        text = `${nick} está ausente: ${last}`;
        break;
      case '338':
        text = `${nick} se conecta desde ${p.slice(2, -1).join(' ') || last}`;
        break;
      default:
        // 307, 310, 320, 335, 378, 379, 671, 276: el propio servidor da el texto
        text = `${nick} ${p.length > 3 ? p.slice(2).join(' ') : last}`.trim();
    }
    return { where: 'active', text };
  }
  switch (msg.command) {
    case '333':
      return { where: 'channel', channel: nick, text: `Tema puesto por ${(p[2] ?? '').split('!')[0]} el ${when(p[3] ?? '')}` };
    case '329':
      return { where: 'channel', channel: nick, text: `Canal creado el ${when(p[2] ?? '')}` };
    case '324':
      return { where: 'channel', channel: nick, text: `Modos del canal: ${p.slice(2).join(' ')}` };
  }
  return null;
}
