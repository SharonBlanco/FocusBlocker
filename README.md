# FocusBlocker

App Android para estudiar sin distracciones: bloquea la pantalla durante intervalos de enfoque,
con pausas, excepciones para llamadas y SMS, y música clásica sin letra.

- Intervalos de enfoque de hasta 2 h y pausas de hasta 30 min, por ciclos.
- Pantalla de bloqueo que vuelve sola si sales de Teléfono o Mensajes.
- Bloquea el panel de notificaciones y Ajustes durante el enfoque.
- Música para estudiar: 6 piezas incluidas + biblioteca descargable de 45 piezas
  de dominio público / CC0 (ver [MUSIC_CREDITS.md](MUSIC_CREDITS.md)), o tu propia música.

## Instalar en tu celular

Requiere Android 8.0 o superior.

### 1. Descargar

Desde el celular, abre la página de **[Releases](https://github.com/SharonBlanco/FocusBlocker/releases/latest)** y descarga
`FocusBlocker-<versión>.apk`.

### 2. Desactivar Play Protect mientras instalas

Como la app no viene de la Play Store, **Google Play Protect** la bloquea o no deja instalarla.

- Si aparece el aviso **"Bloqueada por Play Protect"**, toca **Más detalles → Instalar de todas formas**.
- Si no te da esa opción, desactívalo: abre **Play Store → tu foto (arriba a la derecha) →
  Play Protect → ⚙️ (arriba a la derecha) →** apaga **Analizar apps con Play Protect**.

> Cuando termines de instalar, vuelve a **activar Play Protect**: protege el resto de tus apps.

**En Samsung**, si tampoco deja instalar, apaga un momento **Ajustes → Seguridad y privacidad →
Bloqueo automático** (y enciéndelo después).

### 3. Instalar

Abre el archivo descargado. Si Android lo pide, permite **instalar apps desconocidas** para tu
navegador o gestor de archivos, y toca **Instalar**.

### 4. Dar los permisos

Abre FocusBlocker y activa todo en la tarjeta **Permisos**:

- **Mostrar sobre otras apps:** toca **Activar** y enciende el interruptor de FocusBlocker.
- **Bloquear panel superior** (servicio de accesibilidad): toca **Activar**. Si no te lleva directo,
  entra a **Ajustes → Accesibilidad → Aplicaciones instaladas** (en algunos teléfonos se llama
  *Apps descargadas* o *Servicios instalados*) → **FocusBlocker** → enciéndelo y toca **Permitir**.

> **Si el interruptor de accesibilidad sale en gris** (Android 13 o superior): Android bloquea
> este permiso en apps instaladas desde un APK. Para habilitarlo una sola vez:
> **Ajustes → Apps → FocusBlocker → ⋮ (arriba a la derecha) → Permitir ajustes restringidos**,
> y vuelve a activarlo en **Accesibilidad → Aplicaciones instaladas**.

### Actualizar

Descarga el APK nuevo e instálalo encima: no hace falta desinstalar y no se pierde nada.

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
