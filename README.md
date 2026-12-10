# Onda IRC

Cliente IRC de escritorio (Windows, macOS y Linux) con las funciones clásicas de mIRC
y soporte para el IRC moderno. Hecho con Electron y TypeScript. «Onda IRC» es un nombre provisional.

## Qué incluye

- **Varias redes a la vez**, con canales, conversaciones privadas, lista de nicks, temas y avisos de mensajes sin leer y menciones.
- **Scripts compatibles con mIRC** (`.mrc`): alias, eventos `on`, `raw`, `ctcp`, variables, `if/elseif/else`, `while`,
  temporizadores, tablas hash, tokens y los identificadores más habituales. Editor integrado en «Scripts».
- **IRCv3**: TLS, autenticación SASL, hora del servidor, historial (`chathistory`), aviso de «está escribiendo» y reacciones.
- **DCC**: envío y recepción de archivos (también en modo pasivo, con `/dcc send -p`, para quien no puede recibir conexiones), reanudación de descargas interrumpidas y chat directo. Las ofertas entrantes nunca se aceptan solas.
- **Contraseñas** de las redes guardadas cifradas con el almacén de claves del sistema, cuando está disponible.
- **Uso diario**: reconexión automática volviendo a los canales abiertos, detección de conexiones caídas, lista de ignorados (`/ignore`),
  avisos de amigos (`/notify`), comandos automáticos al conectar, lista de canales de la red («Canales» o `/list`) y búsqueda en la conversación (Ctrl+F).
- **Registros** de conversación en texto plano, con buscador.
- **Aspecto con relieve**: botones redondeados que se hunden al pulsarlos, campos de texto hundidos, sombras por capas en ventanas y diálogos, en los tres temas.
- **Ventanas flotantes** como en mIRC, con aspecto moderno: cada canal, privado y estado es una ventana que se mueve, se redimensiona, se minimiza y se maximiza; se colocan en cascada o en mosaico. Barra de menús, barra de botones y barra de ventanas con avisos de no leídos.
- **Menú de clic derecho**: copiar la selección, la línea o toda la conversación; copiar y abrir enlaces; copiar nicks y temas; cortar, copiar y pegar en las cajas de texto.
- **Servidores** (como en mIRC): 206 redes IRC públicas activas con sus servidores (las de adultos y de descargas, marcadas con una etiqueta), más tus redes guardadas. Buscador, doble clic para conectar, añadir, editar, borrar y ordenar. `/server <red>` conecta por el nombre de la red (por ejemplo `/server liberachat`).
- **Entradas y salidas** de los canales: mostrar todas, solo las de quien ha hablado en los últimos 10 minutos, u ocultarlas, para todos los canales (menú *Ver* u Opciones) o para uno en concreto (clic derecho en el canal). La dirección `usuario@máquina` se ve al pasar el ratón, y los registros lo guardan todo.
- **Modos y tema del canal** (como la «Channel Central» de mIRC): doble clic en la conversación del canal, clic derecho → *Canal ▸ Modos y tema…* o `/channel`. Tema con los anteriores, listas de vetos, excepciones e invitaciones (añadir, cambiar, quitar) y casillas para los modos (+t, +n, +i, +m, +s, clave, límite…).
- **Menús ordenados**: en las ventanas, copiar y pegar a mano y el resto dentro de *Canal ▸*, *Privado ▸* o *Servidor ▸*. En los usuarios, doble clic abre un privado y el clic derecho agrupa control (op, voz), expulsar y vetar, los bots de servicios de la red, acciones de red (whowas, invitar, KILL y K-line para IRCop), CTCP y DCC. Cada pestaña tiene su × para cerrarla.
- **Servicios de cada red**: cada red tiene sus propios bots y Onda los reconoce al conectar: Anope (NickServ, ChanServ, MemoServ, OperServ, HostServ) por defecto, Atheme (Libera), Ergo (por la versión del servidor, como RogerNet), IRC-Hispano/ChatHispano (NiCK, CHaN, CReG, MeMO, OPeR), ChatZona, Undernet (X) y QuakeNet (Q). Los menús de usuario, canal y servidor usan los bots de esa red, y `/ns`, `/cs` e `/id` se mandan al bot que toca. En *Servicios ▸ Personalizar…* (o *Herramientas → Servicios de la red…*) se cambian los nombres de los bots y los menús, con la sintaxis de los popups de mIRC y `$chanbot`, `$nickbot`, `$regbot`, `$chan`, `$nick`, `$?="pregunta"`.
- **Barras colocables**: la barra de ventanas va arriba, abajo, a la izquierda o a la derecha, y la de estado arriba o abajo (menú Ver, o clic derecho sobre la barra).
- **Barra de iconos y barra de estado**: accesos rápidos compactos arriba; abajo, reloj, red, nick, lag, estado de ausencia y el último aviso pendiente. El título de la ventana muestra también el lag.
- **Panel de control** con todo lo configurable: ajustes, redes, sistema de ausencia, teclas de función, ignorados, scripts, canales, transferencias y registros.
- **Sistema de ausencia**: `/away` (o el icono de la luna) te marca ausente, avisa a quien te escriba y al volver te enseña lo que te dijeron. Puede añadir un sufijo al nick.
- **Teclas de función** F1–F12 con el comando que elijas, y **protección contra inundaciones** de privados y CTCP.
- **Texto compacto** opcional con el formato `[hora] <nick> mensaje` (Ver → «Texto compacto»).
- **Abreviaturas de comandos**: `/j`, `/p`, `/q`, `/m`, `/w`, `/k`, `/t`, `/n`, `/c`, `/ns`, `/cs`, `/id`…
- **Temas** oscuro, claro y clásico; colores y formato de mIRC; completado de nicks con Tab; historial de entrada.

