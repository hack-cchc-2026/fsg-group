# PlanHub — Backend Core

Documento de referencia del componente Backend Core, basado en [arquitectura_planos.pdf](../Informacion/arquitectura_planos.pdf), versión preliminar del 18 de diciembre de 2026.

## Responsabilidad

El Backend Core centraliza las reglas de negocio, la autorización y el acceso a los recursos de PlanHub. Expone una API REST para Angular y las futuras interfaces de realidad mixta y WhatsApp. El servicio agéntico consume las operaciones autorizadas del core para recuperar el contexto necesario.

La aprobación formal de planos queda fuera del MVP.

## Arquitectura interna propuesta

```mermaid
flowchart TD
    W[Angular / Clientes] --> API[API REST Spring Boot]
    API --> U[Usuarios y permisos]
    API --> P[Obras y subproyectos]
    API --> D[Planos y versiones]
    API --> C[Colaboración]
    API --> I[Integraciones]
    U --> AUTH[Auth]
    U --> DB[(PostgreSQL)]
    P --> DB
    D --> DB
    D --> S[Storage privado de PDF]
    C --> DB
    I <--> A[Backend agéntico]
    A --> API
```

Se propone un monolito modular Java 21 y Spring Boot, organizado por dominio. Las interfaces y los adaptadores de almacenamiento e IA permitirán evolucionar los proveedores externos.

| Módulo | Responsabilidades |
|---|---|
| auth | Autenticación y sesiones, proveedores local y Supabase Auth |
| user | Perfiles e identidad, gestión global de usuarios y roles |
| project | Obras, subproyectos, responsables y miembros |
| plan | Metadatos de planos, versiones, carga y acceso a PDF |
| collaboration | Comentarios, favoritos y futuras notificaciones |
| ai | Cliente del backend agéntico y futuras interfaces externas |
| config | Configuración de seguridad y administrador inicial |

### Organización del código

Cada dominio se divide en capas con responsabilidades específicas. El módulo `project` sirve como referencia:

```text
project/
  controller/   Endpoints REST y validación de solicitudes
  service/      Reglas de negocio, autorización y transacciones
  repository/   Consultas y persistencia JPA
  entity/       Modelo persistente y comportamiento de dominio
  dto/          Contratos de entrada y salida de la API
```

Los módulos `user`, `plan` y `collaboration` mantienen esta separación. El módulo `plan` incluye además `storage/` con la interfaz de almacenamiento PDF y sus adaptadores local y Supabase. En `ai/`, el controlador recibe la consulta HTTP y el servicio valida el contexto autorizado y llama al backend agéntico. La colaboración obtiene los permisos y el acceso a documentos mediante el servicio de planos.

## Jerarquía y autorización

```mermaid
flowchart TD
    O[Obra principal] --> S1[Electricidad]
    O --> S2[Sanitario]
    O --> S3[Estructuras]
    O --> S4[Arquitectura]
    S1 --> M[Miembros y roles]
    S1 --> D[Planos]
    D --> V[Versiones PDF]
```

El administrador crea obras principales. Los responsables pueden crear subproyectos dentro de las obras autorizadas e incorporar miembros. El MVP limita la jerarquía a dos niveles, de acuerdo con la recomendación del PDF.

La autorización valida la identidad, pertenencia y permiso requerido antes de cada operación, incluida la obtención de archivos y el acceso de la IA. Para el código del MVP se adoptó una regla provisional: el responsable de la obra tiene permisos de gestión sobre sus subproyectos directos, y los demás roles requieren una asignación expresa al subproyecto. La regla deberá ratificarse con el equipo.

### Matriz de permisos propuesta en el PDF

| Operación | Admin | Responsable | Ingeniero | Supervisor | Terreno | Stakeholder |
|---|---|---|---|---|---|---|
| Crear obra principal | Sí | — | — | — | — | — |
| Crear y editar subproyectos | Sí | Sí | — | — | — | — |
| Gestionar usuarios globales | Sí | — | — | — | — | — |
| Asignar responsables, miembros y roles | Sí | Sí | — | — | — | — |
| Subir PDF y versiones | Sí | Sí | Sí | — | — | — |
| Editar metadatos | Sí | Sí | Sí | — | — | — |
| Consultar y comparar planos | Sí | Sí | Sí | Sí | Sí | Sí |
| Comentar y guardar favoritos | Sí | Sí | Sí | Sí | Sí | Sí |
| Consultar IA | Sí | Sí | Sí | Sí | Sí | Sí |
| WhatsApp, realidad mixta y notificaciones | Sí | Sí | Sí | Sí | Sí | Sí |

