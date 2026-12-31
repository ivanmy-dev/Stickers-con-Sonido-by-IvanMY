# AGENTS.md — Stickers con Sonido by IvànMY

Guía técnica de contexto para retomar el desarrollo de este proyecto en una sesión nueva desde el 100% de su estado real.

---

## 1. Resumen del proyecto, objetivo y stack

- **Nombre:** Stickers con Sonido (`Stickers con Sonido by IvànMY`)
- **Application ID / Namespace:** `com.consecity.stickerssonido`
- **Versión actual:** `versionName = "1.8.0"`, `versionCode = 23`
- **Objetivo:** Aplicación Android nativa y autónoma (sin servidor propio ni cuentas de usuario) para crear stickers de WhatsApp animados o estáticos con sonido (o sin sonido) desde enlaces de redes sociales (YouTube, Instagram, Facebook, X, TikTok), imágenes de Google/web o videos e imágenes locales del teléfono, y enviarlos directamente al chat propio (`Notas personales`) del usuario mediante WhatsApp Web integrado.
- **Distribución oficial:** GitHub Releases (`ivanmy-dev/Stickers-con-Sonido-by-IvanMY`), itch.io (`https://ivanmy.itch.io`) y portafolio (`https://ivanmy-dev.github.io`). No existe versión iOS (se descartó por requerir reescritura en Swift, macOS/Xcode y limitaciones de sideloading/TestFlight sin App Store).

### Stack y versiones (`android-app/`)
- **Android Gradle Plugin:** `9.5.3`
- **Gradle Wrapper:** `9.9.4` (`-Xmx3072m`, Java `17`)
- **SDK:** `compileSdk = 37`, `buildToolsVersion = "36.0.0"`, `minSdk = 26`, `targetSdk = 36`
- **ABIs empaquetadas:** `arm64-v8a`, `armeabi-v7a` (`useLegacyPackaging = true`)
- **UI y AndroidX:** ViewBinding, Material Components `1.12.0`, `androidx.core:core-ktx:1.15.0`, `androidx.appcompat:appcompat:1.7.0`, `androidx.constraintlayout:constraintlayout:2.2.1`, `androidx.lifecycle:lifecycle-runtime-ktx:2.8.7`, `androidx.webkit:webkit:1.12.1`, `kotlinx-coroutines-android:1.10.1`
- **Descarga y multimedia:** `io.github.junkfood02.youtubedl-android:library:0.18.1` y `:ffmpeg:0.18.1` (binario nativo `libffmpeg.so` ejecutado desde `FfmpegRunner`)
- **Pruebas unitarias:** JUnit `4.13.2`, `org.json:json:20240303` (7 suites en `app/src/test/`)
- **Servidores MCP:** No se utilizan servidores MCP para el código ni para la compilación de la app.

---

## 2. Estructura real de carpetas y archivos principales

