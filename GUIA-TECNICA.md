# Guía técnica de PlanoManager

Instalación, configuración, API y operación. El [README](README.md) presenta el proyecto. En el código y en esta guía el producto conserva su nombre anterior, PlanHub.

PlanHub es un repositorio colaborativo de planos de construcción con proyectos, carpetas, PDF versionados, permisos por rol, comentarios, favoritos e integración con Hestia IA.

**Frontend:** Angular 22.3 · **Backend Core:** Java 21 y Spring Boot 4.2 · **Datos:** Supabase PostgreSQL, Auth y Storage.

Consulta [PROYECTO.md](PROYECTO.md) para conocer la arquitectura, el modelo de datos, las funcionalidades y la matriz de permisos. La referencia original es [arquitectura_planos.pdf](Informacion/arquitectura_planos.pdf).

**Inicio con Supabase en Windows.** Desde la raíz de esta copia ejecuta `.\iniciar.cmd`. Inicia el agente, el core con el perfil `supabase` y el portal en http://127.0.0.1:4200. Lee `SUPABASE_URL`, `SUPABASE_PUBLISHABLE_KEY`, `SUPABASE_SECRET_KEY`, `DATABASE_URL`, `DATABASE_USERNAME` y `DATABASE_PASSWORD` de `back/.env.local`. Si falta alguna, se detiene y la nombra. Los datos, las cuentas y los PDF quedan en Supabase y no se crea ninguna base local. Se entra con una cuenta de PlanoManager creada en Supabase. Acepta `-Compilar` y `-ValidarAgente`, igual que el lanzador de prueba.

**Prueba local en Windows, sin Supabase.** Desde la raíz de esta copia ejecuta `.\probar-local.cmd -Compilar`. Necesita Internet para obtener las herramientas y dependencias la primera vez. El script compila y prueba el agente Python y el backend Java, construye Angular e inicia los tres servicios con H2 local. No modifica Supabase. El acceso es en http://127.0.0.1:4200 con el usuario `adminlocal` y la contraseña generada en `back/data/adminlocal.txt`. Mantén la consola abierta. Ctrl+C cierra los procesos.

Para compilar sin arrancar, usa `.\compilar.cmd -Preparar`. Las herramientas faltantes se descargan y verifican en `.tools`. Los artefactos quedan en `back/target` y `front/dist/planhub`. El lanzador local usa el agente de `agent/` en `127.0.0.1:8020` y Spring Boot en `127.0.0.1:8080`. Evita iniciar una segunda instancia en esos puertos. La consola se mantiene abierta y los registros se escriben en `back/data`.

En un clon nuevo instala Python 3.12 y ejecuta `.\compilar.cmd -Preparar`. Luego configura `agent/.env` a partir de `agent/.env.example` y ejecuta `.\agent\.venv\Scripts\python.exe .\agent\generar_key.py`. Para procesar planos necesitas `ANTHROPIC_API_KEY` en el archivo del agente. Los dos lanzadores toman la clave del backend de ese archivo. El perfil Supabase usa `back/.env.local` y requiere todas las migraciones del apartado 3.

El core usa el perfil `supabase` cuando no se elige ninguno. H2 solo arranca si se pide el perfil `local`, que es lo que hace `probar-local.cmd`. Así un inicio sin configurar falla al conectar en vez de crear otra base en `back/data`.

| Carpeta | Contenido |
| --- | --- |
| `agent/` | FastAPI, OpenCV, RapidOCR, Opus, chat y conversión IFC/BCF |
| `back/` | Spring Boot, versiones de planos, permisos y persistencia |
| `front/` | Angular, visor y Hestia |
| `supabase/` | Migraciones SQL |



Si el JAR y Angular ya se compilaron, ejecuta `.\probar-local.cmd -ValidarAgente` para repetir las pruebas de Python e iniciar los servicios sin reconstruir Java y Angular. Cada ejecución guarda el informe completo en `agent/data/validacion-*/resultado.log` y los casos en `pruebas.xml`. Para ejecutar solo las pruebas desde la raíz usa `.\agent\.venv\Scripts\python.exe -X utf8 agent\validar.py`.

