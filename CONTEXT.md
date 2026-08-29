# Context: OK.ru Video Player for Android TV

## Project Goal
Build an Android TV app that searches and plays ok.ru videos (started as a single-video player for "Calculo Mortal 2002") using Kotlin + Jetpack Compose + Media3 ExoPlayer.

## Target Video
- URL: `https://ok.ru/video/7616005212807` (Calculo Mortal 2002 / Murder by Numbers)
- Embed URL: `https://ok.ru/videoembed/7616005212807`
- ⚠️ The app now boots into **Search**, not directly to this video.

## Technical Details

### ok.ru Video Extraction
- HTML uses `&quot;` entities for quotes; metadata JSON is double-escaped with `\"` and `\u0026`
- Video metadata is in `data-options` attribute → `flashvars.metadata` (JSON string with escaped quotes)
- Video URLs are from `vkuser.net` or `okcdn.ru` CDN domains
- CDN requires headers: `Referer: https://ok.ru/`, `Origin: https://ok.ru`, and a Chrome User-Agent
- Extraction flow: fetch embed page → unescape HTML → parse `data-options` → extract `flashvars.metadata` → unescape JSON → parse video entries
- ⚠️ ok.ru is flaky / A-B: sometimes `metadata.videos` is empty (anti-bot change, `security`/`vdsig` in flashvars) and `m.ok.ru` gets rate-limited (empty responses). The extractor retries up to 5× with 2s spacing; when the embed has no videos it falls back to the mobile page (`m.ok.ru/video/<id>` → `data-video.videoSrc` → signed `moviePlaybackRedirect` HLS master playlist). Mobile fallback uses an iPhone UA. Direct MP4 from the embed is preferred (HLS rebuffered too much before)

### ok.ru Search (rewritten 2026-08-29 — uses official API, verified working)
- **Now uses the official OK API** `search.global` instead of scraping m.ok.ru HTML (which was fragile/untested). Implemented by reverse-engineering the official OK Video app.
- Flow (identical to the official app / Odnoklassniki SDK):
  - `auth.anonymLogin` (POST `https://api.ok.ru/fb.do`, params: `method`, `application_key=CBAQNOBMEBABABABA`, `platform=ANDROID`, `session_data={"version":"1","device_id":"..."}`) → returns `session_key` + `session_secret_key`. Cached in memory (companion object), single login per process.
  - `search.global` signed: params `method=search.global`, `query`, `types=VIDEO`, `context=video`, `count=20`, `fields=video.id,video.title,video.duration,video.base_thumbnail_url`.
  - Signature: `sig` = MD5(concat of sorted `key=value` pairs, NO separator, + `session_secret_key`), lowercase hex; plus `access_token` = session_key.
- Response JSON: `entities.videos[]` with `id`, `title`, `duration` (ms), `base_thumbnail_url` (already a full signed iv.okcdn.ru URL).
- Thumbnails from `base_thumbnail_url`; `fetchThumbnail()` already sends `Referer: https://ok.ru/` + UA.
- ✅ Verified working ON the TV (2026-08-29): searches returned 20 results each.

### ok.ru Channels (added 2026-08-29 — deployed, testing in progress)
- `searchChannels(query)` = same `search.global` with `types=VIDEO_CHANNEL` + `channel_source=no_embed`, fields `video_channel.id,title,image_base_url,total_movies` → `entities.video_channels[]` (id like `c2330846`).
- `getChannelVideos(channelId)` = `video.getChannelMovies` (`cids`, `count=50`, video fields) → `channel_movies[].videos[]`, **paginado por `anchor`/`hasMore`** (un canal puede tener >50; verificado: canal c8397861 = 68 vídeos en 2 páginas). Máx 10 páginas de cortafuegos.
- UI: SearchScreen has a **VÍDEOS | CANALES conmutador** (fila de botones bajo el teclado). Zones D-pad: KEYBOARD → MODE → SEARCH (BUSCAR) → CONTENT.
- Navegación: **derecha desde el teclado → CONTENT (resultados) e izquierda desde CONTENT → teclado** (lo pedido por el usuario 2026-08-29). Abajo desde la última fila de teclas → conmutador; abajo → BUSCAR; abajo/derecha → lista.
- Select en un canal (modo CANALES) carga sus vídeos (video.getChannelMovies) y pasa a modo VÍDEOS.

