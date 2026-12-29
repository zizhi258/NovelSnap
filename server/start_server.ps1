$ErrorActionPreference = 'Stop'
$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$python = 'C:\project\ComfyUI-aki-v3.2\python\python.exe'
if (-not (Test-Path $python)) {
    $python = 'python'
}
Write-Host "Starting NovelSnap LAN Gateway using $python ..." -ForegroundColor Cyan
& $python "$scriptDir\app.py"
