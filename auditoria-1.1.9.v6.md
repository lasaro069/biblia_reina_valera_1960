# Auditoría v6 · Reina Valera 1960
21 de diciembre de 2026 · Android 1.1.9 (11) · Git 5b3562b con cambios locales
**Aplazar la publicación.** El APK firmado sigue siendo el de v5. Las dos correcciones de esa revisión pasaron en depuración. Una prueba adicional mostró que la aplicación acepta un audio distinto al declarado por el respaldo.
## Resultados de la revisión
**35 de 36 pruebas aprobadas.** Pasaron las 30 pruebas de AccountAndBackupTest, AuditFixesViewModelTest y AuditFixesUiTest. De seis controles independientes pasaron cinco. El fallo se detalla en la página siguiente.
**v1 a v3 · Cobertura parcial.** Se probaron cuentas, consentimiento, aislamiento de datos, respaldos incompletos, nombres repetidos, versión de esquema, preferencias y búsqueda. Queda pendiente comprobar en dispositivo la recuperación tras una interrupción.
**v4 · Tres controles aprobados.** Borrar una nota conserva el audio de la otra. Grabaciones diferentes con iguales metadatos permanecen separadas. La importación omite la entrada que el validador identifica como inválida.
**v5 · Identidad corregida.** Tras perder el archivo de una nota, importar el otro tono con idénticos título, duración y fecha dejó intacta la identidad original. Se probaron ambos órdenes con archivos de 440 y 880 Hz. BibleViewModel.kt, líneas 1215–1222, exige coincidencia con la huella local para reparar.
**v5 · Conteo corregido.** La vista previa y el resumen contaron dos archivos dañados titulados «Oración» y una importación válida. Solo se agrupan los títulos del detalle.
## Evidencia del APK
**Firma v2 válida** con apksigner 36.1.0. aapt confirmó com.aistudio.reinavalera1960.bible, versión 1.1.9, código 11. El APK de app/release data de las 18:37 y las clases de depuración de las 19:10. La huella del binario coincide con v5.
SHA-256 del APK
    F57FF950C45A87999EFA47A523911039E58277C7A6B7A81DF8E77F4FFED6E15B
SHA-256 del certificado
    ee4fa5f9709c5e317f2e3cf5f4ccd6b6674498474b0cf84190a2965bf3f53169
**Contenido bíblico.** Los 68 JSON locales coinciden byte por byte con el APK. Se leyeron 66 libros, 1.189 capítulos y 31.103 entradas de texto sin cadenas vacías. Se verificó la estructura, sin cotejo editorial externo.
---
# Hallazgos y cierre
## Alta · El audio difiere de la huella declarada
**Reproducción.** En una cuenta de prueba sin grabaciones, importar un ZIP de esquema 1 cuyo backup.json declara en audioSha256 la huella del archivo de 440 Hz. Incluir en audio/grabacion.m4a el archivo válido de 880 Hz. La prueba hashMismatch encontró una fila guardada cuando esperaba cero.
**Impacto.** Se puede asociar una grabación equivocada al título y la fecha del respaldo. El caso afecta a una importación nueva. La prueba de reparación de la fila antigua sí pasó.
**Causa.** AccountBackupManager.kt lee la huella en las líneas 530–536. BibleViewModel.kt calcula la de los bytes en la línea 1204 y la usa para duplicados y reparaciones sin compararla con la declarada en el ZIP. Al exportar, las líneas 1039–1050 pueden reutilizar una huella guardada aunque el archivo haya cambiado.
**Criterio de cierre.** Comparar la huella declarada con los bytes antes de planificar la importación. Ante una discrepancia, omitir esa entrada, advertir en la vista previa y el resumen y conservar los demás audios válidos. Probar huella correcta, discrepante y ausente en respaldos antiguos. Verificar también los bytes al exportar.
## Media · Consumo de recursos al importar
**Por inspección.** AccountBackupManager.kt, líneas 329 y 341, copia el JSON a memoria y los audios a disco sin límites explícitos de tamaño descomprimido. Una copia grande podría agotar memoria o espacio. No se provocó agotamiento de recursos. Limitar las entradas, el tamaño individual y el total. Probar cancelación y limpieza de temporales.
## Verificaciones pendientes
**Compilación.** Gradle no pudo abrir el bloqueo de su caché y el reintento con caché local no conectó con el proceso de Gradle. Quedan pendientes Lint, compilación limpia y generación de un APK firmado actualizado. Verificar su nueva huella y continuidad del certificado.
**Dispositivo.** JUnit y Robolectric usaron clases de depuración locales y un validador de control para los tonos. Probar en Android la migración de Room 2 a 3 con datos existentes, el detector multimedia real, la reproducción y la restauración sobre el nuevo APK.
**Evidencia local.** build/V6Probe.kt, build/rv6-test.log, build/rv6-real.log, build/rv6-gradle.log y build/rv6-retry.log son temporales. Incorporar el caso hashMismatch a las pruebas permanentes antes de limpiar build.
