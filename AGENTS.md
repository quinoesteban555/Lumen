# AGENTS.md

Notes for coding agents (and people) changing Lumen. Read [CONTRIBUTING.md](CONTRIBUTING.md) too.

## What Lumen is

A controller-first home screen for Android handhelds, in Kotlin and Jetpack Compose, styled after the Playnite theme
Selene. It must work on a stock, unrooted device: no feature may need root, an unlocked bootloader, flashing, or PC/ADB
commands. Shizuku and the accessibility service are optional extras, and everything degrades cleanly without them.

Modules: `:app` (UI and Android glue), `:core` (library, launch, settings, database, metadata), `:privileged`
(Shizuku worker, depends on nothing else), `:benchmark`. Cloudflare Workers for art and game info are in `server/`.

## Rules

- **Controller first.** Every screen works with the D-pad, A/B and the shoulder buttons, and by touch. Focus is always
  visible, predictable, and restored when you come back.
- **Match the look.** Use the theme tokens and `scale.su(...)` sizing, and reuse the existing rows, dialogs and menus.
- **Short, plain copy.** No subtitles under headings, no explaining the obvious, no marketing or chatty phrases.
  Explanatory text only for errors, permissions, warnings and unfamiliar settings, in one short sentence.
- **Never risk user data.** Play history, favourites and profiles survive every upgrade. Room schema changes need a
  migration in `core/.../db/LumenMigrations.kt`, the exported schema, and a migration test.
- **Never end a game behind the player's back.** Games are only closed through Android's own Force stop, when the
  player asks.
- **No secrets in the app.** No API keys in the APK or the repo. Keys a player enters stay on their device.
- **Privacy.** Read [PRIVACY.md](PRIVACY.md); update it when you change what Lumen stores or sends.
- **Tests with every fix.** A unit, Robolectric or Compose test that would have caught the bug. Run
  `./gradlew testDebugUnitTest :app:assembleDebug :app:lintDebug` before opening a PR.
- **Small changes.** Fix the root cause; no unrelated refactors.

## Testing on a device

`tools/qa/` drives a connected device over adb (keys, screenshots, recordings, scripted scenarios). See its README.
Anything visible or interactive should be checked on a real device, not just in tests.
