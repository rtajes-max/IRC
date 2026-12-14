#!/usr/bin/env bash
# Lanza Gradle y, si falla por una descarga, espera y lo reintenta (tres intentos en total).
#
# Maven Central limita a ratos las peticiones de los ejecutores de GitHub, y entonces Gradle no puede bajar un
# complemento o una biblioteca («could not resolve plugin artifact…»). Eso no es un fallo del código, y se
# reintenta. Cualquier otro fallo (de compilación, de una prueba) sale tal cual y no se repite nada.
#
# Uso, desde android/: ci/gradle-con-reintentos.sh :core:test
set -u
salida=$(mktemp)
rc=1
for intento in 1 2 3; do
  ./gradlew "$@" 2>&1 | tee "$salida"
  rc=${PIPESTATUS[0]}
  [ "$rc" -eq 0 ] && exit 0
  grep -qE "could not resolve plugin artifact|Could not resolve all |Could not (GET|HEAD) '|Could not download |Received status code [45][0-9][0-9] from server" "$salida" || exit "$rc"
  [ "$intento" -eq 3 ] && break
  echo "::warning::Gradle no ha podido descargar algo (intento $intento de 3); se reintenta en $((intento * 30)) segundos."
  sleep $((intento * 30))
done
exit "$rc"
