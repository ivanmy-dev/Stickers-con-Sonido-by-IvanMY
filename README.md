# Stickers con Sonido

Aplicación Android para crear **stickers con sonido** (WebP animado o imagen fija + audio Ogg/Opus) a partir de enlaces de video o archivos locales, con recorte de tiempo, encuadre `1:1` y envío directo a tu chat propio de WhatsApp.

## Características
- **Vinculación directa por código:** conecta tu cuenta mediante código numérico de 8 dígitos sobre sesión persistente de WhatsApp Web, sin necesidad de computador.
- **Múltiples fuentes:** análisis directo de enlaces compatibles (`yt-dlp`), convertidor web integrado para Reels/clips bloqueados y selector local (**Examinar**) para videos o imágenes del teléfono.
- **Edición en pantalla:**
  - Línea de tiempo unificada con delimitantes de inicio/fin (hasta 60 s) y aguja de reproducción independiente.
  - Encuadre interactivo `1:1` (arrastrable/redimensionable) o ajuste centrado con fondo transparente.
  - Opciones en **Personalizar**: silenciar audio del video, agregar audio externo, crear sticker sin sonido, imagen fija con audio o envío automático.
- **Limpieza automática:** los archivos temporales de trabajo y descargas del convertidor se eliminan al terminar o al vaciar caché.
- **Auto-actualización por GitHub Releases:** al iniciar revisa silenciosamente `ivanmy-dev/Stickers-con-Sonido-by-IvanMY`; si hay una versión nueva, pausa el acceso y muestra **Actualizar app** con progreso para descargar e instalar el `.apk` conservando la sesión de WhatsApp (si ya está al día, no muestra nada).

## Stack técnico
- **Lenguaje:** Kotlin (`minSdk = 26`, `targetSdk = 36`)
- **UI:** Material Components (`ViewBinding`), vistas personalizadas (`UnifiedTimelineView`, `CropOverlayView`)
- **Procesamiento multimedia:** `youtubedl-android` (`library` + `ffmpeg`) y etiquetado EXIF WebP/RIFF nativo (`WebpExifHelper`)
- **Integración WhatsApp:** `WebView` persistente con servicio en primer plano (`WaLinkingService`) y puente JS (`wa_bridge.js`)
- **Actualizaciones:** `AppUpdater` (`HttpURLConnection` sobre GitHub Releases API + `FileProvider`)

## Estructura del proyecto
```text
android-app/
├── app/src/main/
│   ├── assets/wa_bridge.js
│   ├── java/com/consecity/stickerssonido/
│   │   ├── debug/        # Registro de eventos en memoria
│   │   ├── media/        # Extractores, sniffer, convertidor web y caché temporal
│   │   ├── sticker/      # Conversión FFmpeg (WebP + Opus) y metadata EXIF WA
│   │   ├── ui/           # Línea de tiempo unificada y overlay de encuadre 1:1
│   │   ├── update/       # Verificador, descarga e instalador vía GitHub Releases
│   │   └── wa/           # Puente WebView y servicio de vinculación
│   └── res/
└── gradle/
```

## Compilación local
1. Crea `android-app/local.properties` apuntando a tu Android SDK (`sdk.dir=...`).
2. Para builds `release` firmados con tu propia llave, copia `android-app/keystore.properties.example` como `android-app/keystore.properties` y completa tus credenciales (todas las versiones deben usar el mismo keystore para actualizar encima sin perder la vinculación de WhatsApp).
3. Ejecuta desde `android-app/`:

```bash
./gradlew testDebugUnitTest assembleRelease
```

## Publicar una actualización
1. Sube `versionCode` y `versionName` en `android-app/app/build.gradle.kts` (ej. `22` / `1.7.0`) y compila `assembleRelease`.
2. Crea un **Release** en GitHub (`ivanmy-dev/Stickers-con-Sonido-by-IvanMY`) con el tag `v1.7.0` y adjunta el `.apk` firmado como asset del Release (además de subir el mismo `.apk` a itch.io y tu portafolio).

---
© 2026 IvànMY • Todos los derechos reservados
