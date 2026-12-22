# Build a small DataX distribution from a read-only upstream checkout.
[CmdletBinding()]
param(
    [string]$Source,
    [string]$PostgisDirectory,
    [string]$Repository = 'D:\workspace\build\repo',
    [string]$Mirror = 'https://repo.maven.apache.org/maven2',
    [switch]$Rebuild
)

$ErrorActionPreference = 'Stop'
$project = (Resolve-Path -LiteralPath "$PSScriptRoot\..").Path
$runtime = Join-Path $project '.runtime'
$target = Join-Path $runtime 'datax'
$marker = '.datax-demo'
$pgVersion = '42.7.15'
if (Test-Path -LiteralPath $target) {
    if (-not (Test-Path -LiteralPath "$target\$marker" -PathType Leaf)) {
        throw "Existing distribution at $target is not managed by this script. Set DATAX_HOME to use it directly."
    }
    $pgWriter = Join-Path $target 'plugin\writer\postgresqlwriter'
    $pgReader = Join-Path $target 'plugin\reader\postgresqlreader'
    if (-not (Test-Path -LiteralPath "$pgReader\postgresqlreader.jar") -or
        -not (Test-Path -LiteralPath "$pgReader\ext_libs\postgresql-$pgVersion.jar.candidate") -or
        -not (Test-Path -LiteralPath "$pgReader\libs\postgis-jdbc-2.5.1.jar") -or
        -not (Test-Path -LiteralPath "$pgReader\libs\postgis-geometry-2.5.1.jar") -or
        -not (Test-Path -LiteralPath "$pgWriter\postgresqlwriter.jar") -or
        -not (Test-Path -LiteralPath "$pgWriter\ext_libs\postgresql-$pgVersion.jar.candidate")) {
        Write-Host 'Upgrading managed DataX distribution to include the PostgreSQL reader and writer'
        $Rebuild = $true
    }
    if (-not $Rebuild) {
        Write-Host "Using $target (pass -Rebuild to rebuild)"
        return
    }
}
if (-not $Source) {
    $Source = Join-Path $project '..\DataX'
    if (-not (Test-Path -LiteralPath "$Source\core\src\main")) { $Source = Join-Path $project '..\..\DataX' }
}
$Source = (Resolve-Path -LiteralPath $Source).Path
if ($project.StartsWith("$Source\", [StringComparison]::OrdinalIgnoreCase) -or $project -eq $Source) {
    throw 'The build directory must be outside of the upstream checkout.'
}
$null = Get-Command javac.exe, java.exe, jar.exe -ErrorAction Stop
$build = Join-Path $runtime ('build-' + [guid]::NewGuid().ToString('N').Substring(0,8))
$dist = "$build\datax"
$utf8 = New-Object System.Text.UTF8Encoding($false)

# Runtime dependencies only. Pin versions available in the offline repository and
# verify the same hashes when resolving missing artifacts from Maven Central.
$artifacts = @'
    core com.alibaba.fastjson2:fastjson2:2.0.61 F3AD16C4CD2529D542B7CB7B91284E3001D1494C8391F3FAB235804877BC8FA5
    core org.apache.commons:commons-lang3:3.19.0 32733AB4BC90B45B63EB72677D886961003FD4ED113E07B1028F9877CB2AC735
    core commons-io:commons-io:2.14.0 E35D1DF7232568ED4B81D9A9ED94A0159B3FF6CF1915CC21EEF5CB55D7B157A2
    core org.slf4j:slf4j-api:1.7.36 D3EF575E3E4979678DC01BF1DCCE51021493B4D11FB7F1BE8AD982877C16A1C0
    core ch.qos.logback:logback-classic:1.2.13 937AFB220B91D8A394D78BEFDBF587C71AEED289D582E2A91E72A7D92172371D
    core ch.qos.logback:logback-core:1.2.13 07B1586FAF220C05821D0F3ED8E2E417E214C83F40641F76E8A90B134C31FF6B
    core commons-lang:commons-lang:2.6 50F11B09F877C294D56F24463F47D28F929CF5044F648661C0F0CFBAE9A2F49C
    core commons-cli:commons-cli:1.2 E7CD8951956D349B568B7CCFD4F5B2529A8C113E67C32B028F52FFDA371259D9
    core org.apache.httpcomponents:httpclient:4.5.14 C8BC7E1C51A6D4CE72F40D2EBBABF1C4B68BFE76E732104B04381B493478E9D6
    core org.apache.httpcomponents:httpcore:4.4.16 6C9B3DD142A09DC468E23AD39AAD6F75A0F2B85125104469F026E52A474E464F
    core commons-logging:commons-logging:1.2 DADDEA1EA0BE0F56978AB3006B8AC92834AFEEFBD9B7E4E6316FCA57DF0FA636
    core commons-codec:commons-codec:1.15 B3E9F6D63A790109BF0D056611FBED1CF69055826DEFEB9894A71369D246ED63
    core org.codehaus.groovy:groovy:3.0.19 7AD326B0A7E49791F552313E35DF7406C1A46BB6FAF7908C2ECBB74DAEFF23FB
    plugin com.alibaba:druid:1.2.28 C4CEC3792390A2BBE6020D59BE52160FD38D15DE0F00DC52702EB91128C695A5
    plugin com.google.guava:guava:18.0 D664FBFC03D2E5CE9CAB2A44FB01F1D0BF9DFEBECCC1A473B1F9EA31F79F6F99
    postgis net.postgis:postgis-jdbc:2.5.1 625EB5CBEFBF499EBA8BD3353FD53A54ADD05C2E897065E3EAB7043E8B7CB568
    postgis net.postgis:postgis-geometry:2.5.1 0DCD907DC29B31FC01D68EE240E36FAF8E3A028D3116A3BDC2235EA66AF6D26B
    driver com.mysql:mysql-connector-j:8.0.33 E2A3B2FC726A1AC64E998585DB86B30FA8BF3F706195B78BB77C5F99BF877BD9
    driver mysql:mysql-connector-java:5.1.49 5BBA9FF50E5E637A0996A730619DEE19CCAE274883A4D28C890D945252BB0E12
    driver org.postgresql:postgresql:42.7.15 9776FCA62DFC84F312D5C1AFF9791F6F3CF56D518A8ECA4A3A8DCA7A95EF8881
'@

function Copy-DataxArtifact([string]$coordinate, [string]$checksum, [string]$outDir) {
    $group, $artifact, $version = $coordinate.Split(':')
    $file = "$artifact-$version.jar"
    $path = "$($group.Replace('.','/'))/$artifact/$version/$file"
    $outFile = Join-Path $outDir $file
    if ($group -eq 'net.postgis' -and $PostgisDirectory) {
        $cached = Join-Path $PostgisDirectory $file
        if (-not (Test-Path -LiteralPath $cached -PathType Leaf)) { throw "Missing PostGIS artifact: $cached" }
    } else {
        $cached = @($Repository, "$HOME\.m2\repository") | ForEach-Object {
            Join-Path $_ $path
        } | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
    }

    if ($cached) {
        Copy-Item -LiteralPath $cached -Destination $outFile
    } else {
        Write-Host "Downloading $coordinate"
        Invoke-WebRequest -UseBasicParsing -Uri "$Mirror/$path" -OutFile $outFile -TimeoutSec 90
    }
    if ((Get-FileHash -LiteralPath $outFile -Algorithm SHA256).Hash -ne $checksum) {
        throw "Checksum mismatch for $file"
    }
}

function New-DataxJar([string]$file, [string[]]$packages) {
    [string[]]$paths = foreach ($package in $packages) { "com/alibaba/datax/$package" }
    & jar.exe cf $file @paths
    if ($LASTEXITCODE -ne 0) { throw "Failed to assemble $file" }
}

$null = New-Item -ItemType Directory -Path "$dist\lib", "$build\plugin", "$build\postgis", "$build\driver", "$build\classes", "$build\src"
try {
    Write-Host "Preparing DataX from $Source"
    foreach ($line in $artifacts.Split([char]10)) {
        $scope, $coordinate, $checksum = $line.Trim() -split '\s+'
        $outDir = if ($scope -eq 'core') { "$dist\lib" } else { "$build\$scope" }
        Copy-DataxArtifact $coordinate $checksum $outDir
    }

    # Copy only the MySQL and PostgreSQL modules used by the worker, plus the stream smoke test.
    # All compiler output, generated resources and logs stay under .runtime.
    $plugins = @{ reader = @('mysqlreader', 'postgresqlreader', 'streamreader'); writer = @('mysqlwriter', 'postgresqlwriter', 'streamwriter') }
    $modules = @('common', 'transformer', 'core', 'plugin-rdbms-util') + $plugins.reader + $plugins.writer
    foreach ($module in $modules) {
        Copy-Item -LiteralPath "$Source\$module\src\main\java\com" -Destination "$build\src" -Recurse -Force
    }
    $sourceRoot = "$build\src\"
    $sources = foreach ($file in (Get-ChildItem -Path $sourceRoot -Recurse -File)) {
        $relative = $file.FullName.Substring($sourceRoot.Length)
        if ($file.Extension -eq '.java') { 'src/' + $relative.Replace('\','/') }
        if ($file.Extension -eq '.properties') {
            $resource = "$build\classes\$relative"
            $null = New-Item -ItemType Directory -Path (Split-Path $resource) -Force
            $content = [IO.File]::ReadAllText($file.FullName).Replace('$' + '{datax.version}', '3.0')
            [IO.File]::WriteAllText($resource, $content, $utf8)
        }
    }
    [IO.File]::WriteAllLines("$build\sources.txt", [string[]]$sources, $utf8)
    Push-Location -LiteralPath $build
    try {
        & javac.exe --release 8 -proc:none -encoding UTF-8 -cp "datax/lib/*;plugin/*;postgis/*;driver/postgresql-$pgVersion.jar" -d classes '@sources.txt'
        if ($LASTEXITCODE -ne 0) { throw 'DataX compilation failed. Use a JDK 17 installation.' }
        Set-Location -LiteralPath "$build\classes"
        New-DataxJar "$dist\lib\datax-core.jar" @('common', 'transformer', 'core', 'dataxservice')
        New-DataxJar "$build\plugin\plugin-rdbms-util.jar" @('plugin/rdbms')
        foreach ($type in 'reader', 'writer') {
            foreach ($name in $plugins[$type]) {
                $plugin = "$dist\plugin\$type\$name"
                $null = New-Item -ItemType Directory -Path $plugin
                Copy-Item -Path "$Source\$name\src\main\resources\plugin*.json" -Destination $plugin
                New-DataxJar "$plugin\$name.jar" @("plugin/$type/$name")
                if ($name -ne "stream$type") {
                    Copy-Item -LiteralPath "$build\plugin" -Destination "$plugin\libs" -Recurse
                    $null = New-Item -ItemType Directory -Path "$plugin\ext_libs"
                    if ($name -eq 'postgresqlreader') {
                        Copy-Item -Path "$build\postgis\*.jar" -Destination "$plugin\libs"
                    }
                    $driverPrefix = if ($name -eq "postgresql$type") { 'postgresql' } else { 'mysql' }
                    foreach ($driver in (Get-ChildItem "$build\driver\$driverPrefix-*.jar")) {
                        Copy-Item -LiteralPath $driver.FullName -Destination "$plugin\ext_libs\$($driver.Name).candidate"
                    }
                }
            }
        }
        foreach ($folder in 'conf', 'job', 'local_storage') {
            Copy-Item -LiteralPath "$Source\core\src\main\$folder" -Destination $dist -Recurse
        }
        Copy-Item -LiteralPath "$Source\NOTICE", "$Source\license.txt" -Destination $dist

        # The worker captures and redacts stdout. Do not persist duplicate raw logs.
        $console = @'
<configuration>
    <appender name="STDOUT" class="ch.qos.logback.core.ConsoleAppender">
        <encoder><charset>UTF-8</charset><pattern>%d{HH:mm:ss.SSS} %-5level %logger{0} - %msg%n</pattern></encoder>
    </appender>
    <root level="INFO"><appender-ref ref="STDOUT"/></root>
</configuration>
'@
        [IO.File]::WriteAllText("$dist\conf\logback.xml", $console, $utf8)
        Set-Location -LiteralPath $dist
        & java.exe '-Dfile.encoding=UTF-8' "-Ddatax.home=$dist" "-Dlogback.configurationFile=$dist\conf\logback.xml" -cp 'lib/*' com.alibaba.datax.core.Engine -mode standalone -jobid -1 -job "$dist\job\job.json" > "$build\smoke.log"
        if ($LASTEXITCODE -ne 0) {
            Get-Content "$build\smoke.log" -Tail 60 | Out-Host
            throw 'The upstream DataX stream smoke test failed.'
        }
        [IO.File]::WriteAllText("$dist\$marker", $Source, $utf8)
    } finally {
        Pop-Location
    }

    # Publish only after a successful smoke test. Preserve the previous build for rollback.
    if ($Rebuild -and (Test-Path -LiteralPath "$target\$marker")) {
        $backup = 'datax-' + [DateTime]::Now.ToString('yyyyMMddHHmmss')
        Rename-Item -LiteralPath $target -NewName $backup
        Write-Host "Previous distribution saved at $runtime\$backup"
    }
    [IO.Directory]::Move($dist, $target)
    Write-Host "DataX smoke test passed. DATAX_HOME=$target"
} finally {
    $resolved = (Resolve-Path -LiteralPath $build).Path
    if ((Split-Path $resolved) -eq $runtime -and (Split-Path $resolved -Leaf) -match '^build-[0-9a-f]{8}$') {
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
