param(
  [Parameter(Mandatory=$true)][string]$TmmHome,
  [Parameter(Mandatory=$true)][string[]]$TvRoot,
  [Parameter(Mandatory=$true)][string[]]$MovieRoot,
  [string]$ConfigDir = (Join-Path $env:APPDATA 'tinyMediaManager\data')
)
$ErrorActionPreference = 'Stop'
if (Get-Process -Name tinyMediaManagerCMD -ErrorAction SilentlyContinue) { throw 'tinyMediaManagerCMD is running' }
if (Get-Process -Name tinyMediaManager -ErrorAction SilentlyContinue | Where-Object { $_.CPU -gt 0 }) { throw 'tinyMediaManager GUI is running' }
$indexer = Join-Path $PSScriptRoot 'index_tmm.py'
$argsList = @('-X','utf8',$indexer,'--config-dir',$ConfigDir,'--apply','--force')
foreach ($r in $TvRoot) { $argsList += @('--tv-root',$r) }
foreach ($r in $MovieRoot) { $argsList += @('--movie-root',$r) }
& python @argsList
Start-Process -FilePath (Join-Path $TmmHome 'tinyMediaManager.exe')
