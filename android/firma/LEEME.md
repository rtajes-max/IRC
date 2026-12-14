# Clave de pruebas

`pruebas.jks` es una clave **pública y solo para pruebas**: firma las versiones «beta» que se instalan a mano
en un móvil para probar la app. Su contraseña (`android`) está a la vista en `app/build.gradle.kts` a propósito,
igual que la clave de depuración estándar de Android.

No sirve para publicar: las versiones oficiales se firmarán con otra clave, guardada fuera del repositorio.
