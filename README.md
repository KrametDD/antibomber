# AntiBomber

[![CI](https://github.com/KrametDD/antibomber/actions/workflows/ci.yml/badge.svg)](https://github.com/KrametDD/antibomber/actions/workflows/ci.yml)
[![Release](https://github.com/KrametDD/antibomber/actions/workflows/build-release.yml/badge.svg)](https://github.com/KrametDD/antibomber/actions/workflows/build-release.yml)
[![GitHub release](https://img.shields.io/github/v/release/KrametDD/antibomber?display_name=tag)](https://github.com/KrametDD/antibomber/releases)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026--36)-3DDC84?logo=android&logoColor=white)](app/build.gradle.kts)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

**AntiBomber** — автономный SMS/MMS-клиент для Android с фильтрацией входящих сообщений по белому списку, предназначенный для защиты от OTP/SMS-бомберов и спама.

В отличие от приложений, скрывающих уведомления уже *после* доставки сообщения, AntiBomber работает как **приложение для СМС по умолчанию** и применяет правила **до записи во входящие и показа уведомления**. Вся фильтрация, списки и карантин работают полностью локально на устройстве — без серверов, рекламы и телеметрии.

---

## Содержание

- [Возможности](#возможности)
- [Как работает фильтрация](#как-работает-фильтрация)
- [Приватность и безопасность](#приватность-и-безопасность)
- [Установка и обновления](#установка-и-обновления)
- [Архитектура](#архитектура)
- [Сборка, тесты и CI/CD](#сборка-тесты-и-cicd)
- [Документация и лицензия](#документация-и-лицензия)

---

## Возможности

### Фильтрация SMS и MMS
- **Единая политика для SMS и MMS:** защита действует с первого входящего сообщения, включая сообщения с пустым адресом отправителя и MMS.
- **Нормализация номеров (E.164 + РФ):** на базе `libphonenumber` форматы `8 (999) 123-45-67`, `79991234567` и `+79991234567` (включая пробелы, скобки и любые тире) приводятся к единому виду. Буквенные отправители (`Sber`, `Ozon`) нормализуются без учёта регистра и лишних пробелов.
- **Приоритет доверенных источников:** ручной белый список и (опционально) актуальная телефонная книга всегда имеют приоритет над чёрным списком и правилом по умолчанию.
- **Безопасный fallback при недоступных контактах:** если разрешение на контакты отозвано, сообщения с неизвестных номеров не удаляются молча, а переводятся в тихий приём или карантин.

### Локальный карантин и управление списками
- **Хранилище на базе Room (`antibomber.db`):** до 500 последних записей журнала и in-memory кэш нормализованных списков выдерживают массовые СМС-атаки без блокировки ресивера.
- **Поиск, фильтры и быстрые действия:** фильтры-чипы (`Все`, `Перехвачено`, `Тихо`, `Удалено`, `Восстановлено`), поиск по тексту и отправителю, читаемое маскирование номеров (`+7 ••• •• 67`) с переключением полного показа, удаление отдельных записей с отменой (Undo).
- **Идемпотентный возврат во входящие:** перехваченное СМС восстанавливается с исходным отправителем и временем как непрочитанное (`read = 0`) и сразу синхронизируется со списком чатов.
- **Резервное копирование списков:** экспорт и импорт белого и чёрного списков в форматах JSON и TXT через системный Storage Access Framework (SAF) с дедупликацией.

### Интерфейс и удобство
- **Material 3 (светлая, тёмная и системная темы)** с корректным edge-to-edge на Android 8–16 (API 26–36) и полной локализацией **EN / RU**.
- **Пошаговый чеклист настройки** на главном экране (роль SMS, контакты, уведомления Android 13+, включение щита) и инструмент **«Проверить отправителя»** с предпросмотром нормализации.
- **Плитка быстрых настроек (Quick Settings Tile):** мгновенное включение и выключение щита из шторки Android с синхронизацией состояния.
- **Автоматическая миграция с v2.8:** существующие списки, флаги и записи журнала из `AntiBomberPrefs` переносятся в Room идемпотентно при первом запуске без потери данных.

---

## Как работает фильтрация

```mermaid
flowchart TD
    A["Входящее SMS / MMS"] --> B{"Щит включён?"}
    B -- "Нет" --> N["Обычная доставка (правила клиента)"]
    B -- "Да" --> C["Нормализация отправителя (E.164 / lowercase)"]
    C --> D{"В белом списке или контактах?"}
    D -- "Да" --> ALLOW["Входящие со звуком и уведомлением"]
    D -- "Контакты недоступны" --> SAFE["Тихо во входящие или в карантин"]
    D -- "Нет" --> M{"Режим для прочих"}
    M -- "Все без уведомлений" --> SILENT["Тихо во входящие + журнал"]
    M -- "Чёрный список удалить" --> BLK{"В чёрном списке?"}
    BLK -- "Да" --> DROP["Отбросить до записи + журнал"]
    BLK -- "Нет" --> SILENT
    M -- "Удалять все вне белого списка" --> H{"Сохранять в истории?"}
    H -- "Да" --> QUAR["Карантин (Room) без уведомления"]
    H -- "Нет" --> DROP
```

### Режимы для сообщений вне белого списка

| Режим | Чёрный список | Остальные незнакомые | Уведомление | Восстановление во входящие |
|---|---|---|---|---|
| **Все без уведомлений** | Тихо во входящие | Тихо во входящие | Нет | Уже во входящих |
| **Из чёрного списка удалить, остальные без уведомлений** | Отбрасываются на входе | Тихо во входящие | Нет | Для тихих — уже во входящих |
| **Удалять все вне белого списка** | Отбрасываются / в карантин | Отбрасываются / в карантин | Нет | Да, если включён карантин |

---

## Приватность и безопасность

- **Полная автономность:** нет бэкенда, аналитики, трекеров и облачных резервных копий (`android:allowBackup="false"`, `dataExtractionRules` исключает `sharedpref`).
- **Минимальная поверхность атаки:** внутренние Activity и `MmsReceiver` закрыты (`android:exported="false"`), правила R8/ProGuard защищают сериализуемые модели в релизных сборках.
- **Единый App Lock:** экраны дашборда, карантина и списков отправителей используют общую защиту паролем приложения — перехваченные СМС не открываются в обход блокировки.
- **Прозрачная сеть:** разрешение `INTERNET` используется **только** по нажатию «Проверить обновления». `UpdateManager` проверяет HTTPS и доверенные домены GitHub на каждом редиректе, поддерживает ETag-кэширование, fallback при rate limit (`403`/`429`), отмену загрузки и сверяет контрольную сумму **SHA-256** перед передачей APK системному установщику через `FileProvider`.
- **Локальная диагностика без ПДн:** встроенный экспорт диагностического отчёта собирает только метаданные (версия, Android API, статус прав и последние коды ошибок) и никогда не включает тексты СМС или открытые номера.

---

## Установка и обновления

### Установка готового APK
1. Скачайте подписанный `antibomber-v<VERSION>-foss-release.apk` и файл `.sha256` со страницы [GitHub Releases](https://github.com/KrametDD/antibomber/releases).
2. (Опционально) Сверьте контрольную сумму:
   ```bash
   sha256sum -c antibomber-v<VERSION>-foss-release.apk.sha256
   ```
3. Установите APK, назначьте AntiBomber приложением для СМС по умолчанию и пройдите чеклист на главном экране.

### Обновление из приложения (OTA)
Нажмите **«Проверить обновления»** на главном экране: приложение проверит последний релиз на GitHub, покажет список изменений, скачает APK в фоне с возможностью отмены (устойчиво к повороту экрана и возврату из настроек разрешений), проверит SHA-256 и откроет системный установщик Android.

---

## Архитектура

Приложение основано на [Fossify Messages 1.10.2](https://github.com/FossifyOrg/Messages/tree/1.10.2) (`org.fossify.messages`), расширенном изолированным модулем фильтрации, хранения, безопасности, OTA и Material 3 UI (`com.defense.antibomber`):

```text
app/
├── schemas/com.defense.antibomber.data.AntiBomberDatabase/  # Экспортированные схемы Room
├── src/main/
│   ├── java/com/defense/antibomber/
│   │   ├── SmsDeliveryPolicy.java     # Детерминированный движок правил доставки
│   │   ├── ShieldTileService.java     # Quick Settings Tile + синхронизация состояния
│   │   └── SmsAppRole.java            # Проверка роли SMS по умолчанию (API 26–36)
│   ├── kotlin/com/defense/antibomber/
│   │   ├── domain/                    # PhoneNormalizer (libphonenumber E.164 / РФ)
│   │   ├── data/                      # AntiBomberDatabase (Room), DAO, Repository, LegacyV28Migrator, SAF codec
│   │   ├── security/                  # AntiBomberActivity, AppLockHelper
│   │   ├── updater/                   # UpdateManager (StateFlow), GitHubReleaseClient, URL/SHA-256 validator
│   │   ├── diagnostics/               # DiagnosticsCollector, санитизированный экспорт отчёта
│   │   ├── ui/                        # Material 3 Dashboard, Filter History, Sender Lists, DayNight theme
│   │   ├── MainActivity.kt            # Главный экран AntiBomber (точка входа)
│   │   └── SenderListsActivity.kt     # Управление белым/чёрным списками и бэкап
│   └── kotlin/org/fossify/messages/   # Клиент SMS/MMS (точки интеграции: SmsReceiver, MmsReceiver, AntiBomberSettings)
└── src/test/kotlin/com/defense/antibomber/  # Unit- и Robolectric-тесты (24 набора, 155 тестов)
```

### Стек
- **Языки:** Kotlin + Java (JVM target 17, сборка на JDK 21)
- **Платформа:** Android SDK 26–36, Gradle 9.8.1, AGP 9.4
- **Данные и асинхронность:** Room (с явными миграциями и `app/schemas`), Coroutines / `StateFlow`, `libphonenumber`
- **UI:** Material 3 (`DayNight`), `ViewBinding`, `RecyclerView` (`ConcatAdapter` + `ListAdapter`/`DiffUtil`), `ViewModel`
- **Качество:** JUnit 4, Robolectric, Room Testing, Coroutines Test, Detekt, Android Lint

---

## Сборка, тесты и CI/CD

### Требования
- **JDK 21** (Temurin / OpenJDK)
- **Android SDK 36** (`platforms;android-36`, `build-tools;36.0.0`)

### Основные команды
```bash
# Unit- и Robolectric-тесты (генерирует JUnit XML в app/build/test-results/)
./gradlew :app:testFossDebugUnitTest --console=plain

# Статический анализ и Android Lint
./gradlew :app:detekt :app:lintFossDebug --console=plain

# Сборка Debug APK -> app/build/outputs/apk/foss/debug/
./gradlew :app:assembleFossDebug --console=plain

# Сборка подписанного Release APK (R8 minification + resource shrinking)
./gradlew :app:assembleFossRelease --console=plain
```

Для локальной подписи релизов скопируйте [`keystore.properties_sample`](keystore.properties_sample) в `keystore.properties` (файл в `.gitignore`) либо задайте переменные окружения `SIGNING_STORE_FILE`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`.

### GitHub Actions
- **[`.github/workflows/ci.yml`](.github/workflows/ci.yml):** запускается на каждый `pull_request` и `push` в `main`/`dev` — прогоняет unit-тесты, Detekt, Android Lint и сборку Debug APK, не затрагивая релизы.
- **[`.github/workflows/build-release.yml`](.github/workflows/build-release.yml):** публикует релиз **только по тегу `v*`** (с проверкой совпадения тега с `VERSION_NAME` в [`gradle.properties`](gradle.properties), прогоном тестов и Detekt, проверкой подписи через `apksigner verify`, генерацией `.sha256` и запретом перезаписи существующих релизов).

---

## Документация и лицензия

- Подробное пользовательское руководство — [`ANTIBOMBER.md`](ANTIBOMBER.md)
- История изменений — [`CHANGELOG.md`](CHANGELOG.md)
- Участие в разработке — [`CONTRIBUTING.md`](CONTRIBUTING.md)

Клиент SMS/MMS основан на [Fossify Messages 1.10.2](https://github.com/FossifyOrg/Messages/tree/1.10.2). Проект AntiBomber и все внесённые изменения распространяются под лицензией **GNU General Public License v3.0** — полный текст в [`LICENSE`](LICENSE).
