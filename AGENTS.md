# AGENTS.md - карта проекта Hikari для ИИ-агентов

Файл для нейросетей и новых разработчиков: что где лежит, на чём написано, как собрать и проверить.
Пользовательское описание возможностей - в [`README.md`](README.md), формат внешних источников - в
[`hikari-sources-sdk/README.md`](hikari-sources-sdk/README.md). Если факт здесь расходится с кодом, прав код;
поправьте этот файл.

## 1. Коротко

- **Что это:** Android-приложение для просмотра аниме. Каталог - Shikimori, серии - из подключаемых источников.
  Встроенных источников контента нет: пользователь сам ставит расширения Aniyomi, модули Sora или пакеты `.hikari`.
- **Язык:** **Kotlin** (Jetpack Compose, Material 3), для автосубтитров шортсов есть JNI-мост на C++
  в `tools/whisper/`. Байткод JVM 17.
- **Другие языки в репозитории** (не Android-код):
  - **JavaScript** - `bootstrap.js` в ресурсах приложения (рантайм скриптовых источников) и скрипты источников в SDK;
    выполняется внутри приложения в QuickJS, а не в Node/браузере.
  - **Python** - упаковщик `.hikari` и его тесты, сборщик TorrServer.
  - **Go** - `tools/awgproxy` (туннель WireGuard/AmneziaWG, собирается в `libawgproxy.so`).
  - **Shell/C** - вспомогательные скрипты сборки в `tools/`.
- **Пакет приложения:** `app.hikari` (debug - `app.hikari.debug`). `minSdk 26`, `compileSdk/targetSdk 36`.

## 1a. Ветки и рабочие папки

- **`main`** — основная публичная ветка. История до открытия проекта остаётся локально.
- Личные расширения, их пакеты и тесты хранятся только локально. Не публикуйте их и ветки со старой историей.
- Порядок для новой большой задачи: ветка от `main` (`git switch -c feature/<имя>` или отдельный worktree через
  `git worktree add ../hikari-<имя> -b feature/<имя>`), коммиты там, затем `git merge` в `main`.
- Игнорируемые файлы (`keystore/`, `local.properties`, `keys.properties`, `build/`) в worktree **не копируются**:
  для подписанной сборки из worktree нужен junction на `keystore/` основной папки (раздел 6).
- Проверить, какие копии есть: `git worktree list`. Удалить ненужную копию: `git worktree remove <папка>`
  (ветка при этом остаётся).

## 2. Версии и инструменты

| Что | Значение | Где задано |
|---|---|---|
| Gradle | 9.3.1 | `gradle/wrapper/gradle-wrapper.properties` |
| JDK для Gradle-демона | **25** (toolchain) | `gradle/gradle-daemon-jvm.properties` |
| Байткод / `jvmTarget` | 17 | `app/build.gradle.kts`, `source-api/build.gradle.kts` |
| AGP | 8.13.2 | `gradle/libs.versions.toml` |
| Kotlin | 2.4.20, KSP 2.3.13 | `gradle/libs.versions.toml` |
| Ключевые библиотеки | Compose BOM 2026.02.00, OkHttp 5.3.2, Media3 1.11.1, Room 2.8.5, Coil 3.4.0, QuickJS wrapper 3.2.3 | `gradle/libs.versions.toml` |
| Тесты | JUnit 4, Robolectric 4.16.1, Roborazzi, MockWebServer3, coroutines-test | `app/build.gradle.kts` |

Все зависимости - через version catalog `gradle/libs.versions.toml`, напрямую в `build.gradle.kts` версии не пишутся.

## 3. Модули и каталоги верхнего уровня

```
settings.gradle.kts        include(":app", ":source-api")  <- только эти два Gradle-модуля
app/                       приложение (весь UI и логика)
source-api/                API источников, совместимое с Aniyomi (пакеты eu.kanade.tachiyomi.*, tachiyomi.core.*)
hikari-sources-sdk/        SDK пакетов .hikari: pack.py, hikari.d.ts, examples/, tests/, dist/
tools/                     awgproxy (Go), torrserver/build.py, build-awgproxy.sh, build-quickjs-jvm.sh, icucheck.c
.github/workflows/build.yml  CI: TorrServer -> assembleRelease/Debug -> lintDebug -> testDebugUnitTest
keystore/, keys.properties, local.properties   локальные секреты, в .gitignore, не коммитить и не читать без просьбы
build/torrserver/torrserver.aar   собранный нативный TorrServer (обязателен для сборки :app, см. раздел 6)
```