## 1. Requisitos

- Python 3.12 para el agente.

- JDK 21.
- Maven 3.9+ (también sirve Maven incluido en IntelliJ IDEA).
- Node.js 22.22.3+ de la rama 22, 24.15+ de la rama 24 o Node.js 26.
- npm.
- Acceso autorizado al proyecto compartido ProyectHub de Supabase para ejecutar el backend.

Comprueba las herramientas en PowerShell:

```powershell
java -version
mvn -version
node -v
npm.cmd -v
```

## 2. Arranque con Supabase (Windows)

Para iniciar los tres servicios en un paso usa `.\iniciar.cmd` desde la raíz. Los pasos siguientes inician cada servicio por separado.

### Backend

Desde la raíz de PlanHub:

```powershell
cd back
.\start-supabase.cmd
```

El script carga la configuración de `.env.example` y `.env.local`, detecta Java y Maven, activa el perfil Spring `supabase` y solicita las variables obligatorias que todavía falten. En el entorno compartido, normalmente solo tendrás que introducir la contraseña de PostgreSQL y la Secret Key de Supabase.

El backend escucha en `http://localhost:8080`. Comprueba que los logs indiquen el perfil `supabase`, conexión PostgreSQL mediante Hikari y el inicio de `PlanHubApplication`.

### Frontend

Abre otra terminal desde la raíz del proyecto:

```powershell
cd front
npm.cmd install
npm.cmd start
```

