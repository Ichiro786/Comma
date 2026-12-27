# Android custom server URL plan

Goal: let self-hosters point the Android app at their own Comma instance (e.g. https://api.example.com) without rebuilding.

## Current state
- `BACKEND_BASE_URL` is baked at build time in `clients/apps/android/app/build.gradle.kts` (`strings.put("BACKEND_BASE_URL", backendBaseUrl)`).
- Read via `BuildConfig.BACKEND_BASE_URL` in: `auth/AuthGraph.kt`, `media/MediaGraph.kt`, `MainActivity.kt`, `settings/SettingsHost.kt`, `dynamicui/DynamicUiSheet.kt`, `settings/desktop/CollaborationPages.kt`.

## Design
1. Add `ServerConfig` (SharedPreferences/DataStore): `customBaseUrl: String?`, default null = BuildConfig value.
2. Single accessor `ServerConfig.baseUrl(context)`; replace every direct `BuildConfig.BACKEND_BASE_URL` read above.
3. Settings + pre-login screen: "Server" field with validation (https only except localhost/debug, no path/query/fragment, trim trailing slash), "Test connection" (GET health/auth endpoint), Save, and Reset to default.
4. On change: sign out, clear auth tokens, caches keyed by base URL, and restart process so singletons (AuthGraph/MediaGraph) rebuild against the new origin.
5. Deep links / mini-app web host derive from the effective base URL, not BuildConfig.
6. Migration: existing installs keep default; no behavior change until a custom URL is saved.

## Tests
- Unit: URL normalization/validation; default fallback; stateKey isolation per server.
- Manual: switch to self-hosted instance, login, task flow, media upload, switch back, confirm session isolation.

## Out of scope
- Multiple simultaneous accounts/servers; http cleartext in release builds.
