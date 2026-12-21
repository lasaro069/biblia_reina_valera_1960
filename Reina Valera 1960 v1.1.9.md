# Changelog - Biblia Reina Valera 1960 Devocional

## [1.1.9] - 2026-12-21
### Added
- **Cuentas de Usuario Locales:** Nuevo sistema de registro e inicio de sesión por correo electrónico y contraseña (`AuthDialog`), además de opción de acceso rápido con correo de Google.
- **Pantalla de Perfil y Configuración:** Nueva vista `ProfileAndConfigScreen` para gestionar la cuenta activa, los respaldos y los ajustes de lectura desde un solo lugar.
- **Respaldo y Restauración de Datos:** Exportación e importación completa en archivo `.zip` (`AccountBackupManager`) que incluye notas de texto, notas de voz (archivos `.m4a`), citas guardadas, lecturas recientes, progreso del plan y preferencias de lectura.
- **Respaldo Automático del Sistema:** Actualización de `backup_rules.xml` y `data_extraction_rules.xml` para incluir la base de datos Room, `bible_settings.xml` y archivos locales en respaldo en la nube y transferencia entre dispositivos.
- **Aislamiento de Datos por Cuenta:** Asociación de notas de texto, notas de voz y citas guardadas al correo electrónico del usuario (`ownerEmail`), con preferencias y lecturas recientes independientes por cuenta.
- **Pruebas Unitarias:** Incorporación de `AccountAndBackupTest` para validar autenticación, hashing de contraseñas y flujo de respaldo/restauración.

### Security
- **Hashing Seguro de Contraseñas:** Implementación de `PBKDF2WithHmacSHA256` (60.000 iteraciones con salt aleatorio y comparación en tiempo constante) en `PasswordHasher` para almacenar credenciales sin texto plano.

### Changed
- **Base de Datos Room v2:** Incorporación de la tabla `user_accounts` y columna `ownerEmail` en `user_notes`, `voice_notes` y `saved_quotes`, mediante la migración explícita `MIGRATION_1_2` sin pérdida de datos existentes.
- **Modo Lectura sin Sesión:** Permite consultar la Biblia sin iniciar sesión y solicita autenticación únicamente al guardar o respaldar contenido personal.

---

## [1.1.8] - 2026-08-09
### Security
- **Ofuscación y Reducción de Código:** Activación de R8/ProGuard (`isMinifyEnabled = true` e `isShrinkResources = true`) en la variante `release` para proteger el código fuente frente a ingeniería inversa y optimizar el tamaño de la aplicación.
- **Reglas de Conservación:** Inclusión de reglas ProGuard específicas para preservar las entidades y modelos de datos de Room (`com.example.data.**`).
- **Control de Versiones:** Actualización del archivo `.gitignore` para excluir ejecutables `.apk`, `.aab` y directorios de salida `release/`.

### Fixed & Improved
- **Gestión de Almacenamiento (Notas de Voz):** Al eliminar una nota de voz se elimina automáticamente el archivo físico `.m4a` del almacenamiento local, evitando la acumulación de archivos huérfanos.
- **Estabilidad en Reproducción:** Validación de la existencia física de las grabaciones de voz antes de iniciar la reproducción para prevenir excepciones.
- **Protección de Datos (Room):** Desactivación del borrado destructivo automático (`fallbackToDestructiveMigration`) para garantizar la preservación de notas y citas en actualizaciones de base de datos.
- **Optimización de Memoria:** Restricción a un máximo de 15 entradas en el historial de navegación para prevenir fugas de memoria en uso continuo.

---

## [1.1.7] - 2026-08-09
### Added
- **Navegación Directa:** Ahora puedes pulsar sobre el "Versículo del Día" en el inicio y sobre tus "Citas Guardadas" para ir directamente al pasaje en la Biblia.

### Changed
- **Persistencia de Búsqueda:** El estado de la búsqueda avanzada (consulta y resultados) ahora persiste al navegar, permitiendo ir a un versículo y regresar sin perder los resultados.
- **Texto de Créditos:** Ajustes en la redacción de la información del desarrollador ("prédicas" y "reflexiones").

## [1.1.4] - 2024-05-23
### Fixed
- **Splash Screen:** Corrección del logo estirado en la pantalla de lanzamiento mediante centrado automático.

## [1.1.3] - 2024-05-23
### Added
- **Controles de Audio Manuales:** Botones de Iniciar, Pausar y Reanudar en la grabación de notas de voz.
- **Imagen de Marca:** Integración de nuevo logo oficial y pantalla de lanzamiento (Splash Screen) personalizada.

## [1.1.2] - 2024-05-22
### Added
- **Edición de Notas:** Funcionalidad para editar notas existentes.
- **Visualización de Notas:** Diálogo dedicado para leer notas completas con scroll.
- **Vínculos de Versículos Mejorados:** El sistema ahora permite elegir libro, capítulo y versículo exacto, y se desplaza automáticamente al versículo al abrir la Biblia desde la nota.

## [1.1.1] - 2024-05-21
### Added
- **Versión en Créditos:** Visualización de la versión actual de la App al final de la pantalla de créditos.

## [1.1.0] - 2024-05-21
### Added
- **Navegación Táctil:** Implementación de gestos de deslizamiento (swipe) entre capítulos.
- **Búsqueda Avanzada:** Filtros por Antiguo Testamento, Nuevo Testamento y Libro Actual con contador de concordancias.
- **Persistencia de Ajustes:** La configuración de lectura (fuente, tamaño, tema, negrita) se guarda automáticamente.
- **Selector de Capítulos:** Botón de hamburguesa con navegación rápida entre libros y capítulos.
- **Nuevas Fuentes:** Opciones para cambiar entre Serif, SansSerif y Monospace.
- **Tema Rosa:** Nueva paleta de colores para personalización de lectura.
- **Sección de Créditos:** Pantalla dedicada con información del desarrollador y contacto directo vía WhatsApp.
- **Versículo del Día Dinámico:** Cambio automático cada día a las 07:00 AM (Hora Colombia).
- **Integración de Assets:** La App ahora utiliza archivos JSON locales para todos los libros y versículos.

### Changed
- **Iconografía:** Aumento de tamaño en iconos de navegación y tarjetas de inicio para mejor accesibilidad.
- **Optimización de Rendimiento:** La búsqueda ahora se realiza en hilos secundarios para evitar bloqueos de la App.
- **Temas Visuales:** Ajustes en los colores de los temas Pergamino y Sepia para mayor distinción.

### Fixed
- **XML Syntax:** Corrección de errores de declaración XML en iconos y recursos.
- **Text Formatting:** Limpieza de símbolos de salto de línea `/n` en los textos bíblicos.
- **Gradle Version:** Actualización a Gradle 9.3.1 para compatibilidad de compilación.
- **Typos:** Corrección de errores de redacción en diversos pasajes predefinidos.

---
## [1.0.0] - Versión Inicial
- Lanzamiento base con lectura, notas y temas básicos.
