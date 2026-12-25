param(
  [Parameter(Mandatory=$true)][string]$TmmHome,
  [string]$ConfigDir = (Join-Path $env:APPDATA 'tinyMediaManager\data'),
  [string]$AddonDir = (Join-Path $env:APPDATA 'tinyMediaManager\addons'),
  [string]$Jar = '',
  [switch]$TvOnly,
  [switch]$MovieOnly,
  [switch]$StartGui
)
$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
if (-not $Jar) { $Jar = Join-Path $repoRoot 'addon\dist\zh-cast-addon-5.3.6.jar' }
if (-not (Test-Path -LiteralPath $Jar)) { throw "JAR not found: $Jar" }
$cmd = Join-Path $TmmHome 'tinyMediaManagerCMD.exe'
$gui = Join-Path $TmmHome 'tinyMediaManager.exe'
$py = Join-Path $PSScriptRoot 'scrape_settings.py'
if (Get-Process -Name tinyMediaManagerCMD -ErrorAction SilentlyContinue) { throw 'tinyMediaManagerCMD is running' }
if (Get-Process -Name tinyMediaManager -ErrorAction SilentlyContinue | Where-Object { $_.CPU -gt 0 }) { throw 'tinyMediaManager GUI is running' }
New-Item -ItemType Directory -Force -Path $AddonDir | Out-Null
Copy-Item -LiteralPath $Jar -Destination (Join-Path $AddonDir 'zh-cast-addon.jar') -Force
$prep = & python -X utf8 $py --config-dir $ConfigDir --mode prepare
$prep | Write-Host
$backup = (($prep | Where-Object { $_ -like 'prepared; backup:*' }) -replace '^prepared; backup:\s*','').Trim()
if (-not $backup -or -not (Test-Path -LiteralPath $backup)) { throw 'settings backup not found' }
try {
  if (-not $TvOnly) { & $cmd movie --scrapeAll -w }
  if (-not $MovieOnly) { & $cmd tvshow --scrapeAll -w }
}
finally {
  & python -X utf8 $py --config-dir $ConfigDir --mode restore --backup $backup | Write-Host
}
if ($StartGui) { Start-Process -FilePath $gui }
