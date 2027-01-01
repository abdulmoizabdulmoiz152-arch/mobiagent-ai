> **Status update (2027-01-01):** This is the historical full-system audit repair record. It was followed by the voice reliability + WhatsApp contact workflow repair on branch `fix/v2-voice-whatsapp-intelligence` (code repair commit `780c6898dd9ce4a171913cca2307284553ec600b`). Current local verification: 149 unit tests pass, lint 0 errors / 44 warnings, debug APK assembled (111,750,286 bytes, SHA-256 `2156532caf38cad4d1f0928745500d426dc18283bde7c4052c535736c6a9a82e`). Device remains **NOT DEVICE VERIFIED**. See `docs/V2_VOICE_WHATSAPP_REPAIR_REPORT.md`.

# MobiAgent AI V2 — Full-System Audit & Root-Cause Repair Report

Date: 2026-12-30 (historical)
Base commit: `312ebc6181f571cd5141314de01e483763c22f35`
Historical repair branch: `fix/v2-full-system-audit-repair`
Target device: Nokia 3.4, Android 12 (API 31), 4GB RAM

## 1. Executive Summary

Independent code-level audit of the existing MobiAgent AI V2 Android application against the original PRD (`MOBIAGENT_AI_MASTER_PACKAGE/docs/01_PRODUCT_PRD.md`), existing traceability matrix (`docs/PRD_REQUIREMENTS_TRACEABILITY.md`), and all 7 owner-reported device defects identified concrete root causes across the voice pipeline, installed-app discovery/selector, accessibility/permission status reporting, foreground services, and module wiring.

All identified code-level defects were repaired on the dedicated branch `fix/v2-full-system-audit-repair` without redesigning the architecture or introducing duplicate services/repositories.

**Honesty boundary:** No physical Nokia 3.4 device, Android emulator, or owner Gemini API key is available in the build environment. Runtime microphone/wake/STT/TTS/Accessibility/MediaProjection/live-Gemini behaviors are explicitly marked **NOT VERIFIED ON PHYSICAL DEVICE** until the owner runs the acceptance test checklist on the new CI APK.

## 2. Root-Cause Defect Audit (Owner Reports A–G + Additional Audit Findings)

### A. Voice System (Owner Reports A, B, C, D)

1. **Trailing wake phrase missed (`WakeWordMatcher.kt`)**
   - *Cause:* `matches()` checked exact, prefix, and surrounded matches, omitting `endsWith(" $phrase")`. Phrases like `"okay hey mobi"` silently failed. `commandAfterWake()` also lacked word-boundary matching (`"hey mobilephone"` could falsely match `"hey mobi"`).
   - *Fix:* Added `endsWith(" $phrase")` and word-boundary regex matching in `commandAfterWake()`.

2. **Inline commands after wake word discarded (`LocalWakeWordEngine.kt`, `VoskWakeWordEngine.kt`, `SpeechRecognizerWakeWordEngine.kt`, `AssistantForegroundService.kt`, `ConversationSessionManager.kt`)**
   - *Cause:* `onWake(phrase)` ignored any command spoken in the same final utterance (e.g., `"Hey Mobi open WhatsApp"`), forcing a fresh `SpeechRecognizer` 350ms later after the user had already finished speaking.
   - *Fix:* Added `lastWakeWasFinal` flag (set `true` only on finalized results, never partials so slow speech is not truncated). `ConversationSessionManager.onWake(phrase, inlineCommand)` processes finalized inline commands directly without an unnecessary second capture.

3. **Wake engine thread-safety race (`AssistantForegroundService.kt`)**
   - *Cause:* `wakeEngine` was neither `@Volatile` nor synchronized between Main thread (`startWakeEngine`/`stopAssistant`) and `mobiagent-wake-handoff` thread (`stopWakeEngine`). Late callbacks from a stopped engine could overwrite active state.
   - *Fix:* Made `wakeEngine` `@Volatile`, guarded swap/stop with `wakeLock`, and gated `onWake`/`onError`/`onReady` by `wakeGeneration`.

4. **Incomplete Vosk model passed validity check (`WakeWordModelProvisioner.kt`, `AssistantForegroundService.kt`)**
   - *Cause:* `isModelDirectoryValid()` only checked `conf/model.conf` (290 bytes). A half-extracted model permanently fooled `isInstalled()`, causing Vosk to fail on every startup.
   - *Fix:* `WakeWordModelProvisioner.SPEC.requiredPaths` now validates all 5 core model files (`conf/model.conf`, `am/final.mdl`, `graph/HCLr.fst`, `graph/Gr.fst`, `ivector/final.ie`). Added one automatic clean re-extract from the bundled APK asset if Vosk fails to load a model.

