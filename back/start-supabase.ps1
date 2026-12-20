[CmdletBinding()]
param(
    [switch]$CheckOnly,
    [switch]$WhatsApp
)

$ErrorActionPreference = "Stop"

function Read-ConfigurationFile {
    param([string]$Path)

    $settings = @{}
    if (Test-Path -LiteralPath $Path -PathType Leaf) {
        foreach ($line in Get-Content -LiteralPath $Path) {
            if ($line -match '^\s*(#|$)') { continue }
            $parts = $line -split '=', 2
            if ($parts.Count -eq 2) {
                $settings[$parts[0].Trim()] = $parts[1]
            }
        }
    }
    return $settings
}

function Read-Secret {
    param([string]$Prompt)
    return [System.Net.NetworkCredential]::new("", (Read-Host $Prompt -AsSecureString)).Password
}

function Test-Java21 {
    param([string]$JdkDirectory)

    if ([string]::IsNullOrWhiteSpace($JdkDirectory)) { return $false }
    $compiler = Join-Path $JdkDirectory "bin\javac.exe"
    $releaseFile = Join-Path $JdkDirectory "release"
    if (!(Test-Path -LiteralPath $compiler) -or !(Test-Path -LiteralPath $releaseFile)) {
        return $false
    }
    return [bool](Get-Content -LiteralPath $releaseFile | Select-String '^JAVA_VERSION="21(?:\.|")')
}

function Find-Java21 {
    $candidates = @(
        $env:JAVA_HOME
        [Environment]::GetEnvironmentVariable("JAVA_HOME", "User")
        [Environment]::GetEnvironmentVariable("JAVA_HOME", "Machine")
    )
    $javac = Get-Command javac.exe -ErrorAction SilentlyContinue
    if ($javac) {
        $candidates += Split-Path (Split-Path $javac.Source -Parent) -Parent
    }
    foreach ($candidate in $candidates) {
        if (Test-Java21 $candidate) { return $candidate }
    }
    return $null
}

function Find-Maven {
    $command = Get-Command mvn.cmd -ErrorAction SilentlyContinue
    if ($command) { return $command.Source }

    foreach ($directory in @($env:MAVEN_HOME, $env:M2_HOME)) {
        if (![string]::IsNullOrWhiteSpace($directory)) {
            $candidate = Join-Path $directory "bin\mvn.cmd"
            if (Test-Path -LiteralPath $candidate -PathType Leaf) { return $candidate }
        }
    }

    $jetBrains = Join-Path $env:ProgramFiles "JetBrains"
    if (Test-Path -LiteralPath $jetBrains -PathType Container) {
        $installations = Get-ChildItem -LiteralPath $jetBrains -Directory -Filter "IntelliJ IDEA*" |
            Sort-Object Name -Descending
        foreach ($installation in $installations) {
            $candidate = Join-Path $installation.FullName "plugins\maven-plugin\lib\maven3\bin\mvn.cmd"
            if (Test-Path -LiteralPath $candidate -PathType Leaf) { return $candidate }
        }
    }
    return $null
}

$requiredVariables = @(
    "SUPABASE_URL",
    "SUPABASE_PUBLISHABLE_KEY",
    "SUPABASE_SECRET_KEY",
    "DATABASE_URL",
    "DATABASE_USERNAME",
    "DATABASE_PASSWORD"
)
$whatsappVariables = @("WHATSAPP_PHONE_NUMBER_ID", "WHATSAPP_ACCESS_TOKEN")
if ($WhatsApp) { $requiredVariables += $whatsappVariables }
$optionalVariables = @("SUPABASE_BUCKET", "PLANOS_API_URL", "PLANOS_API_KEY", "PLANOS_MAX_BYTES", "WHATSAPP_API_VERSION", "WHATSAPP_TEMPLATE_NAME", "WHATSAPP_TEMPLATE_LANGUAGE")
if (!$WhatsApp) { $optionalVariables += $whatsappVariables }
$secretVariables = @("SUPABASE_SECRET_KEY", "DATABASE_PASSWORD", "PLANOS_API_KEY", "WHATSAPP_ACCESS_TOKEN")

