# Opt-in real MySQL / API / DataX smoke test. Use -FixtureDatabase for a separate test schema.
# Only test records are marked invalid. The audit history and both empty-of-valid-rows tables remain.
[CmdletBinding()]
param(
    [switch]$Run,
    [ValidateRange(1,65535)][int]$FixturePort = 3306,
    [ValidateRange(1,65535)][int]$ApiPort = 8090,
    [ValidatePattern('^[A-Za-z0-9_]{1,64}$')][string]$FixtureDatabase = 'datax'
)

$ErrorActionPreference = 'Stop'
if (-not $Run) {
    Write-Host 'Start datax.service and datax.api, set DB_USER/DB_PASSWORD, then invoke .\scripts\smoke.ps1 -Run.'
    return
}

$null = Get-Command mysql.exe -ErrorAction Stop
$api = "http://127.0.0.1:$ApiPort/api"
. "$PSScriptRoot\session.ps1"
$auth = Connect-DataxApi $api
$dbUser = if ($env:DB_USER) { $env:DB_USER } else { 'root' }
$dbPassword = [string]$env:DB_PASSWORD
if ([string]::IsNullOrWhiteSpace($dbPassword)) { throw 'Set DB_USER and DB_PASSWORD for the fixture. Upstream DataX requires a non-empty password.' }
$tag = [guid]::NewGuid().ToString('N').Substring(0, 12)
$sourceTable = "smoke_src_$tag"
$targetTable = "smoke_dst_$tag"
$createdTables = @()
$resources = [System.Collections.Generic.Stack[string]]::new()
$script:runningId = 0
$projectId = 0
$clean = $true

function Invoke-SmokeSql([string]$Statement) {
    # Avoid putting the password on the mysql command line.
    $previous = $env:MYSQL_PWD
    try {
        $env:MYSQL_PWD = $dbPassword
        $rows = & mysql.exe --no-defaults --protocol=tcp --host=127.0.0.1 "--port=$FixturePort" "--user=$dbUser" --connect-timeout=5 "--database=$FixtureDatabase" --batch --skip-column-names --default-character-set=utf8mb4 "--execute=$Statement"
        if ($LASTEXITCODE -ne 0) { throw "mysql.exe failed (exit $LASTEXITCODE)." }
        return $rows
    } finally {
        $env:MYSQL_PWD = $previous
    }
}

function Invoke-SmokeApi([string]$Method, [string]$Path, $Body = $null) {
    $options = @{ Method = $Method; Uri = $api + $Path; TimeoutSec = 30; MaximumRedirection = 0 }
    if ($null -ne $Body) {
        $options.ContentType = 'application/json; charset=utf-8'
        $options.Body = [Text.Encoding]::UTF8.GetBytes(($Body | ConvertTo-Json -Compress -Depth 10))
    }
    try {
        $result = Invoke-RestMethod @auth @options
    } catch {
        $reason = $_.Exception.Message
        try {
            $details = $_.ErrorDetails.Message | ConvertFrom-Json -ErrorAction Stop
            if ($details.message) { $reason = $details.message }
        } catch { }
        throw "$Method $Path failed. $reason"
    }
    if ($null -eq $result.code -or $result.code -ne 0) { throw "$Method $Path failed. $($result.message)" }
    return $result.data
}

function New-SmokeResource([string]$Type, [hashtable]$Body) {
    $item = Invoke-SmokeApi POST "/$Type" $Body
    if ([long]$item.id -lt 1) { throw "POST /$Type did not return an id." }
    $resources.Push("/$Type/$($item.id)")
    return $item
}

function Assert-SmokeEqual($Actual, $Expected, [string]$Label) {
    if ([string]$Actual -cne [string]$Expected) {
        throw "$Label expected '$Expected', got '$Actual'."
    }
}

