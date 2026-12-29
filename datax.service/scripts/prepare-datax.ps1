# Build a small DataX distribution from a read-only upstream checkout.
[CmdletBinding()]
param(
    [string]$Source,
    [string]$PostgisDirectory,
    [string]$Repository = "$HOME\.m2\repository",
    [string]$Mirror = 'https://repo.maven.apache.org/maven2',
    [switch]$Rebuild
)

$ErrorActionPreference = 'Stop'
$project = (Resolve-Path -LiteralPath "$PSScriptRoot\..").Path
$runtime = Join-Path $project '.runtime'
$target = Join-Path $runtime 'datax'
$marker = '.datax-demo'
$pgVersion = '42.7.15'
$revision = '429f5e19366cd022520e4e48ab9df1e1ff5d840f' # DataX v3.0.9-20261221
$jdbcValues = Join-Path $PSScriptRoot 'JdbcValues.java'
$distribution = "DataX 3.0.9 / JDK 25 / $((Get-FileHash -LiteralPath $PSCommandPath).Hash) / $((Get-FileHash -LiteralPath $jdbcValues).Hash)"
if (Test-Path -LiteralPath $target) {
    if (-not (Test-Path -LiteralPath "$target\$marker" -PathType Leaf)) {
        throw "Existing distribution at $target is not managed by this script. Set DATAX_HOME to use it directly."
    }
    $required = @(
        'lib\datax-core.jar'
        'conf\core.json'
        'plugin\reader\postgresqlreader\libs\postgis-jdbc-2025.1.1.jar'
        'plugin\reader\postgresqlreader\libs\postgis-geometry-2025.1.1.jar'
        foreach ($type in 'reader', 'writer') {
            $pg = "plugin\$type\postgresql$type"
            $mysql = "plugin\$type\mysql$type"
            "$pg\plugin.json"
            "$pg\postgresql$type.jar"
            "$pg\ext_libs\postgresql-$pgVersion.jar.candidate"
            "$mysql\plugin.json"
            "$mysql\mysql$type.jar"
            "$mysql\ext_libs\mysql-connector-j-26.10.0.jar.candidate"
            "$mysql\ext_libs\mysql-connector-j-8.0.33.jar.candidate"
        }
    )
    $missing = $required | Where-Object { -not (Test-Path -LiteralPath "$target\$_" -PathType Leaf) }
    if ($missing -or (Get-Content -LiteralPath "$target\$marker" -TotalCount 1) -ne $distribution) {
        Write-Host 'Rebuilding managed DataX distribution for JDK 25'
        $Rebuild = $true
    }
    if (-not $Rebuild) {
        Write-Host "Using $target (pass -Rebuild to rebuild)"
        return
    }
}
if (-not $Source) {
    $Source = Join-Path $runtime "DataX-$revision"
    if (-not (Test-Path -LiteralPath "$Source\.extracted")) {
        $null = New-Item -ItemType Directory -Path $runtime -Force
        $archive = Join-Path $runtime "DataX-$revision.zip"
        $sha256 = 'FF99A177D3320852608A4B816BD72A08A28D8EB21224A1312EE50100C1C9DF96'
        if (-not (Test-Path -LiteralPath $archive) -or (Get-FileHash -LiteralPath $archive).Hash -ne $sha256) {
            Write-Host 'Downloading DataX 3.0.9 source from github.com/alibaba/DataX'
            Invoke-WebRequest -UseBasicParsing -Uri "https://codeload.github.com/alibaba/DataX/zip/$revision" -OutFile $archive -TimeoutSec 180
            if ((Get-FileHash -LiteralPath $archive).Hash -ne $sha256) { throw 'DataX source checksum mismatch.' }
        }
        $entries = 'common','core','transformer','plugin-rdbms-util','mysqlreader','mysqlwriter',
            'postgresqlreader','postgresqlwriter','streamreader','streamwriter','NOTICE','license.txt' |
            ForEach-Object { "DataX-$revision/$_" }
        & tar.exe -xf $archive -C $runtime @entries
        if ($LASTEXITCODE -ne 0) { throw 'Failed to extract DataX source.' }
        Set-Content -LiteralPath "$Source\.extracted" -Value $revision
    }
}
$Source = (Resolve-Path -LiteralPath $Source).Path
if ($project.StartsWith("$Source\", [StringComparison]::OrdinalIgnoreCase) -or $project -eq $Source) {
    throw 'The build directory must be outside of the upstream checkout.'
}
if (-not (Test-Path "$Source\common\src\main\java\com\alibaba\datax\common\util\DriverLoader.java") -or
    -not (Test-Path "$Source\postgresqlwriter\src\main\java\com\alibaba\datax\plugin\writer\postgresqlwriter\PostgresqlWriterUtil.java")) {
    throw 'DataX source lacks selectable JDBC drivers or PostgreSQL upsert. Use v3.0.9-20261221 or omit -Source.'
}
. "$project\..\scripts\jdk.ps1"
$jdk = Get-DataxJavaHome
$build = Join-Path $runtime ('build-' + [guid]::NewGuid().ToString('N').Substring(0,8))
$dist = "$build\datax"
$utf8 = New-Object System.Text.UTF8Encoding($false)

# Pin the same artifacts and checksums for offline and online builds.
$artifacts = @'
    core com.alibaba.fastjson2:fastjson2:2.0.67 4826596715063E3A4F239C50EF2A7E1161CA8AA508EBC25DB32CE42F080D30CC
    core org.apache.commons:commons-lang3:3.22.0 2EA88052C8662BF51874F4159467BA24B040B22DFD54D2596E11936896C76192
    core commons-io:commons-io:2.22.0 2B9A7B1F726FB86216DBD2C8321EABE0221DBD5B1BE81C18E1CB53811B104758
    core org.slf4j:slf4j-api:2.0.20 7E1446499B359675D8AABE6AF2DE86B85E72AE8A2A932C0B40D0E5BA57097439
    core ch.qos.logback:logback-classic:1.6.10 52EA65ABEB5BDAB25BB73CC61C23D3FEB43EA07DFC5E4624CFB5B5D1A35CBD97
    core ch.qos.logback:logback-core:1.6.10 9660E4E3D62E0F10624C1E0ED441870D3AF656A95E2A69ADF6A96EE011151957
    core commons-lang:commons-lang:2.6 50F11B09F877C294D56F24463F47D28F929CF5044F648661C0F0CFBAE9A2F49C
    core commons-cli:commons-cli:1.11.0 8F7F8605D68E15BF32DB61EC94EAC6FDAFC51B1BDBE1E0E0802B57D23F387792
    core org.apache.httpcomponents:httpclient:4.5.14 C8BC7E1C51A6D4CE72F40D2EBBABF1C4B68BFE76E732104B04381B493478E9D6
    core org.apache.httpcomponents:httpcore:4.4.16 6C9B3DD142A09DC468E23AD39AAD6F75A0F2B85125104469F026E52A474E464F
    core commons-logging:commons-logging:1.4.0 D175DBD751DD782A63BDE28C7A039520E971F25E84B79C19B8435EDC3603E0DC
    core commons-codec:commons-codec:1.23.0 47504A3CE71D73A1B0AF07675546B8D8C5AF87F82EF12B6381F9EB3C17DD5A5B
    core org.apache.groovy:groovy:6.0.2 B5459C0955F0FCB9C393E394EEF63DE03F82F6AAFB83D93699A5AAC380AF8654
    plugin com.alibaba:druid:1.2.28 C4CEC3792390A2BBE6020D59BE52160FD38D15DE0F00DC52702EB91128C695A5
    plugin com.google.guava:guava:33.8.0-jre 97B79EC3F2C0A6313A0C2DF51CE1ABDF8907E6531803467B81EFCAAF99B35161
    plugin com.google.guava:failureaccess:1.0.3 CBFC3906B19B8F55DD7CFD6DFE0AA4532E834250D7F080BD8D211A3E246B59CB
    postgis net.postgis:postgis-jdbc:2025.1.1 1E5B4440471F76E577DD0A66F0B5CDF35481D79DF9DB92591F7EA25C3AF5E5B5
    postgis net.postgis:postgis-geometry:2025.1.1 0711B26B2D0C2BE7F5C11B246D914FBA7D3B7CC4B688EF68559422BCE693230D
    driver com.mysql:mysql-connector-j:26.10.0 CEF70CAF532833C9AB8F41F74773CE22C08BF503FAD215C9C2EE1E9DB87E759E
    driver com.mysql:mysql-connector-j:8.0.33 E2A3B2FC726A1AC64E998585DB86B30FA8BF3F706195B78BB77C5F99BF877BD9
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
    & "$jdk\bin\jar.exe" cf $file @paths
    if ($LASTEXITCODE -ne 0) { throw "Failed to assemble $file" }
}

