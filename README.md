# Anywatch

> [!WARNING]
> **Проект закрыт и архивирован (не завершён).** Репозиторий оставлен исключительно в ознакомительных целях и больше не поддерживается.

**Anywatch** — кроссплатформенная система бесшовного переноса воспроизведения видео и игровых сессий (handoff) между **Android**, **Android TV / Салют ТВ (СберТВ) / Яндекс ТВ (YaOS)** и **Windows PC + Браузер** в локальной сети (LAN).

---

## Возможности

### Фаза 1 — Core Video Handoff MVP
- **Автообнаружение устройств в LAN:** UDP Broadcast на порту `45454` (маяки каждые 3 сек, TTL офлайн-статуса 10 сек).
- **Два режима переноса видео:**
  - `direct_parse` (YouTube, ссылки с тайм-кодом `https://youtu.be/{id}?t={sec}`).
  - `account_sync` (Кинопоиск и др.: принудительная пауза на отправителе → задержка синхронизации истории → запуск приложения на получателе и автоматический переход к «Продолжить просмотр» через `AccessibilityNodeInfo` **без скриншотов**).
- **Визуальная ширма-анимация:** плавная световая волна по краям экрана в стиле Apple NameDrop (Tauri transparent click-through overlay на Windows, `SYSTEM_ALERT_WINDOW` + Compose Canvas на Android/TV).
- **TTL-очередь (60 сек):** если смартфон заблокирован при получении handoff, задача сохраняется в очереди и запускается сразу после разблокировки (`ACTION_USER_PRESENT`).
- **Перехват пульта на Android TV:** настраиваемые триггеры кнопок пульта (одиночное, двойное, долгое нажатие или 2-кнопочная последовательность).

### Фаза 2 — Game Mode & Cascade Wake
- **Двусторонний Игровой режим (Steam Big Picture + Sunshine/Apollo + Moonlight):**
  - На Windows: мониторинг появления окна Steam Big Picture (`SetWinEventHook`), 3-секундный тост отмены, пробуждение ТВ и запуск Moonlight (`com.limelight` / `com.limelight.noir`).
  - На Android TV: запуск ПК по Wake-on-LAN, отправка `POST /game-mode` для открытия `steam://open/bigpicture` и подключение через Moonlight.
- **Каскадное пробуждение ТВ (`WakeManager`):**
  1. UDP Wake-on-LAN Magic Packet (порт `9`)
  2. `BluetoothHidDevice` (эмуляция HID Consumer Control Power `0x0030`)
  3. `ConsumerIrManager` (при наличии ИК-передатчика)
  4. HTTP Webhook (ESP32 / Tuya / Home Assistant)
  5. Повторные попытки доставки в течение 60 сек.

---

## Структура монорепозитория и сетевые порты

```text
Anywatch/
├── protocol/                  # Единые JSON-схемы (Draft 2020-12) и constants.json
├── profiles/                  # Декларативные профили приложений (youtube, kinopoisk, browser_generic)
├── browser-extension/         # Расширение браузера "Anywatch Bridge" (Manifest V3)
├── windows-daemon/            # Демон Windows (Rust + Tauri v2 + Axum)
└── android-app/               # Приложение Android Mobile & Android TV (Kotlin + Jetpack Compose + Ktor)
```

| Назначение | Транспорт | Адрес / Порт |
|---|---|---|
| Обнаружение устройств (Discovery) | UDP Broadcast | `255.255.255.255:45454` |
| API устройств (Handoff, Game Mode, Health, Status) | HTTP/REST + WS | `0.0.0.0:45455` |
| Локальный мост (Browser Extension ↔ Windows Daemon) | HTTP + WebSocket | `127.0.0.1:45456` (`/ws/extension`, `/extension/state`) |
| Wake-on-LAN (Magic Packet) | UDP Broadcast | `255.255.255.255:9` |

---

## Быстрая установка (для обычных пользователей)