$defaults = Read-ConfigurationFile (Join-Path $PSScriptRoot ".env.example")
$local = Read-ConfigurationFile (Join-Path $PSScriptRoot ".env.local")

# Las variables de la terminal prevalecen sobre los archivos de configuración.
foreach ($name in ($requiredVariables + $optionalVariables)) {
    $value = [Environment]::GetEnvironmentVariable($name, "Process")
    if ([string]::IsNullOrWhiteSpace($value)) {
        $value = $local[$name]
    }
    if ([string]::IsNullOrWhiteSpace($value)) {
        $value = $defaults[$name]
    }
    if ([string]::IsNullOrWhiteSpace($value) -and ($requiredVariables -contains $name) -and !$CheckOnly) {
        if ($secretVariables -contains $name) {
            $value = Read-Secret "Ingresa $name"
        } else {
            $value = Read-Host "Ingresa $name"
        }
    }
    if (![string]::IsNullOrWhiteSpace($value)) {
        [Environment]::SetEnvironmentVariable($name, $value, "Process")
    }
}

$missing = @($requiredVariables | Where-Object {
    [string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($_, "Process"))
})
if ($missing.Count -gt 0) { throw "Faltan variables: $($missing -join ', ')" }

if ($env:DATABASE_URL -notmatch '^jdbc:postgresql:') {
    throw "DATABASE_URL debe ser una URL JDBC PostgreSQL."
}
if ($env:SUPABASE_URL -notmatch '^https://') {
    throw "SUPABASE_URL debe comenzar con https://."
}

if ($WhatsApp) {
    if ($env:WHATSAPP_PHONE_NUMBER_ID -notmatch '^[0-9]+$') {
        throw "WHATSAPP_PHONE_NUMBER_ID debe ser el identificador numérico de Meta."
    }
    if ($env:WHATSAPP_API_VERSION -and $env:WHATSAPP_API_VERSION -notmatch '^v[0-9]+\.[0-9]+$') {
        throw "WHATSAPP_API_VERSION debe tener el formato v25.0."
    }
}

$cache = Join-Path (Split-Path $PSScriptRoot) '.tools'
if (Test-Path -LiteralPath $cache) {
    foreach ($tool in @('javac.exe', 'mvn.cmd')) {
        $found = Get-ChildItem -LiteralPath $cache -Recurse -File -Filter $tool | Select-Object -First 1
        if ($found) { $env:Path = "$($found.DirectoryName);$env:Path" }
    }
}
$javaHome = Find-Java21
if (!$javaHome -and !$CheckOnly) {
    $candidate = Read-Host "Ruta de instalación del JDK 21"
    if (Test-Java21 $candidate) { $javaHome = $candidate }
}
if (!$javaHome) {
    throw "Se requiere JDK 21. Configura JAVA_HOME con su ruta de instalación."
}
$env:JAVA_HOME = $javaHome
$env:Path = "$(Join-Path $javaHome 'bin');$env:Path"

$maven = Find-Maven
if (!$maven) {
    throw "Maven no está disponible. Configura MAVEN_HOME o instala Maven 3.9+."
}

$env:SPRING_PROFILES_ACTIVE = "supabase"
if (!$env:SUPABASE_BUCKET) { $env:SUPABASE_BUCKET = "plans" }

# ProyectHub ya tiene un administrador asociado a profiles.
Remove-Item Env:PLANHUB_ADMIN_USERNAME, Env:PLANHUB_ADMIN_EMAIL, Env:PLANHUB_ADMIN_PASSWORD -ErrorAction SilentlyContinue

Write-Host "Configuración de Supabase y herramientas de desarrollo completas."
Write-Host "Proyecto: $($env:SUPABASE_URL)"
if ($WhatsApp) { Write-Host "Variables de WhatsApp Business completas. Phone Number ID: $($env:WHATSAPP_PHONE_NUMBER_ID)" }

if ($CheckOnly) {
    Write-Host "Comprobación de configuración local completada."
    exit 0
}

Push-Location -LiteralPath $PSScriptRoot
try {
    & $maven spring-boot:run
    $result = $LASTEXITCODE
} finally {
    Pop-Location
}
exit $result