function Invoke-SmokeRun([long]$TaskId, [int]$Rows, [string]$ExpectedData, [string]$Mark = '') {
    $run = Invoke-SmokeApi POST "/tasks/$TaskId/runs"
    $script:runningId = [long]$run.id
    if ($script:runningId -lt 1) { throw "Task $TaskId did not return a run id." }
    $deadline = [DateTime]::UtcNow.AddSeconds(180)
    do {
        if ([DateTime]::UtcNow -gt $deadline) { throw "Run $script:runningId did not complete in 180s." }
        Start-Sleep -Milliseconds 1000
        $run = Invoke-SmokeApi GET "/runs/$script:runningId"
    } while ($run.status -in @('RUNNING', 'QUEUED'))
    $script:runningId = 0
    if ($run.status -ne 'SUCCEEDED') { throw "Run $($run.id) $($run.status). $($run.message) $($run.log)" }
    Assert-SmokeEqual $run.readCount $Rows 'Read count'
    Assert-SmokeEqual $run.writeCount $Rows 'Write count'
    Assert-SmokeEqual $run.errorCount 0 'Error count'
    $stored = Invoke-SmokeSql "SELECT GROUP_CONCAT(CONCAT(id,':',payload,':',flags) ORDER BY id) FROM $targetTable WHERE valid=1"
    Assert-SmokeEqual $stored $ExpectedData 'Target values'
    # Compare in MySQL, including NULLs. JDBC previews can format both sides identically.
    $mismatches = Invoke-SmokeSql @"
SELECT COUNT(*) FROM $sourceTable s LEFT JOIN $targetTable t ON t.id=s.id
WHERE s.valid=1 AND (t.id IS NULL OR NOT (s.elapsed <=> t.elapsed) OR NOT (s.featured <=> t.featured))
"@
    Assert-SmokeEqual $mismatches 0 'TIME(6) and nullable BIT(1) mismatches'
    if ($Mark) {
        $task = Invoke-SmokeApi GET "/tasks?projectId=$projectId" | Where-Object { $_.id -eq $TaskId }
        Assert-SmokeEqual $task.watermark $Mark 'Committed watermark'
    }
    Write-Host "Run $($run.id) passed. Read/wrote $Rows valid rows."
}

