# MobiAgent AI — Build & Project Guide

MobiAgent AI is a native Android voice-first/text-capable personal assistant app built with Kotlin, Jetpack Compose, and Material 3, following the MobiAgent AI specification package (single-module MVP, `:app`).

## Current configuration

- JDK 17
- Gradle Wrapper 8.11.1
- Android Gradle Plugin 8.7.3
- Kotlin 2.0.21 (Compose compiler plugin 2.0.21, KSP 2.0.21-1.0.27)
- `compileSdk = 34`, `targetSdk = 34`, `minSdk = 31` (Android 12+)
- Build Tools 34.0.0
- Dependencies pinned in `gradle/libs.versions.toml`: Compose BOM 2024.09.03, Material 3, lifecycle 2.8.5, activity-compose 1.9.2, Room 2.6.1, DataStore Preferences 1.1.1, OkHttp 4.12.0, Coroutines 1.9.0

## Build commands

From the repository root:

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

APK output: `app/build/outputs/apk/debug/app-debug.apk` (debug-signed).

## Cloud build (GitHub Actions)

`.github/workflows/android-build.yml` runs on pushes and pull requests to `main`:

1. Checkout
2. JDK 17 (Temurin)
3. Android SDK: `platform-tools`, `platforms;android-34`, `build-tools;34.0.0`
4. Gradle cache
5. `./gradlew :app:testDebugUnitTest`
6. `./gradlew :app:assembleDebug`
7. Generate `app-debug.apk.sha256`
8. Upload artifact `mobiagent-debug-apk` (APK + checksum)

No local Android Studio, SDK, or NDK is required for cloud builds.

## Implemented (P0 vertical slice)

- Assistant ON/OFF session state and dashboard with status, provider/model info, quick-action chips
- Text commands with a typed `AiProvider` abstraction and Gemini adapter (configurable model ID, default `gemini-3.5-flash-lite`; key sent in `x-goog-api-key` header)
- Gemini API key entry, masked field, Android Keystore-backed AES/GCM encryption at rest, delete, and live "Test connection"
- Strict local validation of model task-plan JSON against the spec schemas; unknown tools/fields, duplicate steps, R4 plans, and expired plans are rejected
- Local `PolicyEngine` with R0–R4 risk levels, prohibited-request refusal, risk escalation (never lowered by the model), and payload-hash binding for approvals
- Approval dialog for R3 external side effects (exact tool, target, payload; default action is cancel; single-use confirmation)
- Tool registry: `speak_response`, `open_uri`, `open_app` (allowlisted packages), `web_search` (browser handoff), `create_local_note` (Room-backed + postcondition verification), `share_text_to_app` (Android Sharesheet handoff, never claims delivery)
- Room database: tasks, task steps (timeline + verification), approval records, local notes
- DataStore preferences: dark theme (default), TTS toggle, response language (`en-US` / `ur-PK`), model ID
- Push-to-talk speech recognition (runtime microphone permission requested only on demand, editable transcript) and Android TextToSpeech output with voice-availability fallback notice
- Compose UI: Home, Tasks & History, Settings (provider, voice & language, permissions, privacy/data deletion, diagnostics)
- Unit tests: policy/risk classification, task-plan validation, URI validation, provider response/error mapping, secret masking

## Known limitations / not yet done

- Debug APK only; release signing is not configured.
- No physical-device test pass has been recorded yet; on-device verification of microphone, speech recognition, TTS voices, live Gemini requests, and app handoffs is still required.
- No instrumentation tests yet.
- Not implemented (P1+): OpenRouter and Groq adapters, provider fallback UI, Gemini Live realtime voice, MediaProjection screen context, Accessibility-based automation, calendar/email compose integrations, usage/quota dashboards.
- The Gemini Interactions API is documented as the recommended surface for new projects; this slice uses the still-supported `v1beta` `generateContent` endpoint and a user-configurable model ID.
- Client-side BYOK keys are encrypted at rest, but can still be extracted on a compromised device while in use.

## Install / test on an Android 12+ device

1. Download artifact `mobiagent-debug-apk` from the latest green GitHub Actions run (or use `adb install -r app-debug.apk`).
2. Allow installation from the file manager/browser if prompted.
3. Open MobiAgent AI → Settings → paste your Gemini API key → Save key → Test connection.
4. Home → turn Assistant ON → type or speak a command (e.g., "Open Chrome", "Create a local note: milk and eggs", "Search the web for weather").
5. Test an R3 action (share text) and verify the approval dialog appears before the share sheet, and Cancel performs nothing.
6. Test Stop/OFF: microphone and TTS stop; microphone permission denial leaves text mode usable.
