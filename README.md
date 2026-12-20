# FSG GROUP

Repositorio del equipo **FSG GROUP** en el Hack 2026 CChC (18 al 20 de diciembre de 2026).

**Track:** Agentes para el desarrollo del proyecto

## El proyecto

**PlanoManager** es un repositorio colaborativo de planos de construcción con un agente, **Hestia IA**, que lee cada plano y deja sus datos listos para revisar y para llevar a BIM.

- **Ordena los planos.** Obras, carpetas y PDF versionados, con permisos por rol, comentarios y favoritos.
- **Lee cada hoja.** Extrae la viñeta, las revisiones, las notas y las tablas, como la lista de válvulas de un diagrama de tuberías e instrumentación (P&ID).
- **Separa lo que una persona debe confirmar.** Señala los puntos donde el propio plano se contradice, por ejemplo cuando la lista de válvulas y el dibujo no coinciden.
- **Revisa cada versión nueva.** Antes de publicarla la compara con la versión vigente y propone una observación con los cambios.
- **Responde preguntas.** El chat contesta con los datos de la hoja y el visor muestra la zona del plano que respalda la respuesta.
- **Entrega BIM.** Las válvulas confirmadas salen en IFC 4.3 y los hallazgos en BCF.

Cada dato conserva la página y la zona de la hoja de donde salió, de modo que cualquiera puede comprobarlo sobre el plano original.

En el código y en parte de la documentación el producto conserva su nombre anterior, PlanHub.

## El problema

En una obra circulan muchas versiones del mismo plano. Saber cuál es la vigente y qué cambió entre una y otra depende de que alguien las compare a ojo.

Con los datos ocurre algo parecido. Hoy el inventario de un P&ID se levanta a mano: alguien imprime el plano, resalta cada válvula con un color por tipo y diámetro, y las cuenta. Ese trabajo es lento y falla. En los planos de muestra del equipo, la copia resaltada a mano tenía colores mal asignados, y la lista de válvulas y el dibujo del mismo plano diferían en varios puntos.

Automatizarlo tiene dos dificultades:

- **Los planos no traen texto extraíble.** Los PDF exportados desde AutoCAD dibujan las letras como trazos, y las copias escaneadas son una imagen. Todo debe leerse con OCR.
- **Un error de lectura y un error del plano se parecen.** Si la lista dice un código y el dibujo otro, puede ser una mala lectura o una contradicción real del documento. Lo primero se puede corregir solo. Lo segundo lo decide una persona.

## Arquitectura

```mermaid
flowchart LR
    U["Portal<br/>Angular"] -->|REST| C["Core<br/>Spring Boot"]
    C -->|JDBC| P[("PostgreSQL de Supabase<br/>o H2 local")]
    C -->|Archivos privados| S["Supabase Storage<br/>o disco local"]
    C -->|"REST con X-API-Key"| A["Agente<br/>FastAPI"]
    A --> O["RapidOCR"]
    A --> M["Claude Opus 5.5"]
    C -.->|PDF| W["WhatsApp Business"]
```

| Componente | Carpeta | Tecnología | Responsabilidad |
| --- | --- | --- | --- |
| Portal | [`front/`](front) | Angular 22 y TypeScript | Repositorio, visor con hallazgos, chat, revisión de versiones y exportación IFC |
| Core | [`back/`](back) | Java 21 y Spring Boot 4.2 | Usuarios, permisos, versiones y archivo de los análisis. Es la única puerta al agente |
| Agente | [`agent/`](agent) | Python 3.12, FastAPI, PyMuPDF, OpenCV, RapidOCR, Claude Opus 5.5 e IfcOpenShell | Lectura del plano, conciliación, comparación de versiones, chat, IFC y BCF |
| Datos | [`supabase/`](supabase) | Supabase PostgreSQL, Auth y Storage | Migraciones SQL. La prueba local usa H2 y disco |

El agente no guarda datos. Procesa en memoria y el core archiva los resultados y las decisiones de las personas. El navegador nunca habla con el agente ni con Anthropic.

## Cómo lee Hestia un plano

```mermaid
flowchart TD
    A["PDF de uno o varios planos"] --> B["Preparar la hoja<br/>PyMuPDF y OpenCV"]
    B --> C["Leer el texto con sus coordenadas<br/>RapidOCR"]
    C --> D["Interpretar cada recorte y reparar el OCR<br/>Claude Opus 5.5"]
    D --> E["Conciliar lista y dibujo, contar y validar<br/>Python"]
    E --> F["Datos, evidencias, discrepancias<br/>y reparaciones"]
    F --> G["Una persona confirma<br/>en el portal"]
    G --> H["Válvulas confirmadas en IFC 4.3"]
```