El repositorio único de trabajo y sincronización con GitHub es `Github\Stickers-con-Sonido-by-IvanMY\` (los comandos Gradle corren dentro de `android-app/`):

- **PC principal:** `D:\Usuarios\IvanMY\Documentos\IVAN\Proyectos\Proyectos Terminados\Stickers con Sonido\Github\Stickers-con-Sonido-by-IvanMY\`
- **Notebook:** `D:\Usuarios\CONSEDCITY\Documentos\Stickers con sonido\Github\Stickers-con-Sonido-by-IvanMY\`

```text
Stickers-con-Sonido-by-IvanMY/
├── .gitattributes                             # Normalización de saltos de línea en Git
├── .gitignore                                 # Exclusiones raíz (gradle, build, keystores, apk)
├── AGENTS.md                                  # Este archivo de contexto (compartido vía Git entre equipos)
├── README.md                                  # README bilingüe ES/EN con link a Releases/latest
└── android-app/                               # Proyecto Android Gradle principal
    ├── .gitignore                             # Exclusiones locales de Gradle, SDK, firma y APK
    ├── build.gradle.kts                       # AGP 9.5.3
    ├── settings.gradle.kts                    # Incluye jitpack.io para youtubedl-android
    ├── gradle.properties                      # UTF-8, AndroidX, nonTransitiveRClass
    ├── keystore.properties.example            # Plantilla de firma release (sin secretos)
    ├── keystore.properties                    # [NO SUBIR A GIT] Credenciales locales de firma
    ├── local.properties                       # [NO SUBIR A GIT] Ruta al Android SDK local
    ├── icon-ScS.jpg                           # Ícono original de referencia
    └── app/
        ├── build.gradle.kts                   # Config app, GITHUB_OWNER/REPO, signingConfigs, deps
        ├── proguard-rules.pro
        ├── release-keystore.jks               # [NO SUBIR A GIT] Llave de firma oficial
        └── src/
            ├── main/
            │   ├── AndroidManifest.xml        # Permisos: INTERNET, ACCESS_NETWORK_STATE, FOREGROUND_SERVICE(_DATA_SYNC), REQUEST_INSTALL_PACKAGES + FileProvider (updates/)
            │   ├── assets/wa_bridge.js        # Puente JS inyectado en web.whatsapp.com (detección de sesión, pairing por código, subida Ogg + envío WebP)
            │   ├── java/com/consecity/stickerssonido/
            │   │   ├── StickerApp.kt          # Aplica idioma guardado, purga sticker_work al iniciar e inicializa/actualiza yt-dlp + FFmpeg en IO
            │   │   ├── MainActivity.kt        # Flujo principal: gate de actualización, estado WA, Step 1/2/3, timeline, crop, preview, caché y log
            │   │   ├── debug/
            │   │   │   ├── AppErrorLog.kt       # Log circular en memoria (60 entradas) copiable desde la UI
            │   │   │   └── ErrorReporter.kt     # Envío automático y sanitizado de [ERROR]/[FATAL] vía Worker a Discord
            │   │   ├── i18n/AppLocaleManager.kt # Selector de 9 idiomas (default "es") + flag pendingLocaleSwitch
            │   │   ├── media/
            │   │   │   ├── MediaSourceManager.kt        # Normalización de URLs, yt-dlp info/descarga, fallback extractor/conversor y media local
            │   │   │   ├── InstagramExtractor.kt        # Extractor directo sin login para reels/posts públicos + descarga MP4 con referer/cookie
            │   │   │   ├── MediaSniffer.kt              # Sniffer en WebView oculto para URLs MP4 directas
            │   │   │   ├── ConverterWebViewController.kt# Navegador integrado (sssinstagram, saveclip, sssstik, savefrom) + captura HTTP/blob MP4 y bloqueo de ads/APK
            │   │   │   └── TempWorkDir.kt               # Carpeta cacheDir/sticker_work y active_preview.mp4
            │   │   ├── sticker/
            │   │   │   ├── StickerConverter.kt          # Presets WebP animado/estático (<= 1 MB) + audio Ogg/Opus + ajuste/recorte 1:1
            │   │   │   ├── FfmpegRunner.kt              # Ejecución de libffmpeg.so
            │   │   │   └── WebpExifHelper.kt            # Metadata EXIF WhatsApp (tag 0x5741 "WA" + sound-sha256)
            │   │   ├── ui/
            │   │   │   ├── CountryCodePicker.kt         # Selector buscable de código telefónico (Chile +56 por defecto, 0 permisos)
            │   │   │   ├── CropOverlayView.kt           # Recuadro 1:1 movible/redimensionable sobre la vista previa
            │   │   │   └── UnifiedTimelineView.kt       # Timeline unificada hasta 60s con marcadores de inicio/fin y aguja verde
            │   │   ├── update/AppUpdater.kt             # Consulta GitHub Releases /latest, descarga/valida APK en cacheDir/updates y lanza instalador (con respaldo navegador)
            │   │   └── wa/
            │   │       ├── WhatsAppWebViewBridge.kt     # WebView de escritorio Win/Chrome sobre web.whatsapp.com + monitor de red + recuperación
            │   │       ├── KeepAliveWebView.kt          # Mantiene WebView visible hacia Chromium al pasar brevemente a WhatsApp
            │   │       └── WaLinkingService.kt          # Foreground service DATA_SYNC mientras se vincula el código
            │   ├── res/
            │   │   ├── layout/activity_main.xml         # Layout completo de las 2 pestañas (Crear sticker / Convertidor)
            │   │   ├── values/colors.xml & values-night/colors.xml # Paleta IvànMY
            │   │   ├── values*/strings.xml              # 9 idiomas: es (default), en, pt, fr, de, it, ja, ko, zh-rCN
            │   │   └── xml/file_paths.xml               # FileProvider limitado exclusivamente a cacheDir/updates/
            └── test/java/com/consecity/stickerssonido/
                ├── debug/ErrorReporterTest.kt
                ├── i18n/AppLocaleManagerTest.kt
                ├── media/MediaSourceManagerTest.kt
                ├── sticker/StickerConverterTest.kt
                ├── sticker/WebpExifHelperTest.kt
                ├── ui/CountryCodePickerTest.kt
                └── update/AppUpdaterTest.kt
