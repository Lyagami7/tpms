# Changelog

All notable changes to TPMS Monitor. Versions follow the release tags (`vX.Y.Z`).

## [Unreleased]

### Fixed
- Indonesian alerts now distinguish a pressure drop from a leak and explicitly flag low sensor batteries.

## [1.1.7a4] — 2026-12-15

### Project
- The repository and the monitoring service are split into small tested parts (wheel state, fault and recovery state, snapshot and history writers, slow-leak check, wake signals, search backoff, widget and notification outputs). No change in behaviour; this build is for checking that on head units.
- New tests for the wake logic (including concurrent wakes), the snapshot pacing, the history writer, the slow-leak check and the recovery state under contention.

## [1.1.7a3] — 2026-12-14

### Reliability
- **A puncture frame is no longer lost behind noise:** on a 55AA receiver, more than 256 junk bytes in one USB packet threw away the valid frame after them.
- **A settings file broken by a power loss** no longer stops the app for good: it used to crash on every start, and the service restarted into the same crash. A broken file is replaced; a read error keeps the defaults and tries again.
- Stopping monitoring while the dongle was being opened no longer leaves it held, which blocked every later connection until a reboot, and no longer brings back the readings that were just cleared.
- The header no longer says "connected" while reconnecting.
- The battery button in System check opens the battery optimisation list on every head unit (it did nothing outside FYT).
- Alert notifications come back after notifications are switched on again.
- The notification permission is no longer asked again on every day/night switch.
- Fewer flash writes and redraws: the last readings are saved at most every 15 s while unchanged (changes and alerts at once), the heartbeat every 25–30 s; widgets and the persistent notification are redrawn only when what they show changed.
- A half-opened dongle is released.

### Project
- New tests: a puncture from raw 55AA / HID bytes to the red window with its signal; an unacknowledged *Danger* keeps its window and signal whatever else happens; the alert rules stay free of Android code.
- Debug builds log disk and leak problems (StrictMode); test coverage report in CI.

## [1.1.7a2] — 2026-12-13

### Alerts
- **A fast leak on a HID receiver** raises *Danger* while the pressure is still falling. Before, a reading had to be confirmed by a second one within 7 kPa, which a puncture never sends, so the alert came only once the tyre was nearly empty.
- A really flat spare on a 55AA receiver is shown once the receiver has reported a sensor in the spare slot.

### Reliability
- History is written when a value changes or once a minute, not on every repeat of a 55AA receiver (up to 170 000 rows a day before), sparing the head unit's flash.
- A refused start after boot is retried, as intended.
- Imported settings are kept within the ranges of the service menu.
- The event log no longer loses lines written at the same time, and frames no longer push session events out of it.
- The alert state is still remembered when the first read after start is slow.
- Backups no longer carry the run marker, the last readings or the history to another device.

### Project
- Target Android 16 (API 36), Android Gradle Plugin 8.10.1, Gradle 8.11.1.
- Release builds are really shrunk by R8 (names kept for readable crash reports); Room schemas are exported.

## [1.1.7a1] — 2026-12-13

### Alerts
Fewer and clearer alerts, prompted by a car whose sensor batteries ran down.
- **A sensor that stops responding** is *Attention* — most often a flat battery — and *Danger* only when its pressure was low or falling before. On a 55AA/Deelife receiver such a sensor freezes on its last value (e.g. +17 °C on a −5 °C day); it is now found even when two sensors went quiet at once, within ten of the other wheels' usual gaps (HID: 2–30 min, 55AA: 10–45 min).
- **Lower than the other side of the axle** is its own *Attention* alert with both pressures, no longer "fast pressure loss". The other wheel's pressure is brought to this wheel's temperature, and a frozen sensor is not compared.
- **Fast pressure loss** is counted at one temperature: a tyre cooling down is no leak. The receiver's leak flag (also raised when a sensor is screwed on) counts only with low pressure.
- New: **slow leak** (a wheel lost 0.2 bar more than the others in a week), **hot wheel** (20 °C above the others for 5 minutes — brake or bearing), **faulty sensor** (values that jump away and back, three times in a trip; such jumps are no longer shown), **low spare** (a banner line without a signal), and a hint when a **new sensor** is heard on no wheel.
- **Low sensor battery** is a quiet icon next to the wheel name, not an alert.
- **Monitoring not working** is *Attention*.
- *Attention* speaks only after holding for a minute; the same alert on the same wheel is announced again only after 30 minutes back to normal or in a new trip; several wheels at once give one line («Low pressure: …») and one signal; low on every wheel alike adds "most likely the cold".
- The red window has **«Don’t repeat»** next to «Got it»: no reminders of those faults until the trip ends; a worsening still rings.
- Service menu experiment for 55AA receivers: acknowledge every tyre frame, so a receiver that then stops repeating its cache reveals a silent sensor within minutes. The event log shows frames per minute per wheel.

