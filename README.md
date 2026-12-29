# Regalia

Android 8.0+ · Kotlin & Jetpack Compose · GPL-3.0

## [Скачать APK для Android](https://github.com/uykite/regalia/releases/latest/download/regalia.apk)

[Все версии и контрольные суммы](https://github.com/uykite/regalia/releases) · [Сайт загрузки и галерея](https://uykite.github.io/regalia/) · [Галерея экранов](https://uykite.github.io/regalia/screenshots/) · [Отчёт о проверке](docs/QA-2026-12-21.md)

Откройте скачанный файл `regalia.apk` на телефоне и подтвердите установку. Начиная с версии **1.2**, приложение само проверяет и скачивает обновления из GitHub Releases с проверкой SHA-256 — установить новую версию можно в один тап (автообновление отключается в **Настройки → Обновления**).

Regalia — музыкальный клиент для Android с DJ-режимом и движком сведения **Pro AutoMix**, «Аурой», импортом из Spotify и 8 настраиваемыми виджетами рабочего стола. Интерфейс на Kotlin и Jetpack Compose, воспроизведение через Media3. Локальная библиотека хранится в Room, оформление и настройки — в DataStore. Для получения музыки приложение обращается к внешним сервисам напрямую.

## Скриншоты

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/home.png" width="220" alt="Главная"><br><sub><b>Главная</b></sub></td>
    <td align="center"><img src="docs/screenshots/dj.png" width="220" alt="DJ и Pro AutoMix"><br><sub><b>DJ и Pro AutoMix</b></sub></td>
    <td align="center"><img src="docs/screenshots/wave.png" width="220" alt="Аура"><br><sub><b>Аура</b></sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/player.png" width="220" alt="Плеер"><br><sub><b>Плеер</b></sub></td>
    <td align="center"><img src="docs/screenshots/search.png" width="220" alt="Поиск и жанры"><br><sub><b>Поиск и жанры</b></sub></td>
    <td align="center"><img src="docs/screenshots/library.png" width="220" alt="Медиатека"><br><sub><b>Медиатека</b></sub></td>
  </tr>
</table>

<details>
<summary>Ещё экраны: Spotify, темы, жанры и значок</summary>

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/spotify-import.png" width="180" alt="Импорт из Spotify"><br><sub><b>Импорт из Spotify</b></sub></td>
    <td align="center"><img src="docs/screenshots/spotify.png" width="180" alt="Стиль Spotify"><br><sub><b>Стиль Spotify</b></sub></td>
    <td align="center"><img src="docs/screenshots/appearance.png" width="180" alt="Оформление"><br><sub><b>Оформление</b></sub></td>
    <td align="center"><img src="docs/screenshots/genre.png" width="180" alt="Страница жанра"><br><sub><b>Страница жанра</b></sub></td>
    <td align="center"><img src="docs/screenshots/results.png" width="180" alt="Результаты поиска"><br><sub><b>Результаты поиска</b></sub></td>
  </tr>
</table>

<p align="center">
  <img src="docs/screenshots/launcher-masks.png" width="520" alt="Адаптивный значок Regalia">
</p>

</details>

Полная интерактивная галерея доступна на [сайте загрузки](https://uykite.github.io/regalia/) и в [галерее экранов](https://uykite.github.io/regalia/screenshots/) (локально: [docs/index.html](docs/index.html) и [docs/screenshots/index.html](docs/screenshots/index.html)).

## Сборка для Windows

Нужны JDK 17, Android SDK Platform 35, Build Tools 35.0.0 и Platform Tools. Задайте `JAVA_HOME` и `ANDROID_HOME` или укажите путь к SDK в локальном файле `local.properties`. Wrapper входит в проект.

```powershell
.\gradlew.bat check assembleDebug assembleRelease
```

Локальные файлы после сборки

- Отладочный APK — `app/build/outputs/apk/debug/app-debug.apk`.
- Release APK — `app/build/outputs/apk/release/app-release-unsigned.apk`. Перед установкой его нужно подписать.
- Отчёт о тестах — `app/build/reports/tests/testDebugUnitTest/index.html`.
- Снимки из Robolectric — `app/build/screenshots`.

Для проверки интерфейса с актуальными треками SoundCloud и реальными сетевыми запросами выполните отдельную команду.

```powershell
.\gradlew.bat testDebugUnitTest --tests app.regalia.StartupTest.liveFirstTrackCovers --tests app.regalia.StartupTest.liveHomeAndPlayback '-Dregalia.online=true'
```

Для всех интеграционных проверок используйте `.\gradlew.bat testDebugUnitTest '-Dregalia.online=true'`. Их результат зависит от доступности SoundCloud, YouTube, открытых плейлистов Spotify, LRCLIB, Deezer и iTunes. Для сравнения звука в сетевом тесте `fullRecordingForPreview` нужен FFmpeg в PATH. На Android работают системные MediaExtractor и MediaCodec. Тесты Robolectric не подтверждают работу аудиовыхода, Bluetooth или аппаратных графических эффектов конкретного телефона.

В обычном прогоне сетевые сценарии и генератор скриншотов `ShowcaseScreenshotsTest` пропускаются. Подробные результаты и ограничения приведены в [отчёте о проверке](docs/QA-2026-12-21.md).

## Оформление

Откройте **Медиатека → Настройки → Оформление** или нажмите на значок регулировок на главной. После изменения темы нажмите **Применить**.

- По умолчанию включён стиль **Bento** (системная авто-тема светлая/тёмная, акцент `#0066FF`, асимметричная bento-сетка, `1px` hairline-границы, мягкий mesh-фон от обложки, чистая вейвформа и обложки в высоком разрешении).
- Во вкладке **Стиль** также доступны интерфейсы SoundCloud Desktop, Spotify и Regalia. Цвета можно настроить отдельно.
- В разделе **Расположение → Поиск** можно переставить миксы, жанры, артистов и популярные треки. Представление жанров также переключается прямо в поиске.
- Во вкладке **Обои** можно выбрать [обложку первого трека](docs/ARTWORK.md) или свои фотографии, настроить слайд-шоу, размытие и свечение.
- В **Мои темы** доступны сохранение, импорт и экспорт JSON. Из `theme.json` SoundCloud Desktop читаются поддерживаемые поля палитры и шрифта. CSS и скрипты не исполняются. Личные фотографии, файлы шрифтов и закреплённые плейлисты остаются на устройстве.

Для переноса библиотеки используйте отдельный экспорт JSON в настройках. Аудиофайлы в него не входят.

## Источники и лицензии

Проект распространяется под лицензией **GNU GPL v3.0** — см. [LICENSE](LICENSE) (копия также включена в APK в `assets/licenses/GPL-3.0.txt`).

Используемые компоненты и лицензии:

- [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) (`v0.27.2`) — **GPL-3.0-or-later** ([уведомление](docs/NewPipeExtractor-GPLv3.txt)).
- [yt-dlp/ejs](https://github.com/yt-dlp/ejs) — **Unlicense** ([уведомление](docs/yt-dlp-ejs-Unlicense.txt)); встроенные библиотеки `astring` (MIT) и `meriyah` (ISC) сохраняют оригинальные заголовки лицензий в `app/src/main/assets/yt.solver.lib.min.js`.
- [SoundCloud Desktop](https://github.com/zxcloli666/SoundCloud-Desktop/tree/0db4164c8bb90fd9e0c75d75c5eabc978d8bef63) — **MIT** ([лицензия](docs/SoundCloud-Desktop-MIT.txt)). Оформление и шейдер «Волны» адаптированы по этому проекту. На Android 13+ используется RuntimeShader при доступном аппаратном Canvas; на более старых версиях свечение строится из кривых Compose.
- Шрифты **Inter**, **Manrope**, **Nunito** и **Onest** — **SIL Open Font License 1.1** (файлы `*-OFL.txt` в `docs` и `assets/licenses`).

## Дисклеймер

Regalia — независимый некоммерческий клиент с открытым исходным кодом. Проект не связан, не одобрен и не спонсируется SoundCloud, YouTube/Google или Spotify. Приложение не хранит и не распространяет аудиофайлы — все сетевые запросы выполняются напрямую с устройства пользователя.