5. **Double `AudioRecord` release race (`VoskWakeWordEngine.kt`)**
   - *Cause:* Both `stop()` and the worker thread `finally` block could call `stop()`/`release()` concurrently on the same `AudioRecord`.
   - *Fix:* Guarded teardown via `recorderReleased: AtomicBoolean` (`releaseRecorderOnce`).

6. **`ERROR` state silently overwritten & Urdu/locale STT error codes unhandled (`ConversationSessionManager.kt`)**
   - *Cause:* `finishTurn()` skipped setting `RETURNING_TO_LISTENING` on `ERROR`, **but still invoked `onReturnToWake`**, restarting wake listening and masking the error. Android `ERROR_LANGUAGE_NOT_SUPPORTED` (12) and `ERROR_LANGUAGE_UNAVAILABLE` (13) fell through to a generic message.
   - *Fix:* Added `resumeWake` gating and blocked auto-resume on `ERROR`, `PERMISSION_REQUIRED`, and `OFF`. Added explicit messages for language unavailable errors (12/13) and duplicate-transcript suppression within 2.5s. Added `EXTRA_LANGUAGE_PREFERENCE` and silence-length extras.

7. **Missing TTS audio focus, echo guard, and leftover PTT text (`VoiceController.kt`, `ConversationSessionManager.kt`)**
   - *Cause:* TTS playback never requested/abandoned transient audio focus, wake listening resumed 0ms after TTS `onDone` (risking speaker tail self-trigger), and `VoiceController.speechErrorMessage(ERROR_SPEECH_TIMEOUT)` still said `"tap Push to talk"`.
   - *Fix:* Added `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` request/abandon lifecycle around TTS, added `POST_TTS_RESUME_DELAY_MS = 450L` echo guard after TTS, updated error copy to hands-free wording, and added language unavailable error handling.

8. **Home `statusLine` clobber bug & voice/typed concurrency (`HomeViewModel.kt`, `HomeScreen.kt`, `MobiAgentApplication.kt`)**
   - *Cause:* `container.voice.isListening.collect` overwrote `ui.statusLine` with `"READY — type or speak a command"` whenever `isListening` was `false` while `assistantOn` was `true`. `saveApiKey()`, `submitCommand()`, `stopTask()`, and `runNextQueuedTask()` also clobbered the state-machine line. `executeVoiceCommand()` did not surface running state to the UI or guard concurrent typed sends.
   - *Fix:* Routed status text through `statusLineForState(state)`, added `AppContainer.voiceCommandBusy` + `AgentUiState.voiceCommandRunning`, wired thinking indicator and Send guard to both typed and voice runs.

### B. Installed App Discovery & App Selector (Owner Report F)

9. **Hardcoded `.take(40)` truncation & unsaved draft trap (`SettingsScreen.kt`, `OnboardingScreen.kt`, `AppsTab.kt`, `AppCatalog.kt`, `PreferencesStore.kt`)**
   - *Cause:* Both `SettingsScreen` and `OnboardingScreen` literally called `.take(40)` on the alphabetically sorted app list, hiding WhatsApp (`W`) and other apps past index 40 on typical phones. `SettingsScreen` also held selections in local draft state requiring a hidden `"Save app allowlist"` button below the list (causing selections to be lost if the user navigated away). `AppCatalog` did not deduplicate launcher activities, load icons, use API 33+ `ResolveInfoFlags`, or listen for install/update/uninstall broadcasts. `AllowlistPolicy.MAX_ENTRIES` capped allowlists at 200.
   - *Fix:* Upgraded `AppCatalog` with API 33+ flag support, pure `AppDiscoveryLogic` deduplication/sorting/search/filtering, icon loading, and `ACTION_PACKAGE_ADDED`/`REMOVED`/`REPLACED` listener. Created one shared `ui/AppSelector.kt` with bounded LRU icon cache (64 icons), search by label/package, filter chips (All/Allowed/Blocked), Refresh, Allow shown, Clear all, and immediate persistence. Reused it across `AppsTab`, `SettingsScreen`, and `OnboardingScreen` with zero count cap. Bumped `AllowlistPolicy.MAX_ENTRIES` to 500. Kept `QUERY_ALL_PACKAGES` unrequested because `<queries>` with `ACTION_MAIN` + `CATEGORY_LAUNCHER` already exposes all user-launchable apps on Android 11+.

### C. Accessibility, Permissions & WhatsApp Workflow (Owner Reports E, G)