Никаких команд вручную вводить не нужно — все функции работают «из коробки»:

1. **ПК (Windows) + Браузер:**
   Запустите **`Anywatch-Setup-Windows.bat`** двойным кликом. Скрипт сам:
   - откроет порты `45454` (UDP) и `45455` (TCP) в брандмауэре Windows;
   - добавит `Anywatch` в автозапуск (по желанию);
   - скопирует путь к расширению `browser-extension` в буфер обмена и откроет страницу расширений вашего браузера (останется только нажать *«Загрузить распакованное»* и вставить путь);
   - запустит **Anywatch** в системном трее (горячая клавиша: `Ctrl + Shift + H`).

2. **Телевизор (Android TV / СберТВ / Яндекс ТВ):**
   Включите отладку по сети (ADB) в настройках разработчика на ТВ и запустите **`Anywatch-Setup-TV.bat`**. Скрипт сам:
   - подключится к ТВ по IP;
   - установит приложение `Anywatch`;
   - выдаст все 4 системных разрешения (`SYSTEM_ALERT_WINDOW`, `AccessibilityService` с сохранением уже включённых служб, `NotificationListener`, белый список батареи);
   - запустит **Anywatch** на экране ТВ (останется записать удобную кнопку пульта).

3. **Смартфон (Android):**
   Установите `Anywatch.apk` (или `app-debug.apk`), откройте приложение, включите разрешения во вкладке **«Права»** и добавьте плитку **Anywatch** в шторку быстрых настроек.

---

## Сборка и запуск модулей (для разработчиков)

### 1. Browser Extension (`/browser-extension`)

Совместимо с **Google Chrome**, **Microsoft Edge**, **Яндекс Браузер** и **Firefox** (Manifest V3).

1. Откройте страницу расширений:
   - Chrome: `chrome://extensions`
   - Edge: `edge://extensions`
   - Яндекс Браузер: `browser://extensions`
2. Включите **Режим разработчика** (*Developer mode*).
3. Нажмите **Загрузить распакованное расширение** (*Load unpacked*) и выберите папку `f:\programs\Anywatch\browser-extension`.
4. В **Firefox**: откройте `about:debugging#/runtime/this-firefox` → **Загрузить временное дополнение** → выберите `manifest.json`.
5. Убедитесь, что в popup-окне **Anywatch Bridge** статус отображается как **Connected** (при запущенном Windows-демоне).

---

### 2. Windows Daemon (`/windows-daemon`)

**Требования (Prerequisites):**
- **Rust** (`rustup` / `cargo` stable, target `x86_64-pc-windows-msvc`)
- **Visual Studio C++ Build Tools** (рабочая нагрузка *«Разработка классических приложений на C++»* + **Windows 10/11 SDK**)
- **Microsoft Edge WebView2 Runtime** (предустановлен в Windows 10/11)
- **Tauri CLI v2:** `cargo install tauri-cli --version "^2"`

**Запуск в режиме разработки:**
```powershell
cd f:\programs\Anywatch\windows-daemon\src-tauri
cargo tauri dev
```

**Сборка релизного инсталлятора / exe:**
```powershell
cd f:\programs\Anywatch\windows-daemon\src-tauri
cargo tauri build
```

> **Использование:** после запуска в системном трее появляется иконка **Anywatch**. Нажмите глобальный хоткей **`Ctrl + Shift + H`**, чтобы поставить активное видео в браузере на паузу и выбрать устройство для передачи.

---

### 3. Android & Android TV App (`/android-app`)

Единая кодовая база для смартфонов и ТВ-приставок/телевизоров (`applicationId = "com.anywatch"`, `minSdk = 26`, `targetSdk = 34`, поддержка `FEATURE_LEANBACK`).

**Требования:**
- **JDK 17**
- **Android Studio** (Jellyfish / Koala+) или **Android SDK** (`compileSdk 34`)

