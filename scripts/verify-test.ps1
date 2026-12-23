[CmdletBinding()]
param([string]$Api='http://127.0.0.1:5173/api',[string]$ProjectName='test')
$ErrorActionPreference='Stop'
$base=$Api.TrimEnd('/')
. "$PSScriptRoot\session.ps1"
$auth = Connect-DataxApi $base
function Read-TestResource([string]$path) {
    $result=Invoke-RestMethod @auth -Uri "$base/$path" -Method Get -TimeoutSec 15
    if ($result.code -ne 0) { throw "$path $($result.message)" }
    return $result.data
}
$project=(Read-TestResource 'projects' | Where-Object name -eq $ProjectName).id
if (-not $project) { throw 'No matching project.' }
$tables=@('ods_orders','dim_customers','dwd_orders','ods_customer_copy')
$tasks=@(Read-TestResource "tasks?projectId=$project" | Where-Object { $_.targetTable -in $tables })
if ($tasks.Count -ne 4) { throw 'Expected the four demo tasks.' }
$comparisons = foreach ($task in $tasks) {
    $src=Read-TestResource "sources/$($task.sourceId)/preview?table=$($task.sourceTable)"
    $tgt=Read-TestResource "sources/$($task.targetId)/preview?table=$($task.targetTable)"
    if($src.Count -ne $tgt.Count -or $src.Count -lt 1 -or $src.Count -ge 20){throw "Row count mismatch or exceeds preview limit $($task.name)"}
    $byId=@{}
    foreach($r in $tgt){$byId[$r.id]=$r}
    foreach($r in $src){
        $row=$byId[$r.id]
        if($null -eq $row -or $row.valid -ne '1'){throw 'Target row missing or invalid'}
        foreach($pair in $task.mappings){
            $v=$r.PSObject.Properties[$pair.source];$t=$row.PSObject.Properties[$pair.target]
            if($null -eq $v -or $null -eq $t -or $v.Value -cne $t.Value){throw "$($task.name) row $($r.id) field $($pair.source) mismatch"}
        }
    }
    [pscustomobject]@{name=$task.name;target=$task.targetTable;rows=$tgt.Count;fields=$task.mappings.Count;verifiedValues=($tgt.Count*$task.mappings.Count)}
}
$comparisons | Format-Table
Write-Output "Verified values $((($comparisons | Measure-Object -Property verifiedValues -Sum).Sum))"