## Descargas

Las versiones publicadas están en <https://github.com/rtajes-max/IRC/releases>. Cada una incluye:

| Sistema | Archivo |
|---|---|
| Windows (instalador) | `Onda-IRC-Setup-<versión>.exe` |
| Windows (portátil, sin instalar) | `Onda-IRC-<versión>-win.zip` |
| macOS | `Onda-IRC-<versión>-mac.dmg` |
| Linux | `Onda-IRC-<versión>-linux.AppImage` |

No están firmadas, así que Windows y macOS mostrarán un aviso al abrirlas (ver «Code signing policy»).
Para publicar una versión nueva: Actions → «Instaladores» → «Run workflow» con la casilla «Publicar» marcada.

## Uso

```bash
npm install
npm start        # compila y abre la aplicación
npm test         # pruebas (las de integración usan ngircd si está instalado)
npm run dist     # genera el instalador del sistema en el que se ejecuta (carpeta release/)
npm run smoke    # prueba de humo contra irc.rogertp.es (conecta, entra en #onda-prueba, envía y sale)
```

`npm run smoke -- servidor [puerto] [--plain] [--nick N] [--channel #c]` prueba otro servidor; con `--account cuenta` y la
variable de entorno `ONDA_SMOKE_PASSWORD` comprueba también la autenticación SASL.

Los instaladores de Windows (`.exe`), macOS (`.dmg`) y Linux (`.AppImage`) los genera el flujo «Instaladores» de GitHub Actions:
al publicar una etiqueta `v*` se adjuntan a la versión, y también se puede lanzar a mano. No están firmados, así que
Windows y macOS mostrarán un aviso la primera vez que se abran. Para Windows se genera además un `.zip` portátil: se
descomprime y se ejecuta `Onda IRC.exe`, sin instalar nada.

Dentro de la aplicación: «Conectar», o `/server RogerNet` (la red propia, `irc.rogertp.es:6697` con TLS, ya viene guardada y entra en `#general`). `/help` lista los comandos.
Como en mIRC, `/comando` no evalúa identificadores y `//comando` sí (`//echo -a $me`).

## RogerNet (irc.rogertp.es)

- Servidor Ergo; único puerto público: 6697 con TLS.
- Cuentas: `/register contraseña` registra tu nick y guarda la cuenta en la red para identificarte sola al entrar (SASL).
  Un nick registrado exige autenticarse.
- Los mensajes que llegan por los puentes de mensajería usan nicks `Nombre/etiqueta` (`/tg` Telegram, `/wa` WhatsApp, `/sg` Signal, `/rcs` RCS, `/im` iMessage). El cliente los muestra como «Nombre» con la etiqueta de su red, los añade a la lista de nicks del canal en un apartado «Por puentes» y permite mencionarlos y completarlos con Tab.
- El servidor oculta tu IP, pero un DCC es una conexión directa y la revela a la otra persona.

