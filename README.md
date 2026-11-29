# LiteDesk

Cliente ligero nativo en Java para **Android 4.4.2+ (API 19)** compatible con el protocolo de **RustDesk**, diseñado para controlar tu PC desde tablets antiguas (como la Digiin / Ditecma / ZOWEE `M1092R-1` con Rockchip RK3188 y 2 GB de RAM) aprovechando decodificación por hardware `MediaCodec` (H.264 / VP8) sin Flutter ni dependencias NDK incompatibles.

Consulta el plan paso a paso y el avance actual en [`PLAN_LITEDESK.txt`](./PLAN_LITEDESK.txt).

## Compilación automática
Cada `push` a `main` ejecuta las pruebas unitarias y compila `LiteDesk-debug.apk` en **GitHub Actions** (`.github/workflows/build.yml`).
