# Guía de Subida a Google Play Store — Biblia Reina Valera 1960 (v1.1.8)

Todos los archivos de esta carpeta cumplen las especificaciones técnicas y de contenido de **Google Play Console** (PNG de 24 bits sin canal alfa, dimensiones exactas, sin textos promocionales prohibidos y video de 30 s sin barras negras).

---

## 1. Inventario de Archivos Generados

### Capturas de Teléfono (`playstore_assets/phone/`)
Formato: **PNG 24 bits (RGB sin transparencia)** · **1080 × 1920 px** (9:16)

1. `01_inicio_devocional.png` — Pantalla de inicio, Versículo del Día y tarjetas de acceso rápido.
2. `02_lectura_biblica.png` — Lectura bíblica en tema Pergamino (Juan 3:16 destacado).
3. `03_busqueda_avanzada.png` — Buscador avanzado por palabras clave y filtros de Testamento.
4. `04_selector_libros.png` — Selector de libros (Antiguo y Nuevo Testamento).
5. `05_notas_y_citas.png` — Mis Notas, Notas de Voz y Citas Guardadas.
6. `06_temas_y_fuentes.png` — Configuración de tamaño, tipografía y Modo Noche.

### Gráfico de Funciones (`playstore_assets/feature_graphic/`)
Formato: **PNG 24 bits (RGB sin transparencia)** · **1024 × 500 px**

- `feature_graphic_1024x500.png` — Gráfico obligatorio de portada para la ficha de Play Store y el video promocional.

### Capturas de Tablet (`playstore_assets/tablet/`)
Formato: **PNG 24 bits (RGB sin transparencia)** · **1440 × 2560 px** (9:16)

1. `01_tablet_inicio.png`
2. `02_tablet_lectura.png`
3. `03_tablet_busqueda.png`
4. `04_tablet_notas.png`

### Ícono de Alta Resolución (`playstore_assets/icon/`)
Formato: **PNG 24 bits (RGB sin transparencia)** · **512 × 512 px**

- `app_icon_512x512.png`

### Videos Demo Promocionales (`playstore_assets/video/`)
Formato: **MP4 (H.264 `yuv420p`, 30 fps, audio AAC estéreo silencioso)** · **30.0 s**

- `demo_playstore_16x9.mp4` (**1920 × 1080 px**, horizontal 16:9) — **Usar este para YouTube y Play Console** (evita que YouTube lo clasifique como Short y se reproduce sin barras negras).
- `demo_vertical_9x16.mp4` (**1080 × 1920 px**, vertical 9:16) — Versión vertical opcional para redes o Reels/Shorts.

---

## 2. Cómo subir el Video Demo a YouTube

1. Inicia sesión en **YouTube Studio** con la cuenta del proyecto.
2. Sube el archivo `playstore_assets/video/demo_playstore_16x9.mp4`.
3. Configura los siguientes ajustes obligatorios para Google Play Store:
   - **Visibilidad:** **Público** u **Oculto (No listado)** *(nunca Privado)*.
   - **Monetización / Anuncios:** **Desactivada**.
   - **Restricción de edad:** **No** (apto para todo público).
   - **Inserción (Embed):** En *Mostrar más → Licencia y distribución*, deja marcada la casilla **Permitir inserción**.
4. Copia la URL directa del video (ej. `https://www.youtube.com/watch?v=...`).

---

## 3. Cómo cargar todo en Google Play Console

1. Abre **Google Play Console** → selecciona tu app **Biblia Reina Valera 1960**.
2. Ve a **Crecer usuarios → Presencia en la tienda → Ficha de Play Store principal**.
3. Carga cada recurso en su sección correspondiente:
   - **Ícono de la aplicación:** `icon/app_icon_512x512.png`
   - **Gráfico de funciones:** `feature_graphic/feature_graphic_1024x500.png`
   - **Video:** pega el enlace de YouTube del paso anterior.
   - **Capturas de pantalla de teléfono:** sube las 6 imágenes de `phone/` en orden (`01_` a `06_`).
   - **Capturas de pantalla de tablet (7" y 10"):** sube las 4 imágenes de `tablet/` (`01_` a `04_`).
4. Haz clic en **Guardar** y verifica que no aparezcan advertencias de dimensiones, transparencia o enlace inválido.
