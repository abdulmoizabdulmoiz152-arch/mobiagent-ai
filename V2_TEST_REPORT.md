# V2 Test Report — MobiAgent AI

Branch: `feature/v2-always-on-screen-agent`
Date: 2026-12-29
Device target: Nokia 3.4 / Android 12 (NOT DEVICE VERIFIED in this environment)

## 1. Automated test summary

- Compile: `./gradlew :app:compileDebugKotlin --offline` → BUILD SUCCESSFUL
- Unit tests: `./gradlew :app:testDebugUnitTest --offline` → BUILD SUCCESSFUL
- Lint: `./gradlew :app:lintDebug` → BUILD SUCCESSFUL (no lint errors reported)
- Assemble: `./gradlew :app:assembleDebug` → BUILD SUCCESSFUL

Test count: **125 unit tests, 0 failures, 0 errors, 0 skipped**.

Test files:
- `AuditRegressionTest.kt` (existing baseline)
- `GeminiProviderMockedResponseTest.kt` (existing baseline)
- `PolicyEngineTest.kt` (existing baseline)
- `SecurityAndProviderTest.kt` (existing baseline)
- `TaskPlanValidatorTest.kt` (existing baseline)
- `voice/VoiceControllerHelpersTest.kt` (existing baseline)
- `V2CoreUnitTest.kt` (new) — 19 tests
- `V2OrchestrationQueueTest.kt` (new) — 14 tests
- `V2ResearchProviderTest.kt` (new) — 11 tests
- `V2AppControlVoiceFixTest.kt` (new regression) — 5 tests: bundled wake-model asset checksum/size, `UtteranceTracker` stale-callback guards, wake aliases, planner prompt action-first/reply-last ordering, full accessibility context preserved

## 2. Module coverage

- M01 Onboarding: wired and compile-tested; no dedicated JVM test.
- M02 Accessibility safety: `AccessibilitySafety.gate` and allowlist exercised in V2CoreUnitTest.
- M03 Messaging: `ApprovalCoordinator` edit/hash and `MessagingDuplicateGuard` exercised in V2CoreUnitTest.
- M04 Memory: AES/GCM roundtrip/tamper, migration, secret filtering, context eligibility, CRUD/pin/export, cloud guard exercised in V2CoreUnitTest.
- M05 Research: parser, summary, search failures exercised in V2ResearchProviderTest.
- M06 Project workspace: `ProjectPaths` and `ProjectArchive` safety/round-trip exercised in V2CoreUnitTest.
- M07 Multi-agent: orchestration plan/dependency/failure/conflict/fallback/redaction/review exercised in V2OrchestrationQueueTest.
- M08 Task queue: policy, dedupe, backoff, retry, recovery, cancel, priority exercised in V2OrchestrationQueueTest.
- M09 Provider manager: capability matrix, fallback, non-retryable handling, vision, Gemini vision exercised in V2ResearchProviderTest.
- M10 Urdu: grammar gender agreement exercised in V2CoreUnitTest.
- M11 External integrations: honest NOT_CONFIGURED status exercised in V2ResearchProviderTest.
- M12 Performance: formatting and honest unavailable values exercised in V2CoreUnitTest.

## 3. What is NOT tested / NOT verified

- No instrumentation/Room DB runtime tests (offline environment lacks collection-jvm 1.4.0 in cache).
- No physical device / emulator available → all runtime, MediaProjection, wake-word, TTS, accessibility, messaging delivery, screen-sharing timer, reconnect, battery behavior is NOT DEVICE VERIFIED.
- No live Gemini API key → provider/Live/vision/research network behavior not exercised live.
- No cloud backend → cloud sync remains disabled by design.

## 4. Lint

- `./gradlew :app:lintDebug` completed all analyze tasks (debug, androidTest, unitTest) with no reported errors.

## 5. APK

- Package: `com.mobiagent.ai`
- Version name: `2.0.0`, version code `2`
- minSdk 31, targetSdk 34
- Size: 110,749,172 bytes (≈105.6 MB; includes bundled 41,205,931-byte Vosk wake-word model zip)
- SHA-256: `445e80a24d6d38e6732d3cd1c6fd99e45b9160b341b4843899941b5f53789fa2` (CI artifact)
- Local path: `app/build/outputs/apk/debug/app-debug.apk`

## 6. CI status

- Workflow `.github/workflows/android-build.yml` builds on push to `feature/v2-always-on-screen-agent`.
- CI run 52547414892 → completed, success.
- Artifact `MobiAgent_AI_V2_COMPLETE_FINAL_APK` → `MobiAgent_AI_V2_FINAL.apk` and `.sha256`.
- Run URL: https://github.com/abdulmoizabdulmoiz152-arch/mobiagent-ai/actions/runs/52547414892