`source-api` отдаёт через `api(...)` OkHttp, Jsoup, RxJava, Injekt, QuickJS, kotlinx.serialization, coroutines,
preference-ktx - всё, против чего компилируются расширения Aniyomi. Расширения грузятся child-first
(`extension/ChildFirstPathClassLoader.kt`), поэтому Kotlin stdlib и API хоста в APK расширения класть нельзя.

## 4. Карта `app/src/main/java/app/hikari/`

| Пакет | Назначение | Ключевые файлы |
|---|---|---|
| (корень) | Старт и DI | `App.kt`, `MainActivity.kt`, `AppContainer.kt` - ручной DI на `lazy`; для расширений Aniyomi зависимости также регистрируются в Injekt |
| `ui/` | Compose-экраны, навигация | `HikariApp.kt` (NavHost), `Routes.kt`, `NavBar.kt`, `DeepLink.kt` (`hikari://anime/<id>` и др.) |
| `ui/home`, `ui/search`, `ui/favorites`, `ui/history`, `ui/activity`, `ui/updates`, `ui/stats` | Соответствующие вкладки | `*Screen.kt` + `*ViewModel.kt` |
| `ui/details` | Страница аниме, "Где смотреть", поиск тайтла по источникам | `DetailsViewModel.kt`, `SourceFinder.kt`, `SourcePickerSheet.kt`, `WhereToWatch.kt` |
| `ui/player` | Плеер (Media3), панели, выбор раздач | `PlayerActivity.kt`, `PlayerViewModel.kt`, `PlayerSidePanel.kt` (кнопка "Раздачи"), `PlaybackProblem.kt` |
| `ui/shorts` | Лента, предзагрузка пяти клипов, подсветка и локальное распознавание русской озвучки | `ShortsSession.kt`, `ShortsPreloader.kt`, `ShortsCaptions.kt`, `ShortsModels.kt` |
| `ui/browse` | Раздел "Источники": мои источники, расширения, модули, карточки | `BrowseScreen.kt`, `AddonDetailsContent.kt`, `ScriptAddonDetailsScreens.kt`, `HikariPackageDialogs.kt` |
| `ui/source` | Каталог одного источника | `SourceScreen.kt`, `SourceViewModel.kt` |
| `ui/settings` | Настройки, журнал, сеть, темы | `SettingsScreen.kt`, `JournalScreen.kt`, `NetworkScreen.kt`, `HikariSourcePreferences.kt`, `TorrentSettings.kt` |
| `ui/webview` | Встроенный браузер (вход на сайты, проверки) | `WebViewActivity.kt` |
| `ui/components`, `ui/theme`, `ui/widget` | Общие компоненты, тема, виджет и ярлыки | |
| `catalog/` | Shikimori и внешние каталоги, сопоставление названий | `Shikimori.kt`, `CatalogMatcher.kt`, `ExternalCatalogs.kt`, `AniSkip.kt`, `ShikimoriListSync.kt` |
| `search/` | Сравнение названий | `TitleMatcher.kt` |
| `data/` | Настройки (DataStore), репозиторий библиотеки, модели оформления | `Settings.kt`, `LibraryRepository.kt`; Room - `data/db/` (`HikariDatabase.kt`, `Entities.kt`, `Daos.kt`), схемы - `app/schemas/` |
| `source/` | Единый реестр всех типов источников | `SourceManager.kt` |
| `extension/` | Расширения Aniyomi (APK): репозитории, установка, загрузка | `ExtensionManager.kt`, `ExtensionLoader.kt`, `RepoApi.kt` |
| `sora/` | Модули Sora (JSON + JS) и общий JS-рантайм | `SoraRuntime.kt` (QuickJS, `fetch`, HTTP-мост), `SoraModuleManager.kt`, `SoraSource.kt`, `WebViewSniffer.kt` |
| `sources/` | Hikari Sources (`.hikari`) | `HikariPackage.kt`, `HikariSourceManager.kt`, `HikariSource.kt`, `HikariNetwork.kt`, `HikariWebSession.kt`, `HikariSessionDiagnostics.kt`, `HikariSetting.kt` |
| `player/` | Подбор видео, рендереры, FFmpeg-декодеры | `VideoResolver.kt`, `VideoChoices.kt`, `HikariRenderersFactory.kt` |
| `torrent/` | Встроенный TorrServer и разбор торрентов | `TorrServerManager.kt`, `TorrServerService.kt`, `TorrServerClient.kt`, `TorrentMeta.kt`, `TrackerScrape.kt` |
| `net/` | DNS-over-HTTPS, прокси, туннель WireGuard/WARP | `NetworkSetup.kt`, `Tunnel.kt`, `Warp.kt`, `WgConfig.kt` |
| `backup/`, `updates/` | Резервные копии, проверка новых серий (WorkManager) | |
| `util/` | Журнал и форматирование | `Diag.kt` - журнал приложения (Другое -> Приложение -> Журнал) |

