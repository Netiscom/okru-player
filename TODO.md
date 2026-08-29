# Tareas pendientes

## ⚠️ URGENTE: probar en la TV (cambios sin verificar — 2026-08-20)
- Búsqueda: escribir término (latino y cirílico), pulsar BUSCAR y ver resultados con miniaturas
- Abrir un resultado → pantalla de detalle (título, duración, calidades)
- Reproducir desde detalle y volver atrás (Player → Detail → Search)
- Verificar que `Accept: */*` + regex `video-search-results` siguen funcionando (ok.ru cambia a menudo)
- Verificar que las miniaturas de iv.okcdn.ru se cargan (Referer + UA)
- ⚠️ No hacer commit/push a GitHub hasta que se verifique todo (cambios pendientes en el repo)

## ⚠️ PENDIENTE: mejoras del reproductor (implementadas 2026-08-20, SIN probar en TV)
- Calidad "Auto": verificar que el HLS ya no rebufferea con los buffers 15s/25s/25s (AdaptiveTrackSelection)
- Si el HLS de la embed falla, debe caer solo a MP4 directo (escalada automática HLS → MP4 → re-extracción)
- Reanudación de posición: reproducir, salir con Back, volver a entrar → debe retomar donde se quedó
- Posición descartada si queda a <1s del final (videos <10min) o <10s; al terminar el video se limpia
- Pantalla de error con "OK para reintentar" (antes solo "Back para volver")
- El ciclo de calidad ahora es Auto → 144p → 240p → 360p → 480p → 720p (…según la ladder extraída)
- APK listo para probar: `app/build/outputs/apk/debug/app-debug.apk`

---

# Lista de mejoras posibles

## Controles y UI
- Barra de progreso interactiva (seek al tocar/deslizar)
- ~~Mostrar selector de calidad (SD/HD/baja)~~ → Hecho: botón de calidad en la fila de controles (cicla Auto/144p/240p/360p/480p/720p, conservando la posición)
- Pantalla de carga con póster de la película
- Modo pantalla completa (ocultar barras del sistema)

## Reproducción
- ~~Recordar posición de reproducción (retomar donde se quedó)~~ → Hecho (2026-08-20): SharedPreferences por video + descarte cerca del final, pendiente de probar en TV
- ~~Reintento automático al fallar la conexión~~ → Hecho (2026-08-20): escalada HLS → MP4 → re-extracción (2 intentos) + errores amigables en español, pendiente de probar en TV
- Cambiar calidad "en caliente" sobre HLS (TrackSelectionOverride) sin recargar la MediaSource
- Temporizador de sueño (apagar tras X minutos)
- Velocidad de reproducción (0.5x, 1x, 1.5x, 2x)
- Soporte para subtítulos (si ok.ru los provee)
- Selección de pista de audio
- Picture-in-Picture (PiP)

## Contenido
- ~~Búsqueda de otros vídeos de ok.ru~~ → Hecho (SearchScreen), pendiente de probar en TV
- Lista de favoritos
- Soporte para más formatos de URL de ok.ru (no solo embed)
- Mostrar info adicional: sinopsis, año, director

## Red y rendimiento
- Caché de vídeo descargado para ver offline
- Mejor manejo de timeouts lentos (mostrar progreso de buffering)
- Precalentar el siguiente segmento del vídeo