### Title encoding fix (2026-08-29)
- ok.ru sends JSON as UTF-8 but some accented Latin chars (e.g. the "á" of "Cálculo") arrive as a single latin-1 byte → previously showed `C�lculo`.
- `decodeWithRepair()` decodes UTF-8 when valid and repairs lone invalid bytes as ISO-8859-1 (Cyrillic, sent as real UTF-8, is untouched). Applied to all API responses (`apiCall`).

### Device & Build Environment
- Device: Xiaomi Mi TV (Android TV) via ADB Wi-Fi at `192.168.0.30:5555` (IP changed from `10.113.99.105:5555` on 2026-08-20; it has changed before, re-check with `adb devices` if it stops responding)
- JDK: `C:\Program Files\Android\Android Studio\jbr`
- Android SDK: `C:\Users\usuario\AppData\Local\Android\Sdk`
- Available SDK: platforms android-36.1/android-37.0, build-tools 36.0.0/36.1.0/37.0.0
- AGP 8.9.1, Kotlin 2.0.21, Gradle 9.4.1, compileSdk 36
- APK output: `app/build/outputs/apk/debug/app-debug.apk`
- Note: `adb install` triggers a TV launcher "App Channel Permission" dialog that steals focus — send `input keyevent 4` (Back) to dismiss before launching the app

### Build & Deploy Commands
```powershell
# Build
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:ANDROID_HOME = "C:\Users\usuario\AppData\Local\Android\Sdk"
& "C:\Proyectos\ok.ru client\gradlew.bat" assembleDebug --no-daemon

# Install & Launch
$env:ANDROID_HOME = "C:\Users\usuario\AppData\Local\Android\Sdk"
& "$env:ANDROID_HOME\platform-tools\adb.exe" -s 192.168.0.30:5555 install -r "<apk>"
& "$env:ANDROID_HOME\platform-tools\adb.exe" -s 192.168.0.30:5555 shell am force-stop com.okru.player
& "$env:ANDROID_HOME\platform-tools\adb.exe" -s 192.168.0.30:5555 shell am start -n com.okru.player/.MainActivity

# Check logs
& "$env:ANDROID_HOME\platform-tools\adb.exe" -s 192.168.0.30:5555 logcat -d | Select-String -Pattern "PlayerScreen|OkRuExtractor"
```

## Architecture
```
OkRuPlayer/app/src/main/java/com/okru/player/
├── OkRuPlayerApp.kt          # Application class
├── MainActivity.kt            # Navigation host (Search → Detail → Player); Screen.Player carries VideoMetadata
├── data/
│   ├── VideoMetadata.kt       # Data models: VideoEntry, VideoMetadata, MovieInfo, SearchResult; bestVideoUrl, isHls, hlsUrl/autoUrl (HLS adaptativo), qualityLabels, mobileRedirectUrl
│   └── OkRuExtractor.kt       # Fetches ok.ru embed page (5 retries), mobile-page fallback, search() + fetchThumbnail()
└── ui/
    ├── Theme.kt               # Dark Material3 theme
    ├── SearchScreen.kt        # NEW: D-pad keyboard (latin/cyrillic), BUSCAR button, results list w/ thumbnails
    ├── DetailScreen.kt        # NEW: video info + REPRODUCIR button (replaces HomeScreen)
    └── PlayerScreen.kt        # ExoPlayer adaptativo (DefaultTrackSelector 15s/25s/25s) + D-pad controls overlay + reanudación de posición + errores amigables
```

