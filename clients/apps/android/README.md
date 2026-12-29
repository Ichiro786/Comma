# Comma Android

Native Kotlin client (Android Views), a standalone Gradle project in `clients/apps/android` outside the pnpm workspace. Rules: [AGENTS.md](AGENTS.md) (every scrolling surface uses `:scroll`); [design](docs/DESIGN.md), [scrolling](docs/SCROLL.md), [release isolation](docs/R8.md).

## Requirements

Device Android 15 (API 35)+; compile SDK 37, Build-Tools 37.0.0; a JDK to start Gradle (daemon JDK 25 from `gradle/gradle-daemon-jvm.properties`, bytecode 17); NDK 27.2.12479018 and CMake 3.22.1; Python 3; Node 24 and pnpm with `pnpm install` at the repository root. Set `ANDROID_HOME` or `sdk.dir` in untracked `local.properties`.

## Client core

Session, chat, tasks, and account settings come from `clients/packages/core`, run in Hermes by `:core` (`clients/packages/core/native/engine.cpp` via `core/src/main/cpp/jni.cpp`). The app adds the bearer to API requests; the core never sees it (`SessionCustody.kt`). `:app:bundleCore` compiles the core into app assets; `node clients/packages/core/scripts/mobile-check.ts` starts that bundle in the shipped Hermes.

## Build and test

```sh
./gradlew --max-workers=2 test lint      # lint first runs :app:checkScrollUsage
./gradlew --max-workers=2 assembleDevDebug assembleStagingDebug assembleProdRelease assembleDevBenchmark
./gradlew --max-workers=2 :macrobenchmark:assembleBenchmark
python3 -m unittest discover -s scripts -p 'test_*.py'
python3 scripts/verify-scroll-usage.py
python3 scripts/verify-release-isolation.py --dexdump "$ANDROID_HOME/build-tools/37.0.0/dexdump"
```

Keep `--max-workers=2` on machines with less than 12 GB (Kotlin runs out of memory with more). CI's `scripts/ci-gradle.sh` uses 4 workers and `--parallel` on macOS VMs with at least 4 cores and 12 GB. CI: `Android Checks` in `.github/workflows/android-checks.yml`: the unit tests of each flavor, lint, the client core and an unsigned arm64 release build. It holds no signing key and publishes nothing.

## Variants

| Flavor  | applicationId                | Backend                           |
| ------- | ---------------------------- | --------------------------------- |
| dev     | `surf.comma.android.dev`     | `http://10.0.2.2:8787` by default |
| staging | `surf.comma.android.staging` | `https://salix-staging.cue.surf`  |
| prod    | `surf.comma.android`         | `https://salix.comma.surf`        |