Ресурсы, которые не Kotlin:
- `app/src/main/resources/app/hikari/sora/bootstrap.js` - окружение модулей Sora.
- `app/src/main/resources/app/hikari/sources/bootstrap.js` - окружение Hikari Sources (`Hikari.register`, `Hikari.fetch`).
- Строки UI частично в `app/src/main/res/values/strings.xml`, но много русских строк записано прямо в Kotlin. Ищите текст
  интерфейса по обоим местам.

## 5. Как устроены основные потоки

### Три типа источников -> один `SourceManager`
`ExtensionManager` (Aniyomi APK), `SoraModuleManager` (Sora), `HikariSourceManager` (`.hikari`) создаются в
`AppContainer.kt` и объединяются в `source/SourceManager.kt`. UI работает с общим интерфейсом `AnimeSource` из `source-api`.

### Hikari Source (`.hikari`)
1. Пакет = ZIP с `manifest.json` + `index.js` (формат и лимиты - `hikari-sources-sdk/README.md`, типы - `hikari.d.ts`).
2. `HikariPackage.kt` проверяет манифест; `HikariSourceManager.kt` хранит пакеты в `filesDir/hikari-sources` и поднимает
   для каждого `SoraRuntime` (QuickJS) с `sources/bootstrap.js`.
3. JS вызывает `Hikari.fetch` -> `SoraRuntime` -> OkHttp-клиент из `HikariNetwork.client()`:
   только HTTPS, только хосты из `domains`, без редиректов и прокси приложения, заголовки `Cookie`/`Host`/`Proxy-Authorization`
   из скрипта удаляются; `User-Agent` по умолчанию - `SoraHttp.DESKTOP_UA`.
4. Если в манифесте есть `loginUrl`, cookies берутся из отдельного профиля WebView (`HikariWebSession.kt`); вход -
   карточка источника -> "Настройки источника" -> "Войти на сайт". Скрипт значения cookies не видит.
   Запросы к хосту `loginUrl` уходят с User-Agent WebView входа (`HikariLoginUserAgent`): Cloudflare привязывает
   `cf_clearance` к UA. Это общий механизм хоста; адреса сайтов и парсеры - только в пакетах.
5. `HikariSessionDiagnostics` пишет в журнал при HTTP 403 на хост входа строку вида
   `<host>: HTTP 403; cookies=есть|нет; cf-challenge=да|нет` (без имён и значений cookies).
6. `HikariSource.kt` переводит результаты JS в модели Aniyomi (`SAnime`, `SEpisode`, `Hoster`/`Video`).

### Торренты и кнопка "Раздачи"
Страница аниме (`DetailsViewModel`/`SourceFinder`) находит тайтл в источнике -> `PlayerViewModel` запрашивает
варианты через `VideoResolver` -> у торрент-источника (`torrents: true`) это обработчик `streams`, список строк
показывает `PlayerSidePanel`. Выбранный magnet уходит во встроенный TorrServer (`torrent/`), плеер играет поток с
`127.0.0.1`. Если один из трекеров внутри пакета вернул ошибку, а другой - результаты, плеер покажет только
результаты; ошибка видна в журнале.

## 6. Сборка

Нужно: JDK 25 (для демона), Android SDK, `build/torrserver/torrserver.aar`. Без AAR `:app` не соберётся
(`implementation(files(...torrserver.aar))`). AAR делает `tools/torrserver/build.py` (нужны Go и Android NDK
27.2.12479018, см. шаг в `.github/workflows/build.yml`).

Для сборки `libhikari_whisper.so` нужны Android NDK 27.2.12479018 и CMake 3.22.1 из Android SDK.
Версия whisper.cpp задана в каталоге версий. CMake проверяет SHA-256 архива с GitHub, для автономной
сборки можно заранее положить архив в `build/whisper-<версия>.tar.gz`. Модели Tiny, Base и Small скачиваются
только при выборе в настройках шортсов, в APK они не входят.

