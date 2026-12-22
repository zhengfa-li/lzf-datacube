[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$runtime = Join-Path (Resolve-Path "$PSScriptRoot\..").Path '.runtime'
foreach ($module in 'datax.web','datax.api','datax.service') {
    $state = Join-Path $runtime "$module.pid"
    if (-not (Test-Path -LiteralPath $state)) { continue }
    $info = Get-Content -LiteralPath $state -Raw | ConvertFrom-Json
    $p = Get-Process -Id $info.id -ErrorAction SilentlyContinue
    $expected = if ($module -eq 'datax.web') { 'node' } else { 'java' }
    if ($p -and $p.ProcessName -eq $expected -and $p.StartTime.ToFileTimeUtc().ToString() -eq $info.stamp) {
        Stop-Process -InputObject $p -Force -ErrorAction Stop
        Write-Host "Stopped $module"
    }
    Remove-Item -LiteralPath $state
}
