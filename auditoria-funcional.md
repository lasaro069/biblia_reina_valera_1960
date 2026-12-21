# Auditoría funcional · Reina Valera 1960 para Android

15 de diciembre de 2026 · Revisión 6d102ee · Informe técnico

## Decisión recomendada

Corregir primero la atribución de textos bíblicos. El buscador puede mostrar como Romanos 8:1 un texto de Efesios 2:8. Después, resolver el cierre del plan y la actualización de resultados. Se identificaron cuatro defectos por inspección y dos riesgos que requieren pruebas en Android.

## Evidencia y límites

Se analizaron con Node.js los 66 JSON de libros en app/src/main/assets/biblia, excluyendo index.json y _index.json. Se pudieron leer 1.189 capítulos y 31.103 entradas de texto, sin cadenas vacías tras quitar espacios. Este conteo no acredita la fidelidad de la transcripción ni descarta omisiones o duplicados.

Se revisaron los flujos de búsqueda, lectura, plan, versículo diario y eliminación de audios. Las referencias siguientes parten de app/src/main/java/com/example, con BibleViewModel.kt en ui/. Los pasos son pruebas propuestas para dispositivo. No se ejecutó la interfaz. Gradle no pudo iniciar testDebugUnitTest en modo offline. El wrapper recibió acceso denegado al bloqueo de la distribución y el ejecutable directo falló al cargar native-platform.dll. No hay resultados de pruebas Android.

## 01 · Alta · El buscador atribuye textos a pasajes equivocados

**Evidencia.** BibleViewModel.kt, líneas 479–504. Cuando hay menos de tres coincidencias en toda la Biblia, se agregan textos fijos por similitud de palabras. Salvo la clave «pastor», el código asigna Romanos 8:1 a todos. La deduplicación por referencia también puede ocultar sugerencias distintas.

**Comprobación.** Buscar «graciaxyz» en Toda la Biblia. El recuento local dio cero coincidencias literales. La consulta contiene «gracia», por lo que activa el texto «Porque por gracia sois salvos…». En efesios.json ese texto corresponde a 2:8. En romanos.json, 8:1 empieza con «Ahora, pues, ninguna condenación…». Al abrir el resultado el lector encontrará otro mensaje.

**Corrección y aceptación.** Quitar los textos fijos de las concordancias. Si se conservan sugerencias, separarlas y obtener el texto desde su referencia real. La consulta de prueba debe devolver cero concordancias. Verificar que cada resultado coincida con el texto que abre.

## 02 · Media · El último día nunca queda completado

**Evidencia.** BibleViewModel.kt, líneas 161–177 y MainActivity.kt, 983–994 y 2077–2092. El avance solo persiste un cambio si hay otro día. La interfaz anuncia éxito incluso cuando el índice permanece igual.

**Prueba.** Completar la última lectura, volver al inicio y abrirla de nuevo. El mismo botón vuelve a estar disponible. Reiniciar la app y comprobar el estado.

**Corrección y aceptación.** Guardar el estado de finalización, mostrar «Plan completado» y permitir reiniciarlo explícitamente. Evitar usar el tamaño de la lista como índice. El cierre debe sobrevivir al reinicio y no repetirse.

## 03 · Media · Una búsqueda anterior puede reemplazar la actual

**Riesgo por concurrencia.** MainActivity.kt, 2108–2111 y BibleViewModel.kt, 185–197 y 438–478. Cada cambio lanza una tarea independiente en viewModelScope. Borrar la consulta limpia la lista pero deja tareas pendientes que pueden volver a escribirla. Una tarea también puede apagar el indicador mientras otra sigue activa.

**Prueba.** Retrasar la primera búsqueda en una prueba controlada, escribir «amor», cambiar de ámbito y borrar el campo. Completar la primera tarea al final. Comprobar que la lista quede vacía y el indicador apagado.

**Corrección.** Capturar consulta y ámbito juntos, cancelar la tarea anterior y permitir que solo la solicitud vigente publique resultados y estado. Comprobar cancelación al recorrer libros.

## 04 · Media · Al pulsar una coincidencia se pierde el versículo

**Evidencia.** MainActivity.kt, 2215–2230 y 1899–1902. La tarjeta muestra el número, pero solo transmite libro y capítulo. BibleViewModel.kt, 251–257, deja el versículo en null y el lector carece del destino de desplazamiento.

**Prueba y corrección.** Abrir una coincidencia al final de un capítulo largo desde una sesión nueva. Pasar match.verseNumber como tercer argumento de selectBookAndChapter. El versículo anunciado debe quedar visible sin desplazamiento manual.

## 05 · Media · Borrar una nota puede dejar el audio en disco

**Evidencia.** BibleViewModel.kt, 381–394. Se ignora el valor devuelto por File.delete() y se elimina el registro incluso tras una excepción. Si el archivo persiste, desaparece la opción de gestionarlo desde la lista.

**Prueba y corrección.** Simular que el archivo existe y delete() devuelve false. Conservar la nota y ofrecer reintento. Si el archivo ya falta, permitir limpiar el registro. Verificar también el caso exitoso tanto en almacenamiento como en la base de datos.

## 06 · Baja · El versículo del día puede quedar desactualizado

**Riesgo temporal.** BibleViewModel.kt, 209–220 y MainActivity.kt, 757. El cálculo usa el calendario de Colombia dentro de derivedStateOf sin una fecha observable. El paso de medianoche por sí solo no invalida el valor almacenado.

**Prueba y corrección.** Mantener el mismo ViewModel al cruzar medianoche y volver desde segundo plano. Inyectar un reloj de prueba y verificar la fecha usada en el cálculo, pues dos días pueden elegir el mismo texto. Actualizar la fecha al reanudar y al cambiar el día con la pantalla abierta.

## Criterio de cierre

Antes de publicar, ejecutar las pruebas de los seis casos y conservar evidencia de la versión probada. Aclarar en la interfaz qué cuenta como concordancia y cuándo termina el plan. Priorizar una prueba automática que compare cada referencia mostrada con el JSON correspondiente.
