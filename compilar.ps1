[CmdletBinding()]
param([switch]$Preparar)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$cache = Join-Path $PSScriptRoot '.tools'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

function Install-PlanHubZip {
    param([string]$Title,[string]$Uri,[string]$Hash,[string]$Algorithm,[string]$Tool)
    if ($Uri -notmatch '^https://' -or $Hash -notmatch '^[a-fA-F0-9]{64,128}$') { throw "Origen o suma no valida de $Title" }
    $archive = Join-Path $cache "$Title.zip"
    Write-Host "Descargando $Title para este usuario..."
    Invoke-WebRequest -UseBasicParsing -Uri $Uri -OutFile $archive
    if ((Get-FileHash -LiteralPath $archive -Algorithm $Algorithm).Hash -ne $Hash) { throw "Fallo la verificacion de $Title" }
    $dest = Join-Path $cache $Title
    Expand-Archive -LiteralPath $archive -DestinationPath $dest -Force
    $exe = Get-ChildItem -LiteralPath $dest -Recurse -File -Filter $Tool | Select-Object -First 1
    if (!$exe) { throw "$Tool ausente" }
    return $exe.DirectoryName
}

function Add-PlanHubTool {
    param([string]$Directory)
    if ($Directory -and (Test-Path -LiteralPath $Directory)) { $env:Path = "$Directory;$env:Path" }
}

if ($env:JAVA_HOME) { Add-PlanHubTool "$env:JAVA_HOME\bin" }
if ($env:MAVEN_HOME) { Add-PlanHubTool "$env:MAVEN_HOME\bin" }
if (Test-Path -LiteralPath $cache) {
    foreach ($tool in @('javac.exe', 'mvn.cmd', 'node.exe')) {
        $found = Get-ChildItem -LiteralPath $cache -Recurse -File -Filter $tool | Select-Object -First 1
        if ($found) { Add-PlanHubTool $found.DirectoryName }
    }
}
if ($Preparar) {
    New-Item -ItemType Directory -Path $cache -Force | Out-Null
    if (!(Get-Command javac.exe -ErrorAction SilentlyContinue) -or (javac.exe -version) -notmatch '^javac 21\.') {
        $assets = Invoke-RestMethod -Uri 'https://api.adoptium.net/v3/assets/latest/21/hotspot?architecture=x64&image_type=jdk&os=windows&vendor=eclipse'
        $jdk = $assets[0].binary.package
        Add-PlanHubTool (Install-PlanHubZip 'jdk21' $jdk.link $jdk.checksum 'SHA256' 'javac.exe')
    }
    if (!(Get-Command mvn.cmd -ErrorAction SilentlyContinue)) {
        $maven = 'https://archive.apache.org/dist/maven/maven-3/3.9.11/binaries/apache-maven-3.9.11-bin.zip'
        $digest = Invoke-WebRequest -UseBasicParsing -Uri "$maven.sha512"
        $text = [System.Text.Encoding]::ASCII.GetString($digest.RawContentStream.ToArray())
        $hash = [regex]::Match($text, '[0-9a-fA-F]{128}').Value
        Add-PlanHubTool (Install-PlanHubZip 'maven' $maven $hash 'SHA512' 'mvn.cmd')
    }
    if (!(Get-Command npm.cmd -ErrorAction SilentlyContinue) -or (node.exe -v) -notmatch '^v(22|24|26)\.') {
        $version = (Invoke-RestMethod -Uri 'https://nodejs.org/dist/index.json' | ForEach-Object { $_ } |
            Where-Object { $_.version -like 'v24.*' -and $_.files -contains 'win-x64-zip' } | Select-Object -First 1).version
        $dist = "https://nodejs.org/dist/$version"
        $file = "node-$version-win-x64.zip"
        $digest = Invoke-WebRequest -UseBasicParsing -Uri "$dist/SHASUMS256.txt"
        $checksums = [System.Text.Encoding]::ASCII.GetString($digest.RawContentStream.ToArray())
        $line = $checksums -split "`n" | Where-Object { $_.Trim().EndsWith(" $file") } | Select-Object -First 1
        $hash = [regex]::Match([string]$line, '^[0-9a-fA-F]{64}').Value
        Add-PlanHubTool (Install-PlanHubZip 'node24' "$dist/$file" $hash 'SHA256' 'node.exe')
    }
}
$failures = @()
$agent = Join-Path $PSScriptRoot 'agent'
$python = Join-Path $agent '.venv\Scripts\python.exe'
Push-Location $agent
try {
    if (!(Test-Path -LiteralPath $python) -and $Preparar) {
        if (Get-Command py.exe -ErrorAction SilentlyContinue) { & py.exe -3.12 -m venv .venv }
        else { & python.exe -m venv .venv }
        if ($LASTEXITCODE -ne 0) { throw 'Se necesita Python 3.12' }
        & $python -m pip install -r requirements.txt -r requirements-bim.txt
        if ($LASTEXITCODE -ne 0) { throw 'Error instalando las dependencias del agente' }
    }
    if (!(Test-Path -LiteralPath $python)) { throw 'Falta el entorno de agent. Ejecuta compilar.cmd -Preparar' }
    & $python -m compileall -q app tests iniciar.py generar_key.py publicar.py validar.py
    if ($LASTEXITCODE -ne 0) { throw 'Fallo la compilacion de Python.' }
    & $python -X utf8 validar.py
    if ($LASTEXITCODE -ne 0) { throw 'Fallo la validacion del agente. Revisa el ultimo resultado.log en agent\data.' }
} finally { Pop-Location }

if ((Get-Command javac.exe -ErrorAction SilentlyContinue) -and (Get-Command mvn.cmd -ErrorAction SilentlyContinue)) {
    $env:JAVA_HOME = Split-Path (Split-Path (Get-Command javac.exe).Source)
    Push-Location (Join-Path $PSScriptRoot 'back')
    try {
        & mvn.cmd -B clean verify
        if ($LASTEXITCODE -ne 0) { $failures += 'Maven' }
    } finally { Pop-Location }
} else { $failures += 'Faltan JDK 21 o Maven' }

if (Get-Command npm.cmd -ErrorAction SilentlyContinue) {
    Push-Location (Join-Path $PSScriptRoot 'front')
    try {
        & npm.cmd ci --no-audit --no-fund
        if ($LASTEXITCODE -eq 0) { & npm.cmd run build }
        if ($LASTEXITCODE -ne 0) { $failures += 'Angular' }
    } finally { Pop-Location }
} else { $failures += 'Faltan Node y npm' }

if ($failures.Count) { throw ("Compilacion incompleta. " + ($failures -join ', ') + ". Usa -Preparar para obtener las herramientas locales.") }
Write-Host 'Compilacion terminada en back\target y front\dist.'