Los permisos no globales se aplican únicamente a recursos autorizados. El responsable no puede conceder administración global.

## Datos y almacenamiento

El PDF recomienda Supabase con Auth, PostgreSQL y Storage privado. Se mantiene como propuesta de infraestructura hasta confirmar su adopción. Los metadatos deben almacenarse en PostgreSQL y los archivos PDF en almacenamiento privado, mediante referencias desde las versiones.

| Entidad propuesta | Responsabilidad |
|---|---|
| profiles | Perfil asociado a una identidad autenticada |
| projects | Obra principal o subproyecto |
| project_members | Usuario, proyecto y rol |
| documents | Metadatos de un plano de un subproyecto |
| document_versions | Revisiones, autor, fecha y referencia al PDF |
| comments | Comentarios vinculados a plano o versión |
| saved_documents | Favoritos de cada usuario |

La numeración de versiones debe asignarse de manera consistente ante cargas simultáneas. Los archivos no deben ser accesibles públicamente. El modelo definitivo, las relaciones y las restricciones de base de datos deben revisarse con el equipo.

## API REST inicial propuesta

Los nombres de rutas son una propuesta del core, pendiente de acuerdo con los otros clientes.

| Área | Método | Ruta |
|---|---|---|
| Perfil | GET | /api/users/me |
| Usuarios | GET, POST | /api/users |
| Usuarios | GET, PATCH, DELETE | /api/users/{username} |
| Obras | POST | /api/projects |
| Obras y subproyectos | GET | /api/projects |
| Subproyectos | POST | /api/projects/{projectId}/subprojects |
| Miembros | PUT | /api/projects/{projectId}/members/{userId} |
| Planos | GET, POST | /api/projects/{projectId}/documents |
| Metadatos | GET, PATCH | /api/documents/{documentId} |
| Versiones | GET, POST | /api/documents/{documentId}/versions |
| Archivos | GET | /api/documents/{documentId}/versions/{versionId}/file |
| Comentarios | GET, POST | /api/documents/{documentId}/comments |
| Favoritos | GET | /api/users/me/favorites |
| Favoritos | PUT, DELETE | /api/users/me/favorites/{documentId} |
| IA | POST | /api/chat |

## Integración con el backend agéntico

El core autentica al usuario, determina el contexto autorizado y consume la API del servicio agéntico. El agente se autentica como identidad de servicio y utiliza mecanismos autorizados de consulta del core. No concede roles ni publica revisiones.

El contrato de preguntas y respuestas, la entrega autorizada de los PDF, la indexación asíncrona y las referencias a la versión consultada requieren coordinación con el responsable del backend agéntico. La propuesta tecnológica del PDF para ese servicio es Python y FastAPI.

## Adaptación del prototipo a la nueva arquitectura

| Área | Prototipo original | Código actualizado |
|---|---|---|
| Identidad | Cuenta local y registro abierto | Administración de cuentas, Supabase Auth y perfiles UUID, con HTTP Basic únicamente en modo local |
| Permisos | Propietario individual del plano | Roles globales y por proyecto |
| Proyectos | Repositorio individual | Obras y subproyectos |
| Archivos | PDF, DWG, DXF e IFC en H2 | PDF en directorio privado local o Supabase Storage, referencias en H2 o PostgreSQL |
| Colaboración | Sin módulos de comentarios ni favoritos | Colaboración por plano y versión |
| IA | Adaptador con metadatos del propietario | Contexto autorizado de proyecto, plano y versiones; contrato de archivos pendiente |

## Orden de implementación

1. Validar el MVP implementado: perfiles, administración global, obras, subproyectos y membresías.
2. Validar la gestión de PDF, metadatos, versiones, almacenamiento privado, comentarios y favoritos.
3. Crear y configurar el proyecto Supabase, aplicar la migración PostgreSQL y ratificar la regla de herencia. El código integra Auth y Storage mediante el perfil Spring `supabase`; consultar [la guía](../supabase/README.md).
4. Acordar y conectar el contrato del backend agéntico, incluyendo referencias y autorización de recursos.
5. Incorporar notificaciones y canales externos según las decisiones del equipo.

Cada etapa deberá comprobar las restricciones de acceso, incluyendo escenarios de usuarios de diferentes proyectos y cargas de versiones concurrentes.

La prioridad inmediata es validar el modelo de usuarios, pertenencia, proyectos y archivos con el equipo, y confirmar los proveedores externos.
