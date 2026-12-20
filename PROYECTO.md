# PlanHub

## 1. Descripción

PlanHub es una plataforma de gestión documental para proyectos de construcción. Combina un repositorio de archivos organizado por obras y carpetas, control de versiones de planos, colaboración entre usuarios y consultas mediante Hestia IA.

La arquitectura de referencia del equipo es [arquitectura_planos.pdf](Informacion/arquitectura_planos.pdf), versión preliminar del 18 de diciembre de 2026. La implementación incluye operaciones de eliminación lógica que conservan el historial.

## 2. Arquitectura de software

```mermaid
flowchart LR
    F[Angular] -->|REST| B[Backend Core Java]
    B -->|Identidad| A[Supabase Auth]
    B -->|JDBC| P[(PostgreSQL)]
    B -->|Archivos privados| S[Supabase Storage]
    B -->|REST| I[Hestia IA]
    B -->|REST| W[WhatsApp Business]
    M[Realidad mixta - prevista] -.-> B
```

| Componente | Tecnología y responsabilidad |
|---|---|
| Frontend | Angular 22.3, TypeScript 6, Angular Router, HttpClient, componentes standalone y signals |
| Backend Core | Java 21, Spring Boot 4.2, Maven, Spring Security, Spring Data JPA y API REST |
| Identidad | Supabase Auth con sesiones Bearer y renovación de tokens |
| Base de datos | PostgreSQL en Supabase para perfiles, proyectos, roles y metadatos |
| Archivos | Supabase Storage privado, con almacenamiento local en desarrollo |
| Hestia IA | Servicio agéntico externo consumido a través del core |
| Prueba sin Supabase | H2, autenticación HTTP Basic y almacenamiento privado en disco. Solo arranca cuando se pide, con `probar-local.cmd` |

El proyecto compartido de Supabase se llama **ProyectHub**. Angular consume la API del core, que centraliza la autorización y las reglas de negocio antes de consultar información, recuperar archivos o invocar el servicio de IA.

## 3. Funcionalidades actuales

| Módulo | Funcionalidades |
|---|---|
| Autenticación | Inicio de sesión por usuario o correo, renovación y cierre de sesión |
| Usuarios | CRUD administrativo, cambio de contraseña, activación y desactivación, búsqueda por usuario o correo, filtros de rol global y estado, paginación de 25, 50 o 100 cuentas |
| Proyectos | Creación y edición de obras, creación de carpetas, búsqueda por nombre, navegación jerárquica y eliminación con confirmación |
| Miembros | Asignación de usuarios y roles por proyecto o carpeta, consulta de miembros y retirada de acceso |
| Planos | Carga de PDF, metadatos, búsqueda por nombre y menú contextual por archivo |
| Versiones | Nueva versión, historial, descarga, visor y comparación de revisiones PDF |
| Compartir | Copia de enlace protegido y gestión del acceso a la carpeta por usuarios autorizados |
| Colaboración | Comentarios asociados al plano o a una versión y favoritos por usuario |
| Hestia IA | Interfaz de chat y envío del contexto autorizado al servicio externo |
| Experiencia de usuario | Reloj animado durante operaciones, barra de progreso de carga y confirmaciones de eliminación |

### Jerarquía del repositorio

```text
Proyecto / obra
├── Carpeta / subproyecto: Arquitectura
│   ├── Plano de planta.pdf
│   └── Planta estructural.pdf
└── Carpeta / subproyecto: Instalaciones
    └── Plano eléctrico.pdf
```

El MVP utiliza dos niveles de proyectos. Las carpetas representan subproyectos y los planos pertenecen a una carpeta. Cada plano puede almacenar múltiples revisiones independientes.

El menú **Nuevo** muestra las opciones de crear proyecto, crear carpeta y subir archivo según los permisos del usuario. Cada plano dispone de un menú de acciones para descargar, compartir, consultar o cambiar de versión, preguntar a Hestia IA y eliminar cuando corresponda.

