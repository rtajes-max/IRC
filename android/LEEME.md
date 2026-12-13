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

Para probar el motor contra un servidor [Ergo](https://ergo.chat) de verdad (el programa de RogerNet), arranca
uno en local e indica dónde escucha; sin estas variables, esas pruebas se saltan:

```sh
ONDA_ERGO=127.0.0.1:6667 ONDA_ERGO_TLS=127.0.0.1:6697 ./gradlew :core:test --tests '*ErgoTest*'
```
