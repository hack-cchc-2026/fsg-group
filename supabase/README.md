# Configurar Supabase para PlanHub (proyecto ProyectHub)

El core integra Supabase Auth, PostgreSQL y Storage mediante el perfil Spring `supabase`. Angular consume la API del core y recibe únicamente los tokens de sesión. Las claves administrativas y la conexión PostgreSQL se mantienen en el servidor.

Si ya está provisionado el proyecto compartido ProyectHub, los compañeros pueden utilizar la [guía de inicio para el equipo](EQUIPO.md) y ejecutar `back/start-supabase.cmd`.

## 1. Crear el proyecto

1. Entra en [Supabase Dashboard](https://supabase.com/dashboard) e inicia sesión.
2. El proyecto de Supabase se llama **ProyectHub**. Selecciónalo dentro de tu organización.
3. Define una contraseña de base de datos y guárdala de forma segura.
4. Espera a que termine el aprovisionamiento.

## 2. Crear las tablas y el bucket

Abre **SQL Editor → New query** en el proyecto. Copia el contenido completo de [20261219000100_planhub_core.sql](migrations/20261219000100_planhub_core.sql) y ejecútalo una vez en el proyecto nuevo.

Aplica también [20261219000200_user_crud.sql](migrations/20261219000200_user_crud.sql) para habilitar la eliminación de cuentas sin datos asociados. Esta segunda migración puede ejecutarse en un proyecto existente y sincroniza la eliminación de la identidad de Auth con su perfil. Las referencias de negocio siguen protegidas por sus claves foráneas.

Aplica [20261219000300_document_repository.sql](migrations/20261219000300_document_repository.sql) para permitir retirar planos del repositorio mediante una fecha de eliminación lógica. El contenido PDF, sus versiones y comentarios se conservan.

Aplica [20261219000400_large_pdf_dwg.sql](migrations/20261219000400_large_pdf_dwg.sql) para configurar el formato del plano y el límite de 10 GB del core. El bucket hereda el límite global del proyecto Supabase. El plan Free permite 50 MB por archivo; para cargar archivos de hasta 10 GB, configura el límite global de Storage en un plan que lo admita. Las cargas grandes se envían a Storage por fragmentos TUS de 6 MiB.

Aplica [20261219000500_project_deletion.sql](migrations/20261219000500_project_deletion.sql) para habilitar la eliminación lógica de proyectos y carpetas, conservando los planos y su historial. Comprueba que `public.projects.deleted_at` exista antes de iniciar la última versión del core.

Aplica [20261219000600_user_role.sql](migrations/20261219000600_user_role.sql) para guardar el rol de cada cuenta en `profiles.user_role`. Las cuentas existentes conservan el rol sin asignar, salvo los administradores existentes. Los permisos de acceso a proyectos siguen dependiendo de sus membresías.

Aplica [20261219000700_whatsapp_phone.sql](migrations/20261219000700_whatsapp_phone.sql) para habilitar números de teléfono en `profiles.phone`, con prefijo internacional (por ejemplo `+56912345678`). El número es obligatorio al crear cuentas desde PlanHub. Las cuentas existentes pueden completar el número desde la administración de usuarios. Los administradores y responsables de carpeta pueden compartir la última versión PDF con cualquier usuario activo que tenga número, filtrando por usuario o rol global. El backend recupera el archivo del bucket privado y lo envía como adjunto al teléfono mediante WhatsApp Business.

La migración crea estas tablas:

| Tabla | Relación principal |
|---|---|
| `profiles` | UUID de `auth.users(id)` |
| `projects` | Obra o subproyecto con `parent_id` |
| `project_members` | Perfil, proyecto y rol |
| `documents` | Plano de un subproyecto |
| `document_versions` | Revisión, autor y referencia al PDF |
| `comments` | Comentario, autor y versión opcional |
| `saved_documents` | Perfil y plano favorito |

El core acepta nuevas cargas PDF en el bucket privado `plans`. Las tablas tienen Row Level Security activado y se revocan los permisos de acceso directo para los roles de la Data API. El core utiliza JDBC con una conexión de confianza y autentica y autoriza cada operación. Consulta [Seguridad de datos de Supabase](https://supabase.com/docs/guides/database/secure-data).

El campo `profiles.password_hash` se conserva para compatibilidad del esquema con el modo local; una restricción de PostgreSQL exige que permanezca nulo en Supabase. Las contraseñas reales se gestionan en Auth. Los UUID de los perfiles coinciden con `auth.users.id`.

## 3. Configurar Auth

En **Authentication → Sign In / Providers** configura el acceso cerrado de PlanHub:

1. Desactiva **Allow new users to sign up**.
2. Desactiva **Allow anonymous sign-ins**.
3. Activa **Email** y conserva deshabilitados los proveedores sociales o personalizados que PlanHub aún no utiliza.

Estas opciones restringen el registro directo en Supabase Auth. El administrador de PlanHub crea las cuentas mediante el endpoint protegido `POST /api/users`, y el core exige que cada identidad autenticada tenga un perfil activo en `profiles`. El inicio de sesión con ChatGPT en el Dashboard de Supabase es independiente del inicio de sesión de los usuarios de PlanHub. Consulta la [configuración general de Auth](https://supabase.com/docs/guides/auth/general-configuration).

Ya existe una cuenta confirmada de administrador en Authentication del proyecto ProyectHub. Vincúlala a `profiles` mediante el procedimiento del paso 5. Las cuentas creadas posteriormente desde PlanHub se vinculan a `profiles` mediante el UUID devuelto por Auth. Los roles de administrador y de proyecto se consultan desde PostgreSQL. La validación del token de acceso se realiza contra el servidor Auth, [según la documentación de validación de JWT](https://supabase.com/docs/guides/auth/jwts).

## 4. Obtener la conexión y las claves

En el Dashboard, abre **Connect** y selecciona **Session pooler**, puerto 5432. Copia el host y nombre de usuario JDBC que muestra Supabase. La conexión de sesión es adecuada para el backend Spring Boot y funciona en redes IPv4. Consulta la [guía de Spring Boot de Supabase](https://supabase.com/docs/guides/getting-started/quickstarts/spring-boot).

En **Settings → API Keys**, localiza estos valores:

- Project URL de ProyectHub, con formato `https://TU-REF.supabase.co`. La referencia asignada por Supabase se puede ver en el Dashboard y se utiliza en la URL y en el usuario del Session pooler.
- Publishable key (`sb_publishable_...`).
- Secret key (`sb_secret_...`), de uso exclusivo del backend.

También se admiten las claves heredadas `anon` y `service_role` mediante las variables `SUPABASE_ANON_KEY` y `SUPABASE_SERVICE_ROLE_KEY`. La clave secreta jamás debe copiarse a Angular o al repositorio.

## 5. Iniciar el backend

### 5.1. Vincular el administrador existente

Ejecuta el siguiente SQL en el proyecto ProyectHub. Es el UUID de la cuenta confirmada que ya existe en Authentication:

```sql
insert into public.profiles (id, username, email, administrator, active)
select id, 'admin', lower(email), true, true
from auth.users
where id = 'UUID_DEL_ADMINISTRADOR'::uuid
  and email_confirmed_at is not null
on conflict (id) do update set administrator = true, active = true;
```

### 5.2. Cargar las variables e iniciar

Abre PowerShell y pega el bloque completo. El comando cambia a la carpeta `back/` y carga los datos de `back/.env.local`, que ya contiene la contraseña de PostgreSQL, la URL del proyecto, la publishable key y los datos verificados en el panel Connect del Session pooler (`TU-HOST.pooler.supabase.com:5432/postgres`, usuario `postgres.TU-REF`). La clave secreta se solicita de manera interactiva mientras falte.

```powershell
Set-Location -LiteralPath "C:\ruta\a\PlanHub\back"

$requiredVariables = @(
    "SUPABASE_URL", "SUPABASE_PUBLISHABLE_KEY", "SUPABASE_SECRET_KEY",
    "DATABASE_URL", "DATABASE_USERNAME", "DATABASE_PASSWORD"
)

foreach ($line in Get-Content -LiteralPath ".env.local" -ErrorAction SilentlyContinue) {
    $parts = $line -split "=", 2
    if ($parts.Count -eq 2 -and $requiredVariables -contains $parts[0] -and $parts[1].Trim()) {
        [Environment]::SetEnvironmentVariable($parts[0], $parts[1], "Process")
    }
}

$env:SPRING_PROFILES_ACTIVE = "supabase"
$env:SUPABASE_BUCKET = "plans"

if (!$env:SUPABASE_URL) {
    $env:SUPABASE_URL = Read-Host "Project URL de ProyectHub"
}
if (!$env:SUPABASE_PUBLISHABLE_KEY) {
    $env:SUPABASE_PUBLISHABLE_KEY = Read-Host "Publishable key"
}
if (!$env:SUPABASE_SECRET_KEY) {
    $env:SUPABASE_SECRET_KEY = [System.Net.NetworkCredential]::new("", (Read-Host "Secret key" -AsSecureString)).Password
}
if (!$env:DATABASE_URL) {
    $poolerHost = Read-Host "Host del Session pooler (solo el host, sin puerto)"
    if ($poolerHost -notmatch '^[a-zA-Z0-9.-]+$') { throw "El host del Session pooler no es válido" }
    $env:DATABASE_URL = "jdbc:postgresql://${poolerHost}:5432/postgres?sslmode=require"
}
if (!$env:DATABASE_USERNAME) {
    $env:DATABASE_USERNAME = Read-Host "Usuario del Session pooler (postgres.REFERENCIA)"
}
if (!$env:DATABASE_PASSWORD) {
    $env:DATABASE_PASSWORD = [System.Net.NetworkCredential]::new("", (Read-Host "Contraseña de PostgreSQL" -AsSecureString)).Password
}

$missing = $requiredVariables | Where-Object {
    [string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($_, "Process"))
}
if ($missing) { throw "Faltan variables: $($missing -join ', ')" }

# El administrador ya existe en Supabase Auth y profiles.
Remove-Item Env:PLANHUB_ADMIN_USERNAME, Env:PLANHUB_ADMIN_EMAIL, Env:PLANHUB_ADMIN_PASSWORD -ErrorAction SilentlyContinue

$mavenCommand = Get-Command mvn.cmd -ErrorAction SilentlyContinue
if ($mavenCommand) {
    & $mavenCommand.Source spring-boot:run
} else {
    $bundledMaven = "C:\Program Files\JetBrains\IntelliJ IDEA 2026.3.2\plugins\maven-plugin\lib\maven3\bin\mvn.cmd"
    & $bundledMaven spring-boot:run
}
```

Utiliza el host y usuario que entrega el panel **Connect → Session pooler**. Puedes usar `sslmode=verify-full` con el certificado raíz de tu proyecto para verificar también la identidad del servidor. El perfil Supabase utiliza `ddl-auto=validate`, por lo que las tablas deben existir antes de arrancarlo.

## 6. Iniciar Angular

En otra terminal, desde `front/`:

```powershell
npm.cmd install
npm.cmd start
```

Abre http://localhost:4200. Puedes iniciar sesión con el correo o usuario del administrador. El interceptor renueva una sesión de Supabase al recibir un 401 por un token vencido y los guards mantienen la protección de rutas. La sesión permanece en memoria; al cerrar sesión se solicita la revocación del refresh token de esa sesión.

## 7. Comprobar la integración

1. Crea un usuario con correo desde Administrar usuarios y verifica que aparezca en **Authentication → Users** y en `profiles`.
2. Crea una obra, un subproyecto y asigna el usuario con un rol.
3. Crea un plano y sube un PDF.
4. Verifica que exista una fila en `documents`, una fila en `document_versions` y el objeto PDF en **Storage → plans**.
5. Comprueba que un usuario ajeno al proyecto no puede acceder al plano ni descargar su PDF.
6. Agrega comentarios y favoritos y verifica sus registros.

Los PDF existentes del prototipo local se conservan en su almacenamiento y base de datos anteriores. Si necesitas migrarlos a la nube, realiza una importación controlada de identidades y documentos.

Realtime y pgvector quedan disponibles para etapas posteriores que requieran notificaciones e indexación agéntica.