## 4. Roles y permisos

| Operación | Admin | Responsable | Ingeniero | Supervisor | Terreno | Stakeholder |
|---|:---:|:---:|:---:|:---:|:---:|:---:|
| Gestionar usuarios globales | ✓ | — | — | — | — | — |
| Crear, editar y eliminar obra principal | ✓ | — | — | — | — | — |
| Crear, editar y eliminar carpetas | ✓ | ✓ | — | — | — | — |
| Gestionar miembros y roles por proyecto | ✓ | ✓ | — | — | — | — |
| Crear planos, subir archivos y versiones | ✓ | ✓ | ✓ | — | — | — |
| Editar metadatos de planos | ✓ | ✓ | ✓ | — | — | — |
| Eliminar planos | ✓ | ✓ | — | — | — | — |
| Consultar, descargar y comparar PDF | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| Compartir enlaces a planos autorizados | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| Comentar y guardar favoritos | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| Consultar Hestia IA | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |

Las operaciones de proyecto y plano se limitan a recursos autorizados. El administrador tiene acceso global. El responsable administra su proyecto y sus carpetas directas, según la regla provisional de herencia del MVP. Los otros roles requieren pertenencia explícita a la carpeta.

El acceso a una carpeta se concede mediante una membresía con rol de proyecto. Compartir un enlace conserva los permisos de acceso y la autenticación. Al eliminar un proyecto, sus carpetas y planos dejan de estar disponibles. La eliminación lógica permite conservar las versiones, comentarios y datos históricos.

### Seguridad

- Spring Security valida las sesiones. Los servicios Java comprueban los permisos por operación y recurso.
- `AuthGuard`, `RoleGuard` y `ProjectGuard` protegen las rutas de Angular. El interceptor incorpora el token de sesión y gestiona su renovación.
- Las cuentas globales se crean desde el core por administradores autorizados. El registro público está deshabilitado.
- Los usuarios administradores están protegidos contra eliminación y desactivación desde la aplicación. Las cuentas con historial asociado pueden desactivarse.
- El almacenamiento es privado. Los enlaces de planos requieren autenticación y autorización del core.

## 5. Modelo de datos

```mermaid
erDiagram
    AUTH_USER ||--o| PROFILE : identidad
    PROJECT ||--o{ PROJECT : contiene
    PROFILE ||--o{ PROJECT_MEMBER : pertenece
    PROJECT ||--o{ PROJECT_MEMBER : asigna
    PROJECT ||--o{ DOCUMENT : contiene
    DOCUMENT ||--o{ DOCUMENT_VERSION : conserva
    PROFILE ||--o{ DOCUMENT_VERSION : publica
    DOCUMENT ||--o{ COMMENT : recibe
    DOCUMENT_VERSION o|--o{ COMMENT : referencia
    PROFILE ||--o{ COMMENT : escribe
    PROFILE ||--o{ SAVED_DOCUMENT : guarda
    DOCUMENT ||--o{ SAVED_DOCUMENT : referencia
```

| Tabla | Contenido |
|---|---|
| `profiles` | UUID de la identidad de Auth, usuario, correo, administrador y estado activo |
| `projects` | Obras y carpetas, relación jerárquica y fecha de eliminación lógica |
| `project_members` | Asociación de un perfil a un proyecto con su rol |
| `documents` | Metadatos, carpeta, formato actual, cantidad de revisiones y eliminación lógica |
| `document_versions` | Número de versión, nombre de archivo, autor, fecha, mensaje, tamaño y clave de Storage |
| `comments` | Comentarios por plano o versión, autor y fecha |
| `saved_documents` | Documentos guardados como favoritos por cada perfil |

