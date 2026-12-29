[CmdletBinding()]
param([string]$Api='http://127.0.0.1:5173/api', [string]$ProjectName='test')
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\session.ps1"
$auth = Connect-DataxApi $Api
function Read-DataxDemo([string]$Path) {
    $result = Invoke-RestMethod @auth -Uri ($Api.TrimEnd('/') + '/' + $Path) -TimeoutSec 20
    if ($result.code -ne 0) { throw "$Path $($result.message)" }
    return $result.data
}
$projectId = (Read-DataxDemo 'projects' | Where-Object name -eq $ProjectName).id
if (!$projectId) { throw 'Project not found' }
$task = Read-DataxDemo "tasks?projectId=$projectId" | Where-Object {
    $_.mappingMode -eq 'SQL' -and $_.targetTable -eq 'dws_customer_orders'
} | Select-Object -First 1
if (!$task -or $task.sourceTables.Count -ne 2) { throw 'Missing two-table SQL task' }
if ($task.warnings.Count) { throw "Check SQL mapping: $($task.warnings -join ' / ')" }
$customers = @(Read-DataxDemo "sources/$($task.sourceId)/preview?table=shop_customers")
$orders = @(Read-DataxDemo "sources/$($task.sourceId)/preview?table=shop_orders")
$rows = @(Read-DataxDemo "sources/$($task.targetId)/preview?table=dws_customer_orders")
if ($customers.Count -ne 6 -or $orders.Count -ne 12 -or $rows.Count -ne 6) { throw 'Unexpected demo sample size' }
$amount = [decimal]0
foreach ($person in $customers) {
    $matchesForId = @($rows | Where-Object id -eq $person.id)
    if ($matchesForId.Count -ne 1) { throw "Expected one output row for $($person.id)" }
    $row = $matchesForId[0]
    $items = @($orders | Where-Object customer_id -eq $person.id)
    $expected = [decimal]0
    foreach ($item in $items) { $expected += [decimal]::Parse($item.amount, [CultureInfo]::InvariantCulture) }
    if ($items.Count -ne [int]$row.order_count -or $expected -ne [decimal]::Parse($row.total_amount, [CultureInfo]::InvariantCulture) -or
        $person.display_name -cne $row.customer_name -or $person.city -cne $row.city) {
        throw "Mismatch on customer $($person.id)"
    }
    foreach ($field in 'added_by','added_time','last_modified_by','last_modified_time','valid') {
        if ($person.$field -cne $row.$field) { throw "Mismatch on $field for $($person.id)" }
    }
    $amount += $expected
}
if ($amount -ne 1806.60d) { throw 'Total amount mismatch' }
$flow = Read-DataxDemo "workflows?projectId=$projectId" | Where-Object {
    $_.nodes.taskId -contains $task.id
} | Select-Object -First 1
if (!$flow) { throw 'Missing sample workflow' }
$instance = Read-DataxDemo "workflow-runs?projectId=$projectId&workflowId=$($flow.id)" |
    Where-Object { $_.status -eq 'SUCCEEDED' -and $_.nodes.taskId -contains $task.id } | Select-Object -First 1
if (!$instance -or ($instance.nodes.status | Where-Object {$_ -ne 'SUCCEEDED'})) { throw 'No completed workflow' }
# Use the saved graph. The definition and branch count can change after a successful run.
$byNode = [System.Collections.Generic.Dictionary[string,object]]::new([StringComparer]::Ordinal)
foreach ($node in $instance.nodes | Where-Object type -eq TASK) {
    $job = Read-DataxDemo "runs/$($node.runId)"
    if ($job.taskId -ne $node.taskId -or $job.projectId -ne $projectId -or !$job.startTime -or !$job.endTime -or
        $job.triggerType -ne 'WORKFLOW' -or $job.status -ne 'SUCCEEDED' -or $job.errorCount -ne 0) {
        throw "Unexpected task state $($job.id)"
    }
    $byNode.Add($node.id, $job)
}
$join = $instance.nodes | Where-Object taskId -eq $task.id
$branches = foreach ($edge in $instance.edges) {
    if (!$byNode.ContainsKey($edge.source) -or !$byNode.ContainsKey($edge.target)) { continue }
    $parent = $byNode[$edge.source]
    $child = $byNode[$edge.target]
    if ($child.startTime -lt $parent.endTime) { throw "Run $($child.id) started before $($parent.id) finished" }
    if ($edge.target -ceq $join.id) { $parent }
}
# Extra branches can wait for a free worker. A single worker runs the branches in sequence.
$parallel = $false
$lastEnd = $null
foreach ($branch in $branches | Sort-Object startTime) {
    if ($lastEnd -and $branch.startTime -lt $lastEnd) { $parallel = $true }
    if (!$lastEnd -or $branch.endTime -gt $lastEnd) { $lastEnd = $branch.endTime }
}
if (@($branches).Count -lt 2) { throw 'Expected multiple upstream tasks' }
$execution = 'parallel'
if (!$parallel) {
    if ((Read-DataxDemo 'health').parallelism -ne 1) { throw 'Expected overlapping upstream task intervals' }
    $execution = 'single-worker sequential'
}
$byNode.Values | Sort-Object id | Select-Object id,taskName,status,startTime,endTime,readCount,writeCount | Format-Table
Write-Output "Workflow #$($instance.id) verified. $(@($branches).Count) upstream tasks, $execution execution, join, 6 customers, 12 orders, total $amount."
