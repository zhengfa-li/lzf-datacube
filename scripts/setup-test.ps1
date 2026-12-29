#Requires -Version 7.0
# Requires mysql.exe, a local MySQL 8.4 instance and the running workbench.
# This is a one-time setup. Never reuse an existing project, database or database user.
[CmdletBinding()]
param(
    [switch]$Run,
    [switch]$Smoke,
    [ValidateRange(1,65535)][int]$FixturePort = 3306,
    [ValidateRange(1,65535)][int]$ApiPort = 5173
)
$ErrorActionPreference = 'Stop'
if (-not $Run) {
    Write-Host 'Use -Run to create database test, its local account and the test workbench project.'
    return
}
if (-not $env:DB_USER -or -not $env:DB_PASSWORD) { throw 'Set DB_USER and DB_PASSWORD for setup.' }
$api = "http://127.0.0.1:$ApiPort/api"
. "$PSScriptRoot\session.ps1"
$auth = Connect-DataxApi $api
$examples = Join-Path $PSScriptRoot '..\examples'

function Invoke-DemoApi([string]$Method, [string]$Path, $Body = $null) {
    $argsApi = @{ Method=$Method; Uri="$api/$Path"; MaximumRedirection=0; TimeoutSec=40 }
    if ($null -ne $Body) {
        $argsApi.ContentType = 'application/json; charset=utf-8'
        $argsApi.Body = [Text.Encoding]::UTF8.GetBytes(($Body | ConvertTo-Json -Depth 12 -Compress))
    }
    $reply = Invoke-RestMethod @auth @argsApi
    if ($reply.code -ne 0) { throw "$Method $Path failed. $($reply.message)" }
    return $reply.data
}

function Invoke-DemoSql([string]$Sql) {
    $previous = $env:MYSQL_PWD
    try {
        $env:MYSQL_PWD = $env:DB_PASSWORD
        $OutputEncoding = [Text.UTF8Encoding]::new($false)
        $rows = $Sql | & mysql.exe --no-defaults --protocol=tcp --host=127.0.0.1 "--port=$FixturePort" "--user=$env:DB_USER" --connect-timeout=5 --batch --skip-column-names --default-character-set=utf8mb4
        if ($LASTEXITCODE) { throw 'Test database setup failed.' }
        return $rows
    } finally { $env:MYSQL_PWD = $previous }
}

if (!(Invoke-DemoApi GET health).ready) { throw 'Worker unavailable.' }
if (Invoke-DemoApi GET projects | Where-Object name -eq 'test') { throw 'Project test already exists.' }
if ((Invoke-DemoSql "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='test';") -ne '0') {
    throw 'Database test already exists.'
}
if ((Invoke-DemoSql "SELECT COUNT(*) FROM mysql.user WHERE User='datax_fixture';") -ne '0') {
    throw 'Account datax_fixture already exists.'
}

