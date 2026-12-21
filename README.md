<div align="center">

<img src="docs/logo.svg" width="104" alt="Логотип Easy Share">

# Easy Share

**Перенос установленных Android‑приложений с телефона на планшет по Wi‑Fi — без APK‑файлов в памяти.**

[![Сборка](https://github.com/strongded90x/easy-share/actions/workflows/android.yml/badge.svg)](https://github.com/strongded90x/easy-share/actions/workflows/android.yml)
[![Релиз](https://img.shields.io/github/v/release/strongded90x/easy-share?style=flat-square&color=1B5FD1)](https://github.com/strongded90x/easy-share/releases/latest)
![Android 7.0+](https://img.shields.io/badge/Android-7.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white)

[**Скачать APK**](https://github.com/strongded90x/easy-share/releases/latest) · [Как пользоваться](#как-пользоваться) · [Как это работает](#как-это-работает) · [Вопросы](#вопросы)

</div>

Купили планшет и не хотите заново искать и ставить десятки приложений? Откройте Easy Share на обоих устройствах,
отметьте нужные приложения на телефоне — и они установятся на планшете. Никаких APK‑файлов, которые потом надо
искать и удалять, никакого интернета, root и кабелей.

<table>
  <tr>
    <td align="center" valign="top" width="25%"><img src="docs/screenshots/pick-apps.png" alt="Выбор приложений"><br><sub><b>1.</b> Телефон: отмечаете приложения</sub></td>
    <td align="center" valign="top" width="25%"><img src="docs/screenshots/receive-request.png" alt="Запрос на планшете"><br><sub><b>2.</b> Планшет: видно, что новое, а что уже есть</sub></td>
    <td align="center" valign="top" width="25%"><img src="docs/screenshots/receive-confirm.png" alt="Установка"><br><sub><b>3.</b> Подтверждаете установку</sub></td>
    <td align="center" valign="top" width="25%"><img src="docs/screenshots/receive-done.png" alt="Готово"><br><sub><b>4.</b> Готово</sub></td>
  </tr>
</table>

## Возможности

- **Без APK в памяти.** Приложение читает APK, которые Android и так хранит для каждого установленного приложения, и передаёт их по сети. На втором устройстве байты сразу идут в системный установщик, ничего не сохраняется в «Загрузки».
- **Современные приложения из Google Play.** Поддерживаются split APK (App Bundle): передаётся `base.apk` и все части — без них такие приложения не установились бы.
- **Находит устройство само.** Получатель объявляет себя в локальной сети (mDNS). Если роутер это блокирует — можно ввести IP‑адрес вручную.
- **Не передаёт лишнее.** Планшет сравнивает версии: уже установленные приложения по умолчанию пропускаются, новые и обновления отмечены.
- **Быстро.** Приём и установка идут параллельно: пока вы подтверждаете одно приложение, следующие уже передаются. Видны скорость и оставшееся время.
- **Понятные ошибки.** Если Android отказался ставить приложение, видно почему: другая подпись, не тот процессор, не хватает места.
- **Без лишних разрешений.** Не нужны root, доступ к файлам, аккаунты и интернет — только локальная сеть.

## Установка

1. Скачайте `EasyShare-*.apk` со [страницы последнего релиза](https://github.com/strongded90x/easy-share/releases/latest).
2. Установите его **на оба устройства** — и на то, откуда переносите, и на то, куда.
3. Если Android спросит, разрешите установку из этого источника.

Нужен Android 7.0 или новее.

## Как пользоваться

1. Подключите оба устройства к **одной Wi‑Fi сети**. Нет роутера — включите точку доступа на телефоне и подключите к ней планшет.
2. На планшете (куда переносим) откройте Easy Share и нажмите **«Получить»**. В первый раз разрешите «Установку неизвестных приложений».
3. На телефоне нажмите **«Отправить»**, отметьте приложения, нажмите **«Далее»** и выберите планшет в списке.
   Если его нет в списке — нажмите «Ввести IP‑адрес вручную» и введите адрес, который показан на экране планшета.
4. На планшете проверьте список и нажмите **«Принять»**.
5. Подтвердите установку каждого приложения в окне Android.

## Как это работает

```mermaid
sequenceDiagram
    participant P as Телефон · «Отправить»
    participant T as Планшет · «Получить»
    T-->>P: объявляет себя в сети (mDNS)
    P->>T: список: названия, версии, размеры, иконки
    Note over T: что новое, что обновление,<br/>что уже установлено
    T->>P: «Принять» — какие приложения нужны
    loop каждое приложение
        P->>T: base.apk и split APK одним потоком
        Note over T: байты сразу пишутся<br/>в сессию PackageInstaller
    end
    T->>P: всё получено
    Note over T: Android просит подтвердить<br/>установку каждого приложения
```

Передача идёт напрямую между устройствами по TCP (порт `47321`) и не выходит за пределы вашей сети.

## Вопросы

<details>
<summary><b>Перенесутся ли мои входы в аккаунты, сохранения в играх, настройки?</b></summary>
<br>
Нет. Android не позволяет обычным приложениям читать данные других приложений — это возможно только с root.
Easy Share переносит сами приложения; войти в аккаунты на новом устройстве нужно заново. Многие приложения
восстанавливают данные из облака сами (Google, Telegram, большинство игр с привязкой к аккаунту).
</details>

<details>
<summary><b>Почему нужно подтверждать каждое приложение?</b></summary>
<br>
Так устроен Android: установка любого нового приложения из стороннего источника требует подтверждения пользователя.
Обойти это может только системное приложение вроде Google Play. Easy Share показывает окна по одному и ждёт, пока вы ответите.
</details>

<details>
<summary><b>Устройства не видят друг друга</b></summary>
<br>

- Убедитесь, что на планшете открыт экран «Получить», а оба устройства в одной сети.
- Гостевые сети и некоторые роутеры изолируют устройства друг от друга. Включите точку доступа на телефоне и подключите к ней планшет.
- Введите IP‑адрес вручную: он крупно показан на экране «Получить».
</details>

<details>
<summary><b>Какие приложения могут не перенестись?</b></summary>
<br>

- **Игры с дополнительными файлами** (OBB, Play Asset Delivery) — они докачают их сами при первом запуске или не запустятся без них.
- **Приложения, которые проверяют установку из Google Play**, — некоторые откажутся работать.
- **Приложения с нативным кодом на устройство другой архитектуры** — например, с 64‑битного телефона на старый 32‑битный планшет. Android сообщит об этом, и Easy Share покажет причину.
- **Системные приложения** обычно ставятся только на свою прошивку, поэтому по умолчанию скрыты.
</details>

<details>
<summary><b>Это безопасно?</b></summary>
<br>
Получатель видит список и сам решает, что принять, а каждую установку дополнительно подтверждает в окне Android.
Android проверяет подпись каждого APK, поэтому повреждённый или подменённый файл не установится. Передача не
шифруется — пользуйтесь своей домашней сетью или точкой доступа телефона.
</details>

<details>
<summary><b>Ещё экраны</b></summary>
<br>
<table>
  <tr>
    <td align="center" valign="top" width="33%"><img src="docs/screenshots/home.png" alt="Главный экран"><br><sub>Главный экран</sub></td>
    <td align="center" valign="top" width="33%"><img src="docs/screenshots/send-done.png" alt="Отправка завершена"><br><sub>Телефон после отправки</sub></td>
    <td width="33%"></td>
  </tr>
</table>
</details>

## Для разработчиков

### Сборка

Нужны JDK 17+ и Android SDK (Android Studio или переменная `ANDROID_HOME`).

```bash
./gradlew assembleRelease      # APK: app/build/outputs/apk/release/app-release.apk
./gradlew testDebugUnitTest    # тесты
```

Тесты на Robolectric запускают настоящие отправку и приём по TCP на localhost (системный установщик подменён):
проверяется, что байты всех APK, включая split‑части, доходят без изменений, что установки идут по очереди,
что работают отказ, отмена и пропуск. Отдельный тест проходит весь сценарий по настоящим экранам и сохраняет
их снимки в `app/build/screenshots/` — отсюда и картинки в этом README.

### Выпуск версии

1. Поднимите `versionCode` и `versionName` в `app/build.gradle.kts` и добавьте раздел в [`CHANGELOG.md`](CHANGELOG.md).
2. Опубликуйте релиз с тегом `vX.Y.Z` (номер — тот же, что в `versionName`) одним из способов:
   - отправьте тег: `git tag v1.1.0 && git push origin v1.1.0` — релиз с описанием из `CHANGELOG.md` создастся сам;
   - или создайте релиз на GitHub: *Releases → Draft a new release* (описание можно оставить пустым — оно возьмётся из `CHANGELOG.md`).
3. GitHub Actions прогонит тесты, соберёт APK и приложит его к релизу.

Без своего ключа APK подписывается отладочным ключом сборщика, и новую версию нельзя поставить поверх старой без
удаления. Чтобы обновления ставились поверх, добавьте в *Settings → Secrets and variables → Actions* секреты
`KEYSTORE_BASE64` (keystore в base64), `KEYSTORE_PASSWORD`, `KEY_ALIAS` и `KEY_PASSWORD`.
Для локальной сборки те же значения задаются переменными `EASYSHARE_KEYSTORE` (путь к файлу),
`EASYSHARE_KEYSTORE_PASSWORD`, `EASYSHARE_KEY_ALIAS`, `EASYSHARE_KEY_PASSWORD`.

### Устройство проекта

Kotlin, Jetpack Compose и Material 3, без сторонних библиотек кроме AndroidX и корутин.

| Файл | Что делает |
| --- | --- |
| [`data/InstalledApps.kt`](app/src/main/java/com/easyshare/data/InstalledApps.kt) | Список приложений и путей к их APK (`sourceDir` + `splitSourceDirs`) |
| [`net/Protocol.kt`](app/src/main/java/com/easyshare/net/Protocol.kt) | Формат обмена: рукопожатие, JSON‑манифест, затем сырые байты APK |
| [`net/Discovery.kt`](app/src/main/java/com/easyshare/net/Discovery.kt) | Объявление получателя и поиск устройств через `NsdManager` |
| [`send/SendViewModel.kt`](app/src/main/java/com/easyshare/send/SendViewModel.kt) | Отправка: подключение, манифест, поток файлов |
| [`receive/ReceiveViewModel.kt`](app/src/main/java/com/easyshare/receive/ReceiveViewModel.kt) | Приём: сервер, запрос пользователю, запись в сессии установки, очередь установок |
| [`install/AppInstaller.kt`](app/src/main/java/com/easyshare/install/AppInstaller.kt) | Обёртка над `PackageInstaller` |