Abre [http://localhost:4200](http://localhost:4200). Inicia sesión con tu usuario de PlanHub.

El proxy de Angular, configurado en `front/angular.json` y `front/proxy.conf.json`, reenvía `/api` al backend en el puerto 8080. Funciona tanto con `npm.cmd start` como con `ng serve`.

### Configuración local

Si quieres conservar tus variables entre ejecuciones, copia `.env.example` a `.env.local` dentro de `back` y completa los campos que falten. El archivo `.env.local` está excluido de Git.

| Variable | Valor o procedencia |
|---|---|
| `SUPABASE_URL` | URL del proyecto ProyectHub, con formato `https://TU-REF.supabase.co`, configurada en `.env.example` |
| `SUPABASE_PUBLISHABLE_KEY` | Publishable key del proyecto ProyectHub, configurada en `.env.example` |
| `SUPABASE_SECRET_KEY` | Secret key del proyecto, disponible en Supabase → Project Settings → API Keys |
| `SUPABASE_BUCKET` | `plans` |
| `DATABASE_URL` | URL JDBC PostgreSQL del Session pooler, configurada en `.env.example` |
| `DATABASE_USERNAME` | Usuario PostgreSQL del Session pooler, configurado en `.env.example` |
| `DATABASE_PASSWORD` | Contraseña PostgreSQL de ProyectHub |
| `PLANOS_API_URL` | Base del agente con sufijo /api/v1 |
| `PLANOS_API_KEY` | Clave privada de Spring para el agente, equivalente a BACKEND_API_KEY |

La contraseña de base de datos y la Secret Key se entregan a los desarrolladores autorizados por un canal seguro. Las claves privilegiadas se utilizan en el backend.

En la copia pública del repositorio, `back/.env.example` no incluye la URL, la publishable key ni la conexión del proyecto Supabase del equipo. Pídelas al equipo y complétalas en `back/.env.local`.

Para comprobar la configuración sin levantar Spring Boot:

```powershell
cd back
.\start-supabase.cmd -CheckOnly
```

## 3. Migraciones de Supabase

El entorno compartido utiliza el proyecto **ProyectHub**. Si preparas una base nueva, aplica las migraciones en orden desde **SQL Editor → New query → Run**.

| Migración | Propósito |
|---|---|
| [20261219000100_planhub_core.sql](supabase/migrations/20261219000100_planhub_core.sql) | Esquema inicial, restricciones de roles y bucket privado |
| [20261219000200_user_crud.sql](supabase/migrations/20261219000200_user_crud.sql) | Eliminación coordinada de la identidad y perfil de usuarios |
| [20261219000300_document_repository.sql](supabase/migrations/20261219000300_document_repository.sql) | Eliminación lógica de planos |
| [20261219000400_large_pdf_dwg.sql](supabase/migrations/20261219000400_large_pdf_dwg.sql) | Formato del plano y límite de aplicación de 10 GB |
| [20261219000500_project_deletion.sql](supabase/migrations/20261219000500_project_deletion.sql) | Eliminación lógica de proyectos y carpetas |
| [20261219000600_user_role.sql](supabase/migrations/20261219000600_user_role.sql) | Rol global de cada cuenta |
| [20261219000700_whatsapp_phone.sql](supabase/migrations/20261219000700_whatsapp_phone.sql) | Teléfono de cada cuenta para el envío por WhatsApp |
| [20261219000800_plan_analyses.sql](supabase/migrations/20261219000800_plan_analyses.sql) | Análisis de Hestia por versión y decisiones de revisión |
| [20261220000100_version_reviews.sql](supabase/migrations/20261220000100_version_reviews.sql) | Versiones en revisión antes de publicarse |

Para el proyecto existente, ejecuta únicamente las migraciones que aún estén pendientes. La migración de proyectos se verifica consultando `public.projects.deleted_at`, que debe existir con tipo `timestamp with time zone`. El perfil de Supabase utiliza `spring.jpa.hibernate.ddl-auto=validate`, por lo que el esquema debe estar actualizado antes del arranque del backend. Si falta una tabla, Spring no inicia.

### Administrador inicial en Supabase

Si estás utilizando ProyectHub, inicia sesión con una cuenta administradora existente. Para provisionar otra base desde cero, crea el primer usuario en **Authentication → Users → Add user → Create new user**, elige su contraseña y activa **Auto Confirm User**.

Después vincula esa identidad con el perfil de administrador en SQL Editor. Sustituye el correo por el que registraste:

```sql
insert into public.profiles (id, username, email, administrator, active)
select id, 'admin', lower(email), true, true
from auth.users
where lower(email) = lower('TU_CORREO')
  and email_confirmed_at is not null
on conflict (id) do update set administrator = true, active = true;
```

Los usuarios posteriores se crean desde **Administrar usuarios** o mediante `POST /api/users`, con una sesión administradora. Este servicio crea la identidad de Auth y su perfil correspondiente. Para el acceso cerrado de PlanHub, el registro público de Supabase Auth debe estar deshabilitado.

### Archivos y tamaño

PlanHub admite nuevas cargas PDF de hasta 10 GB por archivo (10 GiB). Los archivos se guardan en el bucket privado `plans`, las versiones se registran en PostgreSQL y las cargas grandes se envían a Supabase mediante fragmentos TUS.

El límite efectivo de Supabase Free es 50 MB por archivo. Para almacenar archivos de hasta 10 GB es necesario un plan compatible y configurar el límite global de Storage. La aplicación mantiene su propio límite de 10 GB. [Límites oficiales de Supabase Storage](https://supabase.com/docs/guides/storage/uploads/file-limits).

Los PDF se pueden visualizar y comparar en el navegador. La barra de carga muestra el progreso de envío al backend y permanece activa mientras el almacenamiento confirma el archivo.

## 4. Desarrollo sin Supabase

La forma directa es `.\probar-local.cmd` desde la raíz. Para iniciar solo el core con H2, abre una terminal nueva dentro de `back`, activa el perfil local e inicia el administrador de prueba. Sin esa variable el core intenta conectarse a Supabase:

```powershell
$env:SPRING_PROFILES_ACTIVE = "local"
$env:PLANHUB_ADMIN_USERNAME = "admin"
$env:PLANHUB_ADMIN_EMAIL = "admin@planhub.local"
$env:PLANHUB_ADMIN_PASSWORD = [System.Net.NetworkCredential]::new("", (Read-Host "Contraseña inicial" -AsSecureString)).Password
mvn.cmd spring-boot:run
```

El perfil local utiliza H2 en `back/data/planhub-auth`, autenticación Basic y almacenamiento en `back/data/pdfs`. Usa una terminal sin las variables de conexión de Supabase para mantener el entorno local aislado. El arranque posterior conserva las cuentas previamente creadas.

## 5. Rutas protegidas de Angular

| Ruta | Protección |
|---|---|
| `/login` | Guest Guard |
| `/projects` | Auth Guard |
| `/projects/:projectId` | Auth Guard y Project Guard |
| `/projects/:projectId/documents/:documentId` | Auth Guard y Project Guard |
| `/admin/users` | Auth Guard y Role Guard |
| `/access-denied` | Auth Guard |

El interceptor HTTP incorpora el token a las peticiones protegidas, solicita su renovación ante un 401 y redirige al login si la sesión no se puede recuperar. Las credenciales se mantienen en memoria durante la sesión del frontend. Al recargar la aplicación debes autenticarte nuevamente. Los permisos también se comprueban en el backend antes de ejecutar las operaciones.

## 6. Probar con Postman

Importa [PlanHub.postman_collection.json](PlanHub.postman_collection.json). La colección guarda automáticamente el token al iniciar sesión como administrador y lo incorpora a las peticiones protegidas.

Ejemplo de login:

```http
POST http://localhost:8080/api/auth/login
Content-Type: application/json
```

```json
{
  "identifier": "admin",
  "password": "TU_CONTRASEÑA"
}
```

Usa tu nombre de usuario real. Una respuesta 200 incluye `accessToken`, `refreshToken`, `tokenType` y `profile`. Para las operaciones protegidas de Supabase se utiliza la cabecera `Authorization: Bearer <accessToken>`. El login se realiza con **No Auth** en Postman.

Para consultar usuarios con paginación y filtros:

```http
GET http://localhost:8080/api/users?page=0&size=25&query=usuario&administrator=false&active=true
```

La respuesta incluye `content`, `page`, `size`, `totalElements` y `totalPages`. El parámetro `page` comienza en cero. `query` busca por usuario o correo, mientras que `administrator` y `active` son filtros opcionales. El tamaño máximo de página es 100 usuarios.

## 7. API REST del Core

| Método | Ruta | Función |
|---|---|---|
| POST | `/api/auth/login` | Autenticación por usuario o correo y contraseña |
| POST | `/api/auth/refresh` | Renovar tokens de Supabase |
| POST | `/api/auth/logout` | Revocar sesión |
| GET | `/api/users/me` | Consultar perfil autenticado |
| GET | `/api/users` | Listar cuentas (admin), con paginación si se envía `page` |
| POST | `/api/users` | Crear usuario (admin) |
| GET, PATCH, DELETE | `/api/users/{username}` | Consultar, editar, activar, desactivar o eliminar usuario (admin) |
| GET, POST | `/api/projects` | Listar proyectos autorizados o crear obra principal (admin) |
| POST | `/api/projects/{id}/subprojects` | Crear carpeta en una obra autorizada |
| PATCH, DELETE | `/api/projects/{id}` | Editar o eliminar proyecto o carpeta según rol |
| GET | `/api/projects/{id}/members` | Consultar miembros autorizados |
| PUT, DELETE | `/api/projects/{id}/members/{username}` | Asignar rol o retirar membresía |
| GET, POST | `/api/projects/{id}/documents` | Listar o crear planos |
| POST | `/api/projects/{id}/documents/upload` | Crear plano y primera revisión (multipart: `name`, `description`, `file`) |
| GET, PATCH, DELETE | `/api/documents/{id}` | Consultar, editar metadatos o retirar plano del repositorio |
| GET, POST | `/api/documents/{id}/versions` | Historial o nueva versión (multipart: `file`, `message`) |
| GET | `/api/documents/{id}/versions/{versionId}/file` | Descargar archivo autorizado |
| GET, POST | `/api/documents/{id}/version-reviews` | Consultar la versión en revisión o enviar un PDF a revisión antes de publicarlo |
| POST | `/api/documents/{id}/version-reviews/{reviewId}/confirm` | Publicar la versión revisada con su observación |
| DELETE | `/api/documents/{id}/version-reviews/{reviewId}` | Descartar la versión en revisión |
| GET | `/api/documents/{id}/versions/{versionId}/changes` | Cambios detectados al publicar esa versión |
| GET, POST | `/api/documents/{id}/comments` | Consultar o publicar comentarios |
| PUT | `/api/documents/{id}/presence` | Registrar una señal y consultar quién está viendo el plano |
| DELETE | `/api/documents/{id}/presence` | Retirar del plano la presencia de quien llama |
| GET | `/api/users/me/favorites` | Consultar favoritos autorizados |
| PUT, DELETE | `/api/users/me/favorites/{id}` | Guardar o retirar favorito |
| POST | `/api/chat` | Consultar Hestia IA sobre un plano autorizado |

La presencia vive en memoria del core y caduca a los 30 segundos sin recibir una señal. Dos personas se ven entre sí cuando sus navegadores usan el mismo core. Si cada integrante inicia su propio core contra la misma base de Supabase, cada core lleva su propia lista.

### Códigos frecuentes

| Código | Significado habitual |
|---|---|
| 200 / 201 / 204 | Consulta, creación o actualización exitosa según la operación |
| 400 | Datos ingresados inválidos |
| 401 | Sesión inválida, credenciales incorrectas o cuenta sin perfil activo |
| 403 | Permisos insuficientes |
| 404 | Recurso inexistente, retirado o sin autorización de acceso |
| 409 | Conflicto de usuario o cuenta con datos asociados |
| 413 | Tamaño de archivo superior al límite de la aplicación o de Storage |
| 503 | Servicio externo indisponible o pendiente de configuración |

## 8. Hestia IA

Spring Boot aplica los permisos de PlanHub. FastAPI recibe el PDF para analizarlo y la hoja extraída para responder preguntas. La llamada a FastAPI lleva `X-API-Key`. En `back/.env.local` define `PLANOS_API_URL` con la base HTTPS del túnel o `http://127.0.0.1:8020/api/v1`, y `PLANOS_API_KEY` con el valor de `BACKEND_API_KEY`. Si cambia la dirección del túnel, actualiza la URL y reinicia Spring. La configuración no llega a Angular.

En Supabase aplica primero las migraciones `supabase/migrations/20261219000800_plan_analyses.sql` y `supabase/migrations/20261220000100_version_reviews.sql` sobre el esquema previo de PlanHub. Crean tres tablas con RLS para uso por la conexión JDBC del backend. El perfil Supabase valida el esquema al iniciar. H2 crea sus tablas automáticamente.

Cada core consulta a su propio agente el estado de los análisis y de las revisiones de versión en curso, y anota en el avance la hora de cada consulta (`checked_at`). Varios integrantes pueden iniciar un core contra la misma base de Supabase, cada uno con su agente local: el core cuyo agente no conoce un lote lo deja intacto mientras otro core lo haya consultado en los últimos 60 segundos. Pasado ese plazo sin consultas lo marca como perdido. Mantén sincronizado el reloj de cada equipo, porque el plazo se mide con la hora local.

En la carpeta, selecciona el PDF y activa **Analizar con Hestia al subir** para guardar y analizar en una sola operación. Si solo lo guardas, se abre el visor. Para analizar un PDF ya guardado, pulsa **Hestia IA** en la lista o abre la versión y usa **Analizar PDF**. Solo un editor puede iniciar el análisis. Cada envío explícito y cada pregunta pueden consumir API. Se admite un PDF por versión, con varias hojas y hasta 100 MiB por defecto. Si falla la solicitud, el PDF guardado se conserva. Revisa el estado en Hestia antes de intentar de nuevo. El proceso informa el avance cada tres segundos. Selecciona la hoja y pregunta, por ejemplo, «¿Dónde aparece BV-DN25-01?».

### Operaciones de Spring Boot

Base de análisis `/api/documents/{plan}/versions/{version}/analysis`.

| Método y sufijo | Resultado |
| --- | --- |
| POST sobre la base | Inicia el trabajo o devuelve el trabajo existente de esa versión |
| GET sobre la base | Estado, progreso por hoja y avisos |
| POST /pages/{page}/retry | Reintenta una hoja fallida si el lote sigue disponible |
| GET /result | Extracción, evidencias, coordenadas pdf_bbox, propuestas IFC y revisiones registradas |
| POST /reviews | Registra una decisión sobre una evidencia |
| POST /ifc | Recibe confirmaciones humanas y devuelve JSON con el archivo IFC en el campo ifc |
| GET /issues.bcfzip | Hallazgos BCF cuando existen |

Ejemplo de revisión. Las correcciones son anotaciones auditables. No reescriben ni reconcilian la extracción automáticamente.

```json
{"page":1,"evidenceId":"ID_DE_EVIDENCIA","action":"CORRECT","note":"Revisar la cantidad con el proyectista"}
```

Las otras acciones son `APPROVE` y `REJECT`. Para exportar usa el identificador de aparición de `preview.pages[].groups[].sightings[].evidence_id`. Spring obtiene el revisor de la sesión y FastAPI valida que la aparición pueda exportarse.

```json
{"page":1,"confirmations":[{"evidenceId":"ID_DE_APARICION","assetId":"VAL-001","confirmSymbolAndIdentity":true}]}
```

El chat conserva `POST /api/chat`. Se puede indicar `versionId`, `page`, `focusTag` y `history`. Al omitir la versión se consulta la revisión más reciente. La página predeterminada es 1. Para continuar en la misma hoja, `history` admite hasta seis pares de mensajes con `role` (`user` seguido de `assistant`) y `text`. Spring descarta los pares más antiguos si el historial supera 6000 caracteres.

```json
{"planId":"ID_DEL_PLANO","page":1,"message":"¿Qué válvulas faltan en el dibujo?"}
```

La extracción, la previsualización, el BCF, el historial del chat y las decisiones quedan en la base de Spring. El PDF original se conserva en el almacenamiento configurado. El chat recupera una hoja concreta y sus referencias. La búsqueda vectorial entre documentos y la interfaz de revisión BIM quedan para otra etapa. El agente conserva el lote hasta que se elimine o se reinicie su proceso.

### Revisión de una versión nueva

Al subir una versión de un plano cuya versión vigente ya fue analizada, el editor puede marcar **Revisar los cambios con Hestia antes de confirmar**. El PDF queda en revisión y todavía no es una versión del plano. Hestia lo lee y el agente lo compara con la versión vigente. La comparación usa los datos extraídos de ambas versiones y no hace otra llamada al modelo. Cubre la viñeta, las revisiones, las tablas, las etiquetas del dibujo y las discrepancias. No detecta cambios gráficos sin texto.

El editor ajusta la observación propuesta y confirma, o descarta el PDF. Al confirmar se crea la versión, hereda el análisis ya hecho y la observación queda como comentario de esa versión. Cada plano admite una sola versión en revisión.

| Método y ruta | Resultado |
| --- | --- |
| POST `/api/documents/{plan}/version-reviews` | Envía el PDF a revisión (multipart: `file`, `message`) |
| GET `/api/documents/{plan}/version-reviews` | Versión en revisión con su avance y la comparación, o 204 |
| POST `/api/documents/{plan}/version-reviews/{id}/confirm` | Publica la versión. Cuerpo `{"observation":"…"}`, de hasta 1900 caracteres |
| DELETE `/api/documents/{plan}/version-reviews/{id}` | Descarta el PDF en revisión |
| GET `/api/documents/{plan}/versions/{version}/changes` | Comparación guardada de una versión publicada, o 204 |

En Supabase aplica antes la migración `supabase/migrations/20261220000100_version_reviews.sql`.

### Envío de planos por WhatsApp Business

Desde el caso de uso de WhatsApp en Meta for Developers, obtén el Phone Number ID y el token de acceso. Registra y verifica el teléfono destinatario para las pruebas.

Con `.\iniciar.cmd` basta con guardar `WHATSAPP_PHONE_NUMBER_ID` y `WHATSAPP_ACCESS_TOKEN` en `back/.env.local`. El lanzador los pasa al core junto con `WHATSAPP_API_VERSION`, `WHATSAPP_TEMPLATE_NAME` y `WHATSAPP_TEMPLATE_LANGUAGE` si están definidos, y al terminar el inicio indica si WhatsApp Business quedó configurado. El core lee esos valores al iniciar, así que un cambio en el archivo requiere reiniciar.

Si inicias solo el backend, configura en la misma terminal:

```powershell
$env:WHATSAPP_PHONE_NUMBER_ID = "ID_DEL_NUMERO_EMISOR"
$env:WHATSAPP_ACCESS_TOKEN = [System.Net.NetworkCredential]::new("", (Read-Host "Token de Meta" -AsSecureString)).Password
$env:WHATSAPP_API_VERSION = "v25.0"
.\start-supabase.cmd -WhatsApp
```

También puedes ejecutar `start-supabase.cmd -WhatsApp` directamente. El script solicitará los valores de WhatsApp que falten y confirmará la configuración antes de iniciar el core.

En pruebas, el destinatario debe responder al número de prueba de Meta para abrir la ventana de conversación. PlanHub envía la última versión del PDF como archivo adjunto mediante la API de medios de Meta. El destinatario puede abrir el archivo directamente en WhatsApp. El límite del envío por WhatsApp es de 100 MB.

Para envíos iniciados desde PlanHub fuera de la ventana de conversación, configura una plantilla aprobada por Meta con encabezado de tipo documento y un parámetro en el cuerpo para el nombre del plano. El texto puede ser `PlanHub: te compartimos el plano {{1}} de tu proyecto. Consulta el PDF adjunto.` Define `WHATSAPP_TEMPLATE_NAME` y `WHATSAPP_TEMPLATE_LANGUAGE` con el nombre y el código de idioma de la plantilla. Utiliza un número de producción y destinatarios que hayan aceptado recibir las notificaciones. El token de prueba es temporal. La API puede tener costos por mensaje.

Desde los tres puntos de un plano, selecciona **Publicar por WhatsApp**, busca por usuario o rol y presiona **Enviar WhatsApp**. El backend valida permisos de publicación, recupera el teléfono y carga el PDF privado a Meta para enviarlo al destinatario. La aceptación de la API se muestra en el resultado de cada destinatario. Consulta [WhatsApp Business Platform](https://developers.facebook.com/documentation/business-messaging/whatsapp/overview/).

## 9. Validación y compilación

```powershell
# Desde la carpeta back
mvn.cmd package

# Desde la carpeta front
npm.cmd run build
```

Flujo de verificación funcional:

1. Inicia sesión como administrador y crea un usuario normal.
2. Busca usuarios por nombre o correo, prueba filtros y cambia de página.
3. Crea un proyecto, una carpeta y asigna un responsable e ingeniero.
4. Sube un PDF y una nueva versión. Comprueba el indicador de progreso.
5. Utiliza el menú del plano para descargar, compartir, consultar versiones o eliminar con los roles autorizados.
6. Consulta favoritos, comentarios y el historial de versiones PDF.
7. Verifica el acceso de usuarios con distintos roles y de proyectos ajenos.
8. Prueba la confirmación de eliminación de una carpeta y de un proyecto de prueba.

El backend pasó 110 comprobaciones locales de servicios, roles, gestión de usuarios, archivos, filtros y eliminación. Angular pasó la comprobación del compilador de tipos. La transferencia TUS de archivos grandes y las últimas operaciones deben comprobarse en el entorno Supabase real.

## 10. Información adicional

- [README.md](README.md) — presentación del proyecto.
- [PROYECTO.md](PROYECTO.md) — alcance, arquitectura, matriz de permisos y modelo de datos.
- [agent/README.md](agent/README.md) — API del agente y formato de cada respuesta.
- [supabase/README.md](supabase/README.md) — configuración detallada de Supabase.
- [supabase/EQUIPO.md](supabase/EQUIPO.md) — guía para compañeros.
- [back/ARQUITECTURA.md](back/ARQUITECTURA.md) — diseño de referencia para el Backend Core.
