$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot

Write-Host "========================================" -ForegroundColor Cyan
Write-Host "   Anywatch — Установка на Android TV" -ForegroundColor Cyan
Write-Host "   (СберТВ / Салют ТВ / Яндекс ТВ)" -ForegroundColor Cyan
Write-Host "========================================" -ForegroundColor Cyan
Write-Host ""

# 1. Locate ADB
$AdbCmd = Get-Command adb -ErrorAction SilentlyContinue
$AdbPath = if ($AdbCmd) { $AdbCmd.Source } else {
    @(
        "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe",
        "E:\tools\platform-tools\adb.exe"
    ) | Where-Object { Test-Path $_ } | Select-Object -First 1
}

if (-not $AdbPath) {
    Write-Host "[!] ADB не найден. Скачиваю официальные Android Platform Tools..." -ForegroundColor Yellow
    $ToolsDir = Join-Path $RepoRoot "setup\platform-tools"
    $ZipPath = Join-Path $RepoRoot "setup\platform-tools.zip"
    $ProgressPreference = 'SilentlyContinue'
    Invoke-WebRequest -Uri "https://dl.google.com/android/repository/platform-tools-latest-windows.zip" -OutFile $ZipPath
    Expand-Archive -Path $ZipPath -DestinationPath (Join-Path $RepoRoot "setup") -Force
    Remove-Item $ZipPath -Force
    $AdbPath = Join-Path $ToolsDir "adb.exe"
}
Write-Host "[OK] ADB: $AdbPath" -ForegroundColor Green

# 2. Locate APK
$ApkCandidates = @(
    (Join-Path $RepoRoot "dist\Anywatch.apk"),
    (Join-Path $RepoRoot "android-app\app\build\outputs\apk\debug\app-debug.apk")
)
$ApkPath = $ApkCandidates | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $ApkPath) {
    Write-Host "[ОШИБКА] APK не найден. Сначала соберите android-app или поместите Anywatch.apk в папку dist\." -ForegroundColor Red
    exit 1
}
Write-Host "[OK] APK: $ApkPath" -ForegroundColor Green

# 3. Connect to TV
Write-Host ""
Write-Host "Включите 'Отладку по USB / сети (ADB)' в настройках разработчика на ТВ." -ForegroundColor Yellow
$TvIp = Read-Host "Введите IP-адрес телевизора (например 192.168.1.42, или Enter если уже подключен)"
if (-not [string]::IsNullOrWhiteSpace($TvIp)) {
    $Target = if ($TvIp -match ":") { $TvIp } else { "${TvIp}:5555" }
    & $AdbPath connect $Target
    Write-Host "Если на экране ТВ появилось окно 'Разрешить отладку по USB?', нажмите 'Всегда разрешать' -> OK." -ForegroundColor Yellow
    Read-Host "Нажмите Enter после подтверждения на ТВ"
}

$DevicesOut = & $AdbPath devices
$DeviceLine = $DevicesOut | Select-String "\tdevice$" | Select-Object -First 1
if (-not $DeviceLine) {
    Write-Host "[ОШИБКА] Подключённый ТВ не обнаружен. Проверьте IP и подтверждение отладки на экране ТВ." -ForegroundColor Red
    exit 1
}
$Serial = ($DeviceLine.ToString() -split "\s+")[0]
Write-Host "[OK] Подключено устройство: $Serial" -ForegroundColor Green

# 4. Install APK
Write-Host ""
Write-Host "Устанавливаю Anywatch на ТВ..." -ForegroundColor Yellow
& $AdbPath -s $Serial install -r $ApkPath

# 5. Grant all permissions cleanly
Write-Host "Выдаю необходимые разрешения..." -ForegroundColor Yellow
& $AdbPath -s $Serial shell appops set com.anywatch SYSTEM_ALERT_WINDOW allow

$ServiceName = "com.anywatch/com.anywatch.services.AnywatchAccessibilityService"
$CurrentServices = (& $AdbPath -s $Serial shell settings get secure enabled_accessibility_services).Trim()
if ($CurrentServices -eq "null" -or [string]::IsNullOrWhiteSpace($CurrentServices)) {
    $NewServices = $ServiceName
} elseif ($CurrentServices -notlike "*$ServiceName*") {
    $NewServices = "${CurrentServices}:${ServiceName}"
} else {
    $NewServices = $CurrentServices
}
& $AdbPath -s $Serial shell settings put secure enabled_accessibility_services $NewServices
& $AdbPath -s $Serial shell settings put secure accessibility_enabled 1

& $AdbPath -s $Serial shell cmd notification allow_listener com.anywatch/com.anywatch.services.MediaListenerService
& $AdbPath -s $Serial shell dumpsys deviceidle whitelist +com.anywatch

# 6. Launch Anywatch on TV
Write-Host "Запускаю Anywatch на ТВ..." -ForegroundColor Green
& $AdbPath -s $Serial shell am start -n com.anywatch/com.anywatch.ui.MainActivity

Write-Host ""
Write-Host "[ГОТОВО] Anywatch установлен и настроен на ТВ!" -ForegroundColor Green
Write-Host "На экране ТВ откройте 'Записать триггер пульта', чтобы назначить удобную кнопку." -ForegroundColor White
