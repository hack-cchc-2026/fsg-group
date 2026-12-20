# Product

<!-- impeccable:product-schema 1 -->

> Redactado a partir de `PROYECTO.md`, `README.md` y el código del repositorio, sin entrevista previa. Cada dato está marcado como *inferido* y queda pendiente de confirmar por el equipo.

## Platform

web

## Users

- *Inferido:* profesionales de proyectos de construcción e ingeniería que trabajan con planos: responsables de obra, ingenieros, supervisores, personal de terreno y partes interesadas, más el administrador de la plataforma.
- *Inferido:* consultan la última versión de un plano, revisan lo que detectó el análisis y dejan comentarios. Lo hacen desde la oficina técnica en un computador de escritorio; el personal de terreno recibe el PDF por WhatsApp.

## Product Purpose

- *Inferido:* PlanoManager es un repositorio colaborativo de planos de construcción. Organiza obras, carpetas y PDF versionados con permisos por rol, comentarios y favoritos.
- *Inferido:* Hestia IA analiza cada PDF, señala las discrepancias del plano que una persona debe confirmar, muestra las lecturas que el modelo corrigió y responde preguntas citando la zona del plano.
- *Inferido:* el resultado confirmado se exporta a IFC y los hallazgos a BCF.

## Positioning

- *Inferido:* cada hallazgo y cada respuesta de la IA apuntan a una ubicación concreta del plano. Las contradicciones del propio plano nunca se resuelven solas: las confirma una persona.

## Operating Context

- *Inferido:* jerarquía de dos niveles: proyecto (obra) → carpeta (subproyecto) → plano con hasta 5 versiones.
- *Inferido:* diagramas P&ID y planos en PDF de gran formato (A1), listas de válvulas y líneas, cajetín con revisiones.
- *Inferido:* formatos de intercambio BIM: IFC 4.3 y BCF.

## Capabilities and Constraints

- Inicio de sesión por usuario o correo. Las cuentas las crea el administrador; no hay registro público.
- Roles: Administrador, Responsable, Ingeniero, Supervisor, Terreno y Stakeholder. Los permisos se asignan por proyecto o carpeta.
- Crear proyectos y carpetas, subir PDF (hasta 10 GB), nuevas versiones, historial, comparación de dos versiones, descarga, enlace para compartir y envío por WhatsApp.
- Análisis con Hestia IA por versión: lo inicia un editor y consume API. El chat pregunta por una hoja ya analizada.
- Exportación IFC: exige confirmar símbolo e identidad de cada válvula. Las válvulas con discrepancias pendientes quedan fuera.
- Interfaz en español.
- *Sin decidir:* aprobación formal de planos, notificaciones y realidad mixta están fuera del MVP.

## Brand Commitments

- Nombre del producto: PlanoManager (el equipo lo cambió desde PlanHub el 2026-12-19; los identificadores internos del código conservan `planhub`). Nombre del asistente: Hestia IA.
- Referencia visual fijada por el equipo el 2026-12-19: las cinco capturas de `../referencias/` (estilo crema con paneles redondeados, riel de iconos, pestañas tipo carpeta, acento lavanda y turquesa). Sirven como estilo, no como contenido ni marca.

## Evidence on Hand

- Análisis real de un P&ID de una hoja con 151 evidencias ubicadas, 10 hallazgos y 20 correcciones del modelo. Se usa para probar el visor.
- No hay testimonios, métricas de uso ni ilustraciones de marca. No inventarlos.

## Product Principles

1. El plano manda: toda afirmación de la IA se puede ubicar en la hoja.
2. Lo que contradice al plano lo confirma una persona; lo que es un error de lectura lo corrige el modelo y queda a la vista.
3. La última versión vigente siempre es la que se abre primero.
4. Los permisos se respetan en cada acción visible: lo que no puedes hacer no aparece como disponible.

## Accessibility & Inclusion

- *Inferido:* navegación completa con teclado, foco visible y contraste AA en texto. Las marcas sobre el plano se distinguen también por etiqueta, no solo por color.
