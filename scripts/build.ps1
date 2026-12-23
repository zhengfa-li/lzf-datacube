[CmdletBinding()]
param([switch]$Offline, [switch]$LegacyMySql, [string]$Repository)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot\..").Path
. "$PSScriptRoot\jdk.ps1"
$previousJava = $env:JAVA_HOME
Push-Location -LiteralPath $root
try {
    $env:JAVA_HOME = Get-DataxJavaHome
    $options = @('-B','-ntp','clean','verify')
    if ($LegacyMySql) { $options += '-Plegacy-mysql' }
    if ($Repository) { $options += "-Dmaven.repo.local=$Repository" }
    if ($Offline) { $options += '-o' }
    & "$root\mvnw.cmd" @options
    if ($LASTEXITCODE -ne 0) { throw 'Backend verification failed' }
    # The two deployables must select the same checked DataX drivers, including legacy builds.
    $drivers = Get-Content -LiteralPath "$root\datax.api\target\classes\datax-jdbc.properties" -Raw
    $workerDrivers = Get-Content -LiteralPath "$root\datax.service\target\classes\datax-jdbc.properties" -Raw
    if ($drivers -cne $workerDrivers) { throw 'API and worker JDBC driver versions differ.' }
    $versions = ConvertFrom-StringData -StringData $drivers
    $manifest = Get-Content -LiteralPath "$root\datax.service\scripts\prepare-datax.ps1" -Raw
    foreach ($driver in "com.mysql:mysql-connector-j:$($versions.mysql)", "org.postgresql:postgresql:$($versions.postgresql)") {
        if ($manifest -notmatch ('(?m)^\s*driver\s+' + [regex]::Escape($driver) + '\s+[0-9A-F]{64}\s*$')) {
            throw "DataX driver not pinned in prepare-datax.ps1: $driver"
        }
    }
    Set-Location -LiteralPath "$root\datax.web"
    $npmArgs = @('ci','--no-audit','--no-fund')
    if ($Offline) { $npmArgs += '--offline' }
    & npm.cmd @npmArgs
    if ($LASTEXITCODE -ne 0) { throw 'npm ci failed' }
    & npm.cmd test
    if ($LASTEXITCODE -ne 0) { throw 'Web tests failed' }
    & npm.cmd run build
    if ($LASTEXITCODE -ne 0) { throw 'Web build failed' }
} finally {
    $env:JAVA_HOME = $previousJava
    Pop-Location
}