### Languages
- Twelve more languages: Ukrainian, German, French, Spanish, Portuguese (Brazil), Italian, Polish, Turkish, Arabic, Vietnamese, Indonesian and Simplified Chinese. Machine-assisted, not yet reviewed by native speakers; a *Translation fix* issue form collects corrections.
- Onboarding starts with the language: every language under its own name, the system language preselected, so «Next» keeps it.
- Settings → Display → Language is now a scrollable list, each language under its own name; Android 13+ also shows them in the system "App language" page.
- Arabic is laid out right to left, except where a position means a wheel (main screen, wheel swap picture, strip widget, notifications, mini panel).

### Project
- README shows what the two alert levels look like on the main screen.
- Issue forms ask for the event log and explain how to record it; a Markdown template for questions.
- Release texts come from this changelog, under a short install guide.

## [1.1.6] — 2026-12-06

### Design
- New main screen: an x-ray car on the road (rendered in Blender, `tools/car_render`), each tyre tinted by its state — green, amber, red, grey without data — with the running gear drawn in; pressure over temperature beside every wheel on its axle's line.
- Alert banner with what to do ("Stop in a safe place and check the tyre"); the header shows the warning state and the recommended pressure.
- New colour system and typography; dark, light or automatic appearance shared by the app and the widgets.
- Car widget redrawn in the same style (road, x-ray car, tinted tyres, readings); the compact widget and the notification use the app's colours.
- Notification small icon: the ISO TPMS telltale.
- The floating mini panel can sit top centre (as before), top left/right or bottom left/right, so it does not cover a car launcher's buttons.
- Two more home screen widgets for car launchers: a narrow column with the four wheels one under another (side panels, portrait screens) and a 1×1 status tile with the worst wheel's colour and pressure. When the launcher cannot pin widgets, the hint follows it: AGAMA (no third-party widgets) points to the mini panel, CarWebGuru to its desktop editor.