Dev address: `-Pcomma.devBaseUrl=...`, then `COMMA_DEV_BASE_URL`, then `comma.devBaseUrl` in `local.properties`; only dev allows clear-text HTTP. `debug` has fixtures (`fixtures=true`, `login=true` extras); `release` is R8 full mode with no fixtures; `benchmark` (dev only) is profileable; `internal` (staging only): [Internal builds](#internal-builds).

## Versions

Before each production release, raise `versionCode` in `version.properties` (never reuse or lower it), change `versionName` if needed, and commit. Staging CI uses `1000000 + Client Checks run_number`.

### Automated releases

Android input changes on `main` publish a staging pre-release (private repository only) after checks pass. Production: manual **Android Release** on `main` after that commit's Client Checks succeed; it publishes to [public releases](https://github.com/AFK-surf/Comma/releases) and submits the internal Play version for review. Published APKs and tags are never replaced.
Each environment signs with a fixed key from a ZIP (`signing.jks`, `signing.properties`) kept as a 1Password attachment, never in Git.

## Google Play

Client Checks builds the production AAB (version code `1000000 + run_number`); run Client Checks manually on `main` when no Android input changed. Android Release uploads it to internal testing and promotes the same version code to production review.

```sh
pip install -r .github/scripts/android-play-requirements.txt
android_play.py upload-internal --artifacts android-artifacts
ANDROID_RELEASE_NOTES=... android_play.py submit-production --version-code CODE --version-name NAME
```

Account setup: enable the Google Play Android Developer API; create a dedicated publisher service account; restrict GitHub OIDC to `AFK-surf/Cue`, `refs/heads/main`, Environment `android-production`; grant it app-scoped testing and production release access to `surf.comma.android`; set `PLAY_WORKLOAD_IDENTITY_PROVIDER` and `PLAY_SERVICE_ACCOUNT` in that Environment. Never export a service account key.

## Internal builds

`stagingInternal` connects to staging as `surf.comma.android.staging`, release-configured, with no test data or telemetry. Its key must live outside the Git repository (default `~/.comma-android/internal.keystore`); it never falls back to the debug key.

```sh
scripts/create-internal-keystore.sh   # once; shows the password once, save it and back up the keystore
scripts/build-internal.sh             # builds, verifies with apksigner, runs isolation check, writes dist/
```

```properties
COMMA_INTERNAL_KEYSTORE=~/.comma-android/internal.keystore
COMMA_INTERNAL_KEY_ALIAS=comma-internal
COMMA_INTERNAL_STORE_PASSWORD=<from the password manager>
COMMA_INTERNAL_KEY_PASSWORD=<the same password>
```

`chmod 600 local.properties`; never put passwords in arguments or logs. Output: `comma-staging-<versionName>.apk` (+ `.sha256`), its R8 mapping (keep it with the APK), and `CHANGELOG.txt`. Each build tags `android-internal/<versionCode>` locally and stops on a reused or lower code. A device with a differently signed staging build must uninstall it first (loses local data).

## Chat

Share as image refuses selections over 600 visible characters and needs no permission (MediaStore `Pictures/comma`, read-grant share).

## Mini Apps

Public `/a/<token>` links: the manifest claims `/a/` on `app.comma.surf` and `app-staging.comma.surf` with `autoVerify`, which needs `/.well-known/assetlinks.json` with the release certificate's SHA-256; until served, members must enable the links manually. Viewing creates no Install; the token never reaches the frame.
`MiniAppActivity` (`platform: "android"`) has the iOS capability set. The host page runs at a private origin; the app frame is sandboxed with an opaque origin and the host gets one `MessagePort` via `postWebMessage` to the host origin only. Never use `addJavascriptInterface` (every frame could reach it). The WebView refuses all network except the bundled `mini-app-host.js`, plus navigation, windows, file choosers, permissions, dialogs, and DOM storage.
Limits: 10 s startup, 8 concurrent calls, 48 KiB chunks; photos re-encoded ≤ 2048 px without metadata, six photos, 4 MiB each, 8 MiB total. Links and Task proposals need confirmation; draft text never sends. Nothing replays after close.

## Dynamic UI

A declarative widget (`payload.view`) is drawn in its chat row with native views (`ViewTreeView`), under the shared contract in `viewTree.ts`. Its state changes update those views in place and are saved 160 ms after the last change, and when the row or the app leaves the screen. Only rows on the page read the core; 32 widgets stay ready per page. A button's request goes to the composer as a draft; the user sends it.

Every other widget shows its summary and opens in a sheet: one isolated runtime per opened widget (`dynamic-ui-host.js`), sandboxed opaque-origin frame with a bound `MessagePort`; messages ≤ 40,000 UTF-8 bytes rechecked by `DynamicUiFrame`. Proposals need Add to draft and a later send; links must be HTTPS without credentials and confirmed; state ≤ 32 KiB.

## Settings

Pages belong to the account and Workspace they opened in. Non-text files open in other apps through private read-only links. New API key values show only until their page closes. Screen views end when the page or app is left.

## Performance

```sh
./gradlew --max-workers=2 :app:assembleDevBenchmark :macrobenchmark:assembleBenchmark
./gradlew :macrobenchmark:connectedBenchmarkAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=surf.comma.android.macrobenchmark.ConversationBenchmarks
```

Settings > Frame times records the time of every frame on the phone, for each screen and motion, and gives a table to copy. It is off until the person turns it on. It keeps counts only, in memory, and sends nothing.

`app/src/main/baseline-prof.txt` lists the app's own code for ahead-of-time compilation. A store install compiles it at once. For a sideloaded APK the system does it later, when the phone is idle; to do it at once:

```sh
adb shell cmd package compile -m speed-profile -f surf.comma.android
```

## Server

Settings > Server shows the server in use, tests it, and switches to a self-hosted one. The sign-in page and the connection error page open the same page.

- Every address comes from `Servers`. It gives the build's own server (`flavorEndpoints` in `app/build.gradle.kts`) or the one the person chose. Do not write a host anywhere else.
- The person enters a URL or a domain. The app derives `api.`, `admin.` and `salix.` beside the web app ([Public access](../../../systems/DEPLOYMENT.md#public-access)). A self-hosted server must use HTTPS on the standard port.
- The app checks each part before a switch. The web app and the API must pass. The app does not use Admin or Salix on a self-hosted server, so their faults do not stop a switch. A check sends no account data and follows no redirect.
- A switch starts the app again. Credentials, the client core's database, downloads, media caches, account preferences and web storage are separate for each server. Theme, text size, glass, notification and voice engine settings, and the Gemini key, belong to the phone.
- A chosen server that does not answer stays chosen. The app never goes back to the built-in server by itself.
- For Google sign-in, the server needs `comma.google_auth.android_client_ids`: the ID of an Android OAuth client with this app's package name and signing SHA-1, in the Google Cloud project of `web_client_id`. The Server page shows both values. Email codes need no change.
- `comma.suggestedServer` in `gradle.properties` is the address the page offers first.
- When the app cannot open a chat, the error page names the cause: DNS, certificate, timeout, refused connection, or the server's status and error code for a request. A server that answered is not reported as unreachable for that request.
- **Copy diagnostics** (error page and Server page) gives the server, its addresses, the app build, the signing SHA-1, the last check and the last 40 requests. It holds no token, header, body, query or ID (`RequestLog`). Failed requests also go to the system log with the tag `CommaRequest`.

## Credentials and local data

Settings > Voice > Call engine selects what answers a call on this device. **Comma voice** is the default.
**Gemini Live** connects this device to the Google Live API with the user's own key. Google receives the call audio. When _Share chat and memory_ is on, Google also receives up to 20 recent messages and the saved memory, and the model can send messages to Comma. The key is AES-GCM encrypted with the Keystore key in the no-backup directory, and goes only to `generativelanguage.googleapis.com` in a header.
**Transcribe and reply** sends each spoken turn to the chat as a message and reads the answer with the device's speech engine.

Session credentials are AES-GCM encrypted with a 256-bit Android Keystore key and written atomically to the no-backup directory; never to logs, exceptions, saved UI state, or `BuildConfig`. Sign-out and account changes clear credentials and per-account caches.

## Licenses

AGPL-3.0-only ([LICENSE](../../../LICENSE)). [NOTICE](NOTICE) lists Apache-2.0 code in `:scroll`; shipped license texts are in `app/src/main/assets/licenses/`; every licensed icon is registered in `IconSources`. Provider marks: `pnpm --dir clients/packages/ui export:provider-marks <key>`.