## Navigation (all NEW since last tested version)
- ⚠️ **El estado de búsqueda vive en el NavHost** (`SearchScreenState`, creado con `remember` en `OkRuPlayerNavHost`), no dentro de `SearchScreen`, para que resultados/query/conmutador **sobrevivan a la navegación** Detail/Player → atrás (fix 2026-08-29: antes al volver de la reproducción la búsqueda desaparecía).
- App boots into `Screen.Search`
- Search: on-screen keyboard (5 rows, latin ↔ cyrillic toggle via the АБВ/ABC key), D-pad moves the highlight, Select types, the bottom row has ⌫/ESPACIO/ABC, moving down past the last key row focuses the BUSCAR button
- Zones: KEYBOARD → SEARCH (BUSCAR button) → RESULTS; D-pad up/down moves between zones, Select/Enter activates
- Selecting a result → `Screen.Detail(videoId)` → `DetailScreen` runs `extractor.extract()` and shows title/duration/qualities + REPRODUCIR button
- Select on REPRODUCIR → `Screen.Player(metadata, videoId)` (same PlayerScreen as before)
- Back from Player → Detail; Back from Detail → Search
- ⚠️ There is no Back handler on SearchScreen itself (Back exits the app from Search)

## Resources
- `logo ok.png` → app icon (copied to `res/mipmap-hdpi/ic_launcher.png`)
- Manifest uses `@mipmap/ic_launcher` (adaptive icon XML removed)

## Favoritos (vídeos y canales ★, 2026-08-29)
- Tercer modo en el conmutador: **VÍDEOS | CANALES | ★ FAVORITOS**.
- Tanto en VÍDEOS como en CANALES, cada tarjeta tiene un botón **★** a la derecha: `→` lo enfoca, `Select` lo marca/desmarca.
- Se guardan en SharedPreferences `okru_player`: `fav_channels` (JSON de `FavoriteChannel`: id, title, image, totalMovies) y `fav_videos` (JSON de `FavoriteVideo`: id, title, thumbnail, durationMs).
- El modo FAVORITOS lista **vídeos primero y canales después** (índice compartido `favSlot`); `Select` sobre un vídeo abre Detail/Player, sobre un canal abre sus vídeos, y con la ★ enfocada lo desmarca.

## Vídeos vistos / en curso (2026-08-29)
- El reproductor guarda en SharedPreferences (`okru_player`): `pos_<id>` (posición, ya existente) y ahora también `watched_<id> = true` al terminar el vídeo (STATE_ENDED) o al descartar la posición por estar casi al final (`savePosition`).
- En la búsqueda, las tarjetas de vídeo se colorean según el estado:
  - **VISTO** (watched_<id>): borde verde + etiqueta "VISTO" sobre la miniatura + título atenuado.
  - **EN CURSO** (pos_<id> > 0): borde ámbar + etiqueta "EN CURSO" + línea "En curso · <tiempo>".
  - Normal: sin marca.

