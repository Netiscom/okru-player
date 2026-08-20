# Context: OK.ru Video Player for Android TV

## Project Goal
Build an Android TV app that plays a specific ok.ru video ("Calculo Mortal 2002") using Kotlin + Jetpack Compose + Media3 ExoPlayer.

## Target Video
- URL: `https://ok.ru/video/7616005212807` (Calculo Mortal 2002 / Murder by Numbers)
- Embed URL: `https://ok.ru/videoembed/7616005212807`

## Technical Details

### ok.ru Video Extraction
- HTML uses `&quot;` entities for quotes; metadata JSON is double-escaped with `\"` and `\u0026`
- Video metadata is in `data-options` attribute → `flashvars.metadata` (JSON string with escaped quotes)
- Video URLs are from `vkuser.net` or `okcdn.ru` CDN domains
- CDN requires headers: `Referer: https://ok.ru/`, `Origin: https://ok.ru`, and a Chrome User-Agent
- Extraction flow: fetch embed page → unescape HTML → parse `data-options` → extract `flashvars.metadata` → unescape JSON → parse video entries
- ⚠️ ok.ru is flaky / A-B: sometimes `metadata.videos` is empty (anti-bot change, `security`/`vdsig` in flashvars) and `m.ok.ru` gets rate-limited (empty responses). The extractor retries up to 5× with 2s spacing; when the embed has no videos it falls back to the mobile page (`m.ok.ru/video/<id>` → `data-video.videoSrc` → signed `moviePlaybackRedirect` HLS master playlist). Mobile fallback uses an iPhone UA. Direct MP4 from the embed is preferred (HLS rebuffered too much before)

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
├── MainActivity.kt            # Navigation host (Home → Player), Screen.Player carries VideoMetadata
├── data/
│   ├── VideoMetadata.kt       # Data models: VideoEntry, VideoMetadata, MovieInfo; bestVideoUrl, isHls, qualityLabels, mobileRedirectUrl
│   └── OkRuExtractor.kt       # Fetches ok.ru embed page (5 retries), mobile-page fallback, extracts video URLs
└── ui/
    ├── Theme.kt               # Dark Material3 theme
    ├── HomeScreen.kt          # Landing screen with title, quality info, play button (passes VideoMetadata to player)
    └── PlayerScreen.kt        # ExoPlayer + D-pad controls overlay (manual button navigation + quality selector)
```

## Resources
- `logo ok.png` → app icon (copied to `res/mipmap-hdpi/ic_launcher.png`)
- Manifest uses `@mipmap/ic_launcher` (adaptive icon XML removed)

## Controls (PlayerScreen)
- Button row (bottom center): `-10s`, Play/Pause (main), `+10s`, Calidad (quality)
- The root Box keeps Compose focus at all times and handles every key; buttons are NOT Compose-focusable — the highlight is driven by the `focusedButton` state (manual navigation). This avoids the AnimatedVisibility focus race (buttons inside the enter animation can't take focus; requests fall back to the root)
- D-pad left/right: move the highlight between buttons (seek is via the -10s/+10s buttons)
- D-pad center/enter: activate the highlighted button (play/pause toggle, seek, or cycle quality)
- D-pad up/down: reset the auto-hide timer
- Back: hides controls first, exits to Home only when already hidden
- Any remote key re-shows the controls; controls auto-hide after 4s of playback without interaction
- Quality selector: cycles the embed ladder (144p/240p/360p/480p/720p), rebuilds the MediaSource keeping the playback position; current quality shown next to the time in the top bar; hidden when only the HLS fallback stream exists
- PlayerView has `isFocusable = false` so View-level focus can't steal keys from Compose

## Current State
- ⚠️ Video extraction works but depends on ok.ru's mood: embed usually gives 5 qualities (mobile/lowest/low/sd/hd, direct MP4), sometimes empty (falls back to m.ok.ru HLS). On 2026-08-20 the CDN was slow (~30s to start, occasional stalling) — network-side, not app-side
- ✅ Video plays on TV (direct MP4 from embed, or HLS via mobile fallback)
- ✅ Controls auto-hide after 4s of playback; any key re-shows them
- ✅ Back hides controls first, exits only when already hidden
- ✅ D-pad left/right navigates the button row; center activates (play/pause, ±10s, quality)
- ✅ Quality selector cycles 144p/240p/360p/480p/720p keeping the position
- ✅ Progress bar, time display with quality label, loading spinner
- ✅ Auto-recovery on player errors: on source error the app re-extracts fresh URLs (may hit a different CDN host) and retries up to 2× with backoff before showing the error screen (ok.ru CDN nodes are flaky: `ConnectException` to vd*.okcdn.ru/ok*-*.vkuser.net)
- ✅ App icon set from logo ok.png

## Key Libraries
- AndroidX Media3 1.5.0 (ExoPlayer)
- Compose Material3 + material-icons-extended (HighQuality icon)
- Kotlinx Serialization (JSON)
- OkHttp 4.12.0 (used by OkRuExtractor; player uses DefaultHttpDataSource)
