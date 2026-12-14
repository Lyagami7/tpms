# Contributing to TPMS Monitor

Thanks for helping. TPMS Monitor watches tyre pressure while you drive, so the bar is "a driver can rely on it": a missed or false alert matters more than a missing feature.

## Ways to help

- **Report a bug** — use the *Bug report* issue form and attach the diagnostic report with the event log: Settings → tap **Version** seven times → **Service menu** → turn on **Record event log** (and **Debug tools**), make the problem happen again, then **Open debug console** → **Share full**. The log keeps the last 500 events in memory only, so export it before the app is closed or the head unit sleeps.
- **Report a head unit** — the app recognises head unit platforms (FYT/Teyes, Topway, MediaTek, Qualcomm HCT, Microntek MTCD, Allwinner, ATOTO, DUDU) from what the device reports about itself. Most of them were never tested on real hardware. The *Head unit report* issue form asks for the diagnostic report's `Head unit:` line and whether monitoring survives the head unit's sleep — the most useful thing you can send.
- **Suggest a feature** — use the *Feature request* form; describe the situation in the car, not only the solution.
- **Send a pull request** — see below. For anything larger than a small fix, open an issue first so we agree on the approach.

## Building

Requirements: JDK 17, Android SDK (platform 35), a device or emulator with Android 9+ (API 28).

```bash
./gradlew :app:testDebugUnitTest   # unit tests
./gradlew :app:lintDebug           # lint
./gradlew :app:assembleDebug       # debug APK
./gradlew :app:installDebug        # install on a connected device
```

CI runs the same three tasks on every pull request to `main`.

USB debugging:

```bash
adb shell dumpsys usb
adb logcat -s TPMS_HID TPMS_RAW TPMS_WIDGET BootReceiver AlertSound
```

[tools/README.md](tools/README.md) describes an emulator profile that approximates a Teyes CC3 head unit.

## Code guidelines

- **Kotlin, Compose, Hilt, Room.** Follow the style of the surrounding code; keep functions small and names plain.
- **Pure logic in `domain/`, with unit tests.** Alert rules, wheel placement, head unit detection and similar decisions are pure functions or objects without Android dependencies; Android glue lives in `service/`, `data/` and `ui/`. A change in behaviour comes with a test.
- **Comments explain the code itself** — why it is the way it is — not a ticket or a plan.
- **Both languages.** Every user-facing string goes to `values/strings.xml` (English) and `values-ru/strings.xml` (Russian). Write for any driver, including older people: plain words, no jargon, menu paths spelled out.
- **No secrets or local files.** Never commit `local.properties`, keystores, `keystore.properties`, build output or editor/agent folders; `.gitignore` covers them.

## Translations

The app ships in English (`values/`) and Russian, Ukrainian, German, French, Spanish, Portuguese (Brazil), Italian, Polish, Turkish, Arabic, Vietnamese, Indonesian (`values-in/`) and Simplified Chinese (`values-zh-rCN/`). Only English and Russian were written by people who speak them; the rest were machine-assisted and need a native speaker's eye — above all the alert texts (`alert_*`), which a driver must understand at a glance.

- **Fix a translation** — use the *Translation fix* issue form, or edit `app/src/main/res/values-<language>/strings.xml` directly and send a pull request. Keep placeholders (`%1$s`, `%d`) exactly as in English; use the menu names the head unit shows in that language.
- **Add a language** — copy `values/strings.xml` to `values-<language>/`, translate it, and add the language to `res/xml/locales_config.xml`, `resourceConfigurations` in `app/build.gradle.kts` and `AppLanguage` (with its own name). Lint fails the build on any missing string.
- **Right-to-left** — in Arabic the layout mirrors, except where a position means a wheel (the main screen, the wheel swap picture, the strip widget, notifications and the mini panel), which stay left-to-right.

## Commits and pull requests

- Commit messages follow [Conventional Commits](https://www.conventionalcommits.org/): `feat(widgets): ...`, `fix(usb): ...`, `docs(readme): ...`, `chore: ...`. The subject says what changes for the user or the code; the body says why.
- One topic per pull request. Fill in the pull request template: what changed, how you tested it, on which hardware.
- Update [CHANGELOG.md](CHANGELOG.md) under *Unreleased* for anything a user would notice.
- Update both [README.md](README.md) and [README.ru.md](README.ru.md) when a documented behaviour changes.

## Testing on hardware

Unit tests cannot show what a head unit firmware does to a background app in sleep, so for changes around USB, sleep/wake, alerts or head unit detection please say in the pull request what you tested on:

- head unit or phone model, Android version;
- TPMS dongle (VID:PID from the diagnostic report);
- whether monitoring came back on its own after the head unit slept.

## Code of conduct

This project follows the [Code of Conduct](CODE_OF_CONDUCT.md). Security problems go through the [security policy](SECURITY.md), not public issues.
