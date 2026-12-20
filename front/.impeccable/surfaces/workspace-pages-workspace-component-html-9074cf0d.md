---
version: 1
slug: "workspace-pages-workspace-component-html-9074cf0d"
primary_target: "src/app/features/workspace/pages/workspace.component.html"
related_targets: ["src/app/features/auth/pages/login.component.ts","src/styles.css"]
---

# Portal PlanoManager: shell, repositorio, visor de planos y Hestia IA

- **Scope:** todo el front autenticado (repositorio de proyectos, carpetas y planos, usuarios, hojas de creación y subida, visor con hallazgos, chat de Hestia, exportación IFC) más el inicio de sesión.
- **Mode:** Operate. El inicio de sesión comparte el mismo mundo.
- **Audience / job:** equipo técnico de obra que abre la última versión de un plano, revisa lo que marcó el análisis, pregunta a Hestia y exporta a IFC.
- **Proof:** el análisis real del P&ID con evidencias ubicadas sobre la hoja.
- **Constraints:** conservar todas las funciones, permisos y textos actuales; español; sin modo oscuro ni controles que no hagan nada; sin marca, logotipo ni ilustraciones de la referencia.
- **Open decisions:** ninguna bloqueante. PRODUCT.md está inferido y pendiente de confirmar.

## Direction contract

- **THESIS:** Un repositorio de planos donde la IA siempre señala el lugar exacto de la hoja; rechaza el panel verde corporativo con barra superior y tabla blanca.
- **OWN-WORLD:** Fondo crema oliva `#e7ead6`, paneles `#f1f3e7` y tarjetas `#fcfcf7` en capas tonales muy redondeadas; controles en píldora; carbón `#333335` para la acción principal y el destino activo del riel; lavanda `#acb0f7` para la pestaña activa y los contadores; turquesa `#4bd4d6` para progreso; borde degradado lavanda a turquesa solo en superficies de IA. Urbanist en todos los textos. Iconos de línea de trazo 1.5.
- **STORY:** El usuario entra a su carpeta, abre el plano, ve qué hay por confirmar, pulsa un hallazgo y el visor lo lleva a esa zona; pregunta a Hestia y la respuesta enlaza al plano; confirma válvulas y exporta IFC.
- **FIRST VIEWPORT:** Riel de iconos circulares a la izquierda, cabecera en píldora con el título de la sección y el usuario, ruta de navegación, tarjeta de la entidad con su ficha, pestañas tipo carpeta con contador y, dentro del panel, buscador en píldora, botón carbón «Nuevo» y filas redondeadas. En el visor, la hoja ocupa el lienzo y el panel lateral lleva las pestañas Hallazgos, Hestia IA e IFC.
- **FORM:** seed: none (pinned) — «me gustaria la pagina se vea asi con ese estilo exacto pero ajustado a mis funcionalidades», con las cinco capturas de `referencias/`.
- **FINISH:** "unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance"