### Settings
- Settings in plain words for any driver, autosaving without a Save button: Tyres (recommended pressure with the alert limits spelled out in your unit), Wheel sensors, Alert signal, Display, System check, About.
- Recommended pressure: one target pressure with a stepper, or "tyres just inflated — use as the norm" (asks before it changes anything); low / high alert limits follow it (80 % / 135 %). The old absolute low limit is migrated; settings export v4.
- Sensors: swap the sensors of two wheels with one tap on the car picture after a tyre rotation — along a side, across an axle or along a diagonal; below, each wheel shows its live pressure first and the sensor id in small print, and a sensor can be picked by its live pressure.
- Reading correction (on its own screen): a per-sensor pressure offset (up to ±1 bar) set against an accurate gauge; it follows the sensor through a tyre rotation, applies to alerts, history and widgets, and is included in settings export v5 and the diagnostic report.
- Language: System / English / Русский (Android 13+ also in the system "App language" page); the APK ships only English and Russian resources.
- Expert options moved to a service menu, unlocked by tapping the version seven times.
- System check (service, battery, notifications, alert window and sound, the head unit's own steps) on its own screen; Teyes steps numbered, each with its menu path.

### Alerts
- Two alert levels: **Attention** (deviation, you can drive on — yellow) and **Fault** (do not drive — red). Fault: pressure below 65 % of the recommended, fast pressure loss (leak flag, −0.3 bar in 10 min, 0.4 bar below the other wheel of the axle), tyre at 100 °C (overheat limit + 15 °C), sensor lost, monitoring not working.
- Fault: a red window over any app (navigation, music, FrontApp) with the wheel, values and what to do, and a signal every 30 s until «Got it»; afterwards it comes back after a reminder interval (1–30 min, default 5). Worsening rings at once.
- Attention: a yellow banner with a short chime, once per alert type; «Mute 30 min» applies to attention only.
- Alert windows never close by themselves: the red one only with «Got it», the yellow one only with «×»; alerts that cleared meanwhile stay as "back to normal" lines.
- Alert notifications stay as long as the problem lasts (not swipeable; on Android 14+ a swiped one comes back silently); a fault has «Got it» in the notification and on the main screen.
- Signals are the app's own sounds at the alarm volume, ducking music; the alert notification channel is silent (channel settings reset once).
- Settings → Alert signal → "Can't hear the signal?": pick alarm, navigation or media by ear — each plays the fault signal at once; volume and the system notification settings below. FYT head units (Teyes and others) default to media (the alarm stream may not reach the speakers there), other devices to alarm; System check shows the volume of the chosen one; settings export v7. The first signal no longer falls back to a beep while its sound is still loading.
- Onboarding asks for "Display over other apps"; System check shows the alert window permission and the alarm volume; two test buttons in Settings → Alert signal ("Danger" and "Attention"). The reminder interval is chosen in a list ("in 5 minutes"); settings export v6.
- One notification per wheel for real alerts only (low / high pressure, signal lost); each alert type rings once per episode, swiping keeps it hidden, "Mute 30 min" survives restarts; only live data rings.
- Debounced alerts: hysteresis on clear, leak flag held 15 s, battery warning latched 10 min.
- Alerts sound on the alarm stream (new "TPMS Alerts" channel; earlier custom channel settings are reset), category alarm; "Full-screen warning" now works: a ringing alert opens the app over the screen (needs "Display over other apps").
- A further pressure drop of 0.25 bar rings again, also after a swipe or a mute; high tyre temperature now gets a notification too.
- "Mute 30 min" silences only the wheels alerting at that moment (another wheel still rings) and is gone from the persistent notification.
- A new trip (wake after a sleep, or a start after the process was killed in it) rings ongoing alerts again.
- New: "Tyre pressure monitoring is not working" with sound when known wheels get no live data for 2 min with the screen on.
- New: signal lost for an HID sensor silent 10 min while the others transmit, and for an AA55 sensor whose value stays frozen 45 min while the others change; low pressure when a wheel is 0.4 bar below the other wheel of its axle.
- HID readings confirm within 3 min with a small tolerance, so a falling pressure is no longer held back.
- System check verifies the alert channel sound. Widgets show the clock time of the data instead of "N min ago".

### USB and background work
- FYT head units of any brand (Joying, Mekede, FunRover, Ekiy, Isudar, NaviFly, ...) are recognised as FYT and no longer taken for a Teyes: they get the auto-start-after-sleep steps and the head unit checklist, without FrontApp for Teyes (which only works with the Teyes launcher); the alert sound defaults to the media stream on all of them.
- Other head unit platforms are recognised — Topway (by its «TS10.…» system version), MediaTek/Autochips (Reglink), Qualcomm HCT, Microntek MTCD (Rockchip), Allwinner — and MediaTek DuraSpeed on any device; each gets its own numbered steps with menu paths in onboarding and the System check (quick boot off, after-sleep whitelist, BootControl, launcher auto start, USB "use by default").
- ATOTO and DUDU OS head units get their own first steps: ATOTO's «Shutdown» mode or TPMS as its auto start app; DUDU's auto start (first and second launch) and its keep-in-memory list.
- System check: on Android 14+, when the red window cannot be drawn, a row for the refused full-screen alert (its fallback) with a shortcut to the setting.
- Head unit detection works on Android 11+ too: the head unit packages are declared for package visibility; the diagnostic report names the detected platform, its signals and the default home screen.
- Recovery from stuck USB readers and silent dongles (reopen, process restart, fault in the header).
- Wake on screen-on with suspend detection; diagnosis of a service killed during head-unit sleep.
- USB permission requested once per dongle appearance (with a grace period), quiet "no permission" notification; USB attach through an invisible trampoline activity.
- Wheel placement by receiver label or HID id with per-wheel mapping; AA55 empty slots; stale-data indication per wheel and per connection.
- Android 15: the monitoring service runs as a connected-device service, so it is no longer stopped after 6 hours a day.
- Sensor history in the database is kept for 30 days instead of growing without limit.

### Project
- Contributing guide, code of conduct, security policy and accessibility statement; issue forms for bugs, head unit reports, feature requests and accessibility barriers; a pull request template.
- README in English and Russian with live-looking screenshots.
- The AA55 parser fuzz harness lives in `tools/aa55_fuzz`.

## [1.1.4a2] and earlier

See the [GitHub Releases](https://github.com/drrhaos/tpms/releases).
