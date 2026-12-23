# MobiAgent AI — Build, Audit & Project Guide

MobiAgent AI is a native Android voice-first/text-capable personal assistant app built with Kotlin, Jetpack Compose, and Material 3 (single-module V1 vertical slice, `:app`). It preserves the V1 push-to-talk design; no V2 Always-On features were added.

## Current configuration

- JDK 17
- Gradle Wrapper 8.11.1
- Android Gradle Plugin 8.7.3
- Kotlin 2.0.21 (Compose compiler plugin 2.0.21, KSP 2.0.21-1.0.27)
- `compileSdk = 34`, `targetSdk = 34`, `minSdk = 31` (Android 12+)
- Build Tools 34.0.0
- Dependencies pinned in `gradle/libs.versions.toml`: Compose BOM 2024.09.03, Material 3, lifecycle 2.8.5, activity-compose 1.9.2, Room 2.6.1, DataStore Preferences 1.1.1, OkHttp 4.12.0, Coroutines 1.9.0
- No SDK, Gradle, Kotlin, or dependency version was changed during the V1 audit (no compatibility reason found).
- Default model remains `gemini-3.5-flash-lite`; endpoint remains `v1beta` `generateContent` with the key in `x-goog-api-key`.

## Build and verification commands

From the repository root:

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
```

Debug APK output: `app/build/outputs/apk/debug/app-debug.apk` (debug-signed).

Final V1 packaging and verification (performed in CI after a clean build):

```bash
cd app/build/outputs/apk/debug
cp app-debug.apk MobiAgent_AI_V1_FINAL.apk
unzip -t MobiAgent_AI_V1_FINAL.apk
"$ANDROID_HOME/build-tools/34.0.0/aapt" dump badging MobiAgent_AI_V1_FINAL.apk
sha256sum MobiAgent_AI_V1_FINAL.apk > MobiAgent_AI_V1_FINAL.apk.sha256
```

## Cloud build (GitHub Actions)

`.github/workflows/android-build.yml` runs on pushes to `main`, `master`, and `fix/**`, on pull requests to `main`/`master`, and on `workflow_dispatch`:

1. Checkout
2. JDK 17 (Temurin)
3. Android SDK: `platform-tools`, `platforms;android-34`, `build-tools;34.0.0`
4. Gradle cache
5. `./gradlew :app:testDebugUnitTest --stacktrace`
6. `./gradlew :app:lintDebug --stacktrace`
7. `./gradlew :app:assembleDebug --stacktrace`
8. Copy the freshly built `app-debug.apk` to `MobiAgent_AI_V1_FINAL.apk`, verify ZIP integrity with `unzip -t`, inspect package/SDK metadata with `aapt dump badging`, and generate `MobiAgent_AI_V1_FINAL.apk.sha256`
9. Upload exactly one artifact named `MobiAgent_AI_V1_FINAL_APK` containing `MobiAgent_AI_V1_FINAL.apk` (plus its checksum)

No local Android Studio, SDK, or NDK is required for cloud builds. This environment has no local Android SDK/device/ADB, so Android compile, unit tests, lint, APK creation, and APK verification are performed by the cloud workflow.

## Implemented (V1 vertical slice)

- Assistant ON/OFF session state and dashboard with status, provider/model info, quick-action chips
- Text commands with a typed `AiProvider` abstraction and Gemini adapter (configurable model ID, default `gemini-3.5-flash-lite`; key sent in `x-goog-api-key` header, never in URLs/logs)
- Gemini API key entry, masked field, Android Keystore-backed AES/GCM encryption at rest, delete, and live "Test connection"
- Strict local validation of model task-plan JSON against the spec schemas; unknown tools/fields, duplicate steps, R4 plans, and expired plans are rejected
- Local `PolicyEngine` with R0–R4 risk levels, prohibited-request refusal, risk escalation (never lowered by the model), and payload-hash binding for approvals
- Approval dialog for R3 external side effects (exact tool, target, payload; default action is cancel; single-use confirmation)
- Tool registry: `speak_response`, `open_uri`, `open_app` (allowlisted packages), `web_search` (browser handoff), `create_local_note` (Room-backed + postcondition verification), `share_text_to_app` (Android Sharesheet handoff, never claims delivery)
- Room database: tasks, task steps (timeline + verification), approval records, local notes
- DataStore preferences: dark theme (default), TTS toggle, response language (`en-US` / `ur-PK`), model ID
- Push-to-talk speech recognition (runtime microphone permission requested only on demand, editable transcript) and Android TextToSpeech output with voice-availability fallback notice
- Compose UI: Home, Tasks & History, Settings (provider, voice & language, permissions, privacy/data deletion, diagnostics)
- 65 JVM unit tests across provider/network, policy, plan validation, secret/URI security, local note/tool/approval/task cleanup, and speech helper behavior

## V1 complete audit (2026-12-23)

### Scope and method

- Repository: `https://github.com/abdulmoizabdulmoiz152-arch/mobiagent-ai`
- Baseline: `main` at `6b11e82dd1995e6d4e0433bcc6accc72b9a2b22a`; work performed on `fix/v1-complete-audit`.
- All **46 tracked files** present at baseline were inspected (25 main Kotlin files, 4 test Kotlin files, Gradle/version/wrapper files, manifest, resources, workflow, docs, and `.gitignore`). No tracked directory or file type was skipped.
- No file was reset, cleaned, or discarded; earlier crash-hardening work in `6b11e82` was preserved.
- Issues were confirmed from source/code paths and fixed; mocked HTTP/coroutine tests verify failure paths. There was no access to the original device logcat/stack trace from the Nokia 3.4, so the crash explanation below is based on exact source-path evidence, not fabricated device logs.

### Exact root causes of the two reported crashes

**Crash 1 — Settings → Test connection**

1. `HomeViewModel.testConnection()` read the stored key and launched `container.provider.validateKey(key)` inside `viewModelScope.launch` without an exception boundary.
2. Pre-fix `GeminiProvider.validateKey()` validated only `isBlank()`, then built the OkHttp request **outside the `try` block**:
   `Request.Builder().url(...).header("x-goog-api-key", apiKey).get().build()`.
3. OkHttp rejects header values containing newlines, control characters, or non-ASCII characters (`Headers.checkValue`), throwing `IllegalArgumentException` synchronously. A corrupted/invalid stored key (for example a pasted line break or Unicode character) therefore bypassed the later `try`, escaped the `viewModelScope` coroutine on the Main dispatcher, and killed the process.

**Crash 2 — Home → Send**

1. Pre-fix `HomeViewModel.submitCommand()` called `container.engine.executeCommand(...)` in `viewModelScope.launch` with `try/finally` but **no `catch`**, so any exception from key storage, provider request construction, plan execution, or callbacks escaped to the main looper.
2. Pre-fix `GeminiProvider.generateText()` had the same defect as `validateKey`: `Request.Builder().header("x-goog-api-key", apiKey)...build()` was constructed before the `try`. An invalid stored key threw `IllegalArgumentException` before network execution; `AgentEngine` had no outer fallback, so the exception traversed `submitCommand()` and crashed the app.
3. The same path also read the HTTP response body after resumption on the coroutine dispatcher (Main for `viewModelScope`), risking main-thread I/O failures/stalls instead of reading on the OkHttp callback thread.

### Issue inventory

Severity counts: **Critical 2 · High 6 · Medium 14 · Low 8 · Total 30**.

| ID | Severity | File / location | Issue and root cause | Repair | Verification |
|---|---|---|---|---|---|
| C1 | Critical | `providers/GeminiProvider.kt` (`validateKey`), `ui/HomeViewModel.kt` (`testConnection`) | Request/header construction outside `try`; invalid stored key header throws `IllegalArgumentException`; unguarded `viewModelScope` coroutine crashes Test connection. | Validate key chars before request; move request build/execute/parse/error mapping inside guarded boundaries; guard ViewModel coroutine and key storage. | Mocked invalid-key-character test asserts auth failure, zero network calls, no crash. |
| C2 | Critical | `providers/GeminiProvider.kt` (`generateText`), `ui/HomeViewModel.kt` (`submitCommand`), `agent/AgentEngine.kt` | Same unguarded request/header path on Send; uncaught provider/engine exceptions escape main coroutine and force-close. | Same provider/key/header hardening; guarded Send coroutine; outer engine exception boundary with visible reply. | Provider failure/cancellation/exception tests and engine fallback review. |
| H1 | High | `ui/HomeViewModel.kt` (key save/delete, prefs, history, edit flows) | Multiple `viewModelScope.launch` calls and `secretStore`/`prefsStore` operations had no exception boundary; storage/UI failures escaped and crashed the main thread. | Add guarded launch helper with visible in-app error messages; catch key storage failures; rethrow cancellation; default background errors to a notice. | Regression tests for guarded helper/cancellation; code review; lint/build. |
| H2 | High | `providers/GeminiProvider.kt` (`execute`, `validateKey`, `generateText`) | Response body was consumed after continuation resumption (on caller/Main context), and callback resumption raced cancellation. | Read/close response inside OkHttp callback thread; convert protocol/body errors into `HttpOutcome`; guard continuation resume and call cancellation. | 24 mocked provider tests cover HTTP, timeout/offline, malformed/empty responses. |
| H3 | High | `agent/AgentEngine.kt` (`executeCommand`) | No catch-all around task orchestration; unexpected DB/provider/onReply exceptions could escape to `viewModelScope` and crash. | Add outer `Exception` boundary that completes task as failed in `NonCancellable` (itself guarded) and emits a readable reply; keep cancellation path separate. | Existing/new tests + compile/lint; cancellation tests verify propagation. |
| H4 | High | `voice/VoiceController.kt` (init, `startListening`, callbacks, TTS calls) | `SpeechRecognizer.createSpeechRecognizer`, listener setup, transcript extraction, and TTS calls were unguarded; framework exceptions could crash or leave state inconsistent. | Guard recognizer/TTS creation, listener registration, transcript extraction, language/speak/stop calls; surface fallback notices; complete pending callbacks on failure. | Voice helper tests cover speech errors/blank results; lint/build; on-device speech NOT RUN. |
| H5 | High | `ui/HomeViewModel.kt` (`onCleared`), `voice/VoiceController.kt` | `HomeViewModel.onCleared()` called `shutdown()` on the application-scoped voice singleton; after activity/ViewModel recreation voice was permanently disabled. | Remove singleton shutdown; only stop/cancel listening/speaking on `onCleared`; make controller lifecycle app-scoped. | Code review; regression reasoning; device recreation test NOT RUN. |
| H6 | High | `providers/GeminiProvider.kt`, `ui/HomeViewModel.kt` (`readableFailure`) | Raw exception messages (`e.message`) were shown in UI; header/request exceptions can include secret input text. | Map failures to fixed readable messages without raw exception text; keep key out of errors/logs; tests assert dummy key absent. | `readableFailureNeverEchoesRawExceptionMessage` + provider error tests. |
| M1 | Medium | `voice/VoiceController.kt` (`init`, `speak`, TTS callback) | Constructor exception/ERROR status left `ttsReady=false` and pending speech uncompleted; notice stuck at "Preparing voice output…". | Track `ttsUnavailable`; post init handling; immediately complete pending callbacks and show fallback when TTS cannot start/report failure. | Code review; lint/build; on-device TTS NOT RUN. |
| M2 | Medium | `voice/VoiceController.kt` (`onResults`, `firstTranscript`) | Empty/failed recognition results were silently ignored; only the first list item was considered even if blank. | Extract first non-blank transcript; show visible "No speech recognized" notice when results are empty/blank; add pure helpers. | `VoiceControllerHelpersTest` transcript/error tests. |
| M3 | Medium | `AndroidManifest.xml` (`<queries>`) | Only `https` VIEW query was declared; on API 31+ `resolveActivity` could return null for allowlisted `http`/`mailto`/`geo`/`tel`, falsely reporting no app. | Add VIEW intent queries for `http`, `mailto`, `geo`, `tel` alongside `https`. | Manifest diff + CI manifest processing/lint; real handoff device test NOT RUN. |
| M4 | Medium | `data/TaskDao.kt` (`ApprovalDao`), `ui/HomeViewModel.kt` (`deleteTask`) | Deleting a task removed steps/task but left orphaned `approval_records`. | Add `ApprovalDao.deleteForTask`; add tested `deleteTaskCascade`; execute the three deletes in a Room transaction. | `AuditRegressionTest` cascade order/failure tests; Room KSP compile. |
| M5 | Medium | `ui/SettingsScreen.kt` (Open Android app settings) | `context.startActivity(appSettingsIntent)` unguarded; missing handler can throw `ActivityNotFoundException` and crash. | Wrap launch in `try/catch`, store/display readable settings error state. | Compile/lint; code review; device test NOT RUN. |
| M6 | Medium | `ui/HomeViewModel.kt` (`clearAllData`) | Wipe reset database/key/prefs but left stale `assistantOn`, draft, language, TTS/theme/model, voice notice, listening/speaking state. | Cancel tasks/approval/voice first, increment generation, reset all transient/preferences state and defaults after wipe. | Code review; compile/lint; clear-data device test NOT RUN. |
| M7 | Medium | `tools/OpenUrlTool.kt` (all tool `catch` blocks) | Generic `catch (Exception)` swallowed `CancellationException`, turning user-cancelled tasks into tool failures. | Rethrow `CancellationException` before handling ordinary exceptions in all tools. | `createLocalNotePropagatesCancellation`; review of all tool catches. |
| M8 | Medium | `providers/GeminiProvider.kt` (`generateText`, model path) | A model ID consisting only of stripped characters sanitized to blank, producing malformed `/models/:generateContent`. | Reject blank encoded model locally with readable `INVALID_REQUEST` before any network call. | `generateTextRejectsModelIdThatSanitizesToEmptyWithoutCallingNetwork`. |
| M9 | Medium | `ui/HomeViewModel.kt` (`stopTask`, `submitCommand`) | Cancel race could let old coroutine append duplicate "Stopped.", update status after stop, or speak "Stopped."; generation guard was absent. | Increment generation before cancel; check generation in reply/finally/error; compute wasThinking; avoid speaking "Stopped."; set final "READY — stopped"/OFF state. | Code review; cancellation helper test; compile/lint. |
| M10 | Medium | `ui/ApprovalDialog.kt` (payload text) | Long R3 payload summary in AlertDialog was not scrollable and could overflow/clip the confirmation decision. | Add `verticalScroll(rememberScrollState())` to payload text. | Compile/lint; large-payload UI device test NOT RUN. |
| M11 | Medium | `agent/AgentEngine.kt`, `agent/TaskPlan.kt` | Model plans could include `clarifyingQuestion`, but parser/engine ignored it; clarification-only plans could be mishandled. | Update prompt rules; engine returns/stores clarification without executing action steps; add parse coverage. | `TaskPlanValidatorTest.clarifyingQuestionPlanParses`; engine code review. |
| M12 | Medium | `data/PreferencesStore.kt` (`prefs` flow, `setModelId`) | DataStore `data` flow did not catch `IOException`; persisted model IDs were not normalized/trimmed. | Catch `IOException` and emit `emptyPreferences`; trim/default model IDs in store. | Compile/lint; code review; DataStore device test NOT RUN. |
| M13 | Medium | `agent/ApprovalCoordinator.kt` (`request`) | A second approval request left the first unresolved; first request's `finally` could clear the new pending approval. | Complete previous deferred false when superseded; update pending only if the completing deferred is still current. | Three approval race tests in `AuditRegressionTest`. |
| M14 | Medium | `security/SecretStore.kt` (`SecretString.toString`) | Masked string exposed last 2 characters of API key via `toString()`. | Return fully masked `SecretString(••••)` only; keep explicit `reveal()` for use. | `secretStringNeverRevealsKeyPrefixOrSuffix` + existing mask test. |
| L1 | Low | `agent/AgentEngine.kt` (policy Denied branch) | Invalid-argument policy denials were recorded with `PROHIBITED_ACTION` instead of `INVALID_ARGUMENTS`. | Derive error code from policy reason prefix. | Code review; existing policy tests. |
| L2 | Low | `agent/AgentEngine.kt` (task risk) | Task record stored only plan-declared risk instead of effective max of plan/step/tool risk. | Compute and persist effective plan risk using `RiskLevel.maxOf`. | Code review; policy escalation tests. |
| L3 | Low | `tools/UriValidator.kt` | Internal whitespace/control characters were not explicitly rejected with a clear validation error. | Reject whitespace and ISO control characters before URI parsing. | `uriValidatorRejectsEmbeddedWhitespaceAndControlCharacters`. |
| L4 | Low | `data/TaskDao.kt` (recent queries) | Ordering by `createdAt` alone gave nondeterministic order for equal timestamps. | Add `id DESC` tie-breaker for task and note recent queries. | Code review; Room KSP compile. |
| L5 | Low | `ui/SettingsScreen.kt`, `data/PreferencesStore.kt` | Model input comparison/save used raw text; trailing spaces looked valid/different. | Compare/save trimmed model IDs; trim before persistence. | Compile/lint; code review. |
| L6 | Low | `ui/SettingsScreen.kt` / `ui/HomeViewModel.kt` (key save) | Key input was cleared even when secure save failed. | `saveApiKey` returns success; clear field only on success; show failure message. | Code review; storage failure path guarded. |
| L7 | Low | `ui/HomeViewModel.kt` (`launchSafely`) | Default background flow failures were swallowed with no user notice. | Default failures to visible `dataNotice`; explicit handlers used for prefs/history. | Code review; compile/lint. |
| L8 | Low | `ui/AppRoot.kt` | Edge-to-edge root lacked IME padding; keyboard could cover lower controls on smaller screens. | Apply `imePadding()` to root content box. | Compile/lint; device keyboard test NOT RUN. |

Additional defense-in-depth: `AndroidManifest.xml` explicitly sets `android:usesCleartextTraffic="false"` and retains `allowBackup="false"`.

### Regression tests

`app/src/test/java/` contains **65 JUnit4 tests** using in-process mocked OkHttp responses, fake DAOs/coordinators, and coroutine tests. No real API key or network request is used; the only key-like strings are clearly marked dummy values and never printed/logged.

- `GeminiProviderMockedResponseTest` (24): connection/Generate success and request shape; invalid key characters; HTTP 400/401/403/404/429/500/503; model errors; timeout/offline; malformed/empty/blocked/unexpected JSON; cancellable helper; raw error redaction; blank sanitized model ID; speech transcript failure path.
- `PolicyEngineTest` (10): R4 prohibited classification/OTP/2FA regexes; ordinary requests allowed; R3 confirmation; R0–R3 policy; custom R4 denial; risk never lowered; invalid arguments; payload hash key-order binding.
- `SecurityAndProviderTest` (6): URI allow/block lists; secret masking; response parsing; HTTP error mapping; model path sanitization.
- `TaskPlanValidatorTest` (10): valid plan/fences; unknown tool/field; missing fields; R4 plan; duplicate step IDs; expired plan; non-JSON; missing steps; clarifying question plan.
- `AuditRegressionTest` (13): local note save/default/verify-failure/storage-failure/cancellation; approval matching/cancel/coroutine-cancel/overlap race; secret suffix masking; URI whitespace/control rejection; task deletion cascade transaction helper.
- `VoiceControllerHelpersTest` (2): speech recognition error mapping; blank-result transcript selection.

### Tests and verification status

- **Automated JVM unit tests:** `./gradlew :app:testDebugUnitTest` — run in GitHub Actions (see delivery report for final run result).
- **Android lint:** `./gradlew :app:lintDebug` — run in GitHub Actions.
- **Debug APK build + final packaging:** `./gradlew :app:assembleDebug`, ZIP integrity (`unzip -t`), `aapt dump badging`, SHA-256 — run in GitHub Actions.
- **NOT RUN / not available in this environment:**
  - Instrumentation/emulator tests (none are currently authored; no emulator/device/ADB).
  - Robolectric/Compose UI tests (not configured; no dependency added).
  - Real-device manual validation of microphone permission/STT, TTS engine voices/fallback, intent handoffs (`open_uri`, `open_app`, `web_search`, share sheet), keyboard/IME behavior, activity recreation, and live Gemini requests.
  - Retrieving the original device crash logcat (no access to the affected device/app UID).

## Known limitations / not yet done

- Debug APK only; release signing is not configured.
- On-device verification of the crash-hardening build (microphone, speech recognition, TTS voices, live Gemini requests, and app handoffs) is still required. The earlier build's Android crash stack trace was not retrievable because this environment has no ADB/root/logcat access to another app UID; the crash paths above were identified from the shipped source and covered by mocked regression tests.
- No instrumentation tests yet.
- Not implemented (P1+/V2 out of scope): OpenRouter and Groq adapters, provider fallback UI, Gemini Live realtime voice, MediaProjection screen context, Accessibility-based automation, calendar/email compose integrations, usage/quota dashboards, Always-On listening.
- The Gemini Interactions API is documented as the recommended surface for new projects; this slice uses the still-supported `v1beta` `generateContent` endpoint and a user-configurable model ID.
- Client-side BYOK keys are encrypted at rest, but can still be extracted on a compromised device while in use.

## Install / test on an Android 12+ device

1. Download artifact `MobiAgent_AI_V1_FINAL_APK` from the latest green GitHub Actions run and install `MobiAgent_AI_V1_FINAL.apk` (or use `adb install -r MobiAgent_AI_V1_FINAL.apk`).
2. Allow installation from the file manager/browser if prompted.
3. Open MobiAgent AI → Settings → paste your Gemini API key → Save key → Test connection.
4. Home → turn Assistant ON → type or speak a command (e.g., "Open Chrome", "Create a local note: milk and eggs", "Search the web for weather").
5. Test an R3 action (share text) and verify the approval dialog appears before the share sheet, and Cancel performs nothing.
6. Test Stop/OFF: microphone and TTS stop; microphone permission denial leaves text mode usable.