```

---

## 3. Qué ya está implementado y funcionando (y reglas que NO se deben romper)

### Funcionalidades clave operativas
1. **Vinculación y envío sin servidor (`wa_bridge.js` + `WhatsAppWebViewBridge`):**
   - Vinculación por código numérico de 8 caracteres con `CountryCodePicker` (Chile `+56` por defecto, buscable, sin pedir permisos).
   - Al arrancar: si `was_linked == false` en `wa_link_prefs`, abre inmediatamente el formulario de vinculación sin esperar; si `was_linked == true`, muestra barra de progreso real centrada (`0%–100%`) con puntos animados (`Cargando.`, `..`, `...`) y oculta las tarjetas de creación, caché y log hasta validar la sesión.
   - Publicación directa de sticker (`WebP` + `Ogg/Opus` + EXIF `0x5741`) al chat propio (`Notas personales`) sin popups invasivos: al terminar muestra confirmación persistente en pantalla indicando buscarlo en el chat propio (`@Tú`).
2. **Fuentes de medios y Convertidor integrado bajo demanda:**
   - Soporte de links (YouTube, Instagram, Facebook, X, TikTok), imágenes de Google (`/imgres`, `/url`, `images.app.goo.gl`, `share.google`, `encrypted-tbn`) o URLs directas de imagen, y archivos locales (`Examinar` video/imagen/audio).
   - Para imágenes fijas (locales o de Google), el Paso 2 muestra vista previa en `sourceImageView` con recuadro **Encuadre 1:1** arrastrable y las convierte en sticker silencioso si no se agrega audio externo.
   - La pestaña **Convertidor** inicia oculta (`converterTabUnlocked = false`) y solo se desbloquea/abre cuando se analiza un enlace de Instagram o un link que requiere conversión manual; usa `sssinstagram`, `saveclip`, `sssstik` y `savefrom` (Snapgram fue eliminado), bloquea descargas de `.apk`/anuncios y pasa el MP4 capturado directo al editor.
   - Limpieza automática de videos temporales al crear el sticker y al cerrar/iniciar la app (`TempWorkDir`), más tarjetas manuales en el apartado de caché.
3. **Flujo ordenado y editor:**
   - **Paso 1** inicia abierto. **Paso 2** (`cardEditor`) inicia cerrado y **bloqueado** hasta analizar un enlace válido o seleccionar un archivo local.
   - **Línea de tiempo unificada** (`<= 60s`) con marcadores de inicio/fin, botones de fijar inicio/fin aquí, y aguja verde independiente que respeta el marcador final salvo cuando se reproduce desde después del final.
   - **Encuadre 1:1** arrastrable (`CropOverlayView`) o modo ajustado centrado transparente (`FitMode.AJUSTAR`), y menú **Personalizar** dentro del Paso 2 para silenciar audio original, añadir audio externo, crear *Sticker sin sonido*, usar imagen fija con sonido, nombre de paquete/autor (`Stickers con Sonido` / `by IvànMY`) y envío automático.
   - Reproducción sincronizada del sticker creado (`Reproducir sticker`), deteniendo audio y animación automáticamente en `onPause()` / `onStop()` al minimizar o salir de la app.
4. **Internacionalización (`AppLocaleManager`) y actualizador (`AppUpdater`):**
   - Selector `ES ▾` en la cabecera superior para 9 idiomas (español por defecto).
   - Check de actualización en `GitHub Releases /latest` al iniciar: bloquea el flujo con card centrada obligatoria si existe una versión mayor; descarga el APK dentro de `cacheDir/updates/`, valida que provenga de GitHub HTTPS y coincida con `BuildConfig.APPLICATION_ID`, lanza el instalador de Android y purga `cacheDir/updates/` al siguiente inicio (con respaldo para descargar en el navegador).
5. **Diagnóstico:**
   - `AppErrorLog` en memoria con botones Ver/Ocultar, Copiar y Limpiar, más `ErrorReporter` que envía errores reales y crashes sanitizados en segundo plano al Worker `https://stickers-log-relay.ivanmy-studios.workers.dev` (con el Webhook de Discord protegido como Secret en Cloudflare, sin permisos nuevos en el manifiesto).