## Controls (PlayerScreen)
- Button row (bottom center): `-10s`, Play/Pause (main), `+10s`, Calidad (quality)
- The root Box keeps Compose focus at all times and handles every key; buttons are NOT Compose-focusable — the highlight is driven by the `focusedButton` state (manual navigation). This avoids the AnimatedVisibility focus race (buttons inside the enter animation can't take focus; requests fall back to the root)
- D-pad left/right: move the highlight between buttons (seek is via the -10s/+10s buttons)
- D-pad center/enter: activate the highlighted button (play/pause toggle, seek, or cycle quality); on the error screen, **OK reintenta** la reproducción
- D-pad up/down: reset the auto-hide timer
- Back: hides controls first, exits to Detail only when already hidden (antes de salir guarda la posición)
- Any remote key re-shows the controls; controls auto-hide after 4s of playback without interaction
- Quality selector: cicla **Auto** (HLS adaptativo) → 144p → 240p → 360p → 480p → 720p → (…según la ladder extraída); cada cambio reconstruye la MediaSource **conservando la posición**; la calidad actual se muestra junto al tiempo en la barra superior
- PlayerView has `isFocusable = false` so View-level focus can't steal keys from Compose

## Player internals (mejoras tomadas de la app oficial de OK Video — 2026-08-20)
- **Reproducción adaptativa**: `DefaultTrackSelector` + `AdaptiveTrackSelection.Factory` con buffers 15s/25s/25s (igual que la oficial). La opción **"Auto"** usa el manifest HLS (hlsManifestUrl → ondemandHls → mobileRedirectUrl) si existe: ExoPlayer adapta la calidad solo y sin recargar. Si no hay HLS, Auto usa el mejor MP4
- **Reanudación de posición**: se guarda en SharedPreferences (`okru_player`, clave `pos_<videoId>`) cada ~15s durante la reproducción, al pulsar Back y al salir de la pantalla; se restaura en la primera carga. Lógica de la oficial: si queda a **<1s del final (videos <10min) o <10s (resto)** la posición se descarta (video visto). Al terminar (STATE_ENDED) se limpia
- **Errores amigables**: `PlaybackException.errorCode` → mensaje en español (sin conexión / video eliminado / formato no soportado / DRM / timeout / live). La escalada de recuperación es: HLS → MP4 directo → re-extracción (2 intentos) → pantalla de error con **OK para reintentar**

## Current State (2026-08-29 — SEARCH + CHANNELS deployed to TV)
- ✅ **Search rewritten** to use the official OK API `search.global` (replaces fragile m.ok.ru HTML scraping). Verified working on the TV (2026-08-29).
- ✅ **Channels added**: search shows a Canales row; select a channel to list its videos. Deployed 2026-08-29.
- ✅ **Title encoding fixed** (`decodeWithRepair`) so accented titles show correctly.
- ⚠️ **PENDING TEST on TV (2026-08-29, 3ª versión)**: paginación completa de canales (68 vídeos) y título de tarjetas más pequeño (14sp). El arranque es limpio (sin crashes).
- ⚠️ **PENDING TEST (player 2026-08-20)**: calidad "Auto" con HLS (verificar que ya no rebufferea con los buffers 15s/25s/25s) y reanudación de posición. Si el HLS de la embed falla, debe caer a MP4 solo (escalada automática)
- ✅ Compiles cleanly (`assembleDebug` passes on 2026-08-20)
- ❌ **NOT committed to GitHub** — user asked to keep the repo pending until the new flow is verified on the TV. Uncommitted: `MainActivity.kt`, `OkRuExtractor.kt`, `VideoMetadata.kt`, new `SearchScreen.kt` + `DetailScreen.kt`, deleted `HomeScreen.kt`, **player changes in `PlayerScreen.kt` + `VideoMetadata.kt` (2026-08-20)**
- ⚠️ Video extraction still works but depends on ok.ru's mood: embed usually gives 5 qualities (mobile/lowest/low/sd/hd, direct MP4), sometimes empty (falls back to m.ok.ru HLS). On 2026-08-20 the CDN was slow (~30s to start, occasional stalling) — network-side, not app-side
- ✅ Video plays on TV (direct MP4 from embed, or HLS via mobile fallback)
- ✅ Controls auto-hide after 4s of playback; any key re-shows them
- ✅ Back hides controls first, exits only when already hidden
- ✅ D-pad left/right navigates the button row; center activates (play/pause, ±10s, quality)
- ✅ Quality selector cycles **Auto +** 144p/240p/360p/480p/720p keeping the position
- ✅ Progress bar, time display with quality label, loading spinner
- ✅ Auto-recovery on player errors: HLS → MP4 directo → re-extracción (up to 2× with backoff) → friendly Spanish error screen with **OK para reintentar** (ok.ru CDN nodes are flaky: `ConnectException` to vd*.okcdn.ru/ok*-*.vkuser.net)
- ✅ Position resume per video (SharedPreferences) with near-end discard + clear on end
- ✅ App icon set from logo ok.png

## Key Libraries
- AndroidX Media3 1.5.0 (ExoPlayer)
- Compose Material3 + material-icons-extended (HighQuality icon)
- Kotlinx Serialization (JSON)
- OkHttp 4.12.0 (used by OkRuExtractor; player uses DefaultHttpDataSource)
