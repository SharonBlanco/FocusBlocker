# FocusBlocker

App Android para estudiar sin distracciones: bloquea la pantalla durante intervalos de enfoque,
con pausas, excepciones para llamadas y SMS, y música clásica sin letra.

- Intervalos de enfoque de hasta 2 h y pausas de hasta 30 min, por ciclos.
- Pantalla de bloqueo que vuelve sola si sales de Teléfono o Mensajes.
- Bloquea el panel de notificaciones y Ajustes durante el enfoque.
- Música para estudiar: 6 piezas incluidas + biblioteca descargable de 45 piezas
  de dominio público / CC0 (ver [MUSIC_CREDITS.md](MUSIC_CREDITS.md)), o tu propia música.

## Instalar en tu celular

1. Desde el celular, abre la página de **Releases** de este repositorio y descarga
   `FocusBlocker-<versión>.apk`.
2. Abre el archivo. Si Android lo pide, permite **instalar apps desconocidas** para tu navegador
   o gestor de archivos.
3. Abre FocusBlocker y concede los permisos de la tarjeta **Permisos**.

> **Android 13 o superior:** al instalar desde un APK, Android bloquea por seguridad el
> interruptor de accesibilidad ("Bloquear panel superior" aparece en gris).
> Para habilitarlo una sola vez: **Ajustes → Apps → FocusBlocker → ⋮ (arriba a la derecha) →
> Permitir ajustes restringidos**, y vuelve a tocar **Activar** en la app.

Requiere Android 8.0 (API 26) o superior.

## Compilar

```bash
./gradlew :app:assembleDebug
```

Para un APK de release firmado, crea `keystore.properties` en la raíz (no se sube a git):

```properties
storeFile=/ruta/a/tu-clave.jks
storePassword=...
keyAlias=...
keyPassword=...
```

y ejecuta `./gradlew :app:assembleRelease`.