# Fail the build if a different upstream revision no longer has the expected JDBC conversion.
function Update-DataxSource([string]$text, [string]$before, [string]$after) {
    if ($text.IndexOf($before, [StringComparison]::Ordinal) -lt 0 -or
        $text.IndexOf($before, [StringComparison]::Ordinal) -ne $text.LastIndexOf($before, [StringComparison]::Ordinal)) {
        throw "Unexpected DataX source near '$before'. Use v3.0.9-20261221."
    }
    return $text.Replace($before, $after)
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
    Copy-Item -LiteralPath $jdbcValues -Destination "$build\src\com\alibaba\datax\common\element"
    $sourceRoot = "$build\src\"
    $sources = foreach ($file in (Get-ChildItem -Path $sourceRoot -Recurse -File)) {
        $relative = $file.FullName.Substring($sourceRoot.Length)
        if ($file.Extension -eq '.java') {
            # Adapt only the staged sources. JDK 25 also declares java.lang.Record.
            $text = [IO.File]::ReadAllText($file.FullName)
            $adapted = $text.Replace('import org.postgis.PGgeometry;', 'import net.postgis.jdbc.PGgeometry;')
            $adapted = $adapted -replace '(?m)^import com\.alibaba\.datax\.common\.element\.\*;', "import com.alibaba.datax.common.element.*;`nimport com.alibaba.datax.common.element.Record;"
            if ($file.Name -eq 'CommonRdbmsReader.java') {
                $adapted = Update-DataxSource $adapted 'new DateColumn(rs.getTime(i))' 'com.alibaba.datax.common.element.JdbcValues.readTime(rs, i, metaData.getColumnTypeName(i), dataBaseType == DataBaseType.MySql)'
                $adapted = Update-DataxSource $adapted 'new BoolColumn(rs.getBoolean(i))' 'com.alibaba.datax.common.element.JdbcValues.readBoolean(rs, i)'
            }
            if ($file.Name -eq 'CommonRdbmsWriter.java') {
                $adapted = Update-DataxSource $adapted 'switch (columnSqltype) {' @'
if (com.alibaba.datax.common.element.JdbcValues.bind(preparedStatement, columnIndex + 1, columnSqltype, typeName, column)) {
                return preparedStatement;
            }
            switch (columnSqltype) {
'@
            }
            if ($adapted -cne $text) { [IO.File]::WriteAllText($file.FullName, $adapted, $utf8) }
            'src/' + $relative.Replace('\','/')
        }
        if ($file.Extension -eq '.properties') {
            $resource = "$build\classes\$relative"
            $null = New-Item -ItemType Directory -Path (Split-Path $resource) -Force
            $content = [IO.File]::ReadAllText($file.FullName).Replace('$' + '{datax.version}', '3.0.9')
            [IO.File]::WriteAllText($resource, $content, $utf8)
        }
    }
    [IO.File]::WriteAllLines("$build\sources.txt", [string[]]$sources, $utf8)
    Push-Location -LiteralPath $build
    try {
        & "$jdk\bin\javac.exe" --release 25 -proc:none -encoding UTF-8 -cp "datax/lib/*;plugin/*;postgis/*;driver/postgresql-$pgVersion.jar" -d classes '@sources.txt'
        if ($LASTEXITCODE -ne 0) { throw 'DataX compilation failed. Use a JDK 25 installation.' }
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
        & "$jdk\bin\java.exe" '-Dfile.encoding=UTF-8' "-Ddatax.home=$dist" "-Dlogback.configurationFile=$dist\conf\logback.xml" -cp 'lib/*' com.alibaba.datax.core.Engine -mode standalone -jobid -1 -job "$dist\job\job.json" > "$build\smoke.log"
        if ($LASTEXITCODE -ne 0) {
            Get-Content "$build\smoke.log" -Tail 60 | Out-Host
            throw 'The upstream DataX stream smoke test failed.'
        }
        [IO.File]::WriteAllText("$dist\$marker", "$distribution`n$Source", $utf8)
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