10. **Permission & Accessibility truthfulness and stale UI state (`AccessibilityController.kt`, `MobiAccessibilityService.kt`, `MainActivity.kt`, `SettingsScreen.kt`, `OnboardingScreen.kt`)**
    - *Cause:* Exposed only one boolean combining Settings-enabled and Service-connected, parsed `ENABLED_ACCESSIBILITY_SERVICES` via loose substring `.contains("MobiAccessibilityService")`, did not update on `onUnbind`/`onDestroy`, and never refreshed permissions on `onResume`.
    - *Fix:* Added exact colon-separated `ComponentName` parsing (`isServiceEnabledInSettingString` + `ComponentName.unflattenFromString`), separate `accessibilityEnabledInSettings` and `accessibilityConnected` flows and UI states, distinct gate error messages, `onUnbind`/`onDestroy` notifications, `MainActivity.onResume()` refresh, `Lifecycle.Event.ON_RESUME` refresh in `SettingsScreen` and `OnboardingScreen`, and direct runtime permission request buttons.

11. **WhatsApp discovery aliases & duplicate-guard / research wiring (`OpenUrlTool.kt`, `MobiAgentApplication.kt`, `AndroidManifest.xml`)**
    - *Cause:* `OpenAppTool` lacked Urdu/alternate aliases (`"واٹس ایپ"`, `"wa"`, `"whatsapp business"` / `com.whatsapp.w4b`) and used a 4s foreground wait. `MobiAgentApplication` did not pass `PersistentSendGuardStore` into `WhatsAppSendTool` or `researchEngine`/`researchRepository` into `WebSearchResearchTool`.
    - *Fix:* Added Urdu/Roman/Business aliases (`com.whatsapp.w4b` in `<queries>`), bumped `FOREGROUND_WAIT_MS` to 6s, clarified allowlist error messages pointing to the Apps tab, and wired `PersistentSendGuardStore` and `researchEngine`/`researchRepository`.

### D. Additional Audit Findings

12. **Foreground notification ID collision (`ApprovalNotifier.kt`, `ScreenCaptureForegroundService.kt`)**
    - *Cause:* Both used `NOTIFICATION_ID = 43`.
    - *Fix:* Moved `ApprovalNotifier.NOTIFICATION_ID` to `44`.

13. **MediaProjection FGS start type (`ScreenCaptureForegroundService.kt`)**
    - *Cause:* Called 2-arg `startForeground(...)` instead of `ServiceCompat.startForeground` with `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION`.
    - *Fix:* Updated to `ServiceCompat.startForeground` with explicit type and exception guard.

14. **Cold-start Onboarding flash (`AppRoot.kt`)**
    - *Cause:* `collectAsState(initial = UserPrefs())` defaulted `hasCompletedOnboarding = false` before DataStore loaded.
    - *Fix:* Used `initial = null` with a brief loading surface until persisted prefs arrive.

## 3. Changed Files

- `app/src/main/AndroidManifest.xml`
- `app/src/main/java/com/mobiagent/ai/MainActivity.kt`
- `app/src/main/java/com/mobiagent/ai/MobiAgentApplication.kt`
- `app/src/main/java/com/mobiagent/ai/accessibility/AccessibilityController.kt`
- `app/src/main/java/com/mobiagent/ai/accessibility/MobiAccessibilityService.kt`
- `app/src/main/java/com/mobiagent/ai/agent/ApprovalNotifier.kt`
- `app/src/main/java/com/mobiagent/ai/apps/AppCatalog.kt`
- `app/src/main/java/com/mobiagent/ai/data/PreferencesStore.kt`
- `app/src/main/java/com/mobiagent/ai/service/AssistantForegroundService.kt`
- `app/src/main/java/com/mobiagent/ai/service/ScreenCaptureForegroundService.kt`
- `app/src/main/java/com/mobiagent/ai/session/ConversationSessionManager.kt`
- `app/src/main/java/com/mobiagent/ai/tools/OpenUrlTool.kt`
- `app/src/main/java/com/mobiagent/ai/ui/AppRoot.kt`
- `app/src/main/java/com/mobiagent/ai/ui/AppSelector.kt` (new shared component)
- `app/src/main/java/com/mobiagent/ai/ui/AppsTab.kt`
- `app/src/main/java/com/mobiagent/ai/ui/HomeScreen.kt`
- `app/src/main/java/com/mobiagent/ai/ui/HomeViewModel.kt`
- `app/src/main/java/com/mobiagent/ai/ui/OnboardingScreen.kt`
- `app/src/main/java/com/mobiagent/ai/ui/SettingsScreen.kt`
- `app/src/main/java/com/mobiagent/ai/voice/VoiceController.kt`
- `app/src/main/java/com/mobiagent/ai/wake/LocalWakeWordEngine.kt`
- `app/src/main/java/com/mobiagent/ai/wake/SpeechRecognizerWakeWordEngine.kt`
- `app/src/main/java/com/mobiagent/ai/wake/VoskWakeWordEngine.kt`
- `app/src/main/java/com/mobiagent/ai/wake/WakeWordMatcher.kt`
- `app/src/main/java/com/mobiagent/ai/wake/WakeWordModelProvisioner.kt`
- `app/src/test/java/com/mobiagent/ai/V2FullAuditRepairTest.kt` (new regression suite)

