# TPMS Monitor

[English](README.md) | **Русский**

Android-приложение для постоянного контроля давления в шинах через обычные USB-приёмники TPMS. Работает как фоновая служба (foreground service), поддерживает виджеты на главном экране и учитывает особенности распространённых магнитол — [Teyes](https://teyes.cc/) и других FYT, Topway, MediaTek, Qualcomm HCT, Microntek, Allwinner, ATOTO, DUDU.

**[⬇ Скачать последнюю версию APK](https://github.com/drrhaos/tpms/releases/latest)** — Android 9+, USB-приёмник TPMS и USB-порт (магнитола или телефон с OTG).

[![Download APK](https://img.shields.io/github/v/release/drrhaos/tpms?label=Download%20APK&logo=android&color=3DB46D)](https://github.com/drrhaos/tpms/releases/latest) [![Downloads](https://img.shields.io/github/downloads/drrhaos/tpms/total?label=downloads)](https://github.com/drrhaos/tpms/releases) [![CI](https://github.com/drrhaos/tpms/actions/workflows/ci.yml/badge.svg)](https://github.com/drrhaos/tpms/actions/workflows/ci.yml) [![License: MIT](https://img.shields.io/github/license/drrhaos/tpms)](LICENSE)

![Главный экран TPMS Monitor](screenshot/main_screen.png)

## Тревоги

Два уровня — чтобы сразу было понятно, можно ли ехать дальше. «Внимание» (отклонение — можно ехать, проверьте шину при случае): жёлтая полоса вверху экрана и короткий сигнал. «Опасно» (остановитесь в безопасном месте): красное окно поверх любых приложений и сигнал, который повторяется, пока вы не нажмёте «Понятно» (или «Не повторять» — без напоминаний до конца поездки). «Внимание» выжидает минуту, чтобы колебание у границы не дёргало, а несколько колёс сразу дают одну строку и один сигнал.

| Внимание — низкое давление | Опасно — быстрая потеря давления |
|---|---|
| ![Жёлтая полоса «Внимание» поверх главного экрана](screenshot/alert_attention.png) | ![Красное окно «Опасно» поверх главного экрана](screenshot/alert_danger.png) |

## Возможности

- **Экран состояния автомобиля** — «рентгеновская» машина на дороге, каждая шина подсвечена по своему состоянию (зелёный / жёлтый / красный / серый), рядом давление и температура; баннер тревоги с советом; тёмное, светлое или автоматическое оформление
- **USB-приёмники** — протоколы HID, Serial `0x55AA` и Deelife / MU7J (определяются автоматически)
- **Фоновый контроль** — служба переднего плана с переподключением после отключения USB, автозапуском при загрузке и проверкой, что она жива
- **Рекомендуемое давление** — задаётся одна норма (или текущее давление принимается за норму); пороги «низкое / высокое» считаются от неё (80 % / 135 %)
- **Предупреждения** — низкое и высокое давление, быстрая и медленная утечка, колесо ниже соседа по оси или намного горячее остальных, перегрев, датчик не отвечает или шлёт неверные значения; разряд батареи датчика — тихий значок на колесе
- **Датчики** — после перестановки шин датчики двух колёс меняются местами одним нажатием, или датчик для колеса выбирается по его текущему давлению; поправка показаний для каждого датчика (±1 бар) по контрольному манометру
- **Виджеты** — та же сцена с машиной на главном экране, однострочная полоса, узкая колонка для боковых панелей лаунчеров и вертикальных экранов, значок-статус 1×1; мини-панель поверх других приложений для лаунчеров без виджетов (AGAMA) — в выбранном углу экрана
- **Языки** — английский, русский, украинский, немецкий, французский, испанский, португальский (Бразилия), итальянский, польский, турецкий, арабский, вьетнамский, индонезийский и упрощённый китайский; по умолчанию — язык системы, можно выбрать в настройках. Переводы, кроме английского и русского, сделаны с помощью машинного перевода и ещё не проверены носителями — исправления приветствуются (форма issue *Translation fix*)
- **История** — локальная база Room с показаниями датчиков
- **Диагностика** — экспорт журналов и настроек для разбора проблем
- **Магнитолы** — приложение распознаёт платформу (FYT/Teyes, Topway, MediaTek, Qualcomm HCT, Microntek MTCD, Allwinner, ATOTO, DUDU) и показывает её собственные пронумерованные шаги настройки, чтобы мониторинг переживал сон магнитолы; на Teyes — виджеты лаунчера через FrontApp; пробуждение и восстановление USB после сна — везде

## Требования

| | |
|---|---|
| Android | 9+ (API 28) |
| Оборудование | USB-хост + USB-приёмник TPMS |
| Разрешения | USB, уведомления, служба переднего плана; по желанию — показ поверх других приложений для мини-панели |

## Поддерживаемые приёмники

Приложение само находит распространённые приёмники TPMS:

- USB HID-устройства
- Последовательные адаптеры CH340 / CP2102 / CH9102 (CDC или vendor class)
- Протоколы: **USB HID**, **Serial 0x55AA**, **Deelife / MU7J**

Если к устройству подключено несколько USB-устройств, укажите VID:PID нужного приёмника в настройках.

## Установка

### Из GitHub Releases

1. Скачайте `tpms_vX.Y.Z.apk` (или `tpms_vX.Y.Z-unsigned.apk`, если релиз собран без ключей подписи) со страницы [Releases](https://github.com/drrhaos/tpms/releases).
2. Разрешите **установку неизвестных приложений** для файлового менеджера или браузера.
3. Откройте APK и установите.
4. Подключите приёмник TPMS через USB OTG и пройдите первоначальную настройку в приложении.

### Сборка из исходников

```bash
git clone https://github.com/drrhaos/tpms.git
cd tpms
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Релизный APK (неподписанный, для подписи своим ключом):

```bash
./gradlew :app:assembleRelease
# результат: app/build/outputs/apk/release/app-release-unsigned.apk
```

## Магнитолы Teyes

На Teyes CC3 и похожих магнитолах на базе FYT:

1. Включите **автозапуск** TPMS Monitor в системных настройках.
2. Отключите **оптимизацию батареи** для приложения.
3. Закрепите приложение в **недавних приложениях**.
4. Чтобы вывести виджет на рабочий стол, установите [FrontApp for Teyes](https://play.google.com/store/apps/details?id=ru.fytmods.frontapp) и добавьте TPMS Monitor через него (штатный лаунчер ZLink часто не умеет закреплять виджеты).

Приложение само распознаёт магнитолы Teyes и показывает дополнительные шаги в первоначальной настройке и в настройках.

## Подпись релизного APK

Для подписи локально или в CI скопируйте пример конфигурации хранилища ключей:

```bash
cp keystore.properties.example keystore.properties
# укажите в keystore.properties путь к хранилищу ключей и пароли
./gradlew :app:assembleRelease
```

Для подписанных релизов через GitHub Actions задайте секреты репозитория:

| Секрет | Описание |
|--------|----------|
| `KEYSTORE_BASE64` | Файл `.jks` / `.keystore` в Base64 |
| `KEYSTORE_PASSWORD` | Пароль хранилища ключей |
| `KEY_ALIAS` | Псевдоним ключа |
| `KEY_PASSWORD` | Пароль ключа |

Без секретов процесс релиза всё равно публикует **неподписанный** APK, который можно подписать вручную и установить.

## Выпуск релиза

1. Увеличьте `versionCode` / `versionName` в `app/build.gradle.kts` (или передайте Gradle `-PversionName=` / `-PversionCode=`).
2. Сделайте коммит и отправьте его.
3. Поставьте тег и отправьте его:

```bash
git tag v1.2.0
git push origin v1.2.0
```

Формат тега: `vX.Y.Z` (например, `v1.2.0`, а не `v.1.2.0`). [Процесс релиза](.github/workflows/release.yml) собирает `tpms_vX.Y.Z.apk` и прикладывает его к GitHub Release.

## Разработка

```bash
./gradlew :app:testDebugUnitTest   # модульные тесты
./gradlew :app:lintDebug            # lint
./gradlew :app:assembleDebug        # отладочный APK
```

Основные файлы: `service/TpmsMonitorService.kt`, `data/usb/DongleSession.kt` + `data/usb/FrameDecoder.kt` (чтение и разбор USB), `data/repository/TpmsRepository.kt`, `ui/main/CarTopDown.kt` + `ui/main/CarStage.kt` (сцена главного экрана), `ui/widget/WidgetCarRenderer.kt` (виджет с машиной), `ui/onboarding/OnboardingScreen.kt`.

### Рендеры машины

Изображения машины в `app/src/main/res/drawable-nodpi/car_3d_*.webp` отрисованы в Blender скриптами из [tools/car_render](tools/car_render/README.md). 3D-модели и HDRI в репозитории нет; где их взять, написано в README по ссылке.

### Отладка USB

```bash
adb shell dumpsys usb
adb logcat -s TPMS_HID TPMS_RAW TPMS_WIDGET BootReceiver
```

### Профиль эмулятора Teyes

Профиль AVD, приближённый к магнитоле Teyes CC3, описан в [tools/README.md](tools/README.md).

## Участие в проекте

Сообщения об ошибках, отчёты о магнитолах и pull request'ы приветствуются — см. [CONTRIBUTING.md](CONTRIBUTING.md) (на английском). Соблюдайте [Code of Conduct](CODE_OF_CONDUCT.md); об уязвимостях сообщайте, как описано в [SECURITY.md](SECURITY.md). Доступность: [ACCESSIBILITY.md](ACCESSIBILITY.md).

## Лицензия

MIT — см. [LICENSE](LICENSE).

Модель автомобиля: [«Generic Sedan Car»](https://sketchfab.com/3d-models/generic-sedan-car-58c33766470d46e7b2aed542650494e5), автор MMC Works, лицензия [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/); изображения сделаны на её основе. Студийный HDRI: «Studio Small 09», Poly Haven (CC0).

Изменения по версиям — в [CHANGELOG.md](CHANGELOG.md).
