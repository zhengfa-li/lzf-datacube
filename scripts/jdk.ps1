# Prefer a project-specific JDK without changing the system installation.
function Get-DataxJavaHome {
    $jdk = if ($env:JAVA25_HOME) { $env:JAVA25_HOME } elseif ($env:JAVA_HOME) { $env:JAVA_HOME }
    else { Split-Path -Parent (Split-Path -Parent (Get-Command javac.exe -ErrorAction Stop).Source) }
    $compiler = Join-Path $jdk 'bin\javac.exe'
    if (-not (Test-Path -LiteralPath $compiler) -or (& $compiler -version) -notmatch '^javac 25(?:\.|$)') {
        throw 'Set JAVA25_HOME or JAVA_HOME to a JDK 25 installation.'
    }
    return (Resolve-Path -LiteralPath $jdk).Path
}
