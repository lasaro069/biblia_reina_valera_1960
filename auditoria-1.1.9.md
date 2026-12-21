# Reina Valera 1960 · Auditoría de la versión 1.1.9

21 de diciembre de 2026 · Android · Informe de publicación

**Firma válida. Recomiendo aplazar la distribución hasta validar la migración de cuentas y la recuperación de audios.** Los tres riesgos de prioridad alta pueden afectar la propiedad de datos o la recuperación de contenido personal. Los cuatro de prioridad media afectan compatibilidad, claridad y fiabilidad.

## 1. Comprobación directa del APK

| Dato | Evidencia local |
|---|---|
| Archivo | app/release/Reina Valera 1960 v1.1.9.apk |
| Manifiesto y app/build.gradle.kts, líneas 17–18 | 1.1.9, código 11, última versión local encontrada |
| Paquete | com.aistudio.reinavalera1960.bible |
| SDK mínimo y objetivo | 24 y 36 |
| Android Build Tools 36.1.0 | apksigner devolvió Verifies y código de salida 0 |
| Firmantes | 1, certificado con nombre común Luis Antonio Santos |
| Esquemas | v2 válido. v1, v3, v3.1 y v4 no verificados como presentes |

**SHA-256 del certificado**

    ee4fa5f9709c5e317f2e3cf5f4ccd6b6674498474b0cf84190a2965bf3f53169

**SHA-256 del archivo APK**

    27B3F2CEE746CDB2D3E61B6365EEA2B47D171D5AC3FB5C6C3F16E9CF208F5006

La primera huella identifica el certificado. La segunda identifica esta copia exacta y coincidió al inicio y al final de la revisión. Para confirmar continuidad de actualizaciones, comparar el certificado con el de la versión anterior distribuida por el mismo canal. No se dispuso de ese APK de producción ni de la configuración de Play Console. No se encontró un AAB final de publicación identificado como 1.1.9.

Comandos reproducibles desde la raíz con las herramientas de Android en PATH en PowerShell.

    $apk = 'app/release/Reina Valera 1960 v1.1.9.apk'
    aapt dump badging $apk
    apksigner verify --verbose --print-certs $apk
    Get-FileHash $apk -Algorithm SHA256

## 2. Hallazgos y pruebas de aceptación

El análisis funcional corresponde al código local sobre 19e6966 con cambios sin confirmar. La firma no demuestra que ese árbol coincida exactamente con el binario. Las referencias parten de app/src/main/java/com/example. VM designa ui/BibleViewModel.kt y Gestor designa data/AccountBackupManager.kt. Los escenarios siguientes requieren ejecución en Android.

### A1 · Alta · La primera cuenta recibe datos anteriores sin elegir su destino

VM 625–634 y data/BibleDao.kt 72–79. Al activar una cuenta se le asignan todas las notas, grabaciones y citas cuyo propietario está vacío. En un equipo compartido, quien inicia sesión primero podría recibir datos ajenos.

**Prueba y corrección.** Actualizar una instalación con contenido previo e iniciar sesión con otra cuenta. Mostrar cantidades y correo de destino antes de migrar. Permitir aplazar la operación. Verificar que cancelar deje los registros sin asignar y que la aceptación transfiera los tres grupos juntos.

### A2 · Alta · Un respaldo incompleto puede crear notas de voz sin audio

VM 923–930, 954–966 y 1030–1054, Gestor 187–205. Se incluyen los metadatos de todas las voces pero la exportación omite archivos inexistentes. Al importar se construye una ruta alternativa aunque no haya grabación. El contador puede incluir notas que no se pueden escuchar.

**Prueba y corrección.** Exportar dos notas con un solo archivo disponible y restaurar en una instalación limpia. Informar cuál falta, registrar únicamente audios comprobados y verificar la reproducción del recuperado. Evitar anunciar una recuperación completa.

### A3 · Alta · La restauración puede sobrescribir archivos antes de detectar duplicados

