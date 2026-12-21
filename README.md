# Regalia

## [Скачать APK для Android](https://github.com/uykite/regalia/releases/latest/download/regalia.apk)

Android 8.0 и новее · [Все версии и контрольные суммы](https://github.com/uykite/regalia/releases)

Откройте скачанный файл `regalia.apk` на телефоне и подтвердите установку.

Regalia — музыкальный клиент для Android. Интерфейс на Kotlin и Jetpack Compose, воспроизведение через Media3. Локальная библиотека хранится в Room, оформление и настройки — в DataStore. Для получения музыки приложение обращается к внешним сервисам напрямую.

[Главная](docs/screenshots/home.png) · [Поиск](docs/screenshots/search.png) · [Плеер](docs/screenshots/player.png) · [Значок приложения](docs/screenshots/launcher-masks.png)

## Сборка для Windows

Нужны JDK 17, Android SDK Platform 35, Build Tools 35.0.0 и Platform Tools. Задайте `JAVA_HOME` и `ANDROID_HOME` или укажите путь к SDK в локальном файле `local.properties`. Wrapper входит в проект.

```powershell
.\gradlew.bat check assembleDebug assembleRelease
```

Локальные файлы после сборки

- Отладочный APK — `app/build/outputs/apk/debug/app-debug.apk`.
- Release APK — `app/build/outputs/apk/release/app-release-unsigned.apk`. Перед установкой его нужно подписать.
- Отчёт о тестах — `app/build/reports/tests/testDebugUnitTest/index.html`.
- Снимки из Robolectric — `app/build/screenshots`. Готовую [галерею экранов](docs/screenshots/index.html) можно открыть локально в браузере.

Для проверки интерфейса с актуальными треками SoundCloud и реальными сетевыми запросами выполните отдельную команду.

```powershell
.\gradlew.bat testDebugUnitTest --tests app.regalia.StartupTest.liveFirstTrackCovers --tests app.regalia.StartupTest.liveHomeAndPlayback '-Dregalia.online=true'
```

Для всех интеграционных проверок используйте `.\gradlew.bat testDebugUnitTest '-Dregalia.online=true'`. Их результат зависит от доступности SoundCloud, YouTube, открытых плейлистов Spotify, LRCLIB, Deezer и iTunes. Для сравнения звука в сетевом тесте `fullRecordingForPreview` нужен FFmpeg в PATH. На Android работают системные MediaExtractor и MediaCodec. Тесты Robolectric не подтверждают работу аудиовыхода, Bluetooth или аппаратных графических эффектов конкретного телефона.

В обычном прогоне сетевые сценарии пропускаются. В тесте потери соединения меняется только состояние сети виртуального Android внутри Robolectric. Подробные результаты и ограничения приведены в [отчёте о проверке](docs/QA-2026-12-21.md).

## Оформление

Откройте **Медиатека → Настройки → Оформление** или нажмите на значок регулировок на главной. После изменения темы нажмите **Применить**.

- Во вкладке **Стиль** доступны интерфейсы SoundCloud Desktop, Spotify и Regalia. Цвета можно настроить отдельно.
- В разделе **Расположение → Поиск** можно переставить миксы, жанры, артистов и популярные треки. Представление жанров также переключается прямо в поиске.
- Во вкладке **Обои** можно выбрать [обложку первого трека](docs/ARTWORK.md) или свои фотографии, настроить слайд-шоу, размытие и свечение.
- В **Мои темы** доступны сохранение, импорт и экспорт JSON. Из `theme.json` SoundCloud Desktop читаются поддерживаемые поля палитры и шрифта. CSS и скрипты не исполняются. Личные фотографии, файлы шрифтов и закреплённые плейлисты остаются на устройстве.

Для переноса библиотеки используйте отдельный экспорт JSON в настройках. Аудиофайлы в него не входят.

## Источники

Оформление и шейдер «Волны» адаптированы по [SoundCloud Desktop](https://github.com/zxcloli666/SoundCloud-Desktop/tree/0db4164c8bb90fd9e0c75d75c5eabc978d8bef63). [Лицензия MIT](docs/SoundCloud-Desktop-MIT.txt) и лицензии шрифтов находятся в `docs` и включены в APK. На Android 13 и новее используется RuntimeShader при доступном аппаратном Canvas. На предыдущих версиях и при программной отрисовке свечение строится из кривых Compose.
