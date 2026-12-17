# Yandex Music Mod — Android

Мобильная версия мода **by egorcek**: плюс-подписка, без рекламы, lossless и скачивание
треков с тегами и обложкой.

Модуль для **LSPatch / LSPosed**: отдельным приложением это не работает, потому что весь
функционал живёт внутри процесса Яндекс Музыки.

## Что внутри

Яндекс Музыка — обычный клиент к `api.music.yandex.net`. Модуль не патчит обфусцированные
классы, а поднимает **локальный TLS-прокси** на `127.0.0.1:47123` и:

1. `InetAddress.getAllByName` для `api.music.yandex.net` → `127.0.0.1`
2. `SSLContext.init` → `TrustManager`, который принимает сертификат прокси
3. прокси ходит к настоящему серверу и правит запросы/ответы:

| Фича | Что делает |
|---|---|
| Плюс | `hasPlus: true` в `/account/about` |
| Без рекламы | `/editorial-promotion` → `{"promotions":[]}`, реклама в `get-file-info` заменяется настоящим треком |
| Lossless | `quality=lossless` в `/get-file-info` |
| Тексты | пересчитывает HMAC-подпись `/lyrics` |

Токен аккаунта берётся из первого же `Authorization: OAuth …` — отдельно вводить не надо.

Скачивание: ссылка на трек / альбом / плейлист / артиста → `Music/YandexMod/`,
AES-CTR декод, ID3v2.3 для mp3, VorbisComment + Picture для flac.

## Сборка

Только в GitHub Actions, локально ничего собирать не нужно:

```
Actions → build → Run workflow
```

Артефакт `ymmod-module` — подписанный модуль. Пуш тега `v3.0.0` (или `Actions →
release → Run workflow`) собирает APK и прикладывает его к GitHub Release.

## Подпись

Личный ключ в репозитории не лежит — в открытый репо секретам не место. В CI он
подкладывается из секретов `YM_KEYSTORE_B64` (base64 от jks) и `YM_KEYSTORE_PASS`.

Release-сборки подписаны этим ключом, сертификат, который должен быть у правильного APK:

```
SHA-256: 0E:C6:6C:51:28:A7:E0:E4:5C:23:D9:5E:F9:BF:97:2D:D3:D0:6D:46:19:5D:90:0D:BF:22:C1:2F:B6:BC:60:7A
```

Проверить чужой APK: `apksigner verify --print-certs file.apk`.

Форк без своих секретов собирается нормально, но подписывается debug-ключом: APK
поставится, обновить чужую установку поверх него нельзя (нужен тот же ключ).
Свой ключ: `keytool -genkeypair -keystore ymmod.jks -alias ymmod ...`, затем
`base64 -w0 ymmod.jks` → в `Settings → Secrets → Actions`. Без `YM_KEYSTORE_B64`
release-workflow падает сразу, чтобы не выпускать несовместимые сборки.

## Установка

1. Скачай оригинальный APK Яндекс Музыки.
2. `java -jar lspatch.jar base.apk -m YandexMusicMod-*.apk -o out --force`
3. Ставь `out/*.apk`, открой приложение, тапни жёлтую кнопку **YM** справа сверху.

Есть рут и LSPosed — просто активируй модуль, патчить APK не нужно.

## Если что-то не работает

- **SSLHandshakeException** — приложение пиннит серт мимо okhttp; смотри `adb logcat -s ymmod`.
- **Не грузится музыка** — выключи «Всегда lossless»: сервер может отказать
  бесплатному аккаунту в lossless.
- **Кнопки нет** — панель вешается на первый `Activity.onCreate`; если приложение
  стартует через splash без Activity, открой любой экран.

## Чего тут нет

Темы, миниплеер, хоткеи, Discord RPC, Genius-тексты — это десктопные штуки
(окно, CSS, Media Keys). На Android их рендерить некуда, переносить смысла нет.

## Дисклеймер

Ключи подписи (`kzqU4XhfCaY6B6JTHODeq5`, `p93jhgh689SBReK6ghtw62`) — публичные секреты
десктопного клиента, они лежат в открытых репах модов. Сертификат `proxy.p12` вшит в APK,
пароль `egorcek`.

Если Яндекс поменяет API — правится `Rewriter.java` и `Api.java`, остальное не трогается.

## Требования

- Android 8.0+ (minSdk 26), приложение Яндекс Музыки установлено
- LSPatch или LSPosed с включённым модулем
- Для сборки: JDK 17 + Android SDK (compileSdk 34) — в CI ставится автоматически

## Структура

```
app/src/main/java/com/egorcek/ymmod/
  Hook.java        точка входа xposed_init, установка прокси
  Proxy.java       локальный TLS-сервер 127.0.0.1:47123
  Rewriter.java    правила подмены JSON на пути запроса
  Api.java         клиент api.music.yandex.net, HMAC для /lyrics
  Download*.java   скачивание с тегами (ID3 / VorbisComment)
  Panel.java       панель YM внутри приложения
```

## Лицензия

MIT — см. [LICENSE](LICENSE). `app/libs/api-82.jar` — стабы Xposed API (Apache 2.0),
нужны только для компиляции, в APK не входят.

