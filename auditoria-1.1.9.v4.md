# Reina Valera 1960 · Auditoría v4

21 de diciembre de 2026 · Android 1.1.9 (11) · Revisión Git 5b3562b

**Recomendación de publicación — aplazar la distribución.** La firma es válida y pasaron las 25 pruebas existentes seleccionadas. Tres pruebas adicionales reprodujeron problemas al restaurar grabaciones. El más grave permite que borrar una nota deje otra sin su audio.

## 1. Identificación del archivo

| Control | Resultado |
|---|---|
| Archivo | app/release/Reina Valera 1960 v1.1.9.apk |
| Fecha local | 21/12/2026, 18:37:43 |
| Paquete leído con aapt | com.aistudio.reinavalera1960.bible |
| Versión del manifiesto | 1.1.9, código 11 |
| apksigner verify --verbose --print-certs | Verifies, salida 0, firma v2 válida |
| Certificado | Misma huella que en v3 |
| Datos leídos del APK | 66 libros, 1.189 capítulos, 31.103 entradas, ninguna vacía |

**SHA-256 del APK**, comprobado dos veces

    F57FF950C45A87999EFA47A523911039E58277C7A6B7A81DF8E77F4FFED6E15B

**SHA-256 del certificado**

    ee4fa5f9709c5e317f2e3cf5f4ccd6b6674498474b0cf84190a2965bf3f53169

El APK cambió respecto a v3 (huella anterior CB89FD4C…22BCC6BA) manteniendo versión y código. En el código compilado DEX se localizaron los mensajes sobre transferencia de ajustes, audios por reparar y verificación de copia local. Esto aporta evidencia de que se incorporaron cambios de v3. No se cotejó el binario completo con una compilación reproducible ni se verificó Google Play. Identificar cada entrega con su huella para evitar confundir archivos.

## 2. Tres defectos reproducidos

Las rutas parten de app/src/main/java/com/example. VM corresponde a ui/BibleViewModel.kt y Gestor a data/AccountBackupManager.kt. Se usaron cuentas de prueba y respaldos ZIP independientes. Los dos archivos de audio válidos se generaron con FFmpeg y se comprobaron con FFprobe. Son tonos AAC de 440 y 880 Hz, de cuatro segundos cada uno, en contenedor M4A.

### A1 · Alta · Borrar una nota elimina el audio de otra

**Reproducción.** Restaurar dos ZIP en la misma cuenta con el mismo archivo grabacion.m4a de 440 Hz y títulos y fechas diferentes. Comprobar que hay dos notas. Eliminar una y comprobar si existe el archivo de la restante.

**Resultado.** Quedó una fila sin archivo. La comprobación falló con «remaining audio missing». El Gestor reutiliza la ruta si coinciden los bytes (líneas 215–237). VM elimina el archivo sin comprobar otras referencias (886–910).

**Corrección y aceptación.** Asignar una ruta independiente a cada nota o controlar las referencias compartidas antes de eliminar el archivo. Cubrir también las rutas ya compartidas en instalaciones existentes. Repetir la prueba en ambos órdenes, reiniciar y reproducir la nota restante. El último borrado debe liberar el archivo.

### A2 · Alta · Dos grabaciones distintas se clasifican como duplicadas

**Reproducción.** Importar un ZIP con el tono de 440 Hz. Importar otro de 880 Hz con el mismo título, duración de cuatro segundos y marca temporal 1000. Ambos usan el nombre grabacion.m4a.

**Resultado.** Se esperaban dos notas y quedó una. La segunda grabación no se incorporó. VM 1135–1159 identifica las voces por título, duración y fecha. Si el audio existente es legible, puede descartar contenido distinto aunque difiera la huella. El conjunto de claves también se aplica dentro de un mismo ZIP.

**Corrección y aceptación.** Guardar un identificador estable por grabación. Para copias antiguas, comparar el contenido y preservar los conflictos como grabaciones independientes. Reimportar ambos ZIP dos veces debe dejar exactamente dos notas que reproduzcan tonos diferentes. Repetir la prueba con el orden invertido.

### M1 · Media · Un archivo inválido cuenta como audio restaurado

**Reproducción.** Importar en una cuenta vacía un ZIP con metadatos válidos y una entrada grabacion.m4a de tres bytes, 01 02 03.

**Resultado.** Se creó una nota para contenido que no es audio. VM 1141–1158 solo comprueba que el archivo exista y no esté vacío cuando la nota es nueva. La comprobación de pista se limita a ciertas colisiones.

**Corrección y aceptación.** Validar el audio antes de incluirlo en el recuento o copiarlo. Informar por separado los archivos dañados. Probar también una reparación con archivo inválido. Deben conservarse los datos anteriores y restaurarse los demás elementos válidos.

## 3. Seguimiento de la auditoría v3

| Requisito | Resultado de la revisión |
|---|---|
| A1 · Consentimiento | La migración de preferencias se ejecuta al confirmar. Pasaron los casos de aplazamiento, cambio de cuenta y migración de Room. |
| A2 · Recuperar audios ausentes | Pasó la reparación del archivo eliminado y la reimportación. Persisten los tres casos distintos descritos en este informe. |
| M1 · Conteo de la vista previa | Vista previa e importación usan planRestore. Pasó el caso de duplicados internos. Ambas pueden compartir el error de clasificación de A2. |
| M2 · Referencias de notas | La comparación conserva linkedScripture. Pasó el caso con notas iguales y referencias diferentes. |
| M3 · Escritura de la copia local | Se usa AtomicFile y se verifica el contenido. Pasó la prueba de escritura interrumpida mediante failWrite. Falta simular un cierre abrupto en dispositivo. |

## 4. Método y alcance

Se compiló el Kotlin actual con el compilador local y dependencias almacenadas, utilizando recursos y clases generadas disponibles. Se ejecutaron JUnit y Robolectric directamente, sin una compilación limpia de Gradle. Las 25 pruebas de AccountAndBackupTest, AuditFixesViewModelTest y AuditFixesUiTest pasaron. Los tres casos adicionales de RealProbe fallaron en las comprobaciones funcionales descritas. No se instalaron APK ni se modificaron el código fuente o las pruebas permanentes.

Evidencia temporal dentro de build, que puede eliminarse al limpiar el proyecto.

- rv4-test.log contiene el resultado de las 25 pruebas.
- RealProbe.kt y rv4-real.log contienen los tres casos adicionales y sus resultados.
- audit440.m4a y audit880.m4a son los archivos de prueba.

La revisión de los textos bíblicos comprobó estructura y entradas vacías. No certifica fidelidad editorial. Las pruebas de lógica se ejecutaron en un entorno simulado. Antes de publicar, incorporar los tres casos a la batería permanente, corregirlos y comprobar reproducción, borrado y restauración en un dispositivo con el APK final firmado.