$customerSql = Get-Content "$examples\01-mysql.sql" -Encoding UTF8 -Raw
$targetSql = Get-Content "$examples\06-mysql-targets.sql" -Encoding UTF8 -Raw
$orderSql = Get-Content "$examples\03-new-orders.sql" -Encoding UTF8 -Raw
$summarySql = Get-Content "$examples\05-customer-orders.sql" -Encoding UTF8 -Raw
Invoke-DemoSql 'CREATE DATABASE test CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;'
Invoke-DemoSql $customerSql
Invoke-DemoSql $targetSql
# Only the loopback account is passed to the API. Keep administrator credentials out of the project.
$bytes = [byte[]]::new(24)
[Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
$password = [Convert]::ToBase64String($bytes) + 'X1!a'
Invoke-DemoSql "CREATE USER 'datax_fixture'@'127.0.0.1' IDENTIFIED BY '$password';
GRANT SELECT, INSERT, UPDATE, CREATE ON test.* TO 'datax_fixture'@'127.0.0.1';"
$project = Invoke-DemoApi POST projects @{name='test';description='本机 MySQL 回归示例 · 客户与订单'}
$p = $project.id
$source = Invoke-DemoApi POST sources @{
    projectId=$p; name='MySQL · 测试库'; host='127.0.0.1'; port=$FixturePort; dbType='MYSQL'
    username='datax_fixture'; password=$password; databaseName='test'; description='本机样本，来源与目标表分开'
}
$s = $source.id
$null = Invoke-DemoApi POST "sources/$s/test"
Write-Host "Created test project #$p, MySQL source #$s."
if ($Smoke) {
    $oldUser = $env:DB_USER
    $oldPassword = $env:DB_PASSWORD
    try {
        $env:DB_USER = 'datax_fixture'
        $env:DB_PASSWORD = $password
        & "$PSScriptRoot\smoke.ps1" -Run -FixtureDatabase test -FixturePort $FixturePort -ApiPort $ApiPort
    } finally {
        $env:DB_USER = $oldUser
        $env:DB_PASSWORD = $oldPassword
    }
}

$layers = Invoke-DemoApi GET "layers?projectId=$p"
function Register-DemoTable($Table, $Layer, $Name) {
    $layerId = ($layers | Where-Object code -eq $Layer).id
    $null = Invoke-DemoApi POST assets @{
        projectId=$p; sourceId=$s; layerId=$layerId; tableName=$Table; name=$Name
    }
}

Register-DemoTable shop_customers ODS '源表 · 客户'
Register-DemoTable shop_orders ODS '源表 · 订单'
Register-DemoTable ods_customer_copy ODS '客户快照'
Register-DemoTable ods_orders ODS '订单增量'
Register-DemoTable dim_customers DIM '客户维度'
Register-DemoTable dwd_orders DWD '订单明细'
Register-DemoTable dws_customer_orders DWS '客户订单汇总'

function New-DemoTask($Name, $FromTable, $ToTable, [hashtable]$Options = @{}) {
    $task = @{
        projectId=$p; name=$Name; sourceId=$s; targetId=$s
        sourceTable=$FromTable; targetTable=$ToTable; writeMode='update'
        syncMode='FULL'; channel=1; timeoutSeconds=180; enabled=$false; cron=''
    }
    if ($FromTable) {
        $left = @(Invoke-DemoApi GET "sources/$s/columns?table=$FromTable")
        $right = @(Invoke-DemoApi GET "sources/$s/columns?table=$ToTable")
        if (!$left.Count -or $left.Count -ne $right.Count) { throw "Unexpected schema for $Name" }
        $task.mappings = @(for ($i=0; $i -lt $left.Count; $i++) {
            @{ source=$left[$i].name; target=$right[$i].name }
        })
    }
    foreach ($key in $Options.Keys) { $task[$key] = $Options[$key] }
    return Invoke-DemoApi POST tasks $task
}

function Wait-DemoRun($Path, $Id) {
    $deadline = [DateTime]::UtcNow.AddMinutes(5)
    do {
        if ([DateTime]::UtcNow -gt $deadline) { throw "Timeout waiting for $Path/$Id" }
        Start-Sleep -Seconds 1
        $run = Invoke-DemoApi GET "$Path/$Id"
    } while ($run.status -in 'QUEUED','RUNNING','RETRY_WAIT')
    Write-Host "$Path/$Id $($run.status)"
    if ($run.status -ne 'SUCCEEDED') { throw "Check $Path/$Id. $($run.message)" }
    return $run
}

$copy = New-DemoTask '客户本地快照' shop_customers ods_customer_copy
$dim = New-DemoTask '客户维度同步' shop_customers dim_customers
$detail = New-DemoTask '订单明细同步' shop_orders dwd_orders @{splitPk='id'; channel=2}
$increment = New-DemoTask '订单增量归集' shop_orders ods_orders @{
    syncMode='INCREMENTAL'; watermarkColumn='id'; watermark='0'
}
$summary = New-DemoTask '客户订单汇总' '' dws_customer_orders @{
    mappingMode='SQL'; querySql=$summarySql
}
$null = Invoke-DemoApi POST "tasks/$($increment.id)/quality/rules" @{
    metric='ROW_COUNT'; comparison='DA'; threshold='0'; sourceTable='shop_orders'
    enabled=$true; strongRule=$true; windowed=$true
}
foreach ($pair in @(@{output='order_count'; input=''},@{output='total_amount'; input='amount'})) {
    $null = Invoke-DemoApi POST "tasks/$($summary.id)/quality/rules" @{
        metric='SUM'; columnName=$pair.output; sourceTable='shop_orders'; sourceColumn=$pair.input
        comparison='DA'; threshold='0'; enabled=$true; strongRule=$true
    }
}
$nodes = @(
    @{id='start'; type='START'; x=50; y=200}
    @{id='customer'; type='TASK'; x=280; y=60; taskId=$dim.id}
    @{id='detail'; type='TASK'; x=280; y=200; taskId=$detail.id}
    @{id='increment'; type='TASK'; x=280; y=340; taskId=$increment.id}
    @{id='summary'; type='TASK'; x=580; y=200; taskId=$summary.id}
    @{id='end'; type='END'; x=850; y=200}
)
$edges = @(foreach ($branch in 'customer','detail','increment') {
    @{source='start'; target=$branch}
    @{source=$branch; target='summary'}
})
$edges += @{source='summary'; target='end'}
$flow = Invoke-DemoApi POST workflows @{
    projectId=$p; name='交易数据每日汇总'; nodes=$nodes; edges=$edges; enabled=$false; cron='0 0 4 * * *'
}
$report = Invoke-DemoApi GET "workflows/$($flow.id)/preflight"
if ($report.errors.Count -or ($report.nodes | Where-Object { $_.errors.Count })) {
    throw 'Preflight failed. Review the saved workflow before running.'
}

# The workflow handles the second batch, which also exercises the parallel branches and join.
$first = Invoke-DemoApi POST "tasks/$($increment.id)/runs"
$result = Wait-DemoRun runs $first.id
if ($result.readCount -ne 10 -or $result.upperBound -ne '11') { throw 'Unexpected initial order window.' }
Invoke-DemoSql $orderSql
$copyRun = Invoke-DemoApi POST "tasks/$($copy.id)/runs"
$null = Wait-DemoRun runs $copyRun.id
$instance = Invoke-DemoApi POST "workflows/$($flow.id)/runs"
$completed = Wait-DemoRun workflow-runs $instance.id
$incrementNode = $completed.nodes | Where-Object id -eq 'increment'
$second = Invoke-DemoApi GET "runs/$($incrementNode.runId)"
if ($second.readCount -ne 2 -or $second.lowerBound -ne '11' -or $second.upperBound -ne '14') {
    throw 'Unexpected second order window.'
}
& "$PSScriptRoot\verify-test.ps1" -Api $api
& "$PSScriptRoot\verify-workflow.ps1" -Api $api
