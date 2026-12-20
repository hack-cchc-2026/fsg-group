[CmdletBinding()]
param([switch]$Compilar, [switch]$ValidarAgente)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$back = Join-Path $root 'back'
$agentDir = Join-Path $root 'agent'
$python = Join-Path $agentDir '.venv\Scripts\python.exe'
$front = Join-Path $root 'front'
$tools = Join-Path $root '.tools'
$jar = Join-Path $back 'target\planhub-core-0.1.0-SNAPSHOT.jar'
$ng = Join-Path $front 'dist\planhub\browser\index.html'
$vite = Join-Path $front 'node_modules\vite\package.json'

if ($Compilar -or !(Test-Path -LiteralPath $jar) -or !(Test-Path -LiteralPath $ng) -or !(Test-Path -LiteralPath $vite) -or !(Test-Path -LiteralPath $python)) {
    & (Join-Path $root 'compilar.cmd') -Preparar
    if ($LASTEXITCODE -ne 0) { throw "No se completo la compilacion" }
} elseif ($ValidarAgente) {
    & $python -X utf8 (Join-Path $agentDir 'validar.py')
    if ($LASTEXITCODE -ne 0) { throw 'Fallo la validacion del agente. Revisa el ultimo resultado.log en agent\data.' }
}
if (Test-Path -LiteralPath $tools) {
    foreach ($tool in @('javac.exe','node.exe')) {
        $file = Get-ChildItem -LiteralPath $tools -Recurse -Filter $tool -File | Select-Object -First 1
        if ($file) { $env:Path = "$($file.DirectoryName);$env:Path" }
    }
}
if ($env:JAVA_HOME -and !(Test-Path -LiteralPath "$tools\jdk21")) { $env:Path = "$env:JAVA_HOME\bin;$env:Path" }
$java = Join-Path (Split-Path (Get-Command javac.exe).Source) 'java.exe'
$node = (Get-Command node.exe).Source
$logs = Join-Path $back 'data'
New-Item -ItemType Directory -Path $logs -Force | Out-Null
foreach ($port in @(4200,8080,8020)) {
    if ([System.Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains $port) {
        throw "Puerto $port ocupado. Cierra la instancia anterior."
    }
}
# La prueba local no lee credenciales de Supabase. Frontend y API usan interfaces de loopback.
$ui = Start-Process -FilePath $node -ArgumentList 'preview.mjs' -WorkingDirectory $front -WindowStyle Hidden -PassThru -RedirectStandardOutput "$logs\angular.log" -RedirectStandardError "$logs\angular-error.log"
try {
    $configFile = Join-Path $back '.env.local'
    if (Test-Path -LiteralPath $configFile) {
        foreach ($line in Get-Content -LiteralPath $configFile) {
            if ($line -match '^(PLANOS_API_URL|PLANOS_API_KEY|PLANOS_MAX_BYTES)=(.*)$') {
                [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2].Trim(), 'Process')
            }
        }
    }
    $env:PLANOS_API_URL = 'http://127.0.0.1:8020/api/v1'
    $key = & $python -c "import sys;from dotenv import dotenv_values;print(dotenv_values(sys.argv[1]).get('BACKEND_API_KEY') or '')" (Join-Path $agentDir '.env')
    if (!$key) { throw 'Falta BACKEND_API_KEY. Ejecuta agent/generar_key.py.' }
    $env:PLANOS_API_KEY = $key
    $env:BACKEND_API_KEY = $key
    $agentProcess = Start-Process -FilePath $python -ArgumentList 'iniciar.py' -WorkingDirectory $agentDir -WindowStyle Hidden -PassThru -RedirectStandardOutput "$logs\agent.log" -RedirectStandardError "$logs\agent-error.log"
    $connected = $false
    for ($i=0; $i -lt 60; $i++) {
        if ($agentProcess.HasExited) { break }
        try {
            $health = Invoke-RestMethod -Uri "$env:PLANOS_API_URL/health" -Headers @{'X-API-Key'=$key} -TimeoutSec 2
            if ($health.status -eq 'ok') { $connected = $true; break }
        } catch { Start-Sleep -Seconds 1 }
    }
    if (!$connected) { throw 'FastAPI no responde. Revisa back/data/agent-error.log.' }
    if (!$health.claude_configured) { Write-Warning 'Falta ANTHROPIC_API_KEY en agent/.env.' }
    $env:SPRING_PROFILES_ACTIVE = 'local'
    $env:DATABASE_URL = 'jdbc:h2:file:./data/planhub-prueba'
    $env:DATABASE_USERNAME = 'sa'
    $env:DATABASE_PASSWORD = ''
    $env:STORAGE_PROVIDER = 'local'
    $env:STORAGE_DIRECTORY = './data/prueba-pdfs'
    $env:SERVER_ADDRESS = '127.0.0.1'
    $env:SERVER_PORT = '8080'
    $env:PLANHUB_ADMIN_USERNAME = 'adminlocal'
    $env:PLANHUB_ADMIN_EMAIL = 'adminlocal@planhub.local'
    $passFile = Join-Path $logs 'adminlocal.txt'
    if (!(Test-Path -LiteralPath $passFile)) {
        [IO.File]::WriteAllText($passFile, [guid]::NewGuid().ToString('N'))
    }
    $env:PLANHUB_ADMIN_PASSWORD = [IO.File]::ReadAllText($passFile).Trim()
    $api = Start-Process -FilePath $java -ArgumentList '-jar target/planhub-core-0.1.0-SNAPSHOT.jar' -WorkingDirectory $back -WindowStyle Hidden -PassThru -RedirectStandardOutput "$logs\spring.log" -RedirectStandardError "$logs\spring-error.log"
    $ready = $false
    for ($i=0; $i -lt 120; $i++) {
        if ($api.HasExited -or $ui.HasExited -or $agentProcess.HasExited) { break }
        try {
            $reply = Invoke-WebRequest -UseBasicParsing -Uri 'http://127.0.0.1:4200/' -TimeoutSec 3
            $body = @{identifier=$env:PLANHUB_ADMIN_USERNAME;password=$env:PLANHUB_ADMIN_PASSWORD} | ConvertTo-Json
            $login = Invoke-RestMethod -Uri 'http://127.0.0.1:4200/api/auth/login' -Method Post -Body $body -ContentType 'application/json' -TimeoutSec 3
            if ($reply.StatusCode -eq 200 -and $login.accessToken) { $ready = $true; break }
        } catch { Start-Sleep -Seconds 1 }
    }
    if (!$ready) { throw "Fallo el inicio local. Revisa los logs en back\data." }
    Write-Host 'Listo en http://127.0.0.1:4200/ con el usuario adminlocal.'
    Write-Host 'La clave de prueba se guarda en back\data\adminlocal.txt. Ctrl+C para detener.'
    Write-Host 'Los datos quedan en H2. Analizar un PDF o preguntar en el chat consume API real.'
    while (!$ui.HasExited -and !$api.HasExited -and !$agentProcess.HasExited) { Start-Sleep -Seconds 1 }
} finally {
    # El python.exe del entorno virtual de Windows puede crear un proceso hijo.
    if ($agentProcess -and !$agentProcess.HasExited) {
        & taskkill.exe /PID $agentProcess.Id /T /F | Out-Null
    }
    foreach ($process in @($ui,$api)) {
        if ($process -and !$process.HasExited) { Stop-Process -Id $process.Id -ErrorAction SilentlyContinue }
    }
}
