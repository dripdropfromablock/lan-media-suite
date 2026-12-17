$ErrorActionPreference = 'Stop'

$nodeCmd = Get-Command node -ErrorAction SilentlyContinue
$node = if ($nodeCmd) { $nodeCmd.Source } else { Join-Path $env:ProgramFiles 'nodejs\node.exe' }
$dir = $PSScriptRoot
$script = Join-Path $dir 'serve-media.mjs'

if (-not (Test-Path -LiteralPath $node))   { throw "node.exe not found: $node" }
if (-not (Test-Path -LiteralPath $script)) { throw "script not found: $script" }

$desktop = [Environment]::GetFolderPath('Desktop')
$linkPath = Join-Path $desktop 'Start video server.lnk'

$ws = New-Object -ComObject WScript.Shell
$lnk = $ws.CreateShortcut($linkPath)
$lnk.TargetPath = $node
$lnk.Arguments = '"' + $script + '"'
$lnk.WorkingDirectory = $dir
$lnk.IconLocation = "$node,0"
$lnk.Description = 'Start the LAN Media server for mobile playback'
$lnk.WindowStyle = 1
$lnk.Save()

Write-Output ("CREATED : " + $linkPath)
Write-Output ("EXISTS  : " + (Test-Path -LiteralPath $linkPath))

$check = $ws.CreateShortcut($linkPath)
Write-Output ("TARGET  : " + $check.TargetPath)
Write-Output ("ARGS    : " + $check.Arguments)
Write-Output ("START IN: " + $check.WorkingDirectory)