Gestor 271–284 y VM 991–1058. El importador escribe en el directorio común usando el nombre del archivo. La comparación de título, duración y fecha llega después. Dos grabaciones distintas con igual nombre pueden terminar apuntando al mismo contenido. Además, los ajustes se aplican antes de terminar las inserciones. Si falla una escritura, la restauración puede quedar parcial.

**Prueba y corrección.** Restaurar dos copias de prueba con audios diferentes de igual nombre y comprobar ambos por reproducción. Repetir la importación y simular un fallo intermedio. Usar archivos temporales, nombres únicos por cuenta, transacción de Room y limpieza en caso de error. Conservar el estado anterior si la operación falla.

### M1 · Media · El formato de respaldo acepta versiones futuras desconocidas

Gestor 119, 261 y 413. Se genera el formato 1 y solo se rechazan versiones inferiores a 1. Una versión posterior podría interpretarse con reglas antiguas.

**Aceptación.** Probar versiones 0, 1 y 2. Admitir únicamente las versiones implementadas y explicar las incompatibilidades antes de cambiar archivos o preferencias.

### M2 · Media · La pantalla no distingue la copia local del ZIP exportado

MainActivity.kt 1923 y 1965–1988, Gestor 162–178 y VM 935–968. La copia automática guarda un JSON con referencias a los audios. El ZIP incorpora los archivos disponibles. Ambas operaciones actualizan la misma fecha presentada como último respaldo local. El usuario puede interpretar que sus grabaciones ya tienen una copia independiente.

**Aceptación.** Mostrar fechas separadas, explicar qué contiene cada copia y señalar si la última operación falló. Exportar un ZIP y comprobar que la fecha de la copia automática permanezca intacta.

### M3 · Media · Restaurar mezcla contenido y reemplaza preferencias sin vista previa

MainActivity.kt 201 y 1988, VM 997–1037. Las notas y citas se combinan con las existentes, mientras el tema, el tamaño de letra, el plan y las lecturas recientes se sustituyen. Una copia antigua puede hacer retroceder el progreso.

**Aceptación.** Importar una copia del día 3 sobre una cuenta en el día 10. Mostrar el cambio antes de aplicarlo y permitir conservar el progreso actual. Cancelar debe dejar intactos los datos.

### M4 · Media · Una búsqueda incompleta puede parecer exhaustiva

VM 1100–1144. Si falla la lectura de un libro, la excepción se registra y se devuelven las coincidencias del resto. El usuario puede confundir resultados parciales con ausencia de coincidencias. No se observaron JSON ilegibles en este APK.

**Aceptación.** Simular un error de lectura en un libro de prueba. Mostrar los libros omitidos y ofrecer reintento sin descartar las coincidencias válidas.

## 3. Controles y seguimiento

Se abrieron directamente los JSON de los 66 libros dentro del APK, excluyendo los dos índices. Se contabilizaron 1.189 capítulos y 31.103 entradas, sin textos vacíos. El conteo no certifica la fidelidad editorial ni descarta duplicados.

La revisión anterior señalaba seis problemas. El código actual incorpora búsqueda sin citas artificiales, cancelación de búsquedas previas, apertura del versículo seleccionado, estado final del plan, gestión de errores al borrar grabaciones y actualización del versículo diario. Son correcciones observadas en el código, pendientes de validación en el APK instalado.

Los seis informes XML existentes en app/build/test-results/testDebugUnitTest registran 22 pruebas, sin fallos, errores ni omisiones. Son resultados previos de depuración. El nuevo intento de testDebugUnitTest sin conexión no produjo una ejecución verificable. No se instaló el APK en un dispositivo.

**Orden de cierre recomendado.** Validar A1–A3 con datos ficticios en una actualización y una instalación limpia. Después comprobar M1–M4, repetir las pruebas automatizadas y ensayar la actualización sobre la versión anterior del mismo canal. Si se genera otro APK, repetir la comprobación de firma y registrar la nueva huella del archivo.