1. **Preparar la hoja.** Se renderiza cada página, se corrige la rotación y la inclinación, y se ubican las zonas del plano.
2. **Leer.** RapidOCR lee el texto en teselas superpuestas y registra la posición y la confianza de cada lectura.
3. **Interpretar.** Claude Opus 5.5 recibe cada recorte junto con las lecturas del OCR. Corrige lo que el OCR leyó mal, agrega lo que omitió y declara sus dudas.
4. **Conciliar.** Python compara la lista de válvulas con las etiquetas del dibujo, comprueba las cantidades y genera los hallazgos.
5. **Confirmar.** Una persona revisa los hallazgos en el visor y confirma cada válvula.
6. **Exportar.** Las válvulas confirmadas se convierten a IFC. Los hallazgos también se entregan en BCF.

## Revisión de una versión nueva

1. El editor sube el PDF y lo envía a revisión. Todavía no es una versión del plano.
2. Hestia lo lee como cualquier otro plano.
3. El agente compara los datos de la versión vigente con los del PDF nuevo: viñeta, revisiones, tablas, etiquetas del dibujo y discrepancias. Avisa además si es el mismo archivo, si parece otro plano o si la revisión de la viñeta no cambió. Este paso no llama al modelo.
4. El editor ajusta la observación propuesta y confirma, o descarta el PDF. Al confirmar se crea la versión, hereda el análisis ya hecho y la observación queda como comentario.

## Decisiones de diseño

- **Cada herramienta hace lo que hace bien.** Las coordenadas vienen del OCR, los conteos los hace Python y el modelo interpreta. Así las cantidades son exactas y cada dato se puede ubicar en la hoja.
- **Las discrepancias del plano nunca se resuelven solas.** Cada hallazgo indica si es una contradicción del plano o una lectura dudosa. Las reparaciones de Opus sobre el OCR quedan registradas con lo que leyó el OCR y lo que dejó Opus.
- **Nada llega al IFC sin confirmación humana.** Una válvula con una discrepancia o una duda queda fuera del archivo, y la respuesta explica el motivo.
- **Una versión no se publica a ciegas.** La comparación ocurre antes de confirmar la subida, cuando todavía se puede descartar el archivo.
- **Las claves quedan en el servidor.** El core aplica los permisos de cada usuario antes de consultar al agente.

## Probarlo

En Windows, con Python 3.12 instalado y desde la raíz del repositorio:

```powershell
.\compilar.cmd -Preparar
Copy-Item agent\.env.example agent\.env
.\agent\.venv\Scripts\python.exe .\agent\generar_key.py
.\probar-local.cmd
```

1. `compilar.cmd -Preparar` descarga JDK 21, Maven y Node en `.tools`, instala las dependencias, ejecuta las pruebas y compila los tres componentes. Necesita Internet la primera vez.
2. Antes de iniciar, escribe tu clave de Anthropic en `ANTHROPIC_API_KEY` dentro de `agent\.env`.
3. `probar-local.cmd` inicia el portal, el core y el agente con una base H2 local y los PDF en disco. No usa Supabase: sirve para probar sin acceso al proyecto del equipo.

El portal queda en `http://127.0.0.1:4200`. El usuario es `adminlocal` y la contraseña se genera en `back\data\adminlocal.txt`. Mantén la consola abierta. Ctrl+C cierra los tres servicios.

Analizar un plano y preguntar en el chat consumen la API de Anthropic. Las pruebas automáticas no la llaman.

### Con Supabase

```powershell
.\iniciar.cmd
```

Inicia los mismos tres servicios con los datos, las cuentas y los PDF en Supabase. No crea ninguna base local.

- Lee `SUPABASE_URL`, `SUPABASE_PUBLISHABLE_KEY`, `SUPABASE_SECRET_KEY`, `DATABASE_URL`, `DATABASE_USERNAME` y `DATABASE_PASSWORD` de `back\.env.local`. Si falta alguno, se detiene y dice cuál.
- Exige que todas las migraciones de `supabase/migrations` estén aplicadas. Si falta una tabla, el core no arranca y el mensaje la nombra.
- La sesión se inicia con una cuenta de PlanoManager creada en Supabase. La cuenta `adminlocal` existe solo en la prueba con H2.
- Si `back\.env.local` trae `WHATSAPP_PHONE_NUMBER_ID` y `WHATSAPP_ACCESS_TOKEN`, también activa el envío por WhatsApp Business. Al terminar el inicio indica si quedó configurado.

