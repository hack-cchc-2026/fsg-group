[CmdletBinding()]
param([switch]$Compilar, [switch]$ValidarAgente, [switch]$Supabase)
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
# Sin -Supabase la prueba no lee credenciales de Supabase. Frontend y API usan interfaces de loopback.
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
    $env:SERVER_ADDRESS = '127.0.0.1'
    $env:SERVER_PORT = '8080'
    if ($Supabase) {
        # Datos, cuentas y PDF en Supabase. No se crea ninguna base ni carpeta de PDF local.
        $needed = @('SUPABASE_URL','SUPABASE_PUBLISHABLE_KEY','SUPABASE_SECRET_KEY','DATABASE_URL','DATABASE_USERNAME','DATABASE_PASSWORD')
        # Opcionales: sin ellas el core inicia igual, pero sin envio por WhatsApp Business.
        $optional = @('SUPABASE_BUCKET','WHATSAPP_PHONE_NUMBER_ID','WHATSAPP_ACCESS_TOKEN','WHATSAPP_API_VERSION','WHATSAPP_TEMPLATE_NAME','WHATSAPP_TEMPLATE_LANGUAGE')
        if (Test-Path -LiteralPath $configFile) {
            foreach ($line in Get-Content -LiteralPath $configFile) {
                $parts = $line -split '=', 2
                if ($parts.Count -eq 2 -and ($needed + $optional) -contains $parts[0].Trim() -and $parts[1].Trim()) {
                    [Environment]::SetEnvironmentVariable($parts[0].Trim(), $parts[1].Trim(), 'Process')
                }
            }
        }
        $missing = @($needed | Where-Object { [string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($_, 'Process')) })
        if ($missing.Count) { throw "Faltan en back\.env.local: $($missing -join ', '). Sin esos datos no se inicia, para no crear otra base." }
        if ($env:DATABASE_URL -notmatch '^jdbc:postgresql:') { throw 'DATABASE_URL debe ser la URL JDBC de PostgreSQL de Supabase.' }
        $env:SPRING_PROFILES_ACTIVE = 'supabase'
        if (!$env:SUPABASE_BUCKET) { $env:SUPABASE_BUCKET = 'plans' }
        # La misma comprobacion que hace el core al iniciar.
        $whatsapp = $env:WHATSAPP_ACCESS_TOKEN -and $env:WHATSAPP_PHONE_NUMBER_ID -match '^[0-9]+$' -and (!$env:WHATSAPP_API_VERSION -or $env:WHATSAPP_API_VERSION -match '^v[0-9]+\.[0-9]+$')
        # Las cuentas ya existen en Supabase Auth. El almacenamiento lo fija el perfil.
        Remove-Item Env:PLANHUB_ADMIN_USERNAME, Env:PLANHUB_ADMIN_EMAIL, Env:PLANHUB_ADMIN_PASSWORD, Env:STORAGE_PROVIDER, Env:STORAGE_DIRECTORY -ErrorAction SilentlyContinue
    } else {
        $env:SPRING_PROFILES_ACTIVE = 'local'
        $env:DATABASE_URL = 'jdbc:h2:file:./data/planhub-prueba'
        $env:DATABASE_USERNAME = 'sa'
        $env:DATABASE_PASSWORD = ''
        $env:STORAGE_PROVIDER = 'local'
        $env:STORAGE_DIRECTORY = './data/prueba-pdfs'
        $env:PLANHUB_ADMIN_USERNAME = 'adminlocal'
        $env:PLANHUB_ADMIN_EMAIL = 'adminlocal@planhub.local'
        $passFile = Join-Path $logs 'adminlocal.txt'
        if (!(Test-Path -LiteralPath $passFile)) {
            [IO.File]::WriteAllText($passFile, [guid]::NewGuid().ToString('N'))
        }
        $env:PLANHUB_ADMIN_PASSWORD = [IO.File]::ReadAllText($passFile).Trim()
    }
    $api = Start-Process -FilePath $java -ArgumentList '-jar target/planhub-core-0.1.0-SNAPSHOT.jar' -WorkingDirectory $back -WindowStyle Hidden -PassThru -RedirectStandardOutput "$logs\spring.log" -RedirectStandardError "$logs\spring-error.log"
    $ready = $false
    for ($i=0; $i -lt 120; $i++) {
        if ($api.HasExited -or $ui.HasExited -or $agentProcess.HasExited) { break }
        try {
            $reply = Invoke-WebRequest -UseBasicParsing -Uri 'http://127.0.0.1:4200/' -TimeoutSec 3
            if ($Supabase) {
                # Sin sesion el core responde 401. Cualquier otro codigo indica que aun no inicia.
                $alive = $false
                try { Invoke-WebRequest -UseBasicParsing -Uri 'http://127.0.0.1:4200/api/users/me' -TimeoutSec 5 | Out-Null }
                catch { $alive = $_.Exception.Response -and [int]$_.Exception.Response.StatusCode -eq 401 }
                if ($reply.StatusCode -eq 200 -and $alive) { $ready = $true; break }
                Start-Sleep -Seconds 1
                continue
            }
            $body = @{identifier=$env:PLANHUB_ADMIN_USERNAME;password=$env:PLANHUB_ADMIN_PASSWORD} | ConvertTo-Json
            $login = Invoke-RestMethod -Uri 'http://127.0.0.1:4200/api/auth/login' -Method Post -Body $body -ContentType 'application/json' -TimeoutSec 3
            if ($reply.StatusCode -eq 200 -and $login.accessToken) { $ready = $true; break }
        } catch { Start-Sleep -Seconds 1 }
    }
    if (!$ready -and $Supabase) {
        $hint = ''
        $schema = Select-String -LiteralPath "$logs\spring.log" -Pattern 'Schema validation: (.+)$' -ErrorAction SilentlyContinue | Select-Object -Last 1
        if ($schema) { $hint = " A Supabase le falta parte del esquema ($($schema.Matches[0].Groups[1].Value.Trim())). Aplica las migraciones pendientes de supabase\migrations." }
        throw "No se pudo iniciar con Supabase.$hint Revisa back\data\spring.log."
    }
    if (!$ready) { throw "Fallo el inicio local. Revisa los logs en back\data." }
    if ($Supabase) {
        Write-Host 'Listo en http://127.0.0.1:4200/. Inicia sesion con tu cuenta de PlanoManager.'
        Write-Host 'Datos, cuentas y PDF quedan en Supabase. No se crea ninguna base local. Ctrl+C para detener.'
        Write-Host 'Analizar un PDF o preguntar en el chat consume API real.'
        if ($whatsapp) { Write-Host 'WhatsApp Business: configurado.' }
        else { Write-Host 'WhatsApp Business: sin configurar. Completa WHATSAPP_PHONE_NUMBER_ID y WHATSAPP_ACCESS_TOKEN en back\.env.local y reinicia.' }
    } else {
        Write-Host 'Listo en http://127.0.0.1:4200/ con el usuario adminlocal.'
        Write-Host 'La clave de prueba se guarda en back\data\adminlocal.txt. Ctrl+C para detener.'
        Write-Host 'Los datos quedan en H2, no en Supabase. Para trabajar con Supabase usa .\iniciar.cmd.'
        Write-Host 'Analizar un PDF o preguntar en el chat consume API real.'
    }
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
