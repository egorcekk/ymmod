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

GitHub Actions, ничего локально ставить не нужно:

```
Actions → build → Run workflow
```

Артефакт `ymmod-module` — собранный модуль.

Локально: `gradle assembleRelease` при наличии Android SDK (compileSdk 33) и JDK 17.

## Установка

1. Скачай оригинальный APK Яндекс Музыки.
2. `java -jar lspatch.jar base.apk -m YandexMusicMod-*.apk -o out --force`
3. Ставь `out/*.apk`, открой приложение, тапни жёлтую кнопку **YM** справа сверху.

Есть рут и LSPosed — просто активируй модуль, патчить APK не нужно.

## Если что-то не работает

- **SSLHandshakeException / Certificate pinning** — в приложении включён pinning;
  тогда нужен ещё хук на `CertificatePinner.check`.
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