El core usa el perfil `supabase` cuando no se elige otro. H2 arranca solo si se pide, como hace `probar-local.cmd`.

| Comando | Uso |
| --- | --- |
| `.\iniciar.cmd` | Inicia todo con Supabase. Acepta `-Compilar` y `-ValidarAgente` |
| `.\probar-local.cmd` | Inicia todo con H2 y disco local. Compila antes si falta algún artefacto |
| `.\probar-local.cmd -Compilar` | Vuelve a compilar y probar, y luego inicia |
| `.\probar-local.cmd -ValidarAgente` | Repite las pruebas del agente e inicia sin recompilar Java ni Angular |
| `.\compilar.cmd` | Compila y prueba sin iniciar |

La [guía técnica](GUIA-TECNICA.md) detalla las variables, las migraciones y la API del core.

## API del agente

Todas las rutas van bajo `/api/v1` y piden la cabecera `X-API-Key`.

| Método y ruta | Función |
| --- | --- |
| `POST /batches` | Subir uno o varios PDF |
| `GET /batches/{id}` y `/batches/{id}/events` | Avance del lote, también como eventos SSE |
| `GET /documents/{id}` | Datos de cada hoja, con discrepancias y reparaciones |
| `GET /documents/{id}/bim-preview` | Válvulas propuestas para el IFC |
| `GET /evidence/{id}` | Recorte de la hoja con la zona resaltada |
| `GET /documents/{id}/issues.bcfzip` | Hallazgos en formato BCF |
| `POST /compare` | Cambios entre dos versiones de un plano |
| `POST /chat` | Preguntas sobre los datos de una hoja |
| `POST /ifc` | Convertir a IFC las válvulas confirmadas |
| `DELETE /batches/{id}` | Eliminar el lote de la memoria |

La [guía del agente](agent/README.md) detalla cada respuesta.

## Estado y límites

Es un prototipo construido durante el hackathon.

- La lectura está ajustada a la plantilla de planos de la muestra. Otros formatos de hoja requieren adaptar las zonas.
- El IFC es un inventario de válvulas sin geometría, y solo se genera para hojas P&ID.
- Las válvulas se cuentan por su etiqueta. No se reconocen símbolos sin etiqueta.
- La comparación de versiones trabaja con el texto extraído. No detecta cambios gráficos sin texto. Tiene pruebas automáticas en el agente y en el core, y falta validarla de punta a punta con planos reales.
- No se cruzan datos entre planos distintos.
- El envío por WhatsApp Business está implementado y falta probarlo con credenciales de Meta.
- El perfil Supabase exige aplicar antes todas las migraciones de `supabase/migrations`.

## Datos y confidencialidad

- Este repositorio no incluye planos, claves de acceso ni los identificadores del proyecto Supabase del equipo.
- Para leer un plano, el agente envía recortes de la hoja y el texto del OCR a la API de Claude. Las preguntas del chat viajan a esa API junto con el historial enviado y los datos extraídos de la hoja, sin imágenes ni OCR crudo. Los saludos y agradecimientos sueltos se responden localmente.

## Documentación

- [GUIA-TECNICA.md](GUIA-TECNICA.md): instalación, configuración, API del core y operación de Hestia.
- [PROYECTO.md](PROYECTO.md): alcance, roles y permisos, y modelo de datos.
- [agent/README.md](agent/README.md): API del agente y formato de cada respuesta.
- [supabase/README.md](supabase/README.md): configuración de Supabase.
- [Informacion/arquitectura_planos.pdf](Informacion/arquitectura_planos.pdf): arquitectura preliminar del equipo.

## Licencias de terceros

- Tipografía [Urbanist](https://github.com/coreyhu/Urbanist), con licencia SIL Open Font License 1.1. El texto está en [front/licencias/Urbanist-OFL.txt](front/licencias/Urbanist-OFL.txt).
- Iconos de [Lucide](https://lucide.dev), con licencia ISC. El texto está en [front/licencias/Lucide-ISC.txt](front/licencias/Lucide-ISC.txt).