### Reglas y decisiones de diseño que NO se deben romper
- **Actualizador interno acotado (`REQUEST_INSTALL_PACKAGES` + `FileProvider`):** Se asumió expresamente el permiso `REQUEST_INSTALL_PACKAGES` únicamente para auto-actualizar desde Releases oficiales de `github.com/ivanmy-dev/Stickers-con-Sonido-by-IvanMY` (estipulado en `README.md` y Release notes). `FileProvider` debe permanecer restringido exclusivamente a `cache-path="updates/"` en `res/xml/file_paths.xml`, validando origen HTTPS de GitHub y `packageName` del APK antes de instalar, y purgando `cacheDir/updates/` al iniciar en `StickerApp`.
- **Mismo keystore en todas las versiones:** Compilar los `assembleRelease` siempre con `android-app/keystore.properties` y `app/release-keystore.jks` para que los usuarios puedan actualizar encima sin perder la vinculación de WhatsApp. Nunca subir `.jks`, `keystore.properties`, `local.properties` ni `.apk` al código fuente en Git (solo adjuntar el APK como asset en GitHub Releases).
- **Paleta oficial IvànMY (`colors.xml`):** Fondo exterior `#111111`, fondo principal `#262626`, tarjetas `#1A1A1A`, superficies `#2F2F2F` / `#3E3E39`, texto crema pastel `#F5F5DC` / `#DFDFC6` / `#CFCFC2` / `#9A9A8E`. El verde `#028C2D` / `#016E23` va **solo en detalles sutiles esenciales** (estado conectado, aguja verde de reproducción, porcentaje o acentos puntuales), nunca invadiendo toda la UI.
- **Redacción pública (README / Releases / itch.io):** Mantener estilo natural ES/EN sin paréntesis explicativos en la prosa.
- **No perder `was_linked` ante cortes de red:** Nunca sobrescribir `was_linked = false` al primer fallo de carga o glitch DOM si ya estaba vinculado.

---

## 4. Estado actual exacto

1. **Cambios implementados para `v1.8.0` (`versionCode = 23`):**
   - **Estabilidad de sesión WA al abrir:** `wa_bridge.js` exige chats reales o `hasMe` hidratado antes de marcar `ready = true` y tolera micro-re-renders (`< 6s`), `WhatsAppWebViewBridge.kt` cancela recargas pendientes al conectar, y `MainActivity.kt` mantiene `sessionReadyInUi` sin devolver al usuario a "Cargando...".
   - **Actualizador interno (`AppUpdater` + `FileProvider`):** descarga con barra de progreso en `cacheDir/updates/`, valida dominio GitHub + `applicationId`, solicita `ACTION_MANAGE_UNKNOWN_APP_SOURCES` si falta permiso, lanza el instalador del sistema y borra el APK temporal al iniciar (`StickerApp`), manteniendo botón de respaldo en navegador.
   - **Reproducción en segundo plano:** `MainActivity.kt` (`onPause` / `onStop`) llama a `stopStickerPlayback()` para detener audio y animación del sticker al salir o minimizar la app.
   - **Imágenes desde Google y enlaces directos:** `TempWorkDir.kt`, `MediaSourceManager.kt`, `activity_main.xml` y `MainActivity.kt` resuelven links de Google Images, descargan y normalizan imágenes para FFmpeg, muestran vista previa + `CropOverlayView` 1:1 y evitan fallos de audio cuando no hay pista externa.
   - **Metadato WhatsApp:** `activity_main.xml` (`etPublisher`) y `StickerConverter.kt` usan `"by IvànMY"` para mostrar `Stickers con Sonido • by IvànMY`.
   - **Reducción de errores `WAConsole` al arrancar:** `wa_bridge.js` usa `window.requireWeak(...)` de forma pasiva para `WAWebUserPrefsMeUser` y `WAWebChatCollection`, y `WhatsAppWebViewBridge.kt` deduplica avisos con `LinkedHashSet` y retrasa la recarga de recuperación a `8000 ms`.
   - **Reporte automático a Discord vía Cloudflare Worker:** `ErrorReporter.kt` + `StickerApp.kt` + `BuildConfig.ERROR_REPORT_URL` (`https://stickers-log-relay.ivanmy-studios.workers.dev`), probado con respuesta `ok` hacia Discord.
2. **Unificación de carpetas entre equipos:**
   - Tanto en el PC principal como en el notebook se trabaja directamente sobre `Github\Stickers-con-Sonido-by-IvanMY\`.
   - En el PC principal están `android-app/local.properties`, `android-app/keystore.properties` y `android-app/app/release-keystore.jks` (ignorados por `.gitignore`). En el notebook está `local.properties` para pruebas debug.
3. **Estado de distribución web (itch.io):**
   - Página publicada actualmente en `v1.7.0`, lista para actualizar a `Stickers-con-Sonido-v1.8.0.apk` una vez compilado el release firmado en el PC principal.

---

## 5. Tareas pendientes y próximos pasos

1. **Hacer `commit` y `push` en el PC principal** con los últimos cambios de estabilidad WA, actualizador interno y `README.md` / `AGENTS.md`.
2. **Publicar `v1.8.0` (`Stickers-con-Sonido-v1.8.0.apk`):** crear el Release `v1.8.0` en GitHub con el APK firmado adjunto y actualizar itch.io y el portafolio (`ivanmy-dev.github.io`).