try {
    $null = Invoke-SmokeApi GET '/projects'
    Write-Host "Fixture tables in ${FixtureDatabase}: $sourceTable, $targetTable"
    foreach ($table in @($sourceTable, $targetTable)) {
        Invoke-SmokeSql @"
CREATE TABLE $table (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'ID',
  payload VARCHAR(100) NOT NULL COMMENT 'Smoke value',
  flags INT NOT NULL COMMENT 'Smoke flags',
  elapsed TIME(6) NULL,
  featured BIT(1) NULL,
  added_by INT NOT NULL DEFAULT 0 COMMENT 'Creator',
  added_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Created',
  last_modified_by INT NOT NULL DEFAULT 0 COMMENT 'Editor',
  last_modified_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT 'Modified',
  valid INT NOT NULL DEFAULT 1 COMMENT '1 active, 0 inactive',
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='DataX smoke fixture'
"@
        $createdTables += $table
    }
    Invoke-SmokeSql @"
INSERT INTO $sourceTable (id,payload,flags,valid,elapsed,featured) VALUES
(1,'alpha',11,1,'19:45:37.654321',1),(2,'hidden',22,0,NULL,0),
(3,'beta',33,1,'-00:00:00.000001',NULL),(9,'future-hidden',99,0,NULL,0)
"@
    $project = New-SmokeResource projects @{ name = "Smoke $tag"; description = 'DataX smoke test' }
    $projectId = [long]$project.id
    $source = New-SmokeResource sources @{
        name = "MySQL $tag"; projectId = $projectId; host = '127.0.0.1'; port = $FixturePort
        username = $dbUser; password = $dbPassword; databaseName = $FixtureDatabase; description = ''
    }
    $sourceId = [long]$source.id
    $null = Invoke-SmokeApi POST "/sources/$sourceId/test"
    $tables = @(Invoke-SmokeApi GET "/sources/$sourceId/tables")
    if ($sourceTable -notin $tables -or $targetTable -notin $tables) { throw 'Fixture table discovery failed.' }
    $columns = @(Invoke-SmokeApi GET "/sources/$sourceId/columns?table=$sourceTable")
    Assert-SmokeEqual $columns.Count 10 'Column count'
    $preview = @(Invoke-SmokeApi GET "/sources/$sourceId/preview?table=$sourceTable")
    Assert-SmokeEqual (($preview.id | Sort-Object) -join ',') '1,3' 'Preview active rows'

    $layer = New-SmokeResource layers @{ projectId = $projectId; code = 'SMOKE'; name = 'Test layer'; sortOrder = 90; description = '' }
    $asset = New-SmokeResource assets @{
        projectId = $projectId; name = 'Test asset'; tableName = $targetTable
        layerId = $layer.id; sourceId = $sourceId; description = ''
    }
    $saved = Invoke-SmokeApi GET "/assets?projectId=$projectId" | Where-Object { $_.id -eq $asset.id }
    Assert-SmokeEqual $saved.layerId $layer.id 'Asset layer'
    Write-Host 'Data source, metadata preview and layer assignment passed.'

    $taskBody = @{
        projectId = $projectId; name = 'Incremental'; sourceId = $sourceId; targetId = $sourceId
        sourceTable = $sourceTable; targetTable = $targetTable; writeMode = 'update'
        mappings = @('id', 'payload', 'flags', 'elapsed', 'featured' | ForEach-Object { @{ source = $_; target = $_ } })
        syncMode = 'INCREMENTAL'; watermarkColumn = 'id'; watermark = '0'; channel = 1
        timeoutSeconds = 120; cron = ''; enabled = $false; description = ''
    }
    $schedule = [TimeZoneInfo]::ConvertTimeBySystemTimeZoneId([DateTime]::UtcNow, 'China Standard Time').AddSeconds(8)
    $taskBody.name = 'Schedule check'
    $taskBody.cron = $schedule.ToString('ss mm HH') + ' * * *'
    $taskBody.enabled = $true
    $scheduled = New-SmokeResource tasks $taskBody
    $result = Invoke-RestMethod @auth -Method POST -Uri "$api/tasks" -ContentType application/json -Body ($taskBody | ConvertTo-Json -Depth 8)
    if ($result.code -eq 0) { throw 'Accepted a duplicate task' }
    $preview = Invoke-SmokeApi GET "/tasks/$($scheduled.id)/preview"
    Assert-SmokeEqual $preview.job.content[0].reader.parameter.password '******' 'Password masking'
    $cutoff = (Get-Date).AddSeconds(30)
    do {
        Start-Sleep -Milliseconds 300
        $current = Invoke-SmokeApi GET "/runs?projectId=$projectId&taskId=$($scheduled.id)" | Select-Object -First 1
        if ((Get-Date) -gt $cutoff) { throw 'Scheduler did not trigger' }
    } while (-not $current)
    $script:runningId = $current.id
    Assert-SmokeEqual $current.triggerType 'CRON' 'Scheduled trigger type'
    $second = Invoke-RestMethod @auth -Method POST -Uri "$api/tasks/$($scheduled.id)/runs"
    if ($second.code -eq 0) { throw 'Concurrent run was accepted' }
    $null = Invoke-SmokeApi PUT "/runs/$script:runningId/cancellation"
    do {
        Start-Sleep -Milliseconds 350
        $current = Invoke-SmokeApi GET "/runs/$script:runningId"
        if ((Get-Date) -gt $cutoff) { throw 'Cancellation did not complete' }
    } while ($current.status -in @('RUNNING','QUEUED'))
    Assert-SmokeEqual $current.status 'CANCELLED' 'Cancelled status'
    $script:runningId = 0
    $savedTask = Invoke-SmokeApi GET "/tasks?projectId=$projectId" | Where-Object { $_.id -eq $scheduled.id }
    Assert-SmokeEqual $savedTask.watermark $taskBody.watermark 'Unchanged watermark'
    $taskBody.configVersion = $savedTask.configVersion
    $taskBody.enabled = $false
    $updated = Invoke-SmokeApi PUT "/tasks/$($scheduled.id)" $taskBody
    Assert-SmokeEqual $updated.configVersion 2 'Saved version'
    $overlap = Invoke-RestMethod @auth -Method PUT -Uri "$api/tasks/$($scheduled.id)" -ContentType 'application/json' -Body ($taskBody | ConvertTo-Json -Depth 8)
    Assert-SmokeEqual $overlap.code 400 'Conflict for stale configuration'
    $taskBody.Remove('configVersion')
    Assert-SmokeEqual $updated.nextRunTime '' 'Stopped schedule'
    $firings = @(Invoke-SmokeApi GET '/schedules/preview?cron=0%200%201%20*%20*%20*')
    Assert-SmokeEqual $firings.Count 5 'Cron preview count'
    Assert-SmokeEqual ([datetime]$firings[0].time).Date.AddDays(-1) ([datetime]$firings[0].businessDate) 'Business day'
    $batch = @{ projectId = $projectId; enabled = $true
        items = @(@{ id = $scheduled.id; configVersion = $updated.configVersion }) }
    $changed = @(Invoke-SmokeApi PUT '/tasks/schedules' $batch)
    Assert-SmokeEqual $changed[0].success $true 'Batch enable'
    $batch.enabled = $false
    $batch.items[0].configVersion++
    $changed = @(Invoke-SmokeApi PUT '/tasks/schedules' $batch)
    Assert-SmokeEqual $changed[0].success $true 'Batch disable'
    Write-Host 'Schedule, duplicate guard, masking, task mutex, cancellation and unchanged watermark passed.'
    $taskBody.enabled = $false
    $taskBody.cron = ''
    $taskBody.name = 'Incremental'
    $incremental = New-SmokeResource tasks $taskBody
    Invoke-SmokeRun $incremental.id 2 '1:alpha:11,3:beta:33' '3'
    $stale = $taskBody.Clone()
    $stale.configVersion = $incremental.configVersion
    $stale.expectedWatermark = '0'
    $conflict = Invoke-RestMethod @auth -Method PUT -Uri "$api/tasks/$($incremental.id)" -ContentType 'application/json' -Body ($stale | ConvertTo-Json -Depth 8)
    Assert-SmokeEqual $conflict.code 400 'Stale edit must be rejected'
    $stale.Remove('expectedWatermark')
    $saved = Invoke-SmokeApi PUT "/tasks/$($incremental.id)" $stale
    Assert-SmokeEqual $saved.watermark '3' 'Ordinary edits preserve the committed watermark'
    $latest = @(Invoke-SmokeApi GET "/runs/latest?projectId=$projectId")
    Assert-SmokeEqual $latest.Count 2 'Latest task count'
    Assert-SmokeEqual ($latest | Where-Object taskId -eq $scheduled.id).status 'CANCELLED' 'Last scheduled status'
    Assert-SmokeEqual ($latest | Where-Object taskId -eq $incremental.id).status 'SUCCEEDED' 'Last incremental status'
    Write-Host 'Latest statuses and stale edit protection passed.'
    Invoke-SmokeSql "INSERT INTO $sourceTable (id,payload,flags,elapsed,featured) VALUES (4,'gamma',44,'37:05:03.123456',0)"
    Invoke-SmokeRun $incremental.id 1 '1:alpha:11,3:beta:33,4:gamma:44' '4'

    Invoke-SmokeSql "UPDATE $sourceTable SET payload='updated',elapsed=NULL,featured=NULL WHERE id=1 AND valid=1"
    $taskBody.name = 'Full upsert'
    $taskBody.syncMode = 'FULL'
    $taskBody.watermarkColumn = ''
    $taskBody.watermark = ''
    $full = New-SmokeResource tasks $taskBody
    $null = Invoke-SmokeApi POST "/tasks/$($full.id)/quality/rules" @{
        metric = 'ROW_COUNT'; comparison = 'EQ'; threshold = '3'; enabled = $true; strongRule = $true
    }
    Invoke-SmokeRun $full.id 3 '1:updated:11,3:beta:33,4:gamma:44'
    $deadline = [DateTime]::UtcNow.AddSeconds(20)
    do {
        $quality = Invoke-SmokeApi GET "/tasks/$($full.id)/quality"
        if ($quality.results.Count) { break }
        Start-Sleep -Milliseconds 500
    } while ([DateTime]::UtcNow -lt $deadline)
    Assert-SmokeEqual $quality.results.Count 1 'Automatic quality result count'
    Assert-SmokeEqual $quality.results[0].status 'PASSED' 'Automatic quality result'
    $days = @(Invoke-SmokeApi GET "/operations/trends?projectId=$projectId")
    Assert-SmokeEqual $days.Count 7 'Trend days'
    Assert-SmokeEqual ($days | Measure-Object -Property succeeded -Sum).Sum 3 'Successful runs'
    Assert-SmokeEqual ($days | Measure-Object -Property cancelled -Sum).Sum 1 'Cancelled runs'
    $summary = Invoke-SmokeApi GET "/home/summary?projectId=$projectId"
    Assert-SmokeEqual $summary.tasks 3 'Home tasks'
    Assert-SmokeEqual $summary.days.Count 7 'Home trend'
    Assert-SmokeEqual $summary.health.ready $true 'Home worker health'
    $recent = @(Invoke-SmokeApi GET "/home/runs?projectId=$projectId")
    Assert-SmokeEqual $recent.Count 4 'Home recent runs'
    $open = Invoke-SmokeApi GET "/home/alerts?projectId=$projectId&handled=false"
    Assert-SmokeEqual $open.total $summary.openCount 'Home alert count'
    Write-Host 'PASS Cron preview, batch enable/disable, home summary, alerts and recent runs.'
} finally {
    if ($script:runningId) {
        try {
            $current = Invoke-SmokeApi PUT "/runs/$script:runningId/cancellation"
            for ($i = 0; $i -lt 20 -and $current.status -in @('RUNNING', 'QUEUED'); $i++) {
                Start-Sleep -Seconds 1
                $current = Invoke-SmokeApi GET "/runs/$script:runningId"
            }
            if ($current.status -in @('RUNNING', 'QUEUED')) { throw "Run $script:runningId is still active." }
        } catch { $clean = $false; Write-Warning $_.Exception.Message }
    }
    while ($resources.Count) {
        $path = $resources.Pop()
        try { $null = Invoke-SmokeApi DELETE $path } catch { $clean = $false; Write-Warning $_.Exception.Message }
    }
    foreach ($table in $createdTables) {
        try {
            Invoke-SmokeSql "UPDATE $table SET valid=0,last_modified_by=0,last_modified_time=CURRENT_TIMESTAMP WHERE valid=1"
        } catch { $clean = $false; Write-Warning $_.Exception.Message }
    }
}

if (-not $clean) { throw "Cleanup incomplete. Check only fixtures tagged $tag." }
$visible = @(Invoke-SmokeApi GET '/projects' | Where-Object { $_.id -eq $projectId })
Assert-SmokeEqual $visible.Count 0 'Deleted project visibility'
Write-Host "PASS. Fixtures marked invalid. Audit tables retained: $sourceTable, $targetTable."