## Ejemplo de script

```mirc
on *:TEXT:!dado*:#:{
  var %caras = $iif($2 isnum,$2,6)
  msg $chan $nick saca un $rand(1,%caras) de %caras
}
alias saluda { me saluda a $1 }
```

## Compatibilidad con el scripting de mIRC

Admitido:

- `alias`, `on TEXT/ACTION/NOTICE/JOIN/PART/QUIT/NICK/KICK/TOPIC/MODE/CONNECT/DISCONNECT/INPUT/LOAD`, `raw`, `ctcp`, con prefijos `^`, `!` y `me`.
- Popups `menu` (nicklist, channel, query, status) con submenús y separadores.
- `var/set/unset/inc/dec`, variables dinámicas con corchetes (`%puntos. [ $+ [ $nick ] ]`), `if/elseif/else`, `while`, `goto`.
- `timer`, tablas hash (`hadd`, `$hget`…), tokens (`$gettok`…), `$regex`, `$calc`, `write/$read`.
- Sockets: `sockopen [-e]`, `sockwrite`, `sockread`, `sockclose` y los eventos `SOCKOPEN/SOCKREAD/SOCKCLOSE`.
- Ventanas personalizadas: `/window @nombre`, `/aline`, `/echo @nombre` y `on INPUT` sobre ellas.
- Diálogos: tablas `dialog` con `text`, `edit`, `button`, `check`, `radio`, `list`, `combo`, `box` y `tab` (pestañas); `/dialog -m/-x/-t`, `/did`,
  `$did`, `$dialog` y `on DIALOG` (`init`, `sclick`, `dclick`, `edit`, `close`).

- Niveles de usuario: `/auser`, `/ruser`, `/rlevel`, `$level`, `$ulevel` y eventos con nivel (`on 10:TEXT`, `on =5:…`, `on amigo:…`).

No admitido: controles de diálogo `icon`, `menu` y `scroll`, ventanas con imágenes (`/window -p`, `/drawrect`…),
sockets de escucha y UDP, y COM/DLL (propios de Windows). Al cargar un script se avisa de lo que se ha ignorado.

Diferencias deliberadas, por seguridad: el texto recibido de la red nunca se reevalúa (tampoco dentro de `[ ]`), los
temporizadores no reevalúan su comando al dispararse y `/write`, `$read` y similares solo acceden a la carpeta de datos de scripts.

## Pendiente

- Firma de los instaladores: la de Windows está preparada con SignPath Foundation, pendiente de la solicitud ([docs/FIRMA.md](docs/FIRMA.md)); la de macOS requiere una cuenta de desarrollador de Apple.

## Code signing policy

Política de firma de código. La firma de los instaladores de Windows se va a solicitar a SignPath Foundation; los pasos
están en [docs/FIRMA.md](docs/FIRMA.md). Hasta que la acepten, los instaladores no están firmados.

Free code signing provided by [SignPath.io](https://about.signpath.io/), certificate by [SignPath Foundation](https://signpath.org/).

- Committers and reviewers: [rtajes-max](https://github.com/rtajes-max)
- Approvers: [rtajes-max](https://github.com/rtajes-max)

Privacy policy: this program will not transfer any information to other networked systems unless specifically requested
by the user or the person installing or operating it. It connects only to the IRC servers the user configures and,
when the user starts or accepts a DCC transfer or chat, directly to the other participant.

## Estructura

- `src/core/irc` — protocolo, cliente y formato.
- `src/core/msl` — intérprete de scripts mIRC.
- `src/core/app.ts` — sesiones, comandos, DCC y registros (sin dependencias de Electron).
- `src/main` — ventana de Electron y puente seguro con la interfaz.
- `src/renderer` — interfaz:
  - `app.ts`: ventanas flotantes, barras, entrada de texto y eventos.
  - `state.ts`: estado compartido (sesiones, búferes, ajustes, ventana activa).
  - `dialogs.ts`: conexión, ajustes, scripts, transferencias, panel de control, canales y registros.
  - `script-dialogs.ts`: diálogos definidos por scripts.
  - `menu.ts`, `format.ts`, `dom.ts`: menú contextual, formato de texto IRC y utilidades.
  - `style.css`: temas y aspecto con relieve (variables al principio del archivo).
