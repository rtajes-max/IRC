# Onda IRC

[![CI](https://github.com/rtajes-max/IRC/actions/workflows/ci.yml/badge.svg)](https://github.com/rtajes-max/IRC/actions/workflows/ci.yml)
[![Android](https://github.com/rtajes-max/IRC/actions/workflows/android.yml/badge.svg)](https://github.com/rtajes-max/IRC/actions/workflows/android.yml)
[![Versión](https://img.shields.io/github/v/release/rtajes-max/IRC?label=versi%C3%B3n)](https://github.com/rtajes-max/IRC/releases/latest)
[![Licencia MIT](https://img.shields.io/badge/licencia-MIT-blue)](LICENSE)

Cliente IRC moderno en castellano, con las funciones clásicas de mIRC (incluidos sus scripts `.mrc`) y el IRC de hoy:
TLS, SASL, historial, certificados de cliente y operadores de red. Viene preparado para **RogerNet** (`irc.rogertp.es`)
y trae un catálogo de 206 redes públicas. «Onda IRC» es un nombre provisional.

| Plataforma | Qué es | Dónde está | Descarga |
|---|---|---|---|
| **Windows, macOS y Linux** | App de escritorio (Electron + TypeScript) | [`src/`](src) | [Última versión](https://github.com/rtajes-max/IRC/releases/latest) |
| **Android 8 o posterior** | App nativa (Kotlin + Jetpack Compose), beta | [`android/`](android) | APK beta en [Actions → Android](https://github.com/rtajes-max/IRC/actions/workflows/android.yml) ([cómo instalarla](android/LEEME.md)) |

Las dos apps no comparten código: comparten nombre, red de casa y catálogo de redes.

**Índice:** [Qué incluye](#qué-incluye) · [Descargas](#descargas) · [Uso](#uso) · [Atajos](#atajos-de-teclado) ·
[Certificados y operadores](#certificados-y-operadores-de-red) · [RogerNet](#rogernet-ircrogertpes) ·
[Scripts de mIRC](#compatibilidad-con-el-scripting-de-mirc) · [Estructura](#estructura)

## Qué incluye

- **Varias redes a la vez**, con canales, conversaciones privadas, lista de nicks, temas y avisos de mensajes sin leer y menciones.
- **Scripts compatibles con mIRC** (`.mrc`): alias, eventos `on`, `raw`, `ctcp`, variables, `if/elseif/else`, `while`,
  temporizadores, tablas hash, tokens y los identificadores más habituales. Editor integrado en «Scripts».
- **IRCv3**: TLS, autenticación SASL, hora del servidor, historial (`chathistory`), aviso de «está escribiendo» y reacciones.
  El historial cuenta también lo que pasó en el canal mientras no estabas (entradas, salidas, expulsiones, cambios de tema, de modos y de apodo) si el servidor ofrece `draft/event-playback`, sin tocar la lista de gente ni el tema de ahora, y al reconectar no repite lo que ya tenías delante, sea cual sea el servidor.
- **DCC**: envío y recepción de archivos (también en modo pasivo, con `/dcc send -p`, para quien no puede recibir conexiones), reanudación de descargas interrumpidas y chat directo. Las ofertas entrantes nunca se aceptan solas.
- **Contraseñas** de las redes y claves de los certificados guardadas cifradas con el almacén de claves del sistema, cuando está disponible.
- **Certificados y operadores de red**, como ajuste de cada red y apagado por defecto: certificado propio (creado en Onda o importado), inicio de sesión con él y estado de operador al conectar. Ver [Certificados y operadores de red](#certificados-y-operadores-de-red).
- **Uso diario**: reconexión automática volviendo a los canales abiertos, detección de conexiones caídas, lista de ignorados (`/ignore`),
  lista de avisos (*Herramientas → Lista de avisos…* o `/notify nick [nota]`: quién está en línea en cada red, con notas; MONITOR o, si el servidor no lo admite, ISON cada minuto como mIRC), comandos automáticos al conectar, lista de canales de la red (Ctrl+Mayús+J o `/list`; si la red no la da a quien acaba de llegar, como hace UnrealIRCd tal como viene, Onda espera lo que falte y la pide sola) y búsqueda en la conversación (Ctrl+F).
- **Registros** de conversación en texto plano, con buscador.
- **Aspecto con relieve**: botones redondeados que se hunden al pulsarlos, campos de texto hundidos, sombras por capas en ventanas y diálogos, en los tres temas.
- **Ventanas flotantes** como en mIRC, con aspecto moderno: cada canal, privado y estado es una ventana que se mueve, se redimensiona, se minimiza y se maximiza; se colocan en cascada o en mosaico. Barra de menús, barra de botones y barra de ventanas con avisos de no leídos. Árbol de redes plegable que se recorre con el teclado (flechas, ← pliega, → despliega, una letra salta a la ventana que empieza por ella).
- **Menú de clic derecho** (o Mayús+F10 / tecla Menú en cualquier sitio): copiar la selección, la línea o toda la conversación; copiar y abrir enlaces; copiar nicks y temas; en la caja de texto, deshacer, cortar, copiar, pegar y *Formato ▸* (negrita, cursiva, subrayado, color, invertir, quitar formato).
- **Servidores** (como en mIRC): 206 redes IRC públicas activas con sus servidores (las de adultos y de descargas, marcadas con una etiqueta), más tus redes guardadas. Buscador, doble clic para conectar, añadir, editar, borrar y ordenar. `/server <red>` conecta por el nombre de la red (por ejemplo `/server liberachat`).
- **Entradas y salidas** de los canales: mostrar todas, solo las de quien ha hablado en los últimos 10 minutos, u ocultarlas, para todos los canales (menú *Ver* o Ajustes) o para uno en concreto (menú *Canal* o clic derecho en el canal). La dirección `usuario@máquina` se ve al pasar el ratón, y los registros lo guardan todo.
- **Modos y tema del canal** (como la «Channel Central» de mIRC): doble clic en la conversación del canal, Ctrl+M, clic derecho → *Canal ▸ Modos y tema…* o `/channel`. Tema con los anteriores, listas de vetos, excepciones e invitaciones (añadir, cambiar, quitar) y casillas para los modos (+t, +n, +i, +m, +s, clave, límite…).
- **Menús ordenados y según la situación**: barra de menús *Servidor, Canal, Ver, Herramientas, Ventana, Ayuda*. En las ventanas, copiar y pegar a mano y el resto dentro de *Canal ▸*, *Privado con ▸* o *Servidor ▸*. En los usuarios, doble clic abre un privado y el clic derecho muestra solo lo que procede: privado, información, mencionar, ignorar y, si eres @ o %, dar o quitar op y voz, expulsar y vetar (sin @, una fila gris con el motivo y «Pedir op»); el resto en *Más control ▸*, *Usuario ▸* (whowas, invitar, avisos, *Comprobar su conexión ▸* ‹CTCP›, *Archivos y chat directo ▸* ‹DCC›) y *Operador de red ▸* (solo con +o). Los bots de servicios van siempre al final. Los términos IRC salen como pista gris a la derecha, nunca en la etiqueta. Varios nicks a la vez con Ctrl+clic o Mayús+clic: las MODE se agrupan (`MODE #c +ooo a b c`). Cada pestaña tiene su × para cerrarla. Los cambios de modo se cuentan en castellano llano («luis da op a ana y pepe (+oo)», «ana te quita el op: ya no eres operador (-o)»), con los modos tal cual entre paréntesis.
- **Todo con el teclado**: cada menú tiene letras de acceso únicas (subrayadas al pulsar Alt), flechas, Inicio/Fin, búsqueda por letra y Esc para volver un nivel; el foco vuelve siempre a donde estaba. Intro acepta y Esc cancela en todos los diálogos. La lista de usuarios, la de canales, las pestañas y la barra de botones se recorren con flechas (ver «Atajos de teclado» más abajo).
- **Servicios de cada red**: cada red tiene sus propios bots y Onda los reconoce al conectar: Anope (NickServ, ChanServ, MemoServ, OperServ, HostServ) por defecto, Atheme (Libera), Ergo (por la versión del servidor), IRC-Hispano/ChatHispano (NiCK, CHaN, CReG, MeMO, OPeR), ChatZona, Undernet (X) y QuakeNet (Q). Los menús de usuario, canal y servidor usan los bots de esa red, y `/ns`, `/cs` e `/id` se mandan al bot que toca. En *Herramientas → Servicios de la red…* se cambian los nombres de los bots y los menús (Usuario, Canal, Mi cuenta) en una lista visual: añadir, editar, subir y bajar (Alt+↑/↓), meter en un submenú o sacar (Alt+→/←), con un ejemplo de la orden que se enviará; o como texto con la sintaxis de los popups de mIRC y `$chanbot`, `$nickbot`, `$regbot`, `$chan`, `$nick`, `$?="pregunta"`.
- **Barras colocables**: la barra de ventanas va arriba, abajo, a la izquierda o a la derecha, y la de estado arriba o abajo (menú Ver, o clic derecho sobre la barra).
- **Barra de botones y barra de estado**: accesos rápidos arriba (con «Iconos y texto» opcional en su clic derecho; un solo botón Conectar/Desconectar que pregunta antes de desconectar); abajo, reloj, red, nick y ausencia como botones, lag y avisos de lo que acabas de hacer. El título de la ventana muestra también el lag.
- **Ajustes** (Alt+O): arriba, accesos a servidores y redes, sistema de ausencia, teclas de función, ignorados, scripts, transferencias y registros (lo que antes era el «Panel de control»); debajo, los ajustes generales.
- **Sistema de ausencia**: `/away`, Ctrl+Mayús+A o el botón del reloj te marcan ausente, avisa a quien te escriba y al volver te enseña lo que te dijeron. Puede añadir un sufijo al nick.
- **Teclas de función** (Herramientas → Teclas de función…): F1–F12, Mayús+F y Ctrl+F con el comando que elijas y las variables `$snick` (los nicks seleccionados en la lista), `$chan` y `$me`. El botón «Plantilla de operador» pone F5 op, F7 quitar op, F8 voz, F9 quitar voz, Mayús+F5 expulsar (con el motivo por defecto de Ajustes, sin preguntar) y Mayús+F9 vetar y expulsar. F10 y Mayús+F10 no se pueden asignar; F1 y F6 sí, con aviso.
- **Protección contra inundaciones** de privados y CTCP.
- **Ayuda** en diálogos: *Atajos de teclado* (F1), *Primeros pasos*, *Comandos* y *Acerca de*. Nunca escribe nada en el canal activo.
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
| Android (beta) | De momento, el APK `onda-android-beta` de la última ejecución en verde de [Actions → Android](https://github.com/rtajes-max/IRC/actions/workflows/android.yml) |

No están firmadas, así que Windows y macOS mostrarán un aviso al abrirlas (ver «Code signing policy»).
Para publicar una versión nueva: Actions → «Instaladores» → «Run workflow» con la casilla «Publicar» marcada.

## Uso

```bash
npm install
npm start        # compila y abre la aplicación
npm test         # pruebas (las de integración usan ngircd si está instalado)
npm run dist     # genera el instalador del sistema en el que se ejecuta (carpeta release/)
npm run smoke    # prueba de humo contra irc.rogertp.es (dos personas de prueba entran en #onda-prueba, se escriben y salen)
```

`npm run smoke -- servidor [puerto] [--plain] [--nick N] [--channel #c] [--traza]` prueba otro servidor; con `--account cuenta` y la
variable de entorno `ONDA_SMOKE_PASSWORD` comprueba también la autenticación SASL. La primera persona es el cliente IRC
a secas, para ver qué dice el servidor; la segunda es la aplicación entera sin su ventana, para ver lo que vería quien la
usa: que no enseña errores al entrar, lo que se dijo en el canal antes de llegar, los privados, la lista de canales y la
ficha de una persona. Cada una presenta un certificado de cliente recién creado y se comprueba que el servidor ve la
misma huella que enseña Onda; no se registran cuentas ni se pide el estado de operador. En GitHub es el flujo «Servidor
real», que sale contra `irc.rogertp.es` desde las máquinas de GitHub: se lanza a mano (Actions → «Servidor real» → «Run
workflow») y solo cuando cambia el núcleo de la aplicación o la propia prueba.

Los instaladores de Windows (`.exe`), macOS (`.dmg`) y Linux (`.AppImage`) los genera el flujo «Instaladores» de GitHub Actions:
al publicar una etiqueta `v*` se adjuntan a la versión, y también se puede lanzar a mano. No están firmados, así que
Windows y macOS mostrarán un aviso la primera vez que se abran. Para Windows se genera además un `.zip` portátil: se
descomprime y se ejecuta `Onda IRC.exe`, sin instalar nada.

Dentro de la aplicación: Servidor → Servidores… (Alt+E), o `/server RogerNet` (la red propia, `irc.rogertp.es:6697` con TLS, ya viene guardada y entra en `#general`). Ayuda → Primeros pasos explica lo básico, Ayuda → Comandos lista los comandos (también `/help`) y F1 enseña todos los atajos.
Como en mIRC, `/comando` no evalúa identificadores y `//comando` sí (`//echo -a $me`).

### Atajos de teclado

| Para | Teclas |
|---|---|
| Barra de menús | F10 o Alt; Alt+S, C, V, H, N, Y abren Servidor, Canal, Ver, Herramientas, Ventana o Ayuda |
| Menú contextual de lo que tiene el foco | Mayús+F10 o tecla Menú |
| Saltar entre zonas (botones, pestañas, conversación, usuarios, caja, barra de estado) | F6 / Mayús+F6 (también Ctrl+F6 / Ctrl+Mayús+F6, que no se pueden reasignar) |
| Entrar en un canal · lista de canales · privado | Ctrl+J · Ctrl+Mayús+J · Ctrl+P |
| Modos y tema del canal | Ctrl+M (o doble clic en la conversación del canal) |
| Cambiar de ventana | Ctrl+Tab, Ctrl+Mayús+Tab, Alt+↑/↓, Ctrl+1…9, Ctrl+. (siguiente con actividad), Ctrl+G (ir a…) |
| Cerrar la ventana o salir del canal | Ctrl+W, Supr sobre la pestaña, clic central o × |
| Limpiar · buscar · buscar en los registros | Ctrl+L · Ctrl+F · Ctrl+Mayús+F |
| Ausente / volver | Ctrl+Mayús+A |
| Servidores · Ajustes · Scripts | Alt+E · Alt+O (o Ctrl+,) · Alt+R |
| Tamaño del texto | Ctrl++, Ctrl+-, Ctrl+0 |
| Formato al escribir | Ctrl+B negrita, Ctrl+I cursiva, Ctrl+U subrayado, Ctrl+K color (con paleta), Ctrl+R invertir, Ctrl+O quitar |
| Completar un nick | Tab tras un trozo de palabra (si no, Tab sale de la caja) |
| Salir de Onda | Ctrl+Q (pregunta si hay conexiones) |

En la lista de usuarios: flechas, Inicio/Fin, escribir las primeras letras, Intro abre el privado, Ctrl+Espacio y Mayús+flechas seleccionan varios y Ctrl+A todos.

## Certificados y operadores de red

Es un ajuste de cada red y viene apagado: está plegado al final de los datos de la red («Certificado y operador de red») y solo hace falta donde te lo pidan. Para qué vale un certificado lo decide siempre quien administra el servidor, y cada programa de servidor lo configura a su manera; Onda se limita a presentarlo.

- **Certificado**: «Crear uno» genera uno propio y enseña su **huella** (SHA-256, 64 caracteres), que es lo que hay que darle a quien administra la red. También se puede importar uno que ya tengas (un archivo PEM con su clave, o el certificado y la clave en dos archivos; si la clave lleva contraseña, la pide), exportarlo para llevarlo a otro equipo (con contraseña opcional) y eliminarlo. Un `.p12` o `.pfx` se convierte antes con `openssl pkcs12 -in mio.p12 -out certificado.pem -nodes`. El certificado solo se presenta en conexiones cifradas (TLS), y su clave se guarda cifrada con el almacén de claves del sistema cuando lo hay, en un archivo que solo puede leer tu usuario.
- **Tu cuenta, sin contraseña** («Iniciar sesión en mi cuenta con el certificado», SASL EXTERNAL): da de alta la huella una vez con `/msg NickServ CERT ADD <huella>` y la red te reconocerá por el certificado. Si la red aún no lo conoce y hay una contraseña guardada, se entra con ella y se avisa.
- **Operador de red**: guarda tu nombre de operador (y la contraseña, solo si la red la pide además) y Onda pide el estado al conectar. `/oper` a secas lo pide con esos datos; `/oper nombre contraseña` sigue valiendo. Si el servidor dice que no, se explica una vez y no se vuelve a pedir en cada reconexión hasta que cambies los datos; si lo que pasa es que hace esperar entre una petición y la siguiente (Ergo pide unos segundos), Onda lo dice y basta con repetirlo al rato. UnrealIRCd rechaza algunas peticiones solo con un aviso, sin código de error (por ejemplo, si la clase de operador está mal puesta en el servidor): Onda lo cuenta igual, con las palabras del servidor. Mientras lo eres, la barra de estado dice «Operador de red» y el menú *Servidor* ofrece dejarlo.

Lo que hay que apuntar en el servidor depende del programa que use la red. Con la huella que da Onda:

**UnrealIRCd** (`unrealircd.conf`; es el programa de RogerNet), pidiéndolo con `/oper`:

```
oper rogelio {
    class opers;
    mask *@*;
    password "<huella>" { certfp; };
    operclass netadmin;
}
```

O, para ser operador nada más conectar (este bloque no lleva contraseña):

```
security-group rogelio { certfp "<huella>"; }
oper rogelio {
    auto-login yes;
    mask { security-group rogelio; }
    operclass netadmin;
    class opers;
}
```

UnrealIRCd admite también la huella de la clave (`spkifp`), que Onda copia con «Copiar huella SPKI». Tras cambiar el archivo, `/rehash`.

**Ergo** (`ircd.yaml`):

```yaml
opers:
    rogelio:
        class: "server-admin"
        certfp: "<huella>"
        auto: true        # operador nada más conectar; sin esta línea se pide con /oper
        # password: "…"   # en vez de «auto»: exigir además una contraseña (se genera con «ergo genpasswd»)
```

En cualquier otro servidor la huella es la misma; lo que cambia es dónde se apunta.

## RogerNet (irc.rogertp.es)

- Servidor UnrealIRCd; único puerto público: 6697 con TLS.
- No tiene servicios (ni NickServ ni cuentas al entrar): los apodos no se registran y `/register` no tiene a quién
  pedírselo. El primero que entra en un canal es su operador (@); además de eso solo hay voz (+).
- Los canales no guardan lo que se dice salvo que su operador lo pida: `/mode #canal +H 50:1d` (cuántas líneas y durante
  cuánto tiempo). Con eso, Onda recupera al volver lo que se dijo mientras no estabas.
- Al entrar, el servidor te dice la huella de tu certificado de cliente, si presentas uno: es la misma que enseña Onda.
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
- `src/core/app.ts` — sesiones, comandos, DCC y registros (sin dependencias de Electron); `chanops.ts` (MODE y KICK agrupados, máscaras de veto) y `help.ts` (ayuda de los comandos).
- `src/core/certs.ts` — certificados de cliente: crear, importar, exportar y huellas (el almacén, el inicio de sesión con certificado y el estado de operador están en `app.ts`).
- `src/main` — ventana de Electron y puente seguro con la interfaz.
- `src/renderer` — interfaz:
  - `app.ts`: ventanas flotantes, barras, entrada de texto, eventos y acciones de los menús.
  - `state.ts`: estado compartido (sesiones, búferes, ajustes, ventana activa).
  - `dialogs.ts`: conexión, ajustes, scripts, transferencias, teclas de función, ayuda, canales y registros.
  - `script-dialogs.ts`: diálogos definidos por scripts.
  - `menu.ts` (motor accesible de menús) y `menu-model.ts` (modelo, letras de acceso, colocación).
  - Árboles de menú sin DOM, probados con vitest: `menubar.ts` (barra de menús), `nickmenu.ts` (usuarios), `winmenu.ts` (ventanas, pestañas, caja, tema y barras).
  - `shortcuts.ts` (tabla única de atajos), `fkeys.ts` (teclas de función y plantilla de operador), `logic.ts` (caja de texto y lista de canales).
  - `chancentral.ts` (Modos y tema), `services-ui.ts` (servicios de cada red), `servers.ts` (Servidores).
  - `format.ts`, `dom.ts`: formato de texto IRC y utilidades.
  - `style.css`: temas y aspecto con relieve (variables al principio del archivo).
