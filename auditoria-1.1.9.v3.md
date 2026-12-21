# Reina Valera 1960 · Auditoría funcional y de firma · v3

21 de diciembre de 2026 · Android · Versión 1.1.9 (11)

**Firma válida. Recomiendo resolver dos riesgos de prioridad alta antes de distribuir esta compilación.** La aplicación puede asignar el historial de lectura a la cuenta equivocada y omitir la recuperación de grabaciones dañadas o ausentes. Además, hay tres hallazgos de prioridad media. El consecutivo v3 identifica este informe. El esquema de firma verificado es APK v2.

## 1. Identificación y firma

Se examinó directamente app/release/Reina Valera 1960 v1.1.9.apk, con fecha local del 21 de diciembre a las 18:16:19. Es el APK de publicación más reciente encontrado en el proyecto.

| Control | Resultado |
|---|---|
| Paquete leído del manifiesto con aapt | com.aistudio.reinavalera1960.bible |
| Manifiesto y output-metadata.json | 1.1.9, código 11, variante release según metadatos |
| apksigner de Android Build Tools 36.1.0 | Verifies, salida 0, un firmante |
| Certificado | Luis Antonio Santos, misma huella que en el informe v2 |
| Esquemas | v2 válido. La herramienta devolvió false para v1, v3, v3.1 y v4 |

**SHA-256 del certificado**

    ee4fa5f9709c5e317f2e3cf5f4ccd6b6674498474b0cf84190a2965bf3f53169

**SHA-256 del APK actual, comprobado dos veces**

    CB89FD4CAAE1B493D6D69DCCFE63E2D8489D3660BADE39F31EEB8C1022BCC6BA

**SHA-256 del APK registrado en el informe v2**

    27B3F2CEE746CDB2D3E61B6365EEA2B47D171D5AC3FB5C6C3F16E9CF208F5006

Los binarios son distintos aunque ambos declaran 1.1.9 (11). Para identificar el APK ensayado, registrar su huella junto al resultado de las pruebas. Si ya se distribuyó el código 11, revisar el consecutivo de publicación antes de generar la siguiente entrega. La comparación acredita continuidad entre las dos revisiones locales. Quedan fuera de la verificación la versión publicada en Google Play y su certificado de distribución.

## 2. Hallazgos priorizados

Las referencias corresponden a app/src/main/java/com/example. VM designa ui/BibleViewModel.kt. Las conclusiones provienen de inspección del código. Los casos de prueba son propuestas para validar en Android.

### A1 · Alta · Aplazar la migración no preserva todo el historial

**Evidencia.** VM 500–509 y 656–671. Al activar una cuenta, se copian las preferencias anteriores, incluidas las lecturas recientes y el avance del plan. Se marca la migración global como realizada antes de preguntar por las notas, voces y citas. Si solo existen preferencias, puede no aparecer ninguna pregunta.

**Impacto.** En un teléfono compartido, la primera cuenta puede recibir el historial de otra persona. Aplazar la migración de notas no revierte esa copia.

**Prueba de cierre.** Actualizar con lecturas y plan guardados. Entrar con la cuenta A, aplazar y entrar con B. Repetir sin notas previas. Exigir una elección de destino para el historial y el plan antes de copiarlos. Marcar la migración únicamente después de confirmar.

### A2 · Alta · El ZIP puede contener el audio perdido y aun así no repararlo

**Evidencia.** VM 1104–1110, 1155–1175 y 1283–1291. Si ya existe una fila con el mismo título, duración y fecha, la restauración omite la grabación sin comprobar que el archivo local exista y sea reproducible. La detección de audios faltantes se centra en el ZIP.

**Impacto.** Una restauración puede finalizar sin advertencias y dejar una nota de voz inutilizable.

**Prueba de cierre.** Exportar una grabación reproducible en un entorno de prueba. Simular que falta el archivo local conservando la fila. Restaurar el ZIP dos veces. Debe quedar una sola nota reproducible y la primera restauración debe indicar que la reparó. Antes de descartar un duplicado, verificar el archivo de destino y recuperar el contenido cuando falte.

