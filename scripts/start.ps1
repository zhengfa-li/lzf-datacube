[CmdletBinding()]
param([switch]$NoWeb)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot\..").Path
$runtime = Join-Path $root '.runtime'
$null = New-Item -ItemType Directory -Path $runtime -Force
. "$PSScriptRoot\jdk.ps1"
$java = Join-Path (Get-DataxJavaHome) 'bin\java.exe'
if ($env:DATAX_JAVA) {
    if (-not (Test-Path -LiteralPath $env:DATAX_JAVA -PathType Leaf) -or
        (& $env:DATAX_JAVA --version | Select-Object -First 1) -notmatch '^(?:openjdk|java) 25(?:\.|\s|$)') {
        throw 'Set DATAX_JAVA to the JDK 25 java.exe, or unset it to use the worker JVM.'
    }
}
if (-not $env:DATAX_HOME) { & "$root\datax.service\scripts\prepare-datax.ps1" }
$apiPort = if ($env:API_PORT) { [int]$env:API_PORT } else { 8090 }
$modules = @('datax.service','datax.api')
foreach ($module in $modules) {
    if (-not (Test-Path "$root\$module\target\$module.jar")) { throw 'Run scripts\build.ps1 first.' }
}
if (-not $NoWeb) {
    $node = (Get-Command node.exe -ErrorAction Stop).Source
    if (-not (Test-Path "$root\datax.web\dist\index.html")) { throw 'Build the web app first.' }
}

function Start-DataxModule([string]$module, [string]$exe, [string]$cwd, [string[]]$options, [int]$port) {
    $state = Join-Path $runtime "$module.pid"
    if (Test-Path $state) {
        $info = Get-Content $state -Raw | ConvertFrom-Json
        $existing = Get-Process -Id $info.id -ErrorAction SilentlyContinue
        if ($existing -and $existing.StartTime.ToFileTimeUtc().ToString() -eq $info.stamp) {
            Write-Host "$module is already running"
            return
        }
    }
    if ([Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains $port) {
        throw "Port $port is busy. Cannot start $module."
    }
    $p = Start-Process -FilePath $exe -WorkingDirectory $cwd -ArgumentList $options -PassThru -WindowStyle Hidden -RedirectStandardOutput "$runtime\$module.log" -RedirectStandardError "$runtime\$module.err.log"
    @{id=$p.Id; stamp=$p.StartTime.ToFileTimeUtc().ToString()} | ConvertTo-Json | Set-Content -Encoding ascii -LiteralPath $state
    Write-Host "Starting $module (PID $($p.Id))"
}

Start-DataxModule 'datax.service' $java "$root\datax.service" @('-Dfile.encoding=UTF-8','-jar','target/datax.service.jar') 8091
Start-DataxModule 'datax.api' $java "$root\datax.api" @('-Dfile.encoding=UTF-8','-jar','target/datax.api.jar') $apiPort
if (-not $NoWeb) {
    if (-not $env:DATAX_API_URL) { $env:DATAX_API_URL = "http://127.0.0.1:$apiPort" }
    Start-DataxModule 'datax.web' $node "$root\datax.web" @('node_modules/vite/bin/vite.js','preview') 5173
}
$endpoint = if ($NoWeb) { "http://127.0.0.1:$apiPort" } else { 'http://127.0.0.1:5173' }
$deadline = [DateTime]::UtcNow.AddSeconds(150)
do {
    try {
        $reply = Invoke-RestMethod "$endpoint/api/health" -TimeoutSec 4
        if ($reply.data.ready) {
            Write-Host "DataX ready at $endpoint"
            return
        }
    } catch { }
    Start-Sleep -Seconds 2
} while ([DateTime]::UtcNow -lt $deadline)
throw "Startup timed out. Check logs under $runtime"