Windows, git-bash (пути с этой машины; на другой подставьте свои):

```bash
export JAVA_HOME="/c/Program Files/Java/jdk-25.0.5.0.3"
export PATH="$JAVA_HOME/bin:$PATH"
export ANDROID_HOME="${LOCALAPPDATA}/Android/Sdk"
J="-Porg.gradle.java.installations.paths=C:/Program Files/Java/jdk-25.0.5.0.3"

./gradlew :app:compileDebugKotlin -q "$J"                                   # быстрая проверка компиляции
./gradlew :app:testDebugUnitTest --tests 'app.hikari.sources.*' --console=plain "$J"
./gradlew :app:assembleRelease --console=plain "$J"                          # app/build/outputs/apk/release/app-release.apk
```

- `local.properties` в worktree может отсутствовать - тогда обязателен `ANDROID_HOME`.
- Release подписывается ключом из `keystore/keystore.properties`; если его нет - debug-ключом. Каталог `keystore/`
  в `.gitignore` и в linked worktree не переносится: при сборке из worktree его временно связывают junction
  (`mklink /J`) с основным checkout, а не копируют.
- Проверка подписи: `build-tools/<ver>/apksigner.bat verify --print-certs <apk>`; ему нужен `JAVA_HOME` в Windows-формате
  (`C:\Program Files\...`), MSYS-путь `/c/...` даёт "invalid directory".
- Сотни строк `WARNING: R8: An error occurred when parsing kotlin metadata` при `assembleRelease` - известный шум,
  сборку не ломают.
- Сборка release с R8 занимает ~3 минуты.

Ключи сервисов (Shikimori, TMDB) - `-P...`, `local.properties` или `keys.properties`; без них соответствующие функции
выключены, сборка проходит.

Публичная сборка выполняется с `-PpublicRelease=true` без ключей сервисов. Порядок выпуска указан в README.
Обновления в приложении находятся в `ui/settings/HikariUpdateCard.kt` и `updates/HikariRelease.kt`.

## 7. Тесты

| Что | Команда | Где |
|---|---|---|
| Юнит-тесты приложения (Robolectric, скриншоты Roborazzi) | `./gradlew :app:testDebugUnitTest [--tests '<FQN>']` | `app/src/test/java/app/hikari/` |
| Тест упаковщика `.hikari` | `python -B -m unittest discover -s hikari-sources-sdk/tests -p test_pack.py` | `hikari-sources-sdk/tests/test_pack.py` |
| Smoke SDK через настоящий `bootstrap.js` | `node hikari-sources-sdk/tests/smoke.cjs` | |
| Сборка демопакета | `python hikari-sources-sdk/pack.py hikari-sources-sdk/examples/demo hikari-sources-sdk/dist/hikari-demo.hikari` | |

Результаты Gradle - `app/build/test-results/testDebugUnitTest/*.xml`. Фильтр `--tests` ограничивает запуск, но
компилируются все тесты.

## 8. Правила проекта

- Ответы и тексты UI - на русском.
- Переключатель настройки живёт **только** в Настройках, не дублируется на экране плеера/контента.
- Никаких встроенных провайдеров контента в хосте: адреса сайтов, парсеры, вход - только во внешних `.hikari`.
- Пакет `.hikari` при обновлении: тот же `id`, `version` + 1, пересобрать `pack.py`, прогнать тесты по `index.js`
  из готового архива. Для изменения только JS новый APK не нужен.
- Не коммитить и не выводить секреты: `keystore/`, `keys.properties`, `local.properties`, пароли и cookies.
- Не считать работу готовой, пока изменение не проверено в собранном APK (юнит-тесты и проверка DEX - не то же самое,
  что поведение на устройстве).
- Стиль: следовать соседнему коду, без попутных рефакторингов.

## 9. Подводные камни для агентов

- `search_files`/`grep` с `(` или `[` в шаблоне на этой машине падает с `Unmatched ( or \(` - упрощайте шаблон
  или экранируйте.
- Журнал release-сборки может не дублироваться в logcat - смотрите экран "Журнал".
- `.github/workflows/build.yml` использует JDK 25 и Ubuntu; локально на Windows нужен JDK 25 для демона.