### M1 · Media · La vista previa puede prometer más elementos de los que se guardan

**Evidencia.** VM 1095–1110 y 1135–1172, MainActivity.kt 829–834. La vista previa compara cada entrada con la base inicial. La importación descarta también repeticiones internas del ZIP mediante conjuntos actualizados en cada inserción.

**Caso mínimo.** Con una cuenta vacía y dos entradas idénticas, la vista previa cuenta dos y la importación conserva una. Usar una misma lista de operaciones para ambas fases. Mostrar por separado elementos nuevos, omitidos y reparados.

### M2 · Media · Dos notas con referencias distintas pueden tratarse como iguales

**Evidencia.** VM 1096–1098 y 1135–1141, data/UserNote.kt. La comparación usa título, contenido y fecha. Omite linkedScripture, que representa el pasaje asociado.

**Prueba de cierre.** Restaurar dos notas con esos tres valores iguales pero vinculadas respectivamente a Juan 3:16 y Romanos 8:1. Conservar ambas asociaciones y evitar nuevas copias al repetir la importación. Usar un identificador estable o incluir el pasaje en la comparación de respaldos antiguos.

### M3 · Media · Una interrupción puede dejar la copia automática sin archivo principal

**Evidencia.** data/AccountBackupManager.kt 253–261. La app elimina latest_backup.json antes de confirmar el cambio de nombre del temporal. Si falla, escribe directamente en el destino. Una interrupción puede dejar el archivo principal ausente o incompleto, aunque sobreviva el temporal.

**Prueba de cierre.** Simular una interrupción entre eliminación y renombrado y un fallo durante la escritura alternativa. Tras reiniciar, debe existir al menos una copia válida recuperable. Usar sustitución atómica con recuperación de la última copia válida.

## 3. Seguimiento del informe v2

| Caso anterior | Estado observado en el código actual |
|---|---|
| A1 · Asignación automática | Hay confirmación para notas, audios y citas. Persiste la excepción de preferencias descrita en A1. |
| A2 · Audios ausentes del ZIP | Hay avisos y se omiten archivos faltantes. La reparación del destino sigue pendiente en A2. |
| A3 · Sobrescritura | Se incorporaron directorios por cuenta, copia segura, inserción agrupada y limpieza ante errores. Probar interrupciones. |
| M1 · Formato futuro | Se compara la versión con el único formato admitido en AccountBackupManager.kt 346–348. |
| M2 · Fechas ambiguas | La interfaz separa la exportación ZIP y la copia local. MainActivity.kt 2106–2116. |
| M3 · Preferencias | Hay vista previa y opción de aplicar ajustes. MainActivity.kt 806–880. Revisar el conteo indicado en M1. |
| M4 · Búsqueda parcial | La pantalla identifica los libros no leídos. MainActivity.kt 2731–2746. |

## 4. Cobertura y límites

Se analizaron directamente los JSON del APK, excluyendo los dos índices. Se leyeron 66 libros, 1.189 capítulos y 31.103 entradas de texto, sin entradas vacías. El conteo no establece fidelidad editorial.

Los seis XML existentes en app/build/test-results/testDebugUnitTest registran 27 pruebas sin fallos ni errores, anteriores a la generación del APK. No se ejecutó una nueva batería ni se instaló el APK. La revisión funcional corresponde al árbol local con cambios sin confirmar sobre 19e6966. No se verificó mediante compilación reproducible que coincida exactamente con el binario.

Para repetir los controles desde la raíz del proyecto en PowerShell, con Android Build Tools en PATH, ejecutar lo siguiente.

    $apk = 'app/release/Reina Valera 1960 v1.1.9.apk'
    aapt dump badging $apk
    apksigner verify --verbose --print-certs $apk
    Get-FileHash $apk -Algorithm SHA256

**Criterio de salida recomendado.** Ejecutar A1 y A2 primero en una actualización con datos ficticios. Validar después M1–M3 y repetir el proceso con una instalación limpia. Conservar la huella del binario probado y verificar nuevamente la firma si se recompila.
