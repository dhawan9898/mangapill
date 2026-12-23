# Mangapill

Native Android manga reader (Kotlin, Compose, Room, OkHttp + Jsoup, Coil). One module, `app`, no
backend of its own: sources are scraped on the device. Layout and data flow: `docs/ARCHITECTURE.md`.

## Build and test

```bash
scripts/setup-android-env.sh        # fresh cloud container only; MAVEN_MIRROR=1 if Maven Central answers 429
scripts/check.sh                    # what CI runs: detekt, unit tests, lint, debug APK
scripts/check.sh testDebugUnitTest --tests '*OpdsParserTest'
SCREENSHOTS=1 scripts/check.sh testDebugUnitTest --tests '*ScreenshotsTest'   # PNGs in app/build/screenshots
```

- There is no emulator (no KVM in cloud sessions). Robolectric covers Room and Compose on the JVM
  (`app/src/testDebug`); touch feel, performance and real devices stay unverified.
- `LiveHealthTest` asks the real sites and runs only with `LIVE_HEALTH=1` (daily GitHub workflow).
  Cloud sessions block most source hosts, so a live failure here proves nothing.

## Things that bite

- **Merging to `main` publishes a signed release** that the app offers as an update.
- `versionCode` comes from CI. Never commit keystores (see `SECURITY.md`).
- Room schema changes need a new file in `app/schemas` and a `Migration` in `AppDatabase.MIGRATIONS`.
- detekt: fix new findings. Do not regenerate `config/detekt/baseline.xml` to get green.
- `android.*` calls return defaults in plain unit tests; use Robolectric when behaviour matters.

## Models for subagents

`check-runner` (Haiku) for builds and test runs, `implementer` and `reviewer` (Sonnet) for code.
Keep Opus for design decisions that span many files.
