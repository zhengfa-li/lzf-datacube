[CmdletBinding()]
param([switch]$Offline)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot\..").Path
Push-Location -LiteralPath $root
try {
    $mvn = 'D:\workspace\build\maven\bin\mvn.cmd'
    if (-not (Test-Path -LiteralPath $mvn)) { $mvn = (Get-Command mvn.cmd -ErrorAction Stop).Source }
    $options = @('-B','-ntp','package')
    if (Test-Path -LiteralPath 'D:\workspace\build\repo') { $options += '-Dmaven.repo.local=D:\workspace\build\repo' }
    if ($Offline) { $options += '-o' }
    foreach ($app in 'datax.api', 'datax.service') {
        Set-Location -LiteralPath "$root\$app"
        & $mvn @options
        if ($LASTEXITCODE -ne 0) { throw "Build failed for $app" }
    }
    Set-Location -LiteralPath "$root\datax.web"
    if (-not $Offline -or -not (Test-Path 'node_modules\.bin\vite.cmd')) {
        $npmArgs = @('ci','--no-audit','--no-fund')
        if ($Offline) { $npmArgs += '--offline' }
        & npm.cmd @npmArgs
        if ($LASTEXITCODE -ne 0) { throw 'npm ci failed' }
    }
    & npm.cmd run build
    if ($LASTEXITCODE -ne 0) { throw 'Web build failed' }
} finally {
    Pop-Location
}
