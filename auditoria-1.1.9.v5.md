# Reina Valera 1960 · Auditoría v5

21 de diciembre de 2026 · Android 1.1.9 (11) · Base Git 5b3562b con cambios locales

**Recomendación — aplazar la publicación.** El APK firmado es idéntico al de v4. Los tres escenarios de esa auditoría pasaron en la compilación de depuración actual. Una prueba nueva demostró que al reparar una nota sin archivo, la app puede atribuirle otra grabación. También se identificó un error de conteo por inspección.

## 1. Firma y correspondencia con el código

| Comprobación | Evidencia |
|---|---|
| Último APK de publicación local | app/release/Reina Valera 1960 v1.1.9.apk |
| Hora local del APK | 18:37:43, anterior a los cambios del ViewModel de las 18:46:14 |
| Manifiesto leído con aapt | com.aistudio.reinavalera1960.bible · 1.1.9 · código 11 |
| apksigner de Android Build Tools 36.1.0 | Verifies · v2 válida · salida 0 |
| Coincidencia con v4 | Mismo archivo y mismo certificado según ambas huellas |

**SHA-256 del APK**, verificado al inicio y al cierre

    F57FF950C45A87999EFA47A523911039E58277C7A6B7A81DF8E77F4FFED6E15B

**SHA-256 del certificado**

    ee4fa5f9709c5e317f2e3cf5f4ccd6b6674498474b0cf84190a2965bf3f53169

**Bloqueo de publicación.** Distribuir este APK entregaría el mismo binario evaluado en v4. Generar una nueva compilación de publicación tras las correcciones, confirmar que cambió la huella del archivo, comprobar nuevamente la firma y ejecutar los casos de audio sobre esa entrega. No se verificó el canal de Google Play.

## 2. Pruebas ejecutadas

| Grupo | Aprobadas | Fallidas |
|---|---:|---:|
| Cuentas, respaldos, lógica e interfaz del proyecto | 28 | 0 |
| Repetición independiente de los tres escenarios de v4 | 3 | 0 |
| Nueva prueba de reparación ambigua | 0 | 1 |
| **Total** | **31** | **1** |

Se ejecutaron JUnit y Robolectric con las clases de depuración locales generadas a las 18:49, posteriores a los cambios revisados. No se hizo una compilación limpia ni se instaló el APK. Las pruebas adicionales emplearon dos M4A de 440 y 880 Hz, confirmados con FFprobe como AAC de cuatro segundos, y una entrada inválida de tres bytes. Se sustituyó el detector multimedia por un validador que reconoce los bytes de los dos archivos de control. Esto comprueba la lógica de restauración. Sigue pendiente probar MediaMetadataRetriever y la reproducción en un dispositivo.

### Seguimiento de v4

- **A1.** Tras restaurar dos notas con el mismo contenido y borrar una, el archivo de la otra permaneció disponible. La app asigna rutas independientes y consulta las referencias anteriores al borrar.
- **A2.** Dos grabaciones válidas con iguales título, duración y fecha, pero contenido diferente, conservaron dos registros cuando ambas estaban disponibles.
- **M1.** La entrada inválida se omitió al restaurar. Este resultado depende del validador de prueba descrito arriba.

## 3. Hallazgos abiertos

Las líneas se refieren a app/src/main/java/com/example/ui/BibleViewModel.kt.

### Alta · Una grabación diferente puede sustituir a la que falta

**Reproducido en la prueba adicional 4.** Restaurar la nota «Primera» con el tono de 440 Hz, duración de cuatro segundos y marca temporal 1000. Conservar el identificador de la nota y simular la pérdida de su archivo. Importar otro respaldo con el tono de 880 Hz y los mismos tres metadatos.

**Resultado observado.** El registro original pasó a apuntar a los bytes de 880 Hz. La aplicación trató la segunda grabación como reparación de la primera. El audio original ya faltaba antes de la prueba. El defecto consiste en asignar una identidad equivocada al audio recuperado.

**Causa.** Las líneas 1153–1163 agrupan los registros dañados por metadatos. Las líneas 1179–1191 toman el primero disponible de ese grupo y la línea 1258 reutiliza su identificador. Si falta el archivo local, no queda una huella de referencia para confirmar la identidad.

**Corrección y aceptación.** Persistir un identificador estable de grabación y su huella en la base y en el ZIP. Si el respaldo antiguo no permite identificar la nota, conservar la entrada pendiente y ofrecer importar por separado o vincular con confirmación. Repetir el caso en ambos órdenes. Solo una coincidencia comprobada debe reparar automáticamente la fila original.

### Media · El resumen puede indicar menos archivos dañados de los omitidos

**Detectado por inspección.** La línea 1200 elimina títulos repetidos mediante distinct(). Las líneas 1370–1371 usan la longitud de esa lista como cantidad de archivos. Dos entradas distintas dañadas con el título «Oración» producirían un aviso de un solo archivo.

**Corrección y aceptación.** Contar las entradas omitidas mediante su identificador o ruta y agrupar títulos solo para mostrar el detalle. Probar un ZIP con dos archivos dañados de nombre distinto e igual título y un tercero válido. La vista previa y el resumen deben señalar dos archivos dañados y una restauración válida.

## 4. Evidencia y cierre

Los registros temporales están en build/rv5-test.log y build/rv5-real.log. El caso adicional quedó en build/V5Probe.kt. Estos archivos pueden desaparecer al limpiar el proyecto. Conviene trasladar el escenario 4 a las pruebas permanentes.

La prioridad es resolver la identificación de grabaciones, corregir el conteo y volver a probar antes de firmar. La auditoría dejó intactos el código fuente, las pruebas permanentes y el APK.
