$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot

Write-Host "========================================" -ForegroundColor Cyan
Write-Host "   Anywatch — Быстрая настройка ПК" -ForegroundColor Cyan
Write-Host "========================================" -ForegroundColor Cyan
Write-Host ""

# 1. Find anywatch.exe
$ExeCandidates = @(
    (Join-Path $RepoRoot "dist\anywatch.exe"),
    (Join-Path $RepoRoot "windows-daemon\src-tauri\target\release\anywatch.exe"),
    (Join-Path $RepoRoot "windows-daemon\src-tauri\target\x86_64-pc-windows-gnu\release\anywatch.exe"),
    "E:\tools\cargo-target\x86_64-pc-windows-gnu\release\anywatch.exe",
    "E:\tools\cargo-target\release\anywatch.exe"
)

$ExePath = $ExeCandidates | Where-Object { Test-Path $_ } | Select-Object -First 1

if (-not $ExePath) {
    Write-Host "[!] anywatch.exe не найден. Пробуем собрать..." -ForegroundColor Yellow
    $CargoDir = Join-Path $RepoRoot "windows-daemon\src-tauri"
    if (Get-Command cargo -ErrorAction SilentlyContinue) {
        Push-Location $CargoDir
        cargo build --release
        Pop-Location
        $ExePath = $ExeCandidates | Where-Object { Test-Path $_ } | Select-Object -First 1
    }
}

if (-not $ExePath) {
    Write-Host "[ОШИБКА] Не удалось найти или собрать anywatch.exe." -ForegroundColor Red
    exit 1
}

# Copy to dist\anywatch.exe for convenience
$DistDir = Join-Path $RepoRoot "dist"
New-Item -ItemType Directory -Force -Path $DistDir | Out-Null
$DistExe = Join-Path $DistDir "anywatch.exe"
if ($ExePath -ne $DistExe) {
    Copy-Item -Path $ExePath -Destination $DistExe -Force
    $SrcDll = Join-Path (Split-Path -Parent $ExePath) "WebView2Loader.dll"
    if (Test-Path $SrcDll) {
        Copy-Item -Path $SrcDll -Destination (Join-Path $DistDir "WebView2Loader.dll") -Force
    }
    $ExePath = $DistExe
}
Write-Host "[OK] Бинарник готов: $ExePath" -ForegroundColor Green

# 2. Windows Firewall rules (UDP 45454 + TCP 45455)
Write-Host ""
Write-Host "Настройка правил брандмауэра Windows (порты 45454 UDP, 45455 TCP)..." -ForegroundColor Yellow
$IsAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
$FwCmd = @"
netsh advfirewall firewall delete rule name="Anywatch Discovery UDP" >nul 2>&1
netsh advfirewall firewall delete rule name="Anywatch API TCP" >nul 2>&1
netsh advfirewall firewall add rule name="Anywatch Discovery UDP" dir=in action=allow protocol=UDP localport=45454 profile=private,domain
netsh advfirewall firewall add rule name="Anywatch API TCP" dir=in action=allow protocol=TCP localport=45455 profile=private,domain
"@

if ($IsAdmin) {
    cmd /c $FwCmd | Out-Null
    Write-Host "[OK] Правила брандмауэра добавлены." -ForegroundColor Green
} else {
    try {
        Start-Process cmd -Verb RunAs -Wait -ArgumentList "/c", ($FwCmd -replace "`r`n", " && ")
        Write-Host "[OK] Правила брандмауэра добавлены (от имени администратора)." -ForegroundColor Green
    } catch {
        Write-Host "[!] Не удалось добавить правила брандмауэра автоматически. Разрешите доступ в окне Windows при первом запуске." -ForegroundColor Yellow
    }
}

# 3. Autostart in Registry (HKCU - no admin required)
$AddStartup = Read-Host "`nДобавить Anywatch в автозапуск Windows? (Y/n)"
if ($AddStartup -ne "n" -and $AddStartup -ne "N") {
    $RunKey = "HKCU:\Software\Microsoft\Windows\CurrentVersion\Run"
    Set-ItemProperty -Path $RunKey -Name "Anywatch" -Value "`"$ExePath`""
    Write-Host "[OK] Добавлено в автозапуск Windows." -ForegroundColor Green
}

# 4. Browser Extension helper
$ExtDir = Join-Path $RepoRoot "browser-extension"
Set-Clipboard -Value $ExtDir
Write-Host ""
Write-Host "========================================" -ForegroundColor Cyan
Write-Host "   Расширение браузера (1 шаг)" -ForegroundColor Cyan
Write-Host "========================================" -ForegroundColor Cyan
Write-Host "Путь к расширению скопирован в буфер обмена:" -ForegroundColor White
Write-Host "  $ExtDir" -ForegroundColor Yellow
Write-Host ""
Write-Host "В браузере включите 'Режим разработчика' -> 'Загрузить распакованное' -> Ctrl+V." -ForegroundColor White
$OpenExt = Read-Host "Открыть страницу расширений в браузере сейчас? (1=Chrome, 2=Edge, 3=Yandex, Enter=пропустить)"
switch ($OpenExt) {
    "1" { Start-Process "chrome.exe" "chrome://extensions" }
    "2" { Start-Process "msedge.exe" "edge://extensions" }
    "3" { Start-Process "browser.exe" "browser://extensions" }
}

# 5. Launch Anywatch
Write-Host ""
Write-Host "Запускаю Anywatch в системном трее..." -ForegroundColor Green
Get-Process -Name "anywatch" -ErrorAction SilentlyContinue | Stop-Process -Force
Start-Process -FilePath $ExePath
Write-Host "[ГОТОВО] Anywatch запущен! Горячая клавиша: Ctrl + Shift + H." -ForegroundColor Green