## 4. Module Audit Status Summary

| Module | Automated Status | Physical Device / Live API |
|---|---|---|
| Home ON/OFF & state machine | Repaired & unit tested | NOT VERIFIED ON DEVICE |
| Wake word (Vosk bundled + STT fallback) | Repaired & unit tested | NOT VERIFIED ON DEVICE |
| STT capture & Urdu/English locale handling | Repaired & unit tested | NOT VERIFIED ON DEVICE |
| TTS playback, audio focus & echo guard | Repaired & unit tested | NOT VERIFIED ON DEVICE |
| AI Provider (Gemini + Keystore) | Preserved & unit tested (24 mocked tests) | NOT VERIFIED LIVE (no key) |
| Installed App Discovery & Selector | Repaired & unit tested (64-app inventory) | NOT VERIFIED ON DEVICE |
| Accessibility & Permission truthfulness | Repaired & unit tested | NOT VERIFIED ON DEVICE |
| WhatsApp launch & draft approval workflow | Repaired & unit tested (send guard persisted) | NOT VERIFIED ON DEVICE |
| Room Encrypted Memory & context injection | Audited & unit tested | NOT VERIFIED LIVE |
| Web Research (DuckDuckGo + history wired) | Repaired & unit tested | NOT VERIFIED LIVE |
| Project Builder (SAF ZIP import/export) | Audited & unit tested | NOT VERIFIED ON DEVICE |
| Multi-Agent Orchestrator | Audited & unit tested | NOT VERIFIED LIVE |
| Persistent Task Queue | Audited & unit tested | NOT VERIFIED ON DEVICE |
| Screen Awareness (2/5/10m, 15s warn) | Repaired (FGS type + notif ID) & unit tested | NOT VERIFIED ON DEVICE |
| Urdu Voice Identity | Audited & unit tested | NOT VERIFIED ON DEVICE |
| External AI Platforms | Honest `NOT_CONFIGURED` | N/A |
| Performance Monitor | Audited & unit tested | NOT VERIFIED ON DEVICE |

## 5. Verification Results (Local)

- `./gradlew :app:testDebugUnitTest -Pandroid.aapt2FromMavenOverride=...`: **BUILD SUCCESSFUL — 134 tests, 0 failures, 0 errors, 0 skipped** (up from 125; 9 new tests in `V2FullAuditRepairTest`).
- CI lint, APK build, ZIP integrity, `aapt dump badging`, artifact name, file size, and SHA-256: recorded after GitHub Actions completes on `fix/v2-full-system-audit-repair`.

## 6. Physical-Device Acceptance Test Checklist (Nokia 3.4, Android 12)

1. Install APK from GitHub Actions artifact `MobiAgent_AI_V2_COMPLETE_FINAL_APK`.
2. Open app -> verify no onboarding flash after setup is complete.
3. Open **Apps** tab -> verify all installed user-launchable apps appear with real icons (search `"WhatsApp"`, verify it appears and toggles immediately).
4. Open **Settings** -> verify Permissions show actual Microphone/Notification states and Accessibility shows **Settings=ENABLED / Connected=YES** after enabling in Android Settings and returning (without manually tapping Refresh).
5. On **Home**, tap the large circular button -> verify `STARTING` -> `INITIALIZING` -> `LISTENING FOR "HEY MOBI"`.
6. Say `"Hey Mobi"` -> wait for `CAPTURING YOUR SPEECH` -> ask `"What is the capital of France?"` -> verify your words appear in chat, answer appears, TTS speaks it, and status returns to `LISTENING FOR "HEY MOBI"`.
7. Repeat step 6 without touching any button.
8. With `com.whatsapp` allowed in Apps tab and Accessibility connected, say `"Hey Mobi, WhatsApp kholo"` -> verify WhatsApp launches and active package is verified honestly.
9. Test Urdu locale (`ur-PK`) in Settings -> verify honest notice if device lacks Urdu speech recognition pack, or working Urdu STT/TTS if installed.
10. Tap the circular button to turn OFF -> verify listening stops and foreground notification disappears.