Los archivos PDF se almacenan en el bucket privado `plans`. PostgreSQL guarda sus referencias y metadatos. El límite de aplicación es de 10 GB por archivo (10 GiB). Las cargas grandes se transmiten a Storage en fragmentos TUS de 6 MiB y la descarga del core se realiza por streaming. El límite efectivo del plan gratuito de Supabase es de 50 MB por archivo. Para utilizar archivos de 10 GB se necesita un plan compatible y configurar el límite global de Storage. Consulta la [documentación oficial de límites](https://supabase.com/docs/guides/storage/uploads/file-limits).

## 6. Organización del repositorio

```text
PlanHub/
├── agent/                Agente FastAPI: lectura, comparación, chat, IFC y BCF
├── back/
│   ├── pom.xml
│   ├── .env.example
│   ├── start-supabase.cmd
│   ├── start-supabase.ps1
│   ├── ARQUITECTURA.md
│   └── src/main/java/cl/planhub/core/
│       ├── auth/          Identidad, filtros y sesiones
│       ├── user/          Perfiles y administración de usuarios
│       ├── project/       Obras, carpetas, membresías y roles
│       ├── plan/          Planos, versiones y almacenamiento
│       ├── collaboration/ Comentarios y favoritos
│       ├── ai/            Integración de Hestia IA
│       └── config/        Seguridad y configuración inicial
├── front/
│   ├── angular.json
│   ├── proxy.conf.json
│   └── src/app/
│       ├── core/          Servicios API, modelos, autenticación, guards e interceptor
│       ├── features/      Login y espacio de trabajo
│       └── app.routes.ts
├── Informacion/          PDF de arquitectura y capturas de referencia
├── supabase/             Migraciones SQL y guías de configuración
├── PlanHub.postman_collection.json
├── README.md             Presentación del proyecto
├── GUIA-TECNICA.md       Instalación, configuración y API
└── PROYECTO.md
```

Los dominios del core separan controladores, servicios, repositorios, entidades y DTO. En Angular, las funcionalidades compartidas están en `core` y las páginas con sus resolvers en `features`.

## 7. Integración de Hestia IA

Spring autoriza el acceso a la versión y envía al agente la pregunta y la hoja extraída. Usa `POST /api/chat` y las variables privadas `PLANOS_API_URL` y `PLANOS_API_KEY`. Consulta la [guía técnica](GUIA-TECNICA.md#8-hestia-ia) para el análisis previo del PDF y la revisión de versiones.

La conexión definitiva requiere acordar con el equipo de IA el contrato de acceso a archivos y referencias de versiones e indexación. La interfaz y el adaptador HTTP están implementados.

## 8. Estado y próximos pasos

- Backend, frontend, Supabase Auth y PostgreSQL integrados en el entorno de desarrollo compartido.
- 110 comprobaciones locales de servicios, permisos, gestión de usuarios, archivos, búsqueda, paginación y eliminación superadas. Angular pasó la comprobación de tipos.
- Verificar la última migración de proyectos en el entorno compartido y probar los flujos completos desde el navegador.
- Validar las cargas por partes en Supabase real y la capacidad de almacenamiento para archivos mayores de 50 MB.
- Acordar el contrato definitivo de Hestia IA, la herencia de permisos y el procesamiento de documentos.
- Integración HTTP de WhatsApp Business implementada. Pendiente probar el envío desde PlanHub con las credenciales de Meta y configurar el número y la plantilla de producción.
- Incorporar realidad mixta y notificaciones en iteraciones posteriores. La aprobación formal de planos está fuera del MVP de referencia.

## 9. Documentación de ejecución

- [README.md](README.md) — presentación del proyecto y prueba local.
- [GUIA-TECNICA.md](GUIA-TECNICA.md) — instalación, configuración, API y pruebas con Postman.
- [Guía de Supabase](supabase/README.md) — configuración y migraciones.
- [Guía para el equipo](supabase/EQUIPO.md) — arranque de ambos proyectos.
- [Arquitectura del Backend Core](back/ARQUITECTURA.md) — diseño de referencia del componente.
