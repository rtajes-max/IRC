# Onda IRC para Android

App nativa (Kotlin + Jetpack Compose) para móviles y tabletas con Android 8 o posterior. Comparte nombre, red de
casa (RogerNet) y catálogo de redes con la versión de escritorio, pero no comparte código: está hecha desde cero
para pantallas táctiles.

## Probarla en un móvil

1. En GitHub, abre **Actions → Android**, entra en la última ejecución en verde y descarga **onda-android-beta**
   (al final de la página). Es un `.zip` con el APK dentro.
2. Pasa el APK al móvil y ábrelo. Android pedirá permiso para «instalar aplicaciones desconocidas» desde la app
   con la que lo abras (el navegador o el gestor de archivos).
3. La versión de pruebas se instala como `es.rogertp.onda.beta`, aparte de la oficial cuando la haya.

Con el móvil conectado por USB y la depuración activada también vale `adb install app-beta.apk`.

Va firmada con una clave de pruebas pública (ver [`firma/LEEME.md`](firma/LEEME.md)): sirve para probar, no para
publicar.

## Certificados y operadores de red

Es un ajuste de cada red y viene apagado: está plegado al final de los datos de la red («Certificado y operador
de red»; se llega desde **Yo → la red → Cambiar los datos de la red**) y solo hace falta donde lo pidan. Para qué
vale un certificado lo decide quien administra el servidor, y cada programa de servidor lo apunta a su manera.

- **Certificado**: «Crear uno» lo genera en el móvil y enseña su **huella** (SHA-256), que es lo que hay que
  darle a quien administra la red («Copiar huella»). También se puede importar uno que ya tengas (archivos PEM;
  si la clave lleva contraseña, la pide), exportarlo para llevarlo a otro aparato y eliminarlo. Vale el mismo
  certificado en el móvil y en la versión de escritorio. Solo se presenta en conexiones cifradas.
- **Tu cuenta, sin contraseña** («Iniciar sesión en mi cuenta con el certificado»): si la red aún no lo conoce y
  hay una contraseña guardada, se entra con ella y la ficha de la red ofrece «Dar de alta mi certificado». En una
  red sin cuentas (RogerNet no las tiene) no hay sesión que iniciar: Onda lo dice sin alarma y el certificado se
  presenta igual.
- **Operador de red**: con tu nombre de operador guardado (y la contraseña, solo si la red la pide además), Onda
  pide el estado al conectar. La ficha de la red dice «operador de red» y deja pedirlo o dejarlo; `/oper`
  también vale. Si el servidor dice que no, Onda lo explica una vez y no lo repite en cada reconexión; también
  cuando UnrealIRCd lo dice solo con un aviso, sin código de error (por ejemplo, si la clase de operador está mal
  puesta en el servidor): entonces lo cuenta con las palabras del servidor.

Las claves de los certificados y las contraseñas de las redes se guardan cifradas con el almacén de claves de
Android cuando está disponible, en el espacio privado de la app.

En el servidor, la huella se apunta así (más detalle en el `README.md` de la raíz, sección «Certificados y
operadores de red»):

- **UnrealIRCd** (`unrealircd.conf`; es el programa de RogerNet): en el bloque `oper`,
  `password "<huella>" { certfp; };` y después `/rehash`.
- **Ergo** (`ircd.yaml`): en `opers:`, `certfp: "<huella>"` en el operador; con `auto: true` lo es nada más
  conectar.

## Cómo está organizada

- **`core/`** — Kotlin puro, sin nada de Android: el protocolo IRC, el motor de chat (conexiones, canales,
  privados, historial, guardado) y los textos en castellano. Se prueba entero en un ordenador.
- **`app/`** — las pantallas (Compose), el servicio que mantiene la conexión en segundo plano y los avisos.
- **`firma/`** — la clave de pruebas.

El catálogo de redes (`core/src/main/resources/onda/redes.json`) es una copia reducida del de escritorio;
`test/android-catalog.test.ts`, en la raíz del repositorio, avisa si se queda desfasada.

## Compilar y comprobar

Hace falta JDK 21 y el SDK de Android (plataforma 37.1; Gradle descarga lo que falte si las licencias están
aceptadas). Desde esta carpeta:

| Orden | Qué hace |
| --- | --- |
| `./gradlew :core:test` | Pruebas del motor contra un servidor IRC de mentira. |
| `./gradlew :app:testDebugUnitTest` | Pruebas de la app: todas las pantallas y recorridos completos. Deja capturas en `app/build/capturas/`. |
| `./gradlew :app:assembleBeta` | El APK de pruebas, optimizado: `app/build/outputs/apk/beta/app-beta.apk`. |
| `./gradlew :app:installDebug` | Instala la versión de desarrollo en el móvil conectado. |

Las mismas comprobaciones corren en GitHub con cada cambio (`.github/workflows/android.yml`).

### Contra el servidor de verdad

El motor se prueba también contra `irc.rogertp.es` (RogerNet, que usa UnrealIRCd): dos personas de prueba entran en
un canal de usar y tirar, se escriben por el canal y por privado, una se va y recupera al volver lo que se dijo
mientras tanto. La primera entra con un certificado creado en la app y se comprueba que el servidor ve su misma
huella. No registra cuentas ni pide el estado de operador.

```sh
ONDA_REAL=irc.rogertp.es:6697 ./gradlew :core:test --tests '*RealTest*'
```

En GitHub es el flujo «Servidor real (Android)» (`.github/workflows/android-servidor-real.yml`): se lanza a mano
desde Actions y solo cuando cambia la propia prueba, no con cada cambio.

### Contra un Ergo en local

Para probar el motor contra un servidor [Ergo](https://ergo.chat) de verdad, arranca uno en local e indica dónde
escucha; sin estas variables, esas pruebas se saltan:

```sh
ONDA_ERGO=127.0.0.1:6667 ONDA_ERGO_TLS=127.0.0.1:6697 ./gradlew :core:test --tests '*ErgoTest*'
```

Las de operadores por certificado necesitan además que ese servidor tenga dados de alta dos operadores con su
`certfp`, y los certificados (en PEM, con su clave) en `ONDA_ERGO_OPER=nombre:contraseña:/ruta/certificado.pem`
y `ONDA_ERGO_OPER_AUTO=/ruta/certificado.pem` (este, con `auto: true`).
