# Update the Python packages (yt-dlp and others) and rebuild the app exe.
# Run: powershell -NoProfile -ExecutionPolicy Bypass -File rebuild.ps1
# Or double-click rebuild.cmd.
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

Write-Host '1/2 Updating Python packages...'
python -m pip install --user --upgrade -r requirements.txt
if ($LASTEXITCODE -ne 0) { throw 'pip install failed.' }

Write-Host '2/2 Building dist\VidsbroDownloader.exe...'
$exe = Join-Path $PSScriptRoot 'dist\VidsbroDownloader.exe'
$old = $null
if (Test-Path $exe) {
    try {
        Remove-Item $exe -ErrorAction Stop
    } catch {
        # The app is open: move the locked exe aside so the build can continue.
        $old = Join-Path $PSScriptRoot 'dist\VidsbroDownloader.old.exe'
        Move-Item -Force $exe $old
        Write-Host 'The app is open: old exe moved aside. Close its window to finish.'
    }
}
python -m PyInstaller --noconfirm --clean VidsbroDownloader.spec
if ($LASTEXITCODE -ne 0) { throw 'PyInstaller build failed.' }
if ($old -and (Test-Path $old)) {
    Remove-Item $old -Force -ErrorAction SilentlyContinue
}

Write-Host ''
Write-Host "Done: $exe"
