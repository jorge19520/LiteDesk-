# LiteDesk v1.0.0

Cliente ligero nativo en Java para **Android 4.4.2+ (API 19)** compatible a nivel de protocolo con **RustDesk** (conexión directa en red local y global por ID de 9 dígitos mediante Rendezvous/Relay con cifrado extremo a extremo).

Diseñado para ofrecer fluidez en tablets y teléfonos Android antiguos (desde KitKat 4.4.2 con 1–2 GB de RAM) mediante decodificación de video por hardware `MediaCodec`, sin Flutter ni dependencias NDK incompatibles.

---

## Características principales

- **Compatible con RustDesk oficial**: no requiere software propietario ni drivers extra en el PC; se conecta directo al cliente RustDesk instalado en Windows/Linux/macOS.
- **Conexión dual LAN e Internet**:
  - Por IP directa en red local (`IP:21118`).
  - Por ID numérico de 9 dígitos (`hbbs:21116` + `hbbr:21117`, compatible con servidor público o servidor propio / Key).
- **Cifrado extremo a extremo (E2E)**: TweetNaCl (`crypto_box`, `crypto_secretbox`, Ed25519) + BLAKE2b (`kx_version` 0 y 1) + SHA-256.
- **Video acelerado por hardware**: `MediaCodec` H.264 / VP8 / VP9 con selector de calidad, auto-refresco automático al volver de segundo plano o desbloqueo y soporte multi-monitor.
- **Audio remoto Opus en vivo**: decodificación Opus en Java puro (`concentus`) directo a `AudioTrack`, incluso con el PC en silencio.
- **Puntero remoto y control completo**:
  - Cursor del PC visible a escala fiel, alternable con `Cursor: ON/OFF`.
  - Modo **Táctil** y modo **Mouse (Trackpad)**.
  - Doble toque calibrado para abrir carpetas + botón `2x Clic`, pulsación larga o toque con dos dedos para clic derecho, desplazamiento con dos dedos (scroll).
  - **Zoom local de 4 dedos (`1.0x`–`4.0x`)** dentro de la tablet sin alterar el escritorio remoto.
  - Barra flotante centrada con teclado en pantalla (se cierra automáticamente al pulsar `Enter`), portapapeles bidireccional (`Pegar PC`) y teclas `Shift`, `Ctrl`, `Alt`, `Esc`, `Tab`, `Win`, `Del`, flechas y `Ctrl+Alt+Del`.
- **Sesiones guardadas localmente**: almacena tus equipos frecuentes con alias personalizado (editable sin cambiar credenciales) y contraseña opcional únicamente en el dispositivo.

---

## Descarga e instalación

1. Descarga **`LiteDesk-v1.0.0.apk`** desde la sección [Releases](https://github.com/jorge19520/LiteDesk-/releases) (cada versión incluye su archivo `.sha256`).
2. Habilita **Orígenes desconocidos** en los ajustes de seguridad de Android si es necesario e instala el APK.
3. En tu PC con RustDesk, anota el **ID de 9 dígitos** (o habilita *Acceso directo por IP* para LAN en el puerto `21118`) y la contraseña de acceso.

---

## Privacidad y seguridad

- El APK publicado **no incluye direcciones IP, IDs ni contraseñas preconfiguradas**.
- Todas las contraseñas y alias guardados permanecen exclusivamente en el almacenamiento privado (`SharedPreferences`) del dispositivo Android del usuario.

---

## Compilación desde código fuente

El flujo CI en [`.github/workflows/build.yml`](.github/workflows/build.yml) ejecuta `gradle testDebugUnitTest assembleDebug` automáticamente con JDK 17 y Gradle 8.7. Consulta [`PLAN_LITEDESK.txt`](./PLAN_LITEDESK.txt) para el detalle técnico por fases.
