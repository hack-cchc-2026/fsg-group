# Inicio de PlanHub para el equipo

El equipo utilizará el proyecto compartido **ProyectHub** de Supabase. Su esquema inicial, bucket privado y administrador están configurados. Comprueba que las [migraciones vigentes](../GUIA-TECNICA.md#3-migraciones-de-supabase) estén aplicadas antes de iniciar el core.

## Requisitos

- Java JDK 21.
- Maven 3.9 o IntelliJ IDEA con Maven incluido.
- Node.js 24.15 o superior de la rama 24, o Node.js 26.
- Acceso autorizado al proyecto ProyectHub para quienes ejecuten el Backend Core.

## Inicio en un paso

Desde la carpeta raíz del proyecto, con `back\.env.local` completo y los artefactos compilados (`.\compilar.cmd -Preparar` la primera vez):

```powershell
.\iniciar.cmd
```

Inicia el portal, el core y el agente contra ProyectHub. Si falta una credencial o una migración, se detiene y dice cuál. No crea ninguna base local. Si `back\.env.local` trae `WHATSAPP_PHONE_NUMBER_ID` y `WHATSAPP_ACCESS_TOKEN`, también activa el envío por WhatsApp Business. Los pasos siguientes sirven para iniciar cada parte por separado durante el desarrollo.

## 1. Iniciar el backend en Windows

Abre una terminal en la carpeta raíz del proyecto y ejecuta:

```powershell
cd back
.\start-supabase.cmd
```

El script utiliza la configuración compartida de [back/.env.example](../back/.env.example), detecta Java 21 y Maven, y configura el perfil Spring `supabase`. Solicita únicamente los campos obligatorios que falten. En la copia pública del repositorio ese archivo no incluye la URL, la publishable key ni la conexión de ProyectHub: pídelas al equipo y complétalas en `back/.env.local`.

| Variable | Qué ingresar |
|---|---|
| `SUPABASE_URL` | URL de ProyectHub, ya configurada |
| `SUPABASE_PUBLISHABLE_KEY` | Publishable key, ya configurada |
| `SUPABASE_BUCKET` | `plans`, ya configurado |
| `DATABASE_URL` | URL JDBC del Session pooler, ya configurada |
| `DATABASE_USERNAME` | Usuario PostgreSQL, ya configurado |
| `DATABASE_PASSWORD` | Contraseña de la base de datos de ProyectHub |
| `SUPABASE_SECRET_KEY` | Secret key de ProyectHub |

La contraseña de PostgreSQL y la Secret Key deben entregarse por un canal seguro a los desarrolladores autorizados del backend. Las claves administrativas permiten acceder al proyecto y deben mantenerse en la configuración privada de cada desarrollador.

### Guardar opcionalmente la configuración local

Si un desarrollador quiere evitar introducir las credenciales en cada inicio, puede copiar `.env.example` a `.env.local` dentro de `back` y completar los campos vacíos en su copia local.

```powershell
if (!(Test-Path .env.local)) {
    Copy-Item .env.example .env.local
}
```

El archivo `.env.local` está excluido de Git. También puedes definir las variables en la terminal, que tienen prioridad sobre los archivos.

El administrador inicial ya existe en Supabase Auth y `profiles`. Los integrantes del equipo pueden solicitar una cuenta a ese administrador y acceder con su propio correo y contraseña de PlanHub.

## 2. Iniciar el frontend

Abre otra terminal desde la raíz del proyecto:

```powershell
cd front
npm.cmd install
npm.cmd start
```

Abre [http://localhost:4200](http://localhost:4200) e inicia sesión con tu cuenta de PlanHub. El proxy de Angular envía las solicitudes `/api` al core en `http://localhost:8080`, también cuando se ejecuta `ng serve` directamente.

## 3. Verificar la conexión

En los logs del backend deben aparecer el perfil `supabase`, el controlador PostgreSQL, el inicio del pool de conexión Hikari y el mensaje `Started PlanHubApplication`.

Para verificar el flujo completo, inicia sesión, consulta tus proyectos y carpetas y, si tienes permiso de edición, registra un plano PDF. Puedes comprobar la revisión en `document_versions` y el archivo en el bucket `plans` de Supabase.

Si trabajas únicamente en el frontend, puedes usar un backend de PlanHub que ya esté ejecutándose en el equipo, ajustando el proxy de desarrollo a su dirección. Las credenciales de PostgreSQL y Supabase Storage se mantienen en el backend.

## Comprobación de herramientas

El siguiente comando comprueba las variables que ya estén configuradas, Java 21 y Maven, sin iniciar Spring Boot:

```powershell
cd back
.\start-supabase.cmd -CheckOnly
```

El modo de comprobación requiere que las credenciales obligatorias se hayan definido previamente en `.env.local` o en la terminal.
