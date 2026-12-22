[CmdletBinding()]
param([string]$Source, [string]$Repository, [string]$Mirror, [switch]$Rebuild)
& "$PSScriptRoot\..\datax.service\scripts\prepare-datax.ps1" @PSBoundParameters
