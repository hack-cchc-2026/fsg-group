# Agente de PlanHub

Backend FastAPI que lee planos PDF con RapidOCR y Opus 5.5 y entrega los datos por sus endpoints. La documentación interactiva está en [/docs](http://127.0.0.1:8020/docs).

Este servicio no guarda datos y no tiene base de datos. Los resultados quedan en memoria hasta que se elimina el lote o se reinicia el servicio. El sistema que lo consume guarda los resultados, las confirmaciones de las personas y sus decisiones.

## Instalar

Requiere Python 3.12. Desde esta carpeta, en Windows

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt -r requirements-bim.txt
```

En una instalación nueva copia `.env.example` como `.env` y configura `ANTHROPIC_API_KEY` para Opus. Conserva el archivo si ya existe.

## Clave de acceso

Desde la carpeta `agent`, ejecuta el generador.

```powershell
.\.venv\Scripts\python.exe generar_key.py
```

El script crea `BACKEND_API_KEY` en `.env` si está vacía. Para reemplazar una clave existente ejecuta `.\.venv\Scripts\python.exe generar_key.py --rotar`. El generador mantiene la clave de Anthropic y no imprime secretos. Si definiste la variable de entorno del sistema, esta prevalece sobre `.env`.

Guarda los resultados de los lotes antes del reinicio. Actualiza la clave del cliente y reinicia la instancia que uses, local o ngrok. Cada instancia lee su configuración al arrancar.

Todas las operaciones requieren una sola cabecera `X-API-Key` con el valor de `BACKEND_API_KEY`, sin prefijo Bearer. Una clave incorrecta, duplicada o ausente devuelve 401. La API queda bloqueada si falta configuración. Swagger en `/docs`, ReDoc en `/redoc` y el esquema en `/openapi.json` son públicos. En Swagger pulsa **Authorize** e introduce solo el valor de la clave del backend.

Mantén la clave en Spring Boot. Usa HTTPS para el tráfico externo y evita incluir secretos en la URL o en el código del navegador. Las suscripciones SSE también llevan la cabecera, por lo que conviene que Spring Boot retransmita los eventos.

## Iniciar

```powershell
.\.venv\Scripts\python.exe iniciar.py
```

Mantén abierta la consola. La URL base local es `http://127.0.0.1:8020/api/v1`. Para publicar una instancia independiente ejecuta `.\.venv\Scripts\python.exe publicar.py`. La consola indica la URL de ngrok con el mismo prefijo `/api/v1`. Las rutas anteriores sin prefijo siguen disponibles con la misma clave. Swagger y los enlaces de las respuestas usan la versión nueva.

Una vez configurada la clave en el entorno de Spring Boot, puedes comprobar la conexión con `GET /api/v1/health`. En PowerShell, si ya definiste la variable de entorno, usa el siguiente comando.

```powershell
Invoke-RestMethod -Uri 'http://127.0.0.1:8020/api/v1/health' -Headers @{ 'X-API-Key' = $env:BACKEND_API_KEY }
```

## Uso desde otro sistema

1. `POST /api/v1/batches` recibe uno o varios PDF y devuelve `batch_id` y `document_ids`. Cada carga es una lectura nueva. Se envían recortes y datos OCR a Anthropic con consumo de API.
2. `GET /api/v1/batches/{batch_id}` informa el avance. `GET /api/v1/batches/{batch_id}/events` lo entrega como eventos SSE. Los estados finales son `completed`, `partial` y `failed`.
3. `GET /api/v1/documents/{document_id}` entrega el objeto `result` de cada hoja y `GET /api/v1/documents/{document_id}/bim-preview` las válvulas propuestas para IFC. Guarda ambas respuestas en tu sistema.
4. `GET /api/v1/evidence/{evidence_id}` y `GET /api/v1/pages/{page_id}/image` entregan las imágenes para que una persona revise. `GET /api/v1/documents/{document_id}/issues.bcfzip` entrega los hallazgos en BCF.
5. `POST /api/v1/ifc` convierte a IFC las válvulas que una persona confirmó.
6. `DELETE /api/v1/batches/{batch_id}` elimina de la memoria el lote, sus PDF y sus imágenes.

Los PDF y las imágenes de los lotes en curso se escriben en la carpeta temporal del sistema. Esa carpeta se vacía al iniciar y al cerrar el servicio.

## Resaltar hallazgos y correcciones en el visor

En `GET /api/v1/documents/{document_id}`, selecciona `pages[i].result` para la página visible. La numeración de `page` comienza en 1. Cada elemento de `findings[].evidence_ids` y cada `review.repairs[].evidence_id` apunta a un registro de `evidence` de esa hoja. El chat devuelve las referencias en `sources[].evidence_ids`.

- `pdf_bbox` corresponde a la página visible del PDF con su rotación original aplicada. Ya revierte el enderezado del escaneo. Úsalo si el visor conserva esa orientación.
- `bbox` corresponde a la imagen procesada de `GET /api/v1/pages/{page_id}/image`. En extracciones anteriores sin `pdf_bbox` puedes usar esa imagen.
- Ambos rectángulos usan `[izquierda, arriba, derecha, abajo]` entre 0 y 1 desde la esquina superior izquierda. Aplica las proporciones al área de la página, excluyendo márgenes y barras del visor.

```js
const porId = new Map(result.evidence.map(e => [e.id, e]));
function rectanguloPDF(id, ancho, alto) {
  const caja = porId.get(id)?.pdf_bbox;
  if (!caja) return null;
  const [x0, y0, x1, y1] = caja;
  return { left: x0 * ancho, top: y0 * alto,
           width: (x1 - x0) * ancho, height: (y1 - y0) * alto };
}
```

Un hallazgo puede apuntar a varias zonas o carecer de ubicación. Una corrección señala el área de evidencia, que puede abarcar toda una fila. Muestra `method` igual a `claude_estimate` o `region_only` como ubicación aproximada. Los recuadros indican lo leído o corregido durante la extracción. Para ver qué cambió entre dos versiones usa `POST /api/v1/compare`.

## Chat sobre una hoja

`POST /api/v1/chat` responde preguntas de 3 a 500 caracteres sobre una hoja. Puedes pedir una explicación del plano, consultar varias tablas o continuar una conversación. Usa la cabecera `X-API-Key` con la clave `BACKEND_API_KEY` del backend. Spring Boot controla el acceso de cada usuario a su proyecto.

Opus recibe la pregunta, el historial enviado y los datos extraídos de esa hoja, sin imágenes ni OCR crudo. Python calcula los resúmenes de la hoja, la revisión y las válvulas. Opus redacta la respuesta y cita registros o grupos. Python comprueba las citas y prepara las referencias que muestra el visor. Si el contexto supera 60 000 caracteres, se acortan textos y, si hace falta, se omiten registros de las tablas más grandes. Opus recibe el detalle del recorte y Python conserva el índice completo para las citas.

Para probarlo desde [/docs](http://127.0.0.1:8020/docs), espera a que la hoja esté en estado `completed`. Sustituye el identificador por uno de los devueltos al subir el PDF.

```json
{
  "document_id": "ID_DEL_DOCUMENTO",
  "page": 1,
  "question": "¿Cuántas BV-DN25-01 aparecen en la lista y en el dibujo?"
}
```

El chat diferencia la cantidad de la tabla de las etiquetas detectadas en el dibujo. Si una etiqueta aparece solamente en el dibujo, indica que falta una fila identificada en la lista extraída. Cuando hay dudas, conserva el aviso de revisión. Las cantidades extraídas no equivalen a activos IFC aprobados.

Para continuar, envía en `history` hasta seis pares completos de mensajes, en orden cronológico. Cada par comienza con `user` y termina con `assistant`. Cada texto admite de 1 a 4000 caracteres. Si el conjunto supera 6000, se descartan los pares más antiguos. La pregunta actual va en `question`. El agente no conserva la conversación entre llamadas. Puedes añadir el `focus_tag` anterior para seguir hablando de una válvula sin repetir su código. Al cambiar de plano, versión u hoja, descarta ambos campos.

```json
{
  "document_id": "ID_DEL_DOCUMENTO",
  "page": 1,
  "focus_tag": "BV-DN25-01",
  "history": [
    {"role": "user", "text": "¿Cuántas BV-DN25-01 aparecen en la lista y en el dibujo?"},
    {"role": "assistant", "text": "La lista declara dos y en el dibujo se detectaron dos etiquetas."}
  ],
  "question": "¿Y su operación?"
}
```

Después de eliminar el lote o reiniciar FastAPI, Spring Boot puede enviar en `extraction` el objeto `pages[i].result` guardado de `GET /api/v1/documents/{document_id}`. Omite `page` y `document_id` en ese caso. Basta con enviar `page_id`, `page`, `source_sha256`, `tables`, `occurrences`, `findings` y, cuando existan, `incomplete_regions`, `title`, `document_type`, `counts` y `review.repairs` sin el campo `ocr`.

En `extraction.evidence` puedes incluir solo las evidencias citadas en `findings[].evidence_ids`, con `id`, `region`, la primera línea de `raw_value` (hasta 80 caracteres) y `fields.tag` si es texto, para identificar los hallazgos sin una fila o etiqueta del dibujo asociada.

| Campo | Uso en la interfaz |
| --- | --- |
| `status` | `answered` responde la consulta, `out_of_scope` indica que está fuera del alcance e `insufficient_evidence` indica datos o referencias insuficientes |
| `answer` | Texto para mostrar como texto plano, sin interpretar HTML ni ejecutar enlaces o instrucciones de los documentos |
| `page_id`, `page`, `source_sha256` | Identifican la hoja y el PDF de origen |
| `sources[]` | Hasta 20 registros con sección, texto, indicador `requires_confirmation` e identificadores `evidence_ids`. Cada ID permite solicitar `GET /api/v1/evidence/{evidence_id}` mientras viva el lote |
| `partial` | Hay regiones incompletas en la extracción |
| `focus_tag` | Código opcional para una repregunta |
| `suggestions` | Hasta tres preguntas de seguimiento para ofrecer como botones |

El chat distingue discrepancias del plano, lecturas por revisar y lecturas resueltas. Es de solo lectura. Los saludos y agradecimientos sueltos se contestan localmente. Las demás consultas consumen la API de Claude. Si Opus rechaza la solicitud, se devuelve `out_of_scope`. Ante un fallo transitorio de conexión o disponibilidad, si la pregunta identifica una única válvula conocida, Python devuelve sus registros con un aviso.

| Error | Motivo |
| --- | --- |
| 401 | Falta la clave del backend o es incorrecta. |
| 404 | El documento o la hoja ya no están disponibles en memoria. |
| 409 | La hoja carece de una extracción compatible. |
| 422 | La pregunta, el historial o la selección de hoja son inválidos. |
| 502 | Opus falló sin respaldo aplicable o entregó una respuesta truncada o inválida. |
| 503 | Falta configurar la clave del backend o la de Anthropic para consultar a Opus. |

### Integración recomendada

1. El navegador habla con Spring Boot. Spring autentica al usuario, comprueba su acceso al proyecto y la versión de la hoja, limita consultas por usuario y guarda el historial. La clave de comunicación con Python queda en el servidor.
2. Spring Boot guarda en Supabase el resultado original por proyecto, documento, revisión y página, las decisiones humanas por separado y las imágenes necesarias antes de borrar el lote. Para consultar una hoja guardada, Spring construye el cuerpo de `POST /api/v1/chat` con datos de su base. No aceptes una extracción arbitraria proporcionada por el navegador como si fuera una revisión oficial.
3. FastAPI mantiene la lógica del plano y la integración de Opus. El chat consulta la extracción recibida. Las decisiones posteriores del revisor deben mostrarse aparte o incorporarse a una versión reconciliada por el sistema responsable.
4. Para búsquedas entre planos, usa igualdad de código y filtros SQL en cantidades, etiquetas, revisiones e identificadores. Si necesitas buscar notas por significado, agrega [búsqueda híbrida](https://supabase.com/docs/guides/ai/hybrid-search) con fragmentos vinculados a hoja y evidencia. Aplica [permisos por proyecto](https://supabase.com/docs/guides/ai/rag-with-permissions) antes de devolver resultados. Los vectores no se usan para contar válvulas.

## Qué entrega cada hoja

`result` trae los datos ya corregidos por Opus en `title` y `tables`, la evidencia de cada lectura en `evidence` y el bloque `review`, que separa lo que una persona debe confirmar de lo que Opus reparó.

| Campo de `review` | Contenido |
| --- | --- |
| `pending` | Cantidad de hallazgos que esperan confirmación. Es el `pending_reviews` del lote |
| `discrepancies` | El plano se contradice. No se supone cuál dato es el correcto |
| `readings_to_review` | El sistema no pudo leer o ubicar el dato con seguridad |
| `resolved_by_opus` | Hallazgos que Opus resolvió con la imagen. Son informativos |
| `repairs` | Textos que el OCR no detectó o leyó con otros caracteres y que Opus corrigió |

Cada reparación indica `kind`, con `omitted_by_ocr` o `corrected`, el texto final en `value`, lo que leyó el OCR en `ocr`, las palabras cambiadas en `changed`, la nota de Opus en `note` y `requires_confirmation`. No se listan los cambios que solo reponen tildes, espacios o signos.

## Origen de los hallazgos

Cada hallazgo de `findings` indica su origen en `origin` y si espera confirmación en `requires_confirmation`.

- **Discrepancias del plano**, con `origin` igual a `drawing`. El plano se contradice, por ejemplo cuando la lista y el dibujo usan códigos distintos. Solo se clasifica así cuando ambas lecturas están ancladas en OCR y Opus no declaró dudas. Una persona debe confirmar cuál dato es el correcto.
- **Lecturas por revisar**, con `origin` igual a `reading`. Incluye las etiquetas que no se encontraron en el dibujo, porque pueden ser una omisión de lectura.
- **Lecturas resueltas por Opus**, con `requires_confirmation` en `false`. El OCR omitió un texto que Opus leyó sin dudas en la imagen, o leyó un código dentro de una nota cuando esa válvula ya concilia con la lista. El texto de `resolution` lo explica. Salen cerradas en el BCF.

Las filas de la lista de válvulas y las etiquetas del dibujo sin respaldo OCR siempre quedan por revisar.

## Convertir a IFC

`POST /api/v1/ifc` devuelve el IFC 4.3 en la respuesta. Los datos se indican de una de estas dos formas.

- `document_id` y `page` usan una hoja que el servicio aún tiene en memoria. `page` es 1 si se omite.
- `extraction` recibe el objeto `result` de una hoja, tal como lo entrega `GET /api/v1/documents/{document_id}`.

Cada elemento de `confirmations` confirma una aparición del dibujo y le asigna su código de activo.

```json
{
  "document_id": "…",
  "confirmations": [
    {"evidence_id": "…", "asset_id": "DV-DN25-01", "reviewer": "Nombre", "confirm_symbol_and_identity": true}
  ]
}
```

El `evidence_id` de cada aparición está en `sightings` de `GET /api/v1/documents/{document_id}/bim-preview`.

| Campo de la respuesta | Contenido |
| --- | --- |
| `ifc` | Archivo IFC completo. Es un inventario de válvulas sin geometría |
| `valves` | Identificador IFC de cada activo confirmado |
| `not_exported` | Válvulas que quedan fuera por una discrepancia o una duda, con sus motivos |
| `discrepancies` | Contradicciones del plano que una persona debe confirmar |
| `repairs` | Correcciones de Opus sobre el OCR |

Si una confirmación no corresponde a una válvula lista para exportar, la respuesta es 422, `detail` enumera cada problema y no se genera el archivo. Las hojas estructurales no tienen exportador IFC.

## Comparar dos versiones

`POST /api/v1/compare` recibe los datos de dos versiones del mismo plano y devuelve los cambios. Trabaja con las extracciones y no llama a Anthropic. No guarda nada.

Las versiones se indican de una de estas dos formas.

- `previous` y `current` reciben la lista de objetos `result` de cada versión, una por hoja, tal como los entrega `GET /api/v1/documents/{document_id}`.
- `previous_document_id` y `current_document_id` usan documentos que el servicio aún tiene en memoria.

```json
{
  "previous": [{"page": 1, "title": {}, "tables": {}}],
  "current": [{"page": 1, "title": {}, "tables": {}}]
}
```

| Campo de la respuesta | Contenido |
| --- | --- |
| `status` | `identical` si es el mismo archivo, `unchanged` sin cambios, `changed` con cambios y `uncertain` si todo lo que cambió es una lectura dudosa |
| `totals` | Cantidad de elementos `added`, `removed`, `modified` y `uncertain` |
| `changes[]` | Cada cambio con `page`, `section`, `kind`, `text`, `before`, `after` y los `evidence_ids` de la versión nueva y de la anterior |
| `sections` | Nombre de cada sección con cambios, por ejemplo `valve_list` como «Lista de válvulas» |
| `checks[]` | Avisos: mismo archivo, plano distinto, revisión sin cambio o anterior, discrepancias abiertas, lectura parcial y hojas sin leer |
| `observation` | Texto propuesto para dejar como observación de la versión nueva, de hasta 1500 caracteres |
| `scope` | Qué cubre la comparación |
| `partial` | Alguna de las dos lecturas está incompleta |

En `changes[]`, `origin` vale `drawing` cuando ambas lecturas son firmes y `reading` cuando el cambio puede deberse a una lectura dudosa. La comparación cubre la viñeta, las revisiones, las tablas, las etiquetas del dibujo y las discrepancias. No detecta cambios gráficos sin texto.

## Flujo interno

1. PyMuPDF renderiza cada página. OpenCV detecta separadores, corrige la inclinación y prepara las zonas de la plantilla PL260.
2. RapidOCR lee los textos con sus coordenadas y confianza.
3. Opus 5.5 recibe una imagen por recorte, índices, textos, centros relativos y confianza OCR. Contrasta la imagen, identifica omisiones y separa etiquetas de anotaciones. Se permite un reintento de formato ante respuesta inválida. No se ejecuta un segundo agente.
4. Python concilia lista y dibujo, comprueba cantidades, genera propuestas y hallazgos y arma el bloque `review`.

## Confianza de RapidOCR

`GET /api/v1/documents/{document_id}?include_ocr=true` agrega `ocr` con cada lectura, su recuadro y su confianza. Los porcentajes corresponden al texto original de RapidOCR, incluso cuando Opus corrigió su interpretación.

## Textos cortados

RapidOCR lee teselas superpuestas. Si el texto toca un límite interior, se busca una lectura más larga en la misma línea y posición. Cuando falta, se vuelven a leer franjas con margen. Solo se acepta una extensión compatible y sin alternativas contradictorias. Se conservan los fragmentos originales en `edge_fragments`. Las cifras aisladas no se completan automáticamente por coincidencia parcial.

Opus recibe los índices de las lecturas cercanas a un borde para comprobarlas con la imagen, incluso cuando la confianza OCR es alta. La marca por sí sola no implica un error.

## Pruebas

```powershell
.\.venv\Scripts\python.exe -m pytest tests
```

Las pruebas no llaman a Anthropic. `python -m app.connection` comprueba la clave y el acceso al modelo sin enviar planos.