**Сборка через Gradle:**
```powershell
cd f:\programs\Anywatch\android-app
.\gradlew assembleDebug
```

**Установка на устройство / ТВ по ADB:**
```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

---

## ADB-команды для СберТВ (Салют ТВ) и Яндекс ТВ (YaOS)

На многих ТВ-прошивках (Салют ТВ, YaOS) системные настройки скрывают часть меню выдачи разрешений. Выдайте необходимые права для пакета `com.anywatch` через `adb`:

```bash
# 1. Подключение к ТВ по сети
adb connect <TV_IP>:5555

# 2. Разрешение поверх всех окон (SYSTEM_ALERT_WINDOW) — обязательно для оверлея и запуска Activity из фона
adb shell appops set com.anywatch SYSTEM_ALERT_WINDOW allow

# 3. Включение AccessibilityService (для account_sync и перехвата кнопок пульта)
adb shell settings put secure enabled_accessibility_services com.anywatch/com.anywatch.services.AnywatchAccessibilityService
adb shell settings put secure accessibility_enabled 1

# 4. Разрешение чтения медиа-уведомлений (NotificationListenerService / MediaSessionManager)
adb shell cmd notification allow_listener com.anywatch/com.anywatch.services.MediaListenerService

# 5. Добавление в белый список оптимизации батареи (чтобы фоновый сервис не выгружался)
adb shell dumpsys deviceidle whitelist +com.anywatch
```

> **Примечание:** если на телевизоре уже включены другие службы специальных возможностей, проверьте текущий список командой `adb shell settings get secure enabled_accessibility_services` и добавьте `com.anywatch/com.anywatch.services.AnywatchAccessibilityService` через двоеточие `:`.

---

## Гайд по настройке Игрового режима (Game Mode)

Для бесшовного запуска игр с ПК на телевизоре (включая пробуждение ПК с нуля):

1. **BIOS / UEFI (Wake-on-LAN):**
   - Включите опцию **Wake on LAN** / **Power On By PCI-E** / **Resume by LAN** в настройках питания (APM / Power Management) BIOS материнской платы.
   - В диспетчере устройств Windows откройте свойства сетевого адаптера → *Управление электропитанием* → включите *«Разрешить этому устройству выводить компьютер из ждущего режима»* и *«Только магический пакет»*.
2. **Автовход в Windows (Sysinternals Autologon):**
   - Скачайте официальную утилиту **Microsoft Sysinternals Autologon** (`Autologon.exe`).
   - Введите логин/пароль учётной записи Windows, чтобы после пробуждения или включения по WoL рабочий стол открывался автоматически без экрана блокировки (иначе Sunshine/Steam не смогут захватить рабочий стол).
3. **Хост стриминга на ПК (Sunshine или Apollo):**
   - Установите **Sunshine** (или форк **Apollo** с поддержкой виртуального дисплея) на Windows ПК.
   - Убедитесь, что в списке приложений Sunshine/Apollo есть профиль **`Steam Big Picture`** (или укажите точное имя в настройках `moonlight_app_name`).
   - Рекомендуется запускать Sunshine/Apollo как системную службу Windows.
4. **Клиент на ТВ (Moonlight):**
   - Установите **Moonlight** (`com.limelight` или `com.limelight.noir`) на Android TV / СберТВ / Яндекс ТВ.
   - Выполните первичное сопряжение (PIN-код) с вашим ПК в Sunshine/Apollo.
5. **Автозапуск из Anywatch:**
   - **С ПК на ТВ:** откройте **Steam Big Picture** → Anywatch обнаружит окно (`SetWinEventHook`), покажет 3-секундный тост отмены, разбудит ТВ и запустит Moonlight на ТВ.
   - **С ТВ на ПК:** выберите Игровой режим в приложении Anywatch на ТВ — ТВ отправит WoL на ПК, передаст `POST /game-mode` для открытия `steam://open/bigpicture` и запустит Moonlight.
